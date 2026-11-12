package top.xxtauto.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.xxtauto.app.R
import top.xxtauto.app.shuake.ShuakeChapter
import top.xxtauto.app.shuake.ShuakeCourse
import top.xxtauto.app.shuake.ShuakeMode
import top.xxtauto.app.shuake.ShuakeState
import top.xxtauto.app.shuake.ShuakeTask
import top.xxtauto.app.ui.theme.XxtDimens
import top.xxtauto.app.ui.theme.xxt

/**
 * 视图：刷课面板（M4.5）。
 *
 * 流程：选课程 → 选章节 → （人工过章节验证码）→ 刷课。
 *
 * ⚠️ 铁律 5：这里**不做任何进度伪造**，只做"设倍速 + 保持播放 + 点下一节"。
 */
@Composable
fun ShuakeScreen(
    state: ShuakeState,
    onLoadCourses: () -> Unit,
    onSelectCourse: (ShuakeCourse) -> Unit,
    onSelectChapter: (ShuakeChapter) -> Unit,
    onFetchCaptcha: () -> Unit,
    onLoadTasks: (verifyCode: String) -> Unit,
    onSetSpeed: (Int) -> Unit,
    onPlay: () -> Unit,
    onNext: () -> Unit,
    onToggleAuto: (Boolean) -> Unit,
    /** 打开网页让用户自己点课程（抓 enc 用）。 */
    onOpenWebToLearn: () -> Unit,
    /** **返回章节列表**（2026-11-07 加，问题④）。 */
    onBackToChapters: () -> Unit = {},
) {
    Column(Modifier.fillMaxSize()) {
        /**
         * ── **顶部返回栏**（2026-11-07 加，问题④）────────────────
         *
         * 用户反馈：「点课进不去，然后没有返回按钮返回到每一科那个界面很不方便，
         * 想刷其他课还要大退重进」。
         *
         * 现在：只要不在课程列表层（即 `selectedCourse != null`），
         * 顶部就挂一条「‹ 返回课程列表」，点一下清掉当前选择、回到列表。
         * 不用大退 App。
         */
        if (state.selectedCourse != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onBackToChapters) {
                    Text(
                        "‹ 返回课程列表",
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    state.selectedCourse?.title ?: "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.xxt.textSecondary,
                    maxLines = 1,
                )
            }
        }

        // ── 顶部状态（标题已在 TopAppBar 显示，这里不重复）──────
        Column(Modifier.padding(XxtDimens.spaceMd)) {
            Text(
                state.statusText.ifBlank { "只做页面级操作：设倍速、保持播放。不伪造学习通进度。" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.xxt.textSecondary,
            )
        }

        /**
         * ── **课程预检进度条**（2026-11-07 加，问题①）────────────
         *
         * 拉完课程列表后后台逐门判断有没有章节，空课直接踢掉。
         * 这里给出进度，避免用户以为卡住。
         */
        if (state.probeBusy) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = XxtDimens.spaceMd),
            ) {
                LinearProgressIndicator(
                    progress = {
                        if (state.probeTotal > 0) {
                            state.probeDone.toFloat() / state.probeTotal
                        } else 0f
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(XxtDimens.shapeSm),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = Color(0xFFFFE4EC),
                )
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Text(
                    "正在预检课程（${state.probeDone}/${state.probeTotal}" +
                        "）· 空课会自动隐藏 · ${state.probeCurrentTitle}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.xxt.textSecondary,
                )
            }
        }

        when {
            state.courses.isEmpty() -> {
                /**
                 * **空课程状态的垂直空间重排**（2026-11-05 按 Kimi 评审改）。
                 *
                 * Kimi 原话：「内容全部挤在上半屏，按钮下方近 40% 屏幕纯空白，
                 * 页面重心明显上浮 -> 用 Column + Spacer(weight(1f)) 重新分配：
                 * 说明文字贴 Tab 下，插画落在屏幕视觉中心（约 45% 高度处），按钮沉底」。
                 *
                 * 原来：说明 → 插画 → 按钮，全是固定高度堆在顶部，下面一大片空。
                 * 现在：上下各一个 weight(1f)，把插画顶到视觉中心；
                 *      按钮加 navigationBarsPadding 沉到底部，不再"悬在空中"。
                 */
                if (state.loadBusy) {
                    // 拉取中：不显示插画，直接给进度（省空间、也避免分散注意）
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = XxtDimens.spaceMd),
                    ) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(XxtDimens.shapeSm),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = Color(0xFFFFE4EC),
                        )
                        Spacer(Modifier.height(XxtDimens.spaceXs))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                state.loadStep.ifBlank { "正在拉取…" },
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.xxt.brandDeep,
                                modifier = Modifier.weight(1f),
                            )
                            if (state.loadSeconds > 0) {
                                Text(
                                    "已等待 ${state.loadSeconds}s",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.xxt.textSecondary,
                                )
                            }
                        }
                        if (state.loadedCount > 0) {
                            Text(
                                "已解析 ${state.loadedCount} 门课…",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.xxt.textSecondary,
                            )
                        }
                    }
                    Spacer(Modifier.height(XxtDimens.spaceMd))
                } else {
                    /**
                     * 插画上方的弹性空间 —— 把插画推到视觉中心（约 45% 高度）。
                     */
                    Spacer(Modifier.weight(1f))
                    LoliImage(
                        drawable = R.drawable.loli_5,
                        size = 200.dp,
                        contentDescription = "还没有课程",
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    )
                    /**
                     * 插画与按钮之间也留弹性 —— 按钮才能"沉底"而不是贴图。
                     */
                    Spacer(Modifier.weight(1.2f))
                    Button(
                        onClick = onLoadCourses,
                        shape = XxtDimens.pill,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = XxtDimens.spaceMd)
                            .height(52.dp),
                    ) { Text("拉取我的课程") }
                    /**
                     * **「打开网页自己点」入口**（2026-11-06 新增）。
                     *
                     * ## 为什么需要这个按钮
                     *
                     * 学习通章节页要的 `enc` 是**一次性会话令牌**，
                     * 只在真人点击课程时由服务端生成 —— 自己拼、猜、
                     * 从别的页面取，一律返回「参数验证不通过」。
                     *
                     * 所以给用户一个入口：在 App 内把网页显示出来，
                     * 自己点一次课程，App 从那次跳转的 URL 里把 `enc` 抓下来，
                     * 学会之后同一门课就能自动进。
                     *
                     * 次要按钮样式（outlined），不抢主按钮的视觉焦点。
                     */
                    OutlinedButton(
                        onClick = onOpenWebToLearn,
                        shape = XxtDimens.pill,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = XxtDimens.spaceMd)
                            .padding(top = XxtDimens.spaceSm)
                            .navigationBarsPadding()
                            .padding(bottom = XxtDimens.spaceLg)
                            .height(48.dp),
                    ) {
                        Text(
                            /**
                             * ⚠️ **2026-11-07 改文案**：不再是"去网页里登一次"。
                             *
                             * 用户反馈：「拉不下来课在网页再登一次说白了就是登录呗，
                             * 直接用我们这个 app 的登陆页不行了吗」——说得对。
                             * 现在按下去是「补种课程域 cookie → 不行就走 App 登录页」，
                             * 不再跳学习通网页。
                             *
                             * ⚠️ 文字必须短：这个按钮 48dp 高、单行。
                             * 之前写「课程拉不下来？点这里重新登录（不用跳网页）」
                             * 换行成了两行被裁掉（真机截图确认）。
                             */
                            "课程拉不下来？重新登录",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }

            state.chapters.isEmpty() -> {
                /**
                 * **课程列表**（2026-11-05 改）。
                 *
                 * 用户反馈：「零个章节给我列出来了」。
                 *
                 * 说明：学习通的课程列表里有**没有章节的课**（如"学生通知"这类），
                 * 点进去拉不到章节，用户会以为是 App 坏了。
                 *
                 * 处理：
                 *  - 顶部明确说明"共 N 门课"，并提示有的课可能没章节
                 *  - 如果**已经点过某门课但拉到 0 章节**，在那门课上给出红色提示
                 */
                /**
                 * **只有"真的点过这门课、且拉取已结束、结果仍 0 章节"才算失败**
                 * （2026-11-07 修「每门课都挂小红字」）。
                 *
                 * 原来的判定只有 `chapters.isEmpty()` —— 但课程列表阶段
                 * `chapters` **本来就是空的**（还没选课），于是**每一门课**
                 * 都被标成「没拉到章节（可能是通知类课程）」。
                 *
                 * 用户截图确认：刚拉完 24 门课，一门都没点，全部挂红字。
                 *
                 * 现在加 `!chapterFetchStarted` 条件：拉取流程未开始/刚结束前不判失败。
                 */
                val failedCourse = state.selectedCourse?.takeIf {
                    it.courseId.isNotEmpty() &&
                        state.chapters.isEmpty() &&
                        !state.chapterFetchStarted
                }
                /**
                 * ⚠️ **不要重复拼状态文案**（2026-11-05 修）。
                 *
                 * `statusText` 本身已经是「共 53 门课，选一门开始」（由 onShuakeCourses 设置），
                 * 原来又在前面拼了一次「共 53 门课，选一门」，结果界面显示成
                 * 「共 53 门课，选一门 · 共 53 门课，选一门开始」（用户截图确认重复）。
                 *
                 * 现在：有 statusText 就直接用，没有才自己拼一句兜底。
                 */
                Text(
                    state.statusText.ifBlank { "共 ${state.courses.size} 门课，选一门" },
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = XxtDimens.spaceMd),
                )
                failedCourse?.let { fc ->
                    Spacer(Modifier.height(XxtDimens.spaceXs))
                    Text(
                        ("《${fc.title}》没拉到章节 —— 这类课（通知/公告）通常没有可刷内容，换一门试试。"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.xxt.urgentFg,
                        modifier = Modifier.padding(horizontal = XxtDimens.spaceMd),
                    )
                }
                Spacer(Modifier.height(XxtDimens.spaceSm))
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = XxtDimens.spaceMd,
                    ),
                    verticalArrangement = Arrangement.spacedBy(XxtDimens.spaceSm),
                ) {
                    /**
                     * ⚠️ **key 必须用"下标 + courseId"，不能用裸 courseId**（2026-11-07 修闪退）。
                     *
                     * ## 崩溃现场
                     *
                     * ```
                     * java.lang.IllegalArgumentException: Key "256702961" was already used.
                     *   If you are using LazyColumn/Row please make sure you provide
                     *   a unique key for each item.
                     *     at androidx.compose.foundation.lazy.LazyListMeasureKt.measureLazyList
                     * ```
                     *
                     * ## 根因
                     *
                     * 学习通"我的课程"接口返回的**同一门课可以出现多次**
                     * （不同班级 / 不同学期 / 课程组重复 enroll），`courseId` 就重复了。
                     * LazyColumn 要求 key 全局唯一，重复直接**抛异常崩 App**。
                     *
                     * ## 修法
                     *
                     * key 拼上 `index`：`"${index}_${c.courseId}"`。
                     * 用下标做前缀是因为它天然唯一，且列表顺序变化时 Compose
                     * 仍能按新位置正确复用/移动条目。
                     */
                    /**
                     * **按学期分组**（2026-11-12 加）。
                     *
                     * 课程卡片里带 `20XX-20XX-?` 学期文本（ShuakeCourse.term），
                     * 按出现顺序分组渲染；无学期标签的归「其他学期」放最后。
                     * key 保留 "下标 + courseId" 规则，前面再拼学期避免跨组撞 key。
                     * （LazyListScope 不是 Composable 上下文，不能 remember ——
                     *   24 门课的分组开销可忽略，直接算。）
                     */
                    val termGroups = run {
                        val ordered = LinkedHashMap<String, MutableList<ShuakeCourse>>()
                        val noTerm = mutableListOf<ShuakeCourse>()
                        for (c in state.courses) {
                            val t = c.term.trim()
                            if (t.isEmpty()) noTerm.add(c)
                            else ordered.getOrPut(t) { mutableListOf() }.add(c)
                        }
                        buildList {
                            ordered.forEach { (term, list) -> add(term to list) }
                            if (noTerm.isNotEmpty()) add("其他学期" to noTerm)
                        }
                    }
                    termGroups.forEach { (term, list) ->
                        item(key = "termheader_$term") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(top = 4.dp),
                            ) {
                                Text(
                                    "$term · ${list.size} 门",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(Modifier.width(8.dp))
                                HorizontalDivider(
                                    thickness = 1.dp,
                                    color = MaterialTheme.xxt.outlinePink,
                                )
                            }
                        }
                        itemsIndexed(
                            list,
                            key = { index, c -> "${term}_$index-${c.courseId}" },
                        ) { _, c ->
                            CourseRow(
                                c = c,
                                isFailed = failedCourse?.courseId == c.courseId,
                            ) { onSelectCourse(c) }
                        }
                    }
                }
            }

            state.tasks.isEmpty() -> {
                // 章节列表 + 验证码
                Text(
                    "选一个章节",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = XxtDimens.spaceMd),
                )
                /**
                 * **当前走哪条路提示**（2026-11-10 加）。
                 *
                 * 用户要求「检测到风控不严的时候走没验证码的，严的话再换路」——
                 * 既然会自动切，就得让人**看得见**当前在哪条路上，
                 * 否则出了问题完全不知道发生了什么。
                 */
                Spacer(Modifier.height(2.dp))
                Text(
                    when (state.shuakeMode) {
                        ShuakeMode.NATIVE ->
                            "路线：原生注入（不需要验证码）" +
                                if (state.nativeFailCount > 0) " · 已失败 ${state.nativeFailCount} 次" else ""
                        ShuakeMode.NAVIGATE -> {
                            val waitMin = ((state.nativeRetryAfter - System.currentTimeMillis()) / 60000L)
                                .coerceAtLeast(0L)
                            "路线：普通导航（会弹验证码）" +
                                if (waitMin > 0) " · ${waitMin} 分钟后自动重试原生路线" else " · 即将重试原生路线"
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.xxt.textSecondary,
                    modifier = Modifier.padding(horizontal = XxtDimens.spaceMd),
                )
                Spacer(Modifier.height(XxtDimens.spaceXs))
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = XxtDimens.spaceMd,
                    ),
                    verticalArrangement = Arrangement.spacedBy(XxtDimens.spaceXs),
                ) {
                    /**
                     * ⚠️ 同上：章节也可能同 id（多课程复用同一 chapterId），用下标兜底。
                     */
                    itemsIndexed(
                        state.chapters,
                        key = { index, ch -> "$index-${ch.chapterId}" },
                    ) { _, ch ->
                        ChapterRow(ch, state.selectedChapter?.chapterId == ch.chapterId) {
                            onSelectChapter(ch)
                            onFetchCaptcha()
                        }
                    }
                }
                /**
                 * **章节验证码区 —— 只在网页真弹验证码时才显示**（2026-11-09 改）。
                 *
                 * ## 用户反馈
                 *
                 * 「这个验证码它网页没弹就被让我输入了，弹了你再在手机发消息提醒
                 *   然后 app 中弹窗啥的」
                 *
                 * ## 原来的问题
                 *
                 * 这块 UI 原来**无条件常驻** —— 用户刚进章节列表、网页根本没弹验证码，
                 * 就被要求输码，非常困惑。
                 *
                 * ## 现在
                 *
                 * 只有 `captchaPromptVisible`（**真收到验证码图**时才置位）为 true
                 * 才显示；并且收到时会弹对话框提醒（见本文件底部的 `CaptchaAlert`）。
                 */
                /**
                 * ⚠️ **弹窗打开时不再显示页面输入区**（2026-11-10 修「重复冗余」）。
                 *
                 * 用户原话：「点完弹窗之后还有图中那部分，看着很重复，很冗余」。
                 * 弹窗里已有大图 + 输入框 + 提交按钮，页面这份是多余的。
                 */
                if (state.captchaPromptVisible && !state.captchaDialogShowing) {
                    CaptchaInputArea(
                        state = state,
                        onFetchCaptcha = onFetchCaptcha,
                        onLoadTasks = onLoadTasks,
                    )
                }
            }

            else -> {
                // 刷课中
                SpeedPanel(state, onSetSpeed, onPlay, onNext, onToggleAuto)
                Spacer(Modifier.height(XxtDimens.spaceSm))
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = XxtDimens.spaceMd,
                    ),
                    verticalArrangement = Arrangement.spacedBy(XxtDimens.spaceXs),
                ) {
                    /**
                     * **只列能刷的任务**（2026-11-05 修）。
                     *
                     * 用户反馈：「没有视频刷课任务的怎么也被拉下来了」。
                     *
                     * 原因：原来 `items(state.tasks)` 把章节树里的**所有**任务都列出来 ——
                     * 包括作业题（Work）和已完成项。用户看到一堆"不能刷"的东西很困惑。
                     *
                     * 现在分两段：
                     *  1. 上面：**能自动刷且未完成**的（视频/音频/文档）—— 这才是用户要的
                     *  2. 下面：其余项折叠成一行「另有 N 项不能自动刷」+ 展开查看
                     */
                    val autoableTasks = state.tasks.filter { it.autoable && !it.finished }
                    val otherTasks = state.tasks.filter { !it.autoable || it.finished }

                    if (autoableTasks.isEmpty() && otherTasks.isNotEmpty()) {
                        item {
                            Text(
                                "这个章节没有能自动刷的任务（只有作业题/已完成项）。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.xxt.textSecondary,
                                modifier = Modifier.padding(vertical = XxtDimens.spaceSm),
                            )
                        }
                    }

                    itemsIndexed(
                        autoableTasks,
                        key = { index, t -> "$index-${t.jobId}" },
                    ) { _, t -> TaskRow(t) }

                    if (otherTasks.isNotEmpty()) {
                        item {
                            var showOthers by remember { mutableStateOf(false) }
                            Column {
                                Text(
                                    if (showOthers) {
                                        "收起 ‹"
                                    } else {
                                        "另有 ${otherTasks.size} 项不能自动刷（作业题/已完成）展开 ›"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.xxt.textSecondary,
                                    modifier = Modifier
                                        .clip(XxtDimens.shapeSm)
                                        .clickable { showOthers = !showOthers }
                                        .padding(vertical = 6.dp),
                                )
                                if (showOthers) {
                                    otherTasks.forEach { t -> TaskRow(t) }
                                }
                            }
                        }
                    }
                }
            }
        }

        /**
         * ── **课程内控制台**（2026-11-07 加，问题⑤）──────────────
         *
         * 用户反馈：「我想进入课程后最好有个控制台，可以调倍速啥的」。
         *
         * ## 为什么要单独做
         *
         * 原来的 `SpeedPanel` 只在 `state.tasks.isNotEmpty()` 时才显示 ——
         * 而用户刚进章节学习页、任务卡还没拉回来时，什么都调不了。
         *
         * ## 现在
         *
         * 只要「正在学习页」（`inStudyPage`）或「已选了章节」，底部就常驻一个控制台：
         *  - 倍速 1/2/4/8/16
         *  - 播放/继续
         *  - 下一节
         *  - 自动刷课开关
         *  - 实时进度 + 当前倍速 + 有没有检测到 video
         *
         * ⚠️ 铁律 5 不变：只做页面级操作，不伪造进度上报。
         */
        /**
         * ⚠️ **只在没有拉到任务时才显示控制台**（2026-11-07 修「倍速面板重复两次」）。
         *
         * 有任务时，上面 `state.tasks.isNotEmpty()` 那个分支已经渲染了完整
         * `SpeedPanel`（倍速 + 进度 + 自动刷课 + 继续播放/下一节）。
         *
         * 我加的控制台如果无条件显示，用户就会看到**上下两套一模一样的倍速按钮**
         * （真机截图确认：1x/2x/4x/8x/16x 出现两次）—— 是明显的视觉 bug。
         *
         * 所以控制台只在「已进章节但任务还没拉回来」时兜底显示，
         * 那个窗口期原本什么都调不了。
         */
        if ((state.inStudyPage || state.selectedChapter != null) && state.tasks.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 8.dp,
            ) {
                Column(Modifier.padding(vertical = XxtDimens.spaceSm)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = XxtDimens.spaceMd),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "控制台",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        if (state.videoCount > 0) {
                            Text(
                                "检测到 ${state.videoCount} 个视频" +
                                    if (state.playing) " · 播放中" else " · 已暂停",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.xxt.textSecondary,
                            )
                        } else {
                            /**
                             * ⚠️ **不要一律说「无视频」**（2026-11-10 修误导）。
                             *
                             * 用户截图：控制台显示「无视频（文档/无任务）」，
                             * 但他刷的明明是视频课 —— 困惑"为什么说没视频"。
                             *
                             * 真因：现在走「普通导航」路线，页面停在**反爬验证码页**，
                             * 播放器根本没渲染出来，所以 `videoCount=0`。
                             * 这**不代表**这门课没有视频。
                             *
                             * 现在按实际情况给文案，避免误导。
                             */
                            Text(
                                when {
                                    state.tasks.isEmpty() && state.chapterCaptchaBytes == null ->
                                        "还没进入播放页（等验证码/任务加载）"
                                    state.tasks.isEmpty() ->
                                        "验证码没通过，播放器未渲染 —— 这不一定代表没视频"
                                    else ->
                                        "本节的 ${state.tasks.size} 个任务里没有视频（可能是文档/PPT）"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.xxt.textSecondary,
                            )
                        }
                    }
                    Spacer(Modifier.height(XxtDimens.spaceXs))
                    SpeedPanel(
                        state = state,
                        onSetSpeed = onSetSpeed,
                        onPlay = onPlay,
                        onNext = onNext,
                        onToggleAuto = onToggleAuto,
                    )
                    if (state.consoleLastAction != null) {
                        Spacer(Modifier.height(XxtDimens.spaceXs))
                        Text(
                            state.consoleLastAction!!,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.xxt.textSecondary,
                            modifier = Modifier.padding(horizontal = XxtDimens.spaceMd),
                        )
                    }
                }
            }
        }

    /**
     * **验证码弹窗提醒**（2026-11-09 加）。
     *
     * 用户要求：「弹了你再在手机发消息提醒然后 app 中弹窗啥的」。
     *
     * ## 触发
     *
     * `state.captchaAlertSeq` 每次**收到新验证码图**就自增；
     * 这里用 `LaunchedEffect(seq)` 感知变化并弹出对话框。
     *
     * 用自增序号而不是布尔值，是为了**连续两次验证码也能各弹一次**
     * （布尔值第二次会被去重）。
     *
     * ## 内容
     *
     * 对话框里直接**显示验证码图**，用户不用切页就能看图输码 ——
     * 这才是"提醒"的意义；否则弹个框还得自己去找图。
     */
    /**
     * ⚠️ **用 remember(seq) 记住"这次弹过了"**（2026-11-09 修「弹窗不出现」）。
     *
     * 原来写 `LaunchedEffect(seq) { showCaptchaDialog = true }`，
     * 实测**弹窗没出现** —— LaunchedEffect 与 remember 的重组时序不稳定。
     * 现在用 `lastShownSeq` 显式比较序号。
     */
    var lastShownSeq by remember { mutableStateOf(0) }
    var showCaptchaDialog by remember { mutableStateOf(false) }
    if (state.captchaAlertSeq > lastShownSeq) {
        lastShownSeq = state.captchaAlertSeq
        showCaptchaDialog = true
    }
    if (showCaptchaDialog && state.chapterCaptchaBytes != null) {
    android.util.Log.d("XXT", "[captchaDialog] seq=${state.captchaAlertSeq} lastShown=$lastShownSeq show=$showCaptchaDialog bytes=${state.chapterCaptchaBytes?.size ?: -1}")
        val bmp = remember(state.chapterCaptchaBytes) {
            state.chapterCaptchaBytes?.let {
                runCatching {
                    android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size)
                }.getOrNull()?.asImageBitmap()
            }
        }
        AlertDialog(
            onDismissRequest = { showCaptchaDialog = false },
            title = { Text("学习通要验证码") },
            text = {
                Column {
                    Text(
                        "刷课被要求输入验证码，请照着下图输入后提交。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(XxtDimens.spaceSm))
                    if (bmp != null) {
                        Image(
                            bitmap = bmp,
                            contentDescription = "验证码",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(64.dp),
                        )
                    } else {
                        Text(
                            "（验证码图加载中，可到下方“点我获取验证码图”重取）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.xxt.textSecondary,
                        )
                    }
                    Spacer(Modifier.height(XxtDimens.spaceSm))
                    OutlinedTextField(
                        value = state.captchaInput,
                        onValueChange = {
                            state.captchaInput = it.filter { c -> c.isLetterOrDigit() }.take(8)
                        },
                        label = { Text("验证码（注意大小写）") },
                        singleLine = true,
                        shape = XxtDimens.shapeMd,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    showCaptchaDialog = false
                    onLoadTasks(state.captchaInput.trim())
                }) { Text("提交") }
            },
            dismissButton = {
                TextButton(onClick = { showCaptchaDialog = false }) { Text("稍后") }
            },
        )
    }
    }
}

@Composable
private fun CourseRow(c: ShuakeCourse, isFailed: Boolean = false, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(XxtDimens.shapeMd)
            .background(
                if (isFailed) MaterialTheme.xxt.urgentBg else MaterialTheme.colorScheme.surface,
            )
            .border(
                XxtDimens.hairline,
                if (isFailed) MaterialTheme.xxt.urgentFg else MaterialTheme.xxt.outlinePink,
                XxtDimens.shapeMd,
            )
            .clickable(onClick = onClick)
            .padding(XxtDimens.spaceMd),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(c.title, style = MaterialTheme.typography.titleMedium)
            if (isFailed) {
                Text(
                    "没拉到章节（可能是通知类课程）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.xxt.urgentFg,
                )
            }
        }
        Text("›", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun ChapterRow(ch: ShuakeChapter, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(XxtDimens.shapeSm)
            .background(
                if (selected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    Color.Transparent
                },
            )
            .clickable(onClick = onClick)
            .padding(horizontal = XxtDimens.spaceSm, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (ch.index.isNotBlank()) {
            Text(
                ch.index,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.xxt.textSecondary,
                modifier = Modifier.width(34.dp),
            )
        }
        Column(Modifier.weight(1f)) {
            Text(ch.title, style = MaterialTheme.typography.bodyMedium)
            if (ch.unit.isNotBlank()) {
                Text(
                    ch.unit,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.xxt.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun TaskRow(t: ShuakeTask) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(XxtDimens.shapeSm)
            .background(MaterialTheme.colorScheme.surface)
            .border(XxtDimens.hairline, MaterialTheme.xxt.outlinePink, XxtDimens.shapeSm)
            .padding(XxtDimens.spaceSm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(
                    when {
                        t.finished -> MaterialTheme.xxt.doneFg
                        t.autoable -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.xxt.expiredFg
                    },
                ),
        )
        Spacer(Modifier.width(XxtDimens.spaceSm))
        Column(Modifier.weight(1f)) {
            Text(
                t.title.ifBlank { t.typeLabel },
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                buildString {
                    append(t.typeLabel)
                    if (t.duration != null && t.duration > 0) {
                        append(" · ${t.duration / 60}分${t.duration % 60}秒")
                    }
                    if (t.finished) append(" · 已完成")
                    if (!t.autoable && t.reason != null) append(" · ${t.reason}")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.xxt.textSecondary,
            )
        }
    }
}

@Composable
private fun SpeedPanel(
    state: ShuakeState,
    onSetSpeed: (Int) -> Unit,
    onPlay: () -> Unit,
    onNext: () -> Unit,
    onToggleAuto: (Boolean) -> Unit,
) {
    Column(Modifier.padding(horizontal = XxtDimens.spaceMd)) {
        // 倍速 chip
        // ⚠️ 本机媒体层实测 >2x 必缓冲停滞（4x 播放器放弃、8/16x 触发重建后 rate 回 1）。
        //    极速档 = 2x 播放 + 每 3 秒真实 seek 前跳 60s（等效 ~20x，进度记真实位置）。
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(1, 2, 3).forEach { s ->
                FilterChip(
                    selected = state.speed == s,
                    onClick = {
                        state.speed = s
                        onSetSpeed(s)
                    },
                    shape = XxtDimens.pill,
                    label = { Text(if (s == 3) "极速" else "${s}x") },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Color.Transparent,
                        labelColor = MaterialTheme.xxt.tabInactive,
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = state.speed == s,
                        borderColor = MaterialTheme.xxt.outlinePink,
                        selectedBorderColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                )
            }
        }

        Spacer(Modifier.height(XxtDimens.spaceSm))

        // 进度（2026-11-08 加百分比/状态，用户反馈「看不出刷完没有」）
        Row(verticalAlignment = Alignment.CenterVertically) {
            val pct = if (state.duration > 0) {
                (state.currentTime * 100 / state.duration).coerceIn(0, 100)
            } else 0
            Text(
                when {
                    /** 还没进播放页 → 说清楚，别让用户以为课程没视频。 */
                    state.duration <= 0 && state.tasks.isEmpty() -> "还没进入播放页"
                    state.duration <= 0 -> "本节没有视频播放器（文档类）"
                    pct >= 99 -> "已刷完 ${state.currentTime / 60}:${(state.currentTime % 60).toString().padStart(2, '0')} / ${state.duration / 60}:${(state.duration % 60).toString().padStart(2, '0')}（${pct}%）"
                    state.playing -> "播放中 ${state.currentTime / 60}:${(state.currentTime % 60).toString().padStart(2, '0')} / ${state.duration / 60}:${(state.duration % 60).toString().padStart(2, '0')}（${pct}%）"
                    else -> "已暂停 ${state.currentTime / 60}:${(state.currentTime % 60).toString().padStart(2, '0')} / ${state.duration / 60}:${(state.duration % 60).toString().padStart(2, '0')}（${pct}%）"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.xxt.textSecondary,
                modifier = Modifier.weight(1f),
            )
            Text(
                // 2026-11-12：实测有效倍速优先（"多少倍速就是多少"）——
                // 极速档显示"极速·实测 9.2x"，普通档显示"实测 2.0x"；没测到再回落标称值
                when {
                    state.speed == 3 && state.effRate >= 0.1 -> "极速·实测 %.1fx".format(state.effRate)
                    state.speed == 3 -> "极速"
                    state.effRate >= 0.1 -> "实测 %.1fx".format(state.effRate)
                    else -> "${state.currentRate}x"
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.height(XxtDimens.spaceXs))
        LinearProgressIndicator(
            progress = { state.progressPercent / 100f },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(50)),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.xxt.inputFill,
        )

        Spacer(Modifier.height(XxtDimens.spaceSm))

        /**
         * 自动刷课开关（2026-11-04 加）。
         *
         * 开了之后注入脚本每 3 秒跑一轮：保持播放 → **播完自动点下一节** → 文档自动下滚。
         * 这是《开发文档》§22.4 待办第 1、9 条（真视频页闭环）。
         */
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = XxtDimens.shapeMd,
            colors = CardDefaults.cardColors(
                containerColor = if (state.autoRunning) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.xxt.inputFill
                },
            ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = XxtDimens.spaceMd, vertical = XxtDimens.spaceSm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (state.autoRunning) "自动刷课中" else "自动刷课",
                        style = MaterialTheme.typography.titleSmall,
                        color = if (state.autoRunning) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                    Text(
                        when {
                            state.autoRunning && state.autoAction != null -> state.autoAction!!
                            state.autoRunning -> "每 3 秒检查一次，播完自动进下一节"
                            else -> "打开后自己播放 + 播完自动下一节"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.xxt.textSecondary,
                    )
                    if (state.autoNextCount > 0) {
                        Text(
                            "已自动推进 ${state.autoNextCount} 节",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.xxt.textSecondary,
                        )
                    }
                }
                Switch(
                    checked = state.autoRunning,
                    onCheckedChange = { onToggleAuto(it) },
                )
            }
        }

        Spacer(Modifier.height(XxtDimens.spaceSm))

        /**
         * **按钮收口**（2026-11-08 修「开始学习 / 继续播放 分不清」）。
         *
         * 用户原话：「开始学习和播放这俩按钮太重复了，也不知道哪个是哪个」。
         *
         * 实际分工：
         *  - 「开始学习这一节」= 提交章节验证码、**进入**这一章（只在前置阶段出现）
         *  - 下面这两个 = 进入之后的**播放控制**
         *
         * 现在把名字改成一眼能懂，并在下面加一行说明。
         */
        Row(horizontalArrangement = Arrangement.spacedBy(XxtDimens.spaceSm)) {
            Button(
                onClick = onPlay,
                shape = XxtDimens.pill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.weight(1f),
            ) {
                Text(if (state.playing) "⏸ 暂停视频" else "▶ 播放视频")
            }
            OutlinedButton(
                onClick = onNext,
                shape = XxtDimens.pill,
                modifier = Modifier.weight(1f),
            ) { Text("⏭ 跳下一节") }
        }
        Text(
            "「播放视频」只控制当前这节；「跳下一节」换到下一章。开着自动刷课时，" +
                "播完会自己跳，不用手动点。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.xxt.textSecondary,
            modifier = Modifier.padding(top = XxtDimens.spaceXs),
        )
    }
}
/**
 * **章节验证码输入区**（2026-11-09 抽成独立组件）。
 *
 * ## 为什么抽出来
 *
 * 用户反馈：「这个验证码它网页没弹就被让我输入了」——
 * 原来这块 UI **无条件常驻**在章节列表下方，用户刚点进课程、
 * 网页根本没弹验证码，就被要求输码。
 *
 * ## 现在
 *
 * 只有 state.captchaPromptVisible == true（**真收到验证码图**时置位）
 * 调用方才会渲染本组件；同时收到验证码时会弹对话框提醒
 * （见 CaptchaAlertDialog + LaunchedEffect(captchaAlertSeq)）。
 */
@Composable
private fun CaptchaInputArea(
    state: ShuakeState,
    onFetchCaptcha: () -> Unit,
    onLoadTasks: (String) -> Unit,
) {
    Column(Modifier.padding(XxtDimens.spaceMd)) {
                Text(
                    "章节验证码（学习通要求人工过）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.xxt.textSecondary,
                )
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = state.captchaInput,
                        onValueChange = { state.captchaInput = it.filter { c -> c.isLetterOrDigit() }.take(8) },
                        label = { Text("验证码") },
                        singleLine = true,
                        shape = XxtDimens.shapeMd,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(XxtDimens.spaceSm))
                    /**
                     * **验证码图片框 —— 可点击获取**（2026-11-05 修）。
                     *
                     * 用户反馈：「这里怎么获取验证码」。
                     *
                     * 原因：这个框原来是**纯展示**（只显示图或"点右边获取"文字），
                     * 但右边根本没有按钮 —— 提示和布局对不上，用户当然找不到。
                     *
                     * 现在：**框本身可点击** = 获取/刷新验证码。
                     * 点一下有图、再点换一张，符合大家对验证码的直觉。
                     */
                    Box(
                        modifier = Modifier
                            .size(width = 108.dp, height = 52.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.xxt.inputFill)
                            .border(1.dp, MaterialTheme.xxt.outlinePink, RoundedCornerShape(12.dp))
                            .clickable { onFetchCaptcha() },
                        contentAlignment = Alignment.Center,
                    ) {
                        val bmp = remember(state.chapterCaptchaBytes) {
                            state.chapterCaptchaBytes?.let {
                                runCatching {
                                    android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size)
                                }.getOrNull()?.asImageBitmap()
                            }
                        }
                        if (bmp != null) {
                            Image(
                                bitmap = bmp,
                                contentDescription = "章节验证码（点击换一张）",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(width = 108.dp, height = 52.dp),
                            )
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    "点我获取",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    "验证码图",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.xxt.textSecondary,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(XxtDimens.spaceXs))
                Row(horizontalArrangement = Arrangement.spacedBy(XxtDimens.spaceSm)) {
                    OutlinedButton(
                        onClick = onFetchCaptcha,
                        shape = XxtDimens.pill,
                    ) { Text(if (state.chapterCaptchaBytes != null) "换一张" else "获取验证码") }
                    Button(
                        onClick = { onLoadTasks(state.captchaInput.trim()) },
                        enabled = state.captchaInput.isNotBlank(),
                        shape = XxtDimens.pill,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier.weight(1f),
                    ) { Text("提交验证码 · 进入本节") }
                }

    }
}

