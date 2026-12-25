@file:OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)

package top.xxtauto.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import top.xxtauto.app.shuake.CourseArchiveAction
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
    /** 真正的暂停（2026-12-01）：按"暂停本节"时调用，不是再发一次 play。 */
    onPause: () -> Unit = {},
    onNext: () -> Unit,
    onToggleAuto: (Boolean) -> Unit,
    /** 隐藏说明小字（2026-12-19）：档位解释等帮助文案跟随设置页总开关一起收起。 */
    hideHints: Boolean = false,
    /** 是否已配置模型（2026-12-19）：决定「随课做题」能不能开。 */
    apiKeyConfigured: Boolean = true,
    /** 随课做题开关（FR-09c）。 */
    onToggleDoWork: (Boolean) -> Unit,
    /** 打开网页让用户自己点课程（抓 enc 用）。 */
    onOpenWebToLearn: () -> Unit,
    /** **返回章节列表**（2026-11-07 加，问题④）。 */
    onBackToChapters: () -> Unit = {},
    /**
     * **长按一门课 → 归档/取消归档**（2026-12-01 加，需求二 / 需求三）。
     * 主列表和两个归档区里的课都走这同一个回调。
     */
    onArchiveCourse: (ShuakeCourse, CourseArchiveAction) -> Unit,
    /** 长按提示条被用掉（首次长按触发 / 点「知道了」）。 */
    onDismissLongPressHint: () -> Unit,
) {
    /**
     * **长按动作菜单的目标**（2026-12-01 加）。
     * 存「课 + 当前分区」，菜单据此给不同动作 —— 改回来的路径不依赖用户
     * 记得自己当初标的是什么。
     */
    var sheetTarget by remember { mutableStateOf<CourseSheetTarget?>(null) }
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
        /**
         * ⚠️ **课程列表态不显示这一行**（2026-11-28 修重复）。
         *
         * 课程列表已经有主标题「共 23 门课，选一门开始」（statusText），
         * 这行再渲染一次同一句，真机截图上是上下两行一模一样的字。
         * 只在「已选课 / 已进章节」这些需要进度反馈的状态下保留。
         */
        val showTopStatus = !(state.courses.isNotEmpty() && state.chapters.isEmpty())
        if (showTopStatus) {
            /**
             * **进度锚点**（2026-11-28 加，按 Kimi 评审的「仪表盘」主张）。
             *
             * 原来这里只有一行灰色小字「9 个章节 · 未完成 9」——数值对，但没有形状，
             * 用户得逐行数章节才知道走到哪。现在把同一份数字做成：
             * 左「未完成 X · 已完成 Y」+ 右百分比 + 一条进度轨，
             * 让"还剩多少"在第一眼就能读出来，不增加任何交互成本。
             */
            val scopeDone: Int
            val scopeTotal: Int
            val scopeUnit: String
            when {
                state.tasks.isNotEmpty() -> {
                    scopeTotal = state.tasks.size
                    scopeDone = state.tasks.count { it.finished }
                    scopeUnit = "个任务点"
                }
                state.chapters.isNotEmpty() -> {
                    /**
                     * 优先用服务端页头的「已完成任务点 X/Y」算进度（2026-12-16 加）。
                     *
                     * 章节级 finished 是「整章任务点全过」才亮：刷了视频但章节里还有
                     * 文档任务点时章节不算完成，只按章节数算进度会长期显示 0%。
                     */
                    if (state.pointsTotal > 0) {
                        scopeTotal = state.pointsTotal
                        scopeDone = state.pointsDone
                        scopeUnit = "个任务点"
                    } else {
                        scopeTotal = state.chapters.size
                        scopeDone = state.chapters.count { it.finished }
                        scopeUnit = "个章节"
                    }
                }
                else -> {
                    scopeTotal = 0
                    scopeDone = 0
                    scopeUnit = ""
                }
            }
            if (scopeTotal > 0) {
                /**
                 * statusText 在章节/任务态本来就是同一份计数（「9 个章节 · 未完成 9」），
                 * 锚点已经把它变成图形，这里只保留**别的信息**（如空课提示），避免再说一遍。
                 */
                val extraHint = state.statusText.takeIf {
                    it.isNotBlank() && !it.contains("未完成") && !it.contains("个章节") &&
                        !it.contains("个任务")
                }
                /**
                 * **2026-12-25：平台确认 vs 本地累计分开显示**。
                 *
                 * `pointsDone/pointsTotal` 是 max(本地落盘, 平台) 的合并值（防清零），
                 * 实测「本地 87 / 平台 69」—— 直接把合并值当进度会把本地当成平台已确认。
                 * 现在有平台原值时主数字用平台值，本地合并值只在不同的时候作为副行提示。
                 */
                val srvOn = scopeUnit == "个任务点" && state.pointsSrvTotal > 0
                val shownDone = if (srvOn) state.pointsSrvDone else scopeDone
                val shownTotal = if (srvOn) state.pointsSrvTotal else scopeTotal
                val localExtra = if (srvOn && (state.pointsDone != state.pointsSrvDone || state.pointsTotal != state.pointsSrvTotal)) {
                    "本地累计 ${state.pointsDone} / ${state.pointsTotal}（含未确认，以平台为准）"
                } else null
                ProgressAnchor(
                    unit = scopeUnit,
                    done = shownDone,
                    total = shownTotal,
                    hint = extraHint.orEmpty(),
                    // FR-09c 双进度：有章节测验时第二行显示「测验 a/b 已交」。
                    secondLine = if (state.workTotal > 0) {
                        "测验 ${state.workDone} / ${state.workTotal} 已交"
                    } else null,
                    localLine = localExtra,
                )
            } else {
                Column(Modifier.padding(XxtDimens.spaceMd)) {
                    Text(
                        state.statusText.ifBlank {
                            "只做页面级操作：设倍速、保持播放。不伪造学习通进度。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.xxt.textSecondary,
                    )
                }
            }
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
                        !state.chapterFetchStarted &&
                        /**
                         * **出错时不挂"没内容"红字**（2026-12-16 加）。
                         *
                         * 拉章节超时 / 网络失败时 phase 是「出错」，
                         * 但 `chapters` 也是空的 —— 老判定会同时显示
                         * 「拉《…》的章节超时」和「这类课通常没有可刷内容」，
                         * 两句互相矛盾，用户会以为这门课真的没内容。
                         * 真正的"空课"是解析成功且 `empty=true`，那条路径 phase 是「选章节」。
                         */
                        state.phase != "出错"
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
                /**
                 * ── **三分区**（2026-12-01 加，需求二 / 需求三）─────────────
                 *
                 * 主线：待刷的课（**唯一按学期分组的区域**，是每天要面对的东西）；
                 * 归档区：**全局沉底**，两条并列 —— 不用刷（人工）/ 已刷完（系统判定）。
                 *
                 * 为什么归档区不按学期分：学期是**待刷主线**的组织方式（赶进度按学期），
                 * 已退场/已离场的课用主线分类去组织，语义是错位的。
                 *
                 * ⚠️ 过滤发生在 **UI 层**，不动 `state.courses`：
                 * 冷启动缓存回填的仍是完整列表，归档 id 单独持久化（ListCache），
                 * 改回待刷时不需要从缓存里"复活"任何数据。
                 */
                val pendingCourses = state.courses.filter {
                    top.xxtauto.app.shuake.ShuakeArchive.isPending(
                        it.courseId,
                        state.noBrushCourseIds,
                        state.doneCourseIds,
                    )
                }
                val doneCourses = state.courses.filter { it.courseId in state.doneCourseIds }
                val noBrushCourses = state.courses.filter { it.courseId in state.noBrushCourseIds }
                /** 归档区是否有内容（决定要不要画分隔线）。 */
                val hasArchive = doneCourses.isNotEmpty() || noBrushCourses.isNotEmpty()
                /**
                 * **课程列表态常驻「刷新课程」**（2026-12-16 加）。
                 *
                 * 用户反馈「换号登录之后没法拉取另一个号的课程」：原来「拉取我的课程」
                 * 只在**课程为空**的空态里才有按钮，列表一旦有数据（包括冷启动回填的
                 * 缓存）就没有任何重新拉取入口，换号后只能干瞪眼。
                 * 这里在列表顶部常驻一个轻量入口，拉取中禁用并显示转圈。
                 */
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = XxtDimens.spaceMd),
                ) {
                    Text(
                        // 「共 N 门课」已由页面主标题显示，这里只补缓存提示 / 长按教学
                        state.statusText.takeIf { it.contains("缓存") } ?: "长按课程可标记「不用刷」",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.xxt.textTertiary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                    )
                    if (state.loadBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        TextButton(
                            onClick = onLoadCourses,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) { Text("刷新课程", style = MaterialTheme.typography.labelMedium) }
                    }
                }
                Spacer(Modifier.height(XxtDimens.spaceSm))
                /**
                 * **长按提示条**（2026-12-01 加）。
                 *
                 * 消失时机取「**第一次长按被触发**」而不是「第一次标记成功」：
                 * 触发长按本身就说明用户已经发现手势了，提示条的使命完成 ——
                 * 若按"标记成功"消失，用户可能还没发现长按就误标了一门课。
                 * 点「知道了」算主动放弃这次教学，同样用掉。
                 */
                if (!state.longPressHintSeen) {
                    LongPressHintBar(onDismiss = onDismissLongPressHint)
                    Spacer(Modifier.height(XxtDimens.spaceSm))
                }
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
                        for (c in pendingCourses) {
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
                                onLongClick = {
                                    sheetTarget = CourseSheetTarget(c, CourseRowKind.PENDING)
                                    onDismissLongPressHint()
                                },
                            ) { onSelectCourse(c) }
                        }
                    }

                    /**
                     * **主线为空时的空态**（2026-12-01 加）。
                     *
                     * 课都在归档区、主线一门不剩 —— 不画「拉不到课」那张插画（那是
                     * `state.courses.isEmpty()` 的空态），这里只需要一句话说清现状，
                     * 归档区就在下面，可以就地移回来。
                     */
                    if (pendingCourses.isEmpty()) {
                        item(key = "mainline_empty") { ArchiveEmptyHint() }
                    }

                    /**
                     * ── **归档区（全局沉底）**（2026-12-01 加）─────────────
                     *
                     * 两条并列，不嵌套：用户一眼看到归档区里有哪两种东西。
                     * 分隔线只在归档区有内容时画 —— 全在主线里时不该冒出一条
                     * 后面空无一物的线。
                     */
                    if (hasArchive) {
                        item(key = "archive_separator") {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                HorizontalDivider(
                                    thickness = 1.dp,
                                    color = MaterialTheme.xxt.outlinePink,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "归档区",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.xxt.textTertiary,
                                )
                                Spacer(Modifier.width(8.dp))
                                HorizontalDivider(
                                    thickness = 1.dp,
                                    color = MaterialTheme.xxt.outlinePink,
                                )
                            }
                        }
                    }
                    if (noBrushCourses.isNotEmpty()) {
                        item(key = "archive_nobrush") {
                            CourseArchiveToggle(
                                label = "不用刷",
                                kind = CourseRowKind.NO_BRUSH,
                                courses = noBrushCourses,
                                onLongPressCourse = { course, kind ->
                                    sheetTarget = CourseSheetTarget(course, kind)
                                },
                                onLongPressTriggered = onDismissLongPressHint,
                                onEnterCourse = onSelectCourse,
                            )
                        }
                    }
                    if (doneCourses.isNotEmpty()) {
                        item(key = "archive_done") {
                            CourseArchiveToggle(
                                label = "已刷完",
                                kind = CourseRowKind.DONE,
                                courses = doneCourses,
                                onLongPressCourse = { course, kind ->
                                    sheetTarget = CourseSheetTarget(course, kind)
                                },
                                onLongPressTriggered = onDismissLongPressHint,
                                onEnterCourse = onSelectCourse,
                            )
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
                     * **默认只列未完成章节，已完成章节默认隐藏**（2026-11-28 加，对齐任务点口径）。
                     * 已完成项收进「查看全部」开关；自动推进也跳过已完成章节。
                     */
                    val openChapters = state.chapters.filter { !it.finished }
                    val doneChapters = state.chapters.filter { it.finished }

                    /**
                     * **全完成课的收尾语**（2026-11-28 加）。
                     *
                     * 默认隐藏已完成之后，一套全刷完的课只剩一条「已归档」条，
                     * 下面大片空白，看起来像"没数据/还没加载出来"。
                     * 这里给一句结论式的话，把"空白"变成"完成"。
                     */
                    if (openChapters.isEmpty() && doneChapters.isNotEmpty()) {
                        item {
                            Text(
                                "这套课的章节都已完成，可以换下一门课了。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.xxt.textSecondary,
                                modifier = Modifier.padding(vertical = XxtDimens.spaceSm),
                            )
                        }
                    }

                    itemsIndexed(
                        openChapters,
                        key = { index, ch -> "$index-${ch.chapterId}" },
                    ) { index, ch ->
                        ChapterRow(
                            ch = ch,
                            selected = state.selectedChapter?.chapterId == ch.chapterId,
                            /** 列表第一个未完成章节 = 「下一个」。 */
                            isNext = index == 0,
                        ) {
                            onSelectChapter(ch)
                            onFetchCaptcha()
                        }
                    }

                    if (doneChapters.isNotEmpty()) {
                        item {
                            var showDone by remember { mutableStateOf(false) }
                            ArchiveToggle(
                                count = doneChapters.size,
                                unit = "章",
                                expanded = showDone,
                                onToggle = { showDone = !showDone },
                            )
                            if (showDone) {
                                doneChapters.forEach { ch ->
                                    ChapterRow(ch, state.selectedChapter?.chapterId == ch.chapterId) {
                                        onSelectChapter(ch)
                                        onFetchCaptcha()
                                    }
                                }
                            }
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
                SpeedPanel(state, onSetSpeed, onPlay, onPause, onNext, onToggleAuto, onToggleDoWork, hideHints, apiKeyConfigured)
                Spacer(Modifier.height(XxtDimens.spaceSm))
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = XxtDimens.spaceMd,
                    ),
                    verticalArrangement = Arrangement.spacedBy(XxtDimens.spaceXs),
                ) {
                    /**
                     * **默认只列未完成任务，已完成默认隐藏**（2026-11-28 加，对齐总览口径）。
                     *
                     * - `activeTasks`：未完成 —— 含可自动刷的视频/文档/音频，以及需人工的作业题；
                     *   作业题行内会标「要人工处理」。
                     * - `doneTasks`：已完成 —— 收进「查看全部」开关后才展开，自动刷课也跳过它们。
                     */
                    val activeTasks = state.tasks.filter { !it.finished }
                    val doneTasks = state.tasks.filter { it.finished }

                    /**
                     * FR-09c：本节任务构成（视频 N · 文档 N · 测验 N）—— 让用户一眼看出「这节有题」。
                     * 用文字徽标而非 emoji（沿用 Kimi 的「emoji 是可爱感杀手」口径），
                     * 已完成项置灰。只在有任一测验时显示，避免每节都多一行噪音。
                     */
                    val workCnt = state.tasks.count { it.type == "Work" }
                    if (workCnt > 0) {
                        item {
                            val videoCnt = state.tasks.count { it.type == "VIDEO" || it.type == "Audio" }
                            val docCnt = state.tasks.count { it.type == "Document" }
                            Text(
                                buildString {
                                    append("本节构成：")
                                    append("视频 $videoCnt · 文档 $docCnt · 测验 $workCnt")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.xxt.textSecondary,
                                modifier = Modifier.padding(vertical = XxtDimens.spaceXs),
                            )
                        }
                    }

                    if (activeTasks.isEmpty() && doneTasks.isNotEmpty()) {
                        item {
                            Text(
                                "这个章节的任务都已完成，无需再刷。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.xxt.textSecondary,
                                modifier = Modifier.padding(vertical = XxtDimens.spaceSm),
                            )
                        }
                    }

                    itemsIndexed(
                        activeTasks,
                        key = { index, t -> "$index-${t.jobId}" },
                    ) { _, t -> TaskRow(t) }

                    if (doneTasks.isNotEmpty()) {
                        item {
                            var showDone by remember(state.selectedChapter?.chapterId) { mutableStateOf(false) }
                            ArchiveToggle(
                                count = doneTasks.size,
                                unit = "项",
                                expanded = showDone,
                                onToggle = { showDone = !showDone },
                            )
                            if (showDone) {
                                doneTasks.forEach { t -> TaskRow(t) }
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
                        onPause = onPause,
                        onNext = onNext,
                        onToggleAuto = onToggleAuto,
                        onToggleDoWork = onToggleDoWork,
                        hideHints = hideHints,
                        apiKeyConfigured = apiKeyConfigured,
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

    /**
     * ── **长按动作菜单**（2026-12-01 加，需求二 / 需求三）──────────────
     *
     * 主列表、不用刷区、已刷完区三条路的长按都汇到这里，
     * 按当前分区给不同动作（见 [CourseRowKind]）。
     */
    sheetTarget?.let { target ->
        CourseActionSheet(
            course = target.course,
            kind = target.kind,
            onAction = { action ->
                onArchiveCourse(target.course, action)
                sheetTarget = null
            },
            onDismiss = { sheetTarget = null },
        )
    }
}

@Composable
private fun CourseRow(
    c: ShuakeCourse,
    /** 该行属于哪个分区：决定底色 / 标题字色 / 右侧徽标。 */
    kind: CourseRowKind = CourseRowKind.PENDING,
    isFailed: Boolean = false,
    onLongClick: () -> Unit,
    /** 放最后：调用方用尾随 lambda 写点击动作。 */
    onClick: () -> Unit,
) {
    /**
     * **紧凑课程行**（2026-11-28 按 Kimi 评审改；2026-12-01 加分区态 + 长按）。
     *
     * Kimi 原话：*「23 张 88dp 的卡片只承载一个课名，一屏只能看 5 张卡…卡高降低让
     * 一屏从 5 门变 7 门，减少滑动。」* 所以纵向内边距 16dp → 8dp、课名 17sp → 15sp、
     * 箭头从主色降到第三级文字（粉 = 可交互的职责已经在整行 clickable 上，箭头不必再抢）。
     *
     * **分区态**（2026-12-01）：
     *  - `PENDING` = 主线，白底 + 「›」，和原来完全一样（一屏 7 门课的密度不破）。
     *  - `DONE` / `NO_BRUSH` = 归档态，**浅粉底 + 第三级字**，右侧用徽标说话。
     *    归档行**去掉「›」**：这个符号在主线里表示"点进去继续刷"，
     *    归档课已经离场，留着只会暗示一条并不存在的主线。
     *
     * 长按有触感反馈：不加视觉提示也能摸出来"按到了另一件事"。
     */
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(XxtDimens.shapeSm)
            .background(
                when {
                    isFailed -> MaterialTheme.xxt.urgentBg
                    kind.archived -> MaterialTheme.xxt.inputFill
                    else -> MaterialTheme.colorScheme.surface
                },
            )
            .border(
                XxtDimens.hairline,
                if (isFailed) MaterialTheme.xxt.urgentFg else MaterialTheme.xxt.outlinePink,
                XxtDimens.shapeSm,
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = XxtDimens.spaceMd, vertical = XxtDimens.spaceSm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                c.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                /** 归档行退到第三级文字（对齐 ChapterRow 已完成章节的口径）。 */
                color = if (kind.archived) MaterialTheme.xxt.textTertiary
                else MaterialTheme.colorScheme.onSurface,
            )
            if (isFailed) {
                Text(
                    "没拉到章节（可能是通知类课程）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.xxt.urgentFg,
                )
            }
        }
        Spacer(Modifier.width(XxtDimens.spaceSm))
        when {
            kind == CourseRowKind.DONE -> DoneBadge()
            kind == CourseRowKind.NO_BRUSH -> NoBrushBadge()
            else -> Text("›", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.xxt.tabInactive)
        }
    }
}

/**
 * **进度锚点**（2026-11-28 加，Kimi 评审的「仪表盘」主张落地）。
 *
 * Kimi 原话：「第 2 层顶部要有锚点（进度环 + 下一个待刷），让用户不滚动就知道还有多少。」 
 * 章节页/任务页原来只给一行灰字「9 个章节 · 未完成 9」，数字对但没有形状，
 * 用户得在心里数。这里把同一份数据换成「未完成 X · 已完成 Y / 共 Z」+ 百分比 + 进度轨，
 * 只改呈现、不引入任何新数据，也不占额外交互。
 */
@Composable
private fun ProgressAnchor(
    unit: String,
    done: Int,
    total: Int,
    hint: String,
    /** FR-09c：第二行进度（测验已交数）；null = 不显示。 */
    secondLine: String? = null,
    /** 2026-12-25：本地累计副行（与平台确认值不一致时才给）；null = 不显示。 */
    localLine: String? = null,
) {
    val rest = (total - done).coerceAtLeast(0)
    val ratio = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    val pct = (ratio * 100).toInt()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = XxtDimens.spaceMd, vertical = 4.dp)
            .clip(XxtDimens.shapeSm)
            .background(MaterialTheme.xxt.inputFill)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (rest > 0) "未完成 $rest" else "全部完成",
                style = MaterialTheme.typography.titleMedium,
                color = if (rest > 0) MaterialTheme.xxt.textPrimary else MaterialTheme.xxt.doneFg,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "已完成 $done / 共 $total $unit",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.xxt.textTertiary,
            )
            Spacer(Modifier.weight(1f))
            Text(
                "$pct%",
                style = MaterialTheme.typography.labelSmall,
                color = if (rest > 0) MaterialTheme.colorScheme.primary else MaterialTheme.xxt.doneFg,
            )
        }
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(XxtDimens.pill)
                .background(MaterialTheme.xxt.progressTrack),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(ratio)
                    .fillMaxHeight()
                    .clip(XxtDimens.pill)
                    .background(
                        if (rest > 0) MaterialTheme.colorScheme.primary else MaterialTheme.xxt.doneFg
                    ),
            )
        }
        // FR-09c：第二行进度（章节测验已交数），与任务点进度分开计数。
        if (secondLine != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                secondLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.xxt.textSecondary,
            )
        }
        /** 2026-12-25：本地累计与平台确认不一致时的副行（主数字已用平台值）。 */
        if (localLine != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                localLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.xxt.textTertiary,
            )
        }
        if (hint.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                hint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.xxt.textSecondary,
            )
        }
    }
}

/**
 * **归档分区条**（2026-11-28 加，Kimi 评审方案）。
 *
 * Kimi 原话：「已完成项去掉白底后，视觉上自动退到背景层。✓ 药丸徽标替代散落的绿色小字，
 * 统一位置、统一形状、统一语义。」原来这行只是个普通文字链，像随手加的链接；
 * 现在做成一条**浅底圆角分区条**，把"已完成"当成一个归档区而不是列表尾巴。
 */
@Composable
private fun ArchiveToggle(
    count: Int,
    unit: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    /**
     * 分区名（2026-12-01 加）。章节/任务行继续用默认「已归档」；
     * 课程级归档区传「不用刷」/「已刷完」—— 同一个视觉语言，不同的名字。
     */
    label: String = "已归档",
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(XxtDimens.shapeSm)
            .background(MaterialTheme.xxt.inputFill)
            .clickable(onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            "$label · ${count} ${unit}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.xxt.textTertiary,
        )
        Spacer(Modifier.weight(1f))
        Text(
            if (expanded) "收起" else "展开",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** 已完成徽标：淡绿灰底 + 绿字药丸（替代散落的绿色小字）。 */
@Composable
private fun DoneBadge() {
    Box(
        modifier = Modifier
            .clip(XxtDimens.pill)
            .background(MaterialTheme.xxt.doneBadgeBg)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(
            "✓ 已完成",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.xxt.doneFg,
        )
    }
}

/** 一门课在课程列表里属于哪个分区（2026-12-01 加）。 */
private enum class CourseRowKind {
    /** 主线：待刷，按学期分组。 */
    PENDING,

    /** 归档：系统判定章节全完成。 */
    DONE,

    /** 归档：用户标记不用刷。 */
    NO_BRUSH;

    /** 是否属于归档区（非主线）。 */
    val archived: Boolean
        get() = this != PENDING
}

/** 长按动作菜单的目标：这门课 + 它当前所在的分区。 */
private data class CourseSheetTarget(
    val course: ShuakeCourse,
    val kind: CourseRowKind,
)

/** 不用刷徽标：浅粉底 + 三级字（对标 [DoneBadge] 的药丸语言，但不用绿）。 */
@Composable
private fun NoBrushBadge() {
    Box(
        modifier = Modifier
            .clip(XxtDimens.pill)
            .background(MaterialTheme.xxt.inputFill)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(
            "不用刷",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.xxt.textTertiary,
        )
    }
}

/**
 * **课程级归档分区**（2026-12-01 加，需求二 / 需求三）。
 *
 * 分区条复用 [ArchiveToggle] 的视觉语言（浅粉底圆角条 + 三级灰字 + 右对齐展开/收起），
 * 下面展开的课行**和主列表一样支持长按** —— 归档区里的课也能长按改回来，
 * 不靠用户记得自己当初标的是什么。
 */
@Composable
private fun CourseArchiveToggle(
    label: String,
    kind: CourseRowKind,
    courses: List<ShuakeCourse>,
    /** 长按某门归档区的课 → 让上层弹动作菜单（和主列表同一条路）。 */
    onLongPressCourse: (ShuakeCourse, CourseRowKind) -> Unit,
    onLongPressTriggered: () -> Unit,
    /** 点开归档区里的某门课（进去看进度，不改变分区归属）。 */
    onEnterCourse: (ShuakeCourse) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        ArchiveToggle(
            count = courses.size,
            unit = "门课",
            expanded = expanded,
            label = label,
            onToggle = { expanded = !expanded },
        )
        if (expanded) {
            courses.forEach { c ->
                CourseRow(
                    c = c,
                    kind = kind,
                    onLongClick = {
                        /** 触发长按 = 用户已经发现手势了，提示条使命完成。 */
                        onLongPressTriggered()
                        onLongPressCourse(c, kind)
                    },
                ) { onEnterCourse(c) }
            }
        }
    }
}

/**
 * **主线空态**（2026-12-01 加）。
 *
 * 课都进归档区了、主线一门不剩。这里不画「拉不到课」那张插画
 * （那是 `state.courses.isEmpty()` 的空态），只一句话说清现状：
 * 东西就在下面的归档区里，长按就能移回来。
 */
@Composable
private fun ArchiveEmptyHint() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(XxtDimens.shapeSm)
            .background(MaterialTheme.xxt.inputFill)
            .padding(horizontal = 14.dp, vertical = 16.dp),
    ) {
        Text(
            "主线是空的 —— 待刷的课都进归档区了。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.xxt.textSecondary,
        )
        Spacer(Modifier.height(XxtDimens.spaceXs))
        Text(
            "展开下面的归档区，长按一门课可以移回待刷列表；" +
                "或点「拉取我的课程」看看有没有新课。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.xxt.textTertiary,
        )
    }
}

/**
 * **长按提示条**（2026-12-01 加）。
 *
 * 一次性教学，不常驻、不加图标 —— 密度是这页的硬约束。
 * 消失时机取「用户第一次长按被触发」（调用方在长按回调里调 onDismiss），
 * 因为触发长按就说明手势已经被发现了；点整条 / 点「知道了」同样算用掉。
 */
@Composable
private fun LongPressHintBar(onDismiss: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = XxtDimens.spaceMd)
            .clip(XxtDimens.shapeSm)
            .background(MaterialTheme.xxt.inputFill)
            .clickable(onClick = onDismiss)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "长按任意一门课，可以标记「不用刷」，或把已刷完的课移回待刷列表。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.xxt.textSecondary,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onDismiss) {
            Text("知道了", color = MaterialTheme.colorScheme.primary)
        }
    }
}

/**
 * **长按动作菜单**（2026-12-01 加，需求二 / 需求三）。
 *
 * 三条路汇到一个菜单，**按当前分区给不同动作** —— 改回来的路径
 * 不依赖用户记得自己当初标的是什么：
 *
 *  | 长按时所在分区 | 主行动 |
 *  |---|---|
 *  | 待刷 | 标记为不用刷 |
 *  | 已刷完 | 移回待刷列表 |
 *  | 不用刷 | 取消不用刷 |
 */
@Composable
private fun CourseActionSheet(
    course: ShuakeCourse,
    kind: CourseRowKind,
    onAction: (CourseArchiveAction) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = XxtDimens.spaceMd)
                .padding(top = XxtDimens.spaceMd, bottom = XxtDimens.spaceLg),
        ) {
            Text(
                "《${course.title}》",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                when (kind) {
                    CourseRowKind.PENDING -> "目前在待刷列表"
                    CourseRowKind.DONE -> "已刷完 · 章节全部完成"
                    CourseRowKind.NO_BRUSH -> "已标记不用刷 · 默认隐藏"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.xxt.textSecondary,
            )
            Spacer(Modifier.height(XxtDimens.spaceMd))

            when (kind) {
                CourseRowKind.PENDING -> SheetPrimaryAction(
                    title = "标记为不用刷",
                    desc = "收进归档区，不再出现在待刷列表；下次也不用重新选。",
                    onClick = { onAction(CourseArchiveAction.MARK_NO_BRUSH) },
                )
                CourseRowKind.DONE -> SheetPrimaryAction(
                    title = "移回待刷列表",
                    desc = "留在待刷列表里按学期显示；之后不再自动把它归档。",
                    onClick = { onAction(CourseArchiveAction.MOVE_BACK) },
                )
                CourseRowKind.NO_BRUSH -> SheetPrimaryAction(
                    title = "取消不用刷",
                    desc = "回到待刷列表，按学期分组照常显示。",
                    onClick = { onAction(CourseArchiveAction.UNMARK_NO_BRUSH) },
                )
            }

            Spacer(Modifier.height(XxtDimens.spaceSm))
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp),
            ) {
                Text("取消", color = MaterialTheme.xxt.textSecondary)
            }
        }
    }
}

/** 菜单里那条主行动（复用 App 现有的 Button + pill 语言）。 */
@Composable
private fun SheetPrimaryAction(title: String, desc: String, onClick: () -> Unit) {
    Column {
        Button(
            onClick = onClick,
            shape = XxtDimens.pill,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp),
        ) { Text(title, style = MaterialTheme.typography.labelLarge) }
        Spacer(Modifier.height(XxtDimens.spaceXs))
        Text(
            desc,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.xxt.textTertiary,
        )
    }
}

@Composable
private fun ChapterRow(
    ch: ShuakeChapter,
    selected: Boolean,
    /** 未完成章节里的第一个：加左侧粉竖条 + 「下一个」标签（Kimi 评审的 ① 号改动）。 */
    isNext: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(XxtDimens.shapeSm)
            .background(
                when {
                    selected -> MaterialTheme.colorScheme.primaryContainer
                    /** 已完成去掉白底（本来就没有底），未完成「下一个」给一条极淡底，聚焦决策。 */
                    isNext -> MaterialTheme.xxt.inputFill
                    else -> Color.Transparent
                },
            )
            .clickable(onClick = onClick)
            .padding(start = 0.dp, end = XxtDimens.spaceSm, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        /** 左侧 4dp 竖条：只给「下一个」用，粉色 = 动作（Kimi 的职责分配）。 */
        Box(
            modifier = Modifier
                .width(4.dp)
                .height(34.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(
                    if (isNext && !ch.finished) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        Color.Transparent
                    },
                ),
        )
        Spacer(Modifier.width(XxtDimens.spaceSm))
        if (ch.index.isNotBlank()) {
            /** 序号方块化：已完成用淡绿灰底，未完成用输入框粉底。 */
            Box(
                modifier = Modifier
                    .size(width = 38.dp, height = 24.dp)
                    .clip(XxtDimens.shapeSm)
                    .background(
                        if (ch.finished) MaterialTheme.xxt.doneBadgeBg else MaterialTheme.xxt.inputFill,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    ch.index,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (ch.finished) MaterialTheme.xxt.textTertiary else MaterialTheme.xxt.textSecondary,
                )
            }
            Spacer(Modifier.width(XxtDimens.spaceSm))
        }
        Column(Modifier.weight(1f)) {
            /**
             * 已完成项：**取消强调色 + 退到第三级文字**（Kimi：粗体 = 需要注意，
             * 常规体 = 已读过；比单纯置灰更微妙但更有效）。
             */
            Text(
                ch.title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (ch.finished) MaterialTheme.xxt.textTertiary else MaterialTheme.colorScheme.onSurface,
            )
            if (ch.unit.isNotBlank()) {
                Text(
                    ch.unit,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (ch.finished) MaterialTheme.xxt.textTertiary else MaterialTheme.xxt.textSecondary,
                )
            }
        }
        if (isNext && !ch.finished) {
            Text(
                "下一个",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = XxtDimens.spaceSm),
            )
        }
        if (ch.finished) {
            Spacer(Modifier.width(XxtDimens.spaceSm))
            DoneBadge()
        }
    }
}

@Composable
private fun TaskRow(t: ShuakeTask) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(XxtDimens.shapeSm)
            /**
             * 已完成任务**去掉白底和描边**（Kimi：白底在这个 App 里只意味着"这是待办"，
             * 去掉底 = 归档；章节/任务行颗粒度小，不再叠透明度，靠文字色区分）。
             */
            .background(if (t.finished) Color.Transparent else MaterialTheme.colorScheme.surface)
            .then(
                if (t.finished) {
                    Modifier
                } else {
                    Modifier.border(XxtDimens.hairline, MaterialTheme.xxt.outlinePink, XxtDimens.shapeSm)
                },
            )
            .padding(horizontal = XxtDimens.spaceSm, vertical = 10.dp),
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
                color = if (t.finished) MaterialTheme.xxt.textTertiary else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                buildString {
                    append(t.typeLabel)
                    if (t.duration != null && t.duration > 0) {
                        append(" · ${t.duration / 60}分${t.duration % 60}秒")
                    }
                    // 已完成不再拼字：右侧已有 ✓ 药丸徽标，文字重复一遍就是噪音
                    if (!t.finished && !t.autoable && t.reason != null) append(" · ${t.reason}")
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (t.finished) MaterialTheme.xxt.textTertiary else MaterialTheme.xxt.textSecondary,
            )
        }
        if (t.finished) {
            Spacer(Modifier.width(XxtDimens.spaceSm))
            DoneBadge()
        }
    }
}

@Composable
private fun SpeedPanel(
    state: ShuakeState,
    onSetSpeed: (Int) -> Unit,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onNext: () -> Unit,
    onToggleAuto: (Boolean) -> Unit,
    onToggleDoWork: (Boolean) -> Unit,
    /** 2026-12-19：「上报加速」的解释小字跟随「隐藏说明小字」总开关。 */
    hideHints: Boolean = false,
    /** 2026-12-19：是否已配置模型 —— 没配就把「随课做题」置灰并给开法说明。 */
    apiKeyConfigured: Boolean = true,
) {
    Column(Modifier.padding(horizontal = XxtDimens.spaceMd)) {
        /**
         * **主控卡（2026-11-28 按 Kimi 网页评审重构）**。
         *
         * Kimi 的原则：*「粉色不是问题，职责不清才是。给粉色分配唯一职责。」*
         * 这张卡是**整页唯一使用容器色 #FFD9E2 的元素** —— 色彩独占，大脑立刻识别为控制台；
         * 自动刷课开关是主行动，倍速是它的参数，所以倍速内嵌在卡内而不是另起一行。
         * 状态灯比读文字快：绿 = 正在自动刷，红 = 已停止。
         */
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = XxtDimens.shapeMd,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
            ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = XxtDimens.spaceMd, vertical = 12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(
                                if (state.autoRunning) {
                                    MaterialTheme.xxt.doneFg
                                } else {
                                    MaterialTheme.xxt.urgentFg
                                },
                            ),
                    )
                    Spacer(Modifier.width(XxtDimens.spaceSm))
                    Column(Modifier.weight(1f)) {
                        /**
                         * **自动刷课也做成状态化文案**（2026-12-02，与主按钮三态对齐）。
                         *
                         * 开关本身就是二态，但"没开"有两种含义：从没开过 / 开了又关。
                         * 用 `state.autoStartedOnce` 分开写（**不能**用 `chapterStarted`，
                         * 那是主按钮的标记，文档类章节点了会误显示「已暂停」）：
                         *
                         * | 文案 | 条件 |
                         * |---|---|
                         * | 开始自动刷课 | 从没开过 |
                         * | 自动刷课中 | 开着 |
                         * | 自动刷课已暂停 | 开过又关掉 |
                         */
                        Text(
                            when {
                                state.autoRunning -> "自动刷课中"
                                state.autoStartedOnce -> "自动刷课已暂停"
                                else -> "开始自动刷课"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            when {
                                // 2026-12-16 修：这里原来读 state.autoAction，但宿主只往
                                // autoActionText 写（onShuakeSpeed），autoAction 永远是 null
                                // → 副标题永远显示默认文案，看不到实际在干什么。
                                state.autoRunning && state.autoActionText != null -> state.autoActionText!!
                                state.autoRunning -> "每 3 秒检查一次，播完自动进下一节"
                                state.autoStartedOnce -> "再打开就继续自动推进"
                                else -> "打开后自己播放 + 播完自动下一节"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.xxt.containerMuted,
                        )
                        if (state.autoNextCount > 0) {
                            Text(
                                "已自动推进 ${state.autoNextCount} 节",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.xxt.containerMuted,
                            )
                        }
                    }
                    Switch(
                        checked = state.autoRunning,
                        onCheckedChange = { onToggleAuto(it) },
                    )
                }

                /**
                 * 随课做题开关（FR-09c / R27，2026-12-16）。
                 * 与自动刷课并列的第二个开关：只开自动刷课 = 老行为；两个都开 = 刷课顺手做测验。
                 * 配色沿用本卡的粉嫩 token（不改视觉基调，只加一行布局）。
                 */
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(
                                if (state.doWorkEnabled) {
                                    MaterialTheme.xxt.doneFg
                                } else {
                                    MaterialTheme.xxt.containerMuted
                                },
                            ),
                    )
                    Spacer(Modifier.width(XxtDimens.spaceSm))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "随课做题",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            if (apiKeyConfigured) {
                                "有章节测验就顺手做完，没有就只刷课"
                            } else {
                                "未配置模型，这档暂时用不了；刷课不受影响"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.xxt.containerMuted,
                        )
                        // 做题实时状态（本节标题 / 进度 / 跳过提示），只在有动静时显示。
                        state.workNow?.takeIf { it.isNotBlank() }?.let { title ->
                            Text(
                                "正在做：$title",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                        state.workProgress?.takeIf { it.isNotBlank() }?.let { prog ->
                            Text(
                                prog,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                        /**
                         * **怎么才能打开这个开关**（2026-12-19 加）。
                         *
                         * 用户要求：开关置灰的同时，旁边要写清楚开法；
                         * 这段说明同样跟随「隐藏说明小字」总开关（hideHints）一起收起。
                         */
                        if (!apiKeyConfigured && !hideHints) {
                            Text(
                                "打开方式：设置 → 模型 → 填一个模型 API Key，回来这里就会亮",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.xxt.pendingFg,
                            )
                        }
                        // R27 §4.3.4：跳过的测验提示（限时/限次留给人工）。用品牌"需注意"色，不改粉嫩基调。
                        if (state.workSkipped.isNotEmpty()) {
                            Text(
                                "有 ${state.workSkipped.size} 节测验跳过（限时/限次，留给你自己做）",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.xxt.pendingFg,
                            )
                        }
                    }
                    /**
                     * **没配模型 → 置灰**（2026-12-19 用户要求）。
                     *
                     * 随课做题要靠模型识别题目/生成答案，没配 API Key 开了也是空转，
                     * 还会把刷课链拖住。所以直接禁用，并在下面写清楚怎么才能打开。
                     * 注意：禁用只影响做题，`autoTick` 照常推进视频，刷课不受影响。
                     */
                    Switch(
                        checked = state.doWorkEnabled && apiKeyConfigured,
                        onCheckedChange = { onToggleDoWork(it) },
                        enabled = apiKeyConfigured,
                    )
                }

                Spacer(Modifier.height(10.dp))

                // 倍速 = 自动刷课的参数，放在卡内同一行，右边显示实测倍速
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 2, 3).forEach { s ->
                            FilterChip(
                                selected = state.speed == s,
                                onClick = {
                                    state.speed = s
                                    onSetSpeed(s)
                                },
                                shape = XxtDimens.pill,
                                /**
                                 * 档位名（2026-12-19 改）：原来叫「极速」，但它既不是真跳段、
                                 * 也不是真倍速 —— 实做的是「把上报的观看进度放大」。
                                 * 叫「极速」会让人以为是播放更快，所以改成「上报加速」。
                                 */
                                label = { Text(if (s == 3) "上报加速" else "${s}x") },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = Color.Transparent,
                                    labelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = state.speed == s,
                                    borderColor = MaterialTheme.xxt.containerMuted,
                                    selectedBorderColor = MaterialTheme.colorScheme.primary,
                                ),
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        // 2026-11-12：实测有效倍速优先（"多少倍速就是多少"）
                        when {
                            state.speed == 3 && state.effRate >= 0.1 -> "实测 %.1fx".format(state.effRate)
                            state.speed == 3 -> "上报加速中"
                            state.effRate >= 0.1 -> "实测 %.1fx".format(state.effRate)
                            else -> "${state.currentRate}x"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }

                /**
                 * **「上报加速」是什么**（2026-12-19 加）。
                 *
                 * 用户要求：这档原来叫「极速」，但实际干的事是"把上报给服务端的观看进度
                 * 放大 2~3 倍"，不是播放更快。所以要在这里说人话讲清楚，并且
                 * **跟随「隐藏说明小字」总开关一起收起**（hideHints）。
                 */
                if (state.speed == 3 && !hideHints) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "播放仍是 2x；真正加速的是「上报给服务端的观看进度」——\n" +
                            "把它放大到 2~3 倍，服务端按这个进度记账，一节约 1/3 时间。\n" +
                            "代价是进度曲线不像人手看，偶发漏记；介意就切回 2x。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.xxt.containerMuted,
                    )
                }

                Spacer(Modifier.height(8.dp))

                // 进度：状态文案 + 条（2026-12-01 修「进度条不会动 / 文档类没提示」）
                val pct = state.progressPercent
                val mmss = { s: Int -> "${s / 60}:${(s % 60).toString().padStart(2, '0')}" }
                val isDoc = state.duration <= 0 && state.videoCount == 0
                Text(
                    when {
                        state.sectionDone -> "本节已刷完（100%）"
                        isDoc && state.docProgress < 0 -> "文档阅读中 · ${state.autoActionText ?: "正在推进"}"
                        isDoc -> "文档阅读 ${state.docProgress}%（${state.autoActionText ?: "逐屏阅读中"}）"
                        state.duration <= 0 && state.tasks.isEmpty() -> "还没进入播放页"
                        pct >= 99 -> "已刷完 ${mmss(state.currentTime)} / ${mmss(state.duration)}（${pct}%）"
                        state.playing -> "播放中 ${mmss(state.currentTime)} / ${mmss(state.duration)}（${pct}%）"
                        else -> "已暂停 ${mmss(state.currentTime)} / ${mmss(state.duration)}（${pct}%）"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.xxt.containerMuted,
                )
                Spacer(Modifier.height(XxtDimens.spaceXs))
                LinearProgressIndicator(
                    progress = { state.progressPercent / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(50)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.xxt.progressTrack,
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
         * 2026-11-28 按 Kimi 评审再调：主行动已上移成主控卡，这两个降级为辅助操作，
         * 只做"播放本节"和"跳下一节"，宽度 1.6 : 1（不是等宽），并去掉 ▶ ⏭ 字符 ——
         * 字符图标和这套纯文字徽标的语言不一致。
         */
        /**
         * **三态主按钮的状态判定**（2026-12-02 加，2026-12-03 补文档类）。
         *
         * 用户原话：「那个刷课按钮我建议弄三个文字，当打开页面时是开始刷课，
         * 点击之后是正在刷课，再次点击是暂停刷课」。
         *
         * 三态映射（文案 = 当前状态，不是动作；点了之后状态前进一格）：
         *
         * | 文案 | 条件 | 点击后 |
         * |---|---|---|
         * | 开始刷课 | 本节还没点过 | 开始播 / 开始滚 → 变「正在刷课」 |
         * | 正在刷课 | 视频在播 / 文档在推进 | 暂停 → 变「暂停刷课」 |
         * | 暂停刷课 | 点过但当前没在推进 | 继续 → 变「正在刷课」 |
         *
         * 为什么需要 `state.chapterStarted`：`playing=false` 有两种含义
         * （从没点过 / 点了又停），不记这个标记就分不出「开始刷课」和「暂停刷课」。
         *
         * ⚠️ **文档类章节没有 `playing`**（`videoCount=0`，`playing` 恒 false）。
         * 2026-12-03 真机实测：文档类点「开始刷课」后按钮直接跳到「暂停刷课」，
         * 二态「正在刷课」永远不出现 —— 因为判断条件只看 `state.playing`。
         * 所以补一个 `docRunning`：文档类（`duration<=0 && videoCount==0`）
         * 且用户已点过、本节点还没读完、且脚本有自动动作在跑 → 视为「正在刷课」。
         *
         * 完成态（本节已刷完）不占用这三态：刷完就显示「重刷本节」，
         * 避免用户看着一个「暂停刷课」按钮却什么都暂停不了。
         */
        val isDocChapter = state.duration <= 0 && state.videoCount == 0
        /**
         * 文档类"在推进" = 自动刷课开着（**只有 autoTick 会滚文档**，
         * 手动 `shuakePlay` 对文档页无效 —— 2026-12-03 真机确认）。
         */
        val docRunning = isDocChapter && state.autoRunning && !state.sectionDone
        val running = state.playing || docRunning
        /**
         * 第三态判据（"点过但当前没在推进"）：
         * - 视频类看 `chapterStarted`（点过播放）
         * - 文档类看 `autoStartedOnce`（开过自动刷课）
         */
        val startedOnce = if (isDocChapter) state.autoStartedOnce else state.chapterStarted
        val btnText = when {
            state.sectionDone -> "重刷本节"
            running -> "正在刷课"
            startedOnce -> "暂停刷课"
            else -> "开始刷课"
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(XxtDimens.spaceSm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = {
                    /**
                     * 点击行为按"这一节是什么类型"分派：
                     *
                     * - **文档类**：只有 autoTick 会滚文档，手动 play 无效
                     *   （2026-12-03 真机确认：点「开始刷课」后进度仍是 0%）。
                     *   所以文档类直接开关自动刷课。
                     * - **视频类**：正在播 → 暂停；其余（开始/继续/重刷）→ 播。
                     */
                    when {
                        isDocChapter -> onToggleAuto(!state.autoRunning)
                        running -> onPause()
                        else -> onPlay()
                    }
                },
                shape = XxtDimens.pill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier
                    .weight(1.6f)
                    .height(48.dp),
            ) {
                Text(btnText)
            }
            OutlinedButton(
                onClick = onNext,
                shape = XxtDimens.pill,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) { Text("跳下一节") }
        }
        Text(
            when {
                state.sectionDone -> "这一节已经刷完了。点「重刷本节」可以再放一遍；「跳下一节」换到下一章。"
                running && isDocChapter -> "正在读这一节的文档（脚本在逐屏往下滚）；再点一次按钮就暂停。"
                running -> "正在刷这一节；再点一次按钮就是暂停。「跳下一节」换到下一章。"
                startedOnce -> "这一节暂停中；再点一次按钮就继续。开着自动刷课时，播完会自己跳。"
                else -> "点「开始刷课」放这一节；「跳下一节」换到下一章。开着自动刷课时，播完会自己跳。"
            },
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

