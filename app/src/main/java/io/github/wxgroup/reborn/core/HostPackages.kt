package io.github.wxgroup.reborn.core

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import java.util.Locale

/**
 * 微信宿主包识别与目标实例选择（分身 / 改包名 / 多用户通用适配）。
 *
 * 为什么需要它：
 *   - 早期版本把包名与私有目录写死为 `com.tencent.mm`，系统分身、应用双开、
 *     改包名分身、虚拟空间里的微信全都被入口直接拦掉；
 *   - 分身与主微信可能同时运行，数据（分组、偏好、签名、运行日志）必须按宿主隔离，
 *     否则一边改设置另一边跟着变，甚至整份分组互相覆盖。
 *
 * 「宿主作用域（scope）」是全局唯一的数据分区键：
 *   - 主用户官方微信：`com.tencent.mm`（保留旧键，旧安装的数据无缝继承）
 *   - 多用户分身（小米/华为/OPPO/vivo 的应用分身常见形态）：`u10_com.tencent.mm`
 *   - 改包名分身：`com.tencent.mm.clone` / 用户手动填入的包名
 *
 * 模块 App 通过 [selected] 选择当前配置的目标实例；微信 Hook 侧通过 [scopeOf]
 * 从自身 Context 反推作用域，两边用同一个键读写各自的镜像与私有目录。
 *
 * ⚠️ 刻意只用公开 API：`UserHandle.of` / `getUserId` / `getInstalledPackagesAsUser`
 * 都是隐藏 API，在 Android 14+ 会被限制；跨用户查询统一走
 * [Context.createPackageContextAsUser] 拿到该用户下本模块的 Context。
 */
object HostPackages {

    const val OFFICIAL_WECHAT = "com.tencent.mm"

    private const val TAG = "WxHostPackages"
    /** 目标实例选择独立存一份，避免随目标切换的分组/签名 prefs 被一起切走 */
    private const val HOST_PREFS = "wxgroup_host"
    private const val KEY_PKG = "target_package"
    private const val KEY_USER = "target_user"
    /** Android uid 中每个用户占用的编号区间（与 UserHandle.getUserId(uid) 等价） */
    private const val PER_USER_RANGE = 100_000

    /** 一个可被配置的微信实例 */
    data class Target(
        val pkg: String,
        val user: Int = 0,
        val label: String = pkg
    ) {
        /** 数据分区键；主用户官方包刻意沿用 legacy 值以兼容旧数据 */
        val scope: String
            get() = if (user == 0) pkg else "u${user}_$pkg"

        val displayName: String
            get() = if (user == 0) label else "$label（用户 $user）"
    }

    /**
     * 包名形态判定：只用于「枚举候选」和「Provider 放行」，
     * 绝不作为 Hook 入口的唯一依据（入口还要看微信类结构，见 [isWeChatHost]）。
     */
    fun isWeChatFamily(pkg: String): Boolean {
        val p = pkg.lowercase(Locale.US)
        return p == OFFICIAL_WECHAT ||
            p.startsWith("$OFFICIAL_WECHAT.") ||
            p.startsWith("${OFFICIAL_WECHAT}_") ||
            p.contains("wechat") ||
            p.contains("weixin")
    }

    /**
     * Hook 入口判定：按微信稳定类结构确认，而非只靠包名。
     * 这样改了包名但保留 `com.tencent.mm.*` 类结构的分身也能被识别；
     * 同名但完全不是微信的壳应用则不会被误挂。
     */
    fun isWeChatHost(pkg: String, loader: ClassLoader?): Boolean {
        if (loader == null) return false
        val markers = arrayOf(
            "com.tencent.mm.ui.LauncherUI",
            "com.tencent.mm.ui.conversation.ConversationListView",
            "com.tencent.mm.app.Application"
        )
        val structural = markers.any { hasClass(it, loader) }
        return structural || isWeChatFamily(pkg)
    }

    private fun hasClass(name: String, loader: ClassLoader): Boolean = try {
        Class.forName(name, false, loader) != null
    } catch (_: Throwable) {
        false
    }

    /** 由 UserHandle 反推用户 id（隐藏 API getIdentifier 反射 + toString 兜底） */
    private fun userIdOf(handle: UserHandle): Int = try {
        UserHandle::class.java.getMethod("getIdentifier").invoke(handle) as Int
    } catch (_: Throwable) {
        handle.toString().substringAfter("UserHandle{").substringBefore("}")
            .toIntOrNull() ?: 0
    }

    /** 由 [Binder.getCallingUid] 反推调用方用户 id（Provider 用来隔离多用户调用） */
    fun userIdOfUid(uid: Int): Int = uid / PER_USER_RANGE

    /** 拿到指定用户下「本模块」的 Context（跨用户查询走反射调用隐藏 API，失败静默降级） */
    fun contextForUser(ctx: Context, userId: Int): Context? {
        if (userId == 0) return ctx
        val um = ctx.getSystemService(Context.USER_SERVICE) as? UserManager ?: return null
        val handle = um.userProfiles.firstOrNull { userIdOf(it) == userId } ?: return null
        return runCatching {
            val m = Context::class.java.getMethod(
                "createPackageContextAsUser",
                String::class.java, Int::class.javaPrimitiveType, UserHandle::class.java
            )
            m.invoke(ctx, ctx.packageName, 0, handle) as Context
        }.onFailure { Log.w(TAG, "获取用户 $userId 的 Context 失败: ${it.message}") }.getOrNull()
    }

    /** 取目标实例的 ApplicationInfo（支持多用户） */
    fun applicationInfoOf(target: Target, ctx: Context): ApplicationInfo? {
        val userCtx = contextForUser(ctx, target.user) ?: return null
        @Suppress("DEPRECATION")
        return userCtx.packageManager.getApplicationInfo(target.pkg, 0)
    }

    /**
     * 枚举设备上所有微信实例（跨用户 + 改包名分身）。
     * 需要 QUERY_ALL_PACKAGES 权限（见 AndroidManifest.xml）才能看到其它用户的包。
     */
    fun candidates(ctx: Context): List<Target> {
        val out = LinkedHashMap<String, Target>()
        val um = ctx.getSystemService(Context.USER_SERVICE) as? UserManager
        val profiles = runCatching { um?.userProfiles }.getOrNull().orEmpty()
        for (handle in profiles) {
            val userId = userIdOf(handle)
            val userCtx = runCatching {
                val m = Context::class.java.getMethod(
                    "createPackageContextAsUser",
                    String::class.java, Int::class.javaPrimitiveType, UserHandle::class.java
                )
                m.invoke(ctx, ctx.packageName, 0, handle) as Context
            }.getOrDefault(ctx)
            val pm = userCtx.packageManager
            val infos = try {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(0)
            } catch (t: Throwable) {
                Log.w(TAG, "枚举用户 $userId 的已安装包失败: ${t.message}")
                emptyList()
            }
            for (pi in infos) {
                if (!isWeChatFamily(pi.packageName)) continue
                val label = runCatching {
                    pi.applicationInfo?.loadLabel(pm)?.toString() ?: pi.packageName
                }.getOrDefault(pi.packageName)
                val target = Target(pi.packageName, userId, label)
                out[target.scope] = target
            }
        }
        return out.values.sortedWith(
            compareByDescending<Target> { it.pkg == OFFICIAL_WECHAT }
                .thenBy { it.user }
                .thenBy { it.pkg }
        )
    }

    /** 当前选中的目标实例；未选择时默认主用户官方微信 */
    fun selected(ctx: Context): Target {
        val p = ctx.getSharedPreferences(HOST_PREFS, Context.MODE_PRIVATE)
        val pkg = p.getString(KEY_PKG, "").orEmpty().ifBlank { OFFICIAL_WECHAT }
        val user = p.getInt(KEY_USER, 0).coerceAtLeast(0)
        val label = runCatching {
            val pm = contextForUser(ctx, user)?.packageManager ?: ctx.packageManager
            applicationInfoOf(Target(pkg, user), ctx)?.loadLabel(pm)?.toString() ?: pkg
        }.getOrDefault(pkg)
        return Target(pkg, user, label)
    }

    /** 持久化用户选择的目标实例 */
    fun select(ctx: Context, pkg: String, user: Int = 0) {
        ctx.getSharedPreferences(HOST_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PKG, pkg.trim())
            .putInt(KEY_USER, user.coerceAtLeast(0))
            .apply()
        Log.i(TAG, "目标微信实例已切换: $pkg (user=$user)")
    }

    /**
     * Hook 侧从自身 Context 反推作用域。
     * 通过 dataDir 里的 `/data/user/<uid>/` 识别多用户分身，避免主微信与分身共用镜像。
     */
    fun scopeOf(context: Context): String {
        val pkg = context.packageName
        val dir = context.applicationInfo?.dataDir.orEmpty()
        val user = USER_DIR_RE.find(dir)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return Target(pkg, user).scope
    }

    /** 由作用域还原目标（用于 Provider 校验请求的作用域是否属于调用方） */
    fun targetOfScope(scope: String?): Target? {
        if (scope.isNullOrBlank()) return null
        val m = SCOPE_RE.matchEntire(scope) ?: return null
        val user = m.groupValues[1].removePrefix("u").toIntOrNull() ?: 0
        return Target(m.groupValues[2], user)
    }

    /** App 侧把选中实例的包名与版本读出来（支持多用户） */
    fun versionOf(target: Target, ctx: Context): String? = try {
        val userCtx = contextForUser(ctx, target.user) ?: return null
        @Suppress("DEPRECATION")
        userCtx.packageManager.getPackageInfo(target.pkg, 0).versionName
    } catch (_: Throwable) {
        null
    }

    private val USER_DIR_RE = Regex("/data/user/(\\d+)/")
    private val SCOPE_RE = Regex("^(?:(u\\d+)_)?([a-zA-Z0-9_.]+)$")
}
