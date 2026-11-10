package top.xxtauto.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

/**
 * 设计 token —— 圆角、间距、动效。
 *
 * 来源：Kimi 的粉色可爱风方案。核心变化是**圆角整体上移一档**：
 * 可爱感的主要来源是圆角与留白，不是颜色浓度。
 */
object XxtDimens {
    // 圆角：chip/徽标 12 · 输入框/小卡片 16 · 大卡片 20 · 按钮 50%
    val radiusSm = 12.dp
    val radiusMd = 16.dp
    val radiusLg = 20.dp

    /** 按钮 / chip 的"全圆角"。 */
    val pill = RoundedCornerShape(50)

    val shapeSm = RoundedCornerShape(radiusSm)
    val shapeMd = RoundedCornerShape(radiusMd)
    val shapeLg = RoundedCornerShape(radiusLg)

    // 间距：保持不动（信息密度优先）
    val spaceXs = 4.dp
    val spaceSm = 8.dp
    val spaceMd = 16.dp
    val spaceLg = 24.dp

    /** 卡片描边宽度（Kimi：用描边代替阴影，白底阴影在粉背景上显脏）。 */
    val hairline = 1.dp

    /** 紧急项左侧竖条宽度。 */
    val urgentBar = 4.dp
}

object XxtMotion {
    /** 按压缩放 0.97，100ms */
    const val pressScale = 0.97f
    const val pressMs = 100

    /** 卡片列表出现：上移 12dp + 淡入，250ms，项间错峰 30ms */
    const val listItemMs = 250
    const val listItemStaggerMs = 30
    const val listItemRiseDp = 12

    /** 面板展开/收起 300ms */
    const val panelMs = 300

    /** 完成时的一次 ✓ 弹跳 400ms */
    const val doneBounceMs = 400
}