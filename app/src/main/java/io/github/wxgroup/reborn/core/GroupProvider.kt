package io.github.wxgroup.reborn.core

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * 跨进程数据桥：模块 App（设置界面）把分组/签名写在自己的 SharedPreferences，
 * 微信进程通过 ContentResolver.query(...) 向本 Provider 索取。
 *
 * 关键点：Android 11+ 的 AppsFilter 默认禁止微信「看见」本模块 App 的 Provider，
 * 因此在 <application> 上声明 android:forceQueryable="true" 并在 Provider 上
 * android:exported="true"，让该 Provider 对所有包可见、可解析，从而绕过 AppsFilter。
 * Provider 运行在模块 App 进程，天然可读写本 App 私有数据，再由 Provider 协议回传微信。
 *
 * 分身适配：
 *   - 放行所有微信家族包（主微信、改包名分身）与模块自身；
 *   - 用 Binder.getCallingUid() 反推调用方所在用户，并校验 URI 上的 scope 参数
 *     必须属于该用户，且多用户同包名分身各自拿到对应实例的数据；
 *   - 主通道仍是 /data/local/tmp 中按 scope 隔离的镜像，Provider 只是兜底。
 */
class GroupProvider : ContentProvider() {

    private val TAG = "WxGroupReborn"
    /** 跟着包名走：正式包 io.github.wxgroup.groups，调试包 io.github.wxgroup.debug.groups */
    private val authority: String get() = "${context?.packageName ?: "io.github.wxgroup"}.groups"
    private val PATH_GROUPS = "groups"
    private val PATH_SIGNATURE = "signature"
    private val COL_DATA = "data"

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val ctx = context ?: return null
        // exported 是为了让微信能查；其它 App 一律拒绝，分组里全是联系人 / 群的 wxid
        val caller = callingPackage ?: return null
        if (!callerAllowed(caller)) return null
        // 作用域缺省时按调用方自己推导；显式传入时只许读自己用户下的实例
        val callerUser = HostPackages.userIdOfUid(Binder.getCallingUid())
        val requested = HostPackages.targetOfScope(uri.getQueryParameter("scope"))
        val scope = when {
            requested == null -> HostPackages.Target(caller, callerUser).scope
            requested.user != callerUser || !HostPackages.isWeChatFamily(requested.pkg) -> return null
            else -> requested.scope
        }
        val data = try {
            when (uri.lastPathSegment) {
                PATH_GROUPS -> GroupStore.providerData(ctx, PATH_GROUPS, scope)
                // 直接给「当前生效的那份」：分析器产物（版本匹配）> 用户手改 > 内置。
                PATH_SIGNATURE -> GroupStore.providerData(ctx, PATH_SIGNATURE, scope)
                else -> ""
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Provider.query(${uri.lastPathSegment}) 失败: ${t.message}")
            ""
        }
        val c = MatrixCursor(arrayOf(COL_DATA))
        c.addRow(arrayOf(data))
        return c
    }

    private fun callerAllowed(caller: String): Boolean =
        HostPackages.isWeChatFamily(caller) ||
            caller == context?.packageName ||
            caller == "io.github.wxgroup" ||
            caller == "io.github.wxgroup.debug"

    // 以下为 ContentProvider 必须实现的空方法（本模块仅用 query 通道）
    override fun getType(uri: Uri): String? = "vnd.android.cursor.dir/$authority"
    override fun insert(uri: Uri, v: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, sel: Array<out String>?): Int = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, sel: Array<out String>?): Int = 0
}
