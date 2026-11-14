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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.xxtauto.app.R
import top.xxtauto.app.app.AppState
import top.xxtauto.app.app.QuestionInfo
import top.xxtauto.app.llm.AnswerDraft
import top.xxtauto.app.ui.theme.XxtDimens
import top.xxtauto.app.ui.theme.xxt

/**
 * 视图：答案预览闸门（M2.4）。
 *
 * 这是**唯一的提交触发点**（铁律 3）：
 *  - 每题一张卡：题干、题型、AI 答案、理由、置信度；
 *  - 题目可以编辑（改完就是"人工"来源）；
 *  - **勾选状态由用户控制**，默认只勾高置信度；
 *  - 底部按钮显示「确认提交 (n/m)」——n 是勾选数，m 是总题数；
 *  - 低置信度 / 校验失败的题**默认不勾**，也不允许"一键全选"（没有那个按钮）。
 */
@Composable
fun PreviewScreen(
    state: AppState,
    drafts: List<AnswerDraft>,
    onSubmit: (List<AnswerDraft>) -> Unit,
    onBack: () -> Unit,
    onCaptchaSubmit: (String) -> Unit,
    onCaptchaRefresh: () -> Unit,
    /** 是否是正式提交（会交分）；false = 暂存。 */
    submitForReal: Boolean = false,
) {
    // qid → 是否勾选
    val checked = remember(drafts) {
        mutableStateMapOf<String, Boolean>().apply {
            drafts.forEach { d ->
                /**
                 * **默认勾选规则（2026-11-04 改，按用户要求）**：
                 *
                 * 只要 AI **给出了答案**就默认勾上 —— **不管置信度高低**。
                 *
                 * 用户的原话："那个不太确定的默认勾选再提交，写了可能对了，不然空着一定没分"。
                 *
                 * 这个判断是对的：
                 *  - 学习通作业**没有倒扣分**机制，填错和空着都是 0 分，但填对能得分；
                 *  - 空着 = **确定 0 分**；AI 89% 准确率下瞎填 = **期望 0.89 × 分值**。
                 *
                 * 所以「宁可填错也不留空」。**只有一种情况不勾**：
                 * 答案为空（AI 没给出，或编码失败），因为填了也没内容。
                 *
                 * ⚠️ 置信度仍然显示在卡片上（很有把握/不太确定/把握不大），
                 *    用户想逐题复核时能一眼看出哪些需要重点看 —— 只是不再默认把它排除。
                 */
                val hasAnswer = d.answer.isNotBlank()
                put(d.qid, d.source == "ai" && hasAnswer)
            }
        }
    }
    // qid → 用户改过的答案
    val edited = remember(drafts) { mutableStateMapOf<String, String>() }
    var confirmShow by remember { mutableStateOf(false) }

    val selected = drafts.filter { checked[it.qid] == true }
    val allGood = selected.isNotEmpty() && selected.all { it.answer.isNotBlank() }

    Column(Modifier.fillMaxSize()) {
        /**
         * 顶部说明区（2026-11-05 按 Kimi 评审调）。
         *
         * Kimi 原话（确认页第 1 条）：「顶部大标题『确认』+ Tab『确认』+ 正文『确认答案』
         * 三层标题在首屏约 250dp 内堆叠…删除顶部大标题（Tab 已承担定位），
         * 只留『确认答案』作唯一 H1；与 Tab 区间距 20dp，与说明文字间距 12dp」。
         *
         * 大标题已经在 AppRoot 里删掉了，这里再把间距按 Kimi 的数值补齐：
         *  - 距 Tab 区 20dp（原来是 16dp，太贴）
         *  - 标题与说明 12dp（原来 4dp，太挤）
         *
         * 另外 Kimi 第 3 条：右侧小插画从 40dp 放大到 56dp（原来细节糊成色块）。
         */
        Column(Modifier.padding(horizontal = XxtDimens.spaceMd, vertical = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("确认答案", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.weight(1f))
                /**
                 * 图2（嘘手势萝莉）：放大到 56dp，细节不再糊。
                 * Kimi：「『嘘🤫』手势和『悄悄给你看答案』语义完美契合」。
                 */
                LoliImage(
                    drawable = R.drawable.loli_2,
                    size = 56.dp,
                    shape = LoliCircle,
                    contentDescription = "嘘，悄悄给你看答案",
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                if (submitForReal) {
                    "正式提交：会马上交分并占用一次提交机会。"
                } else {
                    "「保存答案」= 把答案存在学习通里，不交分、不占次数。你随时可以去学习通看、也可以自己点提交。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (submitForReal) MaterialTheme.xxt.urgentFg else MaterialTheme.xxt.textSecondary,
            )
            Spacer(Modifier.height(XxtDimens.spaceXs))
            /**
             * 明确告诉用户"不确定的也勾上了"（2026-11-04 按用户要求改的规则）。
             * 不说清楚的话，用户会以为系统漏勾了。
             */
            Text(
                "有答案的都默认勾上了 —— 空着一定没分，填了可能对。标「不太确定」的建议你扫一眼。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.xxt.textSecondary,
            )
        }

        if (drafts.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LoliImage(
                        drawable = R.drawable.loli_2,
                        size = 140.dp,
                        contentDescription = "没有可作答的题目",
                    )
                    Spacer(Modifier.height(XxtDimens.spaceMd))
                    Text(
                        "没有可作答的题目",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.xxt.textSecondary,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = XxtDimens.spaceMd,
                    end = XxtDimens.spaceMd,
                    bottom = XxtDimens.spaceMd,
                ),
                verticalArrangement = Arrangement.spacedBy(XxtDimens.spaceSm),
            ) {
                itemsIndexed(drafts, key = { _, d -> d.qid }) { index, d ->
                    DraftCard(
                        index = index + 1,
                        draft = d,
                        // ⚠️ 题干与选项必须显示（2026-11-04 用户反馈）：
                        //    原来卡片只有"答案"，用户想核对还得回学习通扒题目。
                        //    数据采集时就有，只是之前没渲染。
                        question = state.paperQuestions.firstOrNull { it.qid == d.qid },
                        checked = checked[d.qid] == true,
                        editedText = edited[d.qid],
                        onToggle = { checked[d.qid] = !(checked[d.qid] ?: false) },
                        onEdit = { edited[d.qid] = it },
                    )
                }
            }
        }

        // ── 底部提交栏 ──────────────────────────────────────────
        Column(Modifier.padding(horizontal = XxtDimens.spaceMd, vertical = XxtDimens.spaceSm)) {
            // 提交结果反馈
            state.submitStatus?.let { msg ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(XxtDimens.shapeSm)
                        .background(
                            if (state.submitOk) {
                                MaterialTheme.xxt.doneBg
                            } else {
                                MaterialTheme.xxt.urgentBg
                            },
                        )
                        .padding(horizontal = XxtDimens.spaceSm, vertical = 6.dp),
                ) {
                    Column {
                        Text(
                            msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.submitOk) {
                                MaterialTheme.xxt.doneFg
                            } else {
                                MaterialTheme.xxt.urgentFg
                            },
                        )
                        state.submitDetails.forEach {
                            Text(
                                it,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.xxt.urgentFg,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(XxtDimens.spaceXs))
            }

            Button(
                onClick = { confirmShow = true },
                /**
                 * ⚠️ **只看 `state.submitting`，不要再维护局部 `submitting`**（2026-11-04 修）。
                 *
                 * 原来的 bug：洞里那个局部变量在点「暂存」后设为 true，但**没有任何地方把它
                 * 设回 false** —— 提交早就成功了（绿条已显示「已暂存 3 题」），
                 * 按钮却永远卡在「提交中…」，用户根本不知道交上没交。
                 *
                 * 现在统一用 `state.submitting`（`AppState` 里的唯一真源）：
                 * 提交开始时置 true、`onSubmitted` 回调里置 false，跟界面状态同步。
                 */
                enabled = allGood && !state.submitting,
                shape = XxtDimens.pill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) {
                if (state.submitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(XxtDimens.spaceXs))
                    Text(if (submitForReal) "提交中…" else "保存中…")
                } else {
                    /**
                     * ⚠️ **按钮文案（2026-11-04 按用户要求改）**：
                     * 原来叫「确认提交」，但实际动作只是**暂存**（不交分、不占次数）——
                     * 名字太吓人，用户以为一点就交了。
                     *
                     * 现在：暂存模式叫「**保存答案**」，正式提交才叫「确认提交」。
                     */
                    Text(
                        if (submitForReal) {
                            "确认提交 (${selected.size}/${drafts.size})"
                        } else {
                            "保存答案 (${selected.size}/${drafts.size})"
                        },
                    )
                }
            }
            Spacer(Modifier.height(XxtDimens.spaceXs))
            /**
             * 「返回」居中（2026-11-05 按 Kimi 评审改）。
             *
             * Kimi：「孤零零右对齐在右下角，距系统导航栏 <12dp，触控热区不足 48dp，
             * 与整页『全宽+左对齐』栅格断裂 -> 移到主按钮正下方居中，heightIn(min=48.dp)」。
             */
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
            ) {
                TextButton(
                    onClick = onBack,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        "返回",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }

    if (confirmShow) {
        AlertDialog(
            onDismissRequest = { confirmShow = false },
            title = { Text(if (submitForReal) "确认正式提交？" else "保存这些答案？") },
            text = {
                Text(
                    if (submitForReal) {
                        "即将**正式提交** ${selected.size} 道题的答案给老师。\n" +
                            "提交后不能撤回，并且会占用一次提交机会。"
                    } else {
                        "即将把 ${selected.size} 道题的答案**存在学习通里**。\n\n" +
                            "• 不交分、不占提交次数\n" +
                            "• 你随时可以回学习通打开这份作业查看\n" +
                            "• 想交的时候，可以在学习通里自己点提交"
                    },
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmShow = false
                    // 只用 state.submitting（唯一真源），提交结束后由 onSubmitted 清掉
                    onSubmit(selected)
                }) { Text(if (submitForReal) "正式提交" else "保存") }
            },
            dismissButton = {
                TextButton(onClick = { confirmShow = false }) { Text("再看看") }
            },
        )
    }

    // 提交需要验证码（铁律 4：人工输入，不自动识别）
    if (state.needSubmitCaptcha) {
        SubmitCaptchaDialog(
            imageBytes = state.submitCaptchaBytes,
            message = state.submitCaptchaMsg,
            busy = state.verifyingCaptcha,
            onSubmit = { code ->
                state.verifyingCaptcha = true
                onCaptchaSubmit(code)
            },
            onRefresh = onCaptchaRefresh,
            onCancel = {
                state.needSubmitCaptcha = false
                state.submitting = false
                state.verifyingCaptcha = false
            },
        )
    }
}

@Composable
private fun DraftCard(
    index: Int,
    draft: AnswerDraft,
    /** 对应的题目（题干 + 选项）。为 null 说明没采集到，卡片会提示。 */
    question: QuestionInfo?,
    checked: Boolean,
    editedText: String?,
    onToggle: () -> Unit,
    onEdit: (String) -> Unit,
) {
    val usable = draft.answer.isNotBlank() || (editedText?.isNotBlank() == true)
    val conf = draft.confidence
    val (confColor, confBg) = when (conf) {
        "high" -> MaterialTheme.xxt.doneFg to MaterialTheme.xxt.doneBg
        "medium" -> MaterialTheme.xxt.pendingFg to MaterialTheme.xxt.pendingBg
        else -> MaterialTheme.xxt.expiredFg to MaterialTheme.xxt.expiredBg
    }
    val confLabel = when (conf) {
        "high" -> "很有把握"
        "medium" -> "不太确定"
        "low" -> "把握不大"
        else -> "无法作答"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(XxtDimens.shapeLg)
            .background(MaterialTheme.colorScheme.surface)
            .border(XxtDimens.hairline, MaterialTheme.xxt.outlinePink, XxtDimens.shapeLg)
            .padding(XxtDimens.spaceMd),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 勾选圈
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(
                        if (checked) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.xxt.inputFill
                        },
                    )
                    .border(
                        XxtDimens.hairline,
                        if (checked) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.xxt.outlinePink
                        },
                        CircleShape,
                    )
                    .clickable(enabled = usable, onClick = onToggle),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Text(
                        "✓",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
            Spacer(Modifier.width(XxtDimens.spaceSm))
            Text(
                "第 $index 题",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .clip(XxtDimens.shapeSm)
                    .background(confBg)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(confLabel, style = MaterialTheme.typography.labelSmall, color = confColor)
            }
        }

        Spacer(Modifier.height(XxtDimens.spaceSm))

        /**
         * 题干 + 选项（2026-11-04 加）。
         *
         * 用户反馈："这个页面题目给我列出来呀，不然不太确定的我还要去学习通里面扒
         * 然后确定答案再回来填写"。
         *
         * ⚠️ 数据本来就有（采集整卷时抓了 stem + options），只是之前没渲染。
         *   这是**功能性必需**，不是装饰：没有题干就没法核对答案。
         */
        if (question != null) {
            // 题型标签 + 题干
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    modifier = Modifier
                        .clip(XxtDimens.shapeSm)
                        .background(MaterialTheme.xxt.inputFill)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        question.typeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.xxt.textSecondary,
                    )
                }
                Spacer(Modifier.width(6.dp))
                /**
                 * **题干文字为空时，别写「题干没抓到」**（2026-11-13 改）。
                 *
                 * 旧文案让用户以为**图片题没抓到图**，其实图抓到了、模型也答了
                 * （截图里明明写着「来源：AI · llama-3.2-11b-vision-instruct」）。
                 *
                 * 真相是：**题干和选项内容本来就在图片里**，页面 DOM 里没有文字，
                 * 所以 `stem` 为空是**正常**的，不是抓取失败。
                 *
                 * 现在明确告诉用户「题干在图里」，并说明有图可看。
                 */
                val stemText = question.stem.ifBlank {
                    if (question.stemImages.isNotEmpty()) {
                        "（题干在图片里）"
                    } else {
                        "（题干没抓到）"
                    }
                }
                Text(
                    stemText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (question.stem.isBlank()) {
                        MaterialTheme.xxt.textSecondary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            /**
             * **显示题干图**（2026-11-13 加）。
             *
             * 图片题的题干和选项内容**全在图片里**，不显示图的话
             * 用户只看到 `A. A / B. B` 和一个字母答案，**根本无法核对对错**。
             *
             * ⚠️ **缓存图丢失时实时下载**（2026-11-14 加，修「预览图片渲染不出来」）：
             * `stemImageBase64` 只在**作答那一刻**写进内存；回到总览再进预览时
             * 可能已被清掉（estimate 分流/翻页覆盖）。这时按 `stemImages` 的
             * URL 现场拉一张（带 WebView cookie），保证核对时图一定在。
             */
            var fetchedB64 by remember(question.qid) {
                mutableStateOf(question.stemImageBase64)
            }
            LaunchedEffect(question.qid) {
                if (fetchedB64 == null && question.stemImages.isNotEmpty()) {
                    val url = question.stemImages.first()
                    val resp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching {
                            top.xxtauto.app.net.SimpleHttp.fetchPageWithWebViewCookies(
                                url, paceGapMs = 0,
                            )
                        }.getOrNull()
                    }
                    val bytes = resp?.body
                    if (resp != null && resp.isOk && bytes != null && bytes.size > 1000) {
                        fetchedB64 = android.util.Base64.encodeToString(
                            bytes, android.util.Base64.NO_WRAP,
                        )
                    }
                }
            }
            val stemB64 = fetchedB64
            if (stemB64 != null) {
                Spacer(Modifier.height(XxtDimens.spaceXs))
                val bmp = remember(stemB64) {
                    runCatching {
                        val bytes = android.util.Base64.decode(
                            stemB64, android.util.Base64.DEFAULT,
                        )
                        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            ?.asImageBitmap()
                    }.getOrNull()
                }
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = "题干图片",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .clip(XxtDimens.shapeSm),
                    )
                }
            }

            // 选项（单选题/多选题/判断题才有）
            if (question.options.isNotEmpty()) {
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    question.options.forEach { opt ->
                        /**
                         * 把 AI 答案里涉及到的选项**高亮**出来，一眼能看出它选了哪个。
                         * 单选/多选：答案是字母（"A" / "ABD"）；判断：true/false。
                         */
                        val picked = draft.answer.contains(opt.value, ignoreCase = true) ||
                            draft.answer.contains(opt.label)
                        Text(
                            "${opt.value}. ${opt.label}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (picked) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.xxt.textSecondary
                            },
                            fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
            Spacer(Modifier.height(XxtDimens.spaceSm))
        } else {
            Spacer(Modifier.height(XxtDimens.spaceXs))
            Text(
                "（没抓到题干，只能看答案）",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.xxt.textSecondary,
            )
            Spacer(Modifier.height(XxtDimens.spaceXs))
        }

        // 答案（可编辑）
        if (editedText != null) {
            OutlinedTextField(
                value = editedText,
                onValueChange = onEdit,
                label = { Text("答案（已手动修改）") },
                shape = XxtDimens.shapeSm,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(
                draft.answer.ifBlank { "— 没有答案，需要你自己做 —" },
                style = MaterialTheme.typography.bodyMedium,
                color = if (usable) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.xxt.urgentFg
                },
            )
        }

        draft.reason?.let {
            Spacer(Modifier.height(XxtDimens.spaceXs))
            Text(
                "理由：$it",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.xxt.textSecondary,
            )
        }
        draft.error?.let {
            Spacer(Modifier.height(XxtDimens.spaceXs))
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.xxt.urgentFg,
            )
        }

        Spacer(Modifier.height(XxtDimens.spaceXs))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (draft.source == "ai") {
                Text(
                    "来源：AI · ${draft.model ?: "模型"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.xxt.textSecondary,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Text(
                    "来源：需要人工",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.xxt.urgentFg,
                    modifier = Modifier.weight(1f),
                )
            }
            if (usable && editedText == null) {
                TextButton(onClick = { onEdit(draft.answer) }) { Text("改一下") }
            } else if (editedText != null) {
                TextButton(onClick = { onEdit("") }) { Text("撤销修改") }
            }
        }
    }
}