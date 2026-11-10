package top.xxtauto.app.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 设计 token —— 字体。
 *
 * 来源：Kimi 的粉色可爱风方案。约束不变：**不引入任何字体文件**，
 * 层级只能靠系统字体 + 字号/字重/行高/字距。
 *
 * 相比上一版（靛蓝方案）：
 *  - 页面大标题 22→**26 Bold**（结论句要更抓眼）
 *  - 列表主标题 Medium→**SemiBold**
 *  - 新增 headlineLarge **32 Bold**，给"还有 N 个作业没交"里的那个数字
 */
private val Sans = FontFamily.Default

val XxtTypography = Typography(
    // 大数字（结论句里的「9」）34 Bold —— Kimi 视觉评审：缩到标题的 1.3–1.4 倍并与基线对齐
    headlineLarge = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Bold,
        fontSize = 34.sp,
        lineHeight = 38.sp,
        letterSpacing = 0.sp,
    ),
    // 页面大标题 / 结论句 26 Bold
    headlineSmall = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 34.sp,
        letterSpacing = 0.sp,
    ),
    // 列表主标题（作业名）16 SemiBold
    titleMedium = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.1.sp,
    ),
    // 正文 / 设置项 14 Normal
    bodyMedium = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    // 次要信息（课程 / 截止时间）13 Normal
    bodySmall = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.2.sp,
    ),
    // 按钮 15 SemiBold
    labelLarge = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.3.sp,
    ),
    // 徽标 11 Medium（行高 16、字距 0.5）
    labelSmall = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp,
    ),
)