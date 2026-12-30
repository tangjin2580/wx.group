package io.github.wxgroup.reborn.core

import android.app.ActivityManager
import android.content.Context

/**
 * 强制停止目标微信实例（主微信 / 多用户分身 / 改包名分身）。
 *
 * 改完签名/分组后重启微信才生效，这个能力就是干这个的。
 *
 * `am force-stop` 需要系统级 FORCE_STOP_PACKAGES 权限（普通 App 拿不到），
 * 所以 root 设备上走 `su` 提权；没 root 时退化为 killBackgroundProcesses
 * （只对后台进程有效，前台微信杀不掉，调用方需要如实提示）。
 *
 * 旧版 SettingsActivity 与新版 Compose 设置页共用这一个实现。
 */
object WeChatKiller {

    const val WECHAT_PACKAGE = HostPackages.OFFICIAL_WECHAT

    /**
     * 尝试强杀目标微信。**不要在 UI 线程调用**（`su` 要等 root 管理器授权，会 ANR）。
     *
     * @param target 目标实例，默认取模块 App 当前选中的微信
     * @return true = su 提权成功杀掉了进程；false = 提权失败（已尝试后台兜底）
     */
    @JvmOverloads
    fun forceStop(
        context: Context,
        target: HostPackages.Target = HostPackages.selected(context)
    ): Boolean {
        val cmd = if (target.user == 0) {
            "am force-stop ${target.pkg}"
        } else {
            "am force-stop --user ${target.user} ${target.pkg}"
        }
        val killedBySu = try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            p.outputStream.close()
            // su 等 root 授权最多 8s；兼容 API 24/25（无 waitFor(timeout)）
            io.github.wxgroup.reborn.util.ProcessCompat.waitForSuccess(p, 8_000L)
        } catch (_: Throwable) {
            false
        }
        // 兜底：即便没有 root，也尝试按后台进程方式杀掉（对前台微信无效，但无害）
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        try {
            @Suppress("DEPRECATION")
            am?.killBackgroundProcesses(target.pkg)
        } catch (_: Throwable) {
        }
        return killedBySu
    }
}
