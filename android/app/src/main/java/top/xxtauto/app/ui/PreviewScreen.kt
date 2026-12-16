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
                /**
                 * **唯一的例外：两模型打架**（2026-12-15 加）。
                 *
                 * 图片选择题会跑双模型交叉校验（`AnswerDraft.disputed` 非空 =
                 * 另一个厂商的模型给出了不同答案）。这种情况**默认不勾**，
                 * 让用户看一眼两边各答了什么再决定 —— 用户明确要求过这条。
                 *
                 * 其余情况仍按原规则：AI 给了答案就勾上（填错和空着都是 0 分，
                 * 但填对能得分，所以「宁可填错也不留空」）。
                 */
                put(d.qid, d.source == "ai" && hasAnswer && d.disputed == null)
            }
        }
    }
    // qid → 用户改过的答案
    val edited = remember(drafts) { mutableStateMapOf<String, String>() }
    var confirmShow by remember { mutableStateOf(false) }
    /** 「直接提交」二次确认（2026-11-27 加）。 */
    var directConfirmShow by remember { mutableStateOf(false) }
    /** 放大的图片 URL（2026-11-29 加）。 */
    var zoomUrl by remember { mutableStateOf<String?>(null) }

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
            /**
             * 暂存模式说明（2026-11-28 支持「隐藏说明小字」）。
             * 正式提交/已交过的风险确认始终保留，不随隐藏开关收起。
             */
            if (submitForReal || !state.hideHints) {
                Text(
                    if (submitForReal) {
                        if (state.forceRealSubmit) {
                            /**
                             * ⚠️ **这份作业已交过 → 强制正式提交**（2026-11-15 加）。
                             *
                             * 学习通不接受「已交作业再暂存」，只能正式提交。
                             * 必须明确告诉用户「会消耗一次重做机会」，
                             * 不能让他以为点的是「保存」。
                             */
                            "这份作业**已交过**，学习通不接受暂存 —— 本次会**正式提交**，" +
                                "并**消耗一次重做机会**（可重做次数会减 1）。"
                        } else {
                            "正式提交：会马上交分并占用一次提交机会。"
                        }
                    } else {
                        "「保存答案」= 把答案存在学习通里，不交分、不占次数。你随时可以去学习通看、也可以自己点提交。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (submitForReal) MaterialTheme.xxt.urgentFg else MaterialTheme.xxt.textSecondary,
                )
                Spacer(Modifier.height(XxtDimens.spaceXs))
            }
            /**
             * 明确告诉用户"不确定的也勾上了"（2026-11-04 按用户要求改的规则）。
             * 不说清楚的话，用户会以为系统漏勾了。
             */
            if (!state.hideHints) {
                Text(
                    "有答案的都默认勾上了 —— 空着一定没分，填了可能对。标「不太确定」的建议你扫一眼。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.xxt.textSecondary,
                )
            }

            /**
             * ⚠️ **整页级提醒：这份作业含图片题**（2026-11-15 按用户要求加）。
             *
             * 用户原话：「算了带图的作业写上提醒吧，让他们尽量手动答题」。
             *
             * 放在页面顶部（不是每题），因为：
             * - 用户一进来就知道这份要谨慎
             * - 不必滚到每题才看到
             *
             * 单题上还有更具体的提示（在题干图上方）。
             */
            /**
             * 统计图片题数量。
             *
             * ⚠️ **三条判据按优先级**（2026-11-15 修「整页提醒不显示」）：
             *
             * 1. `paperQuestions` 里 `stemImages` 非空（最准）
             * 2. **`drafts` 的 `model` 含 vision/-vl**（作答结果直接标了模型名）
             * 3. `drafts` 的 qid 在 `paperQuestions` 里对得上有图
             *
             * 之前只用了 1，但**重启 App 后 `paperQuestions` 可能还没恢复**
             * （它只在点开作业时从缓存填），于是 `imgCount=0` 提醒不显示。
             */
            val imgCount = run {
                val fromPaper = state.paperQuestions.count { it.stemImages.isNotEmpty() }
                if (fromPaper > 0) return@run fromPaper
                /** 兜底：视觉模型的调用记录 —— 视觉模型答的必然是图片题。 */
                val visionDrafts = drafts.count { q ->
                    val m = q.model?.lowercase() ?: ""
                    m.contains("vision") || m.contains("-vl") || m.contains("vl-") ||
                        m.contains("qwen3-vl")
                }
                if (visionDrafts > 0) return@run visionDrafts
                /** 最后兜底：qid 能对上且有图。 */
                drafts.count { q ->
                    state.paperQuestions.firstOrNull { it.qid == q.qid }
                        ?.stemImages?.isNotEmpty() == true
                }
            }
            if (imgCount > 0 && !state.hideHints) {
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(XxtDimens.shapeSm)
                        .background(MaterialTheme.xxt.urgentBg.copy(alpha = 0.55f))
                        .border(
                            XxtDimens.hairline,
                            MaterialTheme.xxt.urgentFg.copy(alpha = 0.5f),
                            XxtDimens.shapeSm,
                        )
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text(
                        "⚠️ 这份作业有 $imgCount 道**图片题**（题干/选项在图里）。\n" +
                            "AI 读图容易出错（图表题准确率约一半）——建议这些题你**对照图手动作答**，别直接交。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.xxt.urgentFg,
                    )
                }
            }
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
                        hideHints = state.hideHints,
                        onToggle = { checked[d.qid] = !(checked[d.qid] ?: false) },
                        onEdit = { edited[d.qid] = it },
                onImageClick = { url -> zoomUrl = url },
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
                     * ⚠️ **按钮文案必须说真话**（2026-11-15 再修）。
                     *
                     * ## 用户反馈
                     * 「这个重做和低分的保存是直接提交了吧，你要写对按钮上的字呀」
                     *
                     * 从「重做/低分」进去时，代码会**强制正式提交**
                     * （消耗一次重做机会），但按钮还写「保存答案」—— 严重误导。
                     *
                     * ## 现在三种文案
                     *
                     * 1. 已交过（强制正式提交）→ 「正式提交 · 消耗 1 次重做」
                     * 2. 设置里开了正式提交 → 「确认提交」
                     * 3. 普通暂存 → 「保存答案 · 不占次数」
                     */
                    Text(
                        when {
                            state.forceRealSubmit ->
                                "正式提交 · 消耗 1 次重做 (${selected.size}/${drafts.size})"
                            submitForReal ->
                                "确认提交 (${selected.size}/${drafts.size})"
                            else ->
                                "保存答案 · 不占次数 (${selected.size}/${drafts.size})"
                        },
                    )
                }
            }
            /**
             * **直接提交按钮**（2026-11-27 加，用户需求）。
             *
             * 用户原话：「有些作业有很多次重写机会，所以可以让用户选择直接提交」。
             * 主按钮默认是「保存答案」（不交分）；这里给一个显式的正式提交入口，
             * 一次性生效（不动设置里的全局开关），点前二次确认讲清代价。
             * 已经处于正式提交模式（全局开关/已交作业强制）时不重复显示。
             */
            if (!submitForReal && !state.forceRealSubmit) {
                Spacer(Modifier.height(XxtDimens.spaceXs))
                OutlinedButton(
                    onClick = { directConfirmShow = true },
                    enabled = allGood && !state.submitting,
                    shape = XxtDimens.pill,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text(
                        "直接提交 · 交分 (${selected.size}/${drafts.size})",
                        color = MaterialTheme.colorScheme.primary,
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
            title = {
                Text(
                    when {
                        state.forceRealSubmit -> "确认正式提交？（会消耗 1 次重做）"
                        submitForReal -> "确认正式提交？"
                        else -> "保存这些答案？"
                    },
                )
            },
            text = {
                Text(
                    when {
                        /**
                         * ⚠️ **已交作业必须走正式提交**（2026-11-15 加）。
                         *
                         * 用户反馈：「保存但不消耗提交次数」——
                         * 但这份作业已交过，学习通**不接受暂存**，
                         * 只能正式提交、必消耗一次重做机会。
                         *
                         * 必须在这里讲清，不能让他误以为是免费保存。
                         */
                        state.forceRealSubmit ->
                            "这份作业**已经交过**，学习通不接受「再暂存」——\n" +
                                "所以本次只能**正式提交** ${selected.size} 道题。\n\n" +
                                "• ⚠️ 会**消耗 1 次重做机会**（可重做次数减 1）\n" +
                                "• 提交后不能撤回\n" +
                                "• 分数以老师最终批阅为准\n\n" +
                                "如果你只是想先看看答案、不想交分 ——\n" +
                                "点「再看看」，回到学习通里手动提交。"

                        submitForReal ->
                            "即将**正式提交** ${selected.size} 道题的答案给老师。\n" +
                                "提交后不能撤回，并且会占用一次提交机会。"

                        else ->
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
                }) {
                    Text(
                        when {
                            state.forceRealSubmit -> "确认正式提交"
                            submitForReal -> "正式提交"
                            else -> "保存"
                        },
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmShow = false }) { Text("再看看") }
            },
        )
    }

    // 「直接提交」二次确认（2026-11-27 加）：讲清会交分、占次数，可重做的作业不怕
    if (directConfirmShow) {
        AlertDialog(
            onDismissRequest = { directConfirmShow = false },
            title = { Text("直接提交这些答案？") },
            text = {
                Text(
                    "即将**正式提交** ${selected.size} 道题的答案给老师。\n\n" +
                        "• 会马上交分，并占用一次提交机会\n" +
                        "• 提交后不能撤回\n" +
                        "• 如果这份作业允许多次重做/修改，交错了还能再改\n\n" +
                        "只想先存着不交分 —— 点「再看看」，用上面的「保存答案」。",
                )
            },
            confirmButton = {
                Button(onClick = {
                    directConfirmShow = false
                    // 一次性正式提交标志：onSubmitImpl 读取后即清
                    state.oneShotRealSubmit = true
                    onSubmit(selected)
                }) {
                    Text("确认直接提交")
                }
            },
            dismissButton = {
                TextButton(onClick = { directConfirmShow = false }) { Text("再看看") }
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

    /** 放大查看图片（2026-11-29 加）。 */
    zoomUrl?.let { url ->
        ImageViewerDialog(url = url, onClose = { zoomUrl = null })
    }
}

/**
 * **全屏看图**（2026-11-29 加）。
 *
 * 图片题里常常是一整张**选项表**，卡片里的缩略图被压到 320dp 高，
 * 字根本看不清 —— 点一下全屏看原图。
 */
@Composable
private fun ImageViewerDialog(url: String, onClose: () -> Unit) {
    var b64 by remember(url) { mutableStateOf<String?>(null) }
    LaunchedEffect(url) {
        val resp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                top.xxtauto.app.net.SimpleHttp.fetchPageWithWebViewCookies(url, paceGapMs = 0)
            }.getOrNull()
        }
        val bytes = resp?.body
        if (resp != null && resp.isOk && bytes != null && bytes.size > 1000) {
            b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        }
    }
    val data = b64
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(
            usePlatformDefaultWidth = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(androidx.compose.ui.graphics.Color.Black)
                .clickable(onClick = onClose),
            contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
            if (data != null) {
                val bmp = remember(data) {
                    runCatching {
                        val bytes = android.util.Base64.decode(data, android.util.Base64.DEFAULT)
                        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            ?.asImageBitmap()
                    }.getOrNull()
                }
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = "放大图片",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp)
                            .clickable(enabled = false) {},
                    )
                } else {
                    Text("图片加载中…", color = androidx.compose.ui.graphics.Color.White)
                }
            } else {
                Text("图片加载中…", color = androidx.compose.ui.graphics.Color.White)
            }
            Text(
                "点击空白处关闭",
                style = MaterialTheme.typography.labelSmall,
                color = androidx.compose.ui.graphics.Color.White,
                modifier = Modifier
                    .align(androidx.compose.ui.Alignment.BottomCenter)
                    .padding(16.dp),
            )
        }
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
    /** 隐藏说明小字（2026-11-28）：收起单题图片提醒等帮助文案。 */
    hideHints: Boolean = false,
    /** 点题干图放大（2026-11-29 加：图片题里常是一整张选项表，缩略图看不清）。 */
    onImageClick: (String) -> Unit = {},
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
             * ⚠️⚠️ **图片题友情提醒：建议手动做**（2026-11-15 按用户要求加）。
             *
             * ## 用户原话
             * 「算了带图的作业写上提醒吧，让他们尽量手动答题」
             *
             * ## 为什么
             *
             * 图片题（题干+选项都在图里）必须靠视觉模型读图，
             * 而免费视觉模型（Cloudflare `llama-3.2-11b-vision`）**对图表题准确率约 50%**
             * —— 统计图、坐标图、表格这类它经常看错。
             *
             * 文字题走文本模型（`qwen3.8-flash`）准确率明显更高。
             *
             * ## 提示放在题干图上方（不是折叠的说明里）
             *
             * 用户核对答案时第一眼就能看到，不会被忽略。
             */
            if (question.stemImages.isNotEmpty() && !hideHints) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(XxtDimens.shapeSm)
                        .background(MaterialTheme.xxt.pendingBg)
                        .border(
                            XxtDimens.hairline,
                            MaterialTheme.xxt.pendingBorder,
                            XxtDimens.shapeSm,
                        )
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text(
                        "⚠️ 图片题 AI 容易看错（图表题准确率约一半）——建议你对照下面的图**手动作答**",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.xxt.pendingFg,
                    )
                }
                Spacer(Modifier.height(XxtDimens.spaceXs))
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
            /**
             * **显示题干图**（2026-11-13 加，2026-11-29 改成显示**全部**图）。
             *
             * ## 为什么要显示全部
             *
             * 真机证据：图片题的 `stemImages` 经常有 **3 张**（题干图 / 选项表 / 附图），
             * 而 DOM 里**一个字都没有**（`题干长=0`）。
             * 原来只渲染第 1 张 → 用户看到裸的 `A. B.`，还是看不到选项内容，
             * 根本没法核对 AI 的答案对不对。
             *
             * 现在**每张都渲染**，并标注「图 1/3」。
             *
             * ⚠️ 缓存图丢失时实时下载（2026-11-14 加，修「预览图片渲染不出来」）：
             * `stemImageBase64` 只在**作答那一刻**写进内存；回到总览再进预览时
             * 可能已被清掉（estimate 分流/翻页覆盖）。这时按 `stemImages` 的
             * URL 现场拉（带 WebView cookie），保证核对时图一定在。
             */
            val imgUrls = question.stemImages
            var imgB64s by remember(question.qid) { mutableStateOf<List<String>>(emptyList()) }
            LaunchedEffect(question.qid) {
                if (imgUrls.isEmpty()) return@LaunchedEffect
                // 已有内存图就先用，缺的再下载
                val pre = question.stemImageBase64?.let { listOf(it) } ?: emptyList()
                if (pre.size >= imgUrls.size) {
                    imgB64s = pre
                    return@LaunchedEffect
                }
                val fetched = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    imgUrls.map { url ->
                        runCatching {
                            top.xxtauto.app.net.SimpleHttp.fetchPageWithWebViewCookies(
                                url, paceGapMs = 0,
                            )
                        }.getOrNull()
                    }
                }
                val out = ArrayList<String>()
                for ((i, resp) in fetched.withIndex()) {
                    val bytes = resp?.body
                    out.add(
                        if (i == 0 && question.stemImageBase64 != null) {
                            question.stemImageBase64
                        } else if (resp != null && resp.isOk && bytes != null && bytes.size > 1000) {
                            android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                        } else {
                            ""
                        },
                    )
                }
                imgB64s = out
            }
            if (imgB64s.isNotEmpty()) {
                Spacer(Modifier.height(XxtDimens.spaceXs))
                imgB64s.forEachIndexed { idx, b64 ->
                    if (b64.isBlank()) return@forEachIndexed
                    val bmp = remember(b64) {
                        runCatching {
                            val bytes = android.util.Base64.decode(
                                b64, android.util.Base64.DEFAULT,
                            )
                            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                ?.asImageBitmap()
                        }.getOrNull()
                    }
                    if (bmp != null) {
                        if (imgB64s.size > 1) {
                            Text(
                                "图 ${idx + 1}/${imgB64s.size}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.xxt.textSecondary,
                            )
                            Spacer(Modifier.height(2.dp))
                        }
                        /**
                         * **点图放大**（2026-11-29 加）。
                         *
                         * 图片题里经常是一整张**选项表**，缩略图根本看不清字。
                         * 点一下全屏看原图。
                         */
                        val zoomUrl = imgUrls.getOrNull(idx)
                        Image(
                            bitmap = bmp,
                            contentDescription = "题干图片 ${idx + 1}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 320.dp)
                                .clip(XxtDimens.shapeSm)
                                .then(
                                    if (zoomUrl != null) {
                                        Modifier.clickable { onImageClick(zoomUrl) }
                                    } else {
                                        Modifier
                                    },
                                ),
                        )
                        Spacer(Modifier.height(XxtDimens.spaceXs))
                    }
                }
            }

            // 选项（单选题/多选题/判断题才有）
            if (question.options.isNotEmpty()) {
                Spacer(Modifier.height(XxtDimens.spaceXs))
                /**
                 * **选项内容在图里**的提示（2026-11-29 加）。
                 *
                 * ## 判据
                 *
                 * DOM 里只有 `<label>A.</label>` 这种**占位**时，
                 * `parseChoiceOptions` 回退成 `label = value`，
                 * 于是用户看到裸的 `A.` `B.`，像是 App 坏了。
                 *
                 * 识别：`label` 去掉空白后**长度 ≤ 2 且等于 value**（A→A、B→B）
                 * —— 正常选项文本不可能这么短。
                 */
                val optionsInImage = top.xxtauto.app.app.allOptionsLiveInImage(
                    question.options.map { it.label to it.value },
                )
                if (optionsInImage) {
                    Text(
                        "（选项内容在上面的图里 —— 点图可放大）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.xxt.textSecondary,
                    )
                    Spacer(Modifier.height(2.dp))
                }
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
        /**
         * **两模型答案打架**（2026-12-15 加）。
         *
         * 这类题默认不勾选，所以必须把「另一个模型答了什么」写清楚，
         * 否则用户只看到「这题没勾」，不知道是在哪两个答案之间选。
         */
        draft.disputed?.let {
            /**
             * 文案分两种（2026-12-16 加）：
             * - `另一模型…` → 两模型打架；
             * - 其它（如「答案是从模型正文里抓的字母…」）→ 答案本身不可靠。
             */
            val head = if (it.startsWith("另一模型")) {
                "⚠ 两个模型答案不一致：本题填 ${draft.answer.ifBlank { "（空）" }}，$it。这题默认没勾选，确认后再勾。"
            } else {
                "⚠ 这题的答案不可靠，默认没勾选：$it。暂填 ${draft.answer.ifBlank { "（空）" }}，请自己核对后再勾。"
            }
            Spacer(Modifier.height(XxtDimens.spaceXs))
            Text(
                head,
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