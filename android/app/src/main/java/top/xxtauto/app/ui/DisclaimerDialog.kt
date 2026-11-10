package top.xxtauto.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.xxtauto.app.ui.theme.XxtDimens

/**
 * **首次启动的使用说明 / 风险告知弹窗**（2026-11-04 加）。
 *
 * 用户要求：「所有东西在启动进入之后弄个弹窗吧，同意讲解一下」。
 *
 * 为什么要这个弹窗：这个 APK 会分发给同学用，而它做的是**学习通页面自动化**
 * （读作业、填答案、刷课设倍速）。有些行为在学习通的监控下可能被判为异常，
 * 账号风险得在第一次打开时讲清楚，不能让人糊里糊涂点进去。
 *
 * ⚠️ **不可跳过**：没有「稍后」/「取消」。点「不同意」→ 退出 App。
 *    同意后写 `SettingsStore.agreedDisclaimer = true`，以后不再弹。
 */
@Composable
fun DisclaimerDialog(
    onAgree: () -> Unit,
    onDisagree: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = {
            // 不允许点外面 / 返回键关掉 —— 必须明确选一个
        },
        title = {
            Text(
                "使用前请先读一下（第一次打开）",
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    "这个工具做什么",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    "• 列出你学习通里未交的作业，让 AI 帮你想客观题答案\n" +
                        "• 默认「保存答案」：只把答案存进学习通，**不交分、不占提交次数**\n" +
                        "• 刷课：只做页面操作（设倍速、保持播放、播完下一节），不伪造学习进度\n" +
                        "• 简答题 / 论述题 / 章节验证码 / **考试**：一律不自动做，留给你自己",
                    style = MaterialTheme.typography.bodySmall,
                )

                Spacer(Modifier.height(XxtDimens.spaceSm))
                Text(
                    "账号与数据",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    "• 学习通账号密码只在本次登录的内存里用，不保存、不上传、不写日志\n" +
                        "• 模型 API Key 只存在**你这台手机自己的私有目录**，不随 APK 分发\n" +
                        "  ⇒ 每个人必须注册填自己的 Key，别人填的不通用\n" +
                        "• 只想刷课**不用配 Key**，直接去「刷课」页就行\n" +
                        "• 正式提交（会真的交分）开关默认关闭，别乱开 —— 交了收不回来",
                    style = MaterialTheme.typography.bodySmall,
                )

                Spacer(Modifier.height(XxtDimens.spaceSm))
                Text(
                    "风险，请认真看",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Text(
                    "1. 这是**第三方自动化工具**，不是学习通官方客户端。学习通若更新页面或接口，" +
                        "功能可能失效；若其风控判定为异常操作，**存在账号被限制、成绩异常甚至封号的风险**。\n" +
                        "2. **别多端同时挂**：用之前先把其他设备上的学习通退出登录。两边同时刷同一门课，" +
                        "学习进度容易互相覆盖，也可能触发风控。（同一账号能否双设备同时在线，本工具不保证。）\n" +
                        "3. **别用在考试里**：有些考试监控整个屏幕 / 切屏，且本工具本来就不支持考试页面。\n" +
                        "4. AI 答案不保证正确，尤其填空题格式。「不太确定」的也默认勾上（空着必 0 分），" +
                        "**交之前一定自己核一遍**。\n" +
                        "5. 刷课倍速是学习通页面自己的档位（1~16x），不伪造上报；但倍速本身是否合规，" +
                        "以你们学校/老师的规定为准。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                Spacer(Modifier.height(XxtDimens.spaceSm))
                Text(
                    "简单说：它帮你省的是「翻题目、敲答案、盯着视频」的机械时间，" +
                        "判断和最终提交始终在你手里。用之前想清楚风险，同意再进。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(onClick = onAgree, shape = XxtDimens.pill) {
                Text("我已阅读并同意")
            }
        },
        dismissButton = {
            TextButton(onClick = onDisagree) { Text("不同意，退出") }
        },
    )
}
