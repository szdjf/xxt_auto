package top.xxtauto.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 应用主题（v2：粉嫩可爱风）。
 *
 * 两个决策（沿袭上一版并加强）：
 * 1. **不用 dynamicColor** —— 工具类 App 需要稳定的状态色语义（未交/紧急/已交/过期），
 *    跟随壁纸取色会让状态色失去一致性，也会破坏"粉"的一致性。
 * 2. 状态色不属于 Material 的 ColorScheme，用 CompositionLocal 下发；
 *    界面统一走 `MaterialTheme.xxt.stateUrgent` 这类入口，禁止硬编码 hex。
 */

data class XxtStateColors(
    val pendingFg: Color,
    val pendingBg: Color,
    /** 未交徽标描边（Kimi 评审：未交降为"白底 + 主色描边 + 主色文字"）。 */
    val pendingBorder: Color,
    val urgentFg: Color,
    val urgentBg: Color,
    /** 紧急项左侧竖条（醒目优先）。 */
    val urgentBar: Color,
    val doneFg: Color,
    val doneBg: Color,
    val expiredFg: Color,
    val expiredBg: Color,
    /** 卡片/输入框描边：浅粉，**禁止中性灰**。 */
    val outlinePink: Color,
    /** 大号数字专用深粉。 */
    val brandDeep: Color,
    /** Tab 未选中文字。 */
    val tabInactive: Color,
    /** 结论卡副信息（深玫灰，≥4.5:1）。 */
    val containerMuted: Color,
    val divider: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    /** 第三级文字（2026-11-28 加）：已完成项 / 辅助说明，比次级更浅。 */
    val textTertiary: Color,
    /** 已完成徽标底（淡绿灰，2026-11-28 加）。 */
    val doneBadgeBg: Color,
    /** 进度条底槽（2026-11-28 加）。 */
    val progressTrack: Color,
    /** 输入框填充底（浅粉）。 */
    val inputFill: Color,
    val logDebug: Color,
    val logInfo: Color,
    val logWarn: Color,
    val logError: Color,
)

private val LightStateColors = XxtStateColors(
    pendingFg = StatePendingFgLight,
    pendingBg = StatePendingBgLight,
    pendingBorder = StatePendingBorderLight,
    urgentFg = StateUrgentFgLight,
    urgentBg = StateUrgentBgLight,
    urgentBar = StateUrgentBar,
    doneFg = StateDoneFgLight,
    doneBg = StateDoneBgLight,
    expiredFg = StateExpiredFgLight,
    expiredBg = StateExpiredBgLight,
    outlinePink = OutlinePinkLight,
    brandDeep = BrandDeepLight,
    tabInactive = TabInactiveLight,
    containerMuted = BrandMutedOnContainerLight,
    divider = DividerLight,
    textPrimary = TextPrimaryLight,
    textSecondary = TextSecondaryLight,
    textTertiary = TextTertiaryLight,
    doneBadgeBg = DoneBadgeBgLight,
    progressTrack = ProgressTrackLight,
    inputFill = InputFillLight,
    logDebug = LogDebugLight,
    logInfo = LogInfoLight,
    logWarn = LogWarnLight,
    logError = LogErrorLight,
)

private val DarkStateColors = XxtStateColors(
    pendingFg = StatePendingFgDark,
    pendingBg = StatePendingBgDark,
    pendingBorder = StatePendingBorderDark,
    urgentFg = StateUrgentFgDark,
    urgentBg = StateUrgentBgDark,
    urgentBar = StateUrgentFgDark,
    doneFg = StateDoneFgDark,
    doneBg = StateDoneBgDark,
    expiredFg = StateExpiredFgDark,
    expiredBg = StateExpiredBgDark,
    outlinePink = OutlinePinkDark,
    brandDeep = BrandDeepDark,
    tabInactive = TabInactiveDark,
    containerMuted = BrandOnContainerDark,
    divider = DividerDark,
    textPrimary = TextPrimaryDark,
    textSecondary = TextSecondaryDark,
    textTertiary = TextTertiaryDark,
    doneBadgeBg = DoneBadgeBgDark,
    progressTrack = ProgressTrackDark,
    inputFill = InputFillDark,
    logDebug = LogDebugDark,
    logInfo = LogInfoDark,
    logWarn = LogWarnDark,
    logError = LogErrorDark,
)

private val LocalStateColors = staticCompositionLocalOf { LightStateColors }

/** 取状态色与其余语义色。 */
val MaterialTheme.xxt: XxtStateColors
    @Composable
    @ReadOnlyComposable
    get() = LocalStateColors.current

private val LightColors = lightColorScheme(
    primary = BrandPrimaryLight,
    onPrimary = BrandOnPrimaryLight,
    primaryContainer = BrandContainerLight,
    onPrimaryContainer = BrandOnContainerLight,
    secondary = BrandPrimaryLight,
    onSecondary = BrandOnPrimaryLight,
    background = BgPageLight,
    onBackground = TextPrimaryLight,
    surface = SurfaceCardLight,
    onSurface = TextPrimaryLight,
    surfaceVariant = BrandContainerLight,
    onSurfaceVariant = BrandMutedOnContainerLight,
    outline = OutlinePinkSubtleLight,
    outlineVariant = OutlinePinkSubtleLight,
    error = StateUrgentFgLight,
    onError = Color.White,
)

private val DarkColors = darkColorScheme(
    primary = BrandPrimaryDark,
    onPrimary = BrandOnPrimaryDark,
    primaryContainer = BrandContainerDark,
    onPrimaryContainer = BrandOnContainerDark,
    secondary = BrandPrimaryDark,
    onSecondary = BrandOnPrimaryDark,
    background = BgPageDark,
    onBackground = TextPrimaryDark,
    surface = SurfaceCardDark,
    onSurface = TextPrimaryDark,
    surfaceVariant = BrandContainerDark,
    onSurfaceVariant = BrandOnContainerDark,
    outline = OutlinePinkSubtleDark,
    outlineVariant = OutlinePinkSubtleDark,
    error = StateUrgentFgDark,
    onError = Color(0xFF3A0A06),
)

@Composable
fun XxtTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalStateColors provides if (darkTheme) DarkStateColors else LightStateColors,
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = XxtTypography,
            content = content,
        )
    }
}