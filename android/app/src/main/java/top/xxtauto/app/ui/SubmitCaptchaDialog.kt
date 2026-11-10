package top.xxtauto.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.sp
import top.xxtauto.app.ui.theme.xxt

/**
 * 提交时的验证码弹窗（铁律 4：验证码只交人工，不自动识别）。
 *
 * 流程：服务端要求验证码 → 拉验证码图片 → 用户输入 → 校验 → 继续提交。
 */
@Composable
fun SubmitCaptchaDialog(
    /** 验证码图片字节（null = 还在加载或加载失败）。 */
    imageBytes: ByteArray?,
    /** 服务端的提示原文（已脱敏）。 */
    message: String,
    /** 提交中。 */
    busy: Boolean,
    onSubmit: (code: String) -> Unit,
    onRefresh: () -> Unit,
    onCancel: () -> Unit,
) {
    var code by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = { if (!busy) onCancel() },
        title = { Text("需要验证码") },
        text = {
            Column {
                Text(
                    message.ifBlank { "学习通要求输入验证码才能提交" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.xxt.textSecondary,
                )
                Spacer(Modifier.height(XxtDimensSpaceMd))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it.filter { c -> c.isDigit() }.take(6) },
                        label = { Text("验证码") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(width = 100.dp, height = 44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFFFFF0F3))
                            .border(1.dp, Color(0xFFF3C2D0), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        val bmp = remember(imageBytes) {
                            imageBytes?.let {
                                runCatching {
                                    android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size)
                                }.getOrNull()?.asImageBitmap()
                            }
                        }
                        if (bmp != null) {
                            Image(
                                bitmap = bmp,
                                contentDescription = "验证码",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(width = 100.dp, height = 44.dp),
                            )
                        } else {
                            Text(
                                "点右边获取",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF7A5F67),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onRefresh, enabled = !busy) { Text("换一张验证码") }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(code.trim()) },
                enabled = code.isNotBlank() && !busy,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text("确定")
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, enabled = !busy) { Text("取消") }
        },
    )
}

/** 间距常量（避免在这里再 import 一堆 theme 符号）。 */
private val XxtDimensSpaceMd = 16.dp
