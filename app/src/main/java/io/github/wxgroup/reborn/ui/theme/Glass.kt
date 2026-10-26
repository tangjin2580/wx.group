package io.github.wxgroup.reborn.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.Dp
import io.github.wxgroup.reborn.ui.theme.WxShape
import io.github.wxgroup.reborn.ui.theme.WxSize

/* ══════════════════════════════════════════════════════════════════════════════
 * Liquid Glass 材质（v3：克制）
 *
 * ── v2 之后的真实问题 ──
 * 阴影 3dp + 两档透明渐变（0.97→0.93）+ 8% 黑边框，三者叠在一起时：
 *   浅色下卡片边缘发灰、上下有一条说不清的色差，观感「廉价」；
 *   深色下 0.97/0.95 的半透明会在深底上合成一层灰白雾，既不透明也不玻璃。
 *
 * ── v3 的原则（也是 iOS 卡片真正的做法）──
 * · **单层实色**填充：浅色纯白 / 深色比背景亮一档，没有 alpha，没有内部渐变；
 * · 边框 7% 极淡一条，只负责「切边」，不参与明暗；
 * · 阴影 2dp，几乎只是「浮起一点」的暗示，不做大投影；
 * · 高级感来自**背景渐变 + 严格对齐 + 留白节奏**，不是来自叠加材质。
 * ══════════════════════════════════════════════════════════════════════════════ */

/**
 * 卡片填充：单层实色。
 *
 * 故意不用渐变 —— 卡内渐变在大面积浅色上会产生一条横向色差，
 * 是「卡片看起来脏」的常见来源。需要强调块时由调用方显式传 Brush。
 */
@Composable
fun glassFillBrush(): Brush = SolidColor(LocalAppColors.current.glassFillTop)

/**
 * 页面背景：淡蓝灰 → 淡紫的三段过渡。
 *
 * 顶部 12% 保持为 [AppColors.bgGradientTop] 纯色 —— 这样顶栏用同一个颜色填充时
 * 与背景无缝衔接，不会出现「标题栏一条色块」的硬边。
 */
@Composable
fun pageBackgroundBrush(): Brush {
    val c = LocalAppColors.current
    return Brush.verticalGradient(
        0.0f to c.bgGradientTop,
        0.12f to c.bgGradientTop,
        0.55f to c.bgGradientMid,
        1.0f to c.bgGradientBottom
    )
}

/**
 * 统一玻璃卡片。
 *
 * 单层绘制：阴影 → 圆角裁剪 → 填充 → 细边框，没有内层 Surface、没有高光叠层，
 * 因此不会出现「卡片里还有一块白矩形」。
 *
 * @param shape 容器圆角
 * @param fill 填充（默认玻璃渐变；需要纯色强调块时可传纯色）
 * @param borderColor 细边框色
 * @param elevation 环境阴影（默认 3dp）
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: CornerBasedShape = WxShape.card,
    fill: Brush = glassFillBrush(),
    borderColor: Color = LocalAppColors.current.glassBorder,
    elevation: Dp = WxSize.glassShadow,
    content: @Composable ColumnScope.() -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .shadow(elevation = elevation, shape = shape)
            .clip(shape)
            .background(fill)
            .border(WxSize.strokeCard, borderColor, shape)
    ) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}
