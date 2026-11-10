package top.xxtauto.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import top.xxtauto.app.app.AppState
import top.xxtauto.app.ui.theme.xxt
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LogScreen(state: AppState) {
    val clipboard = LocalClipboardManager.current
    val time = SimpleDateFormat("HH:mm:ss", Locale.CHINA)

    Column(Modifier.fillMaxSize()) {
        /**
         * **真提交审计记录**（2026-11-04 加）。
         *
         * 为什么单独列一块：开发期为了验证"真提交能不能交分"走了几次正式提交，
         * 但当时没记录作业名 → 事后靠时间线猜，还猜错了。
         * 现在每次真提交都当场记账，永久可查。
         *
         * ⚠️ 这里只显示**正式提交**（会交分的），暂存不显示 —— 暂存不影响成绩。
         */
        if (state.submitAudits.isNotEmpty()) {
            val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "真提交记录（会交分的）",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = {
                        // 单独复制审计（不用整份日志），方便直接粘给 agent 检索
                        val fmt2 = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
                        val text = state.submitAudits.joinToString("\n") { a ->
                            "AUDIT|" + fmt2.format(Date(a.ts)) + " | 《" + a.workTitle + "》 | " +
                                a.count + " 题 | stuStatus=" + a.stuStatus +
                                " | " + if (a.graded) "已交分" else "未交分"
                        }
                        clipboard.setText(AnnotatedString(text))
                        state.addLog("ui", "info", "已复制 ${state.submitAudits.size} 条真提交记录")
                    }) { Text("复制审计") }
                }
                Text(
                    "不想自己翻？把「复制审计」的内容粘给我，或让我直接读 adb logcat 里的 AUDIT| 行。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                state.submitAudits.take(5).forEach { a ->
                    Text(
                        "• ${fmt.format(Date(a.ts))}  《${a.workTitle}》 ${a.count} 题 · " +
                            if (a.graded) "已交分" else "stuStatus=${a.stuStatus}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (a.graded) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                if (state.submitAudits.size > 5) {
                    Text(
                        "（还有 ${state.submitAudits.size - 5} 条更早的，已折叠）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "想撤回？学习通没有撤回功能，只能找老师开放重做次数。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            HorizontalDivider()
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = {
                val all = state.logs.joinToString("\n") {
                    "%s [%s/%s] %s".format(time.format(Date(it.ts)), it.source, it.level, it.msg)
                }
                clipboard.setText(AnnotatedString(all))
                state.addLog("ui", "info", "已复制 ${state.logs.size} 条日志到剪贴板")
            }) { Text("复制全部") }

            OutlinedButton(onClick = { state.clearLogs() }) { Text("清空") }

            Text(
                "${state.logs.size} 条",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (state.logs.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(24.dp)) {
                Text("暂无日志", style = MaterialTheme.typography.titleMedium)
                Text(
                    "打开「学习通」页并登录后，注入脚本会在每个页面加载完成时上报一次探测结果。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    bottom = 24.dp,
                ),
            ) {
                items(state.logs.reversed()) { item ->
                    SelectionContainer {
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                            Text(
                                time.format(Date(item.ts)),
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "  ${item.msg}",
                                style = MaterialTheme.typography.bodySmall,
                                color = when (item.level.lowercase()) {
                                    "error" -> MaterialTheme.xxt.logError
                                    "warn" -> MaterialTheme.xxt.logWarn
                                    "debug" -> MaterialTheme.xxt.logDebug
                                    else -> MaterialTheme.xxt.logInfo
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
