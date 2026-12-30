package io.github.wxgroup.reborn.core

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * 分组数据与签名的客户端封装。
 *
 * 跨进程通道：
 *   - 模块 App 写自己的 SharedPreferences，并把分组/偏好镜像到 /data/local/tmp（666）；
 *   - 微信进程读微信私有目录 files/chatgroup_groups.json 与该镜像，**整份取更新的那个**；
 *   - ContentProvider 只做兜底（多数 ROM 被 AppsFilter 拦截）；
 *   - 静态签名直接用模块 ClassLoader 读内置 res/raw/wechat_signatures.json，不经过 IPC。
 *
 * 每个写入方都写**完整的分组表**，所以合并只能「整份取新」，不能按 id 取并集 ——
 * 并集会让任意一侧删掉的分组被另一侧的旧文件带回来。
 *
 * 写文件一律走 [atomicWriteText]（能 rename 就原子写，目录不可写时退回覆盖写）。
 */
object GroupStore {

    /** 应用身份（applicationId）。⚠️ 与代码包名（namespace）不同，v1.2.0 起去掉 reborn */
    const val MODULE_PKG = "io.github.wxgroup"
    private const val TAG = "WxGroupReborn"
    const val PREFS = "wxgroup"
    const val KEY_GROUPS = "groups"
    const val KEY_SIGNATURE = "signature"
    const val KEY_SETTINGS = "settings"
    /**
     * 内置分析器的产物库：{"8.0.78": "<签名 JSON>", "8.0.79": "..."}。
     * 按微信版本分键存放，换版本/升级微信时旧产物自动失效（回退到内置签名），
     * 也不会被 [ensureDefaults] 的「内置 revision 更高就覆盖」逻辑波及。
     */
    private const val KEY_ANALYZED = "signature_analyzed"
    /** 上次与镜像同步（App 写出或导入）时镜像的 stamp；没变就说明没有新的外部改动 */
    private const val KEY_MIRROR_STAMP = "mirror_stamp"
    /** 模块 App 最后一次写「偏好镜像」时的 stamp —— 用来发现微信进程侧的改动（例如在微信里改了分组颜色） */
    private const val KEY_SETTINGS_MIRROR_STAMP = "settings_mirror_stamp"

    /**
     * 跨进程可读缓存文件：/data/local/tmp/ 是 1777（world-writable）且 SELinux 对 untrusted_app 可读，
     * 微信进程能直接读这里。模块 App 把分组镜像到此文件，微信即可读取（绕过 AppsFilter 对 Provider /
     * createPackageContext 的封锁，以及 app_data_file 跨应用 SELinux 限制）。
     *
     * 分身适配：/data/local/tmp 在所有用户间共享，因此镜像文件名带宿主 [scope]，
     * 主微信与分身（多用户同包名或改包名）各自一套，互不串数据。
     * 主用户官方微信沿用旧文件名，保证旧安装升级后数据不丢。
     */
    private fun tmpGroups(scope: String): String = tmpPath(scope, "groups")

    /** 偏好设置的跨进程镜像（同 tmpGroups 的通道，见 WxSettings 注释） */
    private fun tmpSettings(scope: String): String = tmpPath(scope, "settings")

    /**
     * 签名分析器产物的跨进程镜像。
     *
     * 必须走 /data/local/tmp 而不是只靠 ContentProvider：AppsFilter 在多数 ROM 上
     * 会拦掉微信对模块 Provider 的查询（8.0.78 那台实测就是查不到，日志里
     * 「加载微信签名: version=8.0.79」说明用的还是内置那份），而 /data/local/tmp
     * 这条通道已验证可用（分组与偏好都靠它）。
     */
    private fun tmpSignature(scope: String): String = tmpPath(scope, "signature")

    /** 运行日志镜像路径（供 RunLog 使用） */
    fun tmpLog(scope: String): String = tmpPath(scope, "log")

    private fun tmpPath(scope: String, kind: String): String =
        if (scope == HostPackages.OFFICIAL_WECHAT) {
            "/data/local/tmp/wxgroup_reborn_$kind.json"
        } else {
            "/data/local/tmp/wxgroup_reborn_${scope}_$kind.json"
        }

    /** 兼容旧安装：主微信私有目录里的固定落点 */
    private val LEGACY_CHATGROUP_SETTINGS_FILES = listOf(
        "/data/user/0/com.tencent.mm/files/chatgroup_settings.json",
        "/data/data/com.tencent.mm/files/chatgroup_settings.json"
    )
    private val LEGACY_CHATGROUP_FILES = listOf(
        "/data/user/0/com.tencent.mm/files/chatgroup_groups.json",
        "/data/data/com.tencent.mm/files/chatgroup_groups.json"
    )

    /** 微信私有目录里的偏好落点（由 Hook 侧宿主 filesDir 推导，兼容旧固定路径） */
    private fun chatgroupSettingsFiles(scope: String): List<String> {
        val out = ArrayList<String>()
        hookFilesDir?.let { out.add("$it/chatgroup_settings.json") }
        if (scope == HostPackages.OFFICIAL_WECHAT) out.addAll(LEGACY_CHATGROUP_SETTINGS_FILES)
        return out.distinct()
    }

    /**
     * 微信私有目录里的分组落点（由 Hook 侧宿主 filesDir 推导，兼容旧固定路径）。
     *
     * 模块的 Hook 跑在微信进程里，和微信同一个 uid，所以能直接读写宿主私有目录
     * 的 files/chatgroup_groups.json（主微信、多用户分身、改包名分身各自独立）；
     * 模块 App 是另一个 uid，读不到，只能靠 /data/local/tmp 镜像同步。
     */
    private fun chatgroupFiles(scope: String): List<String> {
        val out = ArrayList<String>()
        hookFilesDir?.let { out.add("$it/chatgroup_groups.json") }
        if (scope == HostPackages.OFFICIAL_WECHAT) out.addAll(LEGACY_CHATGROUP_FILES)
        return out.distinct()
    }

    /** Hook 进程当前宿主作用域与 filesDir（由 ConversationGroupHook.setup 注入） */
    @Volatile
    private var hookScopeState: String = ""
    @Volatile
    private var hookFilesDir: String? = null

    fun setHookScope(scope: String, filesDir: java.io.File?) {
        hookScopeState = scope
        hookFilesDir = filesDir?.path
        settingsCacheText = null
        settingsCacheAt = 0L
        RunLog.setScope(scope)
    }

    /** Hook 侧作用域（未注入时按官方主微信，保证单测/旧调用不退化） */
    private fun hookScope(): String = hookScopeState.ifEmpty { HostPackages.OFFICIAL_WECHAT }

    /** 模块 App 侧：当前选中目标实例的作用域 */
    fun appScope(ctx: Context): String = HostPackages.selected(ctx).scope

    /** App 侧按作用域隔离 SharedPreferences（默认作用域沿用旧名，老数据无缝继承） */
    private fun prefs(ctx: Context, scope: String): SharedPreferences =
        ctx.getSharedPreferences(
            if (scope == HostPackages.OFFICIAL_WECHAT) PREFS else "${PREFS}_$scope",
            Context.MODE_PRIVATE
        )

    /**
     * 全局共享偏好（永远指向旧名 [PREFS]）。
     *
     * 分析器产物按「微信版本」缓存，而同一版本 APK 的混淆结构对主微信和所有分身完全一致，
     * 因此它不属于某个 scope，必须保存在全局：否则主微信分析过的 8.0.80 签名，
     * 分身（用户 999 / 改包名）会读不到，只能回退到内置的新版签名导致适配器类不匹配。
     */
    private fun globalPrefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Provider 按调用方作用域取数（App 侧数据，不依赖 Hook 进程状态）。
     * 分组 / 签名按当前选中的目标实例隔离。
     */
    fun providerData(ctx: Context, segment: String, scope: String): String = when (segment) {
        "groups" -> prefs(ctx, scope).getString(KEY_GROUPS, null)
            ?: JSONObject().put("groups", JSONArray()).toString()
        "signature" -> effectiveSignatureJson(ctx, scope) ?: ""
        else -> ""
    }

    /**
     * Provider 通道的固定 authority（**微信 Hook 侧**用这个：微信进程里拿不到本模块的
     * packageName，只能按约定好的 authority 查）。
     *
     * 模块 App 侧请用 [providerUri] —— 它按当前包名拼，于是调试包（io.github.wxgroup.debug）
     * 查的是自己的 provider，不会跑到正式包那边去读（正式包/调试包并存时这点很关键）。
     */
    const val PROVIDER_URI = "content://io.github.wxgroup.groups"

    /** 本进程 provider 的 URI：authority 跟着 applicationId 走 */
    fun providerUri(ctx: Context): String = "content://${ctx.packageName}.groups"

    // ===== 模块 App 侧（运行在模块进程） =====

    fun prefs(ctx: Context): SharedPreferences = prefs(ctx, appScope(ctx))

    private fun writePref(ctx: Context, key: String, value: String, scope: String = appScope(ctx)) {
        prefs(ctx, scope).edit().putString(key, value).apply()
    }

    /** 模块 App 首次启动确保默认签名与空分组已存在 */
    fun ensureDefaults(ctx: Context) {
        val p = prefs(ctx)
        // 内置签名带 revision，比本地保存的更新时自动覆盖。
        // 否则升级 res/raw/wechat_signatures.json（例如新增 RecyclerView 分支的签名）
        // 后，本地旧副本会一直生效，Hook 会静默失效。
        val embedded = embeddedSignatureJson()
        val stored = p.getString(KEY_SIGNATURE, null)
        if (embedded != null && (stored == null || signatureRevision(embedded) > signatureRevision(stored))) {
            writePref(ctx, KEY_SIGNATURE, embedded)
            Log.i(TAG, "内置签名 revision=${signatureRevision(embedded)} 覆盖本地副本")
        }
        if (!p.contains(KEY_GROUPS)) {
            writePref(ctx, KEY_GROUPS, JSONObject().put("groups", JSONArray()).toString())
        }
        // /data/local/tmp 会被系统或重启清掉，镜像丢了微信进程就退回内置签名。
        // 每次启动补一次：本地还有匹配当前微信版本的分析产物就重新镜像过去。
        syncAnalyzedMirror(ctx)
        // 微信进程写进镜像的分组（例如在微信界面里新建的）并回本地，两边列表保持一致。
        // ⚠️ 这里**不要**再 mirrorGroupsToTmp：镜像才是权威数据（微信进程在真机上随时改它），
        //    启动时用陈旧的本地副本回写镜像会把用户在微信里刚做的改动冲掉（实测丢过成员）。
        importFromTmp(ctx)
    }

    private fun signatureRevision(json: String): Int = try {
        JSONObject(json).optInt("revision", 0)
    } catch (t: Throwable) {
        0
    }

    // ===== 显示偏好（模块 App 侧写，微信 Hook 侧读） =====

    /**
     * 模块 App 读偏好。
     *
     * ⚠️ 微信进程也可能写镜像（例如在微信里给某个分组改颜色，见 saveSettingsXposed），
     * 所以这里先看镜像的 stamp 是不是我们最后一次写出去的那个：不是 → 以镜像为准并回写本地，
     * 否则用户在微信里改的配色会被 App 里的旧副本覆盖回去。
     */
    fun getSettings(ctx: Context): WxSettings {
        val scope = appScope(ctx)
        val p = prefs(ctx, scope)
        val f = java.io.File(tmpSettings(scope))
        val mirrorStamp = if (f.exists()) fileStamp(f) else -1L
        val mine = p.getLong(KEY_SETTINGS_MIRROR_STAMP, -1L)
        if (mirrorStamp > 0 && mirrorStamp != mine) {
            val fromMirror = try {
                WxSettings.fromJson(JSONObject(f.readText()))
            } catch (t: Throwable) {
                null
            }
            if (fromMirror != null) {
                writePref(ctx, KEY_SETTINGS, fromMirror.toJson().toString())
                p.edit().putLong(KEY_SETTINGS_MIRROR_STAMP, mirrorStamp).apply()
                return fromMirror
            }
        }
        return try {
            val s = p.getString(KEY_SETTINGS, null)
            if (s.isNullOrBlank()) WxSettings.DEFAULT else WxSettings.fromJson(JSONObject(s))
        } catch (t: Throwable) {
            WxSettings.DEFAULT
        }
    }

    /** 写偏好：SharedPreferences + 镜像 + 通知微信（微信侧缓存 2s TTL，很快生效） */
    fun putSettings(ctx: Context, s: WxSettings) {
        val scope = appScope(ctx)
        val text = s.toJson().toString()
        writePref(ctx, KEY_SETTINGS, text, scope)
        try {
            val path = tmpSettings(scope)
            val f = java.io.File(path)
            if (atomicWriteText(f, text)) {
                makeWorldReadable(path)
                prefs(ctx, scope).edit().putLong(KEY_SETTINGS_MIRROR_STAMP, fileStamp(f)).apply()
            }
        } catch (t: Throwable) {
            Log.e(TAG, "镜像偏好失败: ${t.message}")
        }
        // 微信进程里那份缓存立刻失效，下次 bind 就用新值（不必等 2s TTL）
        settingsCacheText = null
        settingsCacheAt = 0L
        notifyGroupsChanged(ctx)
    }

    /**
     * 微信进程写偏好（例如长按分组 → 「改颜色」）。
     *
     * 只写 /data/local/tmp 那份 666 镜像（模块 App 下次读设置时会以镜像为准，见 [getSettings]），
     * **不碰**微信私有目录 —— 偏好本来就属于模块自己的配置空间。
     */
    fun saveSettingsXposed(s: WxSettings): Boolean {
        val scope = hookScope()
        val text = s.toJson().toString()
        val path = tmpSettings(scope)
        val f = java.io.File(path)
        return try {
            if (atomicWriteText(f, text)) {
                makeWorldReadable(path)
                settingsCacheText = null
                settingsCacheAt = 0L
                Log.i(TAG, "微信侧已保存偏好镜像 (${text.length}字符, scope=$scope)")
                true
            } else {
                Log.e(TAG, "微信侧写偏好镜像失败")
                false
            }
        } catch (t: Throwable) {
            Log.e(TAG, "微信侧保存偏好失败: ${t.message}")
            false
        }
    }

    // ===== 微信 Hook 侧读偏好 =====

    private var settingsCacheText: String? = null
    private var settingsCacheAt = 0L

    /**
     * 微信进程读取偏好。带 2s TTL 缓存 —— 这个函数会被组行绑定高频调用，
     * 每次都 stat 两个文件太浪费；偏好本来也只在模块 App 里改，2s 延迟无感。
     */
    @Synchronized
    fun settingsXposed(): WxSettings {
        val now = android.os.SystemClock.uptimeMillis()
        if (settingsCacheText != null && now - settingsCacheAt < 2000L) {
            return parseSettings(settingsCacheText)
        }
        val scope = hookScope()
        // 模块 App 只写镜像；微信私有目录那份一般不存在，存在就以更晚的为准（兼容手工放置）
        val tmp = java.io.File(tmpSettings(scope)).takeIf { it.exists() }
        val priv = firstExisting(chatgroupSettingsFiles(scope))
        val text = when {
            tmp == null && priv == null -> null
            tmp == null -> priv?.readText()
            priv == null -> tmp.readText()
            tmp.lastModified() >= priv.lastModified() -> tmp.readText()
            else -> priv.readText()
        }
        settingsCacheText = text
        settingsCacheAt = now
        return parseSettings(text)
    }

    private fun parseSettings(text: String?): WxSettings = try {
        if (text.isNullOrBlank()) WxSettings.DEFAULT else WxSettings.fromJson(JSONObject(text))
    } catch (t: Throwable) {
        WxSettings.DEFAULT
    }

    // ===== 导入 / 导出（设置页的备份入口） =====

    /**
     * 导出分组为可移植 JSON（完整 WxGroup 字段，{@link #parseGroups} 能直接吃回来）。
     * 先并一次镜像，保证微信里刚做的改动不会漏。
     */
    fun exportGroupsJson(ctx: Context): String {
        importFromTmp(ctx)
        val groups = sortForDisplay(getGroups(ctx))
        val root = JSONObject()
            .put("app", MODULE_PKG)
            .put("exportedAt", System.currentTimeMillis())
            .put("groups", JSONArray().also { a -> groups.forEach { a.put(it.toJson()) } })
        return root.toString(2)
    }

    /** 从导出的 JSON 导入分组（整表替换）。返回导入数量；JSON 非法返回 -1 */
    fun importGroupsJson(ctx: Context, text: String): Int {
        val groups = try {
            val trimmed = text.trim()
            val arr = when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                else -> JSONObject(trimmed).optJSONArray("groups") ?: return -1
            }
            (0 until arr.length()).mapNotNull { i ->
                try { WxGroup.fromJson(arr.getJSONObject(i)) } catch (t: Throwable) { null }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "导入分组 JSON 解析失败: ${t.message}")
            return -1
        }
        putGroups(ctx, groups)
        Log.i(TAG, "已导入 ${groups.size} 个分组")
        return groups.size
    }

    // ===== 分组（模块 App 侧读写，全部以 SharedPreferences 为存储） =====

    fun getGroups(ctx: Context): List<WxGroup> = parseGroups(prefs(ctx).getString(KEY_GROUPS, null))

    /**
     * 分组显示顺序的唯一实现（模块 App 与微信 Hook 共用，避免两边排得不一样）。
     * 置顶优先 → 用户自定义 order → 创建时间（从 id 里取） → 名字。
     * order 为 0 表示「没手动排过」，此时用 id 里编码的毫秒时间戳兜底，
     * 所以没排过也是稳定的创建顺序；排过之后完全听用户的。
     */
    fun sortForDisplay(groups: List<WxGroup>): List<WxGroup> = groups.sortedWith(
        compareByDescending<WxGroup> { it.pinned }
            .thenBy { it.order }
            .thenBy { orderKey(it) }
            .thenBy { it.name }
    )

    /** 没手动排过顺序时的回退依据：id 里编码的创建时间，取不到给 MAX（排最后） */
    fun orderKey(g: WxGroup): Long {
        val id = g.id
        if (!id.startsWith("grp_")) return Long.MAX_VALUE
        val tail = id.substring(4)
        if (tail.startsWith("legacy")) return Long.MAX_VALUE
        return tail.toLongOrNull() ?: Long.MAX_VALUE
    }

    /**
     * 所有「改分组」的统一入口：读当前列表 → 改 → 落盘（prefs + 镜像 + 通知微信）。
     * 以前五个写方法各自「读全文 → 改 JSON → 写回」，重复且容易漏掉镜像/通知。
     */
    private fun mutateGroups(ctx: Context, block: (MutableList<WxGroup>) -> Unit) {
        // 先并入微信侧的最新改动：App 页面开着期间微信里可能刚加过成员/建过分组
        importFromTmp(ctx)
        val list = parseGroups(prefs(ctx).getString(KEY_GROUPS, null)).toMutableList()
        block(list)
        val root = JSONObject(prefs(ctx).getString(KEY_GROUPS, null) ?: "{}")
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        root.put("groups", arr)
        writePref(ctx, KEY_GROUPS, root.toString())
        mirrorGroupsToTmp(ctx)
    }

    /** 整体落盘（按传入顺序，配 sortForDisplay 用），写 SharedPreferences + 镜像各一次 */
    fun putGroups(ctx: Context, groups: List<WxGroup>) = mutateGroups(ctx) { list ->
        list.clear()
        list.addAll(groups)
    }

    fun removeGroup(ctx: Context, id: String) = mutateGroups(ctx) { list ->
        list.removeAll { it.id == id }
    }

    /** 按 id 原地修改一个分组（改名 / 置顶 / 免打扰），只动传入的字段，不会用旧对象覆盖成员 */
    fun updateGroup(ctx: Context, id: String, block: (WxGroup) -> Unit) = mutateGroups(ctx) { list ->
        list.firstOrNull { it.id == id }?.let(block)
    }

    /** 收纳组是文件夹语义：加入一个分组时从其它分组摘掉（和微信侧 addTalkerToGroup 一致） */
    fun addMember(ctx: Context, groupId: String, username: String) = mutateGroups(ctx) { list ->
        val target = list.firstOrNull { it.id == groupId } ?: return@mutateGroups
        list.forEach { if (it.id != groupId) it.members.remove(username) }
        target.members.add(username)
    }

    /** 新建分组（可选直接收入一个会话），一次落盘 */
    fun createGroup(ctx: Context, group: WxGroup, username: String?) = mutateGroups(ctx) { list ->
        if (!username.isNullOrBlank()) {
            list.forEach { it.members.remove(username) }
            group.members.add(username)
        }
        list.add(group)
    }

    /** 只按 id 写回顺序（拖动排序页用），不替换整表，避免把排序期间别处新建的分组冲掉 */
    fun applyOrder(ctx: Context, orderedIds: List<String>) = mutateGroups(ctx) { list ->
        val rank = orderedIds.withIndex().associate { (i, id) -> id to i + 1 }
        var next = orderedIds.size
        list.forEach { g -> g.order = rank[g.id] ?: ++next }
    }

    fun removeMember(ctx: Context, groupId: String, username: String) = mutateGroups(ctx) { list ->
        list.firstOrNull { it.id == groupId }?.members?.remove(username)
    }

    // ===== 签名（模块 App 侧） =====

    fun getSignatures(ctx: Context): WeChatSignatures? {
        val str = prefs(ctx).getString(KEY_SIGNATURE, null) ?: embeddedSignatureJson()
        return str?.let { try { WeChatSignatures.fromJson(JSONObject(it)) } catch (t: Throwable) { null } }
    }

    /** 当前生效签名的解析结果（分析产物 > 手改 > 内置），供 UI 显示真实来源 */
    fun effectiveSignatures(ctx: Context): WeChatSignatures? =
        effectiveSignatureJson(ctx)?.let {
            try {
                WeChatSignatures.fromJson(JSONObject(it))
            } catch (t: Throwable) {
                null
            }
        }

    fun saveSignature(ctx: Context, json: String): Boolean {
        return try { JSONObject(json); writePref(ctx, KEY_SIGNATURE, json); true }
        catch (t: Throwable) { false }
    }

    fun resetSignature(ctx: Context): Boolean {
        val def = embeddedSignatureJson() ?: return false
        return try { JSONObject(def); writePref(ctx, KEY_SIGNATURE, def); true }
        catch (t: Throwable) { false }
    }

    // ===== 签名分析器产物（按微信版本缓存） =====

    /** 存一份分析产物（键 = 微信版本）。同版本再次分析会覆盖；全局共享给所有分身实例 */
    fun saveAnalyzedSignature(ctx: Context, version: String, json: String): Boolean {
        if (version.isBlank()) return false
        return try {
            JSONObject(json)   // 先校验，别把坏 JSON 写进去
            val root = JSONObject(globalPrefs(ctx).getString(KEY_ANALYZED, null) ?: "{}")
            root.put(version, json)
            globalPrefs(ctx).edit().putString(KEY_ANALYZED, root.toString()).apply()
            // 镜像到每个已发现实例的作用域，让各Hook进程无需等 App 运行就能读到
            mirrorAnalyzedToAllScopes(ctx, json)
            notifyGroupsChanged(ctx)
            Log.i(TAG, "已保存分析产物: 微信 $version")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "保存分析产物失败: ${t.message}")
            false
        }
    }

    /** 把分析产物镜像到当前实例 + 所有已发现实例的作用域 */
    private fun mirrorAnalyzedToAllScopes(ctx: Context, json: String) {
        val scopes = LinkedHashSet<String>()
        scopes.add(appScope(ctx))
        scopes.add(HostPackages.OFFICIAL_WECHAT)
        runCatching { scopes.addAll(HostPackages.candidates(ctx).map { it.scope }) }
        scopes.forEach { mirrorSignatureToTmp(json, it) }
    }

    /** 启动时把「匹配当前微信版本」的分析产物补写进镜像（镜像丢了也能自愈） */
    private fun syncAnalyzedMirror(ctx: Context) {
        val v = installedWechatVersion(ctx) ?: return
        val json = analyzedSignatureFor(ctx, v) ?: return
        val f = java.io.File(tmpSignature(appScope(ctx)))
        val cur = runCatching { if (f.canRead()) f.readText() else "" }.getOrDefault("")
        if (!cur.contains(v)) mirrorSignatureToTmp(json, appScope(ctx))
        // 全局 legacy 镜像也补一份：新发现的分身作用域可直接回退读取
        val g = java.io.File(tmpSignature(HostPackages.OFFICIAL_WECHAT))
        val gcur = runCatching { if (g.canRead()) g.readText() else "" }.getOrDefault("")
        if (!gcur.contains(v)) mirrorSignatureToTmp(json, HostPackages.OFFICIAL_WECHAT)
    }

    /**
     * 把当前生效的分析产物镜像到 /data/local/tmp。
     * 文件若不存在，模块 App 在 SELinux 下建不出来，先用 root 建（同分组镜像的做法）。
     */
    @JvmOverloads
    fun mirrorSignatureToTmp(json: String, scope: String = hookScope()) {
        val path = tmpSignature(scope)
        try {
            val f = java.io.File(path)
            if (!f.exists()) {
                val p = Runtime.getRuntime().exec(
                    arrayOf("su", "-c", "umask 000 ; touch $path")
                )
                p.outputStream.close()
                io.github.wxgroup.reborn.util.ProcessCompat.waitForSuccess(p, 8_000L)
            }
            if (atomicWriteText(f, json)) {
                makeWorldReadable(path)
                Log.i(TAG, "分析产物已镜像到 $path")
            } else {
                Log.e(TAG, "分析产物镜像失败（微信进程将回退到内置签名）")
            }
        } catch (t: Throwable) {
            Log.e(TAG, "分析产物镜像异常: ${t.message}")
        }
    }

    /** 取某个微信版本的分析产物；没有返回 null。全局优先，兼容旧的按 scope 存放 */
    @JvmOverloads
    fun analyzedSignatureFor(ctx: Context, version: String, scope: String = appScope(ctx)): String? = try {
        val g = JSONObject(globalPrefs(ctx).getString(KEY_ANALYZED, null) ?: "{}")
        g.optString(version, "").takeIf { it.isNotEmpty() }
            ?: JSONObject(prefs(ctx, scope).getString(KEY_ANALYZED, null) ?: "{}")
                .optString(version, "").takeIf { it.isNotEmpty() }
    } catch (_: Throwable) {
        null
    }

    /** 已缓存过分析产物的微信版本列表（新的在前） */
    fun analyzedVersions(ctx: Context): List<String> = try {
        val keys = LinkedHashSet<String>()
        listOf(globalPrefs(ctx), prefs(ctx)).forEach { p ->
            val root = JSONObject(p.getString(KEY_ANALYZED, null) ?: "{}")
            root.keys().asSequence().forEach { keys.add(it) }
        }
        keys.sortedDescending()
    } catch (_: Throwable) {
        emptyList()
    }

    fun clearAnalyzedSignature(ctx: Context, version: String) {
        try {
            val g = JSONObject(globalPrefs(ctx).getString(KEY_ANALYZED, null) ?: "{}")
            g.remove(version)
            globalPrefs(ctx).edit().putString(KEY_ANALYZED, g.toString()).apply()
            val s = JSONObject(prefs(ctx).getString(KEY_ANALYZED, null) ?: "{}")
            s.remove(version)
            writePref(ctx, KEY_ANALYZED, s.toString())
            // 各 scope 镜像也要一起清，否则微信进程还在用旧产物
            val cur = installedWechatVersion(ctx)
            if (cur == version) {
                val scopes = LinkedHashSet<String>()
                scopes.add(appScope(ctx))
                scopes.add(HostPackages.OFFICIAL_WECHAT)
                runCatching { scopes.addAll(HostPackages.candidates(ctx).map { it.scope }) }
                scopes.forEach { scope ->
                    runCatching { java.io.File(tmpSignature(scope)).takeIf { it.exists() }?.writeText("") }
                }
            }
            notifyGroupsChanged(ctx)
        } catch (t: Throwable) {
            Log.e(TAG, "清除分析产物失败: ${t.message}")
        }
    }

    /**
     * 当前应该生效的签名文本（模块 App 侧判定，Provider 直接把它回传给微信进程）。
     * 优先级：分析产物（版本必须匹配当前微信）> 用户手改的签名 > 内置签名。
     *
     * 之所以把分析产物排在最前：它的 revision 是 [SignatureAnalyzer.ANALYZED_REVISION_BASE]，
     * 远高于内置，微信侧的比较规则自然也会选它；这里再显式排一次，
     * 是为了让 App 侧显示与微信侧实际生效的是同一份（避免「界面说用了分析产物、Hook 却用内置」）。
     */
    @JvmOverloads
    fun effectiveSignatureJson(ctx: Context, scope: String = appScope(ctx)): String? {
        val v = installedWechatVersion(ctx, scope)
        if (!v.isNullOrBlank()) analyzedSignatureFor(ctx, v, scope)?.let { return it }
        return prefs(ctx, scope).getString(KEY_SIGNATURE, null) ?: embeddedSignatureJson()
    }

    /** 读取默认签名 JSON 文本（来自模块 APK 的 raw 资源），供 UI 展示 */
    fun defaultSignatureJson(): String? = embeddedSignatureJson()

    /** 已安装目标微信的版本号；未安装返回 null（供 UI 显示「微信 v8.0.79 · 内置签名已匹配」） */
    @JvmOverloads
    fun installedWechatVersion(ctx: Context, scope: String = appScope(ctx)): String? =
        HostPackages.targetOfScope(scope)?.let { HostPackages.versionOf(it, ctx) }

    /**
     * 当前进程的微信版本号。Hook 侧跑在微信进程里，用自身包信息即可
     * （不需要跨进程查询，也就绕开了包可见性限制；分身改包名时同样正确）。
     */
    fun wechatVersionOf(context: Context): String = try {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    } catch (_: Throwable) {
        ""
    }

    /** 内置签名声明的微信版本号（wechatVersion 字段，如 "8.0.79"） */
    fun bundledSignatureVersion(): String = embeddedSignatureJson()?.let {
        try {
            JSONObject(it).optString("wechatVersion", "")
        } catch (_: Throwable) {
            ""
        }
    }.orEmpty()

    // ===== Hook 侧（运行在微信进程） =====

    /**
     * 微信进程读取签名：优先走 ContentProvider（可反映用户在 App 里的修改），
     * 失败则回退到模块内置 raw 资源（一定可用，不依赖任何跨进程通道）。
     */
    fun getSignaturesXposed(context: Context): WeChatSignatures? {
        val scope = HostPackages.scopeOf(context)
        // ⓪ 分析器产物镜像：跨进程主通道，Provider 被 AppsFilter 拦时它是唯一能到的路。
        //    版本必须和当前微信一致（升级微信后旧产物自动失效，回退到内置签名）。
        //    先读本 scope 镜像；为空或版本不符时再回退全局 legacy 镜像（新发现的分身作用域
        //    可能还没来得及由模块 App 补写镜像，但同版本分析产物是全局共享的）。
        val candidatePaths = listOf(tmpSignature(scope), tmpSignature(HostPackages.OFFICIAL_WECHAT))
        for (path in candidatePaths) {
            runCatching {
                val f = java.io.File(path)
                if (f.canRead()) {
                    val txt = f.readText()
                    if (txt.isNotBlank()) {
                        val root = JSONObject(txt)
                        val v = root.optString("wechatVersion", "")
                        val cur = wechatVersionOf(context)
                        if (v.isNotBlank() && (cur.isBlank() || v == cur)) {
                            // 日志留痕：让人只用日志就能判断「到底生效的是哪一份签名」。
                            // 以前这里只往上抛 wechatVersion，于是「分析产物没生效、悄悄回退内置」
                            // 这种故障在日志里完全看不出来（外部也不该靠截图去猜）。
                            Log.i(TAG, "签名来源=分析产物镜像 path=$path version=$v revision=${signatureRevision(txt)}")
                            return WeChatSignatures.fromJson(root)
                        }
                    }
                }
            }
        }
        // 内置签名（res/raw）跟随 APK 版本走，永远是最新的；provider 里可能还是用户
        // 本地保存/上一次装的旧副本。谁 revision 高用谁。
        val embedded = embeddedSignatureJson()
        val fromProvider = providerQuery(context, "signature")
        val useEmbedded = when {
            fromProvider.isNullOrBlank() -> true
            embedded == null -> false
            signatureRevision(embedded) > signatureRevision(fromProvider) -> true
            else -> false
        }
        val str = if (useEmbedded) embedded else fromProvider
        Log.i(TAG, "签名来源=${if (useEmbedded) "内置" else "Provider"} " +
            "revision=${str?.let { signatureRevision(it) } ?: 0}")
        return str?.let { try { WeChatSignatures.fromJson(JSONObject(it)) } catch (t: Throwable) { null } }
    }

    /**
     * 微信进程读取分组（动态数据）。**纯读**，不写任何文件 —— 这个函数在
     * `sortedGroups()` 里被调用，写文件会导致「读一次就改一次 stamp」，进而自激刷新。
     *
     * 来源：
     *   1. 微信私有目录 /data/user/0/com.tencent.mm/files/chatgroup_groups.json（同 uid，可直接读）
     *   2. 模块 App 镜像 /data/local/tmp/wxgroup_reborn_groups.json
     *   3. ContentProvider（AppsFilter 通常已封，仅兜底）
     *
     * 两份文件**整份取更晚修改的那个**（每个写入方都写完整表）。早期按 id 取并集，
     * 结果是任一侧删掉的分组都会被另一侧的旧文件带回来。
     */
    fun getGroupsXposed(context: Context?): List<WxGroup> =
        readGroupsXposed()
            ?: providerQuery(context, "groups")?.let { parseGroupsOrNull(it) }
            ?: emptyList()

    /** 两份文件里取最后修改的那份（整份），都没有可用内容时返回 null */
    private fun readGroupsXposed(): List<WxGroup>? {
        val scope = hookScope()
        val privateFile = firstExisting(chatgroupFiles(scope))
        val tmpPath = tmpGroups(scope)
        val tmpFile = java.io.File(tmpPath).takeIf { it.exists() }
        val priv = readGroupsFile(privateFile)
        val tmp = readGroupsFile(tmpFile)
        if (priv == null || privateFile == null) return tmp
        if (tmp == null || tmpFile == null) return priv
        return if (tmpFile.lastModified() >= privateFile.lastModified()) tmp else priv
    }

    /**
     * 把两边文件对齐（微信私有目录 ↔ /data/local/tmp 镜像）。
     * 只在明确需要时调用（启动一次、微信侧保存后），**不要**放进读路径。
     */
    fun reconcileXposed(): Int {
        val scope = hookScope()
        val groups = readGroupsXposed() ?: return 0
        var changed = 0
        // ⚠️ 必须写完整字段（order/icon/pinned/muted）。早期版本只写 id/name/members，
        // 微信侧每次对齐都会把用户排好的顺序/图标剥掉 —— 一旦私有文件比镜像新，
        // 排序就神不知鬼不觉地回到默认（实测踩过）。
        val text = JSONArray().also { a -> groups.forEach { a.put(it.toJson()) } }.toString()
        val f = firstExisting(chatgroupFiles(scope))
        if (f != null && runCatching { f.readText() }.getOrNull() != text) {
            if (atomicWriteText(f, text)) changed++
        }
        val tmpText = JSONObject().put(
            "groups", JSONArray().also { a -> groups.forEach { a.put(it.toJson()) } }
        ).toString()
        val tmpPath = tmpGroups(scope)
        val tmp = java.io.File(tmpPath)
        if (runCatching { tmp.readText() }.getOrNull() != tmpText) {
            if (atomicWriteText(tmp, tmpText)) {
                makeWorldReadable(tmpPath)
                changed++
            }
        }
        if (changed > 0) Log.i(TAG, "分组文件已对齐: $changed 处（${groups.size} 个分组, scope=$scope）")
        return changed
    }

    /**
     * 模块 App 侧：用镜像整表替换本地分组。
     *
     * 镜像是两边共同可见、且每次都写完整表的那份，所以它就是当前真相：
     * 微信里删掉的分组必须在这里也消失，按 id 合并会把它留在本地，下次 App 一保存又写回去。
     * 镜像为空文件 / 非法 JSON（例如刚 touch 出来）时不导入，保留本地。
     */
    fun importFromTmp(ctx: Context) {
        val scope = appScope(ctx)
        val p = prefs(ctx, scope)
        try {
            val f = java.io.File(tmpGroups(scope))
            if (!f.exists()) return
            // 镜像自上次同步后没动过 → 本地才是最新的（例如上次写镜像失败），不能被旧镜像回滚
            val stamp = fileStamp(f)
            if (stamp == p.getLong(KEY_MIRROR_STAMP, Long.MIN_VALUE)) return
            val fromTmp = parseGroupsOrNull(f.readText()) ?: return
            p.edit().putLong(KEY_MIRROR_STAMP, stamp).apply()
            val local = getGroups(ctx)
            if (sameGroups(local, fromTmp)) return
            val root = JSONObject(p.getString(KEY_GROUPS, null) ?: "{}")
            root.put("groups", JSONArray().also { a -> fromTmp.forEach { a.put(it.toJson()) } })
            writePref(ctx, KEY_GROUPS, root.toString(), scope)
            Log.i(TAG, "已从镜像同步 ${fromTmp.size} 个分组 (scope=$scope)")
        } catch (t: Throwable) {
            Log.e(TAG, "从镜像导入分组失败: ${t.message}")
        }
    }

    private fun sameGroups(a: List<WxGroup>, b: List<WxGroup>): Boolean {
        if (a.size != b.size) return false
        val byId = b.associateBy { it.id }
        return a.all { g -> byId[g.id]?.let { sameGroup(g, it) } == true }
    }

    /** 两个分组除 id 外是否完全一致（成员按集合比，忽略顺序） */
    private fun sameGroup(a: WxGroup, b: WxGroup): Boolean =
        a.name == b.name && a.icon == b.icon && a.pinned == b.pinned &&
            a.muted == b.muted && a.order == b.order && a.members == b.members

    private fun readGroupsFile(f: java.io.File?): List<WxGroup>? {
        if (f == null) return null
        return try {
            parseGroupsOrNull(f.readText())
        } catch (t: Throwable) {
            Log.e(TAG, "读分组文件失败 ${f.path}: ${t.message}")
            null
        }
    }

    private fun firstExisting(paths: List<String>): java.io.File? {
        for (p in paths) {
            val f = java.io.File(p)
            if (f.exists()) return f
        }
        return null
    }

    /**
     * 镜像文件的「变更戳」（最后修改时间 + 长度）。微信进程用它检测模块 App 是否改过分组，
     * 变了就主动 notifyDataSetChanged 刷新会话列表——否则用户改完分组要重启微信才看得到效果。
     */
    fun groupsStamp(): Long = try {
        val scope = hookScope()
        var s = -1L
        for (p in listOf(tmpGroups(scope)) + chatgroupFiles(scope)) {
            val f = java.io.File(p)
            if (f.exists()) s = maxOf(s, fileStamp(f))
        }
        s
    } catch (t: Throwable) {
        -1L
    }

    /**
     * 在微信进程里直接落盘分组（微信私有目录那份 + 镜像）。
     * Hook 侧改分组（例如在微信界面里新建/收纳）时调用，写裸数组格式。
     */
    fun saveGroupsXposed(groups: List<WxGroup>): Boolean {
        val scope = hookScope()
        val arr = JSONArray()
        groups.forEach { arr.put(it.toJson()) }
        val text = arr.toString()
        var ok = false
        for (p in chatgroupFiles(scope)) {
            val f = java.io.File(p)
            if (f.parentFile?.exists() != true) continue
            if (atomicWriteText(f, text)) {
                ok = true
                break
            }
        }
        val tmpPath = tmpGroups(scope)
        val tmp = java.io.File(tmpPath)
        if (atomicWriteText(tmp, JSONObject().put("groups", arr).toString())) {
            makeWorldReadable(tmpPath)
        } else {
            Log.e(TAG, "写 /data/local/tmp 镜像失败")
        }
        return ok
    }

    /** 通过 ContentProvider（query 通道）向模块 App 进程索取数据（作为 /data/local/tmp 的回退） */
    private fun providerQuery(context: Context?, segment: String): String? {
        if (context == null) return null
        return try {
            // 带上宿主作用域，让 Provider 在多用户/分身场景下返回对应实例的数据
            val scope = HostPackages.scopeOf(context)
            val uri = android.net.Uri.parse("${providerUri(context)}/$segment?scope=$scope")
            context.contentResolver.query(uri, null, null, null, null)?.use { cur ->
                if (cur.moveToFirst()) cur.getString(0) else null
            }.also {
                Log.i(TAG, "Provider $segment ($scope) -> ${if (it.isNullOrBlank()) "空" else "成功(${it.length}字符)"}")
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Provider $segment 失败: ${t.message}")
            null
        }
    }

    private fun fileStamp(f: java.io.File): Long = f.lastModified() * 1_000_000L + f.length()

    /**
     * 微信侧：镜像刚被 root 创建出来还是空文件时，用微信私有目录那份填上。
     * 否则模块 App 首次保存会用它自己（可能很旧）的整表成为「最新」，盖掉微信里建的分组。
     */
    fun seedMirrorIfEmptyXposed() {
        val scope = hookScope()
        val tmp = java.io.File(tmpGroups(scope))
        if (!tmp.exists() || readGroupsFile(tmp) != null) return
        if (readGroupsFile(firstExisting(chatgroupFiles(scope))) == null) return
        reconcileXposed()
    }

    /**
     * 跨进程镜像是否可写。模块 App 在 SELinux 下建不了 /data/local/tmp 里的新文件，
     * 只能覆盖已存在的 666 文件，所以首次需要 root 预创建（见 [provisionMirrorsWithRoot]）。
     */
    @JvmOverloads
    fun mirrorsReady(ctx: Context? = null): Boolean {
        val scope = ctx?.let { appScope(it) } ?: hookScope()
        return listOf(tmpGroups(scope), tmpSettings(scope)).all {
            java.io.File(it).let { f -> f.exists() && f.canWrite() }
        }
    }

    /** 用 su 预创建镜像文件并设为 666。会阻塞（等待 root 授权），必须在后台线程调用 */
    @JvmOverloads
    fun provisionMirrorsWithRoot(ctx: Context? = null): Boolean = try {
        // 运行日志镜像也在这建：Hook 侧落盘、模块 App「运行日志」页读取（见 RunLog）
        // 签名镜像同理：分析器产物靠它送到微信进程
        //
        // ⚠️ 别用 `touch && chmod 666`：本机实测 /data/local/tmp 上 toybox 的 `chmod 666`
        // 对已有文件经常返回 EPERM（该 FS 对 chmod 受限），于是文件卡在 0644 root，
        // 微信进程与模块 App 都写不进去 —— 这正是「分析器读不到运行时实测 / 应用签名失败」的根因。
        // 改为「先 rm 再 umask 000 重建」：umask 000 下 touch 直接产出 666（owner 是 shell
        // 也无所谓，666 对所有 uid 可写），稳定可靠。
        //
        // 分身适配：为当前选中实例 + 所有已发现微信实例各建一套镜像，切换目标时无需再次 root 授权。
        val scopes = LinkedHashSet<String>()
        ctx?.let { scopes.add(appScope(it)) }
        scopes.add(HostPackages.OFFICIAL_WECHAT)
        ctx?.let { scopes.addAll(HostPackages.candidates(it).map { t -> t.scope }) }
        val paths = scopes.flatMap { s ->
            listOf(tmpGroups(s), tmpSettings(s), tmpLog(s), tmpSignature(s))
        }
        val cmd = paths.joinToString(" ; ") { "rm -f $it ; umask 000 ; touch $it" }
        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
        p.outputStream.close()
        val ok = io.github.wxgroup.reborn.util.ProcessCompat.waitForSuccess(p, 8_000L)
        // 兜底：部分 ROM 上 chmod 可用，再补一次（微信/模块 App 不是文件 owner 时 Os.chmod 会失败，忽略）
        if (ok) {
            for (it in paths) runCatching { makeWorldReadable(it) }
        }
        ok
    } catch (t: Throwable) {
        Log.e(TAG, "root 创建镜像文件失败: ${t.message}")
        false
    }

    /** 把当前分组镜像到 /data/local/tmp，供微信进程读取（微信已验证可读该目录） */
    private fun mirrorGroupsToTmp(ctx: Context) {
        val scope = appScope(ctx)
        val p = prefs(ctx, scope)
        val path = tmpGroups(scope)
        try {
            val json = p.getString(KEY_GROUPS, null)
                ?: JSONObject().put("groups", JSONArray()).toString()
            val f = java.io.File(path)
            if (atomicWriteText(f, json)) {
                makeWorldReadable(path)
                p.edit().putLong(KEY_MIRROR_STAMP, fileStamp(f)).apply()
                Log.i(TAG, "镜像分组到 $path 成功 (${json.length}字符)")
            } else {
                Log.e(TAG, "镜像分组到 $path 失败")
            }
        } catch (t: Throwable) {
            Log.e(TAG, "镜像分组到 $path 失败: ${t.message}")
        }
        notifyGroupsChanged(ctx)
    }

    /**
     * 通知微信进程「分组变了」。
     * 微信侧注册了 ContentObserver（见 ConversationGroupHook.installProviderObserver），
     * 收到就立刻重建列表 —— 比 1.2s 轮询快，也省电。观察者没注册上也无害（轮询兜底）。
     */
    private fun notifyGroupsChanged(ctx: Context) {
        try {
            ctx.contentResolver.notifyChange(android.net.Uri.parse(providerUri(ctx)), null)
        } catch (t: Throwable) {
            Log.e(TAG, "通知分组变更失败: ${t.message}")
        }
    }

    /**
     * 原子写：先写同目录临时文件再 rename；失败退回直接覆盖写。
     *
     * ⚠️ 直接 writeText 时若进程被杀，会留下半截 JSON（真机踩过，分组整个丢）。
     * 但 tmp+rename 需要**目录**写权限 —— /data/local/tmp 是 drwxrwx--x shell shell，
     * 普通应用 uid（模块 App 和微信都是）建不了 .tmp（EACCES）。
     * 而镜像文件本身是 666，**覆盖写已有文件**完全可行 —— 所以 rename 失败时
     * 必须退回直写，否则模块 App 改分组/改设置根本到不了微信（实测踩过：排序保存后
     * 微信纹丝不动，日志里 "EACCES: .tmp open failed"）。
     */
    private fun atomicWriteText(f: java.io.File, text: String): Boolean {
        val parent = f.parentFile
        if (parent != null && parent.exists()) {
            val tmp = java.io.File(parent, f.name + ".tmp")
            try {
                tmp.writeText(text)
                if (tmp.renameTo(f)) return true
            } catch (_: Throwable) {
                // 目录不可写：走下面的直写兜底
            }
            try { tmp.delete() } catch (_: Throwable) {}
        }
        return try {
            f.writeText(text)
            true
        } catch (t: Throwable) {
            Log.e(TAG, "写文件失败 ${f.path}: ${t.message}")
            false
        }
    }

    /**
     * 让 /data/local/tmp 镜像对其他 uid 可读（微信进程要读它）。
     *
     * 以前用 `Runtime.getRuntime().exec("chmod 666 …").waitFor()`：每次保存分组都 fork
     * 一个进程、还在 UI 线程 join —— 又慢又容易触发 ANR 的味道。改成直接 syscall。
     */
    private fun makeWorldReadable(path: String) {
        try {
            android.system.Os.chmod(path, 438 /* 0666 */)
            return
        } catch (t: Throwable) {
            // fallthrough
        }
        try {
            val f = java.io.File(path)
            f.setReadable(true, false)
            f.setWritable(true, false)
        } catch (t: Throwable) {
            Log.e(TAG, "设置镜像权限失败: ${t.message}")
        }
    }

    // ===== 内置资源（任何进程均可直接读，无需 IPC） =====

    /**
     * 内置签名 JSON。
     *
     * ⚠️ 必须放在 **assets** 而不是 res/raw：AGP 对 release 包默认做资源路径优化
     * （aapt2 optimize 会把 res/raw/xxx 重命名成 res/ 短路径），按原路径
     * getResourceAsStream 会读空 —— 实测 release 包里 res/raw 文件直接消失。
     * assets 不参与资源编译，路径永远不变，hook 侧（微信进程的模块 classloader）
     * 和 App 侧都能稳定读到。
     */
    fun embeddedSignatureJson(): String? {
        val cl = GroupStore::class.java.classLoader ?: return null
        // 主路径 assets；兼容曾放 res/raw 的旧构建
        for (path in arrayOf("assets/wechat_signatures.json", "res/raw/wechat_signatures.json")) {
            try {
                cl.getResourceAsStream(path)?.bufferedReader()?.use { return it.readText() }
            } catch (_: Throwable) {
            }
        }
        Log.e(TAG, "读内置签名资源失败（assets 与 res/raw 均不可达）")
        return null
    }

    // ===== 解析辅助 =====

    /**
     * 兼容三种格式：
     *   1. 本模块：{"groups":[{id,name,pinned,muted,members:[...]}]}
     *   2. 微信私有目录（chatgroup_groups.json）：裸数组 [{id,name,members:[...]}]  ← 主要读写目标
     *   3. 更早/手写：{"医保":["xxx@chatroom", ...], "客户":[...]}（名称 → 成员数组）
     */
    private fun parseGroups(str: String?): List<WxGroup> = parseGroupsOrNull(str) ?: emptyList()

    /** 空串 / 非法 JSON 返回 null，用来区分「没有数据」和「合法的空分组表」 */
    private fun parseGroupsOrNull(str: String?): List<WxGroup>? {
        if (str.isNullOrBlank()) return null
        val trimmed = str.trim()
        return try {
            if (trimmed.startsWith("[")) {
                arrayToGroups(JSONArray(trimmed))
            } else {
                val root = JSONObject(trimmed)
                val arr = root.optJSONArray("groups")
                if (arr != null) arrayToGroups(arr) else nameMapToGroups(root)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "分组 JSON 解析失败: ${t.message}")
            null
        }
    }

    private fun arrayToGroups(arr: JSONArray): List<WxGroup> =
        (0 until arr.length()).mapNotNull {
            try {
                arr.getJSONObject(it).let { o -> WxGroup.fromJson(o) }
            } catch (t: Throwable) {
                try {
                    // 极端情况：数组里直接放的是 username 字符串
                    val s = arr.optString(it, "")
                    if (s.isNotBlank()) legacyNameMap("默认分组", JSONArray().put(s)) else null
                } catch (t2: Throwable) {
                    null
                }
            }
        }

    private fun nameMapToGroups(root: JSONObject): List<WxGroup> {
        val out = ArrayList<WxGroup>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            val arr = root.optJSONArray(name) ?: continue
            out.add(legacyNameMap(name, arr))
        }
        return out
    }

    private fun legacyNameMap(name: String, arr: JSONArray): WxGroup {
        val members = mutableSetOf<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "")
            if (s.isNotBlank()) members.add(s)
        }
        return WxGroup(
            id = "grp_legacy_" + Integer.toHexString(name.hashCode()),
            name = name,
            members = members
        )
    }
}
