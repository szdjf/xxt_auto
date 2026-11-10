package top.xxtauto.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape

/**
 * 萝莉素材统一渲染（2026-11-05）。
 *
 * ## 素材处理背景
 *
 * `E:\壁纸\小嫂嫂1-6.png` 原始素材的问题：
 *  - RGBA 但 **alpha 全 255（没有透明通道）**，整张图是实心不透明
 *  - 背景色**不统一**：图1/4/5 近白、图2/3 带粉调渐变、图6 偏灰
 *  - 角色是白发/浅色系，放在 `#FFF7F8` 浅粉背景上**糊成一块白方块**
 *
 * ## 处理方案（`recon/cdp/loli_final.py`）
 *
 * 逐图做「背景归一化」：采样边缘主色 → 逐通道比例映射到 App 背景色 `#FFF7F8`。
 * 顺序必须是「**先提对比度、最后归一化**」——
 * 反过来的话对比度会把已对齐的背景色又推回纯白（踩过这个坑）。
 *
 * 结果：图1/4/5 背景精确等于 App 背景（无缝）；图2/3/6 因原图自带渐变只能近似。
 *
 * ## 为什么这里还要 clip
 *
 * 即使背景归一化后仍有极轻微的边界感，加圆角/圆形裁剪既能彻底消除"方块"观感，
 * 又符合粉色可爱风的「贴纸」调性。图2/3/6 原图自带底色，裁剪后观感更像贴纸而非白块。
 *
 * @param drawable 图片资源
 * @param size 显示边长
 * @param shape 裁剪形状（默认圆角；小头像用圆形）
 * @param alpha 整体透明度（设置页装饰用 0.6）
 */
@Composable
fun LoliImage(
    drawable: Int,
    size: Dp,
    alpha: Float = 1f,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(percent = 18),
) {
    Image(
        painter = painterResource(drawable),
        contentDescription = contentDescription,
        modifier = modifier
            .size(size)
            .alpha(alpha)
            .clip(shape),
        contentScale = ContentScale.Fit,
    )
}

/** 小头像用的圆形裁剪。 */
val LoliCircle: Shape = CircleShape
