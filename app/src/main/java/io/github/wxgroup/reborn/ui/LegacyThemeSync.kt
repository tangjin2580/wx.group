package io.github.wxgroup.reborn.ui

import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import io.github.wxgroup.reborn.core.GroupStore
import io.github.wxgroup.reborn.core.GroupTheme

/**
 * 遗留（XML + AppCompat）页面的深浅色同步。
 *
 * ── 为什么需要它 ──
 * Compose 主界面用的是模块自己的 `settings.darkMode`（可强制浅/深），
 * 但分组管理、签名配置、运行日志、分组排序、旧设置页仍是 AppCompat + XML，
 * 只跟随**系统** uiMode。于是「模块里选了深色、系统还是浅色」时，
 * 一进这些页面就是白底白字/刺眼白页 —— 用户报的「白底残留」就是这个。
 *
 * ── 为什么用 localNightMode 而不是 setDefaultNightMode ──
 * `setDefaultNightMode` 是**进程级**的：一改就会把后面的 Compose 主界面
 * 一起重建（闪一下、丢滚动位置）。`delegate.localNightMode` 只作用于
 * 当前 Activity，改完只重建自己，主界面完全不受影响。
 *
 * ⚠️ 必须在 `super.onCreate()` **之前**调用：AppCompat 在 onCreate 里
 * 才决定用哪套配置；之后设置会触发一次额外 recreate（闪两下）。
 */
object LegacyThemeSync {

    /** 按模块设置把「本 Activity」切到对应深浅色 */
    fun applyNightMode(activity: AppCompatActivity) {
        val want = runCatching {
            when (GroupStore.getSettings(activity).darkMode) {
                GroupTheme.Mode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                GroupTheme.Mode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        }.getOrElse { AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM }

        // 相同值直接跳过：否则每次 onCreate 都可能引起一次无谓重建
        if (activity.delegate.localNightMode != want) {
            activity.delegate.localNightMode = want
        }
    }
}
