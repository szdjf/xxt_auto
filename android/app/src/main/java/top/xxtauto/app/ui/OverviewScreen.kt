package top.xxtauto.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.xxtauto.app.R
import top.xxtauto.app.app.AppState
import top.xxtauto.app.app.AppTab
import top.xxtauto.app.app.HomeworkItem
import top.xxtauto.app.app.WorkRef
import top.xxtauto.app.ui.theme.XxtDimens
import top.xxtauto.app.ui.theme.xxt
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class TaskFilter(val label: String) {
    Todo("未交"),
    Urgent("紧急"),
    /**
     * 「待重做」—— 老师把作业**打回**了，可以重新作答。
     *
     * ⚠️ 单独一档（2026-11-04 加）：之前它混在"全部"里按"已交"显示，
     *    用户根本看不出来有作业可以重做。
     */
    Redo("重做"),
    /** 低分：交过、还能改（edit/redo），且上次成绩 < 75 分（用户阈值）。 */
    LowScore("低分"),
    All("全部"),
}

/**
 * 视图：作业总览（原生，M1｜v2.1 按 Kimi 视觉评审修正）。
 *
 * Kimi 评审（看截图后）指出的问题与本次改动：
 *  1. 粉色调不统一 → 全页只保留两档粉（#E8547C 主色 / #FFD9E2 浅底）；"未交"徽标
 *     从第二支粉（#B23A5E/#FFDCE4）降为**白底 + 主色描边 + 主色文字**。
 *  2. 未交徽标与倒计时抢"紧急"语义 → 紧急语义只留一处：倒计时用警报红 #D92D20，
 *     徽标不再用红。
 *  3. 卡片描边发灰 → 换成**浅粉描边** #F3C2D0，禁止中性灰。
 *  4. 大数字比例失衡 → 32→34sp、颜色改深粉 #C2185B、与标题基线对齐。
 *  5. 结论卡副信息对比度不足 → 改深玫灰 #8A3B54。
 *  6. "可进入"太隐晦 → 改「进入 ›」并用主色。
 *  7. emoji 图标不称职 → 全部去掉，改为**纯文字徽标**。
 */
@Composable
fun OverviewScreen(
    state: AppState,
    onRefresh: () -> Unit,
    onOpenOnline: () -> Unit,
    onOpenHomework: (WorkRef) -> Unit,
    onSolve: () -> Unit,
    onStartQueue: (Set<String>) -> Unit,
) {
    /** 作答中每秒刷新一次，让「已用时」真的在动（2026-11-13 加）。 */
    var solveTick by remember { mutableStateOf(0) }
    LaunchedEffect(state.solving) {
        while (state.solving) {
            kotlinx.coroutines.delay(1000)
            solveTick++
        }
    }
    @Suppress("UNUSED_VARIABLE")
    val solvingElapsedSec = if (state.solving && state.solvingStartedAt > 0) {
        solveTick // 触发重组用
        (System.currentTimeMillis() - state.solvingStartedAt) / 1000
    } else 0L

    var filter by remember { mutableStateOf(TaskFilter.Todo) }
    val today = remember { SimpleDateFormat("M月d日 EEEE", Locale.CHINA).format(Date()) }

    val visible = remember(state.homeworks, filter) {
        when (filter) {
            TaskFilter.Todo -> state.homeworks.filter { it.isTodo }
            TaskFilter.Urgent -> state.homeworks.filter { it.isUrgent }
            /**
             * **「重做」= 真的需要重做的作业**（2026-11-15 三修）。
             *
             * ## 用户反馈
             * 「满分且没打回也让我重做？」—— 截图里《非参数统计·平时考核2》
             * **上次 100 分**（满分）、状态「已完成」，却出现在「重做」筛选里。
             *
             * ## 为什么之前会这样
             *
             * 老逻辑是「技术上能重做就进重做」：
             * ```kotlin
             * val canRedo = isRedo || modifiable == "redo" || modifiable == "edit"
             * sc == null || sc >= 75.0    // ← 满分 100 也满足！
             * ```
             * 学习通给**所有已交作业**都挂「重做」按钮（`redoTimes`），
             * 所以 `modifiable == "redo"` 是常态 —— 不代表老师要求重做。
             *
             * ## 现在的语义
             *
             * 「重做」= **需要重新做的**，两个条件之一：
             * 1. **分数不理想**（`< 75`，但那些归「低分」了）
             * 2. **分数未知** —— 可能没批完，值得点进去看
             *
             * **满分（≥ 90）一律不进「重做」** —— 已经做得很好了，
             * 塞进「重做」只会让用户去点不该点的东西（万一覆盖了 100 分呢）。
             *
             * 用户仍能在「全部」和「已完成」里找到它。
             */
            TaskFilter.Redo -> state.homeworks.filter { h ->
                val canRedo = h.isRedo || h.modifiable == "redo" || h.modifiable == "edit"
                if (!canRedo) return@filter false
                val sc = h.score
                when {
                    /** 分数未知 —— 可能没批完，列出来让用户判断。 */
                    sc == null -> true
                    /** 90 分以上视为「做得很好」，不进重做（用户明确反馈）。 */
                    sc >= 90.0 -> false
                    /** 75~90：分数够但不算优秀，可重做也可不动 —— 保留在重做里。 */
                    sc >= 75.0 -> true
                    /** < 75 归「低分」。 */
                    else -> false
                }
            }
            /**
             * **低分过滤**（2026-11-14 加，同日两改）。
             *
             * ## 谁能进「低分」
             *
             * 1. **有分数且 < 75** —— 明确的低分（真机实测 31.1 分那份）
             * 2. **打回但分数未知** —— 也算（要重做提分）
             *
             * ## 为什么第 2 条要加
             *
             * 用户反馈：「老师已打回，可以重新作答」的作业被放进了「重做」，
             * 应该进「低分」—— 打回本身就意味着要重做提分，
             * 而且它的 `score` 经常是 `null`，老条件 `sc != null && sc < 75`
             * 直接把它排除了。
             */
            TaskFilter.LowScore -> state.homeworks.filter { h ->
                val sc = h.score
                val canRedo = h.modifiable == "edit" || h.modifiable == "redo" || h.isRedo
                when {
                    /** 明确低分。 */
                    sc != null && sc < 75.0 && canRedo -> true
                    /** 老师打回、分数未知 —— 也算低分（要重做提分）。 */
                    h.modifiable == "redo" && sc == null -> true
                    else -> false
                }
            }
            TaskFilter.All -> state.homeworks
        }
    }
    val grouped = remember(visible) {
        visible.groupBy { it.course.ifBlank { "未标注课程" } }
    }

    // 批量选择（队列 M4）：勾选的作业会进入队列，逐份过预览闸门
    var selectedForQueue by remember { mutableStateOf(setOf<String>()) }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(XxtDimens.spaceMd)) {
            ConclusionCard(state, today)
        }

        /**
         * **筛选栏 + 「有空题」入口合并成一行**（2026-11-05 按 Kimi 评审改）。
         *
         * Kimi 原话（总览页第 1 条）：
         * 「『有空题 5 份』按钮独占一行且右对齐，左侧大段空白，
         * 工具区变成两行错落布局，阅读流断裂 -> 并入 Chip 同一行横向滚动」。
         *
         * 原来为了修「被压成只剩一个字」，把「有空题」单独放一行，
         * 结果变成左侧大片空白 + 两行错落。现在用**横向滚动**同时解决两件事：
         *  - 一行排布，阅读流连续
         *  - 屏幕不够宽时可以横向滑动，chip 不会被压扁
         *
         * 「有空题」样式与筛选 chip 统一为 tonal 填充（浅粉底 + 深粉字、无描边），
         * 视觉上属于同一族，但它点了是**跳转**而不是筛选。
         */
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = XxtDimens.spaceMd),
            horizontalArrangement = Arrangement.spacedBy(XxtDimens.spaceSm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TaskFilter.entries.forEach { f ->
                FilterChip(
                    selected = filter == f,
                    onClick = { filter = f },
                    shape = XxtDimens.pill,
                    label = { Text(f.label, maxLines = 1, softWrap = false) },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Color.Transparent,
                        labelColor = MaterialTheme.xxt.tabInactive,
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = filter == f,
                        borderColor = MaterialTheme.xxt.outlinePink,
                        selectedBorderColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                )
            }

            // 分隔线：把「筛选档」和「跳转入口」轻轻分开（不抢戏，只是暗示分组）
            Box(
                Modifier
                    .width(1.dp)
                    .height(20.dp)
                    .background(MaterialTheme.xxt.outlinePink),
            )

            /**
             * 「有空题」→ 进扫描页。
             * 与筛选 chip 用同一族 tonal 配色（浅粉底 + 深粉字），不再用红描边抢眼。
             */
            val blankCount = state.scanner.withBlanks.size
            FilterChip(
                selected = false,
                onClick = { state.tab = AppTab.Scan },
                shape = XxtDimens.pill,
                label = {
                    Text(
                        if (blankCount > 0) "空题$blankCount" else "空题",
                        maxLines = 1,
                        softWrap = false,
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = Color(0xFFFCE0E8),
                    labelColor = Color(0xFFAD1457),
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = false,
                    borderColor = MaterialTheme.xxt.urgentFg,
                    selectedBorderColor = MaterialTheme.xxt.urgentFg,
                ),
            )
        }

        Spacer(Modifier.height(XxtDimens.spaceSm))

        // ── 还有空题的作业（AI 记录 + 扫描结果，2026-11-05）───────
        if (state.worksWithBlanks.isNotEmpty() || state.scanner.withBlanks.isNotEmpty()) {
            BlankWorksCard(state)
            Spacer(Modifier.height(XxtDimens.spaceSm))
        }

        // ── 题型分流结果（进过作业后才有）────────────────────────
        if (state.triageKnown) {
            TriageBanner(state)
            Spacer(Modifier.height(XxtDimens.spaceSm))
        }

        if (visible.isEmpty() && state.homeworks.isNotEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LoliImage(
                        drawable = R.drawable.loli_4,
                        size = 160.dp,
                        contentDescription = "这个筛选下暂时没有作业",
                    )
                    Spacer(Modifier.height(XxtDimens.spaceMd))
                    Text(
                        "这个筛选下暂时没有作业",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.xxt.textSecondary,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(
                    start = XxtDimens.spaceMd,
                    end = XxtDimens.spaceMd,
                    bottom = XxtDimens.spaceMd,
                ),
                verticalArrangement = Arrangement.spacedBy(XxtDimens.spaceSm),
            ) {
                grouped.forEach { (course, list) ->
                    /**
                     * 课程分组标题（2026-11-05 按 Kimi 评审改）。
                     *
                     * Kimi 原话：「课程分组标题『《Linux操...》』约 5 个字就被省略，
                     * 课程名信息基本丢光 -> 标题给满行宽：Modifier.weight(1f) + maxLines = 1
                     * + TextOverflow.Ellipsis、13.sp、#AD1457」。
                     *
                     * 原来的问题：标题没设 `fillMaxWidth()`，被 LazyColumn 的测量约束挤窄了，
                     * 于是 5 个字就开始省略。现在给满行宽 + 明确省略号规则。
                     */
                    item(key = "h-$course") {
                        Text(
                            course,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFAD1457),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    top = XxtDimens.spaceLg,
                                    bottom = XxtDimens.spaceSm,
                                ),
                        )
                    }
                    items(list, key = { it.taskrefId ?: it.index.toString() }) { hw ->
                        val key = hw.taskrefId ?: hw.index.toString()
                        HomeworkRow(
                            hw = hw,
                            queueChecked = selectedForQueue.contains(key),
                            queueEnabled = hw.ref != null && !state.queueRunning,
                            onToggleQueue = {
                                selectedForQueue = if (selectedForQueue.contains(key)) {
                                    selectedForQueue - key
                                } else {
                                    selectedForQueue + key
                                }
                            },
                            onOpenHomework = onOpenHomework,
                            onSeeTriage = { ref ->
                                // 打开作业（后台解析题型）+ 切到题型检测页（用户看得见）
                                onOpenHomework(ref)
                                state.tab = AppTab.Triage
                            },
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = XxtDimens.spaceMd, vertical = XxtDimens.spaceSm),
            horizontalArrangement = Arrangement.spacedBy(XxtDimens.spaceSm),
        ) {
            Button(
                onClick = onRefresh,
                shape = XxtDimens.pill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp),
            ) {
                Text(if (state.homeworks.isEmpty()) "拉取作业列表" else "刷新")
            }
            /**
             * ⚠️ 2026-11-04 删掉了「学习通」按钮（原本跳 AppTab.Online 分页）。
             *    那个分页已经不存在了 —— 用户看不到学习通原始网页，一切都在原生界面里完成。
             *
             *    `onOpenOnline` 参数仍然保留在函数签名里（调用方还在传），
             *    但这里不再使用它 —— 留着是为了以后真要加"查看原始网页"入口时不用改签名。
             */
        }

        // ── 批量队列（M4）────────────────────────────────────────
        if (selectedForQueue.isNotEmpty() || state.queueRunning) {
            Spacer(Modifier.height(XxtDimens.spaceXs))
            if (state.queueRunning) {
                QueueProgress(state)
            } else {
                Button(
                    onClick = { onStartQueue(selectedForQueue) },
                    shape = XxtDimens.pill,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        // ⚠️ 与「刷新」按钮同宽（2026-11-12 修「按钮长度不一样」）：
                        //    刷新在带 spaceMd 边距的 Row 里，裸 fillMaxWidth 会比它宽一圈。
                        .padding(horizontal = XxtDimens.spaceMd)
                        .height(52.dp),
                ) {
                    Text("批量处理这 ${selectedForQueue.size} 份（会逐份等你确认）")
                }
            }
        }

        // ── AI 作答入口 ─────────────────────────────────────────
        // ⚠️ **三种状态收敛**（2026-11-14 改「做都做完了还让看题型」）：
        //    ① 批量勾选/队列运行 → 只显示批量按钮/进度
        //    ② **已生成草稿（AI 做过这份）→ 只显示「查看答案预览」**
        //    ③ 还没做过 → 让 AI 做 + 查看题型检测
        //
        // ⚠️ **2026-11-15 修「依旧让我动手」**：
        //    老条件 `state.triageAuto > 0` —— 只要 AI 一题都做不了，
        //    按钮就**整个消失**，用户只能干瞪眼。
        //    现在改成 `triageKnown`（知道有题就行），哪怕全是人工题，
        //    也让他能进「确认答案」页看到题目、手动填。
        if (!state.queueRunning && selectedForQueue.isEmpty() && state.triageKnown && !state.hasDrafts) {
            Spacer(Modifier.height(XxtDimens.spaceXs))
            Button(
                onClick = onSolve,
                enabled = !state.solving,
                shape = XxtDimens.pill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = XxtDimens.spaceMd)
                    .height(52.dp),
            ) {
                if (state.solving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Spacer(Modifier.width(XxtDimens.spaceXs))
                    /**
                     * ⚠️ **显示"卡在哪 + 已用时"**（2026-11-13 加）。
                     * 原来只有一句「AI 正在作答…」，一上午没动静用户完全不知道发生了什么。
                     * 现在能看到是卡在"等采集回调"还是"模型调用中"，以及用了多久。
                     */
                    val sec = if (state.solvingStartedAt > 0) {
                        (System.currentTimeMillis() - state.solvingStartedAt) / 1000
                    } else 0L
                    val stage = state.solvingStage.ifBlank { "准备中" }
                    Text("作答中：$stage（已用 ${sec}s）")
                } else {
                    /**
                     * 有可自动题 → 「让 AI 做这 N 道题」；
                     * 全是人工题 → 「打开答题页（人工填）」（按钮不该消失，2026-11-15）。
                     */
                    if (state.triageAuto > 0) {
                        Text("让 AI 做这 ${state.triageAuto} 道题")
                    } else {
                        Text("打开答题页（全部人工）")
                    }
                }
            }
            state.solveError?.let {
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.xxt.urgentFg,
                )
            }
            /**
             * **逐题失败原因**（2026-11-13 加，功能层最小实现）。
             *
             * 用户要求：「失败说清楚原因是啥（可以是红色小字显示在某位置
             * 或者直接弹窗，这个可交给 kimi 设计）」。
             *
             * 这里先做最直接的形态：红字逐条列出「第 N 题 · 原因」，
             * 最多 6 条 + 「还有 X 题」。
             * ⚠️ 视觉/交互（是否折叠、是否弹窗、配色）**待 Kimi 出方案后替换**。
             */
            if (state.solveFailures.isNotEmpty() && !state.hideHints) {
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Column(
                    modifier = Modifier.padding(horizontal = XxtDimens.spaceMd),
                ) {
                    Text(
                        "有 ${state.solveFailures.size} 题没做出来，原因：",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.xxt.urgentFg,
                    )
                    state.solveFailures.take(6).forEach { (label, reason) ->
                        Text(
                            "· $label：$reason",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.xxt.urgentFg,
                        )
                    }
                    if (state.solveFailures.size > 6) {
                        Text(
                            "…还有 ${state.solveFailures.size - 6} 题",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.xxt.textSecondary,
                        )
                    }
                }
            }
            /**
             * 「查看题型检测」入口（2026-11-05 需求4）。
             *
             * 用户原话：「检测题型能单开一个页面吗，一点击检测题型进入那个页面
             * 看选中的作业分别有哪些题型，哪些AI能做」。
             */
            Spacer(Modifier.height(XxtDimens.spaceXs))
            OutlinedButton(
                onClick = { state.tab = AppTab.Triage },
                shape = XxtDimens.pill,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = XxtDimens.spaceMd)
                    .height(44.dp),
            ) { Text("查看题型检测（哪题 AI 能做）") }
        }
        /**
         * **已有草稿 → 直接进确认页**（2026-11-28 修「重启后没法保存提交」）。
         *
         * 原来「查看答案预览」嵌在「!hasDrafts」块里，有草稿时反而整块不渲染，
         * 用户找不到入口。这里独立出来：只要 AI 做过这份（有草稿），
         * 就给一个显式入口去确认/保存/提交。
         */
        if (!state.queueRunning && selectedForQueue.isEmpty() && state.hasDrafts) {
            Spacer(Modifier.height(XxtDimens.spaceXs))
            Button(
                onClick = { state.tab = AppTab.Preview },
                shape = XxtDimens.pill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = XxtDimens.spaceMd)
                    .height(52.dp),
            ) { Text("查看已生成的答案（${state.drafts.size} 题）· 去确认") }
        }
        if (state.worklistLoadedAt > 0) {
            Text(
                "上次拉取：" + SimpleDateFormat("HH:mm:ss", Locale.CHINA)
                    .format(Date(state.worklistLoadedAt)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.xxt.textSecondary,
                modifier = Modifier.padding(
                    start = XxtDimens.spaceMd,
                    bottom = XxtDimens.spaceSm,
                ),
            )
        }
    }
}

@Composable
private fun QueueProgress(state: AppState) {
    val cur = state.queue.getOrNull(state.queueIndex)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(XxtDimens.shapeMd)
            .background(MaterialTheme.colorScheme.primaryContainer)
            .padding(XxtDimens.spaceMd),
    ) {
        Column {
            Text(
                "批量处理中：${state.queueDone}/${state.queueTotal}",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            cur?.let {
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Text(
                    "《${it.homework.title}》· ${it.stage}" +
                        (if (it.autoCount > 0) " · ${it.autoCount} 题可自动" else ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.xxt.containerMuted,
                )
                it.error?.let { e ->
                    Spacer(Modifier.height(XxtDimens.spaceXs))
                    Text(e, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.xxt.urgentFg)
                }
            }
            state.queueSummary?.let {
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.xxt.containerMuted,
                )
            }
        }
    }
}

@Composable
private fun TriageBanner(state: AppState) {
    /**
     * ⚠️⚠️ **没有真实采集数据时，不要报「0 题能自动做」**（2026-11-15 修）。
     *
     * ## 用户反馈
     * 「这个也还是有问题」—— 截图显示「这份作业：**0 题能自动做 · 1 题要你自己做**」，
     * 而这明明是份 16 题全可自动的作业。
     *
     * ## 为什么会这样
     *
     * `triageAuto` / `triageManual` 是**内存状态**，App 重启后归零。
     * 然后单题探测（或缓存外的残留）给出 `0/1`，UI 就直接显示了。
     *
     * ## 现在
     *
     * - `paperQuestions` 有数据（真采过）→ 显示真实统计
     * - 没有数据 → 显示「还没采集题目」而不是误导性的 0/1
     */
    val hasPaper = state.paperQuestions.isNotEmpty()
    val total = state.paperQuestions.size
    val autoCount = state.paperQuestions.count { it.auto }

    /**
     * ⚠️⚠️ **学习通提示页优先显示**（2026-11-29 加，修「AI 作答好久没显示完成」）。
     *
     * 实测《大数据编程技术作业二》：答题页返回的是学习通的**提示页**，
     * 文字是「信息提示 已过时效，不能操作!」——
     * 也就是**服务端已经不让答这份作业了**（老师关了提交入口 / 过了有效期），
     * 但列表页还显示「未提交 · 剩余20小时8分钟」。
     *
     * 这个提示是**唯一能告诉用户真相**的信息，必须压在最上面。
     */
    val tip = state.paperTip
    if (!tip.isNullOrBlank()) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = XxtDimens.shapeMd,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.xxt.urgentBg,
            ),
        ) {
            Column(Modifier.padding(XxtDimens.spaceMd)) {
                Text(
                    "这份作业现在做不了",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.xxt.urgentFg,
                )
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Text(
                    "学习通提示：$tip",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.xxt.urgentFg,
                )
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Text(
                    "（作业列表里还显示着「未提交」，那是列表状态没更新 —— 以这里的提示为准）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.xxt.urgentFg,
                )
            }
        }
        return
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(XxtDimens.shapeMd)
            .background(MaterialTheme.colorScheme.primaryContainer)
            .padding(XxtDimens.spaceMd),
    ) {
        Column {
            Text(
                if (hasPaper) {
                    "这份作业：$autoCount 题能自动做 · ${total - autoCount} 题要你自己做"
                } else {
                    "这份作业还没采集题目 —— 点「看题型」或直接点作业名打开"
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            val byType = state.triageByType.entries
                .filter { it.key != "__total" && it.value > 0 }
                .joinToString(" · ") { "${typeLabel(it.key)} ${it.value}" }
            if (byType.isNotBlank()) {
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Text(
                    byType,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.xxt.containerMuted,
                )
            }
            if (!state.hideHints) {
                state.typeSummaryText?.let {
                    Spacer(Modifier.height(XxtDimens.spaceXs))
                    Text(
                        it,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.xxt.containerMuted,
                    )
                }
            }
        }
    }
}

/**
 * 「还有空题的作业」卡片（2026-11-05，2026-11-05 改折叠）。
 *
 * 用户原话：「这个在这里挡着很影响看下面未完成作业的体验啊」。
 *
 * ## 改进
 *
 *  1. **默认折叠**，只显示一行汇总（`📌 还有空题的作业（2 份）  展开 ›`）。
 *     用户点了才展开列表 —— 不再一直占着屏幕上半部分。
 *  2. **已过滤"等于没做"的作业**：用户说
 *     「那些有空题扫描出来的是本来就一空，一题没写的，那不和未作一样吗」。
 *     判定：`blankCount >= total`（全空）的作业**不进这个卡片** ——
 *     那些本该在下面的「未交」列表里，重复出现只会让用户困惑。
 *     卡片只放「**做了一部分、还剩一些**」的作业，这才是它该干的事。
 */
@Composable
private fun BlankWorksCard(state: AppState) {
    /**
     * 两个来源合并（同 workKey 取较大空题数）。
     * 来源1：`worksWithBlanks`（AI 生成时记的）
     * 来源2：`scanner.withBlanks`（扫描时看服务端记录了几题已作答）
     */
    val merged = remember(state.worksWithBlanks, state.scanner.results) {
        // value = Triple(标题, Triple(空题数, 总数, 课程), 来源)
        val map = LinkedHashMap<String, Triple<String, Triple<Int, Int, String>, String>>()
        state.worksWithBlanks.forEach { w ->
            map[w.workKey] = Triple(
                w.title,
                Triple(w.blankCount, w.total, w.course),
                "AI 生成",
            )
        }
        state.scanner.withBlanks.forEach { r ->
            val old = map[r.workKey]
            val blank = if (old != null) maxOf(old.second.first, r.blankCount) else r.blankCount
            val total = if (old != null) maxOf(old.second.second, r.total) else r.total
            map[r.workKey] = Triple(
                r.title.ifBlank { old?.first ?: "" },
                Triple(blank, total, r.course.ifBlank { old?.second?.third ?: "" }),
                if (old != null) "AI + 扫描" else "扫描",
            )
        }
        map.values
            /**
             * **排除"全空"的作业**（2026-11-05 用户反馈）。
             *
             * 用户：「那些有空题扫描出来的是本来就一空，一题没写的，那不和未作一样吗」。
             *
             * 说得对 —— 一题没写的作业本来就在下面「未交」列表里，
             * 再在"待补"卡片里列一遍纯属重复，还让人以为有两件事要做。
             *
             * 所以这里只留「做了一部分」的（blank < total）。
             * total 未知（0）时保守保留（宁可多显示也不漏）。
             */
            .filter { (_, info, _) ->
                val (blank, total, _) = info
                total <= 0 || blank < total
            }
            .sortedByDescending { it.second.first }
            .toList()
    }

    if (merged.isEmpty()) return

    // 折叠状态（默认收起 —— 用户明确说挡着看下面的作业了）
    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = XxtDimens.spaceMd),
        shape = XxtDimens.shapeMd,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.xxt.urgentBg,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(XxtDimens.spaceSm),
        ) {
            // 汇总行（永远显示）
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "还有空题：${merged.size} 份",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.xxt.urgentFg,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    if (expanded) "收起 ‹" else "展开 ›",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.xxt.urgentFg,
                )
            }

            if (expanded) {
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Text(
                    "这些作业做了一部分、还剩一些没填 —— 点开才能看到全部。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.xxt.urgentFg,
                )
                Spacer(Modifier.height(XxtDimens.spaceXs))
                merged.forEach { (title, info, src) ->
                    val (blank, total, course) = info
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                title,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = buildString {
                                if (course.isNotBlank()) append(course)
                                if (isNotEmpty()) append(" · ")
                                append(src)
                            }
                            Text(
                                sub,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.xxt.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            if (total > 0) "$blank/$total 空" else "$blank 空",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.xxt.urgentFg,
                        )
                    }
                }
            }
        }
    }
}

/** 题型码 → 中文短名。 */
private fun typeLabel(type: String): String = when (type) {
    "single" -> "单选"
    "multiple" -> "多选"    "judge" -> "判断"
    "blank" -> "填空"
    "short" -> "简答"
    "calc" -> "计算"
    else -> "其他"
}

@Composable
private fun ConclusionCard(state: AppState, today: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = XxtDimens.shapeLg,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        /**
         * 图3（2026-11-05 Kimi 方案）：欢迎卡右侧放萝莉头像，
         * 「主页给足存在感，但避开卡片列表区」。
         * 文字占 weight(1f)，图固定右侧。
         */
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(XxtDimens.spaceMd)) {
            if (state.homeworks.isEmpty()) {
                Text(
                    "还没有作业数据",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                if (!state.hideHints) {
                    Spacer(Modifier.height(XxtDimens.spaceXs))
                    Text(
                        "点下面「拉取作业列表」，App 会在后台打开学习通作业页并把结果解析回来。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.xxt.containerMuted,
                    )
                }
            } else {
                // 数字与标题基线对齐（Kimi 评审第 4 条）
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        "还有",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                    Spacer(Modifier.width(XxtDimens.spaceSm))
                    Text(
                        state.todoCount.toString(),
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.xxt.brandDeep,
                    )
                    Spacer(Modifier.width(XxtDimens.spaceSm))
                    Text(
                        "个作业没交",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
                Spacer(Modifier.height(XxtDimens.spaceXs))
                val nearest = formatLeft(state.nearestLeftMinutes)
                val extra = if (nearest == null) "" else " · 最近截止 $nearest"
                val urgent = if (state.urgentCount > 0) " · 24h 内 ${state.urgentCount} 项" else ""
                Text(
                    "$today$extra$urgent",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.xxt.containerMuted,
                )
            }
            }
            // 欢迎卡右侧的萝莉头像（今天也要加油）
            LoliImage(
                drawable = R.drawable.loli_3,
                size = 60.dp,
                shape = LoliCircle,
                contentDescription = "今天也要加油",
                modifier = Modifier.padding(end = XxtDimens.spaceMd),
            )
        }
    }
}

@Composable
private fun HomeworkRow(
    hw: HomeworkItem,
    queueChecked: Boolean,
    queueEnabled: Boolean,
    onToggleQueue: () -> Unit,
    onOpenHomework: (WorkRef) -> Unit,
    /**
     * 点「看题型」时调（2026-11-05 加）。
     *
     * 用户反馈：「点看题型也不跳转页面」——原来只调 `onOpenHomework`，
     * 那只在隐藏 WebView 里加载，界面没变化。现在额外切到题型检测页。
     */
    onSeeTriage: (WorkRef) -> Unit,
) {
    /**
     * 状态徽标的配色（2026-11-05 按 Kimi 评审改）。
     *
     * Kimi 原话：「『未提交』（主状态）改 Filled：containerColor #E8547C + 白字，
     * 让可操作状态最重；本页没有成功语义，绿色不该出现」。
     *
     * 三层语义重新拉开：
     *  - **未提交**（最该行动）→ 填充主色 + 白字，视觉最重
     *  - **紧急**（时间压力）→ 红系，独立于粉色之外（只有这里用红是对的）
     *  - **待重做**（可行动）→ 主色容器（中等强度）
     *  - **已交/待批阅**（中性）→ 浅粉（最弱，不抢眼）
     */
    val (bg, fg, border) = when {
        hw.isUrgent -> Triple(
            MaterialTheme.xxt.urgentBg, MaterialTheme.xxt.urgentFg, MaterialTheme.xxt.urgentFg,
        )
        // 「未提交」= 最该行动的状态 → 填充主色 + 白字（Kimi 第 2 条）
        hw.statusKind == "todo" -> Triple(
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.onPrimary,
            MaterialTheme.colorScheme.primary,
        )
        /**
         * 「待重做」用**主粉容器**（不是灰）—— 它是**可以行动**的信号，不该长得像"已完成"。
         */
        hw.isRedo -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
            MaterialTheme.colorScheme.primary,
        )
        // 「待批阅」= 已交、等老师 → 最弱的中性档（浅粉，不用绿）
        hw.statusKind == "pending" -> Triple(
            Color(0xFFFCE0E8), Color(0xFFAD1457), Color(0xFFF0D5DE),
        )
        else -> Triple(
            Color(0xFFF5F0F2), Color(0xFF7A6B72), Color(0xFFE8DDE2),
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = XxtDimens.shapeLg,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Row(Modifier.fillMaxWidth()) {
            // 紧急项左侧红色竖条（紧急语义的唯一强提示之一）
            if (hw.isUrgent) {
                Box(
                    Modifier
                        .width(XxtDimens.urgentBar)
                        .fillMaxHeight()
                        .background(MaterialTheme.xxt.urgentBar),
                )
            }
            Column(
                Modifier
                    .weight(1f)
                    .border(
                        width = XxtDimens.hairline,
                        color = MaterialTheme.xxt.outlinePink,
                        shape = XxtDimens.shapeLg,
                    )
                    .padding(XxtDimens.spaceMd),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // 批量勾选圈
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(
                                if (queueChecked) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.xxt.inputFill
                                },
                            )
                            .border(
                                XxtDimens.hairline,
                                if (queueChecked) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.xxt.outlinePink
                                },
                                CircleShape,
                            )
                            .clickable(enabled = queueEnabled, onClick = onToggleQueue),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (queueChecked) {
                            Text(
                                "✓",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        }
                    }
                    Spacer(Modifier.width(XxtDimens.spaceSm))
                    Text(
                        hw.title,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(XxtDimens.spaceSm))
                    /**
                     * 「交完能否修改」徽标（2026-11-04）。
                     *
                     * 用户需求：「这个可不可以修改答案能不能也显示到每个作业上面，到时候我能知道
                     * 要不要让ai全权负责，他写得不好就算我交了也有挽回的余地」。
                     */
                    ModifiablePill(hw.modifiable, hw.redoLeft, hw.score)
                    Spacer(Modifier.width(XxtDimens.spaceSm))
                    StatusPill(hw.status.ifBlank { "未知" }, bg, fg, border)
                }
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    /**
                     * **剩余时间显示**（2026-11-05 按 Kimi 评审改）。
                     *
                     * Kimi 原话：「时间格式同页两套标准：统计卡『5天21小时』、
                     * 卡片『剩余326小时22分钟』，326 小时还需心算换算成 13 天 ->
                     * ≥48h 显示『X天X小时』、<24h 的条目文字改主色 + Bold 制造紧迫感」。
                     *
                     * 原来直接显示 `hw.left`（页面原文"剩余325小时8分钟"，人脑要除法）；
                     * 现在用 `formatLeft` 统一成"13天13小时"，一眼就能判断急不急。
                     * 兜底：解析不出分钟数时仍显示原文（至少有信息）。
                     */
                    val leftText = formatLeft(hw.leftMinutes)
                        ?: hw.left.ifBlank { "无截止时间" }
                    val isVeryUrgent = hw.leftMinutes in 1..(24 * 60)
                    Text(
                        leftText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (isVeryUrgent) FontWeight.Bold else FontWeight.Normal,
                        color = if (hw.isUrgent) {
                            MaterialTheme.xxt.urgentFg
                        } else if (isVeryUrgent) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.xxt.textSecondary
                        },
                        modifier = Modifier.weight(1f),
                    )
                    if (hw.ref != null) {
                        Text(
                            when {
                                hw.isRedo -> "重做 ›"
                                /** 低分行显示上次成绩（2026-11-14 加）。 */
                                hw.score != null -> "上次 ${hw.score!!.toInt()} 分 ›"
                                else -> "看题型 ›"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(XxtDimens.shapeSm)
                                .clickable { onSeeTriage(hw.ref) }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    } else {
                        Text(
                            "不可用",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.xxt.textSecondary,
                        )
                    }
                }
                /**
                 * 「待重做」的说明行（2026-11-04 加）。
                 *
                 * 老师把作业打回时会写「打回理由」（实测：「简答题没写」），
                 * 这句话对用户最有用 —— 不然他不知道上次为什么被打回。
                 */
                if (hw.isRedo) {
                    Spacer(Modifier.height(XxtDimens.spaceXs))
                    Text(
                        "老师已打回，可以重新作答（上次成绩和打回理由在作业详情里）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusPill(text: String, bg: Color, fg: Color, border: Color) {
    Box(
        modifier = Modifier
            .clip(XxtDimens.shapeSm)
            .background(bg)
            .border(XxtDimens.hairline, border, XxtDimens.shapeSm)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = fg)
    }
}

/**
 * 「交完能否修改」徽标（2026-11-04，2026-11-05 改配色）。
 *
 * ## 为什么把绿色换掉（Kimi 评审第 2 条）
 *
 * Kimi 原话：「『交后可改』绿色描边徽标与主色 #E8547C 直接撞色，
 * 且在每张卡片上重复出现，是对粉色系气质破坏面最大的一处」。
 *
 * 说得对 —— 而且**这一页根本没有"成功"语义**：
 *  - 「交后可改」只是个中性信息（交完之后能不能改），不是"做成功了"
 *  - 未交作业的页面上出现一片绿色，反而让人以为"这些已经完成了"
 *
 * 现在全部收敛到主色 tonal 色板（粉色系内部做明暗区分）：
 *  - 「交后可改」→ 浅粉描边 + 深粉字（中性、不抢眼）
 *  - 「未提交」→ 填充主色 + 白字（这才是本页最该被看见的状态）
 */
@Composable
private fun ModifiablePill(level: String?, redoLeft: Int?, score: Double?) {
    /**
     * ⚠️ **满分不显示「可重做 N 次」**（2026-11-15 加）。
     *
     * 用户反馈：「满分且没打回也让我重做？」
     * 截图：《平时考核2》**上次 100 分**却挂着「可重做 4 次」徽标。
     *
     * 学习通给所有已交作业都挂「重做」按钮（`redoTimes` 是个纯技术值），
     * 但**满分作业显示「可重做」是在误导用户去做无用功**（甚至可能覆盖掉满分）。
     *
     * 现在：`score >= 90` 时不显示重做徽标（显示「已完成」即可，由别的 pill 负责）。
     */
    val perfect = score != null && score >= 90.0
    when (level) {
        "edit" -> StatusPill(
            "可改",
            Color(0xFFFCE0E8),
            Color(0xFFAD1457),
            Color(0xFFF0D5DE),
        )

        "redo" -> if (!perfect) {
            StatusPill(
                if (redoLeft != null && redoLeft > 0) "可重做 $redoLeft 次" else "重做次数已用完",
                MaterialTheme.xxt.pendingBg,
                MaterialTheme.xxt.pendingFg,
                MaterialTheme.xxt.pendingBorder,
            )
        }

        "lock" -> StatusPill(
            "已锁定",
            MaterialTheme.xxt.expiredBg,
            MaterialTheme.xxt.expiredFg,
            MaterialTheme.xxt.expiredFg,
        )

        // 「还没交」也要显示：交完之后能不能改，同样是决策依据
        // ⚠️ 改成浅粉描边（不用绿），和「可改」同一族，只是更淡
        "open" -> StatusPill(
            "交后可改",
            Color(0xFFFCE0E8),
            Color(0xFFAD1457),
            Color(0xFFF0D5DE),
        )

        else -> Unit
    }
}

/** 分钟数 → 「6天1小时」这种粒度；<=0 返回 null。 */
private fun formatLeft(minutes: Int): String? {
    if (minutes <= 0) return null
    val d = minutes / (24 * 60)
    val h = (minutes % (24 * 60)) / 60
    val m = minutes % 60
    return when {
        d > 0 && h > 0 -> "${d}天${h}小时"
        d > 0 -> "${d}天"
        h > 0 && m > 0 -> "${h}小时${m}分钟"
        h > 0 -> "${h}小时"
        else -> "${m}分钟"
    }
}