# 微信分组 (wxgroup)

> 微信会话分组 LSPosed 模块 —— 在会话列表里做「收纳组」（无联网、无账号、完全离线）

在微信会话列表顶部插入**可点开的收纳组行**，点进去就是一个二级页面，只显示这个组的成员会话；返回键回到上一级，效果类似微信自带的「折叠的群聊」。

**当前版本 v1.6.4** → [下载 Release](https://github.com/tangjin2580/wx.group/releases/latest)

## 特性

- ✅ **完全离线**：无账号、无联网（仅「检查更新」按需访问 GitHub）、无任何服务端校验，分组数据只存在本机。
- ✅ **libxposed API 102**：基于 `io.github.libxposed:api:102.0.0`（LSPosed 新版 API），旧代码风格通过 `xp/` 薄封装层保留。
- ✅ **Jetpack Compose + Material 3 设置界面**（v1.0.0 重做）：「海盐薄荷」主题，底部三 Tab（首页 / 分组 / 设置），深浅色跟随系统，与微信内渲染共用同一套取色。
- ✅ **签名零配置起步 + 自动跟进**：内置微信 8.0.81 的实测/自动反查 Hook 签名，安装即用；GitHub Action 每周自动从微信官网拉最新 APK、静态反查并提交签名到仓库，App 冷启动后台静默从仓库/镜像拉取新签名（微信更新无需发新版 App）；签名页也提供「版本匹配状态行 / 一键填充内置 / 在线获取最新」。
- ✅ **实时生效**：模块 App 里改分组 / 偏好 / 主题，经镜像通道 + Provider 通知，微信侧秒级自动刷新，无需重启微信。
- ✅ **防御式 Hook**：每个 Hook 都包 try/catch + 日志，单条签名失效只会静默跳过该功能，不会崩微信。
- ✅ **微信 8.0.78 适配**：会话适配器与长按菜单宿主类名随版本变更（如 `iq5/a1`→`jo5/y0`、`x3`→`s3`），经 DexKit 限包反查 + Hook 运行时动态锚定自动收编，无需手动改签名即可挂载。
- ✅ **内置签名分析器 v1**：模块 App 内「签名分析器」页，root 环境下静态 DexKit 反查 + Hook 运行时实测回传（最高置信度），按微信版本生成签名并一键应用到当前版本；首页签名来源标注「分析器 / 内置 / 自定义」三态。
- ✅ **分身微信通用全适配（v1.6.4）**：不绑死 `com.tencent.mm`，按微信类结构识别宿主；支持系统分身 / 多用户（如小米 XSpace 用户 999）/ 改包名分身 / 虚拟空间。分组、设置、签名、运行日志按宿主作用域隔离，互不串数据；首页可切换「目标微信实例」，强停也只作用于所选实例。
- ✅ **已分组会话收纳**：已加入分组的会话在主会话列表自动隐藏（置顶会话除外），列表更清爽。

---

## 安装与激活

1. 从 [Releases](https://github.com/tangjin2580/wx.group/releases/latest) 下载 `app-release.apk` 安装。
2. 打开 **LSPosed Manager → 模块**，勾选启用 **微信分组**，作用域勾选 **微信 (com.tencent.mm)**。
   - **使用分身微信时**：分身包名与用户 ID 可能与主微信不同，需在 LSPosed 中把**分身对应的微信包/用户**也加入模块作用域；多用户分身（如小米 XSpace 用户 999）还需把模块 APK 安装到该用户（`adb install --user 999 app-release.apk`）并在 LSPosed 中为该用户启用模块与作用域，然后重启微信。模块 App 首页「目标微信实例」可查看/切换当前操作的分身，自动列出候选并支持手动输入改包名分身的包名。
3. **（一次性，需 root）预创建跨进程镜像文件**——模块 App 进程在 SELinux 下无法在 `/data/local/tmp` 新建文件，只能覆盖已存在的世界可写文件（v1.6.4 起模块启动时会自动为当前实例与所有已发现实例预创建，也可手动执行）：
   ```bash
   adb shell su -c 'for f in groups settings log signature; do p=/data/local/tmp/wxgroup_reborn_$f.json; rm -f $p; umask 000; touch $p; done'
   ```
   > 分身作用域的文件名为 `wxgroup_reborn_<scope>_<kind>.json`（如 `wxgroup_reborn_u999_com.tencent.mm_log.json`），主用户官方微信沿用上面的旧文件名以兼容老数据。
   > `log` 这份是「运行日志」页的数据通道（微信进程 Hook 日志 → App 查看），v1.3.1 起需要。
4. 强停微信后重新打开，会话列表顶部就会出现收纳组。

### 模块 App（Compose 界面）

| Tab | 内容 |
| --- | --- |
| **首页** | 状态总览（模块通道 / 微信版本 / 签名匹配）、快捷操作（新建分组 / 签名配置 / 外观主题 / 检查更新）、折叠的使用说明 |
| **分组** | 分组完整管理：新建、右滑重命名、左滑删除、置顶 / 免打扰、长按拖动排序；「管理成员」复用旧版成员管理页 |
| **设置** | iOS 风格分组列表：外观与主题、显示偏好 4 开关、微信签名配置 + 强杀微信、关于 |

### 在微信里使用（全部操作都在微信界面内完成）

- 会话列表顶部出现**分组收纳行**（折叠态，点击展开/收起）。
- 收进分组：**长按聊天 → 「添加到分组」** → 选已有分组或当场新建。
- 移出分组：**长按会话 → 「移出分组「X」」**。
- 调整顺序 / 重命名 / 删除分组：**长按收纳组行** → 对应菜单项。
- 分组顺序规则：置顶优先 → 手动 `order` → 创建时间 → 名字。
- 分组归属互斥（文件夹语义）：把已在 A 组的会话加进 B 组会自动从 A 摘掉。

---

## 签名配置（按微信版本）

微信各版本会重排内部类名/方法，Hook 签名抽成一份 JSON 运行时读取。**内置 `app/src/main/assets/wechat_signatures.json` 已含微信 8.0.81（versionCode 3240，revision 9）的核心签名**（由自动签名流水线静态反查产出，其余项沿用已验证基底），多数用户无需任何操作——签名页状态行会显示：

```
已装微信 v8.0.81 · 内置签名 v8.0.81 · 已匹配，无需改动
```

版本不匹配时有三条路：

1. **在线获取最新**（推荐）：App 内置四级源逐个回退——① 私有 WebDAV 网盘镜像（Cloudflare 加速，国内直连最稳，凭据内置）→ ② jsDelivr CDN → ③ GitHub API contents → ④ raw.githubusercontent.com。适配新微信只需更新仓库文件，不用发新版 App。
2. **填充内置**：一键填入当前 APK 内置的签名。
3. **手动逆向**：用 jadx 之类工具按「方法名 + params + ret」三要素填写。`methodName` 为空或含 `TODO` 的条目会被自动跳过，不会崩微信。

> ⚠️ 内置签名库必须放在 **assets** 而不是 res/raw：AGP 对 release 包默认做资源路径优化（aapt2 optimize 重命名资源路径），按 `res/raw/...` 原路径读会拿到空（debug 包无此优化，容易漏测）。assets 路径恒定，微信进程里的模块 ClassLoader 与 App 进程都能稳定读到。

### 镜像自动发布（CI）

App 里那个「私有 WebDAV 镜像」不再是手工传的 —— 只要往仓库改了 `app/src/main/assets/wechat_signatures.json` 并推到 `main`（或打 tag、手动触发 workflow），`.github/workflows/main.yml` 的 `publish-signature` job 就会把它 PUT 到 `https://«签名镜像域名»/webdav/wxgroup/wechat_signatures.json`，然后**回读比对 sha256** 确认落盘字节一致。

| 行为 | 说明 |
| --- | --- |
| 触发条件 | `push`（main / tag）、`workflow_dispatch`；PR 跳过 |
| 凭据 | Secrets `«签名镜像»_WEBDAV_USER` / `«签名镜像»_WEBDAV_PASS`，未配置时回落到内置账号 |
| 失败策略 | 重试 3 次；仍失败只打 `::warning::` 并在 Job Summary 记录，**不阻塞发版**（APK 内已内置签名，App 还有 jsDelivr / GitHub raw 兜底） |
| 结果查看 | Actions run 的 Job Summary 会列出微信版本、revision、方法数、sha256、回读校验结果 |

所以给新微信版本做适配的标准流程变成：改 JSON（`revision` +1）→ 推 main → CI 自动刷镜像 → 用户手机上点「在线获取最新」即可，**不用等 APK 发版**（真正想固化进安装包时再打 tag）。

### 自动跟进最新微信（Auto WeChat Signature）

`.github/workflows/auto-signature.yml` 把上面这一步也自动化了：

| 项 | 说明 |
| --- | --- |
| 触发 | 每周一 10:00（北京时间，`cron: '0 2 * * 1'`）+ 手动 `workflow_dispatch`（支持 `force` 强制重扫、`apk_url` 指定直链、`diagnose` 只打印反查候选不提交） |
| 拉取 | 从 `https://weixin.qq.com/` 解析最新 Android 64 位官方 APK 直链与版本号；与仓库 `wechat_signatures.json` 的 `wechatVersion` 相同则跳过 |
| 解析 | 下载 APK → 用 DexKit 2.3.0 运行 `tools/WechatSigScan.java` 静态反查（`Storage` 由会话 TAG 锚定；`ConversationAdapter` 用 `getItem(int)` 方法体精确引用会话对象类 ∩ `BaseAdapter+getView+getItem` 收敛，规避 8.0.81 起返回类型被 R8 擦除为 `Object`；`ConversationMenuListener` 由 `onCreateContextMenu ∩ onItemLongClick` 收敛；字段按 DB 列名 + 类型）→ `revision` +1 产出新签名 |
| 门禁 | 核心项未唯一收敛时退出码 3，**不覆盖仓库签名**，避免把能用的签名改坏；日志 `[GATE]` 与 Job Summary 给出失败原因 |
| 提交 + 镜像 | 门禁通过才 commit 到 `main`，并在同一 Job 内直接 PUT 到 WebDAV 镜像（`GITHUB_TOKEN` 的 push 不会触发 `main.yml`，故不依赖 `publish-signature`） |

实测：8.0.81（versionCode 3240）已由该流水线自动产出（当前 `revision=9`），唯一收敛 `Storage=com.tencent.mm.storage.g`、`ConversationAdapter=com.tencent.mm.ui.conversation.ic`、`ConversationMenuListener=com.tencent.mm.ui.conversation.x3` 及 5 个会话字段（见签名文件 `_analysis` 段）。

Linux runner 加载 Android NDK 版 `libdexkit.so` 的兼容处理见 `tools/patch_dexkit_elf.py`（`patchelf` 映射系统库名 + 中和 bionic `LIBC` 符号版本要求 + 仅对 `__android_log_print` / `__errno` / `__assert2` / `__open_2` 提供 shim）。

**App 端闭环**：`OnlineSignature.syncOnStartup()` 在模块 App 冷启动后台静默走同一组四级源拉取（6 小时节流；仅在线 `revision` 更高或版本正好匹配已装微信时更新；失败静默且绝不回滚用户手改的高 revision 签名）。因此微信更新后通常只需等周一 Action 跑完（或手动触发一次），重启一次模块 App 即自动生效，全程无需发新版 APK、也无需手动点「在线获取最新」（想立刻手动刷新仍可点）。

### 镜像账号的权限边界

这个 WebDAV 账号的密码是**硬编码在 APK 里**的（反编译即得），所以绝不能给它整个网盘的权限。当前服务端配置：

```
webdav_username  = «redacted»   # 凭据内置 APK，反编译即得，故服务端须 chroot 限制
webdav_root_path = /wxgroup      # 账号被 chroot 在这个目录
```

已实测的越界行为：界内 `PROPFIND/PUT/DELETE` 分别 207/201/204 正常；界外 `PUT /webdav/xxx` 一律 403；`/webdav/../etc/passwd` 穿越返回 404。改 `webdav_root_path` 后**访问 URL 不变**（服务端就是把 `/webdav<root_path>/` 当根），所以客户端和 CI 都无需改动。

### 微信 8.0.79 关键混淆名对照（实测）

| 角色 | 8.0.78 | 8.0.79 |
| --- | --- | --- |
| 会话适配器（BaseAdapter + ListView 链） | `jo5/y0` | **`iq5/a1`** |
| 数据容器字段 | `adapter.q` | **`adapter.r`**（`a`=行数、`b`=SparseArray、`c`=HashMap、`d`=List<行>） |
| 行元素 | `jo5/z`（`z.d` = k4） | **`iq5/a0`**（`a0.d` = k4） |
| talker 方法 | `k4.i1()` | **`k4.f1()`**（代码里 `f1`/`i1` 双候选） |
| 长按菜单宿主 | `conversation/s3` | **`conversation/x3`** |
| 菜单容器 / 菜单项 | `kj5/i4` / `kj5/j4` | **`gl5/h4` / `gl5/i4`** |
| 菜单点击回调 | `q3.onMMMenuItemSelected` | `gl5/u4` 接口实现（运行时自动翻找） |

---

## 架构

```
app/src/main/java/io/github/wxgroup/reborn/
├── MainHook.kt                         # libxposed 102 入口：XposedModule，scope 限定 com.tencent.mm
├── hook/
│   ├── ConversationGroupHook.kt        # 入口 + 全部可变状态 + 通用工具（其它文件都是它的扩展函数）
│   ├── Models.kt                       # VEntry/LegacyModel/RvModel/FolderHolder + 视图类型常量
│   ├── ListHitTest.kt                  # 命中判定：哪个 ListView 是我们的、点在哪一行（只信 View.tag）
│   ├── TouchProbe.kt                   # 按下位置探测：屏幕坐标自算，纠正微信给错的 position
│   ├── ItemIntercept.kt                # 列表项点击/长按拦截：展开折叠、长按弹操作菜单
│   ├── ListViewPath.kt                 # ListView 分支：适配器 hook、虚拟模型构建、未读数统计
│   ├── RecyclerViewPath.kt             # RecyclerView 分支（其它机型/版本）
│   ├── MenuHooks.kt                    # 会话长按菜单：注入菜单项 + 接管 onMMMenuItemSelected
│   ├── GroupActions.kt                 # 分组增删改序、换图标、菜单动作落地（全部微信内弹窗）
│   ├── HostContext.kt                  # 拿 Activity / 跳模块页 / 从 View 里刨 username
│   ├── GroupCache.kt                   # 分组读取缓存、变更检测与自动刷新、落盘、列表重绘
│   └── FolderRow.kt                    # 收纳组行的 View 构建与绑定（图标 + 未读角标）
├── xp/                                 # libxposed 102 薄封装（hook/Helper/XC_MethodHook 兼容层）
├── core/
│   ├── GroupProvider.kt                # ContentProvider（fallback，多数机型被 AppsFilter 拦截）
│   ├── GroupStore.kt                   # 分组/设置/签名读写 + 跨进程镜像通道
│   ├── GroupModels.kt                  # WxGroup / WxSettings 数据类 + JSON 序列化
│   ├── GroupTheme.kt                   # 8 套主题 + 72 个单字图标 + 单组独立配色
│   ├── Updater.kt                      # 检查更新（GitHub Releases latest，零网络库）
│   ├── WeChatKiller.kt                 # 强杀微信（su 提权 force-stop，两套 UI 共用）
│   └── WeChatSignatures.kt             # 方法描述符 / 签名解析
├── util/
│   └── ReflectionUtil.kt               # 反射工具（候选名回退 / 子串搜索，版本兼容）
└── ui/
    ├── MainComposeActivity.kt          # 启动入口（Compose 版设置界面）
    ├── AppRoot.kt                      # NavigationBar 三 Tab + LargeTitle 折叠 + 页面切换
    ├── theme/Theme.kt                  # 「海盐薄荷」色彩令牌 + WxRebornTheme（深浅色）
    ├── state/AppState.kt               # AppViewModel：GroupStore 的 UI 门面（全真实数据）
    ├── components/SettingsComponents.kt# SettingsGroup/Item/SwitchItem、IconBox/GlyphBox
    ├── screens/                        # HomeScreen / GroupListScreen / SettingsScreen
    ├── SettingsActivity.kt             # 旧版 XML 设置页（保留，含导出/导入/通道修复）
    ├── GroupManageActivity.kt          # 分组管理 + 批量成员管理
    ├── SortGroupsActivity.kt           # 分组排序页（☰ 拖拽把手）
    ├── ThemeActivity.kt                # 外观与主题（8 套主题 + 单组配色）
    └── SignatureActivity.kt            # 签名配置（状态行 / 填充内置 / 在线获取 / 手动编辑）

app/src/main/assets/wechat_signatures.json   # 内置 Hook 签名（8.0.81，自动签名流水线产出并随版本发布）
app/src/main/resources/META-INF/xposed/java_init.list  # libxposed 102 入口声明
```

### 跨进程数据通道（关键实现细节）

Xposed Hook 跑在**微信进程**里，分组数据由**模块 App 进程**创建编辑，两个进程不能直接共享内存。Android 11+（HyperOS）上常规方案**全部被 `AppsFilter` 包可见性与 SELinux 拦截**：

| 方案 | 结果 |
| --- | --- |
| `ContentProvider`（exported + forceQueryable） | `Can't resolve content provider` —— 厂商 PMS 忽略 forceQueryable |
| `createPackageContext(IGNORE_SECURITY)` | `Application package not found` —— PackageManager 级拦截 |
| `XSharedPreferences` | 读出来为空 —— 同样被 AppsFilter/SELinux 挡住 |
| 模块私有文件直接读 | `ENOENT` —— 微信进程看不到模块的数据目录 |
| `/sdcard/...` 直接读 | `EACCES` —— FUSE 不允许 |

**唯一可行的通道：`/data/local/tmp/` 下已存在的世界可写（666）文件。**

- 微信进程**能读** `/data/local/tmp/`；模块 App 进程**不能新建**文件（EACCES），但**可以覆盖已存在的世界可写文件**。
- 因此首次运行用 `su` 预创建 `wxgroup_reborn_{groups,settings}.json` 并 `chmod 666`；之后 App 每次改动都覆盖写（`Os.chmod` 免 fork），微信侧 `getGroupsXposed()` 直接读文件，并用「stamp（mtime+size）比对 + 1.2s 轻量轮询」自动重绘列表。
- `GroupProvider` 保留为 fallback；写路径带「tmp+rename 失败即退回覆盖写」兜底（`/data/local/tmp` 建不了 tmp 文件）。
- 静态签名另有「内置 assets 资源」兜底：LSPosed 把模块类与资源载入微信进程，模块 ClassLoader 直接读 `assets/wechat_signatures.json`，完全不经过 IPC，保证 Hook 一定挂得上；App 内保存的自定义签名 revision 更高时优先生效。

### 内联收纳组核心算法（折叠群聊式）

`buildModel(realCount)` 产出虚拟行表：① 分组按（置顶 → order → 创建时间）排序，每组先放一个 `TYPE_HEADER` 行；② 展开的组依次插入其成员（`placed` 去重）；③ 其余真实会话按原顺序追加。`getView/getItem` 按虚拟 position 查表，真实行交还微信原生渲染前把 `args[0]` 还原成真实 index；收纳组头部有独立 viewType，避免 ListView 复用错位。点击判定只信**被点 View 的 tag**（微信上报的 position 不可信），并用 `getPositionForView` 改写回真实位置。

---

## 构建

| 组件 | 版本 |
| --- | --- |
| JDK | 17 |
| Android SDK | platform 35 + build-tools 35.0.0 |
| Gradle | 8.13（仓库带 wrapper） |
| AGP / Kotlin | 8.13.2 / 2.0.21（Compose 编译器插件随 Kotlin 版本） |
| Compose BOM | 2024.12.01 + material-icons-extended 1.7.5 |

```bash
./gradlew :app:assembleDebug     # debug 包
./gradlew :app:assembleRelease   # release 包（本地有 keystore.properties 时自动签名）
```

正式签名：优先读 gitignored 的 `keystore.properties`（storeFile/storePassword/keyAlias/keyPassword），否则回落环境变量 `KEYSTORE_FILE / KEYSTORE_PASSWORD / KEY_ALIAS / KEY_PASSWORD`（CI 经 GitHub Secrets 注入）。都没有时 release 出未签名包，构建不失败。

**CI**（`.github/workflows/main.yml`，三个 job）：

| job | 触发 | 做什么 |
| --- | --- | --- |
| `build` | 所有 push / PR | 装 SDK 35 → 解码 keystore → 出 debug + release APK（失败时把诊断日志写成 commit comment，省得翻 5 分钟的网页日志） |
| `release` | 推 `v*` tag | 取签名包（没有就退回 debug 包）→ 发 GitHub Release |
| `publish-signature` | 非 PR 的一切触发 | 把 `assets/wechat_signatures.json` 推到签名镜像（WebDAV）并回读校验 sha256 |

另有自动签名流水线 `.github/workflows/auto-signature.yml`（`update-signature` job）：每周一 + 手动触发，拉官网最新微信 APK 静态解析并提交仓库，详见「自动跟进最新微信」一节。

---

## 更新日志

### v1.6.4（2026-12-30）

- **分身微信通用全适配**：
  - 新增 `core/HostPackages.kt`：按微信类结构（`LauncherUI` / `ConversationListView` / `Application`）识别宿主，不再硬卡 `com.tencent.mm`；支持系统分身、多用户同包名分身、改包名分身与虚拟空间。
  - `MainHook` 按结构放行并排除子进程与模块自身；`ConversationGroupHook` / `MarkRead` / `AdaptiveResolve` / `SignatureAnalyzer` 的 dex 与 tinker 路径全部从宿主 `appContext` 推导。
  - 分组、设置、签名、运行日志按宿主 `scope` 隔离镜像文件与 SharedPreferences（主用户官方微信沿用旧键旧路径，老数据无缝继承）；`GroupProvider` 按调用方 UID 反推用户 ID 校验作用域，防跨用户读取。
  - `WeChatKiller` 支持 `am force-stop --user <user> <pkg>` 强停指定分身实例。
  - 模块 App 首页新增「目标微信实例」选择与切换入口，支持自动枚举候选与手动输入分身包名；`AndroidManifest.xml` 补充 `QUERY_ALL_PACKAGES`。
  - **分析器产物按微信版本全局共享**：同一版本 APK 的混淆结构对主微信/分身一致，分析一次即可供所有实例使用，避免分身回退到内置新版签名导致适配器类不匹配；Hook 侧镜像支持回退读取全局 legacy 镜像。
  - 新增 `HostPackagesTest.kt`，单元测试共 28 项全绿；真机（小米 XSpace 用户 999）已验证 `scope=u999_com.tencent.mm`、`dataDir=/data/user/999/com.tencent.mm`、8.0.80 分析签名加载与全部核心 Hook 挂载。

### v1.6.3（2026-12-29）

- **自动跟进微信签名**：新增 `.github/workflows/auto-signature.yml`（每周一 + 手动触发）与 `tools/WechatSigScan.java`、`tools/patch_dexkit_elf.py`，自动拉官网最新 APK → DexKit 静态反查 → 门禁通过才提交 `wechat_signatures.json` 到仓库并直接同步 WebDAV 镜像；已实测产出微信 8.0.81 签名（当前 revision 9）。
- **App 端冷启动静默拉取**：新增 `core/OnlineSignature.kt`，`WxGroupApp` 启动后台从仓库/镜像拉取新签名（6 小时节流、防降级、失败静默）；`SignatureActivity` 与后台共用同一份四级源配置。微信更新后无需发新版 App 即可拿到新签名。
- **离线分析器同步收敛**：`core/SignatureAnalyzer.kt` 增加 `getItem(int)` 方法体精确引用会话对象类的强证据，与 CI 的 8.0.81+ 适配器反查规则一致。

### v1.6.2（2026-12-28）

- **微信 8.0.80「分组已读」实测适配**：真机（微信 8.0.80 / versionCode 3204）反查确认 DI 链已变为 `fr0.j1.v(lq3.c4.class) → com.tencent.mm.plugin.messenger.foundation.h2 → Kj() → com.tencent.mm.storage.m4 → b0(String)`，将该链固化进快速路径；`callStorageGetter` 同时兼容 `Kj()` / `ej()` / `Bj()` 与 `.m4` / `.l4` 返回类型。
- **修复 DexKit DI 定位器搜索范围**：8.0.80 的定位器位于顶层混淆包 `fr0.j1`，原先限定 `com.tencent.mm` 导致 `resolvers=0`；改为全 dex 搜索 `static v(Class)`，靠运行时返回类型兼容性裁决，后续版本混淆包名变化也能自愈。
- **自适应解析完善（全链路、零硬编码）**：
  - 存储类按不混淆的日志 TAG `MicroMsg.ConversationStorage` 锚定，DI 定位器全 dex 搜 `static v(Class)`，运行时用 **holder 继承链上的接口** 逐个试探 `v(Class)`（8.0.80 = `lq3.c4`），逐层校验「定位器返回类型 ⊇ 接口 ⊇ holder → getter → 存储类」，全链通过才缓存实例，不再依赖任何硬编码混淆名。
  - 已读方法判据收紧为**同时写 `unReadCount` 与 `unReadMuteCount`** 的 `boolean(String)`；仅含 `unReadCount` 的方法可能是「标未读」（8.0.80 的 `m4.T` 就把未读置 1），只记录不调用。
  - 已读方法按具体存储类分组绑定；`paramTypes()` 空参不限制参数个数的坑改用 `paramCount(0)` 规避。
  - 冷启动发现已知 DI 定位器全不存在时，**提前后台启动自适应**，不等用户第一次点「已读」。
  - 真机（8.0.80）受控验证：临时清空已知候选后，日志 `ConversationStorage: 自适应 fr0.j1.v(lq3.c4) -> com.tencent.mm.plugin.messenger.foundation.h2.Kj() -> com.tencent.mm.storage.m4`，`已读方法=[b0]`（危险的 `T` 被排除），全链自动走通。
- 真机日志确认：`ConversationStorage: fr0.j1.v(lq3.c4) -> com.tencent.mm.plugin.messenger.foundation.h2`、`ConversationStorage 已就绪: com.tencent.mm.storage.m4`。
- `clean assembleRelease testReleaseUnitTest` 通过，23 个单元测试全绿。

### v1.6.1（2026-12-28）

- **「分组已读」自适应解析**：微信更新后 `ConversationStorage` 的 DI 混淆名（`pp0.i1` / `gp0.j1`、`po3.c4` / `tn3.c4`、`l4.b0` 等）会整体重排，导致已读失效。现在保留已知 DI 快速路径，同时在落空时后台用 DexKit 以不混淆的日志 TAG `MicroMsg.ConversationStorage` 锚定存储类，结构反查 holder / DI 定位器 / 已读方法并反射校验，无需手填新版本混淆名即可自愈；只调用含 `unReadCount` 强证据的 `boolean(String)` 方法，不盲试其它同签名方法。
- 同步合入此前积压的 API 24/25 兼容性修复与权限补全、审计文档。
- `compileDebugKotlin` / `assembleRelease` 均通过。

### v1.6.0（2026-10-26）

- **首页重构：从「大色块堆叠」改为紧凑的 iOS 工具类布局**——状态图标块 56→36dp、磁贴图标 44→34dp、卡片间距 20→16dp、卡片圆角 20→18dp、阴影 3→2dp，首屏可见信息量多出约一屏。
- **卡片材质改单层实色**：删掉卡内两档透明渐变和高光叠层（「廉价玻璃 / 发白浑浊 / 白色矩形」的真正来源），浅色用纯白、深色比背景亮一档，只保留 0.5dp 细边与 2dp 极柔阴影。
- **状态信息层级重排**：版本号、运行时间改为纯文本，绿色胶囊只留给「可用 / 已匹配」这类真状态；五行明细锁定 42dp 等高，签名详情左对齐到标签下方（不再贴右边缘、不再挤压状态标签）。
- **顶栏与底栏**：Large Title 展开高度 152→116dp，砍掉状态栏到标题之间那截空白；滚动时顶栏渐显背景色遮罩、标题 28sp 平滑收成 22sp；底栏 58→52dp，选中胶囊收到 10% 主色。
- **旧页面跟随主题**：分组管理 / 签名配置 / 运行日志 / 拖动排序等 AppCompat 页面接入模块的强制深浅色（此前模块强制深色时它们仍跟随系统）。
- **设计令牌统一**：间距、圆角、尺寸、字阶全部收敛到 `WxSpace / WxShape / WxSize / AppTypography`，页面代码不再出现魔法数字。
- 23 个单元测试全绿；`assembleDebug` / `assembleRelease` 均通过。

### v1.5.0（2026-10-24）

- **UI 主题与交互专项审计 + Material 3 渐进式优化**：沿用 Jetpack Compose + Material 3 架构，逐项审计真实源码后做小范围、可审查的补丁（视觉规范、首页、分组管理、主题系统、Compose 代码质量）。
- **微信 8.0.78 适配**：会话适配器与长按菜单宿主类名随版本变更（如 `iq5/a1`→`jo5/y0`、`x3`→`s3`），经 DexKit 限包反查 + Hook 运行时动态锚定自动收编，无需手动改签名即可挂载。
- **内置签名分析器 v1**：模块 App 内新增「签名分析器」页，root 环境下静态 DexKit 反查 Storage / 适配器 / 菜单宿主 / 字段，再用 Hook 运行时实测回传作为最高置信度覆盖，按微信版本生成签名并一键应用到当前版本（适配新微信不必等发版）；首页签名来源标注「分析器 / 内置 / 自定义」三态。
- **已分组会话收纳**：已加入分组的会话在主会话列表自动隐藏（置顶会话除外），列表更清爽。
- 新增 23 个单元测试（含签名 `fields`/`revision` JSON 往返、fallback 顺序等），`assembleDebug` + 单测全绿。

### v1.4.1（2026-10-24）

- 修复「检查更新」永远提示「已是最新」——版本号解析把 1.x 全退化成 `[1]`，导致语义化比较失效。

### v1.4.0（2026-10-24）

- 次版本号递增（含新功能，按项目惯例）。
- 修复会话顺序变化后未重建模型，导致「置顶 / 取消置顶把分组成员打散出来」。
- 修复置顶误判 / 已读不可用 / 切换动画丢失（1.3.12 区间）。

### v1.3.9（2026-10-23）

- 列表点击 / 长按统一改用 `resolveTap`（优先按下探测坐标），修复「置顶后分组第一个成员点不动」。
- 关闭 `DIAG_LOG` 出正式版。

### v1.3.4（2026-10-23）

- 行容器解析改组合验证——名字候选必须真掏得出行 List（3200 渠道包的 r/g 陷阱）。

### v1.3.3（2026-10-23）

- 行容器结构反查沿继承链扫描（3200 渠道包容器字段在父类）；动态解析失败时输出字段形状诊断。
- versionCode 15。

### v1.3.2（2026-10-23）

- 自适应解析：宿主锚定 + 结构校验动态收编适配器，DexKit 反查兜底。
- 编译错误修复（k4Of 可空 / elvis 优先级）；CI 日志诊断增强（失败贴 commit comment）。

### v1.3.1（2026-10-23）

- 运行日志页 + ListView 适配器诊断（适配 3200 渠道包定位用）。
- CI 编译失败修复（const val 作用域）；补镜像账号权限边界文档。

### v1.3.0（2026-10-23）

- **签名镜像凭据轮换**：签名镜像 WebDAV 密码与面板管理 key 解耦（此前两者是同一个串，而密码是硬编码在 APK 里的 —— 等于把后台钥匙公开了）。三处同步：本仓库 `SignatureActivity.kt`、GitHub Secrets `«签名镜像»_WEBDAV_PASS`、服务端。
- 代码里补了一段注释，写明「凭据必然公开，所以服务端必须把账号限制在签名目录内」这个约束。
- 无功能变更；已装 v1.2.x 的用户不升级也能继续用「在线获取」（旧凭据在服务端已失效 → 会回落到 jsDelivr / GitHub raw）。

### v1.2.1（2026-10-23）

- **修「在线获取签名 404」**：签名库 v1.0.1 迁 assets 后在线源仍指向旧 res/raw 路径。
- 在线源升级为四级回退，并新增**私有签名镜像**（Cloudflare 加速国内直连）为第一优先源；jsDelivr / GitHub API / raw 依次兜底，失败时汇总各源原因。
- 新增 CI job `publish-signature`：推送即自动把 `assets/wechat_signatures.json` 同步到签名镜像并回读校验 sha256。

### v1.2.0（2026-10-23）

- **applicationId 更名**：`io.github.wxgroup.reborn` → **`io.github.wxgroup`**（与显示名一起彻底去掉 reborn）。
  - Provider authority 同步改为 `io.github.wxgroup.groups`；代码包名（namespace）保留不动，内部实现零改动。
  - **升级路径**：直接安装新包（与旧包共存）→ 首次启动自动从 `/data/local/tmp` 镜像恢复分组与设置（签名走内置）→ 在 LSPosed 重新启用新包并勾选微信作用域 → 强停微信 → 卸载旧包 `io.github.wxgroup.reborn`。

### v1.1.0（2026-10-23）

- 应用更名：**微信分组·重生 → 微信分组**（applicationId 与数据保持不变，覆盖安装即改名，分组数据不丢）。
- README 全面重写到当前架构与用法。

### v1.0.1（2026-10-23）

- **重大修复：内置签名库移至 assets**。release 包经 aapt2 资源路径优化后 `res/raw/` 路径失效，hook 端从 v1.0.0 起一直读不到内置签名（靠 Provider 兜底）；assets 路径恒定，双进程稳定可读。
- 签名页一键获取：版本匹配状态行、「填充内置签名」、「在线获取最新」（GitHub raw，适配新微信无需发版）。
- manifest 增加 `<queries>` 解决 Android 11+ 包可见性（读取已装微信版本号）。

### v1.0.0（2026-10-23）

- **Jetpack Compose + Material 3 设置界面全面重做**：三 Tab（首页状态总览 / 分组管理 / iOS 风格设置列表）、「海盐薄荷」主题、Large Title 折叠、深浅色跟随。
- 设置界面全量接入 GroupStore 真实数据源：分组增删改序、偏好开关、主题选择全部落盘并实时同步微信进程。
- 分组页：长按拖动排序、右滑重命名、左滑删除、未读红角标、置顶/免打扰快捷开关。
- 新增检查更新（GitHub Releases latest + 语义化版本比较 + 更新弹窗）；正式签名发布流程（本地 keystore / CI Secrets 双通道）。
- 主题系统：8 套主题 + 单组独立配色 + 深浅色，取色与微信进程内渲染共用一套令牌。

### v0.1.x（2026-10-17 ~ 10-20，详见旧版 README 历史）

- libxposed API 82 → 102 迁移；适配微信 8.0.79 混淆重排（签名 revision 7）。
- 内联折叠收纳组（接管 BaseAdapter 虚拟行模型）；微信内建分组 / 批量成员管理 / 分组备份导入导出。
- 渲染热路径优化（反射缓存、未读快照、读路径零写入、原子写）；跨进程同步数据竞争修复；同步通道自检与一键 root 修复。

---

## 已知限制

- 微信版本更新频繁，内部类名/字段可能变化；版本不匹配时到签名页「在线获取最新」或手动逆向填写，填错的条目会静默跳过（见 Xposed 日志），不会崩微信。
- 模块 App 的「模块状态」用的是同步镜像通道就绪与否作为代理指标——LSPosed 是否真正激活需在 LSPosed Manager 中确认。
- 本模块仅供学习与研究，使用前请自行评估是否违反微信 ToS 及当地法律。
