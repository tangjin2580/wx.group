package io.github.wxgroup.reborn

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import io.github.wxgroup.reborn.core.GroupStore
import io.github.wxgroup.reborn.core.GroupTheme
import io.github.wxgroup.reborn.core.OnlineSignature
import io.github.wxgroup.reborn.core.RunLog

/**
 * 模块 App 的 Application：首次启动时把默认签名（8.0.78 实测）与空分组写入本应用私有目录，
 * 并把文件 chmod 为其他用户可读，以便微信进程（绕过 AppsFilter）直接读。
 *
 * 另外在冷启动时把「主题里的深浅色模式」交给 AppCompat —— 用户选了强制深色，
 * 下次打开模块 App 就应该是深色（微信里那几行收纳组则由 Hook 自己按 darkMode 取色）。
 */
class WxGroupApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // 绑定当前选中目标实例的运行日志镜像（分身与主微信互不串日志）
        RunLog.setScope(GroupStore.appScope(this))
        GroupStore.ensureDefaults(this)
        applyThemeMode()
        // 冷启动时 root 预创建跨进程镜像（运行日志 / 签名分析产物 / 分组 / 设置）。
        // 否则微信进程（Hook 侧）写不进 /data/local/tmp（该目录普通应用建不了新文件，
        // 只能覆盖已存在的 666 文件），会导致：内置分析器读不到「运行时实测」、运行日志页空白。
        // 无 root 时静默失败（不阻塞启动）；已存在则跳过 su，避免每次冷启动弹 root 授权。
        Thread({
            if (!GroupStore.mirrorsReady(this) || !RunLog.mirrorReady()) {
                GroupStore.provisionMirrorsWithRoot(this)
            }
        }, "wxgroup-provision").apply { isDaemon = true }.start()
        // 冷启动后台从仓库/镜像拉取最新微信签名：Action 更新仓库签名后，
        // 微信升级无需发新版 App 即可自动适配（失败静默，不阻塞启动）。
        OnlineSignature.syncOnStartup(this)
    }

    private fun applyThemeMode() {
        AppCompatDelegate.setDefaultNightMode(
            when (GroupStore.getSettings(this).darkMode) {
                GroupTheme.Mode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                GroupTheme.Mode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }
}
