package io.github.wxgroup.reborn.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wxgroup.reborn.ui.components.CollapsibleCard
import io.github.wxgroup.reborn.ui.components.HairlineDivider
import io.github.wxgroup.reborn.ui.components.MetaRow
import io.github.wxgroup.reborn.ui.components.StatusLevel
import io.github.wxgroup.reborn.ui.components.WxCard
import io.github.wxgroup.reborn.ui.components.clickableOnce
import io.github.wxgroup.reborn.ui.state.HomeUiState
import io.github.wxgroup.reborn.ui.state.SignatureStatus
import io.github.wxgroup.reborn.ui.theme.IconBlue
import io.github.wxgroup.reborn.ui.theme.IconOrange
import io.github.wxgroup.reborn.ui.theme.IconPurple
import io.github.wxgroup.reborn.ui.theme.IconTeal
import io.github.wxgroup.reborn.ui.theme.LocalAppColors
import io.github.wxgroup.reborn.ui.theme.WxShape
import io.github.wxgroup.reborn.ui.theme.WxSize
import io.github.wxgroup.reborn.ui.theme.WxSpace

/* ══════════════════════════════════════════════════════════════════════════════
 * 首页：运行状态仪表盘
 *
 * ── 这一版在解决什么 ──
 * 上一版把「iOS 液态玻璃」做成了「大色块 + 大圆角 + 大阴影 + 大留白」：
 * 56dp 的渐变绿块、56dp 的渐变磁贴、3dp 阴影、20dp 卡间距叠在一起，
 * 首屏只剩两个半区块，信息密度极低，观感也显得廉价。
 *
 * 现在按 iOS 工具类 App 的真实比例重排：
 *   · 图标块 36dp（状态）/ 34dp（磁贴），圆角 = 边长约 1/3；
 *   · 卡内边距 12dp、行高锁 42dp，五行严格共用同一套对齐；
 *   · 卡片实色、无内部渐变、无高光、阴影 2dp —— 靠留白和对齐撑高级感；
 *   · 颜色只承担语义：绿=正常/可用/已匹配，橙=待处理，红=出错，其余一律中性。
 *
 * ── 信息层级 ──
 *   1) 一句话结论（图标 + 结论 + 一句解释）
 *   2) 五行链路明细（版本号是「值」，不是「状态」，所以只给纯文本）
 *   3) 常用操作 4 个磁贴
 *   4) 使用说明（折叠）+ 诊断类低频操作
 * ══════════════════════════════════════════════════════════════════════════════ */

/** 首页可触发的动作（AppRoot 负责接线） */
enum class QuickAction {
    NEW_GROUP, MEMBERS, THEME, SIGNATURE, UPDATE, LOG, REFRESH
}

@Composable
fun HomeScreen(
    state: HomeUiState,
    contentPadding: PaddingValues,
    onQuick: (QuickAction) -> Unit,
    onGuideToggle: () -> Unit,
    onOpenSignature: () -> Unit,
    onPickTarget: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(
            start = WxSpace.screen,
            end = WxSpace.screen,
            top = contentPadding.calculateTopPadding(),
            bottom = contentPadding.calculateBottomPadding()
        ),
        verticalArrangement = Arrangement.spacedBy(WxSpace.betweenCards)
    ) {
        item { StatusDashboard(state = state, onOpenSignature = onOpenSignature, onPickTarget = onPickTarget) }

        item {
            Column {
                SectionLabel("常用操作")
                QuickActions(onQuick = onQuick)
            }
        }

        item {
            CollapsibleCard(
                title = "使用说明",
                expanded = state.guideExpanded,
                onToggle = onGuideToggle,
                text = state.guideText
            )
        }

        item { SecondaryActions(onQuick = onQuick) }
    }
}

/** 区块标题：13sp、中性灰、与卡片左边缘对齐（不额外缩进，避免「标题比卡片凸出」） */
@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = LocalAppColors.current.textSecondary,
        modifier = Modifier.padding(start = WxSpace.xs, bottom = WxSpace.sectionGap)
    )
}

/* ── 状态总览 ─────────────────────────────────────────────────────────────── */

/** 一句话结论（由界面层根据 facts 推导，VM 只提供事实） */
private data class Overview(
    val level: StatusLevel,
    val title: String,
    val summary: String,
    val icon: ImageVector
)

/**
 * 链路判定：逐环检查，第一处不通就停在那里告诉用户。
 *
 * 顺序很重要 —— 必须是「App 装了 → 通道通了 → 签名匹配了 → Hook 生效了」这条依赖链，
 * 否则会出现「前面没通却提示后面有问题」的误导。
 */
private fun overviewOf(state: HomeUiState): Overview = when {
    !state.channelReady -> Overview(
        StatusLevel.ERROR,
        "通信通道未就绪",
        "App 的改动还传不到微信，需要授权创建跨进程镜像",
        Icons.Rounded.ErrorOutline
    )

    state.signatureStatus != SignatureStatus.MATCHED -> Overview(
        StatusLevel.WARN,
        "签名待配置",
        "存在有效方法签名后 Hook 才能挂上",
        Icons.Rounded.Code
    )

    !state.wechatInstalled -> Overview(
        StatusLevel.WARN,
        "未检测到微信",
        "安装微信后可自动识别版本与内置签名",
        Icons.Rounded.Folder
    )

    !state.hookActive -> Overview(
        StatusLevel.WARN,
        "尚未在微信中生效",
        "请在 LSPosed 勾选本模块作用域「微信」，并强停微信后重开",
        Icons.Rounded.Refresh
    )

    else -> Overview(
        StatusLevel.OK,
        "运行正常",
        "收纳组已按当前分组与主题渲染",
        Icons.Rounded.CheckCircle
    )
}

@Composable
private fun StatusDashboard(
    state: HomeUiState,
    onOpenSignature: () -> Unit,
    onPickTarget: () -> Unit
) {
    val colors = LocalAppColors.current
    val ov = overviewOf(state)
    val statusColor = when (ov.level) {
        StatusLevel.OK -> colors.success
        StatusLevel.WARN -> colors.warning
        StatusLevel.ERROR -> colors.error
        StatusLevel.NEUTRAL -> colors.textSecondary
    }

    WxCard {
        Column {
            // ── 结论区 ──
            // 图标块从 56dp 收到 36dp，并且去掉「主色→压暗」的渐变：
            // 一块纯色 + 白图标就够，渐变只会让它看起来像一颗按钮。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = WxSpace.cardPadH, vertical = WxSpace.cardPadV + 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(WxSize.heroIcon)
                        .clip(WxShape.hero)
                        .background(statusColor),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = ov.icon,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(WxSize.iconHero)
                    )
                }
                Spacer(Modifier.width(WxSpace.gapIconText))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = ov.title,
                            fontSize = 17.sp,
                            lineHeight = 22.sp,
                            color = colors.textPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        // 正常态一个 6dp 小点：比文字多一重冗余（色弱 / 截图都可读），
                        // 但比胶囊轻得多，不会和标题抢注意力。
                        if (ov.level == StatusLevel.OK) {
                            Spacer(Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(WxShape.pill)
                                    .background(colors.success)
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = ov.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            HairlineDivider(startIndent = WxSpace.cardPadH, endIndent = WxSpace.cardPadH)

            // ── 链路明细 ──
            // 版本号是「值」不是「状态」：纯文本，不套胶囊。
            // 胶囊只留给真正的状态（可用 / 已匹配），否则满屏绿色就看不出重点。
            MetaRow(
                label = "模块版本",
                value = state.appVersion,
                icon = Icons.Rounded.Info
            )
            HairlineDivider(startIndent = WxSpace.cardPadH, endIndent = WxSpace.cardPadH)
            MetaRow(
                label = "目标微信实例",
                value = if (state.target.user == 0) "主微信" else "分身 · 用户 ${state.target.user}",
                detail = state.target.displayName,
                icon = Icons.Rounded.Android,
                modifier = Modifier.clickableOnce(onClick = onPickTarget)
            )
            HairlineDivider(startIndent = WxSpace.cardPadH, endIndent = WxSpace.cardPadH)
            MetaRow(
                label = "微信版本",
                value = state.wechatVersion,
                icon = Icons.Rounded.Android
            )
            HairlineDivider(startIndent = WxSpace.cardPadH, endIndent = WxSpace.cardPadH)
            MetaRow(
                label = "通信通道",
                value = if (state.channelReady) "可用" else "不可用",
                level = if (state.channelReady) StatusLevel.OK else StatusLevel.ERROR,
                icon = Icons.Rounded.SwapHoriz
            )
            HairlineDivider(startIndent = WxSpace.cardPadH, endIndent = WxSpace.cardPadH)
            // 「多久之前」是时间，不是状态 —— 用纯文本 + 6dp 活跃点表达，
            // 时间本身不适合做成胶囊（「1 分钟前」被框成绿色标签很怪）。
            MetaRow(
                label = "微信运行",
                value = hookLabel(state),
                dotColor = if (state.hookActive) colors.success else null,
                icon = Icons.Rounded.Sync
            )
            HairlineDivider(startIndent = WxSpace.cardPadH, endIndent = WxSpace.cardPadH)
            // 签名详情挂在**标签下方左对齐**，不再挂到右侧取值下面 ——
            // 挂右侧时长文本会一路顶到卡片边缘，看起来像溢出、也挤压状态胶囊。
            MetaRow(
                label = "签名配置",
                value = when (state.signatureStatus) {
                    SignatureStatus.MATCHED -> "已匹配"
                    SignatureStatus.MISSING -> "未配置"
                    SignatureStatus.ERROR -> "错误"
                },
                detail = state.signatureSummary,
                level = when (state.signatureStatus) {
                    SignatureStatus.MATCHED -> StatusLevel.OK
                    SignatureStatus.MISSING -> StatusLevel.WARN
                    SignatureStatus.ERROR -> StatusLevel.ERROR
                },
                icon = Icons.Rounded.Code
            )

            // 需要行动时给一个明确入口（比藏在角落的灰字有用得多）
            if (state.signatureStatus != SignatureStatus.MATCHED) {
                HairlineDivider(startIndent = WxSpace.cardPadH, endIndent = WxSpace.cardPadH)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickableOnce(onClick = onOpenSignature)
                        .padding(horizontal = WxSpace.cardPadH, vertical = WxSpace.md),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Code,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(WxSize.iconRow)
                    )
                    Spacer(Modifier.width(WxSpace.gapIconText))
                    Text(
                        text = "前往「微信签名配置」",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.primary,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

/** Hook 最近一次运行时间的人话表达 */
private fun hookLabel(state: HomeUiState): String {
    if (state.hookLastRunAt <= 0L) return "从未"
    val diff = System.currentTimeMillis() - state.hookLastRunAt
    val min = diff / 60_000L
    return when {
        min < 1 -> "刚刚"
        min < 60 -> "${min} 分钟前"
        min < 60 * 24 -> "${min / 60} 小时前"
        else -> "${min / 60 / 24} 天前"
    }
}

/* ── 常用操作 ─────────────────────────────────────────────────────────────── */

/**
 * 四个高频入口，2×2 排布。
 *
 * 统一规则（四个磁贴逐个对齐，不允许任何一个不同）：
 *   圆角 [WxShape.card]、内边距 12dp、图标块 34dp、标题 15sp Medium、副标题 12sp、
 *   箭头 14dp 固定在右上角、最小高度 [WxSize.tileHeight]。
 *
 * 不放更多：一次望去四个最好挑，第五个开始就是列表而不是「常用」了。
 */
@Composable
private fun QuickActions(onQuick: (QuickAction) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(WxSpace.md)) {
        Row(horizontalArrangement = Arrangement.spacedBy(WxSpace.md)) {
            ActionTile(
                icon = Icons.Rounded.Add,
                tint = IconBlue,
                title = "新建分组",
                subtitle = "命名后添加成员",
                onClick = { onQuick(QuickAction.NEW_GROUP) },
                modifier = Modifier.weight(1f)
            )
            ActionTile(
                icon = Icons.Rounded.Folder,
                tint = IconTeal,
                title = "成员管理",
                subtitle = "调整组内会话",
                onClick = { onQuick(QuickAction.MEMBERS) },
                modifier = Modifier.weight(1f)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(WxSpace.md)) {
            ActionTile(
                icon = Icons.Rounded.Palette,
                tint = IconPurple,
                title = "外观与主题",
                subtitle = "8 套内置主题",
                onClick = { onQuick(QuickAction.THEME) },
                modifier = Modifier.weight(1f)
            )
            ActionTile(
                icon = Icons.Rounded.Code,
                tint = IconOrange,
                title = "签名配置",
                subtitle = "匹配微信版本",
                onClick = { onQuick(QuickAction.SIGNATURE) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/**
 * 功能色图标块：**实心彩色 + 白图标，无渐变**。
 *
 * iOS 本身就是两层图标语言：主屏/磁贴这类「大入口」用实心色块，设置列表这类
 * 「行内小图标」用浅底彩图标。首页磁贴属于前者，所以保持实心 —— 34dp 的方块
 * 上做「上亮下暗」的渐变看不出层次，只会在边缘多一圈脏色，直接去掉即可。
 */
@Composable
private fun FeatureIconBox(
    tint: Color,
    icon: ImageVector,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(WxSize.tileIcon)
            .clip(WxShape.tile)
            .background(tint),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(WxSize.iconTile)
        )
    }
}

@Composable
private fun ActionTile(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppColors.current
    WxCard(modifier = modifier.clickableOnce(onClick = onClick)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = WxSize.tileHeight)
                .padding(WxSpace.cardPadH)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) {
                FeatureIconBox(tint = tint, icon = icon)
                Spacer(Modifier.weight(1f))
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = colors.textSecondary.copy(alpha = 0.45f),
                    modifier = Modifier.size(14.dp)
                )
            }
            Spacer(Modifier.height(WxSpace.md))
            Text(
                text = title,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                color = colors.textPrimary,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(1.dp))
            Text(
                text = subtitle,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/* ── 次级入口：低频操作收在这里 ────────────────────────────────────────── */

@Composable
private fun SecondaryActions(onQuick: (QuickAction) -> Unit) {
    val colors = LocalAppColors.current
    WxCard {
        Column {
            SecondaryRow(
                icon = Icons.Rounded.Refresh,
                title = "重新检测",
                subtitle = "重读通道、微信版本与运行状态",
                onClick = { onQuick(QuickAction.REFRESH) }
            )
            HairlineDivider(startIndent = WxSpace.cardPadH, endIndent = WxSpace.cardPadH)
            SecondaryRow(
                icon = Icons.Rounded.Terminal,
                title = "运行日志与诊断",
                subtitle = "查看 Hook 侧落盘的最新日志",
                onClick = { onQuick(QuickAction.LOG) }
            )
            HairlineDivider(startIndent = WxSpace.cardPadH, endIndent = WxSpace.cardPadH)
            SecondaryRow(
                icon = Icons.Rounded.Update,
                title = "检查更新",
                subtitle = "在 GitHub 上查找新版本",
                onClick = { onQuick(QuickAction.UPDATE) }
            )
            HairlineDivider(startIndent = WxSpace.cardPadH, endIndent = WxSpace.cardPadH)
            Text(
                text = "诊断类操作收在这里：它们不是日常路径，堆在首屏只会稀释真正重要的状态信息。",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier.padding(
                    horizontal = WxSpace.cardPadH,
                    vertical = WxSpace.cardPadV
                )
            )
        }
    }
}

@Composable
private fun SecondaryRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    val colors = LocalAppColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = WxSize.rowItem)
            .clickableOnce(onClick)
            .padding(horizontal = WxSpace.cardPadH, vertical = WxSpace.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(WxSize.iconRow)
        )
        Spacer(Modifier.width(WxSpace.gapIconText))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textPrimary
            )
            Spacer(Modifier.height(1.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        }
    }
}
