package io.github.wxgroup.reborn.util

import android.os.Build
import android.os.SystemClock
import java.util.concurrent.TimeUnit

/**
 * `Process.waitFor(timeout, unit)` 是 API 26 才有的；本模块 minSdk=24。
 * API 24/25 上用轮询 exitValue 实现等价的超时语义，避免 `su` 卡住时永久阻塞。
 */
object ProcessCompat {

    /** @return true = 进程在超时内退出；false = 超时（调用方决定是否 destroy） */
    fun waitFor(process: Process, timeoutMs: Long): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        }
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            try {
                process.exitValue()
                return true
            } catch (_: IllegalThreadStateException) {
                // 仍在运行
            }
            val left = deadline - SystemClock.uptimeMillis()
            if (left <= 0) return false
            Thread.sleep(minOf(left, 50L))
        }
    }

    /** 超时内退出且退出码为 0；超时会 destroy 进程 */
    fun waitForSuccess(process: Process, timeoutMs: Long): Boolean {
        val exited = waitFor(process, timeoutMs)
        if (!exited) {
            runCatching { process.destroy() }
            return false
        }
        return runCatching { process.exitValue() == 0 }.getOrDefault(false)
    }
}
