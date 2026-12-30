package io.github.wxgroup.reborn.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.wxgroup.reborn.R
import io.github.wxgroup.reborn.core.HostPackages
import io.github.wxgroup.reborn.core.Updater
import io.github.wxgroup.reborn.ui.GroupManageActivity
import io.github.wxgroup.reborn.ui.LogActivity
import io.github.wxgroup.reborn.ui.SignatureActivity
import io.github.wxgroup.reborn.ui.screens.AnalyzerScreen
import io.github.wxgroup.reborn.ui.screens.GroupListScreen
import io.github.wxgroup.reborn.ui.screens.HomeScreen
import io.github.wxgroup.reborn.ui.screens.QuickAction
import io.github.wxgroup.reborn.ui.screens.SettingsScreen
import io.github.wxgroup.reborn.ui.screens.ThemeScreen
import io.github.wxgroup.reborn.ui.state.AppViewModel
import io.github.wxgroup.reborn.ui.state.Tab
import io.github.wxgroup.reborn.ui.theme.LocalAppColors
import io.github.wxgroup.reborn.ui.theme.WxShape
import io.github.wxgroup.reborn.ui.theme.WxSize
import io.github.wxgroup.reborn.ui.theme.WxSpace
import io.github.wxgroup.reborn.ui.theme.pageBackgroundBrush
import io.github.wxgroup.reborn.ui.theme.resolvedDarkTheme
import io.github.wxgroup.reborn.ui.theme.WxRebornTheme

/**
 * 应用根界面：包主题 + 脚手架（顶栏 / 内容 / 悬浮玻璃底栏 / Snackbar）。
 *
 * ── 职责边界 ──
 * 这里只做三件事：**收集状态、接线跳转、提供公共容器**（Snackbar）。
 * 具体决策（某个开关长什么样、列表怎么过滤、状态算不算「正常」）都在各自的
 * Screen / ViewModel 里 —— Controller 不掺和业务，业务也不认识 Activity/Intent。
 *
 * @param vm 状态容器（GroupStore 的 UI 门面）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(vm: AppViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val home by vm.home.collectAsStateWithLifecycle()
    val groupsState by vm.groups.collectAsStateWithLifecycle()

    // 主题 id 与深浅色一起下发：页面配色取自 core.GroupTheme 那一份色板，
    // 与主题页预览、微信进程里真实渲染的行完全同源（以前只传 mode，
    // 结果无论选哪套主题，模块 App 永远是「海盐薄荷」）
    WxRebornTheme(mode = settings.darkMode, themeId = settings.themeId) {
        val colors = LocalAppColors.current
        val context = LocalContext.current

        // 状态栏 / 导航栏图标深浅跟随强制主题（系统自动判定在「强制深色」时可能反色）
        val darkForBars = resolvedDarkTheme(settings.darkMode)
        val view = LocalView.current
        DisposableEffect(darkForBars) {
            val act = context as? Activity
            val w = act?.window
            if (w != null) {
                val c = WindowCompat.getInsetsController(w, view)
                c.isAppearanceLightStatusBars = !darkForBars
                c.isAppearanceLightNavigationBars = !darkForBars
            }
            onDispose {}
        }

        // 当前选中的 Tab；用 rememberSaveable 保证旋转 / 折叠屏切换后不丢
        var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
        // 主题页：从设置进，作为一层覆盖展示（返回即回到底部 Tab）
        var themeOpen by rememberSaveable { mutableStateOf(false) }
        // 目标微信实例选择器（主微信 / 系统分身 / 改包名分身）
        var targetPickerOpen by rememberSaveable { mutableStateOf(false) }
        // 签名分析器：同主题页，作为一层覆盖展示
        var analyzerOpen by rememberSaveable { mutableStateOf(false) }
        // 统一的 Snackbar 通道：删除撤销、创建/重命名反馈都走这里，
        // 不各自弹 Toast（Toast 容易被系统的多条排队淹没，也没有操作按钮）
        val snackbarHost = remember { SnackbarHostState() }

        // Large Title 折叠行为：向上滚动时大标题收成小标题
        val topBarState = rememberTopAppBarState()
        // 切换 Tab 时把顶栏恢复展开：滚动状态是共享的，
        // 不重置会出现「内容已回到顶部、标题却还是折叠小字」的错位
        LaunchedEffect(tab) {
            topBarState.heightOffset = 0f
            topBarState.contentOffset = 0f
        }
        val scrollBehavior: TopAppBarScrollBehavior =
            TopAppBarDefaults.exitUntilCollapsedScrollBehavior(topBarState)

        // ── 通用跳转 ──
        val openMembers: () -> Unit = { context.startActivitySafe<GroupManageActivity>() }
        // 外观与主题走 Compose 页（本文件内覆盖），旧的 ThemeActivity 保留作为兼容入口
        val openTheme: () -> Unit = { themeOpen = true }
        val openSignature: () -> Unit = { context.startActivitySafe<SignatureActivity>() }
        val openAnalyzer: () -> Unit = { analyzerOpen = true }
        val openLog: () -> Unit = { context.startActivitySafe<LogActivity>() }
        // 检查更新：手动触发，无论结果都给反馈
        val checkUpdate: () -> Unit = {
            (context as? Activity)?.let { Updater.check(it, manual = true) }
        }

        // 渐变背景容器（替代原来的纯色 Surface）：低饱和三档过渡，随主题着色
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(pageBackgroundBrush())
        ) {
            Scaffold(
                modifier = Modifier
                    .fillMaxSize()
                    // 关键：把滚动事件传给顶栏，标题才会跟着折叠
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                snackbarHost = { SnackbarHost(snackbarHost) },
                containerColor = Color.Transparent,
                topBar = {
                    // 覆盖层（主题页 / 签名分析器）：顶栏换成「标题 + 返回」
                    if (themeOpen || analyzerOpen) {
                        TopAppBar(
                            title = {
                                Text(
                                    if (themeOpen) stringResource(R.string.settings_theme)
                                    else stringResource(R.string.analyzer_title)
                                )
                            },
                            navigationIcon = {
                                IconButton(onClick = { themeOpen = false; analyzerOpen = false }) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = stringResource(R.string.nav_back)
                                    )
                                }
                            },
                            // 不透明顶栏：透明时正文会从下面透上来，和标题叠字（重影）
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = colors.bgGradientTop,
                                scrolledContainerColor = colors.bgGradientTop,
                                titleContentColor = colors.textPrimary
                            )
                        )
                    } else {
                        // ── 顶栏「滚动渐隐」──
                        // collapsedFraction: 0 = 大标题全展开，1 = 已折叠成小标题。
                        // 未滚动时（0）顶栏完全透明——列表本来就从标题下方开始，不需要底色；
                        // 越往下滚越不透明，滚上来的正文被柔和压暗/盖住，同时标题始终可读。
                        // 纯 alpha 渐变，不做实时模糊（minSdk 24 上成本可控）。
                        // 在**绘制阶段**读折叠进度：只触发重绘，不触发重组。
                        // （之前放在 composition 里读，顶栏每帧重组，标题折叠表现异常）
                        val scrimColor = colors.bgGradientTop
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .drawBehind {
                                    val f = scrollBehavior.state.collapsedFraction
                                    val a = ((f - 0.04f) / 0.45f).coerceIn(0f, 1f)
                                    if (a > 0f) {
                                        drawRect(color = scrimColor.copy(alpha = a))
                                    }
                                }
                        ) {
                            LargeTopAppBar(
                                title = {
                                    // 折叠进度：0 = 大标题展开，1 = 已收成单行小标题。
                                    // 只在 title 这一小段里读（下面只有 1~2 个 Text），
                                    // 每帧重组的代价可以忽略；绝不能放到外层 scrim 上读，
                                    // 否则整个顶栏每帧重测，折叠动作会被打断。
                                    val frac = scrollBehavior.state.collapsedFraction
                                    // 首屏副标题：随折叠淡出，并在彻底折叠前移除，避免占位把主标题顶偏
                                    val subAlpha = ((0.50f - frac) / 0.25f).coerceIn(0f, 1f)

                                    // 主标题字号插值：28sp(展开) → 22sp(折叠)。
                                    // 之前写死 headlineMedium，无论折没折叠都是同一个字号，
                                    // 视觉上就"只有位移、没有收缩"。
                                    val titleSize = (28f - 6f * frac.coerceIn(0f, 1f)).sp
                                    // 必须用 Column 收口：Material3 的 title 槽只会摆放单个
                                    // 可组合项，两个 Text 直接并列会被叠在同一位置（重影）。
                                    Column {
                                        Text(
                                            text = if (tab == Tab.HOME) stringResource(R.string.tab_home)
                                            else tab.label,
                                            style = MaterialTheme.typography.headlineMedium.copy(
                                                fontSize = titleSize,
                                                lineHeight = (titleSize.value * 1.18f).sp
                                            ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (tab == Tab.HOME && subAlpha > 0f) {
                                            Text(
                                                stringResource(R.string.home_subtitle),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.graphicsLayer { alpha = subAlpha }
                                            )
                                        }
                                    }
                                },
                                scrollBehavior = scrollBehavior,
                                // 默认 152dp 的展开高度在中文单行标题上会空出一大截，
                                // 收到 116dp：状态栏 → 标题的空白从 ~48dp 降到 ~20dp，
                                // 标题与正文之间也顺带收紧，首屏信息量明显变大。
                                expandedHeight = WxSize.topBarExpanded,
                                collapsedHeight = WxSize.topBarCollapsed,
                                colors = TopAppBarDefaults.largeTopAppBarColors(
                                    // 底色交给上面的 scrim，顶栏本体透明
                                    containerColor = Color.Transparent,
                                    scrolledContainerColor = Color.Transparent,
                                    titleContentColor = colors.textPrimary
                                )
                            )
                        }
                    }
                },
                bottomBar = {
                    if (themeOpen || analyzerOpen) return@Scaffold
                    // iOS 风格底栏：**贴底全宽**，背景一路铺到屏幕底边，
                    // 内部用 navigationBarsPadding 避让导航栏 / 手势条。
                    //
                    // 之前做成「悬浮圆角条 + 底部留 8dp + alpha 0.82」：导航下面那道缝
                    // 会露出滚动内容，白卡 + 白导航 + 内容三方叠出横向白块（就是用户
                    // 看到的「白色矩形 / 残影」）。贴底 + 不透明后缝隙彻底消失。
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SolidColor(colors.navFill))
                    ) {
                        HorizontalDivider(
                            thickness = WxSize.strokeCard,
                            color = colors.glassBorder
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                // 手势安全区：navigationBarsPadding 同时覆盖三键栏与手势条，
                                // 保证底栏内容不会被系统条压住，也不会被内容滚上来穿透。
                                .navigationBarsPadding()
                                .height(WxSize.navBar),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            NavTabItem(
                                selected = tab == Tab.HOME,
                                onClick = { tab = Tab.HOME },
                                icon = Icons.Rounded.Home,
                                label = stringResource(R.string.tab_home)
                            )
                            NavTabItem(
                                selected = tab == Tab.GROUPS,
                                onClick = { tab = Tab.GROUPS },
                                icon = Icons.Rounded.Folder,
                                label = stringResource(R.string.tab_groups)
                            )
                            NavTabItem(
                                selected = tab == Tab.SETTINGS,
                                onClick = { tab = Tab.SETTINGS },
                                icon = Icons.Rounded.Settings,
                                label = stringResource(R.string.tab_settings)
                            )
                        }
                    }
                }
            ) { padding ->
                // 悬浮底栏已由 Scaffold 预留高度；再补 8dp 呼吸位，
                // 确保滚到底时最后一项不会贴着导航上沿（更不会钻到它下面）
                val contentPadding = PaddingValues(
                    top = padding.calculateTopPadding(),
                    bottom = padding.calculateBottomPadding() + WxSpace.sm
                )
                if (themeOpen) {
                    ThemeScreen(
                        themeId = settings.themeId,
                        darkMode = settings.darkMode,
                        previewDark = resolvedDarkTheme(settings.darkMode),
                        groups = groupsState.groups,
                        groupColors = settings.groupColors,
                        onThemeSelected = vm::setTheme,
                        onDarkModeChange = vm::setDarkMode,
                        onGroupColor = vm::setGroupColor,
                        onResetTheme = {
                            vm.setTheme(io.github.wxgroup.reborn.core.GroupTheme.Id.DEFAULT)
                            vm.setDarkMode(io.github.wxgroup.reborn.core.GroupTheme.Mode.SYSTEM)
                        },
                        contentPadding = contentPadding
                    )
                    return@Scaffold
                }
                if (analyzerOpen) {
                    AnalyzerScreen(
                        snackbarHost = snackbarHost,
                        contentPadding = contentPadding
                    )
                    return@Scaffold
                }

                // 页面切换：淡入淡出 + 轻微横向位移
                AnimatedContent(
                    targetState = tab,
                    transitionSpec = {
                        (fadeIn() + slideInHorizontally { it / 8 }) togetherWith
                                (fadeOut() + slideOutHorizontally { -it / 8 })
                    },
                    label = "tabSwitch"
                ) { current ->
                    when (current) {
                        Tab.HOME -> HomeScreen(
                            state = home,
                            contentPadding = contentPadding,
                            onGuideToggle = vm::toggleGuide,
                            onOpenSignature = openSignature,
                            onPickTarget = { targetPickerOpen = true },
                            onQuick = { action ->
                                when (action) {
                                    QuickAction.NEW_GROUP -> openMembers()
                                    QuickAction.MEMBERS -> openMembers()
                                    QuickAction.THEME -> openTheme()
                                    QuickAction.SIGNATURE -> openSignature()
                                    QuickAction.UPDATE -> checkUpdate()
                                    QuickAction.LOG -> openLog()
                                    QuickAction.REFRESH -> vm.refreshAll()
                                }
                            }
                        )

                        Tab.GROUPS -> GroupListScreen(
                            state = groupsState,
                            // 新建 / 重命名都在列表页内弹输入框：名称来自用户真实输入，
                            // 不再用「新分组」「已重命名」这类占位串顶替
                            onCreate = vm::addGroup,
                            onRename = vm::renameGroup,
                            onTogglePin = vm::togglePin,
                            onToggleMute = vm::toggleMute,
                            // 成员管理复用旧版成熟页面
                            onMembers = { openMembers() },
                            // 删除返回被删掉的名字（用于反馈 + 撤销）
                            onDelete = { id -> vm.removeGroup(id)?.group?.name },
                            onUndoDelete = vm::undoRemove,
                            onMove = vm::moveGroup,
                            onRefresh = vm::refreshAll,
                            snackbarHost = snackbarHost,
                            contentPadding = contentPadding
                        )

                        Tab.SETTINGS -> SettingsScreen(
                            state = settings,
                            contentPadding = contentPadding,
                            onTheme = openTheme,
                            onSignature = openSignature,
                            onAnalyzer = openAnalyzer,
                            onLog = openLog,
                            onBadgeDot = vm::setBadgeDot,
                            onHideEmpty = vm::setHideEmptyGroups,
                            onCompact = vm::setCompactRows,
                            onSenders = vm::setShowSenders
                        )
                    }
                }
            }
        }
        if (targetPickerOpen) {
            TargetPickerDialog(
                current = home.target,
                onDismiss = { targetPickerOpen = false },
                onSelect = { t ->
                    vm.selectTarget(t)
                    targetPickerOpen = false
                }
            )
        }
    }
}

/**
 * 目标微信实例选择弹窗。
 *
 * 自动列出所有已安装的微信家族包（含多用户分身）；
 * 若虚拟空间里的分身包名不可见，也可手动输入包名（主用户），
 * 这样任何形态的分身都能被配置与管理。
 */
@Composable
private fun TargetPickerDialog(
    current: HostPackages.Target,
    onDismiss: () -> Unit,
    onSelect: (HostPackages.Target) -> Unit
) {
    val ctx = LocalContext.current
    val candidates = remember { HostPackages.candidates(ctx) }
    var custom by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("目标微信实例") },
        text = {
            Column {
                Text(
                    "选择要管理的微信；主微信与分身的分组、设置、签名互相独立。",
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalAppColors.current.textSecondary
                )
                Spacer(Modifier.height(8.dp))
                candidates.forEach { t ->
                    val selected = t.scope == current.scope
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(t) }
                            .padding(vertical = 10.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (selected) "● ${t.displayName}" else t.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (selected) LocalAppColors.current.primary
                                else LocalAppColors.current.textPrimary
                            )
                            Text(
                                text = t.pkg,
                                style = MaterialTheme.typography.bodySmall,
                                color = LocalAppColors.current.textSecondary
                            )
                        }
                    }
                    HorizontalDivider(color = LocalAppColors.current.glassBorder)
                }
                Spacer(Modifier.height(8.dp))
                TextField(
                    value = custom,
                    onValueChange = { custom = it },
                    singleLine = true,
                    placeholder = { Text("手动输入分身包名，如 com.tencent.mm.clone") },
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(
                    enabled = custom.trim().isNotBlank(),
                    onClick = {
                        val pkg = custom.trim()
                        if (pkg.isNotBlank()) onSelect(HostPackages.Target(pkg, 0, pkg))
                    }
                ) { Text("使用输入的包名") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}

/**
 * 底部导航的单个 Tab 项（悬浮玻璃条内）。
 *
 * 选中态：图标与文字用主题主色，背后垫一块主色低透明度的圆角胶囊（iOS 选中高亮），
 * 未选中用低饱和描边色 —— 切换有 animateColorAsState 的轻过渡（见 WxRebornTheme）。
 */
@Composable
private fun RowScope.NavTabItem(
    selected: Boolean,
    onClick: () -> Unit,
    icon: ImageVector,
    label: String
) {
    val colors = LocalAppColors.current
    // 选中胶囊：10% 主色，非常轻 —— 它只负责「圈出当前位置」，
    // 不该像一块实心按钮压在底栏上。原来 14% + 20dp 横内边距显得又宽又重。
    val pillColor by animateColorAsState(
        targetValue = if (selected) colors.primary.copy(alpha = 0.10f) else Color.Transparent,
        label = "navPill"
    )
    val iconColor by animateColorAsState(
        targetValue = if (selected) colors.primary else colors.textSecondary,
        label = "navIcon"
    )
    val textColor by animateColorAsState(
        targetValue = if (selected) colors.primary else colors.textSecondary,
        label = "navText"
    )
    // 整格可点（点击区完整），选中胶囊只包住「图标 + 文字」，不铺满整格
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .clickable(onClick = onClick, role = Role.Tab)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .clip(WxShape.pill)
                .background(pillColor)
                .padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier.size(WxSize.iconNav)
            )
            Spacer(Modifier.height(1.dp))
            Text(
                text = label,
                fontSize = 10.sp,
                lineHeight = 13.sp,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                color = textColor
            )
        }
    }
}

/** 稳妥跳转：目标 Activity 不存在（如被裁剪）时静默失败，不崩 */
private inline fun <reified T : Activity> Context.startActivitySafe() {
    try {
        startActivity(Intent(this, T::class.java))
    } catch (_: Throwable) {
    }
}
