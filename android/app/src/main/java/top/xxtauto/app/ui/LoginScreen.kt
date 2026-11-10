package top.xxtauto.app.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.xxtauto.app.R
import top.xxtauto.app.app.AppState
import top.xxtauto.app.ui.theme.XxtDimens
import top.xxtauto.app.ui.theme.xxt

/**
 * 自绘登录页（v2：粉嫩可爱风）。
 *
 * 视觉依据：Kimi 的方案（见 `docs/kimi-设计记录.md` 第二节「登录页」）：
 *  - 品牌区不做插画（体积敏感）→ 72dp 全圆角主色方块 + 白色 ✎
 *  - 输入框用浅粉填充 `#FFF0F3`，focus 描边主色 2dp
 *  - 主按钮 52dp 高、全圆角
 *
 * 与铁律 4 的对应关系不变：
 *  - 密码只存在于本文件的局部 state 里，提交后立刻清空；
 *  - 不预填任何凭据；
 *  - 验证码只渲染图片交人工输入，不自动识别。
 */
@Composable
fun LoginScreen(
    state: AppState,
    onLogin: (username: String, password: String, captcha: String?) -> Unit,
    onFetchCaptcha: () -> Unit,
    onUseWebLogin: () -> Unit,
) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var captcha by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.xxt.inputFill,
        unfocusedContainerColor = MaterialTheme.xxt.inputFill,
        focusedBorderColor = MaterialTheme.colorScheme.primary,
        unfocusedBorderColor = MaterialTheme.xxt.divider,
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            /**
             * 背景改成**浅粉渐变**（Kimi 方案 2026-11-05：#FFF7F8 → #FFE4EC），
             * 整体氛围更粉，配合顶部萝莉图。
             */
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFFFFF7F8),
                        Color(0xFFFFE4EC),
                    ),
                ),
            )
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = XxtDimens.spaceLg),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(64.dp))

        /**
         * 品牌区改成**图1（抱玩偶白裙萝莉）**（2026-11-05 用户确认 Kimi 方案）。
         *
         * Kimi：「登录页是门面，上半屏空旷，放最有"迎接感"的一张」。
         * 用 LoliImage 包一层：素材本身是白底不透明（实测），
         * 必须加粉色底托才能从背景里浮起来（见 LoliImage.kt 注释）。
         */
        LoliImage(
            drawable = R.drawable.loli_1,
            size = 220.dp,
            contentDescription = "小嫂嫂助手品牌形象",
        )

        Spacer(Modifier.height(XxtDimens.spaceMd))
        Text("小嫂嫂助手", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(XxtDimens.spaceXs))
        Text(
            "登录学习通，帮你把还没交的作业挑出来",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.xxt.textSecondary,
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(32.dp))

        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text("学习通账号（手机号）") },
            singleLine = true,
            shape = XxtDimens.shapeMd,
            colors = fieldColors,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Phone,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(XxtDimens.spaceSm))

        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("密码") },
            singleLine = true,
            shape = XxtDimens.shapeMd,
            colors = fieldColors,
            visualTransformation =
                if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = if (state.needCaptcha) ImeAction.Next else ImeAction.Done,
            ),
            trailingIcon = {
                TextButton(onClick = { showPassword = !showPassword }) {
                    Text(if (showPassword) "隐藏" else "显示")
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )

        if (state.needCaptcha) {
            Spacer(Modifier.height(XxtDimens.spaceSm))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = captcha,
                    onValueChange = { captcha = it },
                    label = { Text("验证码") },
                    singleLine = true,
                    shape = XxtDimens.shapeMd,
                    colors = fieldColors,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(XxtDimens.spaceSm))
                CaptchaBox(state.captchaBytes)
            }
            Spacer(Modifier.height(XxtDimens.spaceXs))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onFetchCaptcha) { Text("获取/换一张验证码") }
            }
        }

        state.loginError?.let { err ->
            Spacer(Modifier.height(XxtDimens.spaceSm))
            Text(
                err,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.xxt.urgentFg,
                textAlign = TextAlign.Center,
            )
        }

        state.webFallbackReason?.let { reason ->
            Spacer(Modifier.height(XxtDimens.spaceSm))
            Text(
                reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.xxt.pendingFg,
                textAlign = TextAlign.Center,
            )
        }

        Spacer(Modifier.height(XxtDimens.spaceLg))

        Button(
            onClick = {
                val u = username.trim()
                val p = password
                val c = captcha.trim().ifBlank { null }
                onLogin(u, p, c)
                password = ""
                captcha = ""
            },
            enabled = !state.loginBusy && username.isNotBlank() && password.isNotEmpty(),
            shape = XxtDimens.pill,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            if (state.loginBusy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(XxtDimens.spaceSm))
                Text("正在登录…")
            } else {
                Text("登录")
            }
        }

        Spacer(Modifier.height(XxtDimens.spaceSm))

        TextButton(onClick = onUseWebLogin, modifier = Modifier.fillMaxWidth()) {
            Text("改用学习通网页登录", color = MaterialTheme.xxt.textSecondary)
        }

        Spacer(Modifier.height(XxtDimens.spaceLg))
        Text(
            "密码只在本次登录的内存里使用：不保存、不上传、不写日志。\n" +
                "验证码只交给你输入，程序不会自动识别。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.xxt.textSecondary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(40.dp))
    }
}

@Composable
private fun CaptchaBox(bytes: ByteArray?) {
    Box(
        modifier = Modifier
            .width(104.dp)
            .height(52.dp)
            .clip(XxtDimens.shapeSm)
            .background(MaterialTheme.xxt.inputFill),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = remember(bytes) {
            bytes?.let {
                runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull()
            }
        }
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "验证码",
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                if (bytes == null) "点右侧获取" else "加载失败",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.xxt.textSecondary,
            )
        }
    }
}