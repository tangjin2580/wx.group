package io.github.wxgroup.reborn.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wxgroup.reborn.ui.theme.GlassCard
import io.github.wxgroup.reborn.ui.theme.LocalAppColors
import io.github.wxgroup.reborn.ui.theme.glassFillBrush
import io.github.wxgroup.reborn.ui.theme.WxShape
import io.github.wxgroup.reborn.ui.theme.WxSize
import io.github.wxgroup.reborn.ui.theme.WxSpace

/* ══════════════════════════════════════════════════════════════════════════════
 * 通用组件层
 *
 * 放的是**跨页面复用**的容器与状态组件，业务无关。
 * 目的：同一个「卡片」在全-app只有一个实现 —— 圆角、描边、内边距由这里统一，
 * 页面代码只关心内容，不再各自贴一串 Modifier。
 * ══════════════════════════════════════════════════════════════════════════════ */

/**
 * 统一卡片容器（Liquid Glass 材质）。
 *
 * 全项目卡片的形状 / 半透明填充 / 高光描边 / 柔阴影策略都在这里，
 * 避免各页面写出四种微差的圆角或背景。视觉细节见 [GlassCard]（半透明渐变 + 高光描边，
 * 不用实时模糊，性能安全）。[containerColor] 仅在需要纯色块（如强调）时传，
 * 默认走玻璃渐变。
 */
@Composable
fun WxCard(
    modifier: Modifier = Modifier,
    containerColor: Color? = null,
    borderColor: Color = LocalAppColors.current.glassBorder,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    GlassCard(
        modifier = modifier,
        fill = containerColor?.let { Brush.linearGradient(listOf(it, it)) } ?: glassFillBrush(),
        borderColor = borderColor,
        content = content
    )
}

/**
 * 状态标签：图标 + 文字 + 语义底色。
 *
 * ⚠️ 状态**不能只靠颜色传达** —— 色弱用户在绿/红之间几乎分不出差别。
 * 所以每个状态都配了形状明确的图标（✓ / ! / i）和文字，颜色只是第三重冗余。
 *
 * ⚠️ **只用于真状态**（可用 / 已匹配 / 未就绪…）。
 * 版本号、时间这类「取值」一律走纯文本 —— 满屏绿胶囊会让整张卡片失去重点。
 *
 * @param level 语义级别：ok / warn / error / neutral
 */
@Composable
fun StatusPill(
    text: String,
    level: StatusLevel,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppColors.current
    val (fg, bg, icon) = when (level) {
        StatusLevel.OK -> Triple(colors.success, colors.success.copy(alpha = 0.12f), Icons.Rounded.CheckCircle)
        StatusLevel.WARN -> Triple(colors.warning, colors.warning.copy(alpha = 0.14f), Icons.Rounded.Info)
        StatusLevel.ERROR -> Triple(colors.error, colors.error.copy(alpha = 0.12f), Icons.Rounded.ErrorOutline)
        StatusLevel.NEUTRAL -> Triple(colors.textSecondary, colors.textSecondary.copy(alpha = 0.12f), Icons.Rounded.Info)
    }
    Surface(
        modifier = modifier,
        shape = WxShape.pill,
        color = bg,
        contentColor = fg
    ) {
        // 胶囊整体压到 20dp 高：图标 11dp、字 11sp，比原来小一圈，
        // 这样右侧状态不会在视觉上压过左侧的标签。
        Row(
            modifier = Modifier.padding(start = 7.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(11.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = text,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

/** [StatusPill] 的语义级别 */
enum class StatusLevel { OK, WARN, ERROR, NEUTRAL }

/** 语义级别 → 语义色（图标 / 圆点 / 强调文字共用同一份映射） */
@Composable
fun StatusLevel.color(): Color {
    val c = LocalAppColors.current
    return when (this) {
        StatusLevel.OK -> c.success
        StatusLevel.WARN -> c.warning
        StatusLevel.ERROR -> c.error
        StatusLevel.NEUTRAL -> c.textSecondary
    }
}

/**
 * 键值行：左标签（可带详情）+ 右取值（纯文本或状态标签）。
 *
 * ── 布局规则（首页五行严格共用）──
 * · 行高下限 [WxSize.rowMeta]，所有行由同一套 padding 与对齐决定，不会各行一个高度；
 * · 左侧图标 18dp 固定宽，标签因此全部左对齐在同一条竖线上；
 * · 右侧取值右对齐，与标签之间至少留 12dp，**永不相接**；
 * · 详情（[detail]）放在标签正下方、左对齐，**不贴右边缘** ——
 *   原先它挂在右侧取值下面，长文本会一直顶到卡片边，看起来像溢出。
 *
 * @param level 非空时右侧渲染语义胶囊；为空则渲染普通文本（版本号、时间走这条）
 * @param detail 标签下方的补充说明，最多两行
 * @param dotColor 普通文本取值前的小圆点（用「运行中」这类活跃状态，比胶囊轻）
 */
@Composable
fun MetaRow(
    label: String,
    value: String,
    level: StatusLevel? = null,
    detail: String? = null,
    icon: ImageVector? = null,
    dotColor: Color? = null,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppColors.current
    // 详情挂在 Row **外面**：
    // 放进左列会让整行变高，右侧状态胶囊随「两行内容」垂直居中而错位；
    // 放外面后 Row 恒为单行高度，胶囊严格与标签同轴，五行行高也完全一致。
    val detailIndent = if (icon != null) {
        WxSpace.cardPadH + WxSize.iconRow + WxSpace.gapIconText
    } else {
        WxSpace.cardPadH
    }
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = WxSize.rowMeta)
                .padding(horizontal = WxSpace.cardPadH),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(WxSize.iconRow)
                )
                Spacer(Modifier.width(WxSpace.gapIconText))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(WxSpace.md))
            when {
                level != null -> StatusPill(text = value, level = level)
                else -> Row(verticalAlignment = Alignment.CenterVertically) {
                    if (dotColor != null) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(WxShape.pill)
                                .background(dotColor)
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        if (!detail.isNullOrEmpty()) {
            Text(
                text = detail,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = colors.textSecondary.copy(alpha = 0.85f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(
                    start = detailIndent,
                    end = WxSpace.cardPadH,
                    bottom = WxSpace.sm
                )
            )
        }
    }
}

/**
 * 卡片内的分隔线。
 *
 * 默认缩进到卡片内边距（12dp），与卡片里的文字块同宽；
 * 传 [startIndent] 可以让它对齐到「图标之后」的文字起点（iOS 列表习惯）。
 */
@Composable
fun HairlineDivider(
    modifier: Modifier = Modifier,
    startIndent: Dp = WxSpace.cardPadH,
    endIndent: Dp = WxSpace.cardPadH
) {
    val colors = LocalAppColors.current
    HorizontalDivider(
        modifier = modifier.padding(start = startIndent, end = endIndent),
        thickness = WxSize.strokeCard,
        color = colors.outlineVariant
    )
}

/**
 * 空状态 / 异常状态页。
 *
 * 统一处理四种「没有数据」的场景：列表为空、加载中、搜索无命中、读取异常。
 * 每种都给图标 + 主文案 + 可选次文案 + 可选操作按钮，避免页面各自堆一个居中 TextView。
 */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    message: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val colors = LocalAppColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = WxSpace.xxxl, vertical = WxSpace.xxxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier.size(56.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(28.dp)
            )
        }
        Spacer(Modifier.height(WxSpace.md))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = colors.textPrimary,
            fontWeight = FontWeight.Medium
        )
        if (!message.isNullOrEmpty()) {
            Spacer(Modifier.height(WxSpace.xs))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(WxSpace.lg))
            OutlinedButton(onClick = onAction, shape = WxShape.control) {
                Text(text = actionLabel, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/**
 * 主按钮：高度 44dp、圆角走控件令牌、背景取当前主题主色。
 * 前景色用 [AppColors.onPrimary]（按主色亮度自动取黑/白），亮色主题也不会看不清。
 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = LocalAppColors.current
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(WxSize.button),
        shape = WxShape.control,
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.primary,
            contentColor = colors.onPrimary,
            disabledContainerColor = colors.disabled,
            disabledContentColor = colors.cardBg
        )
    ) {
        Text(text = text, style = MaterialTheme.typography.labelLarge)
    }
}

/** 次要按钮：主色描边 + 透明底，与主按钮成对出现 */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppColors.current
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.height(WxSize.button),
        shape = WxShape.control,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary)
    ) {
        Text(text = text, style = MaterialTheme.typography.labelLarge)
    }
}

/** 危险操作按钮：语义错误色实心，与「删除」这类不可逆动作视觉绑定 */
@Composable
fun DangerButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppColors.current
    Button(
        onClick = onClick,
        modifier = modifier.height(WxSize.button),
        shape = WxShape.control,
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.error,
            contentColor = Color.White
        )
    ) {
        Text(text = text, style = MaterialTheme.typography.labelLarge)
    }
}

/** 开关（统一跟随当前主题主色） */
@Composable
fun WxSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val colors = LocalAppColors.current
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        colors = SwitchDefaults.colors(
            checkedThumbColor = colors.onPrimary,
            checkedTrackColor = colors.primary,
            uncheckedThumbColor = colors.controlThumb,
            uncheckedTrackColor = colors.textSecondary.copy(alpha = 0.35f),
            uncheckedBorderColor = Color.Transparent
        )
    )
}

/** 区块小标题（卡片外的分组标题，如「快捷操作」） */
@Composable
fun SectionTitle(text: String) {
    val colors = LocalAppColors.current
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = colors.textSecondary,
        modifier = Modifier.padding(start = WxSpace.lg, bottom = WxSpace.sm)
    )
}

/** 圆形色样（主题预览里展示主色 / 背景 / 文字 / 强调等单个色值） */
@Composable
fun ColorDot(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
    selected: Boolean = false
) {
    val colors = LocalAppColors.current
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(color)
            // 选中态加一圈外环 + 极淡描边：靠「形状」而不是「换个颜色」表达选中
            .then(
                if (selected) Modifier.border(WxSize.strokeControl, colors.onPrimary, CircleShape)
                else Modifier.border(WxSize.strokeCard, colors.outlineVariant, CircleShape)
            ),
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = androidx.compose.ui.graphics.Color.White,
                modifier = Modifier.size(12.dp)
            )
        }
    }
}
