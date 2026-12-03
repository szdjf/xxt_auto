package top.xxtauto.app.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * 设计 token —— 颜色。
 *
 * 来源：Kimi 的「粉嫩可爱风改造方案」（见 `docs/kimi-设计记录.md` 第二节）。
 *
 * 基调：**蜜桃粉**（色相 ~350°、低中饱和、带暖橘底）。刻意不用芭比粉（#FF69B4 类）：
 * 高饱和粉在大面积背景上刺眼、白字对比度做不够，长时间盯倒计时列表会累。
 *
 * 两条不可让步的规则：
 *  1. **紧急色不掺粉** —— 它是纯警报红 #C62828，必须能吓人一跳；
 *     未交用品牌同族深粉红 #B23A5E，靠"暖度差异 + 图标双编码"与紧急区分。
 *  2. 可爱不靠低对比度实现：正文 ≥4.5:1、徽标 ≥3:1。
 */

// ── 品牌（浅色）─────────────────────────────────────────
val BrandPrimaryLight = Color(0xFFE8547C)
val BrandOnPrimaryLight = Color(0xFFFFFFFF)
val BrandContainerLight = Color(0xFFFFD9E2)   // 品牌浅底（结论卡 / chip 选中态）
val BrandOnContainerLight = Color(0xFF8A2447) // 品牌深字
/** 结论卡副信息：深玫灰，保证在粉底上 ≥4.5:1（Kimi 评审第 5 条）。 */
val BrandMutedOnContainerLight = Color(0xFF8A3B54)
/** 大号数字专用：深粉，与标题同色系，不再用亮粉（Kimi 评审第 4 条）。 */
val BrandDeepLight = Color(0xFFC2185B)
val BrandDeepDark = Color(0xFFFF80A8)
/** Tab 未选中文字：比主色淡一档但足够可读（Kimi 评审第 6 条）。 */
val TabInactiveLight = Color(0xFF9E6B7A)
val TabInactiveDark = Color(0xFFB9919C)
/** 卡片/输入框描边：浅粉，**禁止中性灰**（Kimi 评审第 3 条）。 */
val OutlinePinkLight = Color(0xFFF3C2D0)
val OutlinePinkDark = Color(0xFF6B3A4A)

/**
 * **更浅的描边色**（2026-11-05 按 Kimi 评审加）。
 *
 * Kimi 原话：「下拉、输入框、次按钮全部用 #E8547C 1dp 描边，满屏粉边互相打架，
 * 层级被抹平 -> 静止态描边统一 outlineVariant（约 #EDD2DA），
 * 仅 focusedBorderColor 用 primary；粉色描边只保留给主按钮和 Tab 选中态」。
 *
 * 用途：设置页里大量输入框/下拉的**静止态**边框。
 * 比 OutlinePinkLight 再浅一档 —— 存在感降低，但仍有边界。
 */
val OutlinePinkSubtleLight = Color(0xFFEDD9E0)
val OutlinePinkSubtleDark = Color(0xFF5A3540)

// ── 品牌（深色）─────────────────────────────────────────
val BrandPrimaryDark = Color(0xFFFFB1C5)
val BrandOnPrimaryDark = Color(0xFF52182F)
val BrandContainerDark = Color(0xFF6E2A45)
val BrandOnContainerDark = Color(0xFFFFD9E2)

// ── 页面与表面 ──────────────────────────────────────────
val BgPageLight = Color(0xFFFFF7F8)
val BgPageDark = Color(0xFF1A1114)
val SurfaceCardLight = Color(0xFFFFFFFF)
val SurfaceCardDark = Color(0xFF251A1E)

// ── 文字 ────────────────────────────────────────────────
val TextPrimaryLight = Color(0xFF2E2126)
val TextPrimaryDark = Color(0xFFF2DEE3)
val TextSecondaryLight = Color(0xFF7A5F67)
val TextSecondaryDark = Color(0xFFC9A9B1)

// ── 分割线 / 描边（Kimi：卡片用描边代替阴影）──────────────
val DividerLight = Color(0xFFF0D5DC)
val DividerDark = Color(0xFF4A343B)

// ── 输入框填充（浅粉底）─────────────────────────────────
val InputFillLight = Color(0xFFFFF0F3)
val InputFillDark = Color(0xFF2E2024)

// ── 状态色（前景 / 底色）─────────────────────────────────
// 未交（Kimi 评审第 2 条：降为"中性"——白底 + 主色描边 + 主色文字，
// 把"最红"让给截止时间，避免与紧急语义打架）
val StatePendingFgLight = BrandPrimaryLight
val StatePendingBgLight = Color(0xFFFFFFFF)
val StatePendingBorderLight = BrandPrimaryLight
val StatePendingFgDark = BrandPrimaryDark
val StatePendingBgDark = Color(0xFF2E2024)
val StatePendingBorderDark = BrandPrimaryDark

// 紧急（24h 内）：纯警报红，不掺粉。统一为 Kimi 指定的 #D92D20
val StateUrgentFgLight = Color(0xFFD92D20)
val StateUrgentBgLight = Color(0xFFFDECEA)
val StateUrgentFgDark = Color(0xFFFF7A6B)
val StateUrgentBgDark = Color(0xFF4A1410)

/** 紧急项左侧竖条色。 */
val StateUrgentBar = Color(0xFFD92D20)

// 已交
val StateDoneFgLight = Color(0xFF2E7D46)
val StateDoneBgLight = Color(0xFFDDF2E3)
val StateDoneFgDark = Color(0xFF7FD89A)
val StateDoneBgDark = Color(0xFF14361F)

// 已过期 / 未知
val StateExpiredFgLight = Color(0xFF8A7A80)
val StateExpiredBgLight = Color(0xFFF1EAEC)
val StateExpiredFgDark = Color(0xFFB9A7AD)
val StateExpiredBgDark = Color(0xFF3A3134)

// ── 日志级别 ────────────────────────────────────────────
val LogDebugLight = Color(0xFF8A7A80)
val LogDebugDark = Color(0xFFB9A7AD)
val LogInfoLight = BrandPrimaryLight
val LogInfoDark = BrandPrimaryDark
val LogWarnLight = StatePendingFgLight
val LogWarnDark = StatePendingFgDark
val LogErrorLight = StateUrgentFgLight
val LogErrorDark = StateUrgentFgDark

/**
 * 状态徽标的图标 —— **已弃用 emoji**。
 *
 * Kimi 视觉评审（2026-11-03）：*"emoji 是当前可爱感的第二大杀手：⚠ 是系统 emoji 渲染，
 * 风格和整体线性扁平的 UI 完全两路人，而且不同机型 emoji 长得不一样，不可控。"*
 * 改为**纯文字徽标**（Kimi 给的零成本替代方案之一）。
 * 若后续要图标，方案是把 5 个图标做成 VectorDrawable XML（每个 <1KB，属原生资源，不算引入字体文件）。
 */
object StateIcon {
    const val Pending = ""
    const val Urgent = ""
    const val Done = ""
    const val Expired = ""
    const val Unknown = ""
}

// ── 2026-11-28 第三轮（Kimi 网页评审）新增 token ──────────────
//
// Kimi 的批判：*"粉色本身不是问题，问题是粉色的职责不清 —— 品牌主色同时被用作
// 可点击元素、信息强调、品牌表达，三种语义抢同一个颜色。解法不是减粉，
// 而是给粉色分配唯一职责：只标记可交互元素；信息性的强调改用中性色。"*
// 于是新增「第三级文字」把"已完成/归档"整体退到背景层。

/** 第三级文字：已完成项、辅助说明。比次级 #7A5F67 更浅，制造归档褪色感。 */
val TextTertiaryLight = Color(0xFFA89298)
val TextTertiaryDark = Color(0xFF6B5A60)

/** 已完成徽标底：极淡绿灰（不用纯绿底，纯绿在粉色环境里太跳）。 */
val DoneBadgeBgLight = Color(0xFFE8F0EA)
val DoneBadgeBgDark = Color(0xFF1E2B22)

/** 进度条底槽：比页面底深一档、比描边浅一档，让进度条"有槽可填"。 */
val ProgressTrackLight = Color(0xFFF9E4EA)
val ProgressTrackDark = Color(0xFF3A2A30)