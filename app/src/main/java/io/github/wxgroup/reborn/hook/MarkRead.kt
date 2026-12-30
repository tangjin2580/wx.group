package io.github.wxgroup.reborn.hook

import android.view.View
import io.github.wxgroup.reborn.xp.XposedHelpers
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.lang.reflect.Modifier
import java.util.ArrayDeque
import java.util.LinkedHashSet

/**
 * 「分组已读」—— 把某个分组里所有未读会话标为已读。
 *
 * ── 为什么不用自己改字段 ────────────────────────────────────────────
 * 未读数在微信里有两份：内存里的会话对象（`field_unReadCount`）和 rconversation 表。
 * 只改内存字段，角标当场会消失，但下一次列表刷新 / 冷启动就会从 DB 读回旧值，
 * 底部「微信」tab 的红点也不会消 —— 看起来就是「点了没用」。
 *
 * 所以走微信自己的 `ConversationStorage` 的「标为已读」方法（8.0.79/8.0.80 = `b0(String)`）：
 * 它就是把 unReadCount / unReadMuteCount / atCount / UnReadInvite 四个列清零并写库，
 * 然后通知存储观察者。会话列表长按 →「标为已读」调用的就是它，
 * 所以行为和用户手动操作**完全一致**，顺带满足「其它端同步已读」。
 *
 * ── 为什么必须自适应 ───────────────────────────────────────────────────
 * DI 定位器 / 服务类 / 存储类 / 已读方法名全是混淆名，微信每次更新都会重排：
 *     8.0.80（3204，实测）：fr0.j1.v(lq3.c4) → h2 → Kj() → m4.b0
 *     3200 渠道包（8.0.79）：pp0.i1.v(po3.c4) → h2 → Bj() → l4.b0
 *     稳定包 / 补丁包（8.0.78/79）：gp0.j1.v(tn3.c4) → h2 → ej() → l4.b0
 *     base.apk：pq0.i1.v(mp3.c4) → h2 → Bj() → l4.b0
 * 硬编码候选一过时，整条链就断，表现为「当前微信版本不支持直接标记已读」。
 *
 * 所以这里分两级：
 *   1. **快速路径**：已知 DI 候选直接反射拿实例（老版本零开销）；
 *   2. **全链路自适应**：快速路径落空（或冷启动时发现 DI 定位器类名已变）时，
 *      后台用 DexKit 扫 base.apk + Tinker patch dex，**不依赖任何硬编码混淆名**：
 *      - 以不参与混淆的日志 TAG `MicroMsg.ConversationStorage` 锚定存储类；
 *      - 以「同时含 unReadCount + unReadMuteCount 的 boolean(String)」锁定**标已读**
 *        方法（只含 unReadCount 的可能是「标未读」，例如 8.0.80 的 `m4.T`，绝不能盲调）；
 *      - 反查「无参 + 返回存储类」的 holder getter；
 *      - 反查全 dex 的 `static v(Class)` DI 定位器及其返回类型；
 *      - 运行时用 holder 继承链上的接口去试探 `v(Class)`（8.0.80 = `lq3.c4`），
 *        逐层校验「定位器返回类型 ⊇ 接口 ⊇ holder → getter → 存储类」，
 *        全链通过后才缓存实例与已读方法。
 *
 * 自适应结果缓存在 [storageRef] / [resolvedChain]，一次进程生命周期只扫一次。
 */
private const val STORAGE_HOLDER_LEGACY = "com.tencent.mm.model.c"
private const val MARK_READ_METHOD = "b0"

/** 微信 ConversationStorage 内部固定的日志 TAG —— 字符串常量，不参与混淆，是最稳的锚点 */
private const val STORAGE_LOG_TAG = "MicroMsg.ConversationStorage"

/** 标已读方法必写的两个 DB 列；「标未读」只写 unReadCount，因此二者同时出现才是强证据 */
private const val UNREAD_COLUMN = "unReadCount"
private const val UNREAD_MUTE_COLUMN = "unReadMuteCount"

/** 已知 DI 定位器候选（8.0.78~8.0.80 实测；仅用于快速路径，不是自适应的前提） */
private val DI_RESOLVERS = listOf("fr0.j1", "pp0.i1", "pq0.i1", "gp0.j1")
private val FOUNDATION_SERVICES = listOf("lq3.c4", "po3.c4", "mp3.c4", "tn3.c4")

/**
 * 解析失败的时间戳；0 = 还没失败过。
 *
 * 早期版本是「失败即永久放弃」，但如果第一次点击发生在微信还没把相关类加载完时
 * （冷启动刚进会话页就点「已读」），一次失败会把整个进程生命周期的已读功能都废掉。
 * 这里改成失败后冷却 [RESOLVE_RETRY_MS] 再重试，既是限流也保留了自愈机会。
 */
private var storageResolveFailedAt = 0L
private const val RESOLVE_RETRY_MS = 30_000L

/** 自适应反查确认的完整 DI 链；非空时「已读」直接走这条链 */
private data class ResolvedChain(
    val resolver: String,
    val service: String,
    val holder: String,
    val getter: String,
    val storage: String,
    val markMethods: List<String>
)

/** DexKit 反查出的 holder getter：holderClass.getterName() -> storageClass */
private data class HolderGetter(
    val holderClass: String,
    val getterName: String,
    val storageClass: String
)

/** DexKit 反查出的 DI 定位器：className.v(Class): returnType */
private data class ResolverInfo(
    val className: String,
    val returnType: String
)

/**
 * 自适应反查的中间结论（只由后台线程构造，主线程只读）。
 *
 * @property storageClasses 含 [STORAGE_LOG_TAG] 的类名；按结构证据强度排序
 * @property markByClass    强证据已读方法（同时含 unReadCount + unReadMuteCount），按存储类分组
 * @property weakMarkByClass 仅诊断：含 unReadCount 的其它 boolean(String)（可能是「标未读」，绝不盲调）
 * @property holderGetters  「无参 + 返回存储类」的方法
 * @property resolvers      「static v(Class)」的 DI 定位器及其返回类型
 */
private data class DynamicPlan(
    val storageClasses: List<String> = emptyList(),
    val markByClass: Map<String, List<String>> = emptyMap(),
    val weakMarkByClass: Map<String, List<String>> = emptyMap(),
    val holderGetters: List<HolderGetter> = emptyList(),
    val resolvers: List<ResolverInfo> = emptyList()
)

/** 后台自适应反查是否已启动；成功拿到实例后置 false */
@Volatile
private var dynamicResolveStarted = false

/** 自适应反查确认的完整链路（含已读方法）；空 = 沿用 [MARK_READ_METHOD] */
@Volatile
private var resolvedChain: ResolvedChain? = null

/**
 * 取微信 ConversationStorage 实例；拿不到返回 null。
 *
 * 解析顺序：
 *   1. 已知 DI 快速路径：`<resolver>.v(<foundation service>)` → holder → `Bj()` / `ej()` / `Kj()`
 *   2. 老版本兜底：`com.tencent.mm.model.c.Yp()`（6.x/7.x 的写法）
 *   3. 新版本自适应：后台 DexKit 全链路结构反查 + 运行时接口校验（首次可能需等几秒）
 */
internal fun ConversationGroupHook.conversationStorage(): Any? {
    storageRef?.let { return it }
    if (storageResolveFailedAt != 0L &&
        System.currentTimeMillis() - storageResolveFailedAt < RESOLVE_RETRY_MS
    ) return null
    val loader = hookedLoader ?: return null

    // ── 1. 已知 DI 快速路径 ────────────────────────────────────────────
    var holder: Any? = null
    for (r in DI_RESOLVERS) {
        val rc = try {
            Class.forName(r, false, loader)
        } catch (t: Throwable) {
            continue
        }
        val v = findClassResolver(rc) ?: continue
        for (s in FOUNDATION_SERVICES) {
            val sc = try {
                Class.forName(s, false, loader)
            } catch (t: Throwable) {
                continue
            }
            holder = try {
                v.invoke(null, sc)
            } catch (t: Throwable) {
                null
            }
            if (holder != null) {
                log("ConversationStorage: $r.v($s) -> ${holder.javaClass.name}")
                break
            }
        }
        if (holder != null) break
    }

    var st = callStorageGetter(holder)
    if (st == null) {
        // ── 2. 老版本（6.x/7.x）：ConversationStorage 挂在 model.c 上 ──
        try {
            val legacy = Class.forName(STORAGE_HOLDER_LEGACY, false, loader)
            st = legacy.getDeclaredMethod("Yp").apply { isAccessible = true }.invoke(null)
        } catch (_: Throwable) {
        }
    }
    if (st != null) {
        storageResolveFailedAt = 0L
        storageRef = st
        log("ConversationStorage 已就绪: ${st.javaClass.name}")
        return st
    }

    // ── 3. 新版本自适应兜底 ────────────────────────────────────────────
    startDynamicStorageResolve(loader)
    storageResolveFailedAt = System.currentTimeMillis()
    log("ConversationStorage 快速路径未命中，已启动自适应反查：「已读」稍后自愈，${RESOLVE_RETRY_MS / 1000}s 后重试")
    return null
}

/**
 * 微信启动时预检：已知 DI 定位器一个都不存在，说明这版混淆名整体换了，
 * 直接后台启动自适应反查，等用户点「已读」时通常已经就绪。
 * 已知版本则零额外开销。
 */
internal fun ConversationGroupHook.proactiveStorageResolve(loader: ClassLoader) {
    if (storageRef != null || dynamicResolveStarted || resolvedChain != null) return
    val known = DI_RESOLVERS.any { r ->
        try {
            Class.forName(r, false, loader)
            true
        } catch (_: Throwable) {
            false
        }
    }
    if (!known) {
        log("ConversationStorage: 未找到已知 DI 定位器，提前启动自适应反查")
        startDynamicStorageResolve(loader)
    }
}

/** 在微信的 DI 定位器上找 `static v(Class)` */
private fun findClassResolver(rc: Class<*>): java.lang.reflect.Method? {
    val candidates = try {
        rc.methods.toList() + rc.declaredMethods.toList()
    } catch (t: Throwable) {
        return null
    }
    return candidates.firstOrNull {
        Modifier.isStatic(it.modifiers) &&
            it.name == "v" && it.parameterTypes.size == 1 && it.parameterTypes[0] == Class::class.java
    }?.apply { isAccessible = true }
}

/**
 * holder 上的存储 getter：8.0.80 叫 `Kj()`（返回 m4），base 包里叫 `Bj()`，
 * 补丁包里叫 `ej()`（返回 l4）—— 名字不靠谱，按「无参 + (已知 getter 名 或 返回已知存储类)」找。
 */
private fun callStorageGetter(holder: Any?): Any? {
    if (holder == null) return null
    val methods = try {
        holder.javaClass.methods.toList()
    } catch (t: Throwable) {
        return null
    }
    val m = methods.firstOrNull {
        it.parameterTypes.isEmpty() && (it.name == "Kj" || it.name == "ej" || it.name == "Bj")
    } ?: methods.firstOrNull {
        it.parameterTypes.isEmpty() &&
            (it.returnType.name.endsWith(".m4") || it.returnType.name.endsWith(".l4"))
    } ?: return null
    m.isAccessible = true
    return try {
        m.invoke(holder)
    } catch (t: Throwable) {
        null
    }
}

// ==================================================================================
// 自适应反查：不依赖任何新版本混淆名
// ==================================================================================

/**
 * 启动后台反查。只跑一次；扫完自动把 [storageRef] 与 [resolvedChain] 填好，
 * 之后所有「已读」点击走微信原生路径，与 8.0.79 行为一致。
 */
private fun ConversationGroupHook.startDynamicStorageResolve(loader: ClassLoader) {
    if (dynamicResolveStarted) return
    dynamicResolveStarted = true
    Thread({ resolveStorageByStructure(this, loader) }, "wxgroup-storage-resolve")
        .apply { isDaemon = true }.start()
}

private fun resolveStorageByStructure(hook: ConversationGroupHook, loader: ClassLoader) {
    try {
        try {
            System.loadLibrary("dexkit")
        } catch (t: Throwable) {
            hook.log("自适应已读: libdexkit 加载失败: ${t.message}")
            return
        }
        val apkPaths = collectStorageDexPaths(hook)
        if (apkPaths.isEmpty()) {
            hook.log("自适应已读: 找不到微信 dex 源")
            return
        }

        val storageClasses = LinkedHashSet<String>()
        val strongByClass = LinkedHashMap<String, LinkedHashSet<String>>()
        val weakByClass = LinkedHashMap<String, LinkedHashSet<String>>()
        val holderGetters = ArrayList<HolderGetter>()
        val resolvers = LinkedHashSet<ResolverInfo>()

        for (path in apkPaths) {
            try {
                DexKitBridge.create(path)?.use { bridge ->
                    // ① 存储类：按不混淆的日志 TAG 锚定
                    bridge.findClass {
                        searchPackages("com.tencent.mm")
                        matcher { usingStrings(STORAGE_LOG_TAG) }
                    }.forEach { storageClasses.add(it.name) }

                    // ② 强证据「标已读」：boolean(String) + 同时写 unReadCount / unReadMuteCount
                    //    ⚠️ 只含 unReadCount 的方法可能是「标未读」（8.0.80 的 m4.T 就把
                    //       unReadCount 置 1），必须两个列同时出现才允许自动调用。
                    bridge.findMethod {
                        searchPackages("com.tencent.mm")
                        matcher {
                            paramCount(1)
                            paramTypes("java.lang.String")
                            returnType = "boolean"
                            usingStrings(UNREAD_COLUMN, UNREAD_MUTE_COLUMN)
                        }
                    }.forEach { m ->
                        if (m.declaredClassName in storageClasses) {
                            strongByClass.getOrPut(m.declaredClassName) { LinkedHashSet() }.add(m.name)
                        }
                    }

                    // ③ 弱证据仅打日志，供日后诊断，绝不盲调
                    bridge.findMethod {
                        searchPackages("com.tencent.mm")
                        matcher {
                            paramCount(1)
                            paramTypes("java.lang.String")
                            returnType = "boolean"
                            usingStrings(UNREAD_COLUMN)
                        }
                    }.forEach { m ->
                        if (m.declaredClassName in storageClasses) {
                            weakByClass.getOrPut(m.declaredClassName) { LinkedHashSet() }.add(m.name)
                        }
                    }

                    // ④ holder getter：无参 + 返回存储类
                    //    ⚠️ 用 paramCount(0)；DexKit 的 paramTypes() 空参并不限制参数个数。
                    for (sc in storageClasses) {
                        bridge.findMethod {
                            searchPackages("com.tencent.mm")
                            matcher {
                                paramCount(0)
                                returnType = sc
                            }
                        }.forEach { m ->
                            if (m.declaredClassName.startsWith("com.tencent.mm")) {
                                holderGetters.add(HolderGetter(m.declaredClassName, m.name, sc))
                            }
                        }
                    }

                    // ⑤ DI 定位器：全 dex 搜 static v(Class)，记录其返回类型（如 kr0.a）
                    //    ⚠️ 不能限定 com.tencent.mm 包 —— 8.0.80 的定位器是顶层包 fr0.j1，
                    //    混淆顶层包名每版都会变；靠运行时「返回类型 ⊇ holder 接口」裁决。
                    bridge.findMethod {
                        matcher {
                            name = "v"
                            paramCount(1)
                            paramTypes("java.lang.Class")
                        }
                    }.forEach { m ->
                        if (Modifier.isStatic(m.modifiers)) {
                            resolvers.add(ResolverInfo(m.declaredClassName, m.returnTypeName))
                        }
                    }
                }
            } catch (t: Throwable) {
                hook.log("自适应已读: 扫描 $path 失败: ${t.javaClass.simpleName}: ${t.message}")
            }
        }

        // 存储类按结构证据排序：有强证据已读方法 > 是 holder getter 的返回类型 >
        // com.tencent.mm.storage 包 > 类名短
        val getterTargets = holderGetters.map { it.storageClass }.toSet()
        val sortedStorage = storageClasses.sortedWith(
            compareBy(
                { !strongByClass.containsKey(it) },
                { it !in getterTargets },
                { !it.startsWith("com.tencent.mm.storage.") },
                { it.length }
            )
        )
        fun rank(names: Collection<String>, strong: Set<String>) = names.sortedWith(
            compareBy(
                { it !in strong },
                { it != MARK_READ_METHOD },
                { !it.contains("read", ignoreCase = true) },
                { it }
            )
        )
        val markByClass = strongByClass.mapValues { entry -> rank(entry.value, entry.value.toSet()) }
        val weakMark = weakByClass.values.flatten().distinct()
        val plan = DynamicPlan(
            storageClasses = sortedStorage,
            markByClass = markByClass,
            weakMarkByClass = weakByClass.mapValues { entry ->
                rank(entry.value, markByClass[entry.key]?.toSet().orEmpty())
            },
            holderGetters = holderGetters.distinct(),
            resolvers = resolvers.toList()
        )
        hook.log(
            "自适应已读: 静态反查 storage=${sortedStorage.take(5)} " +
                "strongMark=$markByClass weakMark=${weakMark.take(8)} " +
                "holderGetters=${holderGetters.size} resolvers=${resolvers.size}"
        )

        // ⑥ 运行时反射校验：定位器 → 服务接口 → holder → getter → 存储类 → 已读方法
        val chain = tryResolveChain(hook, loader, plan)
        if (chain != null) {
            hook.storageRef = chain.instance
            resolvedChain = chain.info
            storageResolveFailedAt = 0L
            dynamicResolveStarted = false
            hook.log(
                "ConversationStorage 自适应就绪: ${chain.info.resolver}.v(${chain.info.service}) -> " +
                    "${chain.info.holder}.${chain.info.getter}() -> ${chain.info.storage}，" +
                    "已读方法=${chain.info.markMethods}"
            )
        } else {
            hook.log(
                "自适应已读: 尚未拿到实例（待下次冷启动或 Tinker 补丁加载后重试）；" +
                    "静态结论已记录，请把上面两行日志发回以便固化新版本签名"
            )
        }
    } catch (t: Throwable) {
        hook.log("自适应已读异常: ${t.javaClass.simpleName}: ${t.message}")
    } finally {
        // 失败也允许下次冷却结束后再试（例如 Tinker 补丁刚加载完）
        if (hook.storageRef == null) dynamicResolveStarted = false
    }
}

/** 已校验通过的完整链路 + 运行时实例 */
private data class VerifiedChain(
    val info: ResolvedChain,
    val instance: Any
)

/** 收集类及其所有父类实现的接口（直接接口优先，供 DI 服务类试探） */
private fun collectInterfaces(cls: Class<*>): List<Class<*>> {
    val out = ArrayList<Class<*>>()
    val seen = LinkedHashSet<Class<*>>()
    val queue = ArrayDeque<Class<*>>()
    queue.add(cls)
    while (!queue.isEmpty()) {
        val c = queue.removeFirst()
        for (i in c.interfaces) {
            if (seen.add(i)) {
                out.add(i)
                queue.add(i)
            }
        }
        c.superclass?.let { queue.add(it) }
    }
    return out
}

/** 在定位器类上找静态 `v(Class)`，且返回类型与期望一致 */
private fun findStaticResolver(rc: Class<*>, expectedReturn: Class<*>): java.lang.reflect.Method? =
    try {
        rc.methods.firstOrNull {
            Modifier.isStatic(it.modifiers) &&
                it.name == "v" && it.parameterTypes.size == 1 &&
                it.parameterTypes[0] == Class::class.java &&
                it.returnType == expectedReturn
        }?.apply { isAccessible = true }
    } catch (_: Throwable) {
        null
    }

/** 在 holder 上按名字找无参方法，并校验返回类型 */
private fun findZeroArgGetter(
    holderCls: Class<*>,
    name: String,
    expectedReturn: Class<*>
): java.lang.reflect.Method? =
    try {
        holderCls.methods.firstOrNull {
            it.parameterTypes.isEmpty() && it.name == name && it.returnType == expectedReturn
        }?.apply { isAccessible = true }
    } catch (_: Throwable) {
        null
    }

/** 存储类上是否存在 `(String)boolean` 的指定方法（供无强证据时安全回退） */
private fun hasBooleanStringMethod(st: Any, name: String): Boolean {
    var c: Class<*>? = st.javaClass
    while (c != null) {
        try {
            val m = c.getDeclaredMethod(name, String::class.java)
            if (m.returnType == java.lang.Boolean.TYPE) return true
        } catch (_: Throwable) {
        }
        c = c.superclass
    }
    return false
}

/** 用静态反查得到的候选组合，逐层反射验证并拿到 ConversationStorage 实例 */
private fun tryResolveChain(
    hook: ConversationGroupHook,
    loader: ClassLoader,
    plan: DynamicPlan
): VerifiedChain? {
    if (plan.holderGetters.isEmpty() || plan.resolvers.isEmpty()) return null

    // 预加载定位器及其 v(Class) 返回类型，按「返回类型是接口」优先（8.0.80 = kr0.a）
    val loadedResolvers = plan.resolvers.mapNotNull { info ->
        val rc = runCatching { Class.forName(info.className, false, loader) }.getOrNull() ?: return@mapNotNull null
        val ret = runCatching { Class.forName(info.returnType, false, loader) }.getOrNull() ?: return@mapNotNull null
        Triple(info, rc, ret)
    }
    if (loadedResolvers.isEmpty()) return null

    for (hg in plan.holderGetters) {
        val holderCls = runCatching { Class.forName(hg.holderClass, false, loader) }.getOrNull() ?: continue
        val storageCls = runCatching { Class.forName(hg.storageClass, false, loader) }.getOrNull() ?: continue
        val getter = findZeroArgGetter(holderCls, hg.getterName, storageCls) ?: continue
        val ifaces = collectInterfaces(holderCls)
        if (ifaces.isEmpty()) continue

        for ((info, rc, ret) in loadedResolvers) {
            // v(Class) 的返回类型必须能接纳 holder（8.0.80: kr0.a ⊇ lq3.c4 ⊇ h2）
            if (!ret.isAssignableFrom(holderCls)) continue
            val v = findStaticResolver(rc, ret) ?: continue

            // 从 holder 的继承链里取服务接口（如 lq3.c4），逐个传给 v(Class)
            for (iface in ifaces) {
                if (iface == ret || !ret.isAssignableFrom(iface)) continue
                val holder = try {
                    v.invoke(null, iface)
                } catch (_: Throwable) {
                    null
                } ?: continue
                if (!getter.declaringClass.isInstance(holder)) continue
                val st = try {
                    getter.invoke(holder)
                } catch (_: Throwable) {
                    null
                } ?: continue
                if (st.javaClass.name !in plan.storageClasses) continue

                // 已读方法必须绑定到这个具体存储类；无强证据时只安全回退到已知 b0
                val strong = plan.markByClass[st.javaClass.name].orEmpty()
                val marks = strong.ifEmpty {
                    if (hasBooleanStringMethod(st, MARK_READ_METHOD)) listOf(MARK_READ_METHOD) else emptyList()
                }
                if (marks.isEmpty()) {
                    hook.log("自适应已读: 拿到 ${st.javaClass.name} 但未确认已读方法，跳过")
                    continue
                }
                hook.log("ConversationStorage: 自适应 ${info.className}.v(${iface.name}) -> " +
                    "${holder.javaClass.name}.${hg.getterName}() -> ${st.javaClass.name}")
                return VerifiedChain(
                    ResolvedChain(
                        resolver = info.className,
                        service = iface.name,
                        holder = holder.javaClass.name,
                        getter = hg.getterName,
                        storage = st.javaClass.name,
                        markMethods = marks
                    ),
                    st
                )
            }
        }
    }
    return null
}

/** 收集 base.apk 与 Tinker patch dex（与 AdaptiveResolve.kt 同策略） */
private fun collectStorageDexPaths(hook: ConversationGroupHook): List<String> {
    val out = LinkedHashSet<String>()
    runCatching {
        val pkg = hook.appContext?.packageName ?: "com.tencent.mm"
        @Suppress("DEPRECATION")
        hook.appContext?.packageManager?.getApplicationInfo(pkg, 0)?.let { ai ->
            ai.sourceDir?.let { out.add(it) }
            ai.splitSourceDirs?.forEach { out.add(it) }
        }
    }
    runCatching {
        val dir = hook.appContext?.applicationInfo?.dataDir
            ?: "/data/user/0/${hook.appContext?.packageName ?: "com.tencent.mm"}"
        File("$dir/tinker")
            .listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.lastModified() }?.take(6)
            ?.forEach { patch ->
                patch.listFiles()?.filter { it.name.startsWith("dex") }?.forEach { dexDir ->
                    dexDir.listFiles()?.filter { it.name.endsWith(".apk") }?.forEach {
                        out.add(it.absolutePath)
                    }
                }
            }
    }
    return out.toList()
}

/**
 * 把单个会话标为已读（微信原生路径）。
 *
 * @param k4 会话对象，用于同步清掉内存里的未读字段 —— 原生方法只写 DB 和通知，
 *           内存对象要等微信自己重回列表才更新；清零后当前这一帧的角标就是对的。
 */
internal fun ConversationGroupHook.markTalkerRead(talker: String, k4: Any? = null): Boolean {
    val st = conversationStorage() ?: return false
    // 优先用自适应反查收敛出的强证据方法（已绑定到 st 的具体存储类）；否则沿用 8.0.79 的 b0
    val methods = resolvedChain?.markMethods?.ifEmpty { listOf(MARK_READ_METHOD) }
        ?: listOf(MARK_READ_METHOD)
    for (name in methods) {
        val ok = try {
            XposedHelpers.callMethod(st, name, talker) as? Boolean ?: false
        } catch (t: Throwable) {
            log("标记已读失败($talker, $name): ${t.javaClass.simpleName}: ${t.message}")
            false
        }
        if (!ok) continue
        if (k4 != null) {
            // 两个列都清：群消息免打扰的会话未读记在 unReadMuteCount 上
            XposedHelpers.setObjectField(k4, fieldName("unread", "field_unReadCount"), 0)
            XposedHelpers.setObjectField(k4, fieldName("unreadMute", "field_unReadMuteCount"), 0)
        }
        if (resolvedChain == null || name != MARK_READ_METHOD) {
            log("已读方法已确认: ${st.javaClass.name}.$name(String) -> true")
        }
        return true
    }
    log("标记已读失败($talker): 已尝试 ${methods.take(5)}，均未返回 true")
    return false
}

/** 把整个分组标为已读 */
internal fun ConversationGroupHook.markGroupRead(gid: String) {
    val g = sortedGroups().firstOrNull { it.id == gid } ?: return
    if (g.members.isEmpty()) {
        toast(appContext, "「${g.name}」还没有成员")
        return
    }
    if (conversationStorage() == null) {
        toast(
            appContext,
            if (dynamicResolveStarted) "正在适配当前微信版本，请稍后再点「已读」"
            else "当前微信版本暂不支持直接标记已读，请稍后重试"
        )
        return
    }
    val a = adapterRef?.get() ?: return
    val rows = legacyRows(a) ?: return

    var done = 0
    var failed = 0
    for (row in rows) {
        val k4 = XposedHelpers.getObjectField(row, "d") ?: continue
        val u = talkerOf(k4) ?: continue
        if (u !in g.members) continue
        if (unreadOf(k4) <= 0) continue
        if (markTalkerRead(u, k4)) done++ else failed++
    }
    if (done == 0) {
        // 两个入口可能各触发一次（performItemClick + 监听器包装），第二次到这里时
        // 未读已经是 0 了 —— 静默返回，不要弹「没有未读」打扰用户。
        if (failed > 0) toast(appContext, "标记已读失败，请重试")
        return
    }
    // 未读快照立刻失效：否则组行还会拿旧快照画角标
    unreadSnapshotAt = 0L
    notifyList()
    toast(
        appContext,
        buildString {
            append("已把「${g.name}」$done 个会话标为已读")
            if (failed > 0) append("，$failed 个失败")
        }
    )
    log("分组已读: ${g.name} 成功=$done 失败=$failed")
}

/**
 * 这次点击是不是落在「已读」按钮上。
 *
 * 行内按钮不挂监听（会被吃掉 DOWN、阻断滚动），统一用按下坐标命中：
 * `getLocationOnScreen` 和实际绘制同一套变换，判定必然和眼睛看到的一致。
 * 热区上下左右各外扩 6dp，小胶囊也好点。
 */
internal fun ConversationGroupHook.hitGroupReadButton(row: View?): Boolean {
    val holder = row?.tag as? FolderHolder ?: return false
    val btn = holder.readBtn
    if (btn.visibility != View.VISIBLE || btn.width <= 0 || btn.height <= 0) return false
    if (!probeFresh()) return false
    val loc = IntArray(2)
    btn.getLocationOnScreen(loc)
    val pad = dp(btn.context, 6)
    return downRawX >= loc[0] - pad &&
        downRawX <= loc[0] + btn.width + pad &&
        downRawY >= loc[1] - pad &&
        downRawY <= loc[1] + btn.height + pad
}
