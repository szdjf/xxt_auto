package top.xxtauto.app.ui

import androidx.compose.foundation.Image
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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.xxtauto.app.R
import top.xxtauto.app.app.AppState
import top.xxtauto.app.ui.theme.XxtDimens
import top.xxtauto.app.ui.theme.xxt

/**
 * 题型检测页（2026-11-05 需求4）。
 *
 * 用户原话：「检测题型能单开一个页面吗，一点击检测题型进入那个页面
 * 看选中的作业分别有哪些题型，哪些AI能做（选择，填空，判断，简答）」。
 *
 * 设计要点：
 *  - **独立页面**，不再混在总览页里；
 *  - 展示当前这份作业的题型构成（选择/填空/判断/简答 各多少道）；
 *  - 每类题型标「AI 能做 / 需人工」；
 *  - 明确标出结论来源（估算 / 整卷解析 / 单题），解决「数字会变」的困惑。
 */
@Composable
fun TriageScreen(
    state: AppState,
    onBack: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(XxtDimens.spaceMd),
    ) {
        // ── 顶部：返回按钮 + 说明（标题已在 TopAppBar 显示，这里不重复）──────
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "这里能看到这份作业的题型分布，以及哪些题 AI 能自动做。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.xxt.textSecondary,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(XxtDimens.spaceSm))
            Text(
                "‹ 返回总览",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(XxtDimens.shapeSm)
                    .background(Color(0xFFFFE4EC))
                    .clickable(onClick = onBack)
                    .padding(horizontal = XxtDimens.spaceSm, vertical = 6.dp),
            )
        }

        Spacer(Modifier.height(XxtDimens.spaceMd))

        // ── 没有数据时的空状态 ──────────────────────────────
        if (!state.triageKnown) {
            /**
             * **加载态 vs 真空状态**（2026-11-05 改）。
             *
             * 用户反馈「点看题型也不跳转页面」—— 现在会跳到这里，
             * 而且点击时后台已经在打开作业了。
             *
             * 所以这里要区分两种情况：
             *  - `collecting` 或页面在作业页 → 显示"正在解析题型…"（转圈）
             *  - 真的什么都没有 → 原来的空状态
             *
             * 不区分的话，用户点完看到"还没有题型数据"会以为失败了。
             */
            val parsing = state.collecting ||
                state.pageKind == "homework-detail" ||
                state.pageKind == "homework-answer" ||
                state.pageKind == "quiz-answer"

            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = XxtDimens.spaceLg),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (parsing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(40.dp),
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(XxtDimens.spaceMd))
                        Text(
                            "正在解析题型…",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.height(XxtDimens.spaceXs))
                        Text(
                            "作业页面加载完后这里会自动显示题型分布。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.xxt.textSecondary,
                        )
                    } else {
                        Image(
                            painter = painterResource(R.drawable.loli_4),
                            contentDescription = "还没有题型数据",
                            modifier = Modifier.size(140.dp),
                        )
                        Spacer(Modifier.height(XxtDimens.spaceMd))
                        Text(
                            "还没有题型数据",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.height(XxtDimens.spaceXs))
                        Text(
                            "先在总览页点一份作业，进去后 App 会自动检测题型。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.xxt.textSecondary,
                        )
                    }
                }
            }
            return@Column
        }

        // ── 结论卡片：可自动 / 需人工 ─────────────────────────
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = XxtDimens.shapeLg,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Column(Modifier.padding(XxtDimens.spaceMd)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        "AI 能做",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                    Spacer(Modifier.width(XxtDimens.spaceSm))
                    Text(
                        state.triageAuto.toString(),
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.xxt.brandDeep,
                    )
                    Spacer(Modifier.width(XxtDimens.spaceSm))
                    Text(
                        "题",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Text(
                    "需你自己做 ${state.triageManual} 题 · 共 ${state.triageAuto + state.triageManual} 题",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.xxt.containerMuted,
                )
                Spacer(Modifier.height(XxtDimens.spaceXs))
                /**
                 * 结论来源提示 —— 解决「多点几次数字会变」的困惑。
                 */
                val sourceText = when (state.triageSource) {
                    "paper" -> "已整卷解析：这是准确值"
                    "single" -> "只解析到当前这一题，不代表整卷"
                    "estimate" -> "≈ 按题型构成估算，进作业后会修正"
                    else -> ""
                }
                if (sourceText.isNotBlank()) {
                    Text(
                        sourceText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.xxt.containerMuted,
                    )
                }
            }
        }

        Spacer(Modifier.height(XxtDimens.spaceMd))
        HorizontalDivider(color = MaterialTheme.xxt.outlinePink)
        Spacer(Modifier.height(XxtDimens.spaceMd))

        // ── 按题型分行列出 ──────────────────────────────────
        Text(
            "按题型",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(XxtDimens.spaceSm))

        if (state.triageByType.isEmpty()) {
            Text(
                "还没解析出具体题型分布。进作业详情页后会自动补上。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.xxt.textSecondary,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(XxtDimens.spaceSm)) {
                // 固定顺序，让用户每次看到的排版一致（不因 map 顺序跳动）
                val order = listOf("single", "multiple", "judge", "blank", "short", "calc", "unknown")
                val rows = state.triageByType.entries
                    .sortedBy { order.indexOf(it.key).let { i -> if (i < 0) 99 else i } }
                rows.forEach { (type, count) ->
                    TypeRow(
                        type = type,
                        count = count,
                        /** 传真实整卷结论，避免题型行再写死「AI 能做」。 */
                        triageAuto = state.triageAuto,
                        triageManual = state.triageManual,
                        triageSource = state.triageSource,
                    )
                }
            }
        }

        Spacer(Modifier.height(XxtDimens.spaceLg))
    }
}

/**
 * 题型一行：图标 + 中文名 + 题数 + **真实** AI 可做题数提示。
 *
 * ## 为什么要改（2026-11-10）
 *
 * 用户截图：顶部「AI 能做 **0** 题」，下面「单选题 15 题 **AI 能做**」—— 自相矛盾。
 *
 * 原因：这里把「单选题」**写死**成 `canAuto = true`，
 * 但整卷解析时这 15 道单选题因为**题干带图片**被判为 `manual`。
 * `triageByType` 只是题型计数，**不含**「这类题能不能自动做」的信息，
 * 所以从题型名推断能力本来就不成立。
 *
 * ## 现在
 *
 * - 当 `triageAuto == 0` 且确实是整卷解析（`source == paper`）时，
 *   题型行统一显示「见上方结论」，不再标「AI 能做」
 * - 其它情况显示「按整卷结论」并配上中性配色
 * - 顶部卡片才是**唯一**的准确结论来源
 */
@Composable
private fun TypeRow(
    type: String,
    count: Int,
    triageAuto: Int,
    triageManual: Int,
    triageSource: String,
) {
    val label = when (type) {
        "single" -> "单选题"
        "multiple" -> "多选题"
        "judge" -> "判断题"
        "blank" -> "填空题"
        "short" -> "简答题"
        "calc" -> "计算题"
        else -> "其它题型"
    }
    /** 整卷结论优先；题型名不再决定"能不能做"。 */
    val precise = triageSource == "paper" || triageSource == "single"
    val statusText = when {
        precise && triageAuto == 0 -> "见上方结论"
        precise -> "按整卷结论"
        else -> "估算，进作业后修正"
    }
    /** 中性配色，避免和顶部真实结论打架。 */
    val fg = MaterialTheme.xxt.textSecondary
    val bg = MaterialTheme.xxt.inputFill

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(XxtDimens.shapeMd)
            .background(MaterialTheme.colorScheme.surface)
            .border(XxtDimens.hairline, MaterialTheme.xxt.divider, XxtDimens.shapeMd)
            .padding(XxtDimens.spaceSm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(bg),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "·",
                style = MaterialTheme.typography.labelLarge,
                color = fg,
            )
        }
        Spacer(Modifier.width(XxtDimens.spaceSm))
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Text(
            "${count} 题",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.width(XxtDimens.spaceSm))
        Text(
            statusText,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
        )
    }
}
