package io.github.wxgroup.reborn.core

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 从 GitHub 仓库 / 镜像静默拉取最新微信签名。
 *
 * 闭环：`.github/workflows/auto-signature.yml` 每周拉取微信官网最新 APK、
 * 用 DexKit 静态反查并提交 `app/src/main/assets/wechat_signatures.json` 到 main；
 * 本类在模块 App 冷启动后台拉取该文件（多源回退），版本/revision 更高时
 * 落到本地 SharedPreferences 并镜像给微信进程 —— 微信更新后无需发新版 App。
 *
 * 安全策略：
 *   - 只在「在线 revision 更高」或「在线版本正好匹配已装微信且本地版本不匹配」时更新；
 *   - 必须带 wechatVersion 与 methods 字段才认，避免把错误页/HTML 写进配置；
 *   - 6 小时内只检查一次，失败静默，不阻塞启动，也不覆盖用户手改的高 revision 签名。
 */
object OnlineSignature {

    private const val TAG = "WgOnlineSig"
    private const val KEY_LAST_CHECK = "online_sig_last_check"
    private const val CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000

    /** 在线签名源：url + 可选 Basic 认证（私有 WebDAV 用），按国内可达性排序 */
    data class Source(val url: String, val user: String? = null, val pass: String? = null)

    val sources = listOf(
        // ⚠️ 该 WebDAV 账号凭据随 APK 公开，服务端须锁定在 /wxgroup 目录内；
        //    改密码需同步本文件、GitHub Secrets 与服务端。
        Source(
            "https://r2pan.us.ci/webdav/wxgroup/wechat_signatures.json",
            user = "webdav",
            pass = "a.123456"
        ),
        Source("https://cdn.jsdelivr.net/gh/tangjin2580/wx.group@main/app/src/main/assets/wechat_signatures.json"),
        Source("https://api.github.com/repos/tangjin2580/wx.group/contents/app/src/main/assets/wechat_signatures.json"),
        Source("https://raw.githubusercontent.com/tangjin2580/wx.group/main/app/src/main/assets/wechat_signatures.json")
    )

    /** App 冷启动后台静默同步（失败完全静默，不影响任何功能） */
    fun syncOnStartup(ctx: Context) {
        Thread({
            try {
                val p = GroupStore.prefs(ctx)
                val last = p.getLong(KEY_LAST_CHECK, 0L)
                if (System.currentTimeMillis() - last < CHECK_INTERVAL_MS) return@Thread
                p.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()

                val (text, errors) = fetchFromNetwork()
                if (text == null) {
                    Log.i(TAG, "在线签名拉取失败（静默忽略）: ${errors.joinToString("; ")}")
                    return@Thread
                }
                val applied = applyFetched(ctx, text)
                Log.i(TAG, "在线签名检查完成: applied=$applied version=${JSONObject(text).optString("wechatVersion")}")
            } catch (t: Throwable) {
                Log.i(TAG, "在线签名同步异常（静默忽略）: ${t.message}")
            }
        }, "wxgroup-online-sig").apply { isDaemon = true }.start()
    }

    /**
     * 逐个源拉取在线签名原文，任一成功即止。
     * 返回 Pair(文本, 失败原因列表)；调用方负责校验 JSON。
     */
    fun fetchFromNetwork(): Pair<String?, List<String>> {
        var text: String? = null
        val errors = ArrayList<String>()
        for (src in sources) {
            val host = runCatching { URL(src.url).host }.getOrDefault(src.url)
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(src.url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("User-Agent", "wxgroup-reborn-signatures")
                    if (src.user != null) {
                        val token = Base64.encodeToString(
                            "${src.user}:${src.pass}".toByteArray(),
                            Base64.NO_WRAP
                        )
                        setRequestProperty("Authorization", "Basic $token")
                    }
                    // GitHub API contents：raw media type 直接拿到文件原文
                    if (host == "api.github.com") {
                        setRequestProperty("Accept", "application/vnd.github.raw")
                    }
                }
                val code = conn.responseCode
                if (code == HttpURLConnection.HTTP_OK) {
                    text = conn.inputStream.bufferedReader().use { it.readText() }
                } else {
                    errors.add("$host HTTP $code")
                }
            } catch (t: Throwable) {
                errors.add("$host ${t.message ?: t.javaClass.simpleName}")
            } finally {
                conn?.disconnect()
            }
            if (text != null) break
        }
        return text to errors
    }

    /** 校验在线签名 JSON 是否可用 */
    fun isValidSignature(text: String): Boolean = try {
        val root = JSONObject(text)
        root.has("methods") && root.optString("wechatVersion", "").isNotBlank()
    } catch (_: Throwable) {
        false
    }

    /**
     * 把拉取到的签名应用到本地（仅在更安全/更新时落盘）。
     * 返回是否真的更新了本地签名。
     */
    fun applyFetched(ctx: Context, text: String): Boolean {
        if (!isValidSignature(text)) return false
        val newRoot = JSONObject(text)
        val newVer = newRoot.optString("wechatVersion", "")
        val newRev = newRoot.optInt("revision", 0)
        val curText = GroupStore.effectiveSignatureJson(ctx)
        val curRoot = curText?.let { runCatching { JSONObject(it) }.getOrNull() }
        val curVer = curRoot?.optString("wechatVersion", "").orEmpty()
        val curRev = curRoot?.optInt("revision", 0) ?: 0
        val installed = GroupStore.installedWechatVersion(ctx)

        // 防降级：新 revision 必须更高；或者新版本正好匹配已装微信而当前不匹配。
        val versionFix = installed != null && newVer == installed && curVer != installed
        if (newRev <= curRev && !versionFix) {
            Log.i(TAG, "在线签名未更新: 本地 revision=$curRev($curVer) 在线 revision=$newRev($newVer)")
            return false
        }
        val ok = GroupStore.saveSignature(ctx, text)
        if (!ok) return false
        // 只有在线版本与已装目标微信一致时才镜像给微信进程，避免旧版本镜像污染
        if (installed != null && newVer == installed) {
            GroupStore.mirrorSignatureToTmp(text, GroupStore.appScope(ctx))
        }
        Log.i(TAG, "在线签名已应用: $curRev($curVer) -> $newRev($newVer), 已装微信=$installed")
        return true
    }
}
