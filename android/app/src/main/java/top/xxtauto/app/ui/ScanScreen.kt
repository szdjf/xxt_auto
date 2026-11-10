package top.xxtauto.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.xxtauto.app.app.AppState
import top.xxtauto.app.app.AppTab
import top.xxtauto.app.scan.ScanResult
import top.xxtauto.app.ui.theme.XxtDimens
import top.xxtauto.app.ui.theme.xxt

/**
 * 扫描页（2026-11-05 新增）。
 *
 * 用户需求：「一进 App 就扫描学习通，看哪些作业有空题」。
 *
 * 页面结构：
 *  1. 扫描控制区（开始/暂停/继续/停止 + 进度条 + 当前扫哪份 + ETA）
 *  2. **有空题的作业**（按空题数降序 —— 空得最多的排最前，先处理）
 *  3. 已全部作答的作业（折叠区，供用户确认）
 *  4. 扫描失败的（有的话）
 */
@Composable
fun ScanScreen(
    state: AppState,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onOpenWork: (ScanResult) -> Unit,
) {
    val sc = state.scanner

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(XxtDimens.spaceMd),
    ) {
        // ── 扫描控制卡片 ────────────────────────────────────
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = XxtDimens.shapeLg,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Column(Modifier.padding(XxtDimens.spaceMd)) {
                // 状态标题
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (sc.running) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(XxtDimens.spaceSm))
                    }
                    Text(
                        when (sc.phase) {
                            "扫描中" -> "正在扫描…"
                            "暂停" -> "已暂停"
                            "完成" -> "扫描完成"
                            else -> "作业扫描"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }

                Spacer(Modifier.height(XxtDimens.spaceXs))
                Text(
                    sc.statusText.ifBlank {
                        if (sc.results.isEmpty()) {
                            "点「开始扫描」逐份检查学习通上的作业，看哪些还有空题。"
                        } else {
                            "上次扫描结果如下。"
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.xxt.containerMuted,
                )

                // 进度条（只在扫的时候显示）
                if (sc.running || sc.doneCount > 0) {
                    Spacer(Modifier.height(XxtDimens.spaceSm))
                    LinearProgressIndicator(
                        progress = { sc.percent / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(XxtDimens.shapeSm),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = Color(0xFFFFE4EC),
                    )
                    Spacer(Modifier.height(XxtDimens.spaceXs))
                    Row {
                        Text(
                            "${sc.doneCount}/${sc.totalCount} 份",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.xxt.brandDeep,
                        )
                        Spacer(Modifier.weight(1f))
                        if (sc.running && sc.etaSeconds > 0) {
                            Text(
                                "约剩 ${sc.etaSeconds}s（每份约 ${sc.secondsPerWork}s）",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.xxt.textSecondary,
                            )
                        } else if (sc.secondsPerWork > 0) {
                            Text(
                                "平均每份 ${sc.secondsPerWork}s",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.xxt.textSecondary,
                            )
                        } else if (!sc.running) {
                            // 恢复的历史结果没有本次耗时，说"上次扫描"更准确
                            Text(
                                "上次扫描结果",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.xxt.textSecondary,
                            )
                        }
                    }
                    if (sc.currentTitle.isNotBlank() && sc.running) {
                        Text(
                            "正在扫：${sc.currentTitle}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.xxt.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (sc.resumedFrom > 0) {
                        Text(
                            "（从断点续扫，已跳过 ${sc.resumedFrom} 份扫过的）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.xxt.textSecondary,
                        )
                    }
                }

                Spacer(Modifier.height(XxtDimens.spaceMd))

                // 按钮组
                Row(
                    horizontalArrangement = Arrangement.spacedBy(XxtDimens.spaceSm),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    when {
                        !sc.running -> {
                            Button(
                                onClick = onStart,
                                shape = XxtDimens.pill,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp),
                            ) {
                                Text(if (sc.results.isEmpty()) "开始扫描" else "重新扫描")
                            }
                            if (sc.results.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = { state.tab = AppTab.Overview },
                                    shape = XxtDimens.pill,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp),
                                ) { Text("去总览") }
                            }
                        }

                        sc.paused -> {
                            Button(
                                onClick = onResume,
                                shape = XxtDimens.pill,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp),
                            ) { Text("继续") }
                            OutlinedButton(
                                onClick = onStop,
                                shape = XxtDimens.pill,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp),
                            ) { Text("停止") }
                        }

                        else -> {
                            OutlinedButton(
                                onClick = onPause,
                                shape = XxtDimens.pill,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp),
                            ) { Text("暂停") }
                            OutlinedButton(
                                onClick = onStop,
                                shape = XxtDimens.pill,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp),
                            ) { Text("停止") }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(XxtDimens.spaceMd))

        // ── 有空题的作业 ─────────────────────────────────────
        val blanks = sc.withBlanks
        if (blanks.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "有空题的作业",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.width(XxtDimens.spaceSm))
                Text(
                    "${blanks.size} 份",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.xxt.urgentFg,
                )
            }
            Spacer(Modifier.height(XxtDimens.spaceXs))
            Text(
                "按空题数从多到少排 —— 点一份直接去补题。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.xxt.textSecondary,
            )
            Spacer(Modifier.height(XxtDimens.spaceSm))
            Column(verticalArrangement = Arrangement.spacedBy(XxtDimens.spaceSm)) {
                blanks.forEach { r -> ScanRow(r, urgent = true, onOpen = { onOpenWork(r) }) }
            }
            Spacer(Modifier.height(XxtDimens.spaceMd))
        } else if (!sc.running && sc.doneCount > 0 && sc.failedCount == 0) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = XxtDimens.spaceMd),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "扫完了，没有发现空题",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.xxt.doneFg,
                )
            }
        }

        // ── 已全部作答的 ─────────────────────────────────────
        val done = sc.withoutBlanks
        if (done.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.xxt.outlinePink)
            Spacer(Modifier.height(XxtDimens.spaceSm))
            Text(
                "已全部作答的（${done.size} 份）",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.xxt.textSecondary,
            )
            Spacer(Modifier.height(XxtDimens.spaceXs))
            Column(verticalArrangement = Arrangement.spacedBy(XxtDimens.spaceXs)) {
                done.forEach { r -> ScanRow(r, urgent = false, onOpen = { onOpenWork(r) }) }
            }
            Spacer(Modifier.height(XxtDimens.spaceMd))
        }

        // ── 扫描失败的 ───────────────────────────────────────
        val errs = sc.results.filter { it.error != null }
        if (errs.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.xxt.outlinePink)
            Spacer(Modifier.height(XxtDimens.spaceSm))
            Text(
                "扫描失败（${errs.size} 份）",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.xxt.urgentFg,
            )
            Spacer(Modifier.height(XxtDimens.spaceXs))
            Column(verticalArrangement = Arrangement.spacedBy(XxtDimens.spaceXs)) {
                errs.forEach { r ->
                    Text(
                        "《${r.title}》：${r.error}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.xxt.urgentFg,
                    )
                }
            }
        }

        Spacer(Modifier.height(XxtDimens.spaceLg))
    }
}

/**
 * 一行扫描结果。
 *
 * 左边：作业名 + 课程；右边：空题数（红色）或"已答完"（绿色）。
 */
@Composable
private fun ScanRow(r: ScanResult, urgent: Boolean, onOpen: () -> Unit) {
    val bg = if (urgent) MaterialTheme.xxt.urgentBg else MaterialTheme.colorScheme.surface
    val fg = if (urgent) MaterialTheme.xxt.urgentFg else MaterialTheme.xxt.doneFg

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(XxtDimens.shapeMd)
            .background(bg)
            .border(
                XxtDimens.hairline,
                if (urgent) MaterialTheme.xxt.urgentFg else MaterialTheme.xxt.divider,
                XxtDimens.shapeMd,
            )
            .clickable(onClick = onOpen)
            .padding(XxtDimens.spaceSm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(if (urgent) MaterialTheme.xxt.urgentFg else MaterialTheme.xxt.doneFg),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (urgent) "!" else "✓",
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
            )
        }
        Spacer(Modifier.width(XxtDimens.spaceSm))

        Column(Modifier.weight(1f)) {
            Text(
                r.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val sub = buildString {
                if (r.course.isNotBlank()) append(r.course)
                if (r.total > 0) {
                    if (isNotEmpty()) append(" · ")
                    append("共 ${r.total} 题")
                    if (r.autoable > 0) append(" · AI 可做 ${r.autoable}")
                }
            }
            if (sub.isNotBlank()) {
                Text(
                    sub,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.xxt.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.width(XxtDimens.spaceXs))
        if (urgent) {
            Text(
                "${r.blankCount} 空",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = fg,
            )
        } else {
            Text(
                "已答完",
                style = MaterialTheme.typography.labelLarge,
                color = fg,
            )
        }
    }
}
