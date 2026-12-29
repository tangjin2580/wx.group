package io.github.wxgroup.reborn.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import io.github.wxgroup.reborn.R
import io.github.wxgroup.reborn.core.GroupStore
import io.github.wxgroup.reborn.core.OnlineSignature
import org.json.JSONObject

/**
 * 微信签名配置页。
 *
 * 签名获取的三条路（从省事到折腾）：
 *   1. **内置**：APK 的 res/raw/wechat_signatures.json（随版本发布，hook 端默认就用它，
 *      正常情况下这个页面什么都不用改）。状态行会显示「微信版本 vs 内置签名版本」是否匹配。
 *   2. **在线**：从 GitHub 仓库拉最新的 wechat_signatures.json —— 适配新微信时
 *      只需要更新仓库文件，不用发新版 App。
 *   3. **手动**：自己用 jadx 逆向对应版本微信，把类/方法签名填进编辑器。
 *
 * 「填充内置」「在线获取」都只落到编辑器，不直接保存 —— 用户确认无误再点保存。
 */
class SignatureActivity : AppCompatActivity() {

    private lateinit var etJson: EditText
    private lateinit var tvStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        // 进页面之前先把本页深浅色对齐模块设置（只影响本 Activity）
        LegacyThemeSync.applyNightMode(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_signature)
        title = getString(R.string.signature_title)

        etJson = findViewById(R.id.et_json)
        tvStatus = findViewById(R.id.tv_status)

        // 优先显示已保存的，否则显示内置默认
        val saved = GroupStore.getSignatures(this)
        etJson.setText(saved?.toJson()?.toString(2) ?: GroupStore.defaultSignatureJson())

        refreshStatus()

        findViewById<Button>(R.id.btn_save).setOnClickListener { save() }
        findViewById<Button>(R.id.btn_reset).setOnClickListener { reset() }
        findViewById<Button>(R.id.btn_bundled).setOnClickListener { fillBundled() }
        findViewById<Button>(R.id.btn_fetch).setOnClickListener { fetchOnline() }
    }

    /** 刷新顶部状态行：已装微信版本 vs 内置签名版本 */
    private fun refreshStatus() {
        val wechat = GroupStore.installedWechatVersion(this)
        val bundled = GroupStore.bundledSignatureVersion()
        tvStatus.text = if (wechat == null) {
            getString(R.string.signature_status_mismatch, "未安装", bundled.ifEmpty { "无" })
        } else if (wechat == bundled) {
            getString(R.string.signature_status_match, wechat, bundled)
        } else {
            getString(R.string.signature_status_mismatch, wechat, bundled.ifEmpty { "无" })
        }
    }

    /** 一键填入 APK 内置签名（不自动保存，让用户确认后再点保存） */
    private fun fillBundled() {
        val json = GroupStore.defaultSignatureJson()
        if (json == null) {
            Toast.makeText(this, R.string.signature_fetch_fail, Toast.LENGTH_SHORT).show()
            return
        }
        etJson.setText(json)
        Toast.makeText(this, R.string.signature_fill_done, Toast.LENGTH_LONG).show()
    }

    /**
     * 从 GitHub 仓库拉最新签名（适配新微信无需发版）。网络请求放后台线程。
     * 三级源逐个回退，任一成功即止；全失败时把每个源的失败原因汇总提示。
     */
    private fun fetchOnline() {
        Toast.makeText(this, R.string.update_checking, Toast.LENGTH_SHORT).show()
        Thread {
            val (text, errors) = OnlineSignature.fetchFromNetwork()
            android.util.Log.i("WgSigFetch", "fetchOnline: ok=${text != null} errors=$errors")
            Handler(Looper.getMainLooper()).post {
                val json = text
                when {
                    // 校验：必须是合法 JSON 且带 methods 字段，避免把错误页存进配置
                    json != null && OnlineSignature.isValidSignature(json) -> {
                        etJson.setText(json)
                        val v = JSONObject(json).optString("wechatVersion", "?")
                        Toast.makeText(
                            this, getString(R.string.signature_fetch_ok, v), Toast.LENGTH_LONG
                        ).show()
                    }
                    else -> Toast.makeText(
                        this,
                        getString(R.string.signature_fetch_fail, errors.joinToString("; ")),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    private fun save() {
        val text = etJson.text.toString()
        if (!isValidJson(text)) {
            Toast.makeText(this, R.string.signature_bad_json, Toast.LENGTH_SHORT).show()
            return
        }
        val ok = GroupStore.saveSignature(this, text)
        Toast.makeText(this, if (ok) R.string.signature_saved else R.string.signature_bad_json, Toast.LENGTH_SHORT).show()
    }

    private fun reset() {
        GroupStore.resetSignature(this)
        etJson.setText(GroupStore.defaultSignatureJson())
        Toast.makeText(this, R.string.signature_saved, Toast.LENGTH_SHORT).show()
    }

    private fun isValidJson(text: String): Boolean = try {
        JSONObject(text); true
    } catch (t: Throwable) {
        false
    }
}
