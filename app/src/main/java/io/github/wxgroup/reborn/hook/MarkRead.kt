package io.github.wxgroup.reborn.hook

import android.view.View
import io.github.wxgroup.reborn.xp.XposedHelpers
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.lang.reflect.Modifier

/**
 * 「分组已读」—— 把某个分组里所有未读会话标为已读。
 *
 * ── 为什么不用自己改字段 ────────────────────────────────────────────
 * 未读数在微信里有两份：内存里的会话对象（`field_unReadCount`）和 rconversation 表。
 * 只改内存字段，角标当场会消失，但下一次列表刷新 / 冷启动就会从 DB 读回旧值，
 * 底部「微信」tab 的红点也不会消 —— 看起来就是「点了没用」。
 *
 * 所以走微信自己的 `ConversationStorage` 的「标为已读」方法（8.0.79 = `l4.b0(String)`）：
 * 它就是把 unReadCount / unReadMuteCount / atCount / UnReadInvite 四个列清零并写库，
 * 然后通知存储观察者。会话列表长按 →「标为已读」调用的就是它，
 * 所以行为和用户手动操作**完全一致**，顺带满足「其它端同步已读」。
 *
 * ── 为什么必须自适应 ───────────────────────────────────────────────────
 * DI 定位器 / 服务类 / 存储类 / 已读方法名全是混淆名，微信每次更新都会重排：
 *     8.0.80（3204，本次实测）：fr0.j1.v(lq3.c4) → h2 → Kj() → m4.b0
 *     3200 渠道包（8.0.79）：pp0.i1.v(po3.c4) → h2 → Bj() → l4.b0
 *     稳定包 / 补丁包（8.0.78/79）：gp0.j1.v(tn3.c4) → h2 → ej() → l4.b0
 *     base.apk：pq0.i1.v(mp3.c4) → h2 → Bj() → l4.b0
 * 硬编码候选一过时，整条链就断，表现为「当前微信版本不支持直接标记已读」。
 *
 * 所以这里改成两级：
 *   1. **快速路径**：沿用已知 DI 候选（老版本零开销，行为与之前完全一致）；
 *   2. **自适应兜底**：快速路径全落空时，后台用 DexKit 扫 base.apk + Tinker patch dex，
 *      以**不参与混淆的日志 tag「MicroMsg.ConversationStorage」**锚定存储类，
 *      再按结构特征反查「无参返回存储类的 holder」「static v(Class) 的 DI 定位器」
 *      以及「方法体内出现 unReadCount 的 boolean(String)」已读方法，
 *      最后在运行时反射校验并拿实例。
 *      解析成功会把完整链路打进日志，方便日后把新版本候选固化回快速路径。
 *
 * 自适应结果缓存在 [storageRef] / [resolvedMarkMethods]，一次进程生命周期只扫一次。
 */
private const val STORAGE_HOLDER_LEGACY = "com.tencent.mm.model.c"
private const val MARK_READ_METHOD = "b0"

/** 微信 ConversationStorage 内部固定的日志 TAG —— 字符串常量，不参与混淆，是最稳的锚点 */
private const val STORAGE_LOG_TAG = "MicroMsg.ConversationStorage"

/** 已知 DI 定位器候选（8.0.78~8.0.80 实测；仅用于快速路径） */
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

/**
 * 自适应反查的中间结论（只由后台线程构造，主线程只读）。
 *
 * @property storageClasses 含 [STORAGE_LOG_TAG] 的类名；优先 com.tencent.mm.storage 包
 * @property confidentMark  强证据已读方法（方法体含 "unReadCount" 的 boolean(String)）
 * @property weakMark       弱证据候选（存储类里所有 boolean(String)；仅打日志，不盲调）
 * @property holderGetters  「无参 + 返回存储类」的方法：(声明类, 方法名)
 * @property resolvers      「static v(Class)」的 DI 定位器候选类名
 */
private data class DynamicPlan(
    val storageClasses: List<String> = emptyList(),
    val confidentMark: List<String> = emptyList(),
    val weakMark: List<String> = emptyList(),
    val holderGetters: List<Pair<String, String>> = emptyList(),
    val resolvers: List<String> = emptyList()
)

/** 后台自适应反查是否已启动；成功拿到实例后置 false */
@Volatile
private var dynamicResolveStarted = false

/**
 * 自适应反查确认的已读方法候选（按可信度排序）；空 = 沿用 [MARK_READ_METHOD]。
 * 只装强证据候选，避免盲试存储类里「删除会话」等同样返回 boolean(String) 的方法。
 */
@Volatile
private var resolvedMarkMethods: List<String> = emptyList()

/**
 * 取微信 ConversationStorage 实例；拿不到返回 null。
 *
 * 解析顺序：
 *   1. 已知 DI 快速路径：`<resolver>.v(<foundation service>)` → h2 → `Bj()` / `ej()`
 *   2. 老版本兜底：`com.tencent.mm.model.c.Yp()`（6.x/7.x 的写法）
 *   3. 新版本自适应：后台 DexKit 结构反查 + 运行时反射校验（首次可能需等几秒）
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

/** 在微信的 DI 定位器上找 `static v(Class)` */
private fun findClassResolver(rc: Class<*>): java.lang.reflect.Method? {
    val candidates = try {
        rc.methods.toList() + rc.declaredMethods.toList()
    } catch (t: Throwable) {
        return null
    }
    val m = candidates.firstOrNull {
        it.name == "v" && it.parameterTypes.size == 1 && it.parameterTypes[0] == Class::class.java
    } ?: return null
    m.isAccessible = true
    return m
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
 * 启动后台反查。只跑一次；扫完自动把 [storageRef] 与 [resolvedMarkMethods] 填好，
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
        val markByName = LinkedHashSet<String>()
        val markWithUnread = LinkedHashSet<String>()
        val holderGetters = LinkedHashMap<String, String>() // holderClass -> getterName
        val resolvers = LinkedHashSet<String>()

        for (path in apkPaths) {
            try {
                DexKitBridge.create(path)?.use { bridge ->
                    // ① 存储类：按不混淆的日志 TAG 锚定
                    bridge.findClass {
                        searchPackages("com.tencent.mm")
                        matcher { usingStrings(STORAGE_LOG_TAG) }
                    }.forEach { storageClasses.add(it.name) }

                    // ② 已读方法候选：存储类里所有 boolean(String)
                    //    （先按包粗筛，运行时再用 storageClasses 过滤，避免 API 差异）
                    val pkgs = storageClasses
                        .mapNotNull { it.substringBeforeLast('.').takeIf { p -> p.startsWith("com.tencent.mm") } }
                        .distinct()
                    for (pkg in pkgs) {
                        bridge.findMethod {
                            searchPackages(pkg)
                            matcher {
                                paramTypes("java.lang.String")
                                returnType = "boolean"
                            }
                        }.forEach { m ->
                            if (m.declaredClassName in storageClasses) markByName.add(m.name)
                        }
                    }

                    // ③ 强证据：方法体内出现 "unReadCount" 的 boolean(String)
                    bridge.findMethod {
                        searchPackages("com.tencent.mm")
                        matcher {
                            paramTypes("java.lang.String")
                            returnType = "boolean"
                            usingStrings("unReadCount")
                        }
                    }.forEach { m ->
                        if (m.declaredClassName in storageClasses) markWithUnread.add(m.name)
                    }

                    // ④ holder getter：无参 + 返回存储类
                    for (sc in storageClasses) {
                        bridge.findMethod {
                            searchPackages("com.tencent.mm")
                            matcher {
                                paramTypes()
                                returnType = sc
                            }
                        }.forEach { m ->
                            if (m.declaredClassName.startsWith("com.tencent.mm")) {
                                holderGetters.putIfAbsent(m.declaredClassName, m.name)
                            }
                        }
                    }

                    // ⑤ DI 定位器：static v(Class)
                    //    ⚠️ 不能限定 com.tencent.mm 包 —— 8.0.80 的定位器是 fr0.j1，
                    //    混淆顶层包名每版都会变，必须全 dex 搜，靠运行时返回类型校验裁决。
                    bridge.findMethod {
                        matcher {
                            name = "v"
                            paramTypes("java.lang.Class")
                        }
                    }.forEach { resolvers.add(it.declaredClassName) }
                }
            } catch (t: Throwable) {
                hook.log("自适应已读: 扫描 $path 失败: ${t.javaClass.simpleName}: ${t.message}")
            }
        }

        // 存储类按「com.tencent.mm.storage 包优先」排序，避免命中同字符串的日志包装类
        val sortedStorage = storageClasses.sortedWith(
            compareBy(
                { !it.startsWith("com.tencent.mm.storage.") },
                { it.length }
            )
        )
        // 已读方法按可信度排序：有 unReadCount 字符串 > b0 > 名字含 read > 其它
        fun rank(names: Collection<String>) = names.sortedWith(
            compareBy(
                { !markWithUnread.contains(it) },
                { it != MARK_READ_METHOD },
                { !it.contains("read", ignoreCase = true) },
                { it }
            )
        )
        val confident = rank(markWithUnread)
        val weak = rank(markByName)
        val plan = DynamicPlan(
            storageClasses = sortedStorage,
            confidentMark = confident,
            weakMark = weak,
            holderGetters = holderGetters.toList(),
            resolvers = resolvers.toList()
        )
        hook.log(
            "自适应已读: 静态反查 storage=${sortedStorage.take(5)} " +
                "confidentMark=${confident.take(8)} weakMark=${weak.take(8)} " +
                "holderGetters=${holderGetters.size} resolvers=${resolvers.size}"
        )

        // ⑥ 运行时反射校验：用 DI 定位器真拿到 holder → storage 实例
        val st = tryResolveStorage(hook, loader, plan)
        if (st != null) {
            hook.storageRef = st
            // 只有强证据才允许自动调用；弱候选只记日志，不盲试未知 boolean(String) 方法
            if (confident.isNotEmpty()) resolvedMarkMethods = confident
            storageResolveFailedAt = 0L
            dynamicResolveStarted = false
            hook.log(
                "ConversationStorage 自适应就绪: ${st.javaClass.name}, " +
                    "已读方法=${if (confident.isNotEmpty()) confident.take(5) else "沿用 $MARK_READ_METHOD"}（点「已读」即生效）"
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

/** 收集 base.apk 与 Tinker patch dex（与 AdaptiveResolve.kt 同策略） */
private fun collectStorageDexPaths(hook: ConversationGroupHook): List<String> {
    val out = LinkedHashSet<String>()
    runCatching {
        @Suppress("DEPRECATION")
        hook.appContext?.packageManager?.getApplicationInfo("com.tencent.mm", 0)?.let { ai ->
            ai.sourceDir?.let { out.add(it) }
            ai.splitSourceDirs?.forEach { out.add(it) }
        }
    }
    runCatching {
        File("/data/user/0/com.tencent.mm/tinker")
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

/** 用静态反查得到的候选组合，反射验证并拿到 ConversationStorage 实例 */
private fun tryResolveStorage(
    hook: ConversationGroupHook,
    loader: ClassLoader,
    plan: DynamicPlan
): Any? {
    if (plan.holderGetters.isEmpty() || plan.resolvers.isEmpty()) return null
    for ((holderClassName, getterName) in plan.holderGetters) {
        val holderCls = try {
            Class.forName(holderClassName, false, loader)
        } catch (t: Throwable) {
            continue
        }
        val getter = holderCls.methods.firstOrNull {
            it.parameterTypes.isEmpty() && it.name == getterName
        } ?: continue
        if (getter.returnType.name !in plan.storageClasses) continue

        for (r in plan.resolvers) {
            val rc = try {
                Class.forName(r, false, loader)
            } catch (t: Throwable) {
                continue
            }
            val v = findClassResolver(rc) ?: continue
            if (!Modifier.isStatic(v.modifiers)) continue
            // v(Class) 的返回类型应是 holder 本身 / 父类 / 实现的接口
            val compatible = v.returnType.isAssignableFrom(holderCls) ||
                holderCls.isAssignableFrom(v.returnType)
            if (!compatible) continue
            val serviceCls = v.parameterTypes[0]
            val holder = try {
                v.invoke(null, serviceCls)
            } catch (t: Throwable) {
                null
            } ?: continue
            val st = try {
                getter.isAccessible = true
                getter.invoke(holder)
            } catch (t: Throwable) {
                null
            }
            if (st != null && st.javaClass.name in plan.storageClasses) {
                hook.log("ConversationStorage: 自适应 $r.v(${serviceCls.name}) -> " +
                    "${holder.javaClass.name}.$getterName() -> ${st.javaClass.name}")
                return st
            }
        }
    }
    return null
}

/**
 * 把单个会话标为已读（微信原生路径）。
 *
 * @param k4 会话对象，用于同步清掉内存里的未读字段 —— 原生方法只写 DB 和通知，
 *           内存对象要等微信自己重回列表才更新；清零后当前这一帧的角标就是对的。
 */
internal fun ConversationGroupHook.markTalkerRead(talker: String, k4: Any? = null): Boolean {
    val st = conversationStorage() ?: return false
    // 优先用自适应反查收敛出的强证据方法名；未收敛时沿用 8.0.79 的 b0
    val methods = resolvedMarkMethods.ifEmpty { listOf(MARK_READ_METHOD) }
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
        if (resolvedMarkMethods.isEmpty() || name != MARK_READ_METHOD) {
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
            else "当前微信版本暂不支持直接标记已读（自适应解析中）"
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
