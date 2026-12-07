package top.xxtauto.app.scan

import top.xxtauto.app.app.AppState
import top.xxtauto.app.app.HomeworkItem
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 作业扫描器（2026-11-05 新增）。
 *
 * 用户需求：「一进 App 就扫描学习通，看哪些作业有空题」。
 *
 * ## 工作方式
 *
 * 严格**串行**遍历待扫作业，一份走完才走下一份（并发会触发学习通风控）：
 *
 * ```
 * 打开详情页 → 跳答题页 → 采集整卷 → 统计 answered → 落盘 → 下一份
 * ```
 *
 * 每一步都靠**宿主的既有回调**推进：
 *  - `openTaskWork(ref)` 打开详情页
 *  - 页面变成 `homework-detail` → `jumpToAnswerPage()`
 *  - 页面变成 `homework-answer` → `collectPaper(0)`
 *  - 采集完成（`onPaperReady`）→ 宿主调 [step] 收结果、进下一份
 *
 * ## 为什么不用循环 / Thread.sleep
 *
 * 页面加载是**异步**的，机器快慢不一。用固定 sleep 猜时间必然出错
 * （猜短了采到空、猜长了白等）。所以这里跟 `QueueRunner` 一个套路：
 * **状态机 + 外部回调驱动**，页面到了才推进。
 *
 * ## 断点续扫
 *
 * 每次 [start] 时先读 [ScanStore] 的"新鲜结果"（[ScanStore.STALE_HOURS] 内），
 * 已经扫过的作业直接跳过 —— 天然支持中途被杀后继续。
 *
 * @param state 全局状态（用来读作业列表、页面类型）
 * @param store 结果持久化
 * @param scanner 扫描器状态（UI 订阅它）
 * @param openHomework 打开某份作业详情页
 * @param jumpToAnswer 详情页 → 答题页
 * @param collectPaper 请求采集整卷
 * @param minIntervalMs 两份作业之间的最小间隔（防高频请求）
 */
class Scanner(
    private val state: AppState,
    val scanner: ScannerState,
    private val store: ScanStore,
    /**
     * **整卷题目缓存**（2026-11-13 加，用户要求「题目一般不变，存起来下次不用爬」）。
     *
     * 命中则跳过网络采集，直接用缓存填充 `paperQuestions` → 扫描从
     * 20~60 秒/份 降到接近 0。
     */
    private val paperCache: PaperCache,
    private val openHomework: (top.xxtauto.app.app.WorkRef) -> Unit,
    private val jumpToAnswer: () -> Unit,
    private val collectPaper: (expected: Int) -> Unit,
    private val minIntervalMs: () -> Int,
) {

    /**
     * 推进互斥锁 —— 跟 QueueRunner 同样的问题：
     * step() 会被多个回调同时触发（页面探测 / 采集完成），不加锁会跳步。
     */
    private val stepping = AtomicBoolean(false)

    /** 待扫队列（作业列表的子集）。 */
    private var queue: List<HomeworkItem> = emptyList()

    /** 当前处理到第几份。 */
    private var index = 0

    /** 当前这份的内部阶段：进详情 / 跳答题 / 采集中 / 收结果。 */
    private var stage = "空闲"

    /** 本轮扫描对应的 workKey 集合（用于判断"这个 key 是不是本次的"）。 */
    private var currentKey = ""

    /**
     * 当前阶段进入时间（毫秒）。
     *
     * 用来做**卡死保护**：学习通页面偶尔会加载失败 / 停在空白页，
     * `pageKind` 永远不变 → 状态机会一直等下去。
     * 超过 [STAGE_TIMEOUT_MS] 就记为失败、跳下一份，不拖死整个扫描。
     */
    private var stageStartedAt = 0L

    /** 单阶段超时（毫秒）。页面加载 + 采集一般 8~15 秒，给到 45 秒很宽松。 */
    /**
     * 单阶段超时（2026-11-13 从 45 秒放宽到 90 秒）。
     *
     * 原因：实测「11 题那份」采集要 60 秒以上（逐题 index 翻页 + 网络抖动），
     * 45 秒会把正常但偏慢的作业误判成"没采到题目"。
     */
    private val stageTimeoutMs = 90_000L

    /**
     * 心跳线程（2026-11-05 补）。
     *
     * ⚠️ **为什么必须有**：超时检查写在 [stepInner] 里，但"卡住"的典型表现就是
     * **没有任何回调来调 step()**（页面停在空白页，pageKind 不变，onPageProbed 不触发）。
     * 那样超时判断永远不会被执行 —— 检查写了等于没写。
     *
     * 所以单独开一个 2 秒心跳，主动调 step() 让超时逻辑有机会跑。
     */
    private var heartbeat: Thread? = null

    private fun startHeartbeat() {
        if (heartbeat != null) return
        heartbeat = Thread {
            while (scanner.running) {
                try {
                    Thread.sleep(2000)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (!scanner.paused) step()
            }
        }.also { it.isDaemon = true; it.start() }
    }

    private fun stopHeartbeat() {
        heartbeat?.interrupt()
        heartbeat = null
    }

    fun isRunning(): Boolean = scanner.running

    /**
     * 启动时把上次的扫描结果读进内存（2026-11-05）。
     *
     * 用户重启 App 后应该**立刻看到上次扫出来的结果**，而不是一片空白
     * 直到点了"开始扫描"才重新加载 —— 那样上次扫的等于白扫。
     */
    fun restore() {
        if (scanner.results.isNotEmpty()) return
        val saved = store.load()
        if (saved.isEmpty()) return
        scanner.results = saved
        scanner.totalCount = saved.size
        scanner.doneCount = saved.size
        scanner.phase = "完成"
        scanner.statusText = "上次扫描：${saved.size} 份（${scanner.withBlanks.size} 份有空题）"
        state.addLog("scan", "info", "已恢复上次的 ${saved.size} 条扫描结果")
    }

    /** 进一个阶段（同时记时间，供超时判断）。 */
    private fun enterStage(s: String) {
        stage = s
        stageStartedAt = System.currentTimeMillis()
    }

    /** 当前阶段是否超时。 */
    private fun stageTimedOut(): Boolean =
        stageStartedAt > 0L && System.currentTimeMillis() - stageStartedAt > stageTimeoutMs

    /**
     * 开始（或继续）扫描。
     *
     * @param onlyWithBlanksHint 传 true 时只扫"尚未确认无空题"的；
     *        实际过滤逻辑在 [buildQueue]
     */
    fun start() {
        if (scanner.running) return
        val all = state.homeworks.filter { it.isTodo || it.isRedo }
        if (all.isEmpty()) {
            scanner.statusText = "没有未交的作业可扫"
            state.addLog("scan", "warn", scanner.statusText)
            return
        }

        // 断点续扫：跳过 STALE_HOURS 内已扫过的
        val fresh = store.freshResults()
        val todo = all.filter { hw ->
            val key = keyOf(hw)
            fresh[key] == null
        }
        val skipped = all.size - todo.size

        if (todo.isEmpty()) {
            scanner.phase = "完成"
            scanner.running = false
            scanner.totalCount = all.size
            scanner.doneCount = all.size
            scanner.results = fresh.values.toList()
            scanner.statusText = "全部 ${all.size} 份都已扫过（${ScanStore.STALE_HOURS} 小时内）"
            state.addLog("scan", "info", scanner.statusText)
            state.bgTaskFinish("扫描完成", "全部作业都已扫过，没有需要重扫的。")
            return
        }

        queue = todo
        index = 0
        scanner.reset()
        scanner.running = true
        scanner.paused = false
        scanner.phase = "扫描中"
        scanner.totalCount = all.size
        scanner.doneCount = skipped
        scanner.resumedFrom = skipped
        scanner.startedAt = System.currentTimeMillis()
        // 已有的结果先灌进来（续扫时能看到之前的）
        scanner.results = fresh.values.toList()

        val msg = if (skipped > 0) {
            "继续扫描：跳过已扫的 $skipped 份，还需扫 ${todo.size} 份"
        } else {
            "开始扫描 ${todo.size} 份作业"
        }
        scanner.statusText = msg
        state.addLog("scan", "info", msg)
        state.bgTaskStart("正在扫描作业", top.xxtauto.app.app.AppTab.Scan)
        state.bgTaskProgress("准备中…")

        enterStage("进详情")
        startHeartbeat()
        advance()
    }

    /** 用户暂停。 */
    fun pause() {
        if (!scanner.running) return
        scanner.paused = true
        scanner.phase = "暂停"
        scanner.statusText = "已暂停（当前这份扫完后停）"
        state.addLog("scan", "info", "用户暂停扫描")
        state.bgTaskProgress("已暂停")
    }

    /** 用户继续。 */
    fun resume() {
        if (!scanner.running) return
        scanner.paused = false
        scanner.phase = "扫描中"
        scanner.statusText = "继续扫描…"
        state.addLog("scan", "info", "用户继续扫描")
        step()
    }

    /** 用户停止（放弃本次，保留已有结果）。 */
    fun stop() {
        if (!scanner.running) return
        scanner.running = false
        stopHeartbeat()
        scanner.phase = "完成"
        scanner.statusText = "已停止（已扫的 ${scanner.doneCount}/${scanner.totalCount} 份结果已保存）"
        state.addLog("scan", "info", "用户停止扫描")
        state.bgTaskAbort()
        scanner.currentTitle = ""
        stage = "空闲"
        stageStartedAt = 0L
    }

    /**
     * 推进状态机。
     *
     * 调用时机（全部由宿主/页面回调驱动）：
     *  - 开始扫描
     *  - 页面变成 homework-detail
     *  - 页面变成 homework-answer
     *  - 整卷采集完成（onPaperReady）
     */
    fun step() {
        if (!stepping.compareAndSet(false, true)) return
        try {
            stepInner()
        } finally {
            stepping.set(false)
        }
    }

    private fun stepInner() {
        if (!scanner.running || scanner.paused) return
        if (index >= queue.size) {
            finish()
            return
        }
        val hw = queue[index]

        /**
         * **卡死保护**：页面没按预期变化（加载失败/空白页/被重定向）时，
         * 状态机会一直等 `pageKind` 变化。超时就把这份记为失败、跳下一份。
         * 不做这个的话，一个坏页面能让整个扫描永久卡住。
         */
        if (stage in listOf("等详情页", "等答题页", "采集中") && stageTimedOut()) {
            /**
             * ⚠️ **超时前先看有没有已经采到数据**（2026-11-13 修「没采到题目」误报）。
             *
             * 实测：《非参数统计》那两份作业的采集请求发出去了，但回调很慢，
             * 45 秒超时后被判失败 → 扫出来「没采到题目」。
             * 其实数据可能刚好在这一刻到了，直接 harvest 就能用。
             */
            if (stage == "采集中" && state.paperQuestions.isNotEmpty()) {
                state.addLog(
                    "scan", "info",
                    "《${hw.title}》超时但已有 ${state.paperQuestions.size} 题，直接用",
                )
                harvest(hw)
                nextWork()
                return
            }
            recordError(hw, "页面超时（${stageTimeoutMs / 1000} 秒内没到预期页面）")
            nextWork()
            return
        }

        when (stage) {
            "进详情" -> {
                val ref = hw.ref
                if (ref == null) {
                    recordError(hw, "缺少跳转参数")
                    nextWork()
                    return
                }
                currentKey = keyOf(hw)
                scanner.currentTitle = hw.title
                /**
                 * ⚠️ **缓存命中提前到开页之前**（2026-11-28 提速）。
                 *
                 * 原来命中缓存也要先「打开详情页 → 跳答题页」两次页面加载
                 * （5~15 秒/份）才发现有缓存 —— 白白加载。现在进详情前就查：
                 * 命中 → 直接填状态 + harvest + 下一份，**零网络请求**。
                 * 未命中才走原来的开页流程（答题页阶段还有一次兜底缓存检查）。
                 */
                val cached = paperCache.load(keyOf(hw))
                if (cached != null && cached.questions.isNotEmpty()) {
                    scanner.statusText = "正在扫《${hw.title}》（缓存）"
                    state.bgTaskProgress("${index + 1}/${queue.size} 《${hw.title}》用缓存")
                    applyCache(hw, cached)
                    state.addLog(
                        "scan", "info",
                        "《${hw.title}》命中题目缓存（${cached.questions.size} 题，" +
                            "${cached.ageHours} 小时前采的），免开页直接出结果",
                    )
                    harvest(hw)
                    nextWork(fast = true)
                    return
                }
                scanner.statusText = "正在扫《${hw.title}》"
                state.bgTaskProgress("${index + 1}/${queue.size} 正在打开《${hw.title}》")
                enterStage("等详情页")
                openHomework(ref)
            }

            "等详情页" -> {
                // 页面到详情页 → 跳答题页
                if (state.pageKind != "homework-detail") return
                enterStage("等答题页")
                state.bgTaskProgress("${index + 1}/${queue.size} 进入答题页…")
                jumpToAnswer()
            }

            "等答题页" -> {
                if (state.pageKind != "homework-answer" && state.pageKind != "quiz-answer") return
                enterStage("采集中")
                state.bgTaskProgress("${index + 1}/${queue.size} 采集题目…")
                /**
                 * ⚠️ **采集前必须清掉上一份的残留**（2026-11-05 修「作业变少」）。
                 *
                 * 用户反馈「为啥我作业变少了？未做的不显示了」。
                 *
                 * 根因：`state.paperQuestions` 是**全局单例状态**。
                 * 扫描时逐份打开作业，每份采集都会覆盖它 ——
                 * 扫完之后 `paperQuestions` 里只剩**最后一份**作业的题。
                 * 而总览页/题型检测页是读这个状态的 →
                 * 用户看到的"这份作业几题能自动做"变成了最后扫的那份。
                 *
                 * 更糟的是：`pageKind` 停在 homework-answer，
                 * 导致后续 `onPageProbed` 的分支误判。
                 *
                 * 所以采集前把「当前作业」相关的状态清空，
                 * 保证采到的结果一定是**这一份**的，不会串到上一份。
                 */
                state.paperQuestions = emptyList()
                state.paperTotal = 0
                state.triageAuto = 0
                state.triageManual = 0
                state.triageByType = emptyMap()
                state.triageSource = ""
                state.triageStable = false
                // 记下"这份作业是谁"——总览页「让 AI 做」按钮靠它重新打开→采集→作答（2026-11-12）
                state.triageWorkRef = hw.ref
                state.paperWorkRef = null
                /**
                 * ⚠️⚠️ **先查题目缓存**（2026-11-13 加，用户需求）。
                 *
                 * > 「作业的题目一般是不变的，可以存起来，下次就不用爬取了」
                 *
                 * 命中就**跳过网络采集**（省 20~60 秒/份 + 风控额度），
                 * 直接用缓存填 `paperQuestions` → 走 harvest。
                 */
                val cached = paperCache.load(keyOf(hw))
                if (cached != null && cached.questions.isNotEmpty()) {
                    applyCache(hw, cached)
                    state.addLog(
                        "scan", "info",
                        "《${hw.title}》命中题目缓存（${cached.questions.size} 题，" +
                            "${cached.ageHours} 小时前采的），跳过爬取",
                    )
                    enterStage("采集中")
                    harvest(hw)
                    nextWork(fast = true)
                    return
                }
                val expected = 0  // 让脚本全采（不依赖可能串了的 paperTotal）
                collectPaper(expected)
            }

            "采集中" -> {
                // 由 onPaperReady 触发进这里 —— 说明采集结果已进 AppState
                harvest(hw)
                nextWork()
            }
        }
    }

    /**
     * **用缓存题目填全局状态**（2026-11-28 提取，两条缓存路径共用）。
     *
     * 命中缓存时不发采集请求，`paperQuestions` / triage 系列状态得自己填，
     * 否则 harvest / 总览页读到的还是上一份的残留。
     */
    private fun applyCache(hw: HomeworkItem, cached: PaperCache.Entry) {
        /**
         * ⚠️⚠️ **先清空上一份的残留，再填**（2026-11-29 修「残留上一份的题」）。
         *
         * ## 为什么必须清
         *
         * `paperQuestions` 是**全局状态**。不先清的话：
         * - 这份作业的题目数 = 缓存题数 + 上一份残留
         * - `triageAuto` / `triageManual` 会算错
         * - 作答时对着**上一份**的题跑 → 「AI 作答了好久都没显示完成」
         *
         * MainActivity.onOpenHomework 已经这么改了，
         * 但**扫描器这条路径**（用缓存免开页）漏了 —— 现在统一。
         *
         * ⚠️ 另外补上 `paperTotal` —— 原来没设，
         * 导致总览页「这份作业 N 题」显示的是残留值。
         */
        state.paperQuestions = emptyList()
        state.triageAuto = 0
        state.triageManual = 0
        state.triageByType = emptyMap()
        state.triageSource = ""
        state.triageStable = false
        state.paperTotal = 0
        state.paperTip = null

        state.paperQuestions = cached.questions
        state.paperByWork[keyOf(hw)] = cached.questions
        state.paperWorkRef = hw.ref
        state.triageWorkRef = hw.ref
        state.triageAuto = cached.questions.count { it.auto }
        state.triageManual = cached.questions.size - state.triageAuto
        state.triageByType = cached.questions.groupingBy { it.type }.eachCount()
        state.triageSource = "paper"
        state.triageStable = true
        state.paperTotal = cached.questions.size
    }

    /**
     * 把当前 `state.paperQuestions` 的结果落成一条 [ScanResult]。
     */
    private fun harvest(hw: HomeworkItem) {
        /**
         * ⚠️ **先按本份作业的 key 查缓存**（2026-11-13 加）。
         *
         * 采集是异步的，回调可能比扫描器慢 ~200ms；直接用全局
         * `state.paperQuestions` 会读到空值或下一份作业的数据，
         * 误报「没采到题目（页面可能不是答题页）」。
         */
        val key = hw.ref?.taskrefId
        var cached = key?.let { state.paperByWork[it] }
        /**
         * ⚠️⚠️ **采集比 harvest 慢 → 这里短暂等待**（2026-11-13 修「没采到题目」）。
         *
         * ## 实测证据
         *
         * ```
         * [harvest] 《第二次作业20261012》hwKey=58131962
         *            cacheKeys=[58252448, 58159142, 58132045]  ← 没有 58131962
         *            hit=false global=0
         * ```
         * 紧接着的下一份 `cacheKeys` 里才出现 `58131962` ——
         * 说明**采集结果晚于 harvest 到达**，扫描器推进太快。
         *
         * ## 现在
         *
         * 查不到就**最多等 3 秒**（每 300ms 轮询一次）。
         * 采集通常在几百毫秒内回来，等一下就命中，不用把整份判失败。
         */
        if (cached == null) {
            val deadline = System.currentTimeMillis() + 3_000L
            while (cached == null && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(300)
                } catch (_: InterruptedException) {
                    break
                }
                cached = key?.let { state.paperByWork[it] }
            }
        }
        state.addLog(
            "scan", "debug",
            "[harvest] 《${hw.title}》hwKey=$key hit=${cached != null} " +
                "global=${state.paperQuestions.size}",
        )
        val qs = cached ?: state.paperQuestions
        if (qs.isEmpty()) {
            // 答题页是「已过时效，不能操作!」提示页 → 判定失效，从列表清除（#23）
            if (!state.paperTip.isNullOrBlank()) {
                state.addLog("scan", "warn", "《${hw.title}》答题页为提示页：${state.paperTip}，判定失效")
                state.markWorkExpired(hw)
                nextWork()
                return
            }
            recordError(hw, "没采到题目（页面可能不是答题页）")
            return
        }
        val total = qs.size
        val answered = qs.count { it.answered }
        val autoable = qs.count { it.auto }
        val byType = qs.groupingBy { it.type }.eachCount()

        val r = ScanResult(
            workKey = currentKey,
            title = hw.title,
            course = hw.course,
            status = hw.status,
            total = total,
            answered = answered,
            autoable = autoable,
            byType = byType,
            at = System.currentTimeMillis(),
            ref = hw.ref,
        )
        scanner.putResult(r)
        store.put(r)

        scanner.doneCount = scanner.resumedFrom + (index + 1)
        state.bgTaskProgress(
            "${scanner.doneCount}/${scanner.totalCount} 《${hw.title}》" +
                if (r.hasBlank) " 发现 ${r.blankCount} 道空题" else " 已全部作答",
        )
        state.addLog(
            "scan",
            if (r.hasBlank) "warn" else "info",
            "《${hw.title}》共 $total 题，已答 $answered，空 ${r.blankCount}",
        )
        // 局部刷新（宿主可以据此更新总览页）
        state.worksWithBlanks = scanner.withBlanks.map { sr ->
            top.xxtauto.app.app.BlankWork(
                workKey = sr.workKey,
                title = sr.title,
                course = sr.course,
                blankCount = sr.blankCount,
                total = sr.total,
                at = sr.at,
            )
        }
    }

    private fun recordError(hw: HomeworkItem, why: String) {
        val r = ScanResult(
            workKey = keyOf(hw),
            title = hw.title,
            course = hw.course,
            status = hw.status,
            total = 0,
            answered = 0,
            autoable = 0,
            byType = emptyMap(),
            at = System.currentTimeMillis(),
            error = why,
            ref = hw.ref,
        )
        scanner.putResult(r)
        store.put(r)
        scanner.doneCount = scanner.resumedFrom + (index + 1)
        state.addLog("scan", "error", "《${hw.title}》扫描失败：$why")
        state.bgTaskProgress("${scanner.doneCount}/${scanner.totalCount} 《${hw.title}》失败")
    }

    /**
     * 进下一份（带间隔，防高频）。
     *
     * @param fast 缓存命中路径：这一份**没发任何网络请求**，不需要防风控间隔，
     *        只留 50ms 让 UI 喘口气（2026-11-28 提速）。
     */
    private fun nextWork(fast: Boolean = false) {
        index++
        enterStage("进详情")
        if (index >= queue.size) {
            finish()
            return
        }
        // 间隔：不阻塞 UI 线程，用后台线程 sleep 后再 step
        val gap = if (fast) 50 else minIntervalMs().coerceAtLeast(300)
        Thread {
            try {
                Thread.sleep(gap.toLong())
            } catch (_: InterruptedException) {
                return@Thread
            }
            step()
        }.start()
    }

    private fun finish() {
        scanner.running = false
        stopHeartbeat()
        scanner.phase = "完成"
        stage = "空闲"
        stageStartedAt = 0L
        scanner.currentTitle = ""
        /**
         * **扫描结束后清掉「当前作业」残留**（2026-11-05 修「作业变少」）。
         *
         * 扫描过程会把 `paperQuestions` / `pageKind` / `triage*` 覆盖成
         * **最后扫的那份**作业的内容。扫完之后如果不清理：
         *  - 总览页的「这份作业：N 题能自动做」显示的是最后一份的
         *  - 题型检测页同样错位
         *  - `pageKind` 停在 homework-answer，会影响后续页面判定
         *
         * 所以扫完必须把「当前作业」相关状态清空，让总览页回到中性态
         * （用户点某份作业时再重新采集，才是那对的）。
         */
        state.paperQuestions = emptyList()
        state.paperTotal = 0
        state.triageAuto = 0
        state.triageManual = 0
        state.triageByType = emptyMap()
        state.triageSource = ""
        state.triageStable = false
        state.typeSummaryText = null
        state.currentQuestion = null

        val blanks = scanner.withBlanks.size
        val failed = scanner.failedCount
        val ok = scanner.results.count { it.error == null }
        val msg = buildString {
            append("扫描完成：共 ${scanner.totalCount} 份，成功 $ok 份")
            if (blanks > 0) append("，其中 $blanks 份还有空题")
            if (failed > 0) append("，$failed 份失败")
        }
        scanner.statusText = msg
        state.addLog("scan", "info", msg)
        /**
         * **逐份打明细**（2026-11-05 加）。
         *
         * 用户反馈「他好像就扫了一个科目」—— 需要能从日志看出
         * 到底扫了哪几份、每份属于哪个课程、哪几份失败了。
         * 光看汇总数字定位不了问题。
         */
        scanner.results.forEach { r ->
            val course = r.course.ifBlank { "(无课程)" }
            if (r.error != null) {
                state.addLog("scan", "error", "《${r.title}》[$course] 失败：${r.error}")
            } else {
                state.addLog(
                    "scan", "info",
                    "《${r.title}》[$course] ${r.total}题 已答${r.answered} 空${r.blankCount}",
                )
            }
        }
        state.bgTaskFinish("扫描完成", msg)
    }

    private fun advance() {
        // 给 UI 一点时间渲染再开始（避免一启动就卡页面）
        Thread {
            try {
                Thread.sleep(400)
            } catch (_: InterruptedException) {
                return@Thread
            }
            step()
        }.start()
    }

    /** 作业的唯一键：优先 taskrefId，退化到 index。 */
    private fun keyOf(hw: HomeworkItem): String =
        hw.taskrefId ?: hw.index.toString()
}
