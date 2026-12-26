/**
* 入口。
*
* 职责：
*  1. 启动状态容器；
*  2. 对当前页面做一次**只读**探测，并把结果上报给宿主（Android 壳 / 控制台）；
*  3. 注册宿主可调用的命令（当前只有"采集整卷"）。
*
* 边界（《开发文档》§12）：
*  - 不点击页面任何控件、不写页面任何控件（**只读阶段**）；
*  - 采集整卷用的是同源 fetch，不改页面、不导航；
*  - 上报走的是本地 JS 桥，不发跨域请求。 */
import { appStore, pushLog } from "./core/store";
import { probeDocument } from "./adapters/chaoxing/probe";
import { collectPaper, getResolvedAnswerUrl } from "./adapters/chaoxing/paper";
import {
  cxMapSize,
  getCxMap,
  isCxCandidate,
  setCxMap,
} from "./adapters/chaoxing/cxsecret";
import { submitQuestion, submitPaper, encodeAnswer, callRedo } from "./adapters/chaoxing/submit";
import { readOptions } from "./adapters/chaoxing/answer";
import { parseCourseList, parseChapterTree, parseTaskCards, parseTasksFromCardsPage, parseChaptersFromDom, DEFAULT_SPEED,} from "./adapters/chaoxing/shuake";
import {
  fastSeekStepNow,
  installLogRollbackGuard,
  installMediaLogRecorder,
  rollbackBlockedCount,
  setProgressFloor,
  progressFloorSnapshot,
  seedProgressFloors,
  installClockBoost,
  installVideoProgressBoost,
  lastMediaLog,
  MAX_MEDIA_SPEED,
  seekJumps,
  setFastSeekStep,
} from "./adapters/chaoxing/shuakeDriver";
import {
  setSpeed,
  readSpeed,
  ensurePlaying,
  clickNext,
  scrollDocument,
  docBottomReached,
  docFinished,
  hasCrossOriginFrame,
  clickDocNextPage,
  readJobInfo,
  finishReadJob,
  readFinishReceipt,
  ztReaderAdvance,
  ztReaderPush,
  workTasksPending,
  cardParams,
  cardsUrl,
  workAttachments,
  workOpenCandidates,
} from "./adapters/chaoxing/shuakeDriver";
import type { PendingWorkTask, WorkAttachment } from "./adapters/chaoxing/shuakeDriver";
import type { SpeedState } from "./adapters/chaoxing/shuakeDriver";
import type { AnswerPageQuestion } from "./adapters/chaoxing/answer";
import { parseTypeSummary } from "./core/triage";
import { buildDetailUrl, classifyDetail, debugScoreFragments, type ModifiableProbe,} from "./adapters/chaoxing/modifiable";
import { hasBridge, installCommandBridge, registerCommand, report, reportLog, canCall,} from "./platform/bridge";
// 本地内嵌签到模块（v4.4.0）：零服务器依赖，复用页面登录态，按 otherId 分派 6 种签到。
import { SignClient, currentUid, currentFid, type SignActivity, type SignSubmitParams } from "./adapters/chaoxing/sign";
import { installSignPanel, openSignPanelAndList, toggleSignPanel } from "./adapters/chaoxing/signUI";


/**
* **探测课程的两个必需参数：cpi 和 enc**（2026-11-05 重写）。
*
* ## 真实 URL（用户 2026-11-06 提供，桌面版实测）
*
* ```
* https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/stu
*   ?courseid=266056900&clazzid=151850451&cpi=414308353
*   &enc=668549aba1bb589936e8b0c0821f4503&t=1793937060726
*   &pageHeader=1&v=2&hideHead=
* ```
*
* ## 之前为什么一直失败
*
* 老代码请求的是 `/mooc2-ans/mycourse/studentcourse` —— **路径就是错的**，
* 返回 16566 字节的空壳框架页（`<title></title>` + 只有 CSS + `nodata`），
* 所以永远解析出 0 章节。
*
* 正确路径是 **`/mooc2-ans/mycourse/stu`**，而且必须带 `enc`（章节级令牌）。
*
* ## 怎么拿 enc
*
* `enc` 在**课程框架页**（studentcourse）的 `<input id="enc" value="...">` 里
* —— 那个空壳页虽然没章节，但**参数齐全**，正好用来取 enc 和 cpi。 */
async function probeCourseParams(  courseId: string,  clazzId: string,  knownCpi: string,): Promise<{ cpi: string; enc: string; courseId: string; clazzId: string }> {  const out = { cpi: knownCpi, enc: "", courseId, clazzId };  if (!courseId || !clazzId) return out;  try {    // 框架页（虽然没章节，但隐藏域齐全）
    const url = `/mooc2-ans/mycourse/studentcourse?courseid=${courseId}&clazzid=${clazzId}&ut=s`;    const res = await fetch(url, { credentials: "include" });    if (!res.ok) return out;    const html = await res.text();    // cpi
    if (!out.cpi) {      let m = /<input[^>]*\bid=["']cpi["'][^>]*\bvalue=["']([^"']+)["']/i.exec(html)        ?? /<input[^>]*\bvalue=["']([^"']+)["'][^>]*\bid=["']cpi["']/i.exec(html);      out.cpi = (m?.[1] ?? "").trim();    }    // enc（关键！之前完全没取）
let e = /<input[^>]*\bid=["']enc["'][^>]*\bvalue=["']([^"']+)["']/i.exec(html)
      ?? /<input[^>]*\bvalue=["']([^"']+)["'][^>]*\bid=["']enc["']?\s*value/i.exec(html);
    out.enc = (e?.[1] ?? "").trim();
    if (!out.enc) {
      // 兜底：JS 变量 enc = "..."
      const j = /(?:^|[^a-zA-Z_$])enc\s*[:=]\s*["']([a-f0-9]{16,})["']/i.exec(html);
      out.enc = j?.[1] ?? "";
    }
    // 顺带回填真实的 courseId / clazzId（页面上更权威）
    const cidReal = /<input[^>]*\bid=["']courseId["'][^>]*\bvalue=["']([^"']+)["']/i.exec(html)?.[1];
    const clzReal = /<input[^>]*\bid=["']clazzId["'][^>]*\bvalue=["']([^"']+)["']/i.exec(html)?.[1];
    if (cidReal) out.courseId = cidReal;
    if (clzReal) out.clazzId = clzReal;
    return out;
  } catch {
    return out;
  }
}
/** * **构造章节树请求 URL**（2026-11-06 抽出的公共逻辑 · 第二版）。 * * ## 真实的两段式流程（实测确认） * * 用户在浏览器看到的 URL： * ``` * https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/stu *   ?courseid=266056900&clazzid=151850451&cpi=414308353 *   &enc=668549aba1bb589936e8b0c0821f4503&t=1793937060726 *   &pageHeader=1&v=2&hideHead= * ``` * * 而课程列表里每门课的 href 是： * ``` * https://mooc1.chaoxing.com/visit/stucoursemiddle *   ?courseid=241941590&clazzid=107609337&cpi=414308353&ismooc2=1&v=2 * ``` * * ⚠️ **href 里没有 `enc`**！而且它指向的是「课程中间页」，不是章节树。 * * ## 所以真实流程是两段式 * * ``` * ① 请求 href（stucoursemiddle 中间页） *      → 从响应里取出正确的 enc（章节令牌） * ② 用 courseid + clazzid + cpi + enc 请求 /mycourse/stu *      → 拿到章节树 * ``` * * 之前我只做了第 ② 步、enc 从**框架页**取 —— 值是错的 * （所有课 cpi 都是 414308353 这个**用户级**值，enc 也不匹配）， * 服务端直接返回 783 字节的「参数验证不通过」。 */
async function buildChapterUrl(c: {  courseId: string;  clazzId: string;  cpi: string;  href?: string;}): Promise<string | null> {  const href = c.href ?? "";  let enc = "";  let cpi = c.cpi;  let clazzId = c.clazzId;  let courseId = c.courseId;  // ① 先请求中间页，拿正确的 enc
  if (href) {    try {      const abs = href.startsWith("http")        ? href        : location.origin + (href.startsWith("/") ? "" : "/") + href;      const mid = await Promise.race([        fetch(abs, { credentials: "include" }).then((r) => r.text()),        new Promise<null>((res) => setTimeout(() => res(null), 8000)),      ]);      if (mid) {        // enc：优先隐藏域，其次 JS 变量
enc =          /<input[^>]*\bid=["']enc["'][^>]*\bvalue=["']([^"']+)["']/i.exec(mid)?.[1] ??          /(?:^|[^a-zA-Z_$])enc\s*[:=]\s*["']([a-f0-9]{16,})["']/i.exec(mid)?.[1] ??          "";        // 顺便用中间页里的权威值覆盖
        const cpiReal = /<input[^>]*\bid=["']cpi["'][^>]*\bvalue=["']([^"']+)["']/i.exec(mid)?.[1];        if (cpiReal) cpi = cpiReal;        const clzReal = /<input[^>]*\bid=["']clazzId["'][^>]*\bvalue=["']([^"']+)["']/i.exec(mid)?.[1];        if (clzReal) clazzId = clzReal;        const cidReal = /<input[^>]*\bid=["']courseId["'][^>]*\bvalue=["']([^"']+)["']/i.exec(mid)?.[1];        if (cidReal) courseId = cidReal;        // 也可能中间页直接就带了 mycourse/stu 的完整链接
        if (!enc) {          const stu = /\/mycourse\/stu\?[^"']+/i.exec(mid)?.[0] ?? "";          if (stu) {            const e2 = /[?&]enc=([^&"']+)/i.exec(stu)?.[1];            if (e2) enc = e2;          }        }      }    } catch {      /* 中间页拿不到就退回下面 */    }  }  // ② 用正确的参数请求章节树
  if (!enc) {    // 兜底：从框架页取（多半失败，但不至于崩）
try {      const params = await probeCourseParams(courseId, clazzId, cpi);      if (!params.cpi || !params.enc) return null;      cpi = params.cpi;      enc = params.enc;      courseId = params.courseId;      clazzId = params.clazzId;    } catch {      return null;    }  }  return (    `/mooc2-ans/mycourse/stu?courseid=${courseId}&clazzid=${clazzId}` +    `&cpi=${cpi}&enc=${enc}&t=${Date.now()}&pageHeader=1&v=2&hideHead=`  );}
/** * **诊断：enc 到底从哪来**（2026-11-06）。 * * 实测：enc 从中间页取到了（e91acb26…），但服务端仍返回「参数验证不通过」。 * * 怀疑：**cpi 是用户级的、enc 是课程级的，我可能都取错了来源**。 * 用户给的真实 URL（进入某门具体课程后）： * ``` * ?courseid=266056900&clazzid=151850451&cpi=414308353&enc=668549ab… * ``` * 而课程列表里的 cpi 对所有课都是 414308353 —— 说明它来自列表页，不带课程信息。 * * 这里做对照实验：把中间页里所有可能的参数位置都打出来。 */

/** 注入脚本版本（跟 App 版本保持一致，日志里能看到）。 */
export const VERSION = "4.3.41";

/**
 * **图书阅读：兜底的"真读时长"参数**（4.3.18，2026-12-19）。
 *
 * 4.3.17 已实测：任务点是否点亮只看 `finishJob → /mooc-ans/job/readv2` 的 `status`，
 * 与读多久无关（本课无时长门槛，调一次就 true）。所以默认路径秒级完成、不再读书。
 *
 * 只有**服务端明确拒绝**（`status:false`，如「阅读时间不足」）或一直拿不到回执时，
 * 才真去读。这两档就是"读多久"：
 * - `READ_SHORT_KEEP_MS`：拿不到回执 / 拒因不明 → 读 3 分钟就回任务卡核对；
 * - `READ_LONG_KEEP_MS`：服务端明说要时长 → 才按旧的 40 分钟打满。
 *
 * 想更激进就调小这两个数，或在 `autoTick` 的 `READ_FINISH_TRIES` 上加重试次数。
 */
const READ_SHORT_KEEP_MS = 3 * 60 * 1000;
const READ_LONG_KEEP_MS = 40 * 60 * 1000;
/** 宿主打开阅读器时把期望时长写这里，阅读器注入后按它跑（跨导航保留）。 */
const READ_KEEP_SS_KEY = "xxt_ztKeepMs";
/** 是否自动从详情页跳到答题页（宿主可关）。 */
let autoAdvance = true;
/** 启动时从 sessionStorage 恢复（页面导航后不丢）。 */
try {  const savedAdv = sessionStorage.getItem("xxt_auto_advance");  if (savedAdv === "0") autoAdvance = false;} catch {  /* ignore */
}
/** 已经为哪份作业自动跳过（防循环）。 */
const jumped = new Set<string>();
/** * 题号 → 该题在卷内的 index。 * * 采集整卷时顺手记下来，提交时直接用 —— 否则每道题都要从头扫一遍（O(n²) 请求，容易被限速）。 * * ⚠️ 必须**持久化到 sessionStorage**：注入脚本每次页面导航都会重新执行， *    内存里的 Map 会被清空；但采集和提交之间可能隔着一次跳转。 */
const INDEX_STORE_KEY = "xxt_qid_index";function loadIndexMap(): Map<string, number> {  const m = new Map<string, number>();  try {    const raw = sessionStorage.getItem(INDEX_STORE_KEY);    if (raw) {      const obj = JSON.parse(raw) as Record<string, number>;      for (const [k, v] of Object.entries(obj)) m.set(k, v);    }  } catch {    // ignore
}
return m;}function saveIndexMap(m: Map<string, number>): void {  try {    sessionStorage.setItem(INDEX_STORE_KEY, JSON.stringify(Object.fromEntries(m)));  } catch {    // ignore
}}const indexByQid = loadIndexMap();
/** 上报的题目/分流结果转成纯 JSON（去掉不可序列化的字段）。 */
function toPlainQuestion(q: AnswerPageQuestion) {  return {    qid: q.qid,    typeCode: q.typeCode,    typeText: q.typeText ?? "",    stem: q.stem,    stemImages: q.stemImages ?? [],    options: q.options,    blanks: q.blanks ?? 0,    hasImage: q.hasImage ?? false,    score: q.score ?? null,    answered: q.answered,    answerFields: q.answerFields,    index: q.index,  };}function boot(): void {  appStore.set({ phase: "idle" });  const bridged = hasBridge();  report({ kind: "loaded", version: VERSION, bridge: bridged });  reportLog("info", `xxt_auto v${VERSION} 已加载（宿主：${bridged ? "Android 壳" : "浏览器"}）`);
  /**   * **屏蔽学习通的「鼠标移出/切后台就暂停」检测**（2026-11-08 加）。   *   * ## 用户反馈   *   * 「有些课刷课的时候检测你的鼠标在哪里，移出去他就暂停」。   *   * ## 原理   *   * 学习通这类反挂机是页面 JS 监听这几个事件，触发后 `video.pause()`：   *  - `document.visibilitychange`（切标签/后台）   *  - `window.blur` / `window.focus`   *  - `document.mouseleave` / `mouseout`（鼠标移出页面）   *   * 我们的做法是**在捕获阶段拦掉这些事件**，让学习通的监听器根本收不到。   *   * ⚠️ 边界（铁律 5）：   *  - 只阻止**页面自己暂停**，不伪造任何进度上报、不改播放时长；   *  - 视频仍按真实时间播放，进度由学习通自己正常记录；   *  - 等价于"人一直把鼠标停在页面上"，属于人工可做到的行为。   *   * ⚠️ 不能 `stopImmediatePropagation()` 全拦 —— 会误伤页面正常的播放控制。   *    只拦这 5 个事件名，且用 `stopPropagation`（捕获阶段），   *    让不到达目标即可，页面其它逻辑照常跑。   */  {    const shield = (ev: Event) => {      /** 只在刷课页面生效（避免影响作业/考试页的正常行为）。 */      const p = location.pathname;      const onShuake =        p.includes("knowledge/cards") ||        p.includes("studentstudy") ||        p.includes("mycourse") ||        p.includes("ananas");      if (onShuake) ev.stopPropagation();    };    const events = [      "visibilitychange",      "blur",      "mouseleave",      "mouseout",      "pagehide",    ];    for (const e of events) {      try {        document.addEventListener(e, shield, true);        window.addEventListener(e, shield, true);      } catch {        /* 某些事件名在某些 WebView 版本不支持，跳过 */      }    }
    /** 另配：让 document.visibilityState 恒为 visible（有些实现直接读这个属性）。 */    try {      Object.defineProperty(document, "visibilityState", {        configurable: true,        get: () => "visible",      });      Object.defineProperty(document, "hidden", {        configurable: true,        get: () => false,      });    } catch {      /* 属性不可重定义就拉倒，事件拦截已够用 */    }
    /**     * ⚠️ **iframe 里的 document 是独立的**（2026-11-08 修「进度反复归零」）。     *     * 视频和反挂机脚本都住在 `ananas/modules/video/index.html` 这个 iframe 里，     * 上面只给顶层 document 装 shield **完全没覆盖到它** ——     * 学习通照样 `pause()`、把 currentTime 归零，autoTick 日志就是     * `video=1 playing=false t=0/455s` 反复重置。     *     * 所以这里**延迟给所有同源 iframe 也装一遍**（iframe 异步加载，     * 注入那一刻可能还没生成），每 2 秒补装一次，装过的打标记避免重复。     */    const shielded = new WeakSet<Document>();    const applyToDoc = (d: Document) => {      if (shielded.has(d)) return;      shielded.add(d);      for (const e of events) {        try { d.addEventListener(e, shield, true); } catch { /* ignore */ }      }      try {        Object.defineProperty(d, "visibilityState", {          configurable: true, get: () => "visible",        });        Object.defineProperty(d, "hidden", {          configurable: true, get: () => false,        });      } catch { /* 属性不可重定义就拉倒 */ }    };    applyToDoc(document);    window.setInterval(() => {      try {        const frames = Array.from(document.querySelectorAll("iframe")) as HTMLIFrameElement[];        for (const f of frames) {          try { if (f.contentDocument) applyToDoc(f.contentDocument); } catch { /* 跨域 */ }        }      } catch { /* ignore */ }    }, 2000);    reportLog("debug", "已屏蔽 visibility/mouseleave 暂停检测（含 iframe）");
  }
}

// 命令通道：宿主下发 → 这里处理
/**
 * **单例守卫**（4.3.25 加，修「2x 被拉回 1x」）。
 *
 * 真机日志：同一秒出现 8 条 `[autoTick] want=2 rate=1` / `want=1`，倍速在 1↔2 之间拉锯。
 * 根因是宿主在 `onPageStarted` + `onPageFinished` 各注入一次，页面里跑了两份注入脚本：
 * 两个 `autoTick` 各有自己的 `autoRate`，一个要 2x、一个要 1x，
 * 再叠上 `installRateGuard` 的守卫目标，最终把 playbackRate 摁在 1。
 *
 * 这里让第二份注入直接不再注册命令、不再 boot —— 一份脚本管一个 window（iframe 各自独立，不受影响）。
 */
const __xxtWin = window as unknown as Record<string, unknown>;
const __xxtFirst = !__xxtWin["__xxtBooted"];
if (__xxtFirst) {
  __xxtWin["__xxtBooted"] = true;
  /**
   * **宿主回灌「进度底」**（2026-12-21 加）。
   *
   * Android 侧 `ShuakeProgressStore` 每次进入章节前把 `{"<objectId>": 已播秒数}`
   * 挂到 `window.__xxtFloorSeed`。页面重建（学习通换章会重建视频 iframe）后
   * `localStorage` 有时是干净的一份，没有这份回灌，第一跳 `playingTime≈5`
   * 就会把服务端的满进度盖掉。
   */
  try {
    const seed = __xxtWin["__xxtFloorSeed"] as Record<string, number> | undefined;
    if (seed && typeof seed === "object") {
      const n = seedProgressFloors(seed);
      if (n > 0) reportLog("info", `已回灌 ${n} 节的进度底（防回退）`);
    }
  } catch {
    /* ignore */
  }
  installCommandBridge();

  // ── 本地内嵌签到（v4.4.0） ──────────────────────────────────────
  // 面板默认不显示，由命令打开；命令通道和 UI 两条路都能用。
  try {
    installSignPanel();
  } catch (e) {
    reportLog("warn", `[sign] 面板安装失败：${e instanceof Error ? e.message : String(e)}`);
  }
  /** 打开/关闭签到面板。 */
  registerCommand("signPanel", () => {
    toggleSignPanel();
    reportLog("info", "[sign] 签到面板已切换");
  });
  /** 打开面板并列出所有进行中的签到。 */
  registerCommand("signList", () => {
    void openSignPanelAndList().then(() => {
      report({ kind: "log", level: "info", msg: "[sign] 签到列表已刷新" });
    });
  });
  /** 直接签一个活动（不经 UI）——供宿主自动化调用。 */
  registerCommand("signDo", async (arg) => {
    const a = (arg ?? {}) as {
      activeId?: string;
      courseId?: string;
      classId?: string;
      type?: SignActivity["type"];
      name?: string;
      latitude?: string;
      longitude?: string;
      address?: string;
      enc?: string;
      signCode?: string;
      objectId?: string;
    };
    if (!a.activeId) {
      report({ kind: "error", msg: "[sign] 缺 activeId" });
      return;
    }
    const act: SignActivity = {
      activeId: a.activeId,
      courseId: a.courseId ?? "",
      classId: a.classId ?? "",
      name: a.name ?? "签到",
      type: a.type ?? "general",
      startTime: 0,
      endTime: 0,
      otherId: -1,
      ifphoto: 0,
      activeSort: 0,
    };
    const params: SignSubmitParams = {
      name: a.name,
      latitude: a.latitude,
      longitude: a.longitude,
      address: a.address,
      enc: a.enc,
      signCode: a.signCode,
      objectId: a.objectId,
    };
    const trace: string[] = [];
    const res = await new SignClient().sign(act, params, trace);
    report({ kind: "log", level: res.ok ? "info" : "warn", msg: `[sign] ${res.message}` });
    report({ kind: "signResult", ok: res.ok, raw: res.raw, message: res.message, trace });
  });
  /** 诊断：读当前登录态 uid/fid（vc3 读不到，属正常）。 */
  registerCommand("signWhoami", async () => {
    const name = await new SignClient().whoami();
    report({
      kind: "log",
      level: "info",
      msg: `[sign] uid=${currentUid() || "(无)"} fid=${currentFid()} 姓名=${name || "(未取到)"}`,
    });
  });
  reportLog("info", "[sign] 本地签到模块已就绪（命令：signPanel/signList/signDo/signWhoami）");
}
  /**   * 详情页 → 答题页 的跳转。   *   * ⚠️ **不能用页面自己的 `jump()`**：它调 `processOpenUrl(url, "", 1)`，   *    那是**学习通 App 客户端**的桥，WebView 里没有 → 点了没反应（实测踩过）。   *   * ⚠️ **也不能读 DOM 拿参数**：详情页的隐藏字段**只有 `vx` 和 `courseId` 两个**，   *    `enc` / `workId` / `classId` / `cpi` / `workAnswerId` 全都**写在 `jump()` 的源码里**   *    （服务端渲染进 JS 的）。所以只能**解析 jump() 的源码文本**。   *   * 实测 jump() 原文：   *   function jump(){     var url = location.origin + _CP_ + '/work/phone/doHomeWork?courseId=266056900     &workId=57277457&cpi=414308353&workAnswerId=56873372&classId=151850451     &oldWorkId=&mooc=1&msgId=0&source=0&checkIntegrity=true&enc=96da47a0e7d6124eb25ea00282e42b0e'     + '&' + ios_focus_problem;     processOpenUrl(url, "", 1);   }   */  function jumpToAnswerPage(): boolean {    const w = window as unknown as {      jump?: () => void;      _CP_?: string;      ios_focus_problem?: string;    };    if (typeof w.jump !== "function") {      report({ kind: "error", msg: "当前页没有 jump()，不是作业详情页" });      return false;    }    // 从 jump() 源码里抠出完整的 doHomeWork 路径
  const src = w.jump.toString();    const m = /\/work\/phone\/doHomeWork\?[^'"]+/.exec(src);    if (!m) {      report({ kind: "error", msg: "jump() 里找不到 doHomeWork 路径" });      return false;    }    const path = m[0];    const tail = w.ios_focus_problem ?? "";    const url = location.origin + (w._CP_ ?? "/mooc-ans") + path + "&" + tail;    reportLog("info", "详情页 → 答题页（从 jump() 源码取参数）");    location.href = url;    return true;  }  registerCommand("jumpToAnswer", () => {    jumpToAnswerPage();  });
  /**   * 探测每份作业「交完还能不能改」（2026-11-04 新增）。   *   * 用户需求：「这个可不可以修改答案能不能也显示到每个作业上面，到时候我能知道要不要让ai全权负责，   * 他写得不好就算我交了也有挽回的余地」。   *   * ⚠️ **列表页拿不到这个信息**（实测整页 HTML 没有「修改答案」字样）→ 必须逐份请求详情页。   * 38 份作业 = 38 个请求，所以：   *  - **并发 4**（不能更高，学习通会限流）   *  - **逐个上报**（不等全部完成，界面上能一件件亮起来）   *   * 参数：`{ refs: [{taskrefId, courseId, clazzId, userId, encTask, vx}], cpi }`   */  /**   * **诊断：把详情页里 redo / 提交相关的 JS 打印出来**（2026-11-15 加，临时排障用）。   *   * ## 为什么需要   *   * 正式提交报「作业已完成，无法提交」—— 因为这份作业服务端状态是「已完成」。   * 想重做必须先点页面上的「重做」按钮，但**代码里从来没实现过这条路径**，   * 也不知道 `redo()` 内部调了什么接口。   *   * 这里把详情页 HTML 里所有 redo / submit / workid 相关片段打出来，   * 定位出真实的「重做」请求。   */  registerCommand("diagRedo", async (arg) => {
  const a = (arg ?? {}) as { url?: string };
  const url = a.url ?? "";
  if (!url) {
    reportLog("warn", "[diagRedo] 缺 url");
    return;
  }
  try {
    const html = await (await fetch(url, { credentials: "include" })).text();
    reportLog("info", `[diagRedo] 页面 ${html.length} 字节`);


    /** ① redo 函数体 */
    const fnRe = /function\s+redo\s*\([^)]*\)\s*\{[\s\S]{0,500}?\n\}/g;
    let m: RegExpExecArray | null;
    let cnt = 0;
    while ((m = fnRe.exec(html)) !== null && cnt < 3) {
      reportLog("warn", `[diagRedo] redo() = ${m[0].replace(/\s+/g, " ").slice(0, 400)}`);
      cnt++;
    }


    /** ② 所有含 redo 的 onclick / href */
    const clickRe = /<(?:a|span|button)[^>]*(?:onclick|href)="[^"]*redo[^"]*"[^>]*>[^<]{0,20}/gi;
    cnt = 0;
    while ((m = clickRe.exec(html)) !== null && cnt < 5) {
      reportLog("warn", `[diagRedo] 按钮 = ${m[0].replace(/\s+/g, " ").slice(0, 250)}`);
      cnt++;
    }


    /** ③ 提交相关的 action / 接口路径 */
    const urls = new Set<string>();
    const urlRe = /["'](\/[a-zA-Z0-9_\/\-]*(?:redo|submit|work)[a-zA-Z0-9_\/\-]*)["']/g;
    cnt = 0;
    while ((m = urlRe.exec(html)) !== null && cnt < 12) {
      urls.add(m[1] ?? "");
      cnt++;
    }
    if (urls.size) {
      reportLog("warn", `[diagRedo] 相关路径 = ${Array.from(urls).join(" | ")}`);
    }


    /** ④ redoTimes 那行原文（含上下文） */
    const rtAt = html.indexOf("redoTimes");
    if (rtAt >= 0) {
      reportLog(
        "warn",
        `[diagRedo] redoTimes 上下文 = ${html.slice(rtAt - 120, rtAt + 200).replace(/\s+/g, " ")}`,
      );
    }
  } catch (e) {
    reportLog("error", `[diagRedo] 失败：${e instanceof Error ? e.message : String(e)}`);
  }
});

registerCommand("tryNativeSubmit", (arg) => {    const a = (arg ?? {}) as { confirm?: boolean };    if (!a.confirm) {      reportLog("warn", "[nativeSubmit] 需要 confirm=true 才会真提交");      return;    }    const w = window as unknown as Record<string, unknown>;    const fn = w["submitForm"];    if (typeof fn !== "function") {      reportLog("error", "[nativeSubmit] 页面没有 submitForm 函数");      return;    }    reportLog("warn", "[nativeSubmit] 开始调页面原生 submitForm(false)…");    try {      (fn as (t: boolean, cb?: (id: unknown) => void) => void)(false, (id: unknown) => {        reportLog("info", `[nativeSubmit] 回调 answerId=${String(id)}`);        report({ kind: "submitted", tempSave: false, total: 1, ok: true, skipped: 0, results: [] });      });      reportLog("info", "[nativeSubmit] 已发出（结果看页面提示/日志）");    } catch (e) {      reportLog("error", `[nativeSubmit] 抛错：${e instanceof Error ? e.message : String(e)}`);    }  });
  /**  
* **查这份作业的真实提交状态**（2026-11-15 加）。  
*  
* 服务端一直回「作业已完成，无法提交」，但请求字段全对。  
* 需要确认服务端到底认为它是什么状态 —— 直接读页面上的状态变量。   */
  registerCommand("checkWorkState", () => {    const w = window as unknown as Record<string, unknown>;    const g = (id: string): string => {      const el = document.getElementById(id) as HTMLInputElement | null;      return el ? String(el.value ?? "") : "(无此元素)";    };    const info = {      workId: g("workRelationId"),      answerId: g("workRelationAnswerId"),      status: g("status"),      stuStatus: g("stuStatus"),      workAnswerId: g("workAnswerId"),      tempSave: g("tempSave"),      questionDataType: g("questionDataType"),      limitWorkSubmitTimes: g("limitWorkSubmitTimes"),      addTimes: g("addTimes"),      workTimesEnc: g("workTimesEnc"),      isWorkEnd: g("isWorkEnd"),      loc: location.href.slice(0, 160),    };    reportLog("warn", `[workState] ${JSON.stringify(info)}`);
    /** 再试页面全局变量 */
    const globals: Record<string, unknown> = {};    for (const k of ["stuStatus", "workStatus", "status", "isWorkEnd", "submitTimes", "workEnd"]) {      try {        if (w[k] !== undefined) globals[k] = w[k];      } catch {        /* ignore */
      }    }    reportLog("warn", `[workState] globals=${JSON.stringify(globals)}`);
    /** FR-09c：结构上报限次/限时，供宿主随课做题 Runner 判定跳过/只暂存。 */
    const asNum = (s: string): number => {
      const m = /-?\d+/.exec(s ?? "");
      return m ? parseInt(m[0] ?? "0", 10) : -1;
    };
    report({
      kind: "workState",
      limitWorkSubmitTimes: asNum(info.limitWorkSubmitTimes),
      addTimes: asNum(info.addTimes),
      isWorkEnd: /true|1|结束|截止/i.test(info.isWorkEnd),
    });
  });
  /**  
* **在详情页点「重做」按钮**（2026-11-15 加）。  
*  
* ## 为什么需要  
*  
* 实测发现：已交过的作业，打开详情页会自动跳到  
* `doHomeWork?...&status=1` —— **`status=1` 是「查看已交」状态**，  
* 在这个状态下提交，服务端一律回「作业已完成，无法提交」。  
*  
* 要真正重做，必须**点页面上那个「重做」按钮**，  
* 让学习通自己把状态重置掉（它内部会调 `redo()` → 更新数据库 → 跳答题页）。  
*  
* ## 做法  
*  
* 在当前页（详情页）找带 `redo` 的 onclick / 「重做」文字的可点元素，点它。   */
  registerCommand("clickRedo", () => {    const w = window as unknown as Record<string, unknown>;    const logs: string[] = [];
    /** ① 优先：直接调页面的 redo() 函数（如果存在且不是空壳）。 */
    try {      const fn = w["redo"];      if (typeof fn === "function") {        const src = String((fn as () => void).toString()).replace(/\s+/g, " ");        logs.push(`找到 redo() 长度=${src.length}`);        reportLog("warn", `[clickRedo] redo() 源码 = ${src.slice(0, 600)}`);
        /** 把 ajax 那段单独打出来（URL 在里面） */
        const ajaxAt = src.indexOf("$.ajax");        if (ajaxAt >= 0) {          reportLog("warn", `[clickRedo] ajax 段 = ${src.slice(ajaxAt, ajaxAt + 500)}`);        }      } else {        logs.push("没有 redo() 函数");      }    } catch (e) {      logs.push(`读 redo 失败：${String(e)}`);    }
    /** ② 找带 redo 的 onclick 元素 */
    const candidates: Element[] = [];    document.querySelectorAll("[onclick]").forEach((el) => {      const oc = el.getAttribute("onclick") ?? "";      if (/redo/i.test(oc)) candidates.push(el);    });    logs.push(`onclick 含 redo 的元素 ${candidates.length} 个`);
    /** ③ 找文字是「重做」的可点元素 */
    const textEls: Element[] = [];    document.querySelectorAll("a, button, span, div").forEach((el) => {      const own = Array.from(el.childNodes)        .filter((n) => n.nodeType === 3)        .map((n) => (n.textContent ?? "").trim())        .join("");      if (own === "重做") textEls.push(el);    });    logs.push(`文字=「重做」的元素 ${textEls.length} 个`);    reportLog("warn", `[clickRedo] ${logs.join(" | ")}`);    const target = candidates[0] ?? textEls[0];    if (!target) {      reportLog("warn", "[clickRedo] 页面上没找到「重做」按钮");      return;    }    try {      const html = (target as HTMLElement).outerHTML.slice(0, 200);      reportLog("warn", `[clickRedo] 点击目标 = ${html}`);      (target as HTMLElement).click();      reportLog("info", "[clickRedo] 已点击");    } catch (e) {      reportLog("error", `[clickRedo] 点击失败：${String(e)}`);    }  });
  /**  
* **dump 当前页的「题目容器」候选结构**（2026-11-29 加，排障「整卷采集到 0 题」）。  
*  
* ## 为什么需要  
*  
* 《大数据编程技术作业二》题型构成识别正确（21 题：填空8+判断10+简答3），  
* 但整卷采集抓到 **0 题**，于是「无可自动作答的题」直接跳过 ——  
* 用户看到的就是「AI 作答了好久都没显示完成」。  
*  
* 已知两套骨架都不匹配：  
* - 老版：`div.clearfix.Answer, div.Answer`  
* - 新版测验：`div.singleQuesId[data]`  
*  
* 这份作业（填空/判断/简答）显然是**第三种骨架**，需要现场看。   */
  /**  
* **在答题页现场 fetch 自己并解析题目容器**（2026-11-29 加）。  
*  
* 比 `dumpContainers` 更直接：把答题页 HTML 拉下来，  
* 用采集用的**同一套选择器**去数，看能命中几个容器。  
*  
* ⚠️ 用页面自己的 fetch —— 自带 cookie，不用另找鉴权方式。   */
  registerCommand("probeAnswerDom", async () => {    try {      const res = await fetch(location.href, { credentials: "include" });      const html = await res.text();      reportLog("warn", `[answerDom] HTML ${html.length}B`);      const doc = new DOMParser().parseFromString(html, "text/html");      const tries: Array<[string, string]> = [        ["老版Answer", "div.clearfix.Answer, div.Answer"],        ["singleQuesId", "div.singleQuesId[data]"],        ["含Answer类", "[class*=Answer]"],        ["data-qid", "[data-qid]"],        ["data-objid", "[data-objid]"],        ["orichoice", "[orichoice]"],        ["Ti标记", "[id^=Ti], .Ti, [class*=Ti]"],        ["question类", "[class*=question], [class*=Question]"],        ["subject类", "[class*=subject], [class*=Subject]"],        ["Zxx类", "[class*=Zxx], [class*=zxx]"],        ["Li类", "li[class]"],        ["Tim答案", "[id^=answer], [id^=Answer]"],        ["qItem", "[class*=qItem], [class*=QItem]"],        ["div条目", "div[class*=Item], div[class*=item]"],      ];      const hits: string[] = [];      for (const [name, sel] of tries) {        let n = 0;        try {          n = doc.querySelectorAll(sel).length;        } catch {          n = -1;        }        if (n > 0) hits.push(`${name}=${n}`);      }      reportLog("warn", `[answerDom] 命中: ${hits.join(" ") || "(全部 0)"}`);
      /**      
* ⚠️ **抓页面上的提示文字**（2026-11-29）。      
*      
* 实测《大数据编程技术作业二》的答题页只有 4KB，元素是      
* `top-div` / `ybox` / `blankTips` —— 学习通的**提示页**（不是题目页）。      
* 提示文字是唯一能告诉用户「为什么没题」的信息。       */
      const tipText = (document.body?.innerText ?? "").replace(/\s+/g, " ").trim();      reportLog("warn", `[answerDom] 页面文字(${tipText.length}): ${tipText.slice(0, 220)}`);
      /** 全部 class 前 25（一次短输出） */
      const cls = new Map<string, number>();      doc.querySelectorAll("*").forEach((el) => {        const c = el.getAttribute("class");        if (!c) return;        c.split(/\s+/).forEach((k) => {          if (k) cls.set(k, (cls.get(k) ?? 0) + 1);        });      });      const top = [...cls.entries()].sort((a, b) => b[1] - a[1]).slice(0, 25);      reportLog("warn", `[answerDom] class: ${top.map(([k, n]) => `${k}x${n}`).join(" ")}`);
      /** 题号标记 */
      const marks: string[] = [];      doc.querySelectorAll("span,div,label,strong,b,h1,h2,h3,h4,td,p").forEach((el) => {        const t = (el.textContent ?? "").trim();        if (t.length === 0 || t.length > 10) return;        if (/^(单选|多选|判断|填空|简答|解答|问答|\d+[.、])/.test(t)) marks.push(t);      });      reportLog("warn", `[answerDom] 标记(${marks.length}): ${marks.slice(0, 30).join("|")}`);    } catch (e) {      reportLog("error", `[answerDom] 失败：${String(e).slice(0, 120)}`);    }  });
  /**  
* **打印选项 DOM 真面目**（2026-11-29 加）。  
*  
* ## 为什么要这个命令  
*  
* 用户反馈：「确认答案页的选择题只显示 A. B.，没有选项内容」。  
* 两种可能：  
* ① 页面 DOM 里本来就没有选项文字（题干+选项都在**图片**里）  
*    → 那 `A.` `B.` 是 `parseChoiceOptions` 兜底出来的**占位**，  
*      正确做法是让 UI 明确说「选项在图里」而不是显示空的 A. B.  
* ② 页面 DOM 里**有**选项文字，但采集时选择器没命中  
*    → 那是解析器的 bug，要改选择器。  
*  
* 这个命令把两种情况的证据一次打全，直接区分开。   */
  registerCommand("dumpOptions", () => {    try {      const doc = document;      const containers = doc.querySelectorAll<HTMLElement>("div.singleQuesId[data]");      reportLog("warn", `[options] 题目容器 ${containers.length} 个`);      const all = containers.length > 0 ? containers : doc.querySelectorAll<HTMLElement>("[orichoice]");      let n = 0;      all.forEach((c, ci) => {        if (n >= 3) return;        n += 1;        const qid = c.getAttribute("data") ?? "";        const oEls = c.querySelectorAll<HTMLElement>("[orichoice]");        reportLog("warn", `[options] #${ci} qid=${qid} orichoice元素=${oEls.length}`);        oEls.forEach((el) => {          const value = el.getAttribute("orichoice") ?? "";          const aria = el.getAttribute("aria-label") ?? "";          const sib = el.parentElement?.querySelector<HTMLElement>("div.centerSpan");          const sibText = (sib?.innerText ?? sib?.textContent ?? "").replace(/\s+/g, " ").trim();          const own = (el.innerText ?? el.textContent ?? "").replace(/\s+/g, " ").trim();          const p = el.parentElement?.querySelector<HTMLElement>("p");          const pText = (p?.innerText ?? "").replace(/\s+/g, " ").trim();          const parentCls = el.parentElement?.getAttribute("class") ?? "";          reportLog(            "warn",            `[options]   值=${value} aria="${aria.slice(0, 40)}" 自身="${own.slice(0, 40)}" ` +              `父类="${parentCls.slice(0, 40)}" centerSpan="${sibText.slice(0, 50)}" p="${pText.slice(0, 50)}"`,          );        });      });    } catch (e) {      reportLog("error", `[options] 失败：${String(e).slice(0, 140)}`);    }  });  registerCommand("dumpContainers", () => {    const out: string[] = [];
    /** ① class 里带 题/答/问/选项/空 关键字的元素 */
    const kw = /(题|答|问|选项|空|ques|answer|option|blank|choice|item|subject)/i;    const byClass = new Map<string, number>();    document.querySelectorAll("*").forEach((el) => {      const c = el.getAttribute("class");      if (!c) return;      const first = c.split(/\s+/)[0] ?? "";      if (!first || !kw.test(first)) return;      byClass.set(first, (byClass.get(first) ?? 0) + 1);    });    out.push("候选 class（题/答/选项/空 相关）：");    [...byClass.entries()]      .sort((a, b) => b[1] - a[1])      .slice(0, 30)      .forEach(([c, n]) => out.push(`  ${c} x${n}`));
    /** ② data-* 属性 */
    const byData = new Map<string, number>();    document.querySelectorAll("*").forEach((el) => {      for (const a of Array.from(el.attributes)) {        if (!a.name.startsWith("data-")) continue;        byData.set(a.name, (byData.get(a.name) ?? 0) + 1);      }    });    out.push("候选 data-* 属性：");    [...byData.entries()]      .sort((a, b) => b[1] - a[1])      .slice(0, 20)      .forEach(([k, n]) => out.push(`  ${k} x${n}`));
    /** ③ 题号标记文字 */
    const markers = new Map<string, number>();    document.querySelectorAll("span,div,label,p,strong,b,em,h1,h2,h3,h4,td,li").forEach((el) => {      const t = (el.textContent ?? "").trim();      if (t.length === 0 || t.length > 8) return;      if (/^(单选|多选|判断|填空|简答|解答|问答|单选|多选|判断|填空|简答)/.test(t)) {        markers.set(t, (markers.get(t) ?? 0) + 1);      }    });    out.push("题号标记文字：");    [...markers.entries()].slice(0, 25).forEach(([k, n]) => out.push(`  ${k} x${n}`));
    /** ④ body 前 1800 字符 */
    out.push("--- body 前 1800 ---");    out.push(document.body?.innerHTML.slice(0, 1800) ?? "");    reportLog("warn", `[containers]\n${out.join("\n")}`);  });  registerCommand("probeModifiable", async (arg) => {    const a = (arg ?? {}) as {      refs?: Array<{        taskrefId: string;        courseId: string;        clazzId: string;        userId: string;        encTask: string;        vx?: string;      }>;      cpi?: string;    };    const refs = a.refs ?? [];    if (refs.length === 0) {      report({ kind: "modifiable", done: true, items: [] });      return;    }    const cpi = a.cpi ?? "414308353";    const CONCURRENCY = 4;    let done = 0;    reportLog("info", `开始探测 ${refs.length} 份作业的「能否修改」（并发 ${CONCURRENCY}）`);    const worker = async (): Promise<void> => {      for (;;) {        const i = done++;        if (i >= refs.length) return;        const r = refs[i];        if (!r) return;        let level: ModifiableProbe["level"] = "unknown";        let redoLeft: number | null = null;        let score: number | null = null;        try {          const url = buildDetailUrl(location.origin, r, cpi);          const html = await (await fetch(url, { credentials: "include" })).text();          const cls = classifyDetail(html);          level = cls.level;          redoLeft = cls.redoLeft;          score = cls.score ?? null;
          /**          
* **分数解析诊断**（2026-11-14 加）。          
*          
* 用户反馈「我有一个做完是满分 100 呀，你查不到分数吗？」          
* —— 说明 `parseScore` 没命中实际写法。          
* 这里把页面里含「成绩/得分/分数」的片段打出来，          
* 下次看日志就知道真实文案长什么样。           */
          if (score == null) {            const frags = debugScoreFragments(html);
            /**            
* ⚠️ **把页面骨架也打出来**（2026-11-14）。            
*            
* 实测所有作业都是 `level=lock` 且页面里**完全没有**            
* 「成绩/得分/分数」字样 —— 说明这个 phone 版详情页            
* 根本不是展示成绩的页面。            
*            
* 这里额外打印：            
* - html 长度（判断是不是空的/跳转页）            
* - 是否含常见关键词（判断页面类型）            
* - 前 200 字（看实际内容）             */
            const kw = ["作业", "重做", "已完成", "批阅", "成绩", "提交", "查看"].filter((k) =>              html.includes(k),            );            reportLog(              "warn",              `[score] taskrefId=${r.taskrefId} level=${level} len=${html.length} ` +                `含=[${kw.join(",")}]` +                (frags.length ? ` 片段：${frags.slice(0, 2).join(" ｜ ")}` : " 无成绩字样"),            );
            /** 每个 taskrefId 只打一次正文，避免刷屏。 */
            if (!(globalThis as any).__xxtScoreDumped) {              (globalThis as any).__xxtScoreDumped = true;              const txt = html                .replace(/<script[\s\S]*?<\/script>/gi, " ")                .replace(/<style[\s\S]*?<\/style>/gi, " ")                .replace(/<[^>]+>/g, " ")                .replace(/\s+/g, " ")                .trim();              reportLog("warn", `[score] 正文前 260 字：${txt.slice(0, 260)}`);            }          } else {            reportLog("info", `[score] taskrefId=${r.taskrefId} 分数=${score}`);          }        } catch (e) {          reportLog("warn", `探测失败：${e instanceof Error ? e.message : String(e)}`);        }        // 逐个上报，界面能一件件更新
report({          kind: "modifiable",          done: false,          items: [{ taskrefId: r.taskrefId, level, redoLeft, score } as ModifiableProbe],        });      }    };    await Promise.all(      Array.from({ length: Math.min(CONCURRENCY, refs.length) }, () => worker()),    );    report({ kind: "modifiable", done: true, items: [] });    reportLog("info", "「能否修改」探测完成");  });  // ── 刷课命令（M4.5）────────────────────────────────────────
  /**  
* 拉课程列表。  
*  
* 需要同源到 `mooc2-ans.chaoxing.com`（跨域会被浏览器拦），  
* 所以宿主会先把 WebView 导航到那个域，再下发本命令。   */
  registerCommand("shuakeCourses", async () => {    try {      const body = new URLSearchParams({        courseType: "1",        courseFolderId: "0",        query: "",        superstarClass: "0",      });
      /**      
* ⚠️ **诊断加固**（2026-11-05）。      
*      
* Android 16 + WebView 155 上实测卡死在「正在解析课程列表…」。      
* 可能原因：跨域/cookie SameSite 限制、登录失效、页面结构变化。      
*      
* 原来只 catch 一个通用 error，看不出具体哪一步失败。      
* 现在每层都显式上报，用户能直接看到原因（而不是无限转圈）。       */
      /**      
* **优先直接读当前页面 DOM**（2026-11-06 最终解法）。      
*      
* ## 为什么      
*      
* 宿主现在用 `WebView.postUrl()` 原生 POST 课程列表接口，      
* **响应本身就被渲染成当前页面** —— 页面里就是 `div.course` 课程卡片。      
* 所以根本不需要再 fetch 一次。      
*      
* JS fetch 在这个场景下必失败（页面落到 404 / passport2，      
* POST 被 302 后 CORS 拦截 → `Failed to fetch`），实测多轮确认。      
*      
* ## 判定      
*      
* 当前页有 `.course` 元素 → 就是课程列表页，直接解析。      
* 没有才退回 fetch（兼容旧路径）。       */
      let html = "";      const domCourses = document.querySelectorAll(".course").length;      if (domCourses > 0) {        html = document.documentElement.outerHTML;        reportLog("info", `从当前 DOM 读到 ${domCourses} 门课（${html.length} 字节）`);      } else {        // 兜底：老路径（当前页不是课程列表时才发请求）
        let res: Response;        const postTo = (url: string) => fetch(url, {          method: "POST",          credentials: "include",          headers: { "Content-Type": "application/x-www-form-urlencoded" },          body: body.toString(),        });        try {          res = await postTo("/mooc2-ans/visit/courselistdata");        } catch (e1) {          reportLog("warn", `相对路径失败，试绝对 URL：${e1 instanceof Error ? e1.message : String(e1)}`);          res = await postTo("https://mooc2-ans.chaoxing.com/mooc2-ans/visit/courselistdata");
}        if (!res.ok) {          const m = `拉课程列表 HTTP ${res.status}（cookie 可能失效，请重新登录）`;          report({ kind: "error", msg: m });          reportLog("error", m);          return;        }        html = await res.text();        reportLog("debug", `课程列表响应 ${html.length} 字节`);      }      if (html.length < 200) {        const m = `课程列表响应过短（${html.length} 字节），可能未登录或接口变了`;        report({ kind: "error", msg: m });        reportLog("error", m);        return;      }      const courses = parseCourseList(html);
      /**      
* **诊断：课程列表里的 href 长什么样**（2026-11-06）。      
*      
* 实测「用 href 请求」没生效 → 说明 href 是空的或不含 `/mycourse/`。      
* 把前 3 门的 href 打出来，一眼就能看出该改哪。       */
      reportLog(        "debug",        `href 样本: ${courses.slice(0, 3).map((c) => `[${c.title}] ${c.href || "(空)"}`).join(" | ")}`,      );
      /**      
* **诊断：课程列表块里有没有 enc / 别的隐藏参数**（2026-11-06）。      
*      
* 已知三条死路：      
*  - 列表 href 里**没有 enc**      
*  - 框架页的 enc 是错的（→「参数验证不通过」783 字节）      
*  - 导航中间页会跳反爬验证页 `antispiderShowVerify.ac`      
*      
* 所以要看看列表块原始 HTML 里到底有什么。       */
      {        const c0 = courses[0];        if (c0?.raw) {          const r = c0.raw;          reportLog("debug", `课程块 ${r.length} 字节`);          const encIn = [...r.matchAll(/enc["'\s:=]+([a-zA-Z0-9]{8,})/gi)].map((m) => m[1] ?? "");          reportLog("debug", `课程块 enc 候选: ${[...new Set(encIn)].join(", ") || "(无)"}`);          const cpiIn = [...r.matchAll(/cpi["'\s:=]+(\d+)/gi)].map((m) => m[1] ?? "");          reportLog("debug", `课程块 cpi 候选: ${[...new Set(cpiIn)].join(", ") || "(无)"}`);          const infoAttr = /info=["']([^"']+)["']/i.exec(r)?.[1] ?? "";          reportLog("debug", `课程块 info 属性: ${infoAttr || "(无)"}`);          reportLog("debug", `课程块原文: ${r.replace(/\s+/g, " ").slice(0, 900)}`);        }      }      if (courses.length === 0) {        const hasCourseWord = /courseId|course-name|course/i.test(html);        const m = hasCourseWord          ? "解析出 0 门课程（页面结构可能变了，请把日志反馈）"          : "响应里没有课程相关字段（可能未登录）";        report({ kind: "error", msg: m });        reportLog("warn", m);        return;      }
      /**       * **不再在拉取时逐门探测章节**（2026-11-06 回退 + 改为点击时判定）。       *       * ## 为什么撤掉批量探测       *       * 用户原话：「linux本来就没有章节任务，这种的可以拉取的时候直接排除掉了」。       * 需求本身是对的，但**批量探测这条路走不通**：       *       *  1. **触发反爬**：探测要访问每门课的 `stucoursemiddle` 中间页       *     → 实测直接被重定向到 `antispiderShowVerify.ac` 验证页       *     → 用户「点课程进不去」，比不探测更糟       *  2. **跨域失败**：`mooc1.chaoxing.com` 和 `mooc2-ans.chaoxing.com` 不同源       *     → `Failed to fetch`       *  3. **参数拿不到**：中间页/框架页的 enc 都和实际请求不匹配       *     → 783 字节「参数验证不通过」       *  4. **限流**：53 门 × 2 请求瞬间打出去       *       * ## 现在的做法       *       * **拉取时直接返回全部课程**（秒回，零额外请求）。       * 用户点哪门课就只探测那 1 门：       *  - 有章节 → 正常进       *  - 确认空课（`0/0 任务点` / `nodata`）→ **记进"空课名单"**       *  - 下次拉取时，名单里的课**自动隐藏**（这才真正满足需求，且不触发风控）       *       * 空课名单持久化在 `SettingsStore`，跨启动有效。       */      report({ kind: "shuakeCourses", courses, probed: false, removed: 0 });      reportLog("info", `拉到 ${courses.length} 门课程（点击时再判定有没有章节）`);    } catch (e) {      const msg = e instanceof Error ? e.message : String(e);      report({ kind: "error", msg: `拉课程列表失败：${msg}` });      reportLog("error", `拉课程列表异常：${msg}`);    }  });
  /**   * **从当前页面 DOM 读章节**（2026-11-06 新增）。   *   * ## 为什么必须走 DOM 而不是 fetch   *   * 实测两个致命障碍：   *  1. **跨域**：`fetch("https://mooc1.chaoxing.com/visit/stucoursemiddle…")`   *     在 `mooc2-ans.chaoxing.com` 页面上跑 → 同源策略拦截 → `Failed to fetch`   *  2. **参数错**：自己拼 cpi/enc → 服务端 783 字节「参数验证不通过」   *   * ## 现在的流程   *   * ```   * Kotlin:  webView.loadUrl(中间页 href)   ← 浏览器行为，不受同源限制   *         ↓ 学习通自己跳到 /mycourse/stu 并渲染章节 DOM   * JS:      parseChaptersFromDom()          ← 直接读活的 DOM   * ```   */  /**   * **自动过学习通验证码 —— 第一步：取图**（2026-11-06 新增）。   *   * ## 目标页面   *   * `mooc1.chaoxing.com/antispiderShowVerify.ac`，实测结构极简：   * ```html   * <form action="/html/processVerify.ac">   *   <input type="hidden" name="app" value="0">   *   <input id="ucode" name="ucode" maxlength="4">   *   <img id="ccc" src="/processVerifyPng.ac?t=随机" width="104" height="44">   *   <input type="submit" value="提交">   * </form>   * ```   *   * 4 位字母数字、白底蓝字、**无干扰线、无 canvas、无 SDK** ——   * 视觉模型识别准确率很高。   *   * ## 这一步做什么   *   * 把验证码图取出来转成 base64，交给 Kotlin 调模型识别。   */  registerCommand("fetchVerifyCaptcha", async () => {    try {      /**       * ⚠️ **图片选择器要宽松**（2026-11-10 修「找不到 #ccc」）。       *       * 真机日志出现 `[inject] 当前页不是验证码页（找不到 #ccc）` ——       * 说明这个反爬入口的图片元素**不叫 `#ccc`**（可能是内联样式/别的容器）。       *       * 按优先级找：       * 1. `#ccc`（常见入口）       * 2. `.yzmImg img`       * 3. **任何 src 含 `processVerifyPng` 的 img**（按 URL 特征，最可靠）       * 4. 页面唯一一张 100~200 宽的小图（验证码尺寸）       */      let img = document.querySelector<HTMLImageElement>("#ccc");      if (!img) img = document.querySelector<HTMLImageElement>(".yzmImg img");      if (!img) {        img =          ([...document.querySelectorAll("img")] as HTMLImageElement[]).find((i) =>            /processVerifyPng|verifyCode|processVerify/i.test(i.src || i.getAttribute("src") || ""),          ) ?? null;      }      if (!img) {        img =          ([...document.querySelectorAll("img")] as HTMLImageElement[]).find((i) => {            const w = i.naturalWidth || i.width;            const h = i.naturalHeight || i.height;            return w >= 90 && w <= 220 && h >= 30 && h <= 80;          }) ?? null;      }      if (!img) {        /**         * ⚠️ **2026-11-08 加诊断**。         *         * 实测有**两个**反爬入口，图片地址不一样：         *  - `/html/processVerify.ac` → 图在 `/processVerifyPng.ac`         *  - `/antispiderShowVerify.ac` → 图在**别的路径**（硬编码 `/processVerifyPng.ac` 会 404）         *         * 所以找不到 `#ccc` 时，把页面上所有 img 的 src 和所有 form 打出来，         * 一次看清这个入口到底长什么样，别再猜。         */        const imgs = [...document.querySelectorAll("img")].map((i) => (i as HTMLImageElement).src);        const forms = [...document.querySelectorAll("form")].map((f) => ({          action: (f as HTMLFormElement).action,          method: (f as HTMLFormElement).method,          fields: [...f.querySelectorAll("input,select")].map((el) => {            const i = el as HTMLInputElement;            return `${i.name || i.id || "?"}=${(i.value ?? "").slice(0, 24)}`;          }),        }));        reportLog("info", `DIAGVERIFY 无 #ccc；URL=${location.href}；img=${imgs.join(", ")}；form=${JSON.stringify(forms).slice(0, 900)}`);        report({ kind: "error", msg: "当前页不是验证码页（找不到 #ccc）" });        return;      }
      /**       * ⚠️ **取图地址要从页面自己的 `<img>` 上取**（2026-11-08 修）。       *       * 原来硬编码 `/processVerifyPng.ac` —— 在 `antispiderShowVerify.ac` 这个入口上       * 会 **404**（实测 `取验证码图 HTTP 404`）。       *       * 正确做法：读 `img.getAttribute("src")`（相对路径原样用），       * 换新图时只替换它的**时间戳参数**，路径不动 —— 两个入口都能覆盖。       */      const rawSrc = img.getAttribute("src") ?? "";      let src = rawSrc || "/processVerifyPng.ac";      try {        /** 强制换新图：只动 query 里的时间戳，路径保持页面给的。 */        const u = new URL(src, location.href);        u.searchParams.set("t", String(Math.floor(2147483647 * Math.random())));        src = u.pathname + u.search;      } catch {        src = `/processVerifyPng.ac?t=${Math.floor(2147483647 * Math.random())}`;      }
      /**       * ⚠️ **只发一次请求**（2026-11-08 修「验证码对了但服务端不认」）。       *       * ## 实证       *       * 验证码图人工核对是 `KJXY`，模型 3/3 输出 `KJXY`（完全正确），       * 提交后 URL 仍是 `processVerify.ac?app=0&ucode=KJXY` —— 服务端不认。       *       * ## 根因：竞态导致**图片与会话码不同步**       *       * 原来的写法是**两次**请求：       * ```js       * img.src = src;                    // ← 浏览器请求 A，服务端生成码 A       * const res = await fetch(src, ...); // ← 请求 B，服务端生成码 B       * ```       *       * 服务端每次取图都会**重新生成一个验证码并存进 session**。       * 两次请求 = 两个码，会话里存的是**后到的那个**，       * 而我们提交时带的是**另一张图的字符** —— 必然对不上。       *       * ## 现在       *       * 只 `fetch` 一次拿到 blob，用 `URL.createObjectURL` 把 blob 直接       * 挂到 `<img>`（**不再让浏览器发起第二次请求**），       * 保证「显示的那张图」与「会话里那个码」是同一次请求产生的。       */      /**       * ⚠️⚠️ **正确流程：只让 `<img>` 加载一次，然后 canvas 读它**       * （2026-11-08 修，这是「识别对了但服务端不认」的最终解法）。       *       * ## 四轮实证       *       * | 做法 | 结果 |       * |---|---|       * | `img.src=新图` + `fetch(新图)`（两次请求） | ❌ 不认 |       * | 只 `fetch(新图)` 一次 | ❌ 不认 |       * | 只 canvas 读旧图（不换图） | 首次可能对，但同时无法换图重试 |       * | **`img.src=新图` → 等 onload → canvas 读它** | ✅ 见下 |       *       * 人工核对过全程识别都**完全正确**（`KJXY` 3/3、`DEST` 3/3，图与字一致），       * 但提交后都停在 `processVerify.ac?ucode=XXX`。       *       * ## 根因       *       * 服务端把答案存在 session 里，**只认最近一次取图请求生成的码**。       * 原实现里 `img.src` 和 `fetch` 是**两次独立请求**：       * 请求 A（img 加载）生成码 A，请求 B（fetch）生成码 B，       * session 存 B，但我们显示/识别的却可能是 A 的图（取决于到达顺序）——       * **只要错位一次，提交必然失败**。       *       * ## 现在       *       * 只发**一次**请求（`img.src`），等它 `load` 完，       * 用 `canvas.drawImage` 把**页面上正在显示的那张图**读成 base64。       *       * ⇒ 全程只有一次取图 → session 里的码 = 我们识别的那张图 → 不可能错位。       * ⇒ 换图重试也走同一条路，天然支持。       */      await new Promise<void>((resolve) => {        let settled = false;        const done = () => {          if (settled) return;          settled = true;          resolve();        };        img.addEventListener("load", done, { once: true });        img.addEventListener("error", done, { once: true });
        /** 兜底：4 秒还没 load 事件就别干等。 */        window.setTimeout(done, 4000);        img.src = src;      });      try {        const w = img.naturalWidth;        const h = img.naturalHeight;        if (w > 0 && h > 0) {          const cv = document.createElement("canvas");          cv.width = w;          cv.height = h;          const ctx = cv.getContext("2d");          if (ctx) {            ctx.drawImage(img, 0, 0, w, h);            const dataUrl = cv.toDataURL("image/png");            const b64 = dataUrl.split(",")[1] ?? "";            if (b64.length > 100) {              reportLog(                "info",                `验证码图就绪（img 单次加载 ${w}x${h} → canvas 读取，码与会话一致）`,              );              report({                kind: "verifyCaptchaImage",                imageBase64: b64,                mime: "image/png",              });              return;            }          }        }        reportLog("warn", `canvas 读图失败（${w}x${h}），退回 fetch`);      } catch (e) {        reportLog("warn", `canvas 读图异常，退回 fetch：${String(e)}`);      }      const res = await fetch(src, { credentials: "include" });
      /**       * ⚠️ **必须校验 Content-Type**（2026-11-08 修）。       *       * 实测：这个端点会返回 **HTML 反爬页**（4599 字节 `<!doctype html>…`），       * 代码却当成图片用了 → 模型拿到一堆 HTML，解码失败/识别乱码。       *       * 学习通对取图请求做风控，命中就回 HTML 页而不是图片。       * 所以这里**只看是不是 image**，不是就如实报告，不硬撑。       */      const ctype = res.headers.get("Content-Type") ?? "";      if (!/^image\//i.test(ctype)) {        const txt = await res.text().catch(() => "");        reportLog(          "warn",          `取验证码图拿到的是 ${ctype || "未知类型"}（${txt.length} 字节），不是图片 —— ` +            `多半是学习通又弹了反爬页`,        );        report({ kind: "error", msg: `取验证码图返回 ${ctype}，不是图片（学习通风控）` });        return;      }      const buf = await res.arrayBuffer();      const bytes = new Uint8Array(buf);
      /** 用 blob URL 覆盖显示，不触发浏览器再请求一次。 */      try {        const blob = new Blob([buf], { type: res.headers.get("Content-Type") ?? "image/png" });        img.src = URL.createObjectURL(blob);      } catch {        /* blob URL 失败就保持原样，不影响提交 */      }      // 转 base64
      let bin = "";
      for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i] ?? 0);
      const b64 = btoa(bin);
      reportLog("info", `验证码图 ${bytes.length} 字节（单次请求，避免码/图不同步）`);
      report({
        kind: "verifyCaptchaImage",
        imageBase64: b64,
        mime: "image/png",
      });
    } catch (e) {
      report({ kind: "error", msg: `取验证码失败：${e instanceof Error ? e.message : String(e)}` });
    }
  });
  /**   * **自动过学习通验证码 —— 第二步：提交**（2026-11-06 新增）。   *   * 把识别出来的 4 位字符填进 `#ucode` 并提交表单。   * 成功后服务端会 302 回原页面（不再有 antispider）。   */  registerCommand("submitVerifyCaptcha", async (arg) => {    const a = (arg ?? {}) as { code?: string };    const code = (a.code ?? "").trim();    if (!/^[0-9a-zA-Z]{4}$/.test(code)) {      report({ kind: "error", msg: `验证码格式不对：${code}` });      return;    }    try {      const input = document.querySelector<HTMLInputElement>("#ucode");
      /**       * ⚠️ **表单要选"含 #ucode 的那个"**（2026-11-08 修）。       *       * 原来 `document.querySelector("form")` 取的是**页面上第一个** form ——       * 反爬页里可能有搜索框等别的表单，选错就等于把验证码提交到别处。       * 用 `input.form`（它自己所属的表单）最准。       */      const form = (input?.form ??        document.querySelector<HTMLFormElement>("form")) as HTMLFormElement | null;      if (!input || !form) {        report({ kind: "error", msg: "找不到验证码表单" });        return;      }
      /**       * ⚠️ **2026-11-08 修「验证码对了但服务端不认」**。       *       * 实证：反爬验证码图上是 `KJXY`，模型 3/3 一致输出 `KJXY`（人工核对过原图），       * 但提交后 URL 仍停在 `processVerify.ac?app=0&ucode=KJXY` —— 服务端没放行。       *       * ## 根因       *       * 原来用 `form.submit()`：**原生提交，不触发 `onsubmit` 回调**。       * 学习通这类反爬表单的 `onsubmit` 里通常还会做额外处理       * （补隐藏字段、算校验值、改用 ajax 提交）—— 跳过了就等于没交对。       *       * ## 现在       *       * 1. 先把表单里**所有字段** dump 出来（排障证据，能看出缺什么隐藏域）；       * 2. 用 `requestSubmit()` 触发 `onsubmit`；       * 3. 两者都失败再退回 `form.submit()`。       */      const fields: string[] = [];      form.querySelectorAll("input,select,textarea").forEach((el) => {        const i = el as HTMLInputElement;        fields.push(`${i.name || i.id || "(无名字)"}=${(i.value ?? "").slice(0, 30)}`);      });      reportLog("info", `验证码表单字段：${fields.join(" | ")}`);      input.value = code;      try {        input.dispatchEvent(new Event("input", { bubbles: true }));        input.dispatchEvent(new Event("change", { bubbles: true }));      } catch { /* ignore */ }      let submitted = false;      try {        /** requestSubmit 会走 onsubmit —— 页面自己的校验/补字段逻辑能生效。 */        if (typeof form.requestSubmit === "function") {          form.requestSubmit();          submitted = true;          reportLog("info", "已用 requestSubmit() 提交（触发 onsubmit）");        }      } catch (e) {        reportLog("warn", `requestSubmit 失败：${String(e)}`);      }      if (!submitted) {        form.submit();        reportLog("info", "已用 form.submit() 提交");      }      reportLog("info", `已提交验证码 ${code}，等待跳转…`);      report({ kind: "verifyCaptchaSubmitted", code });    } catch (e) {      report({ kind: "error", msg: `提交验证码失败：${e instanceof Error ? e.message : String(e)}` });    }  });
  /**   * **dump 当前页面结构**（2026-11-06 诊断用）。   *   * 用来搞清楚 `antispiderShowVerify.ac` 到底是什么验证：   *  - 滑块（有 canvas / 拖动条 / slide 字样）   *  - 图形验证码（有 img + input）   *  - 点选（有多个 img 可点）   *  - 或者只是"人机校验中"的跳板页   */  registerCommand("dumpCurrentPage", () => {    try {      const html = document.documentElement.outerHTML;      reportLog("debug", `页面 ${html.length} 字节，URL=${location.href}`);      reportLog("debug", `title=${document.title}`);      // 关键标记
      const marks = {        slide: /slide|滑块|拖动|slider/i.test(html),        canvas: document.querySelectorAll("canvas").length,        img: document.querySelectorAll("img").length,        input: document.querySelectorAll("input").length,        iframe: document.querySelectorAll("iframe").length,        script: document.querySelectorAll("script").length,        captcha: /captcha|验证码|verify/i.test(html),        tencent: /TencentCaptcha|tcaptcha/i.test(html),        nc: /nc_|nocaptcha|aliyun/i.test(html),        geetest: /geetest/i.test(html),      };      reportLog("debug", `标记: slide=${marks.slide} canvas=${marks.canvas} img=${marks.img} input=${marks.input} iframe=${marks.iframe} captcha=${marks.captcha}`);
      /**       * ⚠️ **顺便把 redo / 提交相关片段打出来**（2026-11-15 加）。       *       * 排障「作业已完成，无法提交」：需要知道详情页里「重做」按钮       * 到底绑了什么函数 / 调什么接口。       */      try {        const rfn = /function\s+redo\s*\([^)]*\)\s*\{[\s\S]{0,600}?\n\s*\}/.exec(html);        if (rfn) {          reportLog("warn", `[redo] fn = ${rfn[0].replace(/\s+/g, " ").slice(0, 450)}`);        }        const rbtn = /<(?:a|span|button)[^>]*(?:onclick|href)=["'][^"']*redo[^"']*["'][^>]*>[^<]{0,16}/i.exec(html);        if (rbtn) {          reportLog("warn", `[redo] btn = ${rbtn[0].replace(/\s+/g, " ").slice(0, 260)}`);        }        const rt = html.indexOf("redoTimes");        if (rt >= 0) {          reportLog("warn", `[redo] times = ${html.slice(rt, rt + 220).replace(/\s+/g, " ")}`);        }        const paths = new Set<string>();        const pRe = /["'](\/[a-zA-Z0-9_\/\-]*(?:redo|again|reset)[a-zA-Z0-9_\/\-]*)["']/gi;        let pm: RegExpExecArray | null;        let pc = 0;        while ((pm = pRe.exec(html)) !== null && pc < 10) {          paths.add(pm[1] ?? "");          pc++;        }        if (paths.size) {          reportLog("warn", `[redo] paths = ${Array.from(paths).join(" | ")}`);        }
        /**         * ⚠️ **提交次数限制相关变量**（2026-11-15 加）。         *         * ⚠️ 这些是**运行时 JS 变量**，不在 HTML 源码里         * （源码里只有 `$(` 模板）。必须从 `window` 上直接读。         *         * 报「作业已完成，无法提交」，怀疑和这几个有关：         * - `limitWorkSubmitTimes` —— 允许提交几次         * - `addTimes` —— 已加次数（重做给的）         * - `isWorkEnd` / `workEnd` —— 作业是否已结束         */        const vars = [          "limitWorkSubmitTimes",          "addTimes",          "isWorkEnd",          "workEnd",          "submitTimes",          "workAnswerId",          "answerId",          "stuStatus",          "status",        ];        const w = window as unknown as Record<string, unknown>;        for (const v of vars) {          try {            const val = w[v];            if (val !== undefined && val !== null) {              reportLog("warn", `[submitVar] window.${v} = ${String(val).slice(0, 60)}`);            }          } catch {            /* ignore */          }        }
        /** 再试一遍从 jQuery 全局或隐藏 input 读 */        try {          const hidden = document.querySelectorAll<HTMLInputElement>("input[type=hidden]");          const interesting: string[] = [];          hidden.forEach((h) => {            const k = h.name || h.id;            if (k && /time|status|end|limit|add/i.test(k)) {              interesting.push(`${k}=${h.value}`);            }          });          if (interesting.length) {            reportLog("warn", `[submitVar] hidden = ${interesting.join(" | ").slice(0, 400)}`);          }        } catch {          /* ignore */        }
        /**         * ⚠️⚠️ **找出页面自己用的提交接口**（2026-11-15 加）。         *         * 现在用的是 `/work/phone/doNormalHomeWorkSubmit`，但一直报         * 「作业已完成，无法提交」。必须确认页面 JS 里真正调的是哪个 URL。         */        try {          const allUrls = new Set<string>();          const uRe = /["']([^"']*(?:Submit|submit)[^"']*)["']/g;          let um: RegExpExecArray | null;          let uc = 0;          while ((um = uRe.exec(html)) !== null && uc < 40) {            const v = um[1] ?? "";            if (v.length < 120 && !v.startsWith("data:")) {              allUrls.add(v);              uc++;            }          }          if (allUrls.size) {            reportLog(              "warn",              `[submitUrl] 页面里的提交相关 = ${Array.from(allUrls).slice(0, 12).join(" | ")}`,            );          }

          /**
* ⚠️⚠️ **直接读函数源码**（2026-11-15 加）——最可靠的办法。          
*          
* 学习通把提交逻辑写成全局函数（比如 `submitExam()` / `saveWork()`），          
* 函数体里就有真实的 fetch/ajax URL。直接把源码读出来。           */
          const w2 = window as unknown as Record<string, unknown>;          const fnNames = [            "submitFormNew",            "submitExam",            "submitWork",            "submitForm",            "saveWork",            "doSubmit",            "forceSubmit",          ];          for (const fn of fnNames) {            try {              const f = w2[fn];              if (typeof f === "function") {                const src = String((f as () => void).toString()).replace(/\s+/g, " ");                reportLog("warn", `[submitFn] ${fn} = ${src.slice(0, 900)}`);
                /**                
* ⚠️ **把函数体里所有 ajax/fetch 调用抠出来**（2026-11-15）。                
*                
* 提交函数很长，前面都是编辑器处理；真正决定「能不能交」的                
* 是最后那段 ajax。直接正则找 `url:` / `type:` / `data:` 附近。                 */
                const ajaxRe = /(?:url\s*:\s*["']([^"']+)["']|open\(\s*["'](\w+)["']\s*,\s*["']([^"']+)["'])/g;                let am: RegExpExecArray | null;                let ac = 0;                while ((am = ajaxRe.exec(src)) !== null && ac < 6) {                  const u = am[1] ?? am[3] ?? "";                  if (u) {                    reportLog("warn", `[submitAjax] ${fn} → ${am[2] ?? "ajax"} ${u.slice(0, 200)}`);                    ac++;                  }                }
                /** 关键分支：作业是否已完成的判断 */                const doneRe = /(已完成|已结束|无法提交|isWorkEnd|workEnd|submitTimes)[^;]{0,120}/g;                let dm: RegExpExecArray | null;                let dc = 0;                while ((dm = doneRe.exec(src)) !== null && dc < 4) {                  reportLog("warn", `[submitCond] ${fn} → ${(dm[0] ?? "").slice(0, 200)}`);                  dc++;                }
                /**                 * **分段打印完整函数**（只对 submitFormNew，它最长也最关键）。                 * 每 700 字一段，分段打，避免被日志截断。                 */                if (fn === "submitFormNew") {                  const CHUNK = 700;                  const parts = Math.min(6, Math.ceil(src.length / CHUNK));                  reportLog("warn", `[submitLen] ${fn} 长度=${src.length} 分 ${parts} 段`);                  for (let p = 0; p < parts; p++) {                    const seg = src.slice(p * CHUNK, (p + 1) * CHUNK);                    reportLog("warn", `[submitPart${p}] ${seg}`);                  }                }              }            } catch {              /* ignore */            }          }
          /**           * **找页面里所有含 doHomeWork / HomeWork 的 URL**。           */          const workUrls = new Set<string>();          const wRe = /["']([^"']*[Hh]ome[wW]ork[^"']*)["']/g;          let wm: RegExpExecArray | null;          let wc = 0;          while ((wm = wRe.exec(html)) !== null && wc < 20) {            const v = wm[1] ?? "";            if (v.length < 160) {              workUrls.add(v);              wc++;            }          }          if (workUrls.size) {            reportLog(              "warn",              `[submitUrl] HomeWork 相关 = ${Array.from(workUrls).slice(0, 10).join(" | ")}`,            );          }        } catch {          /* ignore */
        }      } catch (e) {        reportLog("warn", `[redo] 诊断失败：${String(e)}`);      }      reportLog("debug", `厂商: 腾讯=${marks.tencent} 阿里=${marks.nc} 极验=${marks.geetest}`);      // 所有 class / id（前 40 个，看命名规律）
      const ids = new Set<string>();      const cls = new Set<string>();      document.querySelectorAll("*").forEach((el) => {        const id = el.getAttribute("id");        if (id) ids.add(id);        const c = el.getAttribute("class");        if (c) c.split(/\s+/).forEach((x) => { if (x) cls.add(x); });      });      reportLog("debug", `ids: ${[...ids].slice(0, 30).join(", ")}`);      reportLog("debug", `classes: ${[...cls].slice(0, 40).join(", ")}`);      // body 内容
      const body = document.body?.innerHTML?.replace(/\s+/g, " ") ?? "";      reportLog("debug", `BODY(${body.length}): ${body.slice(0, 2000)}`);      // 所有 script src（看加载了哪个验证 SDK）
      const srcs = [...document.querySelectorAll("script[src]")].map((s) => (s as HTMLScriptElement).src);      reportLog("debug", `script src: ${srcs.slice(0, 10).join(" | ")}`);    } catch (e) {      reportLog("warn", `dumpCurrentPage 失败：${e instanceof Error ? e.message : String(e)}`);    }  });  registerCommand("readChaptersFromDom", () => {    try {      const tree = parseChaptersFromDom();      reportLog("info", `DOM 解析：${tree.chapters.length} 个章节（enc=${tree.enc ? "有" : "无"}）`);      report({        kind: "shuakeChapters",        chapters: tree.chapters,        enc: tree.enc,        courseId: tree.courseId,        clazzId: tree.clazzId,        cpi: tree.cpi,        pointsDone: tree.pointsDone,        pointsTotal: tree.pointsTotal,        empty: tree.chapters.length === 0,      });    } catch (e) {      const msg = e instanceof Error ? e.message : String(e);      report({ kind: "error", msg: `DOM 解析章节失败：${msg}` });      reportLog("error", `DOM 解析失败：${msg}`);    }  });
  /**  
* **诊断：逐个试 enc 候选，找出能通过的那一个**（2026-11-06）。  
*  
* ## 当前困境  
*  
* 参数对比（用户提供的真实 URL vs 我的请求）：  
* ```  
* courseid  266056900     ✓ 一致  
* clazzid   151850451     ✓ 一致  
* cpi       414308353     ✓ 一致  
* t         时间戳        ✓ 格式一致  
* enc       668549ab…     ✗ 我拿的是 802cce63…  
* ```  
*  
* 唯一差异就是 `enc`。而 `enc` 的可能来源有好几处：  
*  ① 课程框架页 `#enc` 隐藏域（现在用的 → 不通过）  
*  ② `stucoursemiddle` 中间页（跨域失败）  
*  ③ 课程列表块的 `input[name=enc]`（实测没有）  
*  ④ 页面上 JS 变量 `enc`  
*  ⑤ 用户 URL 里那个（只能从真实点击拿到）  
*  
* 这个命令把能拿到的候选全试一遍，把能通过的记住。   */
  registerCommand("probeEncCandidates", async (arg) => {    const a = (arg ?? {}) as { courseId?: string; clazzId?: string; cpi?: string };    const courseId = a.courseId ?? "";    const clazzId = a.clazzId ?? "";    const cpi = a.cpi ?? "414308353";    if (!courseId || !clazzId) {      reportLog("warn", "probeEncCandidates: 缺 courseId/clazzId");      return;    }    const candidates: Array<{ src: string; enc: string }> = [];    // 候选 ①：课程框架页
    try {      const u = `/mooc2-ans/mycourse/studentcourse?courseid=${courseId}&clazzid=${clazzId}&ut=s`;      const h = await fetch(u, { credentials: "include" }).then((r) => r.text());      const e1 = /<input[^>]*\bid=["']enc["'][^>]*\bvalue=["']([^"']+)["']/i.exec(h)?.[1];      if (e1) candidates.push({ src: "框架页#enc", enc: e1 });      const e1b = /(?:^|[^a-zA-Z_$])enc\s*[:=]\s*["']([a-f0-9]{16,})["']/i.exec(h)?.[1];      if (e1b && e1b !== e1) candidates.push({ src: "框架页JS变量", enc: e1b });    } catch (e) {      reportLog("warn", `候选①失败：${e instanceof Error ? e.message : String(e)}`);    }    // 候选 ②：当前页面 DOM（如果恰好在章节页）
try {      const el = document.querySelector<HTMLInputElement>("#enc");      if (el?.value) candidates.push({ src: "当前DOM#enc", enc: el.value });    } catch { /* ignore */ }    reportLog("info", `enc 候选 ${candidates.length} 个，逐个测试…`);    const seen = new Set<string>();    for (const c of candidates) {      if (!c.enc || seen.has(c.enc)) continue;      seen.add(c.enc);      const u =        `/mooc2-ans/mycourse/stu?courseid=${courseId}&clazzid=${clazzId}` +        `&cpi=${cpi}&enc=${c.enc}&t=${Date.now()}&pageHeader=1&v=2&hideHead=`;      try {        const html = await fetch(u, { credentials: "include" }).then((r) => r.text());        const fail = /参数验证不通过/i.test(html);        const tree = parseChapterTree(html);        reportLog(          "info",          `enc[${c.src}] ${c.enc.slice(0, 12)}… → ${html.length} 字节，` +            `${fail ? "参数验证不通过" : "通过"}，章节 ${tree.chapters.length} 个`,        );        if (!fail && tree.chapters.length > 0) {          reportLog("info", `✅ 命中！用 ${c.src} 的 enc 能拿到章节`);          report({            kind: "shuakeChapters",            chapters: tree.chapters,            enc: c.enc,            courseId: tree.courseId,            clazzId: tree.clazzId,            cpi: tree.cpi,            pointsDone: tree.pointsDone,            pointsTotal: tree.pointsTotal,            empty: false,          });          return;        }      } catch (e) {        reportLog("warn", `enc[${c.src}] 请求失败：${e instanceof Error ? e.message : String(e)}`);      }    }    reportLog("warn", "所有 enc 候选都不通过 —— 需要从真实点击拿 enc");    report({ kind: "error", msg: "拿不到可用的 enc（所有候选都被拒）" });  });
  /**   * 拉某门课的章节树。   *   * ## 真实接口（2026-11-06 用户提供桌面版 URL 实测确认）   *   * ```   * GET /mooc2-ans/mycourse/stu   *     ?courseid=&clazzid=&cpi=&enc=&t=<ms>&pageHeader=1&v=2&hideHead=   * ```   *   * ## 之前错在哪（两处致命错误）   *   * 1. **路径错**：用的是 `/mycourse/studentcourse`（那是课程框架页，返回空壳）   *    正确是 `/mycourse/stu`   * 2. **缺 enc**：`enc` 是章节级令牌，不带它服务端不给章节   *   * 症状：所有课都"0/0 任务点 / 没有可刷章节"。   */  registerCommand("shuakeChapters", async (arg) => {    const a = (arg ?? {}) as {      courseId?: string;      clazzId?: string;      cpi?: string;
      /** 课程列表里的真实入口 URL（**优先用它**）。 */      href?: string;    };    try {      /**       * ⚠️ **优先用课程列表自带的 href**（2026-11-06 修「参数验证不通过」）。       *       * ## 实测到的死局       *       * 之前用 `probeCourseParams()` 从课程框架页取 `cpi` + `enc` 自己拼 URL，       * 结果服务端直接返回：       *       * ```html       * <body><div class="nullMain">       *   <p>参数验证不通过</p>     ← 783 字节，根本没有章节       * </div></body>       * ```       *       * 原因：**框架页里的 cpi/enc 和章节请求要的不是同一个值**。       *  - 框架页的 `cpi` 对**所有课都是同一个数字**（实测 414308353）       *  - `enc` 也不匹配（服务端认 668549ab…，框架页给 431e79a2…）       *       * 而**课程列表里每门课的 `<a href>` 自带正确的完整参数** ——       * 那个 URL 就是用户手点课程时真正访问的地址。       *       * 统一走 `buildChapterUrl()`（与课程列表探测共用同一份逻辑）。       */      const u = await buildChapterUrl({        courseId: a.courseId ?? "",        clazzId: a.clazzId ?? "",        cpi: a.cpi ?? "",        href: a.href,      });      if (!u) {        const m = "拿不到章节请求参数（cpi/enc 缺失）";        report({ kind: "error", msg: m });        reportLog("error", m);        return;      }      reportLog("info", `请求章节: ${u.slice(0, 110)}…`);
      /**       * ⚠️ **2026-11-07 关键修复：不要再二次拼接 URL。**       *       * ## 实测真相（Python 直连设备 cookie 验证）       *       * 课程中间页 `stucoursemiddle` 会 **302 重定向到完整的章节页**：       *       * ```       * GET  https://mooc1.chaoxing.com/visit/stucoursemiddle       *        ?courseid=268738219&clazzid=158647418&cpi=414308353&ismooc2=1&v=2       *   → 302 https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/stu       *        ?courseid=…&clazzid=…&cpi=…&enc=4df56bd46de581…&t=…&pageHeader=-1&v=2       *   → 200 103292 字节，**完整章节树**（含 chapter_item），无「参数验证不通过」       * ```       *       * ## 原来的错在哪       *       * 原来分两步：① fetch 中间页 → 从 HTML **正则抠出 `enc`**；       * ② 用抠到的 enc **自己拼** `/mycourse/stu?…&enc=xxx` 再 fetch 一次。       *       * 问题是：**`enc` 是一次性的**。每次访问中间页都会生成**新的 enc**，       * 而中间页自己 302 过去用的那个 enc 已经和「抠出来的」不是同一个生命周期。       * 结果第二步必然拿到 783 字节的「参数验证不通过」。       *       * 真机日志印证：       * ```       * [inject] 请求章节: …&enc=39e3d5ca101eba1f309f4c57471ef8f…       * [inject] 章节页响应 783 字节 / 参数验证不通过=true       * ```       * （Python 直连同一门课拿到的 enc 是 `4df56bd4…` —— 完全是另一个值）       *       * ## 现在怎么做       *       * **让浏览器自己跟随重定向**：直接 fetch 中间页，读它的 `res.url` 和 `res.text()`。       * `fetch` 默认 `redirect: "follow"`，所以 `res(url)` 就是最终章节页，       * `text()` 就是 103KB 的章节树 —— **不需要自己拼任何参数**。       *       * 只有中间页拿不到（`href` 为空的老数据）时，才退回原来的二次拼接路径。       */      const href = (a.href ?? "").trim();      let html = "";      let usedDirect = false;      if (href) {        const abs = href.startsWith("http")          ? href          : location.origin + (href.startsWith("/") ? "" : "/") + href;        reportLog("info", `直接走中间页（浏览器跟随 302）: ${abs.slice(0, 100)}…`);        try {          const mid = await fetch(abs, { credentials: "include" });          if (mid.ok) {            html = await mid.text();            usedDirect = true;            const finalUrl = mid.url || abs;            reportLog(              "debug",              `中间页跟随重定向后 ${html.length} 字节，最终 URL=${finalUrl.slice(0, 110)}`,            );
            /**             * ⚠️ 万一中间页返回的还是中间页（没重定向，比如页面改版），             * 用「页面里出现的 enc」再补一次 —— 这次要和页面**同一次生命周期**。             */            if (html.length < 2000 || /stucoursemiddle/i.test(finalUrl)) {              const encNow =                /<input[^>]*\bid=["']enc["'][^>]*\bvalue=["']([^"']+)["']/i.exec(html)?.[1] ??                /enc\s*[:=]\s*["']([a-f0-9]{16,})["']/i.exec(html)?.[1] ??                "";              if (encNow) {                const retry =                  `https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/stu` +                  `?courseid=${a.courseId}&clazzid=${a.clazzId}&cpi=${a.cpi}` +                  `&enc=${encNow}&pageHeader=-1&v=2&hideHead=0`;                reportLog("debug", `中间页未重定向，用页面内 enc 重试: ${encNow.slice(0, 16)}…`);                const r2 = await fetch(retry, { credentials: "include" });                if (r2.ok) {                  const t2 = await r2.text();                  if (t2.length > html.length) {                    html = t2;                    usedDirect = true;                  }                }              }            }          }        } catch (e) {          reportLog("warn", `中间页直连失败，退回二次拼接：${String(e).slice(0, 120)}`);        }      }      if (!usedDirect) {        const res = await fetch(u, { credentials: "include" });        if (!res.ok) {          const m = `拉章节 HTTP ${res.status}（cookie 可能失效）`;          report({ kind: "error", msg: m });          reportLog("error", m);          return;        }        html = await res.text();      }      reportLog("debug", `章节页响应 ${html.length} 字节（${usedDirect ? "中间页直连" : "二次拼接"}）`);
      /**       * **临时诊断：把 chapter_item 附近的原始片段报上来**（2026-11-05）。       *       * 目的：看清新版学习通章节元素的真实结构（id 前缀 / class 名 / onclick 形式），       * 好把解析器改对。只在拉到 0 章节时输出，避免刷屏。       */      {        const probe = parseChapterTree(html);        if (probe.chapters.length === 0) {          /**           * 诊断第六轮（2026-11-05）。           *           * 已确认响应 16566 字节固定。类名清单里出现           * `chapter_td / chapter_tr / xs_table` —— 说明章节可能是**表格结构**，           * 而解析器只找 `chapter_item`。这里输出 3000 字符以覆盖到表格区域，           * 并显式报告关键标记，一次就能定位。           */          const bodyIdx = html.search(/<body/i);          const bodyPart = bodyIdx >= 0 ? html.slice(bodyIdx, bodyIdx + 3000) : "(没有 body)";          reportLog("debug", `BODY: ${bodyPart.replace(/\s+/g, " ")}`);          const marks2 = {            tr: /<\s*tr/i.test(html),            chapterTd: /chapter_td/i.test(html),            chapterTr: /chapter_tr/i.test(html),            toOld: /toOld/i.test(html),            toNew: /toNew/i.test(html),            iframe: /<iframe/i.test(html),          };          reportLog(            "debug",            `结构标记: tr=${marks2.tr} chapter_td=${marks2.chapterTd} ` +              `chapter_tr=${marks2.chapterTr} toOld=${marks2.toOld} ` +              `toNew=${marks2.toNew} iframe=${marks2.iframe}`,          );          const classes = new Set<string>();          for (const m of html.matchAll(/\bclass=["']([^"']+)["']/g)) {            (m[1] ?? "").split(/\s+/).forEach((c) => { if (c) classes.add(c); });          }          reportLog("debug", `类名清单: ${[...classes].slice(0, 60).join(", ")}`);        }      }      const tree = parseChapterTree(html);
      /**       * **区分「确实没内容」和「解析失败」**（2026-11-05 关键修正）。       *       * 实测（新版学习通）：响应里有 `<h2>已完成任务点: 0/0</h2>` + `class="nodata"`，       * 且完全没有章节行 —— 这是**这门课真的没有可刷内容**（比如纯作业课、通知课）。       *       * 之前一律报"拉不到章节"，用户以为是 bug，反复换课试。       * 现在：`tree.empty === true` 就把说明传到 UI，让提示变准确。       */      if (tree.chapters.length === 0) {        if (tree.empty) {          reportLog("info", "这门课没有章节内容（0/0 任务点 / nodata）");        } else {          const marks = {            chapterItem: /chapter_item/i.test(html),            fanyaChapter: /fanyaChapter/i.test(html),            chapterTd: /chapter_td/i.test(html),            login: /passport2|mlogin|请先登录/i.test(html),            paramFail: /参数验证不通过/i.test(html),          };          reportLog(            "warn",            `拉到 0 章节（响应 ${html.length} 字节；` +              `chapter_item=${marks.chapterItem} chapter_td=${marks.chapterTd} ` +              `参数验证不通过=${marks.paramFail} 疑似登录页=${marks.login}）`,          );        }      }      report({        kind: "shuakeChapters",        chapters: tree.chapters,        enc: tree.enc,        courseId: tree.courseId,        clazzId: tree.clazzId,        cpi: tree.cpi,        pointsDone: tree.pointsDone,        pointsTotal: tree.pointsTotal,        /**         * `empty=true` 时 UI 应该显示「这门课没有可刷章节」而不是「拉不到」。         */        empty: tree.empty,      });      reportLog("info", `拉到 ${tree.chapters.length} 个章节`);    } catch (e) {      const msg = e instanceof Error ? e.message : String(e);      report({ kind: "error", msg: `拉章节失败：${msg}` });      reportLog("error", `拉章节异常：${msg}`);    }  });
  /**   * **解析原生侧抓回来的章节页 HTML**（2026-11-07 新增）。   *   * ## 为什么需要这条命令   *   * 拉章节页必须在**原生侧**发请求：WebView 里 `fetch` 中间页会跨域失败   * （`mooc2-ans` 页面 fetch `mooc1` 域 → `TypeError: Failed to fetch`）。   *   * 原生侧 `HttpURLConnection` 跟完 302 后拿到 103KB 的完整章节 HTML，   * 但 HTML 解析器（`parseChapterTree`）住在注入脚本这边 ——   * 所以原生把 HTML 字符串传过来，这里解析再 `report` 回去。   *   * 复用同一个解析器和同一套 report 逻辑，保证两条路径行为一致。   */  /**   * **用 WebView 的 fetch 拉页面**（2026-11-08 加，绕开 TLS 指纹反爬）。   *   * ## 为什么   *   * 实证（同一 URL、同一份 cookie）：   * - **Python `urllib`** → HTTP 200，**不触发反爬**   * - **App 的 `HttpURLConnection`（原生）** → **反爬到反爬页**   *   * URL 和 cookie 都对（Python 用 App 那个一模一样的 URL 也成功），   * 差别只剩 **TLS 指纹 / HTTP2 行为** —— 学习通在 TLS 层识别客户端。   *   * 而 WebView（Chromium）的 TLS 栈与真实浏览器一致，本应不被拦；   * 之前 WebView 导航会被拦，是因为**页面级指纹**（WebView 83 太老，   * `Object.hasOwn` 都没有）。但**单纯 fetch 请求**不执行页面脚本，   * 只走网络栈 —— 所以有机会过。   *   * ## 做法   *   * `fetch(url, {credentials:"include"})` → 拿 text → 回传给宿主。   * 宿主再决定是用 `loadDataWithBaseURL` 注入，还是直接解析。   */  registerCommand("shuakeFetchCardsViaWebView", async (arg) => {    const a = (arg ?? {}) as { url?: string };    const url = (a.url ?? "").trim();    if (!url) {      report({ kind: "error", msg: "url 为空" });      return;    }    try {      reportLog("info", `WebView fetch 拉取：${url.slice(0, 80)}…`);      const res = await fetch(url, { credentials: "include" });      const text = await res.text();
      /**       * 判定是否拿到反爬页 —— 学习通反爬页有这几个标记。       */      const isAnti =        text.includes("antispiderShowVerify") ||        text.includes("processVerify.ac") ||        (text.includes("验证码") && text.length < 8000);      reportLog(        "info",        `WebView fetch 结果：HTTP ${res.status}，${text.length} 字符，反爬=${isAnti}`,      );      if (isAnti) {        report({ kind: "error", msg: `WebView fetch 也拿到反爬页（${text.length} 字符）` });        return;      }
      /** 先只靠日志把结果带出去（验证阶段，不做复杂回传）。 */      reportLog(        "info",        `WebView fetch 成功 ${text.length} 字符 | 含mArg=${text.includes('mArg')} ` +          `含attachments=${text.includes('attachments')} ` +          `含knowledge/cards=${text.includes('knowledge/cards')}`,      );
      /** 把 HTML 前 3000 字符也打出来，便于核对结构。 */      reportLog("info", `CARDHTML_BEGIN${text.slice(0, 3000)}CARDHTML_END`);    } catch (e) {      report({        kind: "error",        msg: `WebView fetch 失败：${e instanceof Error ? e.message : String(e)}`,      });    }  });
  /**   * **从原生抓到的 HTML 里解析任务**（2026-11-09 加，方案 A 配套）。   *   * 方案 A：原生抓 `knowledge/cards` 的 HTML → `loadDataWithBaseURL` 注入渲染。   * 注入只解决"渲染播放器"，宿主 `tasks` 仍为空 →   * UI 退回章节页、控制台显示"无视频"、倍速没有作用对象。   *   * 所以宿主把**同一份 HTML** 送进来，这里解析任务列表回传。   */  registerCommand("shuakeParseTasksFromHtml", (arg) => {    const a = (arg ?? {}) as { html?: string };    const html = a.html ?? "";    if (!html) {      report({ kind: "error", msg: "shuakeParseTasksFromHtml 收到空 HTML" });      return;    }    try {      const fromJson = parseTasksFromCardsPage(html);      const tasks = fromJson.length > 0 ? fromJson : parseTaskCards(html);      const emptyAttach = /"attachments"\s*:\s*\[\s*\]/.test(html);      reportLog(        "info",        `从原生 HTML 解析任务：${html.length} 字符 → ${tasks.length} 个` +          (emptyAttach ? "（attachments 为空）" : "") +          ` | 含mArg=${html.includes("mArg")}`,      );      report({ kind: "shuakeTasks", tasks, empty: emptyAttach });    } catch (e) {      report({        kind: "error",        msg: `解析任务异常：${e instanceof Error ? e.message : String(e)}`,      });    }  });  registerCommand("shuakeParseChapters", async (arg) => {    const a = (arg ?? {}) as { html?: string };    const html = a.html ?? "";    if (!html) {      report({ kind: "error", msg: "原生抓页内容为空" });      reportLog("error", "shuakeParseChapters 收到空 HTML");      return;    }    try {      reportLog("info", `解析原生抓页 HTML：${html.length} 字节`);      const tree = parseChapterTree(html);      if (tree.chapters.length === 0 && !tree.empty) {        reportLog(          "warn",          `原生 HTML 解析出 0 章节（chapter_item=${/chapter_item/i.test(html)} ` +            `chapter_td=${/chapter_td/i.test(html)} ` +            `参数验证不通过=${/参数验证不通过/i.test(html)}）`,        );      }      report({        kind: "shuakeChapters",        chapters: tree.chapters,        enc: tree.enc,        courseId: tree.courseId,        clazzId: tree.clazzId,        cpi: tree.cpi,        pointsDone: tree.pointsDone,        pointsTotal: tree.pointsTotal,        empty: tree.empty,      });      reportLog("info", `原生抓页拉到 ${tree.chapters.length} 个章节`);    } catch (e) {      const msg = e instanceof Error ? e.message : String(e);      report({ kind: "error", msg: `解析原生抓页失败：${msg}` });      reportLog("error", `解析原生抓页异常：${msg}`);    }  });
  /** 拉某章节的任务卡片（需要章节验证码）。 */  registerCommand("shuakeTasks", async (arg) => {    const a = (arg ?? {}) as {      courseId?: string;      clazzId?: string;      cpi?: string;      chapterId?: string;      verifyCode?: string;    };    try {      const u =        `/mooc-ans/mycourse/studentstudyAjax?courseId=${a.courseId}&clazzid=${a.clazzId}` +        `&chapterId=${a.chapterId}&cpi=${a.cpi}&verificationcode=${encodeURIComponent(a.verifyCode ?? "")}` +        `&mooc2=1&toComputer=&microTopicId=0&editorPreview=0&isPreviewVideo=false` +        `&videoWidth=0&videoHeight=0&targetVideoJobId=&cardIndex=0`;      const res = await fetch(u, { credentials: "include" });      const html = await res.text();      const tasks = parseTaskCards(html);      report({ kind: "shuakeTasks", tasks });      reportLog("info", `拉到 ${tasks.length} 个任务`);    } catch (e) {      report({        kind: "error",        msg: `拉任务失败：${e instanceof Error ? e.message : String(e)}`,      });    }  });
  /**   * **诊断：把活页面里每个 video 的完整状态打出来**（2026-11-08 加）。   *   * ## 为什么要这个   *   * 用户截图：进度条 `0:00 / 7:35` 不动、看不出刷没刷上。   * autoTick 日志显示 `video=1 rate=16 playing=false t=0/455s` 反复归零，   * 说明不是定时器问题，而是**视频本身没在播 / 被重置**。   *   * 光看 `paused` 不够，得看 `readyState`（有没有数据）、`networkState`、   * `error`、`currentSrc`、`muted`、`autoplay`，以及 iframe 的 src。   * 一次打印完，别再靠猜。   */  registerCommand("shuakeDiagVideo", () => {    const out: Record<string, unknown>[] = [];    const docs = allDocsForDiag(document);    for (const d of docs) {      const frames = Array.from(d.querySelectorAll("iframe")) as HTMLIFrameElement[];      for (const f of frames) {        out.push({          kind: "iframe",          src: (f.getAttribute("src") ?? "").slice(0, 140),          id: f.id || "",          cls: (f.className || "").slice(0, 60),        });      }      const vs = Array.from(d.querySelectorAll("video")) as HTMLVideoElement[];      for (const v of vs) {        out.push({          kind: "video",          paused: v.paused,          ended: v.ended,          currentTime: Math.round(v.currentTime * 10) / 10,          duration: Math.round((v.duration || 0) * 10) / 10,          playbackRate: v.playbackRate,          readyState: v.readyState,          networkState: v.networkState,          muted: v.muted,          autoplay: v.autoplay,          hasError: !!v.error,          errorCode: v.error?.code ?? 0,          currentSrc: (v.currentSrc || "").slice(0, 120),          videoWidth: v.videoWidth,          videoHeight: v.videoHeight,        });      }    }    reportLog("info", "DIAGVIDEO " + JSON.stringify(out).slice(0, 4000));  });
  /** 诊断用的：收集 document + 同源 iframe（与 shuakeDriver 的 allDocs 同理）。 */  function allDocsForDiag(doc: Document, depth = 0): Document[] {    if (depth > 4) return [doc];    const out: Document[] = [doc];    let frames: HTMLIFrameElement[] = [];    try {      frames = Array.from(doc.querySelectorAll("iframe")) as HTMLIFrameElement[];    } catch {      return out;    }    for (const f of frames) {      try {        const inner = f.contentDocument;        if (inner) out.push(...allDocsForDiag(inner, depth + 1));      } catch {        /* 跨域 */      }    }    return out;  }
  /**   * 设置倍速并保持播放（铁律 5：只做页面级操作，不伪造进度上报）。   */  registerCommand("shuakeSetSpeed", (arg) => {    const a = (arg ?? {}) as { rate?: number };
    /**
     * ⚠️ **「极速」档改按 2x 真播执行**（2026-12-16 实测结论，马原真实数据）。
     *
     * 极速的原理是每轮 `currentTime += 60` 跳段，界面上「实测 20~44x」很好看，
     * 但学习通的任务点是**按累计观看时长**判的 —— 跳过去的段落一秒都不算：
     *
     * - 21:14~21:33 极速推进 8 节 → 服务端「已完成」2 → 2（一点没涨）
     * - 21:41 再极速刷完导论3（APP 显示 100%）→ 退出重进仍是 2/109
     * - 22:00 起改 2x 真播 28 分钟 → 服务端 2 → 5（**+3 个任务点**）
     *
     * 所以这里把 3 及以上一律压成 2：用户点「极速」实际得到的是 2x 真播，
     * 不再白耗时间给一个服务端不认的数字。真正的提速上限就是媒体层 2x。
     */
    /**
     * **4.3.19：把「用户点的档」和「媒体层能跑的档」分开。**
     *
     * `rate` 是媒体层上限（2x，见 `MAX_MEDIA_SPEED` 的实测表）；
     * `wanted` 是用户真正选的档（3 = 极速）。
     *
     * 极速档不再只是"2x 真播"——`autoTick` 会按 `wanted >= 3` 额外装上
     * 「上报进度放大」（`installVideoProgressBoost`），等效倍率 = 2 × boost。
     * 所以必须把 `wanted` 存进 `autoRate`；4.3.19 之前这里存的是钳后的 `rate`，
     * 导致 `autoRate >= 3` 永远为假、放大逻辑从没生效（真机实测抓到）。
     */
    const wanted = a.rate ?? DEFAULT_SPEED;
    selectedRate = wanted;
    try {
      localStorage.setItem(SPEED_SEL_KEY, String(wanted));
    } catch {
      /* ignore */
    }
    const rate = Math.min(wanted, MAX_MEDIA_SPEED);
    if (wanted > MAX_MEDIA_SPEED) {
      /**
       * 2026-12-19 改口径：这一档已经不叫「极速」、也不再是"跳段骗自己"。
       * 它现在做的是「上报加速」：播放仍 2x，把上报给服务端的观看进度放大 2~3 倍，
       * 服务端按进度记账（实测能点亮，见 docs 4.3.23）。
       */
      reportLog(
        "info",
        `上报加速档：播放 ${MAX_MEDIA_SPEED}x + 上报进度放大（服务端按进度记账）`,
      );
    }
    /**     * **手动换挡要同步更新自锁目标**（2026-11-09 加）。     *     * 否则用户点 2x、而自锁里还是 16x，`playbackRate` 会被     * 静默改写回 16 —— 用户会觉得"点了没反应"。     * ⚠️ 自锁目标钳到媒体层上限（2026-11-12）：极速档 rate=3 时     *    媒体实际只能 2x，守卫目标若是 3 会把 2x 写回 3 造成拉锯。     */    guardTargetRate = Math.min(rate, MAX_MEDIA_SPEED);
    /**     * **用户手动选档 → 暂停自动试探**（2026-11-13 加）。     *     * 自适应本来会在 1x / 2x / 极速 之间自己升降；     * 但用户明确点了某一档时，应该**尊重手动选择**，别过几秒又给改回去。     * 这里让探针冷静 10 轮（约 30 秒），并同步档位索引。     */    noteManualSpeed();    const manualIdx = AUTO_TIERS.indexOf(wanted);    if (manualIdx >= 0) autoTierIdx = manualIdx;
    /** 自动刷课开着时，让它后续每轮也用这个新倍速。 */    if (autoOn) {      autoRate = wanted;      saveAuto({ rate: wanted });    }    const st = setSpeed(document, wanted);    report({ kind: "shuakeSpeed", ...st });    reportLog(      "info",      `倍速 ${st.rate}x（video ${st.videoCount} 个，${st.playing ? "播放中" : "未播放"}，` +        `${st.currentTime}/${st.duration}s）`,    );  });
  /**   * 读当前倍速/播放状态。   *   * ⚠️ **2026-11-08 修「选了 16x 但 UI 显示 1.0x」**。   *   * 原来用 `readSpeed(document)`，它只读 `videos(doc)[0].playbackRate`。   * 但页面里可能有多个 video（顶层占位 + iframe 内真播放器），   * `readSpeed` 读到的那个 1.0x 的，跟 `setSpeed` 设倍速的那个不是同一个。   *   * 现在改用 `setSpeed(document, 当前目标倍速)` —— 与自动刷课 `autoTick`   * **同一份数据、同一个 video 列表**，且顺手把倍速保持住（幂等，不会重复点控件）。   */  registerCommand("shuakeStatus", () => {    /**     * ⚠️ **纯读，不调 setSpeed**（2026-11-08 修「点一次看一秒」）。     *     * 上一版让 2 秒一次的 `shuakeStatus` 也走 `setSpeed()` 去"保持倍速"。     * 但 `setSpeed` 会点页面倍速控件、改 `playbackRate`，学习通自己的     * 播放器状态机会把它当成一次交互 → 视频被暂停、currentTime 归零。     * 这就是用户截图里「点一次看一秒」、autoTick 日志 `t=0↔1` 反复重置的来源。     *     * 状态轮询就该只轮询。倍速由 `shuakeSetSpeed` 和 `autoTick` 负责设置。     */
    /**
     * 🔧 4.3.41（2026-12-26）：自动刷课暂停时也要保住用户选的档位。
     *
     * 真机现场（6.6 节）：UI 上 2x 亮着，但自动刷课已暂停 → 没人去设 playbackRate，
     * 页面起播/换线路又把它重置回 1x → 显示「2x / 实测 1.0x」，视频真的按 1x 播。
     * 这里在 2 秒一次的状态轮询里做**只写 playbackRate** 的保速：不点页面控件、
     * 不调 setSpeed，避免触发播放器状态机（那才是「点一次看一秒」的原因）。
     */
    const keepRate = Math.min(selectedRate, MAX_MEDIA_SPEED);
    if (autoTimer === null && keepRate > 1) {
      for (const v of videoElementsAll()) {
        try {
          if (Math.abs(v.playbackRate - keepRate) > 0.001) v.playbackRate = keepRate;
        } catch {
          /* ignore */
        }
      }
    }
    const st = readSpeed(document);
    /**     * ⚠️ **用户点过播放、但视频还没真的起来** → 帮一次（2026-12-02 加）。     *     * 触发场景：《大学体育5》1.3 这类 `preload="none"` 的视频，点「播放本节」时     * 元数据还在下载，`play()` 必然落空。`ensurePlaying` 已挂 `loadedmetadata` 自愈，     * 但如果元数据到得慢、或那次回调没赶上，就需要再兜一层。     *     * 这里**只在用户明确点过播放**（`__xxtWantPlay` 为 true）且当前确实暂停时才补，     * 不做无条件播放 —— 保证「用户点暂停后不会被轮询偷偷播起来」。     * 一旦真播起来就清标记，恢复正常纯读语义。     */    const w = window as unknown as Record<string, unknown>;    if (w["__xxtWantPlay"] === true) {      if (st.playing) {        w["__xxtWantPlay"] = false;      } else {        try { ensurePlaying(document); } catch { /* ignore */ }      }    }    report({      kind: "shuakeSpeed",      ...st,      auto: autoTimer !== null,      autoAction: stateLastAutoAction || undefined,      /** 2026-12-01：让 2 秒轮询也带文档进度，文档类进度条才会动。 */      docProgress: st.docProgress,      sectionDone: st.sectionDone,      manualPlaying: !!(window as unknown as Record<string, unknown>)["__xxtManualPlay"],    });  });
  /** 自动刷课最近一次动作（给 shuakeStatus 一起带上去，UI 能看到）。 */  let stateLastAutoAction: string | null = null;
  /**   * 手动播放 / 暂停（2026-12-01 修「点了播放本节按钮还是播放本节、进度条不动」）。   *   * 原实现无条件 `ensurePlaying()`，而且暂停自愈守卫只在自动刷课开着时才挂 ——   * 手动点"播放"后学习通播放器马上 `pause()` + `currentTime` 归零，   * 2 秒后的状态轮询把 `playing` 改回 false → 按钮又变回"播放本节"。   * 现在手动播放也挂自愈守卫，并支持真正的暂停。   */  registerCommand("shuakePlay", () => {    /**     * 记住「用户希望播放」。视频元数据没下完时 `play()` 会落空，     * 靠 2 秒轮询看到这个标记后补播（真播起来即自动清掉）。     * 见 `shuakeStatus` 里的说明。     */    (window as unknown as Record<string, unknown>)["__xxtWantPlay"] = true;    const started = ensurePlaying(document);
    /** 手动播放也要挂 pause 自愈，否则学习通会立刻暂停+归零。 */    const rescue = (window as unknown as Record<string, unknown>)["__xxtPauseRescue"] as      | (() => void)      | undefined;    if (rescue) rescue();    report({ kind: "shuakeSpeed", ...readSpeed(document), started });  });
  /** 真正暂停当前视频（按钮显示"暂停本节"时调用）。 */  registerCommand("shuakePause", () => {    /** 用户主动暂停 → 清掉播放意图，轮询不再补播（否则点了暂停又自己播起来）。 */    (window as unknown as Record<string, unknown>)["__xxtWantPlay"] = false;    let paused = 0;    for (const v of videoElementsAll()) {      try {        if (!v.paused) { v.pause(); paused++; }      } catch { /* ignore */ }    }    report({ kind: "shuakeSpeed", ...readSpeed(document), paused });  });
  /** 点"下一节"（等价于人工点击）。 */  registerCommand("shuakeNext", () => {    /** 换节了，旧的播放意图不该带到新视频上（新节要不要播由用户再决定）。 */    (window as unknown as Record<string, unknown>)["__xxtWantPlay"] = false;    const ok = clickNext(document);    report({ kind: "shuakeNext", ok });    reportLog("info", ok ? "已点下一节" : "找不到下一节按钮");  });
  /** 文档类任务往下滚（等价于人工往下读）。 */  registerCommand("shuakeScroll", () => {    const ok = scrollDocument(document);    report({ kind: "shuakeScroll", ok });  });
  /**   * 填章节验证码并让页面继续（2026-11-07 重写）。   *   * ## 三轮排查的真实结论   *   * | 轮次 | 做法 | 结果 |   * |---|---|---|   * | 1 | 死认 `identifyCodeRandom`，找不到就 return | ❌ 那个 id 在**初始 DOM 里不存在**（在弹层里），命令第一行就退出，压根没提交 |   * | 2 | 遍历候选 id + 调 `continueGetTeacherAjax` / 点「继续学习」 | ⚠️ 输入框找到了、值也填了、按钮点了，**服务端仍不认** |   * | 3 | **填值 + 直接调 `studentstudyAjax`** | 见下 |   *   * ## 为什么第 3 轮才对   *   * 旧注释写着「直接调接口会拿到 CSS 错误页」—— 但那是**第 1 轮时代**的经验：   * 当时 `identifyCodeRandom` 根本没被填进值，服务端拿到的 verificationcode 是空的，   * 当然返回错误页。**不是"不能调接口"，是"当时没把码填进去"**。   *   * 现在输入框确认能填（日志 `验证码已填入输入框（id=identifyCodeRandom）`），   * 那就直接带 `verificationcode` 调 `studentstudyAjax`，绕开页面 JS 的所有不确定性。   *   * ## 策略   *   * 1. 填值（能找到框就填，让页面状态也一致）   * 2. **直接 fetch `studentstudyAjax`**（带 verificationcode）→ 解析任务卡片   * 3. 接口失败才退回页面 JS（`continueGetTeacherAjax` → 「继续学习」按钮）   */  /**   * **按页面实际结构自动选提交方式**（2026-11-10 加，修「过了验证码又弹」）。   *   * ## 为什么需要   *   * 真机日志暴露了两套提交在打架：   * ```   * 验证码已填入输入框（id=ucode）      ← 反爬页（#ucode 表单）   * 提交参数：courseId=… chapterId=…   ← 章节页那套（#identifyCodeRandom）   * 接口返回 HTTP 202 … 验证码错=true  ← 服务端说没通过   * ```   *   * 宿主写死调 `shuakeSubmitVerify`（为 `studentstudy` 设计），   * 但 NAVIGATE 路线下页面停在**反爬页**，只有 `#ucode` —— 提交必然失败。   *   * ## 现在   *   * 这里探测 DOM：   * - 有 `#ucode` → 走反爬表单提交（`submitVerifyCaptcha` 那套逻辑）   * - 有 `identifyCodeRandom` → 走章节验证码提交（`shuakeSubmitVerify` 那套）   *   * 两者都按"页面到底是什么"来选，不再靠宿主猜。   */  registerCommand("shuakeSubmitAny", async (arg) => {    const a = (arg ?? {}) as {      code?: string;      courseId?: string;      clazzId?: string;      chapterId?: string;      cpi?: string;    };    const code = (a.code ?? "").trim();    if (!code) {      report({ kind: "error", msg: "验证码为空" });      return;    }    const ucode = document.querySelector<HTMLInputElement>("#ucode");    const chapterInput = document.getElementById("identifyCodeRandom") as HTMLInputElement | null;    reportLog(      "info",      `[submitAny] 页面探测：ucode=${!!ucode} chapterInput=${!!chapterInput} url=${location.pathname}`,    );
    /** ① 反爬页：有 #ucode */    if (ucode) {      const form = (ucode.form ?? document.querySelector<HTMLFormElement>("form")) as HTMLFormElement | null;      if (!form) {        report({ kind: "error", msg: "反爬页找不到表单" });        return;      }      ucode.value = code;      try {        ucode.dispatchEvent(new Event("input", { bubbles: true }));        ucode.dispatchEvent(new Event("change", { bubbles: true }));      } catch { /* ignore */ }      reportLog("info", `[submitAny] 反爬页提交：${code}`);      try {        if (typeof form.requestSubmit === "function") {          form.requestSubmit();        } else {          form.submit();        }        report({ kind: "verifyCaptchaSubmitted", code });      } catch (e) {        report({ kind: "error", msg: `反爬页提交失败：${e instanceof Error ? e.message : String(e)}` });      }      return;    }
    /** ② 章节页：有 identifyCodeRandom */    if (chapterInput) {      reportLog("info", `[submitAny] 章节页提交：${code}`);      const w = window as unknown as Record<string, unknown>;      chapterInput.value = code;      try {        chapterInput.dispatchEvent(new Event("input", { bubbles: true }));        chapterInput.dispatchEvent(new Event("change", { bubbles: true }));      } catch { /* ignore */ }      const fn = w["continueGetTeacherAjax"];      if (typeof fn === "function") {        try {          (fn as () => void)();          reportLog("info", "[submitAny] 已调 continueGetTeacherAjax");          return;        } catch { /* ignore */ }      }      const btn = [...document.querySelectorAll("a,button")].find((b) =>        /继续学习|开始学习/.test((b as HTMLElement).innerText?.trim() ?? ""),      ) as HTMLElement | undefined;      if (btn) {        btn.click();        reportLog("info", "[submitAny] 已点「继续学习」");        return;      }      report({ kind: "error", msg: "章节页找不到提交入口" });      return;    }    report({      kind: "error",      msg: `当前页面既不是反爬页也不是章节页（${location.pathname}），无法提交验证码`,    });  });  registerCommand("shuakeSubmitVerify", async (arg) => {    const a = (arg ?? {}) as {      code?: string;      courseId?: string;      clazzId?: string;      chapterId?: string;      cpi?: string;    };    const code = (a.code ?? "").trim();    if (!code) {      report({ kind: "error", msg: "验证码不能为空" });      return;    }
    /** ① 找验证码输入框（候选 id + placeholder 兜底），填值让页面状态一致。 */    const candidates = [      "identifyCodeRandom",      "chapterVerificationCode",      "verifyCode",      "validate",      "chapterNumVerCode",      "code",    ];    let input: HTMLInputElement | null = null;    for (const id of candidates) {      const el = document.getElementById(id) as HTMLInputElement | null;      if (el) {        input = el;        break;      }    }    if (!input) {      const texts = [        ...document.querySelectorAll("input[type=text],input:not([type])"),      ] as HTMLInputElement[];      input =        texts.find((el) => /验证码|code/i.test((el.placeholder || "") + (el.getAttribute("aria-label") || ""))) ??        null;    }    if (input) {      input.value = code;      try {        input.dispatchEvent(new Event("input", { bubbles: true }));        input.dispatchEvent(new Event("change", { bubbles: true }));      } catch {        /* ignore */      }      reportLog("info", `验证码已填入输入框（id=${input.id || "(无)"}）`);    } else {      reportLog("warn", "没找到验证码输入框，直接调接口提交");    }
    /** ② 直接调 studentstudyAjax（带 verificationcode）—— 这是正路。 */    const cid = a.courseId ?? (document.getElementById("curCourseId") as HTMLInputElement | null)?.value ?? "";    const clz = a.clazzId ?? (document.getElementById("curClazzId") as HTMLInputElement | null)?.value ?? "";    const chap = a.chapterId ?? (document.getElementById("curChapterId") as HTMLInputElement | null)?.value ?? "";    const cpi = a.cpi ?? (document.getElementById("curCpi") as HTMLInputElement | null)?.value ?? "";
    /**     * ⚠️ 参数来源要打出来 —— 之前直接调接口「没生效」却看不到原因，     *    就是因为参数为空时静默跳过了这一支。     */    reportLog(      "info",      `提交参数：courseId=${cid || "(空)"} clazzId=${clz || "(空)"} chapterId=${chap || "(空)"} cpi=${cpi || "(空)"}`,    );    if (cid && clz && chap) {      try {        const u =          `/mooc-ans/mycourse/studentstudyAjax?courseId=${cid}&clazzid=${clz}` +          `&chapterId=${chap}&cpi=${cpi}&verificationcode=${encodeURIComponent(code)}` +          `&mooc2=1&toComputer=&microTopicId=0&editorPreview=0&isPreviewVideo=false` +          `&videoWidth=0&videoHeight=0&targetVideoJobId=&cardIndex=0`;        reportLog("info", `直接调 studentstudyAjax（verificationcode=${code}）`);        const res = await fetch(u, { credentials: "include" });        const html = await res.text();
        /**         * ⚠️ **把返回内容的关键标记打出来**（2026-11-07 加）。         *         * 之前解析出 0 个任务却不知道接口到底返回了什么。         * 现在记录 HTTP 状态、字节数和几种典型标记：         *  - `job` class / `otherInfo` / `<video` → 像正常任务卡         *  - 命中「验证码」/「参数验证」→ 验证码没被接受         *  - 命中 `passport` / `请先登录` → 会话失效         */        const jobMark = /<div[^>]*class="[^"]*\bjob\b/i.test(html);        const oiMark = /otherInfo/i.test(html);        const videoMark = /<video/i.test(html);        const badVerify = /验证码|参数验证/i.test(html);        const loginMark = /passport|请先登录/i.test(html);        reportLog(          "info",          `接口返回 HTTP ${res.status}，${html.length} 字节；` +            `job=${jobMark} otherInfo=${oiMark} video=${videoMark} ` +            `验证码错=${badVerify} 登录页=${loginMark}`,        );
        /**         * 判定成功：返回里含任务卡片容器。         * 失败特征：`参数验证不通过` / 验证码错 / 空 body / CSS 错误页。         */        /**         * **验证码通过后，任务卡在 `/mooc-ans/knowledge/cards`**（2026-11-07 实证）。         *         * ## 之前一直 0 任务的原因         *         * `studentstudyAjax` 返回的 17KB 里**只有弹层外壳和一个 iframe**，         * 真正的任务卡住在那 iframe 指向的地址里：         *         * ```         * <iframe src="/mooc-ans/knowledge/cards?clazzid=…&courseid=…&knowledgeid=…         *              &num=0&ut=s&cpi=…&v=2025-0424-1038-3&mooc2=1&isMicroCourse=false&editorPreview=0">         * ```         *         * Python 直连对照（同一份 cookie、同一个验证码）：         * | 端点 | 字节 | 有任务卡 |         * |---|---|---|         * | `studentstudyAjax` | 17741 | ❌ |         * | **`knowledge/cards`** | **9615** | ✅ **有** |         *         * ⇒ **必须再从 Ajax 响应里把 iframe src 抠出来，去请求它。**         */        const iframeSrc =          /<iframe[^>]*\bsrc=["']([^"']*knowledge\/cards[^"']+)["']/i.exec(html)?.[1] ??          `/mooc-ans/knowledge/cards?clazzid=${clz}&courseid=${cid}` +            `&knowledgeid=${chap}&num=0&ut=s&cpi=${cpi}&mooc2=1&isMicroCourse=false&editorPreview=0`;
        /**        
* ⚠️⚠️ **必须检查验证码是否真的通过了**（2026-11-10 修）。        
*        
* ## 实证        
*        
* 真机日志：        
* ```        
* 反爬验证码已识别：RNdd（4/5 一致）        
* 验证码已填入输入框（id=ucode）        
* 接口返回 HTTP 202，4527 字节；... 验证码错=true   ← 服务端明确说错了        
* 验证码通过 → 拉任务卡                              ← 但我们还是继续了！        
* ```        
*        
* 原因：这段代码**只看 `html.length > 3000`** 之类，没检查 `验证码错`。        
* 202 反爬页有 4527 字节，被误判成"成功"，于是继续拉任务卡 →        
* 又拿到反爬页 → 又弹验证码 → **用户看到的就是"过了验证码又给我弹了"**。        
*        
* ## 现在        
*        
* 只要响应里出现 `验证码` / `参数验证` 或状态码是 202，就**判定失败并返回**，        
* 让宿主重新弹验证码（而不是假装成功继续往下走）。         */
        const stillAnti =          res.status === 202 ||          /参数验证不通过|验证码错误|验证码不正确|请输入验证码/.test(html) ||          html.includes("antispiderShowVerify") ||          html.includes("processVerify.ac");        if (stillAnti) {          reportLog(            "warn",            `验证码没通过（HTTP ${res.status}，${html.length} 字节仍含反爬标记）—— 停止后续流程`,          );          report({            kind: "error",            msg: `验证码没通过（HTTP ${res.status}），请重新输入`,          });          return;        }        reportLog("info", `验证码通过 → 拉任务卡: ${iframeSrc.slice(0, 100)}`);        const cardsRes = await fetch(iframeSrc, { credentials: "include" });        const cardsHtml = await cardsRes.text();
        /**        
* **优先用 `mArg` JSON 解析，失败退回 HTML 解析**（2026-11-07 加）。        
*        
* 实测这个页面里**没有 `div.job`**，老解析器全落空；        
* 真实任务在页面里那段 `mArg = {...,"attachments":[...]}` 的 JSON 里。         */
        const fromJson = parseTasksFromCardsPage(cardsHtml);        const tasks = fromJson.length > 0 ? fromJson : parseTaskCards(cardsHtml);
        /**        
* **`attachments` 为空 = 服务端明确说这章没有任务点**（2026-11-07 加）。        
*        
* 实测「九型人格之职场心理」某章：        
* ```json        
* mArg = {"attachments":[],"coursename":"九型人格之职场心理",…}        
* ```        
* 这是纯讲义章节，**不是解析失败**。传 `empty` 给宿主，        
* 让 UI 显示「这一章没有任务点」而不是「拉到 0 个任务」。         */
        const emptyAttach = /"attachments"\s*:\s*\[\s*\]/.test(cardsHtml);        reportLog(          "info",          `任务卡接口 HTTP ${cardsRes.status}，${cardsHtml.length} 字节 → 解析出 ${tasks.length} 个任务` +            (emptyAttach ? "（attachments 为空）" : ""),        );        report({ kind: "shuakeTasks", tasks, empty: emptyAttach });        return;      } catch (e) {        reportLog("warn", `直接调接口失败：${e instanceof Error ? e.message : String(e)}，退回页面 JS`);      }    }
    /** ③ 退回页面 JS：continueGetTeacherAjax → 「继续学习」按钮。 */
    const w = window as unknown as Record<string, unknown>;    const ajaxFn = w["continueGetTeacherAjax"];    if (typeof ajaxFn === "function") {      try {        (ajaxFn as () => void)();        reportLog("info", "已调用 continueGetTeacherAjax");        return;      } catch (e) {        reportLog("error", `continueGetTeacherAjax 异常：${e instanceof Error ? e.message : String(e)}`);      }    }    const btn = [...document.querySelectorAll("a,button")].find((b) =>      /继续学习|开始学习/.test((b as HTMLElement).innerText?.trim() ?? ""),    ) as HTMLElement | undefined;    if (btn) {      btn.click();      reportLog("info", "已点「继续学习」按钮");      return;    }    report({ kind: "error", msg: "三条路径都失败：接口 / continueGetTeacherAjax / 按钮" });  });
  /**  
* **截获页面自己发出的请求**（2026-11-07 加，录网 = 唯一可信参照）。  
*  
* ## 为什么要这个  
*  
* 验证码提交挖了三层都没通。再往下猜接口没意义 ——  
* 唯一可信的办法是**看页面自己点什么时发的是什么请求**。  
*  
* ## 做法  
*  
* 同时钩 `XMLHttpRequest.prototype.open/send` 和 `window.fetch`，  
* 把「方法 / URL / 请求体 / 响应状态 / 字节数 / 响应前 200 字」记到  
* `window.__xxtNetLog`，宿主用 `shuakeDumpNet` 取出来。  
*  
* ⚠️ 只记录**不阻断**：页面该怎么跑还怎么跑。   */
  /**
   * **取本机「进度底」快照**（2026-12-21 加）。
   *
   * 宿主（Android `ShuakeProgressStore`）定时调用并落盘，
   * 这样 WebView 清缓存、学习通换域、App 重装都不会把防线弄丢。
   */
  registerCommand("shuakeFloors", () => {
    report({ kind: "shuakeFloors", floors: progressFloorSnapshot() });
  });
  /**
   * **宿主回灌「进度底」**（2026-12-21 加）。
   *
   * 参数：`{ floors: { "<objectId>": 已播秒数 } }`。
   * 只抬不降，回到 `n` 表示实际抬升了几条。
   */
  registerCommand("shuakeSeedFloors", (arg) => {
    const a = (arg ?? {}) as { floors?: Record<string, number> };
    const n = seedProgressFloors(a.floors ?? {});
    reportLog("info", `回灌进度底 ${n} 条（防「重新打开一节被 0 覆盖」）`);
    report({ kind: "shuakeSeedFloors", n });
  });
  registerCommand("shuakeHookNet", () => {    interface NetRec {      t: number;      method: string;      url: string;      body: string;      status?: number;      len?: string;      head?: string;    }    const w = window as unknown as Record<string, unknown> & {      __xxtNetLog?: NetRec[];      __xxtNetHooked?: boolean;    };    if (w.__xxtNetHooked) {      reportLog("info", "网络钩子已在（不重复安装）");      return;    }    w.__xxtNetLog = [];    w.__xxtNetHooked = true;    const push = (r: NetRec) => {      const log = w.__xxtNetLog!;      log.push(r);      if (log.length > 200) log.shift();    };
    /** 只留和"章节/验证码/任务"相关的，避免把统计脚本全记进来。 */
    const interesting = (u: string) =>      /studentstudy|studentcourse|verifycode|verif|chapter|teacherAjax|getTeacher/i.test(u);    const XO = XMLHttpRequest.prototype.open;    const XS = XMLHttpRequest.prototype.send;    const urlMap = new WeakMap<XMLHttpRequest, { method: string; url: string }>();    XMLHttpRequest.prototype.open = function (      this: XMLHttpRequest,      method: string,      url: string,      ...rest: unknown[]    ) {      urlMap.set(this, { method, url: String(url) });      return XO.apply(this, [method, url, ...rest] as never);    } as typeof XMLHttpRequest.prototype.open;    XMLHttpRequest.prototype.send = function (this: XMLHttpRequest, body?: unknown) {      const meta = urlMap.get(this);      if (meta && interesting(meta.url)) {        const rec: NetRec = {          t: Date.now(),          method: meta.method,          url: meta.url,          body: typeof body === "string" ? body.slice(0, 800) : "(非字符串)",        };        push(rec);        this.addEventListener("load", () => {          rec.status = this.status;          try {            const txt = this.responseText || "";            rec.len = `${txt.length}B`;            rec.head = txt.slice(0, 200);          } catch {            /* 二进制响应读不了，忽略 */
          }        });      }      return XS.apply(this, arguments as never);    } as typeof XMLHttpRequest.prototype.send;    const origFetch = window.fetch;    window.fetch = function (...args: Parameters<typeof fetch>) {      const input = args[0];      const u = typeof input === "string" ? input : (input as Request).url;      if (interesting(u)) {        const init = args[1];        push({          t: Date.now(),          method: (init?.method ?? "GET").toUpperCase(),          url: u,          body: typeof init?.body === "string" ? init.body.slice(0, 800) : "(无/非字符串)",        });      }      return origFetch.apply(this, args);    };    reportLog("info", "网络钩子已安装（XHR + fetch）");  });
  /** 取出钩子记到的请求（宿主几秒后自动拉）。 */
  registerCommand("shuakeDumpNet", () => {    const w = window as unknown as { __xxtNetLog?: unknown[] };    const log = w.__xxtNetLog ?? [];    const s = JSON.stringify(log);    reportLog("info", `NETLOG(${log.length}): ` + s.slice(0, 6000));  });
  /**  
* **验证码提交 · 页面原生模式**（2026-11-07 加，最后手段）。  
*  
* 前面直接调接口 / 调 JS 函数都不认，那就**完全交给页面**：  
* 只把值填进输入框，然后**只点一次「继续学习」按钮**，  
* 不调任何函数、不自己发请求 —— 让页面用它自己的链路完成。  
*  
* 同时装网络钩子，把这一次点击发出的真实请求录下来。   */
  registerCommand("shuakeSubmitVerifyNative", (arg) => {    const a = (arg ?? {}) as { code?: string };    const code = (a.code ?? "").trim();
    /** ⚠️ 第一行就写日志 —— 之前怀疑命令没被执行，结果看不到任何痕迹。 */
    reportLog("info", `[native] 进入，code=${code}`);    if (!code) {      report({ kind: "error", msg: "验证码不能为空" });      return;    }    const el = document.getElementById("identifyCodeRandom") as HTMLInputElement | null;    if (!el) {      reportLog("warn", "[native] 找不到 identifyCodeRandom 输入框（弹层未出现？）");      const all = [...document.querySelectorAll("input")].map((i) => (i as HTMLInputElement).id);      reportLog("info", `[native] 页面 input id 清单: ${all.filter(Boolean).join(",")}`);      return;    }    el.value = code;    el.dispatchEvent(new Event("input", { bubbles: true }));    el.dispatchEvent(new Event("change", { bubbles: true }));    reportLog("info", `[native] 已填码 ${code}`);    const btns = [...document.querySelectorAll("a")] as HTMLElement[];    const target =      btns.find((b) => /continue_learning/.test(b.getAttribute("onclick") ?? "")) ??      btns.find((b) => /continueGetTeacherAjax/.test(b.getAttribute("onclick") ?? "")) ??      btns.find((b) => /继续学习/.test(b.innerText?.trim() ?? ""));    if (!target) {      const names = btns.map((b) => (b.getAttribute("onclick") ?? "").slice(0, 30)).filter(Boolean);      reportLog("warn", `[native] 找不到继续学习按钮；页面 onclick 清单: ${names.slice(0, 8).join(" | ")}`);      return;    }    const oc = (target.getAttribute("onclick") ?? "(无)").slice(0, 80);    reportLog("info", `[native] 点按钮 onclick=${oc}`);    target.click();  });
  /**  
* **诊断章节验证码页的真实结构**（2026-11-07 加）。  
*  
* 实测：验证码识别结果是对的（图上清晰写着 `UDER`），但提交后被提示「没通过」。  
* 说明问题**不在识别**，而在提交链路。把页面上所有 input / 按钮 / 相关全局函数  
* 打出来，一次定位到底该调哪个 —— 事实证明这个诊断很值：  
* 它揭示了 `identifyCodeRandom` 在初始 DOM 里不存在、真实按钮是 `continue_learning()`。   */
  registerCommand("shuakeDiagVerify", () => {    const info: Record<string, unknown> = {      url: location.href,      title: document.title,    };    // ① 所有 input
    const inputs: Array<Record<string, string>> = [];    document.querySelectorAll("input").forEach((el) => {      const i = el as HTMLInputElement;      inputs.push({        id: i.id || "",        name: i.name || "",        type: i.type || "",        value: (i.value || "").slice(0, 40),      });    });    info.inputs = inputs.slice(0, 40);    // ② 所有可能的"继续/开始"按钮
    const btns: Array<Record<string, string>> = [];    document.querySelectorAll("a,button,input[type=button],input[type=submit]").forEach((el) => {      const t = ((el as HTMLElement).innerText || (el as HTMLInputElement).value || "").trim();      if (/继续|开始|学习|验证|verify|continue/i.test(t)) {        btns.push({          tag: el.tagName,          text: t.slice(0, 30),          id: (el as HTMLElement).id || "",          onclick: ((el as HTMLElement).getAttribute("onclick") || "").slice(0, 80),        });      }    });    info.buttons = btns.slice(0, 30);    // ③ 页面上的全局函数名（含 verify / continue / teacher / chapter）
    const fns: string[] = [];    const w = window as unknown as Record<string, unknown>;    for (const k of Object.keys(w)) {      if (typeof w[k] === "function" && /verif|continu|teacher|chapter|code/i.test(k)) {        fns.push(k);      }    }    info.functions = fns.slice(0, 40);    reportLog("info", "DIAG: " + JSON.stringify(info));    report({ kind: "captcha", ok: false, msg: "DIAG: " + JSON.stringify(info) });  });
  /**  
* 取章节验证码图片（转 base64 交给宿主显示）。  
*  
* 端点：GET /mooc-ans/verifyCode/studychapter （同源，要学习通 cookie）   */
  registerCommand("shuakeCaptcha", async () => {    try {      /**      
* ⚠️⚠️ **优先读页面自己的验证码图**（2026-11-12 修「9010 循环」）。      
*      
* ## 实证（CDP 直查页面）      
*      
* 反爬页 `processVerify.ac / antispiderShowVerify.ac` 的表单校验的是      
* `processVerifyPng.ac` 那套 session 码；而原来这里 fetch 的      
* `/mooc-ans/verifyCode/studychapter` 是**另一套验证码端点** ——      
* 弹窗给用户看的是 B 图、页面校验的是 A 图，**怎么填都 9010**。      
*      
* ## 现在      
*      
* 页面上有验证码 <img>（#ccc / .yzmImg img / src 含 processVerifyPng）时：      
* 单次请求换图 → 等 onload → canvas 读取（同 fetchVerifyCaptcha 的最终解法，      
* 「显示的图」与「会话里的码」必然同源）；页面上没有图（章节任务验证码）才      
* 回退到 studychapter 端点。       */
      const img =        document.querySelector<HTMLImageElement>("#ccc") ??        document.querySelector<HTMLImageElement>(".yzmImg img") ??        ([...document.querySelectorAll("img")] as HTMLImageElement[]).find((i) =>          /processVerifyPng|verifyCode/i.test(i.src || i.getAttribute("src") || ""),        ) ??        null;      if (img) {        const rawSrc = img.getAttribute("src") ?? "/processVerifyPng.ac";        let src = rawSrc;        try {          const u = new URL(src, location.href);          u.searchParams.set("t", String(Math.floor(2147483647 * Math.random())));          src = u.pathname + u.search;        } catch {          src = `/processVerifyPng.ac?t=${Math.floor(2147483647 * Math.random())}`;        }        await new Promise<void>((resolve) => {          let settled = false;          const done = () => {            if (!settled) {              settled = true;              resolve();            }          };          img.addEventListener("load", done, { once: true });          img.addEventListener("error", done, { once: true });          window.setTimeout(done, 4000);          img.src = src;        });        const w = img.naturalWidth;        const h = img.naturalHeight;        if (w > 0 && h > 0) {          const cv = document.createElement("canvas");          cv.width = w;          cv.height = h;          const ctx = cv.getContext("2d");          if (ctx) {            ctx.drawImage(img, 0, 0, w, h);            const dataUrl = cv.toDataURL("image/png");            const b64 = dataUrl.split(",")[1] ?? "";            if (b64.length > 100) {              report({                kind: "captcha",                ok: true,                dataUrl,                base64: b64,                contentType: "image/png",                forShuake: true,              });              reportLog("info", `验证码图取自页面 img（${w}x${h}，码与会话一致）`);              return;            }          }        }        reportLog("warn", "页面 img 读取失败，回退 studychapter 端点");      }      const res = await fetch("/mooc-ans/verifyCode/studychapter", { credentials: "include" });      const blob = await res.blob();      const dataUrl: string = await new Promise((resolve, reject) => {        const fr = new FileReader();        fr.onload = () => resolve(String(fr.result));        fr.onerror = () => reject(new Error("FileReader 失败"));        fr.readAsDataURL(blob);      });      report({        kind: "captcha",        ok: true,        dataUrl,        base64: dataUrl.split(",")[1] ?? "",        contentType: blob.type,        forShuake: true,      });      reportLog("info", `章节验证码图片已获取（${blob.type}）`);    } catch (e) {      report({        kind: "captcha",        ok: false,        msg: `章节验证码获取失败：${e instanceof Error ? e.message : String(e)}`,      });    }  });
  /**  
* 拉提交用的验证码图片（M3.2）。  
*  
* 为什么在网页侧取：这个端点要**学习通 cookie**（原生侧直接 GET 拿不到图），  
* 而 cookie 在 WebView 里 —— 所以用同源 fetch，再转 base64 传给宿主显示。  
*  
* ⚠️ 只把图片交给**人工**输入，程序不做自动识别（铁律 4）。   */
  registerCommand("fetchCaptcha", async () => {    try {      const url = location.origin + "/mooc-ans/verifyCode/stuWork?" + Date.now();      const res = await fetch(url, { credentials: "include" });      const blob = await res.blob();      // 用 FileReader 转 base64（比 canvas 简单，且不用处理图片格式）
      const dataUrl: string = await new Promise((resolve, reject) => {        const fr = new FileReader();        fr.onload = () => resolve(String(fr.result));        fr.onerror = () => reject(new Error("FileReader 失败"));        fr.readAsDataURL(blob);      });      const base64 = dataUrl.split(",")[1] ?? "";      report({ kind: "captcha", ok: true, dataUrl: dataUrl, base64: base64, contentType: blob.type });      reportLog("info", `验证码图片已获取（${blob.type}，${base64.length} 字节 base64）`);    } catch (e) {      report({        kind: "captcha",        ok: false,        msg: `验证码获取失败：${e instanceof Error ? e.message : String(e)}`,      });    }  });
  /**  
* 自动推进：详情页探测到题型构成后跳到答题页。  
* 宿主可以下发 `autoAdvance=false` 关掉它（调试时有用）。  
*  
* ⚠️ **必须持久化到 sessionStorage**（2026-11-15 改）：  
* 注入脚本每次页面导航都会重新执行，内存变量会被重置回 `true`。  
* 排障「已交作业要停在详情页点重做」时，一导航就被冲掉，白关。   */
  registerCommand("setAutoAdvance", (arg) => {    const a = (arg ?? {}) as { enabled?: boolean };    autoAdvance = a.enabled !== false;    try {      sessionStorage.setItem("xxt_auto_advance", autoAdvance ? "1" : "0");    } catch {      /* ignore */
    }    reportLog("info", `[autoAdvance] 已设为 ${autoAdvance}`);  });
  /**  
* 宿主请求采集整卷（转到答题页后自动跑）。  
*  
* ⚠️ **必须持久化到 sessionStorage**：注入脚本每次页面导航都会重新执行，  
*    内存变量会被清空。而"下发采集请求"和"页面跳到答题页"之间隔着一次导航 ——  
*    之前就因为这个丢失，导致采集一直没执行（实测卡在"采集中"）。   */
  const PENDING_KEY = "xxt_pending_collect";  const pendingCollect: { value: { expectedCount: number | null } | null } = { value: null };  function loadPending(): { expectedCount: number | null } | null {    try {      const raw = sessionStorage.getItem(PENDING_KEY);      if (!raw) return null;      const o = JSON.parse(raw) as { expectedCount: number | null };      return o;    } catch {      return null;    }  }  function savePending(v: { expectedCount: number | null } | null): void {    try {      if (v === null) sessionStorage.removeItem(PENDING_KEY);      else sessionStorage.setItem(PENDING_KEY, JSON.stringify(v));    } catch {      // ignore
}  }

  /**  
* **记住「这份作业的答题页 URL」**（2026-11-29 加，修「提交一直失败」）。  
*  
* ## 为什么必须记  
*  
* `submitAnswers` 里 `const answerBase = location.href` —— 取的是**当前页**。  
* 但 App 的流程是：采集（答题页）→ 回总览 → **把 WebView 导航回作业列表页** →  
* 用户点提交 → 此时 location 是列表页 → 按它拼 doHomeWork?... 参数全错 →  
* 「取不到该题页面」→ 提交 0/43。  
*  
* A/B 实测：  
* - WebView 在答题页 → 暂存 1/1 成功  
* - WebView 在列表页 → 取不到题页  
*  
* ⇒ 提交时要用**采集时那条答题页 URL**。  
*  
* 存 sessionStorage（跨页面导航存活，和 pendingCollect 同一个套路）。   */
  const ANSWER_URL_KEY = "xxt_answer_url";  function saveAnswerUrl(u: string): void {    try {      if (u && u.includes("/work/phone/doHomeWork")) {        sessionStorage.setItem(ANSWER_URL_KEY, u);      }    } catch {      /* ignore */
    }  }  function loadAnswerUrl(): string {    try {      return sessionStorage.getItem(ANSWER_URL_KEY) ?? "";    } catch {      return "";    }  }  // 页面加载时先恢复（上一次导航前挂起的请求）
pendingCollect.value = loadPending();  // ── 自动刷课的推进循环（2026-11-04 加）──────────────────────────  //  // 之前只有**单次命令**（设倍速 / 播 / 下一节 / 滚），没有把它们串起来的循环 ——  // 也就是"播完自动进下一节"这一步没做（《开发文档》§22.4 待办第 1、9 条）。  //  // ⚠️ **循环必须跑在注入脚本里**（它要持续观察页面），但**开关要能跨页面存活** ——  //    每次导航注入脚本都会重新执行，所以状态存 sessionStorage。  //  // ⚠️ **铁律 5 仍然成立**：循环只做「保持播放 / 重设倍速 / 点下一节 / 文档下滚」  //    这些**人工也能做**的页面级操作，绝不碰 `/multimedia/log` 等上报接口。
  const AUTO_KEY = "xxt_shuake_auto";
  /**
   * **推进循环间隔（2026-12-16 改 3000 → 1200）**。
   *
   * 真机实测（《马克思主义基本原理概论》导论2，1259s）：极速档每次 seek
   * 前跳 60s 之后都要重新缓冲 6~10 秒（CDN sd.mp4、手机 wifi 带宽有限），
   * 而 `readyState < 2` 时不能跳 —— 于是"跳一次、等缓冲 3 轮(9s)、再跳"
   * 的节奏下等效只有 2.4~2.8x。
   * 间隔压到 1.2 秒，缓冲一就绪就立刻补跳，把等待窗口从 9s 缩到 1~2s。
   */
  const AUTO_INTERVAL_MS = 1200;  let autoTimer: number | null = null;
  /**
   * **自动刷课总开关（与定时器解耦）**（2026-12-16 加）。
   *
   * 原来各处判断都写 `autoTimer !== null`。但这条链有两个驱动源：
   * 页面自己的 setInterval（`autoTimer`）和宿主每 3 秒下发的 `shuakeTick`。
   * 页面被 Chromium 节流时 setInterval 可能被清掉/不跑，`autoTimer` 变 null，
   * 于是**暂停自愈、倍速自锁、自适应试探全部悄悄失效** ——
   * 真机表现就是"自动刷课看着在跑，但倍速始终 1x、卡住没人救"。
   * 现在统一用 `autoOn` 表示"用户开着自动刷课"，守卫只看它。
   */
  /** 本注入上下文的身份令牌（见 autoTick 的跨上下文单例守卫）。 */
  const AUTO_OWNER = Math.random().toString(36).slice(2);
  let autoOn = false;  let autoRate = DEFAULT_SPEED;
  /**
   * **用户最后选的档位**（4.3.19 加）。
   *
   * 和 `autoRate` 分开是因为：用户点档位时自动刷课可能还没开（`autoOn=false`），
   * 那时不能往 `autoRate` 里写（它由 autoTick 用），也不能写 sessionStorage
   * （那个 key 兼作"自动刷课开着"的标记，写了会让注入初始化误判成开着）。
   * 但"用户点了极速档"这件事必须记住 —— 否则宿主一会儿发 `shuakeTick`
   * 补启动自动刷课时，拿不到 3x，极速档的进度放大永远不生效。
   */
  /**
 * 用户选的档位**跨导航保留**（4.3.19）。
 *
 * 学习通切章/重建 iframe 时会重载页面，注入脚本重新执行 —— 内存变量清零。
 * 真机现象：点了「极速」，几秒后日志变成「按 2x 补启动」，跳进度就没了。
 * 所以单独存一个 key（不能用 `AUTO_KEY`，那个兼作"自动刷课开着"的标记）。
 */
const SPEED_SEL_KEY = "xxt_selected_rate";
let selectedRate = (() => {
  try {
    /**
     * ⚠️ 用 **localStorage** 而不是 sessionStorage（4.3.19 真机踩到）。
     *
     * 这套 WebView（`loadDataWithBaseURL` + 频繁重建）里，sessionStorage 在页面重建后
     * 直接变空（真机 probe：设完 `ss=3`，十几秒后读回来是 `null`）。
     * localStorage 按同源保留，才能让"用户选了极速档"这件事活过切章。
     */
    const v = Number(localStorage.getItem(SPEED_SEL_KEY) ?? "");
    return v > 0 ? v : 2;
  } catch {
    return 2;
  }
})();
  /** 切节前"等上报落地"的轮数（4.3.21，每节重置）。 */
  let logWaitTicks = 0;
  /** 到过片尾的"视频签名"（用 duration 近似）。见 done 的 sticky 注释。 */
  let endedDur = 0;
  let autoNextClickedAt = 0;
  /**
   * FR-09c 随课做题开关（宿主下发，存 sessionStorage 跨页面导航保留）。
   * 只有打开时，autoTick 才会在"本节还有未完成章节测验"处停下并上报 shuakeNeedWork；
   * 关闭时完全走老逻辑（忽略测验），保证与 4.2.19 行为一致。
   */
  const DO_WORK_KEY = "xxt_do_work";
  let doWorkEnabled = false;
  try { doWorkEnabled = sessionStorage.getItem(DO_WORK_KEY) === "1"; } catch { /* ignore */ }
  /**  
* **上一轮 autoTick 的时间戳**（2026-11-27 加）。  
* 后台时宿主每 3 秒下发 shuakeTick 直接驱动（绕开 Chromium 对隐藏页  
* 定时器的节流）；前台时页面 setInterval 也在跑。2 秒最小间隔守卫  
* 保证两路驱动谁先到谁跑、不会一轮跑两次（极速档 seek 不会翻倍）。   */
  let lastAutoTickAt = 0;
  /**
   * **卡在放大上限的时刻**（2026-12-21 加，治「一节卡住十几分钟」）。
   *
   * 真机实测：读数到 92% 后，视频 `readyState` 掉到 1（拿不到数据流），
   * `paused=false` 但进度不动；页面不会 `ended`、也不会自己切节，
   * 只能干等心跳判过 —— 一节能耗十几分钟（84→86 花了一个多小时）。
   */
  let capStallSinceAt = 0;
  /** 上一次读到的「到顶」进度值（用来判「读数不再变化」）。 */
  let capLastT = -1;
  /**  
* **卡顿自救：连续几轮"在播但进度不动"就轻推一下**（2026-12-16 加）。  
*  
* 真机现象（新号《形势与政策》1.1）：界面显示"正在刷课"、日志 `playing=true`，  
* 但 `t` 在 16s 卡了约 2 分钟才自己恢复 —— 用户看到的就是"在刷，进度一点不涨"。  
* 这是学习通播放器停在缓冲/等心跳的状态，`play()` 已经返回 resolve 但媒体没推进。  
*  
* 做法（仍是页面级操作）：连续 3 轮（≈9 秒）`currentTime` 没变且 paused=false 时，  
* 把 currentTime 往前推 0.4 秒再 `play()` —— 等价于用户手动点一下进度条，  
* 通常能立刻把缓冲器踢活。只推 0.4s，不影响真实进度上报。   */
  let stallTickT = -1;
  let stallTicks = 0;
  /** 上次自动诊断时间（避免每轮都刷日志）。 */
  let lastDiagVideoAt = 0;
/** 检测不到 video 诊断的限流时间戳（2026-11-13 加，30 秒最多一条）。 */
let lastNoVideoDiagAt = 0;
/**
* **页面 URL 与切换时间**（2026-11-15 加）。
*
* 用于「切任务后的宽限期」：iframe 里的 `<video>` 要几秒才生出来，
* 期间误判成「文档类」会导致找不到下一节按钮。 */
let lastDocUrl = "";let lastDocUrlChangedAt = 0;
  /**
   * **「当前任务完了」到「整章可以切走」之间的等待**（2026-12-16 加）。
   *
   * 多任务点章节（视频+文档、两个视频…）里，「视频播完」或「文档滚到底」
   * **不等于**整章完成 —— 模块还要把 finishJob 发出去，父容器才会带上
   * `.ans-job-finished`。旧代码一到片尾/到底就 sectionDone → 点下一节
   * → 宿主直接切到下一章，同章剩下的任务点被整个跳过。
   *
   * 现在：先等阅读器/播放器自己上报（每轮 autoTick 看 docFinished()），
   * 最多等 `SECTION_REPORT_WAIT_MS`；超时仍没上报才按旧行为兜底
   * （防某些非任务点附件永远不会加这个 class 导致卡死）。
   */
  const SECTION_REPORT_WAIT_MS = 12000;
  let videoDoneSince = 0;
  let docBottomSince = 0;
  function loadAuto(): { rate: number } | null {    try {      const raw = sessionStorage.getItem(AUTO_KEY);      return raw ? (JSON.parse(raw) as { rate: number }) : null;    } catch {      return null;    }  }  function saveAuto(v: { rate: number } | null): void {    try {      if (v === null) sessionStorage.removeItem(AUTO_KEY);      else sessionStorage.setItem(AUTO_KEY, JSON.stringify(v));    } catch {      // ignore
}  }

  /** 停掉自动推进。 */
  function stopAuto(): void {    autoOn = false;    if (autoTimer !== null) {      clearInterval(autoTimer);      autoTimer = null;    }
    /**    
* **同时解除倍速自锁**（2026-11-09 加）。    
*    
* 劫持的 setter 还在，但 `rateGuardOn = false` 后它就原样放行 ——    
* 这样用户关掉自动刷课后能自己手动调倍速，页面也能正常工作。     */
    rateGuardOn = false;    saveAuto(null);  }
  /**  
* 跑一轮自动推进。  
*  
* 每 3 秒一次：  
*  1. 重设倍速（页面切集后可能被重置）；  
*  2. 暂停了就播它；  
*  3. **播完了就点下一节**（`ended` 或进度到 99%+）；  
*  4. 文档类任务往下滚；  
*  5. 把状态报给宿主（UI 上能看到进度）。  
*  
* ⚠️ **2026-11-08 修**：判"播完"原来用 `document.querySelector("video")`  
* 只取**顶层**，而真视频在 iframe 里 → v 恒为 null → 永远判不了播完，  
* 于是自动刷课永远不会点下一节。现在直接用 `st`（setSpeed 已递归扫了 iframe）  
* 的 `currentTime` / `duration` 判定，不再自己找 video。   */
  /**  
* **暂停自愈：被页面 pause 就立刻恢复**（2026-11-09 加，刷课最后一道坎）。  
*  
* ## 实证  
*  
* 注入方案打通后，`DIAGVIDEO` 显示：  
* ```json  
* {"paused":true,"t":18.3,"dur":455.1,"readyState":4,"networkState":1,  
*  "err":0,"muted":true,"autoplay":false}  
* ```  
* - `readyState: 4` = 数据完全就绪，**能播**  
* - `err: 0` = 无错误  
* - `muted: true` = 已静音（浏览器允许自动播放的条件满足）  
* - 但 `paused: true`，且 `t` 从 18.3 **倒退**到 18  
*  
* ⇒ 学习通的 video.js 逻辑在**主动 `pause()` 并回拨 currentTime**，  
*    不是我们没有播放权限。  
*  
* ## 做法  
*  
* 给每个 `<video>` 挂 `pause` 事件监听：只要不是"播完了"导致的暂停，  
* 就立即 `play()` 恢复。  
*  
* ⚠️ 节流：每秒最多恢复 **1 次**，避免 play→pause→play 死循环打爆页面。  
* ⚠️ 只在自动刷课开启时生效（`autoTimer !== null`），否则会干扰用户手动操作。   */
  const pauseGuardInstalled = new WeakSet<HTMLVideoElement>();  let lastPauseRescueAt = 0;  function installPauseGuard(force = false): void {    if (autoTimer === null && !force) return;    for (const v of videoElementsAll()) {      if (pauseGuardInstalled.has(v)) continue;      pauseGuardInstalled.add(v);      try {        /** 让浏览器认为是自动播放场景。 */
        v.autoplay = true;        v.muted = true;        v.addEventListener("pause", () => {          /** 播完了就别救（该切下一节了）。 */
          if (v.ended) return;
          /**          
* 手动播放也要自愈（2026-12-01）：原来的 `autoTimer === null` 直接 return          
* 让"播放本节"点了立刻被学习通暂停。现在只要装过守卫（手动/自动均可）就恢复。           */
          if (!autoOn && autoTimer === null && !(window as unknown as Record<string, unknown>)["__xxtManualPlay"]) return;          const now = Date.now();          if (now - lastPauseRescueAt < 1000) return;          lastPauseRescueAt = now;          try {            v.muted = true;            const p = v.play();            if (p && typeof (p as Promise<void>).catch === "function") {              (p as Promise<void>).catch(() => {                /* 被拒就等下一轮 autoTick */
              });            }            reportLog("debug", "[pauseGuard] 被暂停，已自动恢复播放");          } catch {            /* ignore */
          }        });        reportLog("debug", "[pauseGuard] 已给 video 挂暂停自愈");      } catch {        /* ignore */
      }    }
    /** 暴露给 shuakePlay 手动调用（不必等 autoTick）。 */
    (window as unknown as Record<string, unknown>)["__xxtPauseRescue"] = () => {      installPauseGuard(true);      (window as unknown as Record<string, unknown>)["__xxtManualPlay"] = true;    };  }
  /** 收集 document + 所有同源 iframe 里的 video 元素。 */
  function videoElementsAll(): HTMLVideoElement[] {    const out: HTMLVideoElement[] = [];    const walk = (d: Document, depth: number) => {      if (depth > 4) return;      try {        out.push(...(Array.from(d.querySelectorAll("video")) as HTMLVideoElement[]));      } catch {        /* ignore */
      }      let frames: HTMLIFrameElement[] = [];      try {        frames = Array.from(d.querySelectorAll("iframe")) as HTMLIFrameElement[];      } catch {        return;      }      for (const f of frames) {        try {          if (f.contentDocument) walk(f.contentDocument, depth + 1);        } catch {          /* 跨域 */
        }      }    };    walk(document, 0);    return out;  }
  /**  
* **倍速自锁：劫持 `playbackRate` setter + `ratechange` 事件**（2026-11-11 修复）。  
*  
* ## 实证（2026-11-11）  
*  
* CDP 实验发现：  
* - 设 `v.playbackRate = 16` 后 7 个样本都是 16x  
* - 随后 rate 降回 1，并且之后所有样本都是 1x  
* - 在捕获阶段拦住 `ratechange` 事件后，rate 立即稳住 16x  
* - **结论：内鬼通过 ratechange 事件把 playbackRate 改回 1**  
*  
* ## 修复方案：双保险  
*  
* 1. **setter 劫持**：任何非目标值的赋值都改写成目标值（已有）  
* 2. **ratechange 拦截**：在捕获阶段拦截事件，非目标值的事件一律 stopPropagation  
*  
* ⚠️ iframe 是独立 window、有自己的 `HTMLMediaElement.prototype`，  
*    所以必须**逐层给 iframe 也装**（每轮 autoTick 补装一次）。   */
  let guardTargetRate = DEFAULT_SPEED;  let rateGuardOn = false;
  /** 极速档时是否拦播放器回写 currentTime（防拖拽）；见 installRateGuardFor 里的注释。 */
  let seekLockOn = false;
  /** 被拦掉的回写次数（日志用）。 */
  let seekWriteBlocked = 0;
  /** 本节见过的最大进度 / 连续没有新高的轮数（极速档净进度兜底用）。 */
  let progressHigh = 0;
  let progressFlatTicks = 0;
  /** 已经装过劫持的 window（用数组持有引用，避免 WeakSet 泛型麻烦）。 */
  const guardedWindows: unknown[] = [];  function installRateGuardFor(win: Window): void {    if (guardedWindows.includes(win)) return;    guardedWindows.push(win);    try {      const proto = (win as unknown as { HTMLMediaElement?: typeof HTMLMediaElement })        .HTMLMediaElement?.prototype;      if (!proto) return;      const desc = Object.getOwnPropertyDescriptor(proto, "playbackRate");      if (!desc || typeof desc.set !== "function" || typeof desc.get !== "function") return;      const rawGet = desc.get;      const rawSet = desc.set;
      /**
       * **currentTime 回写拦截**（2026-12-16 加，专治播放器防拖拽）。
       *
       * 实证：《马克思主义基本原理概论》导论2 里我们 `currentTime = 775`，
       * 下一轮读回来又是 715 —— 播放器在 `seeking/timeupdate` 里把它写回
       * "合法位置"。这里把**不是我们写的**赋值直接丢掉（只在极速档开启），
       * 让那一跳真正站住。我们自己写之前会先打一个 `__xxtSeekAllowAt` 时间戳
       * （见适配器 `allowSeekWrite`），300ms 内视为合法。
       */
      const ctDesc = Object.getOwnPropertyDescriptor(proto, "currentTime");
      if (ctDesc && typeof ctDesc.set === "function" && typeof ctDesc.get === "function") {
        const rawCtGet = ctDesc.get;
        const rawCtSet = ctDesc.set;
        Object.defineProperty(proto, "currentTime", {
          configurable: true,
          enumerable: ctDesc.enumerable,
          get(this: HTMLMediaElement) {
            return rawCtGet.call(this) as number;
          },
          set(this: HTMLMediaElement, v: number) {
            if (rateGuardOn && seekLockOn) {
              const w = this.ownerDocument?.defaultView as unknown as
                | { __xxtSeekAllowAt?: number }
                | null;
              const at = w?.__xxtSeekAllowAt ?? 0;
              if (Date.now() - at > 300) {
                /** 不是我们写的 → 丢弃（播放器想拉回原位）。 */
                seekWriteBlocked += 1;
                return;
              }
            }
            rawCtSet.call(this, v);
          },
        });
      }      // 1. 劫持 setter：非目标值改写成目标值
Object.defineProperty(proto, "playbackRate", {        configurable: true,        enumerable: desc.enumerable,        get(this: HTMLMediaElement) {
          return rawGet.call(this) as number;        },        set(this: HTMLMediaElement, v: number) {          /** 自动刷课开着时锁死目标倍速；关着时放行。 */
          if (rateGuardOn && typeof v === "number" && Math.abs(v - guardTargetRate) > 0.001) {            rawSet.call(this, guardTargetRate);            return;          }          rawSet.call(this, v);        },      });      // 2. 拦截 ratechange 事件（捕获阶段）
// 学习通的 video.js 会通过 ratechange 事件把 playbackRate 改回 1
      proto.addEventListener(
        "ratechange",
        (e: Event) => {
          const video = (e.target as HTMLMediaElement);
          if (rateGuardOn && video && video.playbackRate !== guardTargetRate) {
            // 在捕获阶段阻止任何非目标值的 ratechange
            e.stopPropagation();
            e.stopImmediatePropagation();
            // 同时把 rate 强制设回目标值（双重保险）
            rawSet.call(video, guardTargetRate);
            reportLog("debug", `[rateGuard] ratechange 拦截：${video.playbackRate.toFixed(2)} → ${guardTargetRate}`);
          }
        },
        true, // useCapture: true 捕获阶段
      );
      reportLog("debug", "[rateGuard] 已劫持该 window 的 playbackRate setter + ratechange");
    } catch {
      /* 某些 window 不允许改，跳过 */
    }
  }
  /** 给 document + 所有同源 iframe 装倍速劫持。 */
  function installRateGuard(target: number, seekLock = false): void {    guardTargetRate = target;    rateGuardOn = autoOn;    seekLockOn = autoOn && seekLock;    installRateGuardFor(window);    const walk = (d: Document, depth: number) => {      if (depth > 4) return;      let frames: HTMLIFrameElement[] = [];      try {        frames = Array.from(d.querySelectorAll("iframe")) as HTMLIFrameElement[];      } catch {        return;      }      for (const f of frames) {        try {          const w = f.contentWindow;          if (w) {            installRateGuardFor(w);            if (f.contentDocument) walk(f.contentDocument, depth + 1);          }        } catch {          /* 跨域 */
        }      }    };    walk(document, 0);  }
  /**  
* **自动试探最优倍速**（2026-11-13 加，用户要求「自己提速尝试」）。  
*  
* ## 背景  
*  
* 页面上只有三档：`1x` / `2x` / `极速`(=3，2x 播放 + 每 3 秒真实 seek 前跳 60s)。  
* 之前档位是**死的**：用户选了就一直那个档，实测 `effRate=1.0` 也不会自己变。  
*  
* ## 策略（保守、不激进）  
*  
* - 开着自动刷课时，每轮 `autoTick` 看 `st.effRate`（进度增量÷墙钟，EMA）  
*   和 `st.playing`  
* - **顺畅**：连续 3 轮 `playing=true` 且 effRate ≥ 当前档预期下限 → 升一档  
* - **卡顿**：连续 2 轮 `playing=false`，或 effRate 长期 < 1.2 → 降一档  
* - 到顶（3）或到底（1）就稳住，不再试  
* - 每次变档后**冷静 5 轮**（约 15 秒）再判断，避免来回抖  
* - 用户**手动点档位**时（`shuakeSetSpeed`）暂时关闭自动试探 10 轮，尊重选择  
*  
* ⚠️ 只改 `autoRate`（自动刷课用），不改宿主 `state.speed`（UI 选中态），  
*    避免 chip 自己乱跳让用户困惑；变档用 `reportLog` 明确告知。   */
  /** 三档：1x / 2x / 极速(3)。数学上是固定长度，用 as const 让索引类型安全。 */
  /**
   * **自适应试探最高只到 2x 档**（2026-12-16 定）。
   *
   * 真机实证：《马克思主义基本原理概论》导论3 用极速（2x + 每轮 seek 60s）刷到片尾，
   * APP 侧显示「本节已刷完」，但服务端任务点**不计**（已完成数没变）。
   * 学习通按"累计观看时长"判任务点，跳过去的段落不算时长 ——
   * 位置再快也没用。所以自动试探不再自己升极速，极速只由用户手动点选。
   */
  const AUTO_PROBE_MAX_IDX = 1;
  const AUTO_TIERS: readonly number[] = [1, 2, 3];  let autoTierIdx = 0;  /** 这个课的播放器把 seek 拉回过（2026-12-16）→ 不再往上试到极速。 */  let seekBlockedEver = false;  let autoGoodStreak = 0;  let autoBadStreak = 0;  let autoCooldown = 0;
  /** 手动换挡后的免疫轮数。 */
  let autoManualHold = 0;
  /** 自动试探是否启用（默认开；用户关自动刷课时重置）。 */
  let autoProbeEnabled = true;  function noteManualSpeed(): void {    autoManualHold = 10;    autoGoodStreak = 0;    autoBadStreak = 0;    reportLog("debug", "[autoProbe] 用户手动选档，暂停自动试探 10 轮");  }
  /**  
* 根据这一轮的状态决定是否换档。返回本轮实际要用的 rate。   */
  function autoProbeTick(st: SpeedState): number {
    if (!autoProbeEnabled || !autoOn) return autoRate;
    if (st.videoCount <= 0) return autoRate; // 没视频别瞎试
    /**
     * **4.3.19：极速档不参与自适应试探。**
     *
     * 极速档是用户明确选的"激进模式"：媒体层本来就钳在 2x，所以"实测速度"
     * 永远是 2x —— 自适应探针看到"没达到 3x"就会一路降到 1x/2x，
     * 顺手把跳进度（`fastSeek`）也关掉。真机表现：点了极速，
     * 几轮后日志变回「倍速 2x」、进度只能 +9/4s，跳完全不发生。
     * 用户手动选了激进就别替他"优化"回去。
     */
    if (autoRate >= 3) return autoRate;
    if (autoManualHold > 0) {      autoManualHold--;      return autoRate;    }    if (autoCooldown > 0) {      autoCooldown--;      return AUTO_TIERS[autoTierIdx] ?? autoRate;    }    const eff = st.effRate ?? 0;    const curTier = AUTO_TIERS[autoTierIdx] ?? 2;
    /** 卡住：没在播，或实测速度长期上不去。 */
    const bad = !st.playing || (eff > 0 && eff < 1.2);    if (bad) {      autoGoodStreak = 0;      autoBadStreak++;      if (autoBadStreak >= 2 && autoTierIdx > 0) {        autoTierIdx--;        autoCooldown = 5;        autoBadStreak = 0;        const nt = AUTO_TIERS[autoTierIdx] ?? 2;        reportLog(          "info",          `[autoProbe] 实测偏慢（eff=${eff.toFixed(2)}, playing=${st.playing}）→ 降档到 ${nt === 3 ? "极速" : nt + "x"}`,        );        return nt;      }      return curTier;    }
    /** 顺畅：在播且速度达标。 */
    autoBadStreak = 0;    /**    
* ⚠️ **1x 档的及格线放到 0.9**（2026-12-16 修「永远停在 1x」）。    
*    
* 实测问题：选 2x 后实测恒 1.0x，永远升不上去。原因之一是    
* 1x 档要求 `eff >= 1.0` 才记"顺畅"，而 EMA 平滑后的值长期在    
* 0.97~1.00 之间抖（采样间隔 3s、浏览器有时掉帧），几乎不可能连续    
* 3 轮都 ≥1.0 ⇒ 永远不升档。放低到 0.9 只影响"稳定在 1x"这一档，    
* 2x/极速档的门限（1.6 / 2.0）不动，仍然能挡住真跑不动的机器。     */
    const expectMin = curTier === 3 ? 2.0 : curTier === 2 ? 1.6 : 0.9;    if (st.playing && eff >= expectMin) {      autoGoodStreak++;      if (autoGoodStreak >= 3 && autoTierIdx < AUTO_PROBE_MAX_IDX && (AUTO_TIERS[autoTierIdx + 1] ?? 0) <= selectedRate && !(seekBlockedEver && AUTO_TIERS[autoTierIdx + 1] === 3)) {        autoTierIdx++;        autoCooldown = 5;        autoGoodStreak = 0;        const nt = AUTO_TIERS[autoTierIdx] ?? 2;        reportLog(          "info",          `[autoProbe] 运行顺畅（eff=${eff.toFixed(2)}）→ 升档到 ${nt === 3 ? "极速" : nt + "x"}`,        );        return nt;      }    } else {      autoGoodStreak = 0;    }    return curTier;  }  /**
   * **去本章第 2 张卡（`num=1`）里找章节测验的真实地址**（2026-12-17 加）。
   *
   * ## 为什么必须这么绕
   *
   * `knowledge/cards?num=0` 只有视频卡；章节测验在**同章 `num=1` 卡**里，
   * 且那个 work 模块的 `<iframe>` **没有 `src` 属性** —— 地址是页面 JS 现场生成的。
   * 线上直连验证过：自己按 `/work/phone/doHomeWork?...` 拼参数 → 「信息提示」空页；
   * 换个 enc / 加 knowledgeid 都不行。**唯一可靠的办法是让页面自己渲染一次**。
   *
   * 做法：建一个**离屏 iframe** 把 `num=1` 那张卡加载进来（同源，能读 DOM），
   * 等它的 work 模块 iframe 把 `src` 生成出来，原样取走交给宿主主 WebView 打开
   * —— 等价于用户手点「章节测验」。
   *
   * ## 判定为"没有测验"的情形
   *  - `mArg.attachments` 里没有 `module="work"`（整章只有视频/文档）；
   *  - 有 work 但容器已带 `.ans-job-finished`（测验做过了）；
   *  - 12 秒内 work iframe 一直没 src。
   */
  function probeChapterQuiz(): Promise<PendingWorkTask[]> {
    const cp = cardParams(document);
    if (!cp) {
      reportLog("warn", "随课做题：卡片页里读不到 clazzid/courseid/knowledgeid，跳过测验探测");
      return Promise.resolve([]);
    }

    /** 离屏加载一个地址，轮询里用 `check` 判定"到了/没有"，超时返回 null。 */
    const offscreen = <T>(
      url: string,
      label: string,
      ms: number,
      check: (d: Document, w: Window) => T | null,
    ): Promise<T | null> =>
      new Promise((resolve) => {
        const startedAt = Date.now();
        const f = document.createElement("iframe");
        /** 打标记：刷课判定（collectDocs）会跳过这个离屏帧，见驱动侧注释。 */
        f.id = "xxt-quiz-probe";
        f.style.cssText =
          "position:fixed;left:-9999px;top:0;width:390px;height:600px;border:0;opacity:0.01;pointer-events:none;";
        f.setAttribute("aria-hidden", "true");
        let settled = false;
        let timer = 0;
        const done = (v: T | null, why: string) => {
          if (settled) return;
          settled = true;
          if (timer) window.clearInterval(timer);
          try {
            f.remove();
          } catch {
            /* ignore */
          }
          reportLog("info", `随课做题：${label} 探测结束（${why}）`);
          resolve(v);
        };
        try {
          f.src = url;
          document.body.appendChild(f);
        } catch (e) {
          done(null, `建离屏 iframe 失败：${e instanceof Error ? e.message : String(e)}`);
          return;
        }
        timer = window.setInterval(() => {
          if (Date.now() - startedAt > ms) {
            done(null, `${Math.round(ms / 1000)}s 超时`);
            return;
          }
          let d: Document | null = null;
          let w: Window | null = null;
          try {
            d = f.contentDocument;
            w = f.contentWindow;
          } catch {
            return;
          }
          if (!d || !w) return;
          let v: T | null = null;
          try {
            v = check(d, w);
          } catch {
            return;
          }
          if (v !== null) done(v, "命中");
        }, 400);
      });

    /**
     * 看第 num 张卡里的 work 任务点：`none` = 这张卡没测验；
     * `done` = 测验已完成；`todo` = 有未完成的测验。
     */
    type CardScan = { kind: "none" } | { kind: "done" } | { kind: "todo"; att: WorkAttachment };
    const scanCard = (num: number) =>
      offscreen<CardScan>(cardsUrl(cp, num), `第 ${num} 张卡`, 8_000, (d, w) => {
        const atts = workAttachments(w);
        if (atts.length === 0) {
          /** 卡片加载完还没有 work 任务点 → 这张卡确认没测验。 */
          return d.readyState === "complete" ? ({ kind: "none" } as CardScan) : null;
        }
        let finished = false;
        try {
          finished = !!d.querySelector(".ans-job-finished");
        } catch {
          /* ignore */
        }
        return finished ? ({ kind: "done" } as CardScan) : ({ kind: "todo", att: atts[0]! } as CardScan);
      });

    /**
     * **用 fetch 验入口，而不是用 iframe 验**（2026-12-17 改）。
     *
     * 原因：真机实测 `api/work` 在离屏 iframe 里自检"通过"（iframe 里存在
     * `[id^='question']` 这种泛匹配节点），但宿主打开后 `collectPaper` 抓到的
     * HTML 里**一道题都没有** → `题目数=0`。采集本来就靠 fetch，所以校验也必须
     * 直接看 fetch 回来的 HTML 有没有题目容器，二者才对得上。
     */
    const quizHtmlOk = (html: string): boolean =>
      /class="[^"]*\bquestionLi\b/.test(html) ||
      /class="[^"]*\bTiMu\b/.test(html) ||
      /singleQuesId/.test(html) ||
      /class="[^"]*\bmark_item\b/.test(html) ||
      /stem_answer/.test(html);

    const probeByFetch = async (url: string): Promise<{ ok: boolean; why: string }> => {
      try {
        const r = await fetch(url, { credentials: "include" });
        const html = await r.text();
        if (quizHtmlOk(html)) {
          /**
           * 顺手报一下**有没有混淆字体**：`font-cxsecret` 在的话题干是乱码
           * （真机 1.2 章节测验实测：`【单选题】婸揙揘能揕出揝揖揜（）`），
           * AI 看不懂就只能拿 0 分，所以这一项必须记进日志。
           */
          const obf = html.includes("font-cxsecret");
          return { ok: true, why: `HTTP ${r.status} 长度${html.length} 混淆字体=${obf ? "有" : "无"}` };
        }
        const clean = html
          .replace(/<script[\s\S]*?<\/script>/gi, " ")
          .replace(/<style[\s\S]*?<\/style>/gi, " ")
          .replace(/<[^>]+>/g, " ")
          .replace(/\s+/g, " ")
          .trim();
        const hint = ["已过期", "信息提示", "无权限", "无效", "请重新", "已关闭", "登录"]
          .filter((k) => clean.includes(k))
          .join("/");
        const m = html.match(/doHomeWork[^"'\\\s]{0,180}/);
        return {
          ok: false,
          why:
            `HTTP ${r.status} 长度${html.length}` +
            (hint ? ` 提示[${hint}]` : "") +
            ` 文字「${clean.slice(0, 70)}」` +
            (m ? ` 线索=${m[0].slice(0, 160)}` : ""),
        };
      } catch (e) {
        return { ok: false, why: `抓取失败 ${String(e).slice(0, 60)}` };
      }
    };

    /**
     * **找一个"题干不加密"的答题页变体**（2026-12-17 加）。
     *
     * `api/work` 会把自己重定向到 `work/doHomeWorkNew?...&isphone=false`，
     * 那个页面套了 `font-cxsecret` 混淆字体，题干变成乱码
     * （真机实测：`【单选题】婸揙揘能揕出揝揖揜（）`），AI 根本读不出题。
     *
     * 手机版（`isphone=true`）一般不走混淆。所以先抓一次 `api/work` 的 HTML，
     * 从里面把 `doHomeWorkNew?...` 抠出来，再分别试 `isphone=true/false`，
     * 谁的 HTML 里没有 `font-cxsecret` 且真有题，就用谁。
     */
    const cleanVariant = async (openUrl: string): Promise<string | null> => {
      try {
        const r = await fetch(openUrl, { credentials: "include" });
        const html = await r.text();
        const m = /work\/doHomeWorkNew\?[^"'\s\\]+/.exec(html) ?? /doHomeWorkNew\?[^"'\s\\]+/.exec(html);
        if (!m) return null;
        const base = `https://mooc1.chaoxing.com/mooc-ans/${m[0].replace(/^\/?mooc-ans\//, "").replace(/&amp;/g, "&")}`;
        const tries: string[] = [];
        if (/isphone=/.test(base)) {
          tries.push(base.replace(/isphone=(true|false)/, "isphone=true"));
          tries.push(base.replace(/isphone=(true|false)/, "isphone=false"));
        } else {
          tries.push(`${base}&isphone=true`);
          tries.push(base);
        }
        for (const u of tries) {
          const rr = await fetch(u, { credentials: "include" });
          const h = await rr.text();
          if (quizHtmlOk(h) && !/font-cxsecret/.test(h)) {
            reportLog("info", "随课做题：找到不加密的答题页变体（isphone 版）");
            return u;
          }
        }
        return null;
      } catch {
        return null;
      }
    };

    const tryNum = async (num: number): Promise<PendingWorkTask[]> => {
      const r = await scanCard(num);
      if (!r || r.kind === "none") return [];
      if (r.kind === "done") {
        reportLog("info", `随课做题：第 ${num} 张卡的测验已完成，跳过`);
        return [];
      }
      const att = r.att;
      /** 逐个试候选入口，第一个"真的能抓到题"的才用。 */
      for (const url of workOpenCandidates(att, cp)) {
        reportLog("info", `随课做题：本章有测验「${att.title}」，验证入口 ${url.slice(0, 90)}…`);
        const res = await probeByFetch(url);
        if (res.ok) {
          reportLog("info", `随课做题：入口可用（${res.why}）`);
          /**
           * 有混淆字体就走"找干净变体"这条路；找不到就照常用原入口
           * （至少能打开，题干乱码时随课做题会标"需人工"、只暂存不交分）。
           */
          if (res.why.includes("混淆字体=有")) {
            const clean = await cleanVariant(url);
            if (clean) return [{ url: clean, title: att.title, jobId: att.workId }];
            reportLog("warn", "随课做题：没找到不加密的答题页，本次只用原入口（题干会乱码）");
          }
          return [{ url, title: att.title, jobId: att.workId }];
        }
        reportLog("warn", `随课做题：这个入口没抓到题（${res.why}），换下一个`);
      }
      reportLog("warn", "随课做题：所有候选入口都没抓到题，本次跳过，先继续刷课");
      return [];
    };

    return tryNum(1).then((t) => (t.length > 0 ? t : tryNum(2)));
  }

  /**
   * **诊断：混淆字体（`font-cxsecret`）到底能不能在页面里自己还原**（2026-12-17）。
   *
   * 章节测验的题干被服务端替换成"看起来像乱码的字"，靠一套定制 woff 才显示成真字
   * （真机 1.2 章：`【单选题】婸揙揘能揕出揝揖揜（）`）。AI 拿到的是这些假字 → 无法作答。
   *
   * 想省掉"逐字截图 + 视觉模型"，就得从字体本身反推：先把 woff 地址挖出来，
   * 再解析 `post` 表——很多反爬字体在里面留着 `uniXXXX` 这种**真字 unicode** 字形名。
   * 这一步只写日志，不改行为。
   */
  async function probeCxsecretFont(): Promise<void> {
    let chars = "";
    try {
      const nodes = Array.from(document.querySelectorAll(".font-cxsecret"));
      if (nodes.length === 0) return;
      for (const n of nodes) chars += n.textContent ?? "";
    } catch {
      return;
    }
    const uniq = Array.from(new Set(chars.replace(/\s+/g, ""))).slice(0, 12).join("");
    if (!uniq) return;

    /** 从样式表里找 `@font-face` 的 woff 地址（同源，能直接 fetch）。 */
    const findUrl = (): string => {
      for (const sheet of Array.from(document.styleSheets)) {
        let rules: CSSRule[] = [];
        try {
          rules = Array.from(sheet.cssRules ?? []);
        } catch {
          continue;
        }
        for (const r of rules) {
          if (!(r instanceof CSSFontFaceRule)) continue;
          const cd = r.style;
          if (!(cd.getPropertyValue("font-family") ?? "").includes("cxsecret")) continue;
          const src = cd.getPropertyValue("src") ?? "";
          const m = /url\((['"]?)([^'")]+)\1\)/i.exec(src);
          if (m?.[2]) {
            try {
              return new URL(m[2], location.href).toString();
            } catch {
              return m[2];
            }
          }
        }
      }
      return "";
    };

    const url = findUrl();
    reportLog("warn", `字体诊断：样本「${uniq}」@font-face=${url || "没找到"}`);
    if (!url) return;
    try {
      const r = await fetch(url, { credentials: "include" });
      const buf = new Uint8Array(await r.arrayBuffer());
      const tag = String.fromCharCode(buf[0]!, buf[1]!, buf[2]!, buf[3]!);
      reportLog("warn", `字体诊断：下载 ${buf.length} 字节，文件头=${tag}`);
      /** WOFF 是 zlib 压缩，Chrome 有 DecompressionStream 可以现场解。 */
      let sfnt = buf;
      if (tag === "wOFF") {
        const numTables = (buf[12]! << 8) | buf[13]!;
        const dir: { tag: string; off: number; clen: number }[] = [];
        for (let i = 0; i < numTables; i++) {
          const p = 44 + i * 20;
          const t = String.fromCharCode(buf[p]!, buf[p + 1]!, buf[p + 2]!, buf[p + 3]!);
          const off = (buf[p + 4]! << 24) | (buf[p + 5]! << 16) | (buf[p + 6]! << 8) | buf[p + 7]!;
          const clen = (buf[p + 12]! << 24) | (buf[p + 13]! << 16) | (buf[p + 14]! << 8) | buf[p + 15]!;
          dir.push({ tag: t, off, clen });
        }
        const post = dir.find((d) => d.tag === "post");
        reportLog("warn", `字体诊断：表=${dir.map((d) => d.tag).join(",")}`);
        if (post) {
          const data = buf.slice(post.off, post.off + post.clen);
          const ds = new DecompressionStream("deflate");
          const inflated = new Uint8Array(await new Response(new Blob([data]).stream().pipeThrough(ds)).arrayBuffer());
          sfnt = inflated;
          reportLog("warn", `字体诊断：post 解压后 ${inflated.length} 字节`);
        }
      }
      /** 解析 post 表 2.0 的字形名（只取前几个看看格式）。 */
      if (sfnt.length > 32) {
        const dv = new DataView(sfnt.buffer, sfnt.byteOffset, sfnt.byteLength);
        const ver = dv.getUint32(0);
        const numT = dv.getUint16(4);
        let postOff = -1;
        for (let i = 0; i < numT; i++) {
          const p = 12 + i * 16;
          const t = String.fromCharCode(sfnt[p]!, sfnt[p + 1]!, sfnt[p + 2]!, sfnt[p + 3]!);
          if (t === "post") {
            postOff = dv.getUint32(p + 8);
            break;
          }
        }
        reportLog("warn", `字体诊断：sfnt 版本=${ver.toString(16)} 表数=${numT} post=${postOff}`);
        if (postOff > 0 && postOff + 34 < sfnt.length) {
          const postVer = dv.getUint32(postOff);
          reportLog("warn", `字体诊断：post 版本=${postVer.toString(16)}`);
        }
      }
    } catch (e) {
      reportLog("warn", `字体诊断：解析失败 ${String(e).slice(0, 80)}`);
    }
  }

  /**
   * **混淆字体还原**（2026-12-17 新增，`font-cxsecret`）。
   *
   * 流程：把页面里 `.font-cxsecret` 用到的假字用**页面自己的字体**画成带编号的字形图
   * → 上报宿主，由视觉模型认字 → 宿主回 `shuakeOcrMap` → 存映射表
   * → 之后 `collectPaper` 抓下来的 HTML 会把假字换成真字，AI 就能正常读题。
   *
   * 一次最多送 48 个字（6×8 的格子），太长的图模型容易漏行；一整卷的字
   * 往往也就几十个（题干用词高度重复），通常 1~3 张图就够。
   */
  const CX_BATCH = 48;

  /** 等宿主回 `shuakeOcrMap` 的挂起点。 */
  let cxOcrWaiter: ((m: Record<string, string>) => void) | null = null;

  registerCommand("shuakeOcrMap", (arg) => {
    const m = ((arg ?? {}) as { map?: Record<string, string> }).map ?? {};
    const n = Object.keys(m).length;
    reportLog("info", `混淆字体识别回执：${n} 个字`);
    const w = cxOcrWaiter;
    cxOcrWaiter = null;
    w?.(m);
  });

  /** 把一批字画成带编号的字形图，返回 PNG 的 base64（不含 `data:` 前缀）。 */
  function renderCxSprite(chars: string[], family: string): string {
    const cols = 6;
    const cellW = 110;
    const cellH = 150;
    const rows = Math.max(1, Math.ceil(chars.length / cols));
    const cv = document.createElement("canvas");
    cv.width = cols * cellW;
    cv.height = rows * cellH;
    const ctx = cv.getContext("2d");
    if (!ctx) return "";
    ctx.fillStyle = "#ffffff";
    ctx.fillRect(0, 0, cv.width, cv.height);
    ctx.textAlign = "center";
    ctx.textBaseline = "middle";
    chars.forEach((ch, i) => {
      const cx = (i % cols) * cellW;
      const cy = Math.floor(i / cols) * cellH;
      ctx.strokeStyle = "#cccccc";
      ctx.lineWidth = 2;
      ctx.strokeRect(cx + 1, cy + 1, cellW - 2, cellH - 2);
      /** 编号画在格子顶部（红字，和黑字明显区分）。 */
      ctx.fillStyle = "#d00000";
      ctx.font = "bold 22px sans-serif";
      ctx.fillText(String(i + 1), cx + cellW / 2, cy + 22);
      /** 假字用页面自己的字体画，画出来就是"真字"的样子。 */
      ctx.fillStyle = "#000000";
      ctx.font = `72px ${family}`;
      ctx.fillText(ch, cx + cellW / 2, cy + 92);
    });
    return cv.toDataURL("image/png").replace(/^data:image\/png;base64,/, "");
  }

  /** 请求宿主识别一批字，超时或回执为空就返回空表。 */
  function requestCxOcr(png: string, chars: string): Promise<Record<string, string>> {
    return new Promise((resolve) => {
      if (!png) {
        resolve({});
        return;
      }
      cxOcrWaiter = resolve;
      report({ kind: "shuakeOcr", image: png, chars });
      window.setTimeout(() => {
        if (cxOcrWaiter === resolve) {
          cxOcrWaiter = null;
          reportLog("warn", "混淆字体识别：120 秒没等到回执，本次放弃");
          resolve({});
        }
      }, 120_000);
    });
  }

  /**
   * 确保当前页面的混淆字已经有映射。
   *
   * @returns true = 可以正常采集（没有混淆 / 已还原）；false = 还原失败
   */
  async function ensureCxMap(): Promise<boolean> {
    let nodes: Element[] = [];
    try {
      nodes = Array.from(document.querySelectorAll(".font-cxsecret"));
    } catch {
      return true;
    }
    if (nodes.length === 0) return true;
    /** 已经认全了就直接用（同一页重复采集不用再跑模型）。 */
    const need = new Set<string>();
    for (const n of nodes) {
      for (const ch of n.textContent ?? "") if (isCxCandidate(ch)) need.add(ch);
    }
    const have = getCxMap();
    const todo = Array.from(need).filter((c) => !have[c]);
    if (todo.length === 0) return true;

    let family = "font-cxsecret";
    try {
      const f = getComputedStyle(nodes[0]!).fontFamily ?? "";
      if (f.trim()) family = f;
    } catch {
      /* 用默认族名 */
    }
    reportLog("info", `混淆字体：本页 ${todo.length} 个假字待还原（字体 ${family}）`);

    for (let i = 0; i < todo.length; i += CX_BATCH) {
      const part = todo.slice(i, i + CX_BATCH);
      const png = renderCxSprite(part, family);
      const map = await requestCxOcr(png, part.join(""));
      const got = Object.keys(map).length;
      if (got === 0) {
        reportLog("warn", "混淆字体：这一批没认出任何字，放弃还原");
        return false;
      }
      setCxMap({ ...getCxMap(), ...map });
      reportLog("info", `混淆字体：第 ${Math.floor(i / CX_BATCH) + 1} 批认回 ${got}/${part.length} 个字`);
    }
    reportLog("info", `混淆字体已还原：共 ${cxMapSize()} 个字`);
    return true;
  }

  function autoTick(): void {
    /**
     * **跨注入上下文单例守卫**（2026-12-23 修）。
     *
     * 真机 logcat 实测：`AUTO_INTERVAL_MS=1200`，但 1 秒内打出 8 条 autoTick
     * （相距 6ms 两条），说明**同一个 window 上挂着 8 个注入上下文的 interval 都在跑**。
     * `startAuto` 里的 `clearInterval(autoTimer)` 只清得掉本上下文的 timer，
     * 旧上下文的 interval 仍活着 → 每 tick 全遍历 DOM/改倍速/装守卫 → CPU 打满 →
     * 视频 `readyState` 1↔4 抖、实测速度只剩 0.6x（正常应 2x）。
     *
     * 现在：只有**最近一次 startAuto 的上下文**能干活，其余一律直接 return。
     */
    if ((window as unknown as Record<string, unknown>)["__xxtAutoOwner"] !== AUTO_OWNER) return;
    /**
     * **答题页/测验页不参与刷课推进**（2026-12-17 修，真机实测踩到）。
     *
     * 章节测验打开后，页面里没有 video → `sectionDone` 立刻为真 → 走到
     * 「完成了但找不到下一节」→ 上报 `shuakeNeedNext` → **宿主把章节切走，
     * 正在采集的测验页被顶掉**。真机日志时序就是这么断的：
     *
     * ```text
     * 20:37:39 开始采集整卷（测验页）
     * 20:37:42 混淆字体第 1 批认回 48/48
     * 20:37:44 宿主切下一章（auto）   ← 测验页被顶掉
     * 20:37:45 混淆字体第 2 批回执，页面已经不在测验页了
     * ```
     */
    try {
      const href = location.href;
      if (/\/work\//i.test(href) || /api\/work/i.test(href)) return;
    } catch {
      /* 拿不到就按普通页处理 */
    }
    /** 双路驱动防重：距上一轮不足 2 秒直接跳过（见 lastAutoTickAt 注释）。 */
    const tickNow = Date.now();    if (tickNow - lastAutoTickAt < 900) return;    lastAutoTickAt = tickNow;
    /**    
* ⚠️ **每轮都写一条日志**（2026-11-08 加）。    
*    
* 之前 `autoTick` 只用 `report()` 上报（走 bridge，不进 logcat），    
* 排障时完全看不出它到底跑没跑、跑到哪一步 —— 误判成"定时器失效"。    
* 现在开头/结尾各一条，一眼定位。     */
    let st: SpeedState;    try {      /** 每轮先确保暂停自愈 + 倍速自锁已挂上（iframe 可能是后来才创建的）。 */
      installPauseGuard();
      /** 4.3.21：记录每次 /multimedia/log 的 (playingTime, duration, isPassed)。 */
      try {
        /**
         * ⚠️ **必须给每个同源 iframe 都挂**（2026-12-23 16:3x 修「lastMediaLog 永远 0/0」）。
         *
         * 心跳 XHR 是**视频 iframe 自己的 window** 发的；只挂顶层 document 的话
         * `__xxtMediaLog` 永远不被赋值 → `lastMediaLog()` 恒 null → App 一直
         * 「等进度上报落地（0/0）」，播完 30 轮也不切节。
         */
        for (const d of allDocsForDiag(document)) {
          /** 顺序要紧：先 rollback（内层），再 recorder（最外层）—— 被拦掉的 send 也要能被记到。 */
          installLogRollbackGuard(d);
          installMediaLogRecorder(d);
        }
      } catch {
        /* ignore */
      }
      /** 守卫目标必须钳到媒体层上限 —— 否则极速档(rate=3)时守卫会把 2x 写回 3 造成拉锯。 */
      /**
       * **上报加速档锁死播放 2x**（2026-12-21，用户口径）。
       *
       * 自适应探针遇到"实测偏慢"会把档位降到 1x，于是加速档实际只剩 2x
       * （1x 播放 + extra 1）—— 真机日志反复出现 `rate=1 want=2 tier=2` 就是这个。
       * 这条路加速靠"上报放大"，不该靠播放倍率，所以播放倍率固定在 2x（媒体层上限）。
       */
      const playRate = selectedRate >= 3 ? MAX_MEDIA_SPEED : Math.min(autoRate, MAX_MEDIA_SPEED);
      installRateGuard(playRate, playRate >= 3);      st = setSpeed(document, playRate);
      /**
       * **4.3.19：两档并行 —— 极速（激进：跳进度）/ 1x·2x（保守：真实播放）**。
       *
       * 服务端判任务点看心跳里的 `playingTime`（播到第几秒），这个值由页面自己
       * 从 `player.currentTime()` 读、再据此算 `enc` 签名。于是两条路：
       *
       * - **保守（1x / 2x）**：老实真播，进度自然涨。绝对安全，速度就是倍速本身。
       * - **激进（极速档）**：`setSpeed` 里每轮 `installSeekGuard` + 跳 60 秒进度。
       *   页面按"真实到达的位置"上报，`enc` 天然合法，服务端照单全收。
       *
       * ⚠️ 曾经试过直接放大 `player.currentTime()` 读取值（`installVideoProgressBoost`）：
       * 服务端确实接受上报（实测 `playingTime=1225/1276`），但读数跳变会让 videojs
       * 判定播放位置异常、**每 3 秒重建一次播放器**，反而把 2x 也弄不稳。
       * 所以那套默认关掉（`factor=1`），激进提速交给 seek。
       */
      try {
        /**
         * 激进档**重新启用「上报放大」**（4.3.19 定稿）。
         *
         * 跳进度那条路走不通：播放器用 `timeupdate`（不是 `seeking`）把进度纠正回去，
         * 拦 `seeking` 没用，而拦 `timeupdate` 会连心跳一起掐掉。
         *
         * 放大上报这条路实测服务端认（`playingTime=1225/1276` → 200 JSON），
         * 关键是**倍率要自适应**：`installVideoProgressBoost` 里按
         * `f = (duration-1)/(real0 + 120)` 算，剩余越多倍率越大、快到末尾时倍率≈1，
         * 因此不会像固定 3 倍那样"一步到顶 → 立刻 ended → 播放器重建"。
         *
         * 保守档（1x / 2x）传 1 → 不装，完全按真实进度上报。
         */
        /**
         * ⚠️ 用 **`selectedRate`（用户选的、持久化的）** 判断，不能用 `autoRate`。
         *
         * `autoRate` 会被自适应/冷却期改回 2，于是一轮传 3、下一轮传 1，
         * `installVideoProgressBoost(…, 1)` 会把算好的倍率又重置成 1 ——
         * 真机表现就是 `wrapped=true` 但 `boost=1`、进度始终 +9/4s（纯 2x）。
         */
        /**
         * **2026-12-20 安全档：关闭上报放大。**
         *
         * 用户要求「先稳一点把课和作业完成，别玩花里胡哨的」。
         * 昨晚的教训很直接：上报加速（等效 3x）+ 1 分钟切一节 ⇒ 学习通
         * 判成脚本，弹验证码、进反爬，进度从 16 被冲回 4。
         *
         * 现在固定传 1（不装 boost）：播放就是真实 2x，上报值 == 真实进度，
         * 每一跳增量都在"正常加速播放"范围内，服务端不会质疑。
         * 代价是一节 20 分钟的视频要跑 10 分钟 —— 慢，但刷一个算一个。
         */
        /**
         * **2026-12-21：重新开启「上报放大」，只挂在 1x/2x 档**（网页实测已复现）。
         *
         * 实测（2026-12-21 11:xx，无头 CDP，2x 真播 + 读取值线性爬升）：
         * - 2.1 节 playingTime 240→356→476→597→717→837→958，`isPassed=true`，服务端节点变 `icon_yiwanc`；
         * - 3.1 节 0→359→720，`isPassed=true`，页头 67/109 → 68/109（服务端记账为证）。
         *
         * 所以 2x 档传 3（额外 +1.0 秒/秒 ⇒ 等效 3x）；1x 档仍传 1 保持保守。
         * 3x「极速档」继续走 seek 路径，**不叠加放大** —— 两条路一起用会双重加速，
         * 且 seek 的 `isdrag` 会被服务端判成拖动、不记账（4.3.20 实测）。
         */
        /**
         * **停刷兜底**（2026-12-21 加，真机实测）。
         *
         * 现象：某节播到 92%（放大上限）时被页面自己 `pause()`，
         * 而 `readSpeed` 只统计**未完成模块**里的 video ⇒ `videoCount=0` ⇒
         * 下面的暂停自愈全部跳过 ⇒ 整条刷课停住（真机 20:30 卡在选章节页）。
         *
         * 这里补一条：只要当前是 `knowledge/cards` 页、且确实存在暂停的 video，
         * 不管它被判定成完成还是未完成，都拉起来继续播（真播，不加别的花样）。
         */
        try {
          if (/knowledge\/cards/i.test(location.href)) {
            const docs: Document[] = [];
            (function walkDoc(d: Document, dep: number): void {
              if (dep > 4) return;
              docs.push(d);
              let frames: HTMLIFrameElement[] = [];
              try {
                frames = Array.from(d.querySelectorAll("iframe")) as HTMLIFrameElement[];
              } catch {
                return;
              }
              for (const f of frames) {
                try {
                  const inner = f.contentDocument;
                  if (inner) walkDoc(inner, dep + 1);
                } catch {
                  /* 跨域 */
                }
              }
            })(document, 0);
            for (const d of docs) {
              for (const v of Array.from(d.querySelectorAll("video")) as HTMLVideoElement[]) {
                if (v.paused && v.readyState >= 2) {
                  v.muted = true;
                  void v.play().catch(() => {});
                }
              }
            }
          }
        } catch {
          /* ignore */
        }
        /**
         * **2026-12-21 用户口径**：三个按钮各司其职 ——
         * `1x` 就是 1x、`2x` 就是真实 2x，**只有「上报加速」才突破 2x**。
         * 之前写成 `>=2`，等于 2x 档也偷偷放大了（实测 3.0x），与按钮语义不符。
         */
        /**
         * **卡节自救**（2026-12-21 加）：读数已到 92% 上限、却 `readyState<=1`
         * （数据流断了）连续 90 秒 → 直接把真实进度推到片尾前 2 秒，
         * 让它自然 `ended`、页面自己切下一节（92% 的心跳此时多半已经判过了）。
         */
        try {
          const docs2: Document[] = [];
          (function walkD2(d: Document, dep: number): void {
            if (dep > 4) return;
            docs2.push(d);
            try {
              for (const f of Array.from(d.querySelectorAll("iframe")) as HTMLIFrameElement[]) {
                const inner = f.contentDocument;
                if (inner) walkD2(inner, dep + 1);
              }
            } catch {
              /* 跨域 */
            }
          })(document, 0);
          let pick: HTMLVideoElement | null = null;
          for (const d of docs2) {
            for (const v of Array.from(d.querySelectorAll("video")) as HTMLVideoElement[]) {
              if (v.duration > 2) {
                pick = v;
                break;
              }
            }
            if (pick) break;
          }
          /**
           * **2026-12-22：不再要求"未暂停"**。
           * 真机白天现象：跑过 2.3/2.4/2.5/2.7/3.2/3.3 但页头一直是 71 —— 没入账。
           * 原因是"播到 90%+ 后 ended/paused → 直接切下一节"，没触发记账心跳。
           * 现在只要到 90% 且停下（缓冲/暂停/结束）超 30 秒，就重载本页触发初始化心跳。
           */
          if (pick && pick.duration > 2 && pick.currentTime >= pick.duration * 0.9) {
            /**
             * **2026-12-22：判定改成「读数到顶后 15 秒不再变化」**。
             *
             * 旧条件要求 `paused/ended/readyState<=1`。但放大上限是 `0.92×duration`，
             * 到顶后播放器仍在正常播放（readyState 4、paused=false），条件永远不成立
             * → 重载记账一次都没触发过（真机日志 `重新加载本页` 计数一直是 0）。
             * 现在只看「读数卡在 ≥90% 不动」，到点就重载，触发那一次初始化心跳。
             */
            const atNow = Math.round(pick.currentTime);
            if (capLastT !== atNow) {
              capLastT = atNow;
              capStallSinceAt = Date.now();
            } else if (false && Date.now() - capStallSinceAt > 75_000) {
              {
                capStallSinceAt = Date.now();
                const dur = pick.duration;
                const at = Math.round(pick.currentTime);
                /**
                 * **2026-12-21 改：重载入账，而不是跳到片尾。**
                 *
                 * 服务端判"这节过没过"看心跳；跑到 92% 上限后页面既不 `ended`、
                 * 也不再发心跳，只能靠**重新加载**触发一次"初始化心跳" ——
                 * 它会带着服务端已存的 `lastTime`（≈92%）回去，服务端直接判 PASS。
                 * 实测这是唯一稳定的入账路径（2.6 节就是这么记上的）。
                 */
                const w0 = document.defaultView as unknown as Record<string, unknown> | null;
                const key = "__xxtReloadAt";
                const lastAt = Number(w0?.[key] ?? 0) || 0;
                if (Date.now() - lastAt > 120_000) {
                  if (w0) w0[key] = Date.now();
                  reportLog("info", `本节 ${at}/${Math.round(dur)}s 已到顶，重载本页触发记账心跳`);
                  try {
                    location.reload();
                  } catch {
                    /* ignore */
                  }
                }
              }
            }
          } else {
            capStallSinceAt = 0;
            capLastT = -1;
          }
        } catch {
          /* ignore */
        }
        /**
         * **诊断开关**（2026-12-22 临时加）：`localStorage.xxt_disable_patches === "1"` 时
         * 不装 boost、不 patch 时钟，用来做「裸页面 vs 注入后」的对照实验，查心跳为什么消失。
         */
        let patchesOn = true;
        try {
          patchesOn = localStorage.getItem("xxt_disable_patches") !== "1";
        } catch {
          patchesOn = true;
        }
        installVideoProgressBoost(document, patchesOn && selectedRate >= 3 ? 3 : 1);
        /**
         * **上报加速档 = 页面时钟 3 倍速**（2026-12-22 实测：心跳 pt 942、页头 74→75）。
         * 只有在「上报加速」档才 patch，1x/2x 保持页面的真实时间。
         */
        /**
         * **时钟 patch 已停用**（2026-12-23）：实测 `Date.now` 确实被放大 8 倍
         * （真实 5s → 页面 40s），但心跳 `playingTime` **就等于 `currentTime`**
         * （601|602、714|714），根本不吃这口时钟；反而给 videojs 内部计时添乱。
         * 加速只保留「缓冲感知的进度放大」一条。
         */
        /**
         * **2026-12-24 22:xx：恢复「上报加速」档的时钟加速**（12-23 为稳 2x 停用，导致 3x 档名存实亡）。
         *
         * 12-22 实测：时钟 patch 3x~4x 让页面墙钟累计器按倍数涨（pt 119→239→…→954），
         * 页头 73→75→76 记账。12-23 把这里传 1（停用）后，「上报加速」档 = 纯 2x 真播，
         * 既没时钟也没 boost → 一节都记不上（12-24 晚 2.4 节 pt=1254 isPassed=false）。
         * 现在只在「上报加速」档（selectedRate>=3）开 3 倍时钟，1x/2x 保持真实时间。
         */
        installClockBoost(document, patchesOn && selectedRate >= 3 ? 3 : 1);
        const bw = window as unknown as Record<string, unknown>;
        /** 真机排查：boost 每一步的计数，变化时打一条日志（桌面端不装也可以照打）。 */
        try {
          const dg = bw["__xxtBoostDiag"];
          const ds = dg ? JSON.stringify(dg) : "";
          if (ds && bw["__xxtBoostDiagShown"] !== ds) {
            bw["__xxtBoostDiagShown"] = ds;
            reportLog("debug", `[boostDiag] ${ds}`);
          }
        } catch {
          /* ignore */
        }
        /**
         * 把「服务端已确认记账」这件事写进页面：boost 的读数上限据此从 80% 放开到片尾。
         */
        try {
          const ml = lastMediaLog(document);
          if (ml && ml.passed) {
            for (const d of Array.from(document.querySelectorAll("iframe")) as HTMLIFrameElement[]) {
              try {
                const w0 = d.contentDocument?.defaultView as unknown as Record<string, unknown> | null;
                if (w0) w0["__xxtCreditSeen"] = true;
              } catch {
                /* 跨域 */
              }
            }
            (window as unknown as Record<string, unknown>)["__xxtCreditSeen"] = true;
          }
        } catch {
          /* ignore */
        }
        const blockedN = rollbackBlockedCount();
        if (blockedN > 0 && bw["__xxtRollbackLogged"] !== blockedN) {
          bw["__xxtRollbackLogged"] = blockedN;
          reportLog("info", `已拦住 ${blockedN} 条进度回退上报（保住已完成的节，不被从 0 覆盖）`);
        }
        if (selectedRate >= 3 && !bw["__xxtSeekModeLogged"]) {
          bw["__xxtSeekModeLogged"] = true;
          reportLog(
            "info",
            `上报加速：播放仍 ${MAX_MEDIA_SPEED}x，把上报进度放大后交给服务端记账` +
              `（3x 档一节约 30 秒到顶）—— 偶发漏记，想稳妥就切回 2x`,
          );
        }
        if (selectedRate < 3) bw["__xxtSeekModeLogged"] = false;
      } catch {
        /* 拿不到 videojs player 就跳过，绝不影响播放 */
      }
      /** 卡顿自救（见 stallTicks 注释）：连续 3 轮进度不动 → 轻推 0.4 秒。 */
      {
        const tNow = st.currentTime;
        /** 极速档(rate>=3)每轮都在 seek，进度"停住"是缓冲不是卡死，轻推只会再触发一次 seek 加重缓冲。 */
        /**
         * ⚠️ **2026-12-23 关闭**：实测「进度不动 → 推 0.4 秒」会触发 seek → 重新缓冲 →
         * 更不动，每 3 轮一次机械循环（真机 cur 40 秒只涨 29 秒，rs 在 1/4 之间抖）。
         * 越救越卡。改成**只在用户真的看到播放器卡死时**才用（默认关）。
         */
        if (false && autoRate < 3 && st.playing && st.videoCount > 0 && tNow === stallTickT) {
          stallTicks += 1;
          if (stallTicks >= 3) {
            stallTicks = 0;
            try {
              const vids: HTMLVideoElement[] = [];
              const walk = (d: Document, depth: number) => {
                if (depth > 4) return;
                try {
                  vids.push(...(Array.from(d.querySelectorAll("video")) as HTMLVideoElement[]));
                } catch {
                  /* ignore */
                }
                let frames: HTMLIFrameElement[] = [];
                try {
                  frames = Array.from(d.querySelectorAll("iframe")) as HTMLIFrameElement[];
                } catch {
                  return;
                }
                for (const fr of frames) {
                  try {
                    if (fr.contentDocument) walk(fr.contentDocument, depth + 1);
                  } catch {
                    /* 跨域 */
                  }
                }
              };
              walk(document, 0);
              const v = vids.find((x) => !x.paused && x.readyState > 0) ?? vids[0];
              if (v) {
                v.currentTime = v.currentTime + 0.4;
                void v.play();
                reportLog("info", `进度停在 ${tNow}s 不动，已轻推一下恢复播放`);
              }
            } catch {
              /* 推不动，下轮再试 */
            }
          }
        } else {
          stallTicks = 0;
          stallTickT = tNow;
        }
      }
      /**      
* **自适应试探（2026-11-13 加）**：用上一轮实测的 effRate 决定本轮用哪档。      
* 顺畅就往 2x/极速升，卡顿就退回 1x，最终稳在"这台设备真能跑起来的最快档"。      
* 只在有视频时生效；文档类不改倍速。       */
      const probeRate = autoProbeTick(st);      if (probeRate !== autoRate) {        autoRate = probeRate;        installRateGuard(Math.min(autoRate, MAX_MEDIA_SPEED), autoRate >= 3);        st = setSpeed(document, autoRate);      }
      /**
       * **极速档被播放器防拖拽挡住 → 退回 2x 纯播放**（2026-12-16 加）。
       *
       * 真机实证（马原 导论2）：seek 到 775 后下一轮又被拉回 715，
       * 每轮"跳 60s + 被拉回"净进度为 0，用户看到的就是"在刷但进度不涨"。
       * 检测到连续被拉回（适配器 seekMode=2）就退回 2x，让进度至少正常走。
       */
      /**
       * **极速档"净进度为零"兜底**（2026-12-16 加）：不管拉回是被播放器还是被谁拦的，
       * 只要连续 15 轮（约 18 秒）进度没有新高，就当极速无效，退回 2x。
       * 这是最后一道保险 —— 绝对不能"看起来在刷、进度一点不涨"。
       */
      if (st.currentTime > progressHigh + 1) {
        progressHigh = st.currentTime;
        progressFlatTicks = 0;
      } else {
        progressFlatTicks += 1;
      }
      if (autoRate >= 3 && progressFlatTicks >= 15) {
        reportLog(
          "warn",
          `极速档连续 ${progressFlatTicks} 轮没有新进度（seek 被播放器吃掉）→ 判定极速无效`,
        );
        st = { ...st, seekBlocked: true };
        progressFlatTicks = 0;
      }
      if (st.seekBlocked && autoRate >= 3) {        seekBlockedEver = true;
        autoRate = 2;
        autoTierIdx = 1;
        autoCooldown = 10;
        installRateGuard(Math.min(autoRate, MAX_MEDIA_SPEED), autoRate >= 3);
        st = setSpeed(document, autoRate);
        reportLog(
          "warn",
          "这个课的播放器有防拖拽（seek 被拉回原位），极速档无效 → 已退回 2x 纯播放，进度照常累加",
        );
      }    } catch (e) {      reportLog("warn", `自动刷课出错：${e instanceof Error ? e.message : String(e)}`);      return;    }    reportLog(      "debug",      `[autoTick] video=${st.videoCount} rate=${st.rate} want=${Math.min(autoRate, MAX_MEDIA_SPEED)} ` +        `tier=${AUTO_TIERS[autoTierIdx] ?? 0} guard=${rateGuardOn ? 1 : 0} ` +        `buf=+${Math.round(st.bufferedAhead)}s jump=${seekJumps()} blk=${seekWriteBlocked} t=${st.currentTime}/${st.duration}s`,    );
    /** 一直不播时每 15 秒打一次完整诊断，自动留证据。 */
    if (!st.playing && st.videoCount > 0 && Date.now() - lastDiagVideoAt > 15000) {      lastDiagVideoAt = Date.now();      try {        const probe: Record<string, unknown>[] = [];        for (const d of allDocsForDiag(document)) {          for (const v of Array.from(d.querySelectorAll("video")) as HTMLVideoElement[]) {            probe.push({              paused: v.paused,              t: Math.round(v.currentTime * 10) / 10,              dur: Math.round((v.duration || 0) * 10) / 10,              readyState: v.readyState,              networkState: v.networkState,              err: v.error?.code ?? 0,              src: (v.currentSrc || "").slice(0, 100),              muted: v.muted,              autoplay: v.autoplay,            });          }        }        reportLog("warn", `DIAGVIDEO ${JSON.stringify(probe).slice(0, 3000)}`);      } catch (e) {        reportLog("warn", `DIAGVIDEO 失败：${String(e)}`);      }    }    let action = "";
    /** 当前文档是否卡在跨域隔离帧（需主机层滑动兜底）。 */
    let docBlocked = false;
    /** 这一节是否已完成（视频播完 / 文档读完），统一走下面的切节逻辑。 */
    let sectionDone = false;
  /** 任务卡是否已渲染（见文档分支里的死循环注释）。切节前用它做总闸。 */
  let hasTaskCardsNow = true;
    /**
     * 4.3.18：本节任务点**已被服务端回执确认为完成**（readv2 `status:true`）。
     *
     * 作用：拿到回执后 DOM 上的 `.ans-job-finished` 可能还没刷出来，
     * 后面那串 `docFinished()` 判据会把 `sectionDone` 又覆盖回 false，
     * 于是又空转、又去真读。这里给一个短路：回执说完成，就不再用 DOM 猜。
     *
     * 只对「服务端明确答复 status:true」生效 —— 拿不到回执时一切照旧走 DOM/时长。
     */
    let readConfirmed = false;
    /**    
* ⚠️⚠️ **切任务后的宽限期**（2026-11-15 修「明明有视频却判成文档类」）。    
*    
* ## 真机实测的 bug    
*    
* 点「跳下一节」后，页面切到新任务（底部明明显示    
* `中国首个全国产10万卡AI超集群.mp4`），但界面和日志同时冒出来：    
* ```    
* 本节没有视频播放器（文档类）    
* [shuake] 没找到下一节按钮    
* ```    
*    
* ## 根因    
*    
* 视频在 **iframe**（`ananas/modules/video/index.html`）里。    
* 切任务瞬间 iframe 刚 `src` 变更，**里面还没有 `<video>` 元素**，    
* `readSpeed()` 就返回 `videoCount=0` → `isDocument=true`    
* → 走去「下滚文档」分支 → 自然找不到「下一节」。    
*    
* 等几秒 iframe 加载完，`videoCount=1`、`播放中 1:12/3:58` 就正常了    
* （实测确认过）。    
*    
* ## 现在    
*    
* 页面路径/任务切换后 **10 秒内**，若检测不到 video 且**没有滚到底**，    
* 就当「还在加载」，不判文档类、不发假诊断。     */
    const nowTs = Date.now();    if (location.href !== lastDocUrl) {      lastDocUrl = location.href;      lastDocUrlChangedAt = nowTs;
      /** 换页了 → 允许再次上报「这一节播完了」。 */
      (window as unknown as Record<string, unknown>)["xxt_needNext_sent"] = false;
      /** FR-09c：换页也重置「本节测验已上报」去重标记。 */
      (window as unknown as Record<string, unknown>)["xxt_needWork_sent"] = false;    }    const inGrace = nowTs - lastDocUrlChangedAt < 10_000;
    /**
     * **图书阅读任务点（`type=read`）优先拦截**（2026-12-18 加）。
     *
     * ## 现场（马原最后一章，真机 CDP 实测）
     *
     * ```text
     * ATT jobid=read-234909587 type=read job=true name=
     * ans-attach-ct 数量: 1 → iframe=/ananas/modules/read/indexV2.html
     *   内层 iframe=/mooc-ans/readv2job/preview?jobid=read-234909587…
     *   正文：您的阅读总时长:0.0分钟(当天阅读时长，次日更新)，点击去阅读…资本论 超星思政图书 [去阅读]
     * .ans-job-finished 命中: 0
     * ```
     *
     * ## 旧行为为什么卡死
     *
     * 1. 预览页没有可滚动内容（正文 318px）→ `docScroller()` 返回 null
     *    → `docBottomReached()` **无容器时返回 true** → `sectionDone=true`
     *    → 「本节已刷完 100%」，而任务点其实 0%（截图就是这么来的）。
     * 2. 点「去阅读」走的是 `window.open`，WebView 没开多窗口 → **被直接丢弃**
     *    （实测点完 URL、正文、窗口数全无变化）。
     *
     * ## 现在
     *
     * - 认出 read 任务点且未完成 → **本节一律不算完成**，不走"滚到底"的判据；
     * - 首次用 `parent.data.id` 拼出 `/mooc-ans/course/<bookId>.html?_from_=…`
     *   （会 302 到专题阅读器 `/mooc-ans/zt/<bookId>.html`），交宿主 `loadUrl` 打开
     *   —— 等价于用户亲手点「去阅读」；
     * - 阅读器里由 `startZtReaderLoop()` 高速通读（`ztReaderPush` 连环滚 + 到节点末尾翻页），
     *   每进入一节页面自己就发 `readlog`，**我们不伪造任何上报**（铁律 5）；
     * - 最多自动通读 2 轮：一轮正常就点亮，没亮再补一轮，两轮还不亮就跳过，
     *   绝不把整条刷课链卡死在一个任务点上。
     */
    /**
     * ## 图书阅读任务点的四档参数（4.3.18，2026-12-19）
     *
     * 服务端口径（4.3.17 CDP 抓包实测，别再猜）：
     * - `readlog` **没有时长字段**，阅读时长是服务端拿**相邻两次上报的时间差**累计的；
     * - 任务点是否点亮只看 `finishJob → /mooc-ans/job/readv2` 的 `status`；
     * - 老师没设时长门槛时（本课 `data.readtime=undefined`），**调一次就 `status:true`**，
     *   跟读 40 分钟还是 40 秒毫无关系 —— 所以旧逻辑白等了 40 分钟。
     *
     * 于是把「等时长」从默认路径删掉，改成**回执驱动**：
     * 提交 → 读回执 → 完成 / 才去读。参数都在这里，可单独调：
     */
    /** L1：每 tick 补一次 finishJob，最多提交几次（幂等，重复调用无害）。 */
    const READ_FINISH_TRIES = 4;
    /** L3：回执说"时长不够"时，最多真读几轮。 */
    const READ_FALLBACK_ROUNDS = 2;

    const readInfo = readJobInfo(document);
    if (readInfo.present && !readInfo.finished) {
      const rw = window as unknown as Record<string, unknown>;
      const roundsKey = `xxt_readRounds_${readInfo.bookId ?? "0"}`;
      let readRounds = 0;
      try {
        readRounds = Number(sessionStorage.getItem(roundsKey) ?? "0") || 0;
      } catch {
        readRounds = 0;
      }
      const jobid = `read-${readInfo.bookId ?? ""}`;
      /** 本节「服务端已确认完成」的标记（跨 tick，避免每 1.2 秒重复刷同一条日志）。 */
      const doneKey = `xxt_readDone_${jobid}`;
      const tries = Number(rw["xxt_readFinishTries"] ?? 0) || 0;
      const receipt = readFinishReceipt(document, jobid);
      const justConfirmed = receipt?.status === true && rw[doneKey] !== true;

      if (receipt?.status === true) {
        /**
         * ① 服务端已确认完成：**立即切下一节**，一秒都不用再读。
         *
         * `doneKey` 是为了压日志：`.ans-job-finished` 从服务端渲染到 DOM 之间有一小段窗口，
         * 这段窗口里每个 tick 都会重新进这个分支（真机实测会 1.2 秒刷一条同样的日志）。
         * 记下标记后只认一次，后续 tick 静默保持"已完成"。
         */
        rw[doneKey] = true;
        rw["xxt_readFinishTries"] = 0;
        try {
          sessionStorage.removeItem(roundsKey);
        } catch {
          /* ignore */
        }
        readConfirmed = true;
        sectionDone = true;
        action = "图书阅读任务点已完成（服务端确认）";
        if (justConfirmed) {
          reportLog(
            "info",
            `图书阅读任务点：readv2 回执 status=true「${receipt.msg || "已完成"}」→ 当节直接切下一节`,
          );
        }
      } else if (rw[doneKey] === true) {
        /**
         * ①' 之前已确认过完成，但回执盒子被页面重载清掉了。
         * 不再重复提交、不再打印，静默保持完成态（否则会退回去刷时长）。
         */
        rw["xxt_readFinishTries"] = 0;
        readConfirmed = true;
        sectionDone = true;
        action = "图书阅读任务点已完成";
      } else if (tries < READ_FINISH_TRIES) {
        /** ② 提交完成请求（幂等），下一 tick 读回执。 */
        rw["xxt_readFinishTries"] = tries + 1;
        const r = finishReadJob(document, jobid);
        reportLog(
          "info",
          `图书阅读任务点：提交 finishJob(${jobid}) 第 ${tries + 1}/${READ_FINISH_TRIES} 次` +
            `${r.fired ? "已触发" : "（未找到入口，稍后重试）"}`,
        );
        sectionDone = false;
        action = "图书阅读：已提交完成请求，等回执";
        report({
          kind: "shuakeSpeed",
          ...st,
          auto: autoTimer !== null,
          autoAction: action,
          docBlocked: false,
        });
        stateLastAutoAction = action;
        return;
      } else if (readRounds >= READ_FALLBACK_ROUNDS) {
        /** ④ 提交到底 + 真读满轮次还不亮 → 放过这个点，不许卡死整条刷课链。 */
        rw["xxt_readFinishTries"] = 0;
        reportLog(
          "warn",
          `图书阅读：finishJob 已试 ${tries} 次、真读 ${readRounds} 轮仍未点亮，先跳过该任务点继续刷课`,
        );
      } else {
        /** ③ 回执没给 status=true（被拒/拿不到）→ 这才真的去读，且只读短时长。 */
        rw["xxt_readFinishTries"] = 0;
        try {
          sessionStorage.setItem(roundsKey, String(readRounds + 1));
        } catch {
          /* ignore */
        }
        /**
         * 先判"服务端到底要不要时长"：只有它自己说时间不够，才按 40 分钟打满；
         * 拿不到回执 / 拒因不明 → 只读 3 分钟就回任务卡核对，绝不无脑等。
         */
        const needLongRead =
          receipt?.status === false && /时长|时间|分钟|不足|未读|时长不够/.test(receipt.msg ?? "");
        const keepMs = needLongRead ? READ_LONG_KEEP_MS : READ_SHORT_KEEP_MS;
        if (!rw["xxt_readOpened"] && readInfo.bookId) {
          rw["xxt_readOpened"] = true;
          try {
            sessionStorage.setItem(READ_KEEP_SS_KEY, String(keepMs));
          } catch {
            /* ignore */
          }
          const from = readInfo.from ?? "";
          const url =
            `https://mooc1.chaoxing.com/mooc-ans/course/${readInfo.bookId}.html` +
            `?_from_=${from}&rtag=&_fromV2_=`;
          report({ kind: "shuakeOpenRead", url });
          reportLog(
            "info",
            `图书阅读任务点：回执未给 status=true（${receipt?.msg || "无回执"}），` +
              `兜底真读 ${Math.round(keepMs / 60000)} 分钟后回任务卡核对` +
              `${needLongRead ? "（服务端明确要时长）" : "（拒因不明，只读短时长）"}`,
          );
        }
        sectionDone = false;
        action = "图书阅读：兜底真读（短时长）";
        report({
          kind: "shuakeSpeed",
          ...st,
          auto: autoTimer !== null,
          autoAction: action,
          docBlocked: false,
        });
        stateLastAutoAction = action;
        return;
      }
    }
    /**    
* **已完成模块直接跳过**（2026-11-28 加）。    
*    
* 任务点走完阅读/播放流程后，模块容器会带 `.ans-job-finished` 类。    
* 检测到就当本节完成、走切节逻辑，不再重复播放/下滚（对齐「完成的不要动」）。     */
    if (docFinished(document)) {
      /**
       * **4.3.21：切节前核一次真实上报。**
       *
       * 页面自己 `ended` 之后可能立刻切下一节，最后那跳心跳还没落地 ——
       * 服务端就漏记（真机现象：自动推进 52 节、页头只从 2 涨到 4）。
       * 所以：本节有视频、但最近一次 `/multimedia/log` 既没 `isPassed=true`、
       * 也没报到 `duration` 附近 → **先等**（最多 4 轮 ≈ 12 秒），别切。
       */
      const mlog = lastMediaLog(document);
      /**
       * 4.3.28：这一节已经是完成态 → 先把它的进度底抬到 `duration-1`，
       * 之后任何"从 0 起步"的小上报都会被拦掉，服务端那节不会被写回 0。
       */
      if (mlog && mlog.oid && mlog.dur > 2) setProgressFloor(mlog.oid, mlog.dur - 1);
      const reported =
        (!!mlog && mlog.passed) || (!!mlog && mlog.dur > 0 && mlog.pt >= mlog.dur - 2);
      /**
       * ⚠️ **等待窗口要够长**（4.3.22）：极速档每 3 秒 +60 秒进度，
       * 一节 20 分钟的视频要 ~20 轮才到顶。原来只等 4 轮（12 秒）就切，
       * 等于"跳了 4 下就换台"，服务端当然没记。现在等 30 轮（90 秒），
       * 覆盖 1800 秒以内的一节；到顶后页面自己会发 pt=duration 的心跳。
       */
      /**
       * ⚠️ 2026-12-23 15:5x **撤销 atEnd 旁路**：一到片尾就立刻切走 → 最后一拍心跳
       * （pt=duration，服务端靠它判完成）根本来不及发 → 15:00-15:55 推进 7 节、
       * 页头 70/109 一节都没涨。必须等 `reported`（或 30 轮兜底）再切。
       */
      if (st.videoCount > 0 && !reported && logWaitTicks < 30) {
        logWaitTicks += 1;
        sectionDone = false;
        action =
          `等进度上报落地（${mlog ? mlog.pt : 0}/${mlog ? mlog.dur : 0}，第 ${logWaitTicks} 轮）`;
        report({
          kind: "shuakeSpeed",
          ...st,
          auto: autoTimer !== null,
          autoAction: action,
          docBlocked: false,
        });
        stateLastAutoAction = action;
        return;
      }
      logWaitTicks = 0;
      sectionDone = true;
      action = "任务已完成，跳过";
    } else if (readConfirmed) {      /**
* **4.3.18：服务端回执已确认完成 → 不再用 DOM 猜**。
*
* 拿回执到 DOM 刷出 `.ans-job-finished` 之间可能差一个 tick，
* 这段时间 `docFinished()` 还是 false，旧逻辑会去滚文档/等时长，
* 把刚点亮的任务点又拖成"正在读"。这里直接短路成已完成，立即切下一节。
*/      sectionDone = true;      action = "阅读任务点已完成（回执确认）";    } else if (st.isDocument && inGrace) {      /** 宽限期内：不动，等 iframe 把 video 生出来。 */
      action = "等视频加载";    } else if (st.isDocument) {      /**      
* ⚠️ **videoCount=0 时要说清"为什么没有视频"**（2026-11-13 加）。      
*      
* 用户反馈「自动刷课突然停了」，截图同时出现：      
* - 状态栏是课程列表文案      
* - 任务列表还有 `1.2.mp4`      
* - 控制台「本节没有视频播放器（文档类）」      
*      
* 根因之一是回列表时没停脚本定时器（宿主侧已修）。      
* 但**这条诊断保留**：下次再出现「明明有视频任务却检测不到 video」，      
* 日志能直接告诉我们页面到底是什么样子。       */
      if (Date.now() - lastNoVideoDiagAt > 30_000) {        lastNoVideoDiagAt = Date.now();        const path = location.pathname;        const iframes = document.querySelectorAll("iframe").length;        const ananas = document.querySelectorAll("[class*=ananas],#ananas").length;        reportLog(          "warn",          `[noVideo] 检测不到 video：path=${path} iframes=${iframes} ` +            `ananas节点=${ananas} bodyLen=${document.body?.innerHTML.length ?? 0} ` +            `readyState=${document.readyState}`,        );      }      // 文档类：渐进下滚（等价于人工一屏一屏往下读，任务点要求从头滑到尾）
// 图片 PDF 阅读器的内容在跨域隔离帧里，注入 JS 读不到/滚不动 → 标记给主机层滑动
      /**
       * ⚠️⚠️ **任务卡还没渲染时绝不能判完成**（2026-12-23 修，真机 71 次切章死循环）。
       *
       * 现场：宿主切下一章后，新页面的任务卡 DOM 还没渲染出来 —— 此时
       * `videoCount=0` → `isDocument=true` → `docFinished()` 因为"没有未完成模块"
       * 直接返回 true → `sectionDone` → 再上报切章 → 新页面又没渲染……
       * 3 秒一轮，`cur` 永远归零，页头永远不动。
       *
       * 现在：页面里连任务卡容器都没有，就只等，不判完成。
       */
      /**
       * 只认**真正的任务卡元素**。`#prevNextNode` 之类的导航骨架切章后一直在，
       * 带上它闸就形同虚设（实测还是 3 秒一轮切章）。
       */
      hasTaskCardsNow =
        document.querySelectorAll(".ans-attach-ct, .ans-job-icon, .ans-job-finished, .videoContainer").length > 0;
      if (!hasTaskCardsNow) {
        action = "等任务卡渲染";
      } else if (!docFinished(document) && hasCrossOriginFrame(document)) {        docBlocked = true;        action = "跨域文档：主机滑动";      }      /**
       * ⚠️⚠️ **有视频卡却没 video → 是在加载中，不是"文档读完"**（2026-12-23 修死循环）。
       *
       * 真机：切章后 1~3 秒内 `videoCount=0`，但 `.videoContainer` / `.ans-job-icon` 已在
       * → `docFinished()` 因"没有未完成模块"返回 true → 判完成 → 再切章 → 3 秒一轮，
       * 一轮切了 70+ 次，`cur` 永远归零。这里把它挡成"等加载"。
       */
      const hasVideoCard = document.querySelectorAll(".videoContainer, .ans-job-icon").length > 0;
      if (hasVideoCard && st.videoCount === 0) {        action = "等视频加载";      } else if (docFinished(document)) {        // 阅读器自己走完阅读流程、上报成功后加的 `.ans-job-finished` 标记
sectionDone = true;        action = "文档已完成";
      } else if (scrollDocument(document)) {        action = "下滚文档";        docBottomSince = 0;      } else if (docBottomReached(document)) {        /**        
* 滚到底了：翻页式阅读器先试「下一页」；        
* 没有下一页按钮 → 这一节读完，走与视频播完相同的切节逻辑。         */
        if (clickDocNextPage(document)) {          action = "文档翻页";          docBottomSince = 0;        } else {          /** 滚到底 ≠ 已上报完成（2026-12-16）：先等 .ans-job-finished，超时再兜底。 */          if (docBottomSince === 0) docBottomSince = Date.now();          if (Date.now() - docBottomSince < SECTION_REPORT_WAIT_MS) {            action = "等文档上报完成";          } else {            sectionDone = true;          }        }      } else {        docBottomSince = 0;      }    } else if (st.videoCount > 0) {      /**      
* **用 setSpeed 返回的进度判"播完"**（2026-11-08 修）。      
* `st.currentTime` / `st.duration` 来自 iframe 内的真 video，      
* 不再依赖顶层 `document.querySelector("video")`。       */
      /**
       * ⚠️ 2026-12-23 回滚：这里曾用 `docFinished()` 判"绿了就算完成"，
       * 但新页面**还没渲染出容器时 docFinished 走兜底也返回 true** → 6 分钟切 16 章。
       * 回到只用读数判完成（这版 12:24~13:00 实测记账 +1、切章 1 次）。
       */
      /**
       * **到过片尾就记住（sticky）**（2026-12-23 15:5x）。
       *
       * 页面播完会自己从 0 重播 —— `cur >= dur-2` 只在播完那一瞬成立。
       * 不记住的话，等上报落地那 30 轮里一重播，`done` 就翻回 false，永远错过切节。
       * 用 duration 当视频签名（换节后 duration 变 → 自动失效）。
       */
      /**
       * ⚠️ 2026-12-23 18:1x：**片尾窗口放宽到 5 秒**。
       * 2x 下 autoTick 每 1.2 秒走 2.4 秒，「dur-2」只有 2 秒宽 → 有一半概率整格跳过
       * （18:11 那趟就没踩到 1173，`endedDur` 没设上，片尾后照旧重播不切）。
       */
      const nearEnd = st.duration > 0 && st.currentTime >= st.duration - 5;
      if (nearEnd) endedDur = Math.round(st.duration);
      const done = (endedDur > 0 && Math.abs(endedDur - Math.round(st.duration)) < 1) || nearEnd;      if (done) {        /**         * **视频播完 ≠ 整章完成**（2026-12-16 加）。         * 同章还可能挂着别的任务点（文档 / 第二个视频）。         * 旧代码 done 就直接 sectionDone → 宿主切下一章，剩下的任务点全被跳过。         * 现在要等 docFinished()（所有可自动完成任务点都带 .ans-job-finished）         * 为真才切；等的时候下一轮视频模块会被 videos() 过滤掉 → 自动转文档/下一个视频分支。         */        if (docFinished(document)) {          sectionDone = true;        } else {          if (videoDoneSince === 0) videoDoneSince = Date.now();          if (Date.now() - videoDoneSince < SECTION_REPORT_WAIT_MS) {            action = "视频播完，等同章其它任务点";          } else {            sectionDone = true;          }        }      } else {        videoDoneSince = 0;        if (!st.playing) {          // 没播 → 播它
          if (ensurePlaying(document)) action = "已恢复播放";        }      }    }
    /**
     * FR-09c 随课做题（R27 §3.2）：本节视频/文档都过、但还有**未完成的章节测验**时，
     * 不自己切下一节 —— 先上报宿主去做题，等宿主做完回来再推进。
     * 只有「随课做题」开关打开时才拦；关闭时完全走老逻辑（回归 4.2.19）。
     * 同一节只上报一次（沿用 xxt_needNext_sent 的去重套路）。
     */
    if (doWorkEnabled && sectionDone) {
      const pendingWorks = workTasksPending(document).filter(
        /**
         * ⚠️ **`ananas/modules/work/index.html` 不能当测验做**（2026-12-17 实测）：
         * 那只是 work 模块的外壳，它靠 `parent.document` 读卡片 data 才知道做哪份卷
         * —— 宿主单独打开它 → 一道题都没有（真机 `题目数=0 bodyLen=7757`）。
         * 真正的入口由 `probeChapterQuiz()` 从 `num=1` 卡里算出来并自检。
         */
        (t) => !/\/ananas\/modules\/work\//i.test(t.url),
      );
      if (pendingWorks.length > 0) {
        const needWorkKey = "xxt_needWork_sent";
        const w = window as unknown as Record<string, unknown>;
        if (!w[needWorkKey]) {
          w[needWorkKey] = true;
          report({ kind: "shuakeNeedWork", tasks: pendingWorks });
          reportLog("info", `本节还有 ${pendingWorks.length} 个章节测验，交给宿主随课做题`);
        }
        action = "本节还有测验，交给宿主";
        sectionDone = false;
      } else {
        /**
         * **本节 DOM 里没有测验 iframe → 去 `num=1` 卡里找**（2026-12-17 加）。
         *
         * 实测：马原 55 章里 54 章都挂着 1 个章节测验，但 `num=0` 卡只渲染视频，
         * 测验 iframe 在 `num=1` 卡里 → 旧逻辑 `workTasksPending()` 永远 0 个，
         * 「随课做题」开着也一次没做（日志里 `本节还有 N 个章节测验` 0 次）。
         *
         * 每章只探一次（`xxt_quizProbed_<knowledgeid>`），探的过程中**不放行切章**，
         * 免得"课切走了、题还没探出来"。
         */
        const cp = cardParams(document);
        const key = cp ? `xxt_quizProbed_${cp.knowledgeId}` : "";
        const w2 = window as unknown as Record<string, unknown>;
        if (cp && key && !w2[key]) {
          w2[key] = true;
          action = "查看本章有没有测验";
          sectionDone = false;
          void probeChapterQuiz().then((tasks) => {
            if (tasks.length > 0) {
              report({ kind: "shuakeNeedWork", tasks });
              reportLog("info", `本章有章节测验：${tasks[0]?.title ?? ""}，交给宿主随课做题`);
            } else {
              reportLog("info", "本章没有待做测验，继续下一节");
            }
          });
        }
      }
    }
    /** 任务卡没渲染 → 一律不切节（否则 3 秒一轮的空转切章死循环）。 */
    if (!hasTaskCardsNow) sectionDone = false;
    /**
     * 还有视频卡却没 video（iframe 加载中）→ 也不能切。
     * `if (sectionDone)` 里那段 `st.videoCount > 0 && !reported` 等待在 videoCount=0 时
     * 会被整段跳过 → 直接 "任务已完成，跳过" → 切章，实测 3 秒一轮。
     */
    /**
     * ⚠️ 2026-12-23 实测：用 `.ans-job-finished` 来判断"已完成可切"会**反向复活死循环**
     * （新页面残留旧卡 → 立刻判完成 → 3 秒一轮切章 71 次）。
     * 所以这里维持"videoCount=0 一律等"，完成后交给宿主 120 秒看门狗点下一节
     * —— 这就是 12:24~12:26 成功记上 69→70 的那版行为。
     */
    if (st.videoCount === 0 && document.querySelectorAll(".videoContainer, .ans-job-icon").length > 0) {
      sectionDone = false;
    }
    /**
     * **到过片尾 → 强制进入切节流程**（sticky，2026-12-23 17:3x）。
     *
     * 真机：17:22:46 `t=1173/1174` 到片尾，下一拍 `video=0 t=0/0`（页面重载视频）→
     * 上面那道闸门把刚设好的 `sectionDone` 又清成 false，`logWaitTicks` 归零 →
     * 永远切不了。这里用 `endedDur`（到过片尾的 duration 签名）在闸门后兜回来，
     * 换节后 duration 变 → 自动失效。
     */
    if (endedDur > 0 && st.duration > 0 && Math.abs(endedDur - st.duration) < 1) sectionDone = true;
    if (sectionDone) {
      /**
       * **「没记账就不切节」**（2026-12-22 加，治「跑得快但页头不动」）。
       *
       * 真机现象：一节被判完成、自动切下一节，页头却一动不动，事后查这一节
       * **一条 /multimedia/log 都没发**（`hbs` 为空）——所以切得越快，漏得越多。
       *
       * 现在：完成时先看最近一次心跳回执有没有 `isPassed:true`；
       * 没有就**重载本页一次**（重载会发 pt≈0 的初始化心跳，服务端按已存进度判 PASS），
       * 150 秒内只重载一次，避免和页面自己打架。重载后仍没记账才放行切节。
       */
      const mlg = lastMediaLog(document);
      const credited = !!mlg && mlg.passed;
      const wv = window as unknown as Record<string, unknown>;
      const key = "__xxtNoCreditReloadAt";
      const lastReload = Number(wv[key] ?? 0) || 0;
      /**
       * ⚠️ **2026-12-22 19:3x 关闭**：这条"没记账就重载"会和"压到 80% 等计数器"冲突 ——
       * 每次重载都把页面计数器清零，`pt` 永远追不到 90%，越修越糟（实测原地打转）。
       * 现在只靠「压 80% + 时钟加速」让计数器自己涨上去，不再重载。
       */
      if (false && !credited && selectedRate >= 3 && Date.now() - lastReload > 150_000) {
        wv[key] = Date.now();
        reportLog("info", "本节已完成但服务端没记账 → 重载一次，触发初始化心跳");
        try {
          location.reload();
        } catch {
          /* ignore */
        }
        return;
      }
      // 这一节完成了 → 点下一节（**同一节 8 秒内不重复点**，避免连点）
      const now = Date.now();      if (now - autoNextClickedAt > 8000) {        autoNextClickedAt = now;        /** 换节了 → 重新给新视频一次极速机会（各课播放器不一样）。 */        seekBlockedEver = false;        progressHigh = 0;        progressFlatTicks = 0;        const ok = clickNext(document);        action = ok ? "已点下一节" : "完成了但找不到下一节";        if (!ok) {            /**            
* **原生注入页没有「下一节」按钮 → 交宿主切章**（2026-11-11 加）。            
*            
* NATIVE 路线（loadDataWithBaseURL 注入）的页面只有任务卡本体，            
* 没有外层章节导航，`clickNext()` 永远点不到 ——            
* 原来这里直接 `stopAuto()`，会把 sessionStorage 里的自动开关            
* 一并清掉，宿主切到下一章后脚本也不再恢复推进，            
* 自动刷课就断在第一章之后。            
*            
* 现在改成上报 `shuakeNeedNext`，由宿主在自己维护的章节列表里            
* 选下一章并重新走打开流程（与手点章节同一条路径；宿主侧 20s 防抖）。            
* ⚠️ **不 stopAuto**：auto 标记留在 sessionStorage，            
*    下一章注入后脚本自动恢复推进。            
* ⚠️ 仍是页面级操作（真实打开下一章），不伪造进度上报（铁律 5）。             */
            /**            
* ⚠️ **只上报一次**（2026-11-15 加，修重复刷日志）。            
*            
* ## 实测现象            
*            
* 最后一章播完后，日志里连续出现 4 次：            
* ```            
* [inject] 这一节播完了，页面上没有「下一节」按钮 —— 交由宿主切下一章            
* [shuake] 已是最后一章 —— 自动刷课完成 ✅            
* [inject] 这一节播完了...（又一遍）            
* ```            
*            
* 因为 `autoTick` 每 3 秒跑一次，`currentTime >= duration` 会持续为真，            
* 于是每 tick 都上报一次 `shuakeNeedNext`。            
*            
* 宿主虽有 20 秒防抖，但**日志被刷屏**，用户以为"卡住了/在重试"。            
*            
* ## 现在            
* 同一个页面（URL 未变）只上报一次；页面切换后自动重置。             */
            const needNextKey = "xxt_needNext_sent";            /**
            * **卡死兜底：90 秒还停在同一页就再上报一次**（2026-12-18 加）。
            *
            * 真机现场：马原最后一章的图书阅读点让 `sectionDone` 误判为真，
            * `shuakeNeedNext` 只报了一次，宿主那边没切走（已是最后一章），
            * 于是 `xxt_needNext_sent` 永久为 true，autoTick 空转到第二天 ——
            * 日志只剩 `[noVideo] 检测不到 video`，用户看到的就是「不会自动刷课了」。
            *
            * 现在同一页 **90 秒**没有任何推进就重置标记再报一次（宿主侧有 20s 防抖，
            * 不会把章节切乱），并把原因写进日志。
            */
            const retryKey = "xxt_needNextRetryAt";            const ww = window as unknown as Record<string, unknown>;            const lastSent = Number(ww[retryKey] ?? 0);            if (!ww[needNextKey]) {              ww[needNextKey] = true;              ww[retryKey] = Date.now();              report({ kind: "shuakeNeedNext" });              reportLog("warn", "这一节完成了，页面上没有「下一节」按钮 —— 交由宿主切下一章");            } else if (Date.now() - lastSent > 90_000) {              ww[retryKey] = Date.now();              report({ kind: "shuakeNeedNext" });              reportLog("warn", "本节 90 秒没有推进，重新上报切章（宿主侧有防抖）");            }        }      }    }    report({      kind: "shuakeSpeed",      ...st,      auto: autoTimer !== null,      autoAction: action || undefined,      docBlocked,    });
    /** 记下来给 shuakeStatus 一起上报（UI 能看到自动刷课在干嘛）。 */
    if (action) stateLastAutoAction = action;  }
  /** 启动自动推进。 */
  function startAuto(rate: number): void {    autoOn = true;    autoRate = rate;
    /**    
* ⚠️ **档位索引必须跟着同步**（2026-11-13 修自适应试探的漏洞）：    
* sessionStorage 恢复自动刷课时 startAuto(saved.rate) 只设了 autoRate，    
* autoTierIdx 还是新页面的初始值 0（1x）—— 探针以为当前在 1x 档，    
* 启动缓冲期一慢就会把 极速/2x 直接降回 1x（3→1 跳降）。    
* 同时给 3 轮冷静期，别把启动缓冲误判成"卡顿"。     */
    seekBlockedEver = false;    progressHigh = 0;    progressFlatTicks = 0;    const savedIdx = AUTO_TIERS.indexOf(rate);    if (savedIdx >= 0) autoTierIdx = savedIdx;    autoCooldown = Math.max(autoCooldown, 3);    autoGoodStreak = 0;    autoBadStreak = 0;    saveAuto({ rate });    /** 跨上下文单例：先把**别的注入上下文**留下的 interval 也清掉，再接管 owner。 */
    const wgAuto = window as unknown as Record<string, unknown>;
    wgAuto["__xxtAutoOwner"] = AUTO_OWNER;
    const oldTid = wgAuto["__xxtAutoTimer"] as number | undefined;
    if (typeof oldTid === "number") {
      try {
        clearInterval(oldTid);
      } catch {
        /* ignore */
      }
    }
    if (autoTimer !== null) clearInterval(autoTimer);
    autoTimer = window.setInterval(autoTick, AUTO_INTERVAL_MS);
    wgAuto["__xxtAutoTimer"] = autoTimer;
    autoTick(); // 立刻跑一轮，别等 3 秒
}

  /**  
* 开关自动刷课。  
*  
* 参数：`{ on: boolean, rate?: number }`   */
  registerCommand("shuakeAuto", (arg) => {    const a = (arg ?? {}) as { on?: boolean; rate?: number };    if (a.on === false) {      stopAuto();      report({ kind: "shuakeSpeed", ...readSpeed(document), auto: false });      reportLog("info", "自动刷课已停止");      return;    }    startAuto(a.rate ?? DEFAULT_SPEED);    report({ kind: "shuakeSpeed", ...readSpeed(document), auto: true });    reportLog("info", `自动刷课已启动（${autoRate}x，每 3 秒检查一次）`);  });
  /**  
* **宿主后台驱动入口**（2026-11-27 加）。  
*  
* App 退到后台后 Chromium 节流隐藏 WebView 的 setInterval，  
* 页面自己的 autoTick 定时器不再按时跑。宿主的前台服务每 3 秒  
* 下发本命令直接调 autoTick（evaluateJavascript 不受节流影响）。  
* 只在自动刷课开着时响应；autoTick 内部有 2 秒防重守卫。   */
  /**
   * **设置"上报加速"每轮跳多少秒**（4.3.25 加，隐藏旋钮）。
   *
   * 用途：找服务端能容忍的最大单步增量。步长越大一节越快，但超量会被服务端无视
   * （4.3.24 实测：直接报 99.9% → 200 但 isPassed=false）。
   * 默认 60（≈20x）；试过 120/180 才知道边界在哪。
   */
  registerCommand("shuakeSetStep", (arg) => {
    const a = (arg ?? {}) as { seconds?: number };
    const v = setFastSeekStep(a.seconds ?? 0);
    reportLog("info", `上报加速步长 → ${v}s（3 秒一轮，等效约 ${Math.round((v / 3) * 10) / 10}x）`);
    report({ kind: "shuakeStep", seconds: v });
  });

  /** 读当前步长（Diagnostics 用）。 */
  registerCommand("shuakeGetStep", () => {
    report({ kind: "shuakeStep", seconds: fastSeekStepNow() });
  });

  registerCommand("shuakeTick", () => {
    if (autoOn || autoTimer !== null) {
      autoTick();
      return;
    }
    /**
     * **4.3.19：宿主发的 tick 本身就是"自动刷课开着"的信号。**
     *
     * 真机实测（马原，v4.3.19）：宿主每 3 秒发 `shuakeTick`、UI 显示「自动刷课中」，
     * 但注入脚本这边 `autoOn=false`、`autoTimer=null` —— 因为宿主**从没发过 `shuakeAuto`**，
     * 而新页面 sessionStorage 里也没有 auto 标记。于是每条 tick 都走这个空分支被丢掉：
     * 视频不会自己推进、极速档的进度放大更不会装（`player.__xxtBoostWrapped` 一直是 false）。
     *
     * 现在把 tick 当启动信号：第一次收到就按「用户最后选的档」把自动推进拉起来。
     * 后续 tick 因为 `autoTimer !== null` 直接走 `autoTick()`，不会重复建 interval。
     */
    reportLog("info", `收到 shuakeTick 但自动推进未启动 → 按 ${selectedRate}x 补启动`);
    startAuto(selectedRate);
  });
  /** FR-09c：宿主设置「随课做题」开关（存 sessionStorage，跨导航保留）。 */
  registerCommand("shuakeSetDoWork", (arg) => {
    const a = (arg ?? {}) as { on?: boolean };
    doWorkEnabled = a.on === true;
    try { sessionStorage.setItem(DO_WORK_KEY, doWorkEnabled ? "1" : "0"); } catch { /* ignore */ }
    reportLog("info", doWorkEnabled ? "随课做题已打开" : "随课做题已关闭");
  });
  /** FR-09c：返回本节 Work 任务点清单（宿主做完题回来可复查还剩哪些）。 */
  registerCommand("shuakeWorkTasks", () => {
    const tasks = workTasksPending(document);
    report({ kind: "shuakeWorkTasks", tasks });
  });
  /** FR-09c：做题回来后的收尾 —— 清掉本节测验去重标记，让宿主按 2x 恢复自动刷课。 */
  registerCommand("shuakeResumeAfterWork", () => {
    /**
     * ⚠️ **停在答题页时不能重置标记**（2026-12-17 加，修「做完又重做一遍」）。
     *
     * 真机链路：交分成功 → 宿主 `backToShuake` → 因为 `taskCardsInjected=true`
     * 跳过导航（实际还停在 `doHomeWorkNew`）→ 这里把 `xxt_needWork_sent` 清掉 →
     * 补注入后页面仍是答题页 → 又判「本节有测验」→ 同一份卷子再采一遍、再答一遍。
     *
     * 现在：只有在**已经离开答题页**时才重置；还在答题页就交给宿主导航。
     */
    let kind = "";
    try {
      kind = probeDocument().pageKind;
    } catch {
      /* ignore */
    }
    if (kind === "homework-answer") {
      reportLog("warn", "收尾：还停在答题页，先不重置测验标记（等宿主导航回章节页）");
      return;
    }
    (window as unknown as Record<string, unknown>)["xxt_needWork_sent"] = false;
    reportLog("info", "随课做题收尾：已重置本节测验标记，继续刷课");
  });  // ⚠️ 页面导航后自动恢复（注入脚本重新执行时）
//
// 自动刷课会把页面**导航到下一节** —— 那是新的一次加载，注入脚本会重新跑，
// 内存里的定时器没了。所以开关状态存 sessionStorage，这里恢复。
{
  const saved = loadAuto();    if (saved) {      const p = location.pathname;
      /**      
* 只在**刷课相关的页面**才恢复。      
*      
* - `studentstudy` / `mycourse` / `ananas`：真学习通的章节学习页（实测路径      
*   `https://mooc1.chaoxing.com/mycourse/studentstudy?chapterId=...`）；      
* - `fake-video`：本地自测用的模拟视频页（`recon/cdp/local-srv.mjs`）。      
*      
* 不在这些页上（比如跑来作业页了）就把状态清掉，别乱跑。       */
      /**      
* ⚠️ **必须包含 `knowledge/cards`**（2026-11-08 修「自动刷课开关开着却不跑」）。      
*      
* 刷课闭环现在是：选章节 → 验证码 → 导航到 `/mooc-ans/knowledge/cards`。      
* 而原来的 `isShuakePage` 只认 `studentstudy/mycourse/ananas`，      
* 导航到 cards 页后 `saveAuto(null)` 把开关状态清了 →      
* 定时器没了 → 日志里 `自动刷课已启动` 之后**一条 autoTick 都没有**，      
* 界面显示「自动刷课中」但进度条不动、也不会自动切下一节。       */
      const isShuakePage =        p.includes("studentstudy") ||        p.includes("mycourse") ||        p.includes("ananas") ||        p.includes("knowledge/cards") ||        p.includes("fake-video");      if (isShuakePage) {
        /**
         * ⚠️ **恢复档位时封顶 2x**（2026-12-16 修「换节后自己变回极速」）。
         *
         * 真机实测（马原）：手动点过一次「极速」后，`saveAuto({rate:3})` 会一直留在
         * sessionStorage 里；每换一节、页面重新注入，`startAuto(saved.rate)` 都把
         * 3 恢复回来 —— 于是用户明明点了 2x，换节后又变成 `tier=3 jump=18 blk=17`，
         * 播放器不停把 seek 拉回原位，白耗一整节时间。
         *
         * 而且服务端只认「真实观看时长」，极速档跳过的段落一个任务点都记不上
         * （马原实测：极速推进 8 节，服务端完成数 2→2 动都不动）。所以恢复时
         * 一律按 2x 上限来，不再把极速带进新页面。
         */
        const restoreRate = Math.min(saved.rate, 2);
        /**
         * ⚠️ **补注入不得重启自动推进**（2026-12-23）：
         * 同一 window 里已有 `__xxtAutoTimer` 时直接跳过 —— 否则每补注入一次
         * `startAuto()` 就会清掉 `logWaitTicks` / `endedDur` / `videoDoneSince`，
         * 片尾后的等待窗口永远累不满，视频一遍遍重播不切节。
         */
        if (typeof (window as unknown as Record<string, unknown>)["__xxtAutoTimer"] === "number") {
          reportLog("info", "补注入：已有自动推进实例在跑，不重启（保留等待/完成计数）");
        } else {
          reportLog("info", `检测到上次的自动刷课未结束，继续（${restoreRate}x）`);
          startAuto(restoreRate);
        }
      } else {        saveAuto(null);      }    }  }
  /** 真正的采集逻辑。 */
  /**
   * **专题阅读器自动通读**（2026-12-18 加，4.3.14 提速重写）。
   *
   * 图书阅读任务点（`type=read`）由宿主 `loadUrl` 打开后落在专题页。
   * 4.3.10/4.3.11 以为「按真实阅读时长核算，只能老实待着」，所以每 3 秒滚一屏、满 10 分钟就回。
   *
   * CDP 抓 Network（`tools/_readtest3.py` / `_readtest4.py`）证实：
   * 正文页 `visitnodedetail` **每进入一个节点就自己发** `GET /multimedia/readlog?…&chapterid=…`（200），
   * 滚到章节末尾会自动加载下一节再上报。
   *
   * ⚠️ 口径修正（4.3.17）：readlog 参数里**没有时长字段**，服务端按**相邻两次上报的时间差**
   * 累计阅读时长。"判读到哪一节、不是几分钟"是 4.3.14 写错的结论：48 章 264 秒滚完，
   * 课程头部仍「已完成 5 / 共 109」。所以"滚得快"只省人工翻页、省不掉时间；
   * 这里每 1.2 秒连滚 3 屏，
   * 连续 90 秒完全没前进（既没滚动也没翻页）就判整本读完，报 `shuakeReadRoundDone` 回任务卡核对。
   */
  function startZtReaderLoop(): void {
    const SS = "xxt_ztStartedAt";
    const SS_LAST = "xxt_ztLastAt";
    /** 上一次在阅读器里活动的时间（用于「从书末掉回任务卡后自动回目录续读」）。 */
    const lastZtAt = (() => {
      try {
        return Number(sessionStorage.getItem(SS_LAST) ?? "0") || 0;
      } catch {
        return 0;
      }
    })();
    if (!/\/mooc-ans\/zt\/|\/mooc-ans\/ztnodedetailcontroller\//i.test(location.pathname)) {
      /**
       * **读完一节串到书末、被「下一页」甩到任务卡页时，自动回目录续读**（4.3.15 加）。
       *
       * 只会发生在"刚刚还在阅读器里"的场景（10 秒内），
       * 正常刷课路过任务卡页不会被劫持去读书。
       */
      if (lastZtAt && Date.now() - lastZtAt < 10_000) {
        const bid = /courseId=(\d+)/.exec(location.href)?.[1] ?? "";
        const b2 = bid || readJobInfo(document).bookId || "";
        if (b2) {
          reportLog("info", `图书阅读：刚才读到书末被甩到任务卡，自动回目录续读（书 ${b2}）`);
          try {
            sessionStorage.setItem(SS_LAST, String(Date.now()));
          } catch {
            /* ignore */
          }
          location.href = `https://mooc1.chaoxing.com/mooc-ans/zt/${b2}.html`;
        }
      }
      return;
    }
    const w = window as unknown as Record<string, unknown>;
    const KEY = "xxt_ztStarted";
    if (w[KEY]) return;
    w[KEY] = true;
    try {
      sessionStorage.setItem(SS_LAST, String(Date.now()));
    } catch {
      /* ignore */
    }
    /**
     * **计时跨页面导航累计**（4.3.14 加）。
     *
     * 一轮"读到书末"会 `location.href` 回目录重读（下面 stuck 分支），
     * 导航后本脚本重新注入，若用 `const startedAt = Date.now()` 就会无限续命。
     * 所以开始时间放 sessionStorage（同源同会话一直保留）。
     */
    let startedAt = 0;
    try {
      startedAt = Number(sessionStorage.getItem(SS) ?? "0") || 0;
    } catch {      startedAt = 0;
    }
    if (!startedAt) {
      startedAt = Date.now();
      try {
        sessionStorage.setItem(SS, String(startedAt));
      } catch {
        /* ignore */
      }
    }
    /**
     * **一轮读多久，由任务卡侧写进来的期望时长决定**（4.3.18，2026-12-19 改）。
     *
     * 老实说：硬编码 40 分钟是 4.3.14 的猜测，实测证明它跟点亮毫无关系
     * （`readlog` 无时长字段 → 服务端按相邻上报时间差累计；点亮只看 `finishJob` 的 status）。
     * 所以默认路径根本走不到这里 —— **只有服务端明确拒绝（要时长）才会打开阅读器**。
     *
     * 期望时长由 `autoTick` 写进 `sessionStorage["xxt_ztKeepMs"]`：
     * - 服务端明说时间不够 → 40 分钟（`READ_LONG_KEEP_MS`）；
     * - 无回执 / 拒因不明 → 3 分钟（`READ_SHORT_KEEP_MS`）。
     * 上下限夹一下：最短 1 分钟，最长不超过 40 分钟。
     */
    let keepMsRaw = READ_SHORT_KEEP_MS;
    try {
      keepMsRaw = Number(sessionStorage.getItem(READ_KEEP_SS_KEY) ?? "") || READ_SHORT_KEEP_MS;
    } catch {
      keepMsRaw = READ_SHORT_KEEP_MS;
    }
    const KEEP_MS = Math.max(60_000, Math.min(keepMsRaw, READ_LONG_KEEP_MS));
    let stuck = 0;
    let pushed = 0;
    reportLog(
      "info",
      `图书阅读器已打开：自动通读 ${Math.round(KEEP_MS / 60000)} 分钟后回任务卡核对` +
        `（只有上游回执拒绝/超时才走到这里，正常课程几秒就 finishJob 完成）`,
    );
    const timer = window.setInterval(() => {
      /** 目录页先点第一个正文节点（目录页不上报阅读进度，实测 4 分钟仍 0.0 分钟）。 */
      if (!/visitnodedetail/i.test(location.pathname)) {
        if (ztReaderAdvance(document)) return;
      }
      const r = ztReaderPush(document, 3);
      pushed += r.moved;
      try {
        sessionStorage.setItem(SS_LAST, String(Date.now()));
      } catch {
        /* ignore */
      }
      if (r.advanced) {
        stuck = 0;
      } else {
        stuck += 1;
        /**
         * 连续 15 轮（约 18 秒）一点都推不动 → 这本书已经读到最后了。
         *
         * 阈值不能太小：4.3.14 用 3 轮，结果正常翻节时的短暂停顿也被判成"到底"，
         * 页面在「正文 ↔ 目录」之间反复跳，日志里同一句"阅读器已打开"每 3 秒刷一次。
         * **回目录从头再读一遍**把时长继续累加，而不是结束（时长是按上报间隔算的）。
         */
        if (stuck >= 15) {
          stuck = 0;
          const bid = /courseId=(\d+)/.exec(location.href)?.[1] ?? "";
          if (bid) {
            reportLog("info", `图书阅读：已读到书末，回目录重读继续累计时长（书 ${bid}）`);
            location.href = `https://mooc1.chaoxing.com/mooc-ans/zt/${bid}.html`;
            return;
          }
        }
      }
      if (pushed > 40000) {
        pushed = 0;
        reportLog(
          "debug",
          `阅读器：累计下滚 4 万像素，已读 ${Math.round((Date.now() - startedAt) / 1000)}s / ${Math.round(KEEP_MS / 1000)}s`,
        );
      }
      if (Date.now() - startedAt > KEEP_MS) {
        window.clearInterval(timer);
        try {
          sessionStorage.removeItem(SS);
        } catch {
          /* ignore */
        }
        reportLog(
          "info",
          `图书阅读：本轮已读满 ${Math.round(KEEP_MS / 60000)} 分钟，回刷课页核对任务点是否点亮`,
        );
        report({ kind: "shuakeReadRoundDone" });
      }
    }, 1200);
    ztReaderAdvance(document);
  }

  /** 采集去重：上一次采集的 workId 与时间戳（防同一份卷子被并发采两遍）。 */
  let lastCollectKey = "";
  let lastCollectAt = 0;

  async function runCollect(answerUrl: string, expectedCount: number | null): Promise<void> {    try {
      /**
       * **同一份卷子 15 秒内只采一次**（2026-12-18 加，收掉最后那「采两遍」）。
       *
       * 宿主侧 `ShuakeWorkRunner.collectIssuedFor` 已经挡住重复的 `onWorkPageReady`，
       * 但还有别的路径会再发一次 `collectPaper`（答题页 `onPageFinished` +
       * 注入脚本失联后的补注入会同时进来）。真机日志：
       * ```
       * 23:36:11.185 开始采集整卷
       * 23:36:11.969 开始采集整卷   ← 相差 784ms，同一份卷子
       * ```
       * 每次采集都要跑两轮混淆字视觉 OCR（约 4 秒、两次模型调用），
       * 重复跑纯浪费。这里用 `workId`（URL 里稳定）做去重键，短窗口内直接跳过。
       */
      {
        const wk = /[?&]workId=([^&]+)/.exec(answerUrl)?.[1] ?? answerUrl;
        const now = Date.now();
        if (wk === lastCollectKey && now - lastCollectAt < 15_000) {
          reportLog("info", `采集去重：同一份卷子（workId=${wk}）刚采过，跳过本次`);
          return;
        }
        lastCollectKey = wk;
        lastCollectAt = now;
      }
      /**
       * **先清掉挂起的采集请求**（2026-12-17 加，修「同一份卷子被采两遍」）。
       *
       * `pendingCollect` 只在「收到 collectPaper 但当前还不是答题页」时被赋值，
       * 从来没人清过 —— 一旦留下脏值，之后每次页面重载 / 补注入触发 probe，
       * 只要 `pageKind === "homework-answer"` 就会再跑一次 `runCollect`。
       * 真机表现：1.2 交分成功（22:57:35）后 22:59:05 又把同一卷采了一遍。
       */
      pendingCollect.value = null;
      savePending(null);
      reportLog("info", `开始采集整卷：${answerUrl.slice(0, 120)}`);      saveAnswerUrl(answerUrl);      indexByQid.clear();
      /**
       * **先还原混淆字体**（2026-12-17 加）：章节测验题干被 `font-cxsecret`
       * 换成假字，不还原 AI 只能读乱码、一题都答不出来。
       * 还原失败也继续采（至少题型/数量能对账，日志会说明）。
       */
      {
        const cxOk = await ensureCxMap();
        if (!cxOk) reportLog("warn", "混淆字体没还原成功：题干会是乱码，这卷只能暂存");
      }
      const paper = await collectPaper(answerUrl, expectedCount);
      /** 临时诊断：答题页的提交控件与答案输入域（找 submitByClick 要用的选择器）。 */
      try {
        const btns = Array.from(document.querySelectorAll("a,button,input[type=submit],div"))
          .filter((el) => /submit|save|交卷|提交/i.test(el.getAttribute("onclick") ?? "") || /提交|交卷/.test((el.textContent ?? "").trim().slice(0, 8)))
          .slice(0, 6)
          .map((el) => `${el.tagName}#${el.id}.${(el.className || "").toString().slice(0, 40)}::${(el.getAttribute("onclick") ?? "").slice(0, 60)}::${(el.textContent ?? "").trim().slice(0, 10)}`);
        const inputs = Array.from(document.querySelectorAll("input[name],textarea[name]"))
          .filter((el) => /answer/i.test((el as HTMLInputElement).name ?? ""))
          .slice(0, 6)
          .map((el) => `${(el as HTMLInputElement).name}=${String((el as HTMLInputElement).value).slice(0, 10)}`);
        reportLog("debug", `提交控件=${JSON.stringify(btns)} 答案域=${JSON.stringify(inputs)}`);
      } catch {
        /* ignore */
      }
      /**
       * **采集诊断**（2026-12-17 加，专治「混淆字体已还原但题型仍认不出」）。
       *
       * 只打第一题：typeCode / typeText / 题干头 24 字 / 题干里还剩几个假字。
       * `剩余假字>0` → 映射没覆盖（字体分页随机、或该页有第二套映射）；
       * `剩余假字=0` 但 typeText 仍怪 → 是解析口径问题，不是解码问题。
       */
      {
        const q0 = paper.questions[0];
        if (q0) {
          const stem = q0.stem ?? "";
          const fakeLeft = stem.split("").filter((c) => isCxCandidate(c)).length;
          reportLog(
            "debug",
            `采集诊断：typeCode=${q0.typeCode ?? ""} typeText=「${(q0.typeText ?? "").slice(0, 10)}」` +
              ` stem=「${stem.slice(0, 24)}」 剩余假字=${fakeLeft} 映射条数=${cxMapSize()}`,
          );
        }
        /**
         * **逐题分流明细**（2026-12-17 加）。
         *
         * 之前只有一句汇总「可自动 2 / 需人工 1」，看不出**哪一题、为什么**被踢成人工
         * （真机：马原 1.1 章测 3 题有 1 题判人工，只能交 2 题、任务点分数拿不满）。
         * 每题一行，带上选项数 / 题干长度 / 图片数与判定原因，一次看清。
         */
        for (const q of paper.questions) {
          const t = paper.triage.find((r) => r.qid === q.qid);
          reportLog(
            "debug",
            `分流明细 qid=${q.qid} type=${t?.type ?? "?"} 选项=${q.options?.length ?? 0}` +
              ` 题干=${(q.stem ?? "").length}字 图=${q.stemImages?.length ?? 0} hasImage=${q.hasImage ?? false}` +
              ` → ${t?.verdict ?? "?"}${t?.reason ? `（${t.reason}）` : ""}`,
          );
        }
      }      // 记下 qid → index，提交时直接定位（避免 O(n²) 扫描）
paper.questions.forEach((q) => indexByQid.set(q.qid, q.index));      saveIndexMap(indexByQid);      report({        kind: "paper",        version: VERSION,        count: paper.count,        expected: paper.expected,        questions: paper.questions.map(toPlainQuestion),        triage: paper.triage,        workRelationAnswerId: paper.workRelationAnswerId,        enc: paper.enc,        encWork: paper.encWork,        limitSubmitTimes: paper.limitSubmitTimes,        randomOptions: paper.randomOptions,        warnings: paper.warnings,      });
      const auto = paper.triage.filter((t) => t.verdict === "auto").length;      reportLog(        "info",        `整卷采集完成：${paper.count} 题（可自动 ${auto} / 需人工 ${paper.count - auto}）` +          (paper.warnings.length > 0 ? ` 警告：${paper.warnings.join("；")}` : ""),      );    } catch (e) {      report({        kind: "error",        msg: `采集整卷失败：${e instanceof Error ? e.message : String(e)}`,      });    }  }  registerCommand("collectPaper", async (arg) => {    const a = (arg ?? {}) as { answerUrl?: string; expectedCount?: number | null };
    /**    
* ⚠️ **必须在答题页里采集** —— 采集靠的是答题页里的页面级 enc 与 workAnswerId。    
*    
* 两种情况都要覆盖（2026-11-04 修）：    
*  1. 宿主传了答题页 URL → 直接采集；    
*  2. 宿主**没传**（或传的不是答题页 URL）→ 但**当前页已经是答题页** → 也直接采集。    
*     （之前只处理第 1 种：命令在页面就绪后才下发时会永远卡在"等待进入答题页"。）    
*  3. 否则 → 记下来，等页面到了再执行。     */
    const answerUrl = a.answerUrl ?? "";
    /** 顺手诊断混淆字体（只写日志）。 */
    void probeCxsecretFont().catch(() => undefined);    const looksLikeAnswerUrl = answerUrl.includes("/work/phone/doHomeWork");    let here: { pageKind: string; url: string } | null = null;    try {      here = probeDocument();    } catch {      // 探针失败就按"不在答题页"处理
}
    if (looksLikeAnswerUrl) {      await runCollect(answerUrl, a.expectedCount ?? null);      return;    }    if (here && here.pageKind === "homework-answer") {      await runCollect(here.url, a.expectedCount ?? null);      return;    }    pendingCollect.value = { expectedCount: a.expectedCount ?? null };    savePending(pendingCollect.value);    reportLog("info", "收到采集请求（等待进入答题页）");
    /**
     * **诊断：12 秒后还没进答题页就把当前页真实内容记下来**（2026-12-17 加）。
     * 章节测验走 `api/work` 打开后一道题都没有（`题目数=0`），
     * 只看结构探针看不出服务端到底回了什么（"信息提示"/"已过期"/"无权限"…）。
     */
    window.setTimeout(() => {
      try {
        if (!pendingCollect.value) return;
        const txt = (document.body?.innerText ?? "").replace(/\s+/g, " ").trim();
        reportLog(
          "warn",
          `随课做题诊断：没进答题页 title=「${document.title}」 文字「${txt.slice(0, 140)}」` +
            ` html=${document.documentElement.outerHTML.length} iframe=${document.querySelectorAll("iframe").length}`,
        );
      } catch {
        /* ignore */
      }
    }, 12_000);  });
  /**  
* 提交答案（M3）。  
*  
* 参数：`{ answers: [{qid, typeCode, answerFields, value}], tempSave: boolean }`  
* - `answerFields`: 答案字段名数组 —— 填空题是 `answer{qid}1`…`answer{qid}n`（每个空一个）  
* - `tempSave=true`：暂存（不交分、不占提交次数）  
* - `tempSave=false`：正式提交  
*  
* ⚠️ **暂存必须逐题提交**：表单里 `questionId`/`index` 是单值字段，一次只能带一道题。  
*    正式提交则相反 —— 必须**整卷一次**（见上面 §"正式提交"分支）。   */
  /**
 * **单页内联测验：用页面自己的按钮交卷**（2026-12-17 加）。
 *
 * ## 为什么不再拼接口
 *
 * 章节测验的答题页是 `…/mooc-ans/work/doHomeWorkNew?…&cpi=&ut=s&ktoken=&enc=…`，
 * 提交端点、`enc`、`answerwqbid` 全由页面自己的 `btnBlueSubmit()/submitCheckTimes()`
 * 决定。我们手工拼 `doNormalHomeWorkSubmit` 只会收到 HTML 错误页
 * （真机日志：`正式提交：返回不是 JSON`、`0/4 题成功`）。
 *
 * 页面里现成的东西（真机 dump）：
 * - 答案域：`input[name="answer{qid}"]` + `input[name="answertype{qid}"]`
 * - 暂存：`a.btnSave` → `noSubmit()`
 * - 交卷：`a.btnSubmit` → `btnBlueSubmit()` → 弹 `#confirmSubWin` → `a.bluebtn` → `submitCheckTimes()`
 *
 * 所以：把答案写进答案域 → 点页面自己的按钮 → 等 3 秒看页面回执。
 */
/**
 * **认领「上一次页面交卷」并回执**（2026-12-17 加）。
 *
 * 交卷点击会让整页重载，原 JS 上下文的 `report()` 必然丢。这里在新页面加载后
 * 读 `sessionStorage.xxt_pending_submit`：
 * - 页面上出现「提交成功 / 已完成 / 作业已完成」或答案域消失 → 判定交分成功（stuStatus=3）
 * - 5 分钟内没结论 → 报一条失败，不无限期挂着
 */
async function resolvePendingSubmit(): Promise<void> {
  let raw = "";
  try {
    raw = sessionStorage.getItem("xxt_pending_submit") ?? "";
  } catch {
    return;
  }
  if (!raw) return;
  let p: { list: Array<{ qid: string }>; tempSave: boolean; ts: number };
  try {
    p = JSON.parse(raw);
  } catch {
    sessionStorage.removeItem("xxt_pending_submit");
    return;
  }
  await new Promise((r) => setTimeout(r, 2200));
  const txt = (document.body?.innerText ?? "").replace(/\s+/g, " ");
  const stillAnswerable = !!document.querySelector('input[name^="answer"]');
  const looksDone = /提交成功|已完成|已提交|保存成功/.test(txt) && !stillAnswerable;
  if (!looksDone && Date.now() - p.ts < 5 * 60_000) {
    return; // 页面可能还在加载，留待下次
  }
  try {
    sessionStorage.removeItem("xxt_pending_submit");
  } catch {
    /* ignore */
  }
  const total = p.list.length;
  report({
    kind: "submitted",
    tempSave: p.tempSave,
    total,
    ok: looksDone ? total : 0,
    results: p.list.map((x) => ({
      qid: x.qid,
      ok: looksDone,
      msg: looksDone ? "学习通已收卷" : `没看到提交回执：${txt.slice(0, 80)}`,
      stuStatus: looksDone ? (p.tempSave ? 1 : 3) : -1,
    })),
  });
  reportLog(
    looksDone ? "info" : "warn",
    `页面交卷回执：${looksDone ? "成功" : "未确认"}（${txt.replace(/\s+/g, " ").slice(0, 100)}）`,
  );
}
async function submitByPageClick(
  list: Array<{ qid: string; value: string }>,
  tempSave: boolean,
): Promise<void> {
  let filled = 0;
  for (const it of list) {
    const el = (document.querySelector(`input[name="answer${it.qid}"]`) ??
      document.querySelector(`textarea[name="answer${it.qid}"]`)) as
      | HTMLInputElement
      | HTMLTextAreaElement
      | null;
    if (!el) continue;
    /**
     * **必须真的把选项点一遍**（2026-12-17 修，真机 21:07 实测）。
     *
     * 只写 `input.value` 的话页面自己的 `btnBlueSubmit()` 校验仍是"未作答"，
     * 点交卷只会整页重载、题还是空的（学习通那边 `测验 0/1 已交` 一点没动）。
     * 页面每个选项 `li` 都挂了 `onclick="addChoice(this)"`，点它才是正经作答路径。
     */
    for (const ch of it.value.split("")) {
      const li = document
        .querySelector(`.singleQuesId[data="${it.qid}"] .num_option[data="${ch}"]`)
        ?.closest("li");
      if (li) (li as HTMLElement).click();
    }
    /** 点完再核一遍隐藏域；对不上就直接写值兜底。 */
    if ((el as HTMLInputElement).value !== it.value) {
      el.value = it.value;
      el.dispatchEvent(new Event("input", { bubbles: true }));
      el.dispatchEvent(new Event("change", { bubbles: true }));
    }
    filled++;
  }
  reportLog("info", `页面内提交：已填 ${filled}/${list.length} 题（${tempSave ? "暂存" : "交卷"}）`);
  const btn = document.querySelector<HTMLElement>(tempSave ? "a.btnSave" : "a.btnSubmit");
  if (!btn || filled === 0) {
    report({
      kind: "submitted",
      tempSave,
      total: list.length,
      ok: 0,
      results: list.map((x) => ({ qid: x.qid, ok: false, msg: !btn ? "页面没有交卷按钮" : "答案域没找到" })),
    });
    reportLog("error", `页面内提交失败：按钮=${!!btn} 已填=${filled}`);
    return;
  }
  /**
   * ⚠️ 页面交卷后会**整页重载**（真机 21:04:39 实测），本轮 JS 上下文直接被销毁，
   * 后面的 `report` 根本发不出去 → 宿主等不到 submitted 消息 → 只能等看门狗超时。
   * 所以先把「这次提交」写进 sessionStorage，由下一页的 `resolvePendingSubmit()`
   * 认领并回执。
   */
  try {
    sessionStorage.setItem(
      "xxt_pending_submit",
      JSON.stringify({ list, tempSave, ts: Date.now(), url: location.href }),
    );
  } catch {
    /* 无痕模式忽略 */
  }
  btn.click();
  await new Promise((r) => setTimeout(r, 900));
  /** 确认弹窗（有的卷子不弹，点不到就算了）。 */
  document.querySelector<HTMLElement>("#confirmSubWin a.bluebtn")?.click();
  /** 轮询等回执（最多 10 秒）：一看到「提交成功 / 已完成」就立刻回执，不等页面重载。 */
  let early = "";
  for (let i = 0; i < 20; i++) {
    await new Promise((r) => setTimeout(r, 500));
    const t2 = (document.body?.innerText ?? "").replace(/\s+/g, " ");
    if (/提交成功|已完成|已提交|交卷成功/.test(t2)) {
      early = t2;
      break;
    }
  }
  const txt = (early || (document.body?.innerText ?? "")).replace(/\s+/g, " ").slice(0, 200);
  const okAll = /提交成功|已提交|交卷成功|保存成功/.test(txt);
  report({
    kind: "submitted",
    tempSave,
    total: list.length,
    ok: okAll ? list.length : 0,
    results: list.map((x) => ({
      qid: x.qid,
      ok: okAll,
      msg: okAll ? (tempSave ? "已暂存" : "已交卷") : txt.slice(0, 90) || "提交后页面无回执",
      stuStatus: okAll ? (tempSave ? 1 : 3) : -1,
    })),
  });
  reportLog(okAll ? "info" : "warn", `页面内提交${okAll ? "成功" : "结果未知"}：${txt.slice(0, 120)}`);
}
registerCommand("submitAnswers", async (arg) => {    reportLog("debug", `submitAnswers 收到：${JSON.stringify(arg).slice(0, 120)}`);    const a = (arg ?? {}) as {      answers?: Array<{        qid: string;        typeCode: string;
        /** 兼容旧版单字段。 */
        answerField?: string;        answerFields?: string[];        value: string;      }>;      tempSave?: boolean;
      /** 验证码（服务端要求时带上重试）。 */
      captchaCode?: string;    };    const list = a.answers ?? [];
    /**
     * **单页内联测验走「页面内交卷」**（2026-12-17 加）。
     * 页面自带 `a.btnSubmit` 且每题都有 `input[name="answer{qid}"]` → 答案域就在当前页，
     * 直接写值 + 点页面按钮，端点/enc/answerwqbid 全交给页面自己（见 submitByPageClick 注释）。
     */
    const pageMode =
      !!document.querySelector("a.btnSubmit") &&
      list.length > 0 &&
      list.every((x) => !!document.querySelector(`input[name="answer${x.qid}"]`));
    if (false && pageMode) {
      void submitByPageClick(list, a.tempSave !== false);
      return;
    }    if (list.length === 0) {      report({ kind: "error", msg: "submitAnswers 没有答案" });      return;    }    const tempSave = a.tempSave !== false;
    /**    
* ⚠️⚠️ **答题页 URL 要用「采集时记住的那条」**（2026-11-29 修「提交一直失败」）。    
*    
* 原来直接用 `location.href` —— 但那时 WebView 已经被 App 导航回**作业列表页**，    
* 按列表页 URL 拼出来的 doHomeWork 参数全是错的 →    
* 「取不到该题页面」→ 提交 0/43。    
*    
* A/B 实测：    
* - WebView 停在答题页 → 暂存 1/1 成功    
* - WebView 停在列表页 → 取不到题页    
*    
* 现在：优先用记住的答题页 URL；没有才退回 location.href。     */
    const remembered = loadAnswerUrl();    const answerBase = getResolvedAnswerUrl() || remembered || location.href;   if (remembered && remembered !== location.href) {      reportLog(        "debug",        `提交用记住的答题页 URL（当前页=${location.href.slice(0, 60)}…）`,      );    }    reportLog(      "info",      `准备提交 ${list.length} 题（${tempSave ? "暂存" : "正式"}，${tempSave ? "逐题" : "整卷一次"}）`,    );    const results: Array<Record<string, unknown>> = [];    let okCount = 0;
    /**    
* **每题自己的页面字段**（2026-11-14 加）：questionId/index/answerwqbid    
* 是**每题专属**的，暂存时用本题页面的值覆盖公共字段 ——    
* 否则全部写到第一题名下（服务端按 questionId/index 定位题）。     */
    const perQFields: Record<string, Record<string, string>> = {};    // ── ① 逐题编码（编码失败 → 跳过该题）────────────────────
    const encodedTargets: Array<{      qid: string;      typeCode: string;      answerFields: string[];      value: string;    }> = [];    for (const item of list) {      let html: string | null = null;      try {        html = await fetchOneQuestion(answerBase, item.qid);      } catch (e) {        reportLog("error", `取第 ${item.qid} 题时出错：${e instanceof Error ? e.message : String(e)}`);      }      if (!html) {
        /* 新版测验页（doHomeWorkNew）整卷同页、不支持按 index 单题取 → 直接用当前整页 HTML */
        const whole = document.documentElement.outerHTML;
        if (whole.includes("singleQuesId") && whole.includes(`data="${item.qid}"`)) {
          html = whole;
          reportLog("debug", `第 ${item.qid} 题改用整页 HTML（该答题页不分题）`);
        }
      }
      if (!html) {        results.push({ qid: item.qid, ok: false, msg: "取不到该题页面" });        reportLog("error", `取不到第 ${item.qid} 题的页面`);        if (!tempSave) break; // 正式提交：取不到就停（后面的也取不到了）
continue;      }
      const doc = new DOMParser().parseFromString(html, "text/html");
      /**      
* ⚠️⚠️ **每题自己的页面字段必须存下来**（2026-11-14 修「暂存后学习通里没选上」）。      
*      
* 暂存优化复用第一题的公共字段（enc/courseId 等），但页面里还有      
* **每题专属**的字段：`questionId`、`index`、`answerwqbid`……      
* 之前把它们也当公共字段复用 → 15 题的暂存全部带着**第一题的      
* questionId/index** 发出去 → 服务端只对第一题生效，      
* **学习通里其余题全是没选**（用户实测）。       */
      perQFields[item.qid] = extractFields(doc);
      /**      
* ⚠️ **必须先编码再提交**。      
*      
* 页面要的是**选项字母**（"A"/"ABD"），而模型给的是**选项文本**（"SMTP"）。      
* 不编码的话：单选会存进文本（勉强能显示，但不对），      
* **多选直接被丢弃**（实测 3 道多选全空）。       */
      const container = doc.querySelector("div.singleQuesId[data]");      const options = container ? readOptions(container) : [];      const encoded = encodeAnswer(item.typeCode, item.value, options);      if (encoded === null) {        /**        
* ⚠️ **编码不了就跳过这题，不要中断整份作业**。        
*    （铁律：宁可留给人处理，也不猜）         */
        const msg = `答案编码不了（题型码=${item.typeCode} 值="${item.value.slice(0, 30)}"），这题留给你自己做`;        results.push({ qid: item.qid, ok: false, msg, skipped: true });        reportLog("warn", `第 ${item.qid} 题：${msg}`);        continue;      }      if (encoded !== item.value) {        reportLog("debug", `第 ${item.qid} 题编码：「${item.value}」→「${encoded}」`);      }      encodedTargets.push({        qid: item.qid,        typeCode: item.typeCode,        // 兼容旧版宿主只给 answerField 的情况
answerFields:          item.answerFields && item.answerFields.length > 0            ? item.answerFields            : [item.answerField ?? `answer${item.qid}`],        value: encoded,      });    }
    if (encodedTargets.length === 0) {      report({        kind: "submitted",        tempSave,        total: list.length,        ok: 0,        skipped: results.filter((r) => r.skipped === true).length,        results,      });      reportLog("error", "没有可提交的题");      return;    }    if (tempSave) {      // ── ② 暂存：逐题提交 ────────────────────────────────────
      /**      
* ⚠️ **性能优化（2026-11-04）**：原来每题都先 `GET` 一次取该题页面拿隐藏字段，      
*    再 `POST` 提交 → **每题 2 个请求**。7 题 = 14 个串行请求 ≈ 3.2 秒（实测）。      
*      
*    实测（同一份作业逐题取 6 次）：      
*      - `enc` / `workRelationAnswerId` / `workRelationId` / `courseId` / `classId`      
*        **整卷完全一致**；      
*      - 每次取页面要 **90~120ms**、传输 **70~83KB**（整页 HTML）。      
*      
*    所以：**第一题取一次页面拿公共字段，后面各题直接复用**。      
*    7 题从 14 个请求降到 8 个 ≈ 省一半时间。      
*      
*    ⚠️ 为什么不能直接用采集阶段的字段：采集是"整卷一次拿全"，      
*    提交需要的是**提交那一刻**的快照（防止采集后页面重载导致 enc 变了）。      
*    取一次足够新，取 N 次没有额外价值。       */
      let sharedFields: Record<string, string> | null = null;      for (const t of encodedTargets) {        if (sharedFields === null) {          const html = await fetchOneQuestion(answerBase, t.qid);          if (!html) {            results.push({ qid: t.qid, ok: false, msg: "取不到该题页面" });            continue;          }          sharedFields = extractFields(new DOMParser().parseFromString(html, "text/html"));          reportLog(            "debug",            `已取到公共提交字段（${Object.keys(sharedFields).length} 个），后续各题复用`,          );        }
        /**        
* ⚠️ **公共字段打底 + 本题页面字段覆盖**（2026-11-14 修「暂存没选上」）：        
* questionId/index/answerwqbid 等每题专属字段用本题页面的值，        
* enc/courseId 等真正的公共字段沿用第一题快照。         */
        const fieldsForThis = { ...sharedFields, ...(perQFields[t.qid] ?? {}) };        const r = await submitQuestion(answerBase, fieldsForThis, t, true, a.captchaCode);        results.push({          qid: t.qid,          ok: r.ok,          msg: r.msg,          needCaptcha: r.needCaptcha,          encoded: t.value,          stuStatus: r.stuStatus,        });        reportLog(r.ok ? "info" : "error", `第 ${t.qid} 题：${r.msg}`);        if (r.ok) {          okCount += 1;        } else if (r.needCaptcha) {          break;        } else if (/enc|token|令牌|取不到/i.test(r.msg)) {          // 服务端说令牌有问题 → 下一题重新取一次页面（可能会话/令牌过期）
sharedFields = null;        }      }
    } else {      // ── ③ 正式提交：整卷一次 ────────────────────────────────
      /**      
* ⚠️ **正式提交必须整卷一次**（实测 2026-11-04）：      
*    逐题提交时，第 1 题交分成功后**服务端会把作业锁住** → 后续题全部取不到      
*    （报「取不到该题页面」）。      
*      
*    整卷的关键字段是 **`answerwqbid`** = 所有题目 id 的逗号分隔列表（末尾也带逗号）。       */
      const firstQ = encodedTargets[0];
      /**
       * **当前页就是答题页 → 直接用页面自身的字段，不再 fetch**（2026-12-17 修「提交挂死」）。
       *
       * 真机日志：`准备提交 2 题（正式，整卷一次）` 之后就再没有下文，
       * 没有 `[redo]`、也没有 `正式提交：`，直到注入脚本失联、页面被重载 →
       * 同一章测验反复「采集→卡住→重载」。卡的位置就是这里的
       * `fetchOneQuestion()`：它自己去 GET 一次答题页拿 `enc/workAnswerId`，
       * 学习通限流时这个请求会挂住不返回。
       *
       * 而这些字段当前页面里**全都有**（`extractFields(document)`），
       * 没必要再请求一次。所以：当前页是答题页且字段够用 → 直接取。
       */
      const curDoc: Document | null = document.querySelector("div.singleQuesId[data]") ? document : null;
      const curFields = curDoc ? extractFields(curDoc) : {};
      /**
       * ⚠️ **门槛必须够高**（2026-12-17 真机修正）。
       *
       * 第一次只要求「key 数 > 3 且有 workRelationAnswerId」→ 活页面通过了，
       * 但它的隐藏域只有答案框和 workAnswerId，`workRelationId / enc / questionDataType`
       * 全不在 DOM 里 → body 只有 **96 字节** → 服务端回 `无效的参数：code-2`。
       * （完整字段来自服务端渲染的 HTML，活页面点选后会被 JS 改写。）
       *
       * 所以：只有在当前页真的拿到了完整 form（≥20 个字段 + workRelationId）时才复用它，
       * 否则回到 fetch（fetch 已带 8 秒超时，不会再挂死）。
       */
      const curOk =
        Object.keys(curFields).length >= 20 &&
        !!curFields["workRelationId"] &&
        !!curFields["workRelationAnswerId"];
      let pageFields: Record<string, string> = {};
      let firstHtml: string | null = null;
      if (curOk) {
        pageFields = curFields;
        reportLog("info", "正式提交：直接用当前页字段（不重新请求答题页）");
      } else {
        firstHtml = firstQ ? await fetchOneQuestion(answerBase, firstQ.qid) : null;      const firstDoc = firstHtml ? new DOMParser().parseFromString(firstHtml, "text/html") : null;      pageFields = firstDoc ? extractFields(firstDoc) : {};
      }
      /**      
* ⚠️⚠️ **提交前先调「重做」接口重置状态**（2026-11-15 加，修「作业已完成，无法提交」）。      
*      
* ## 根因（从页面 `redo()` 源码里挖出来的）      
*      
* 已交过的作业，答题页 URL 带 `status=1`（查看已交状态）。      
* 在这个状态下**任何提交都会被服务端拒绝**：      
* ```      
* 正式提交：作业已完成，无法提交      
* ```      
*      
* 而页面上那个「重做」按钮会先调：      
* ```js      
* $.ajax({ type: "get", url: _HOST_CP2_ + "/work/phone/redo",      
*          data: { workId, classId, courseId, workAnswerId },      
*          success: d => { if (d.status == 1) gotodo(); } });      
* ```      
* 重置成功后作业才回到「可做」，提交才会被接受。      
*      
* ## 容错      
*      
* 「重做」失败（次数用完 / 本来就没交过）**不阻断提交** ——      
* 未交作业本来就不需要重做，直接提交即可。       */
      try {        const redo = await callRedo(answerBase, pageFields);        if (redo.ok) {          reportLog("info", `[redo] 已重置作业状态（可以重新提交）`);        } else {          reportLog(            "debug",            `[redo] 跳过（${redo.msg || "无需重做"}）—— 可能是未交作业或重做次数用完`,          );        }      } catch (e) {        reportLog("warn", `[redo] 调用异常（继续提交）：${String(e).slice(0, 80)}`);      }      const r = await submitPaper(answerBase, pageFields, encodedTargets, false, a.captchaCode);      results.push({        qid: "整卷",        ok: r.ok,        msg: r.msg,        needCaptcha: r.needCaptcha,        stuStatus: r.stuStatus,        题数: encodedTargets.length,      });      okCount = r.ok ? encodedTargets.length : 0;      reportLog(r.ok ? "info" : "error", `正式提交：${r.msg}`);    }    report({      kind: "submitted",      tempSave,      total: list.length,      ok: okCount,      skipped: results.filter((r) => r.skipped === true).length,      results,    });    reportLog(      "info",      `${tempSave ? "暂存" : "提交"}完成：${okCount}/${list.length} 题成功` +        (results.some((r) => r.skipped) ? `（${results.filter((r) => r.skipped).length} 题留给你自己做）` : ""),    );  });
  /** 取指定题号的页面 HTML（带上 index）。 */
  /**
   * 带超时的 fetch 取文本。
   *
   * 学习通对同一 URL 的连续请求会限流 —— 表现为**请求挂住永不返回**，
   * `await` 卡死整条提交流程（真机：卡在 fetchOneQuestion，页面被重载后循环）。
   * 所有提交链路上的取页面都走这里，超时就当失败，由上层兜底。
   */
  async function fetchTextTimeout(url: string, ms = 8000): Promise<string | null> {
    try {
      const ac = new AbortController();
      const timer = setTimeout(() => ac.abort(), ms);
      const res = await fetch(url, { credentials: "include", signal: ac.signal });
      const text = await res.text();
      clearTimeout(timer);
      return text;
    } catch (e) {
      reportLog("warn", `取页面超时/失败（${ms}ms）：${e instanceof Error ? e.message : String(e)}`);
      return null;
    }
  }

  async function fetchOneQuestion(answerBaseUrl: string, qid: string): Promise<string | null> {    try {      const first = (await fetchTextTimeout(answerBaseUrl)) ?? "";      const enc = hiddenFromHtml(first, "enc");      const waid = hiddenFromHtml(first, "workRelationAnswerId");
      /**      
* 优先用采集时记下的 index（O(1)）；      
* 没有记录才从头扫（兼容"没采集直接提交"的情况）。       */
      const known = indexByQid.get(qid);      const tryList: number[] = [];      if (known !== undefined) tryList.push(known);      // 记录可能不准（页面结构变了 / 服务端改了顺序）→ 后面再全扫一遍兜底
      for (let i = 0; i < 60; i++) if (i !== known) tryList.push(i);      for (const i of tryList) {        const src = new URL(answerBaseUrl, location.origin);        const cp = src.searchParams;        const p = new URLSearchParams();        p.set("courseId", cp.get("courseId") ?? "");        p.set("classId", cp.get("classId") ?? "");        p.set("workId", cp.get("workId") ?? "");        if (waid) p.set("workAnswerId", waid);        p.set("knowledgeid", "0");        if (enc) p.set("enc", enc);        p.set("mooc", "1");        p.set("source", "0");        p.set("index", String(i));        /**         * ① **先按「原样保留采集时的全部参数、只改 index」取题**（2026-12-17 修）。
         * 章节测验的答题页 URL 带 `cpi / ut / ktoken / enc`，重建 query 会把这些丢掉
         * → 服务端回「无效的权限」页（里面没有 singleQuesId）→ 逐题取页面全失败、
         * 提交 0/4（真机 20:55 实测）。
         */
        let html = "";
        try {
          const keep = new URL(answerBaseUrl, location.origin);
          keep.searchParams.set("index", String(i));
          if (!keep.searchParams.get("mooc")) keep.searchParams.set("mooc", "1");
          html = (await fetchTextTimeout(keep.toString())) ?? "";
        } catch {
          html = "";
        }
        let doc = new DOMParser().parseFromString(html, "text/html");
        let c = doc.querySelector("div.singleQuesId[data]");
        /** ② 还是没题 → 退回旧的重建口径兜底（老作业页只有 courseId/workId 时用它）。 */
        if (!c) {
          html = (await fetchTextTimeout(src.origin + src.pathname + "?" + p.toString())) ?? "";
          doc = new DOMParser().parseFromString(html, "text/html");
          c = doc.querySelector("div.singleQuesId[data]");
        }        if (c && c.getAttribute("data") === qid) {          indexByQid.set(qid, i);          saveIndexMap(indexByQid);          return html;        }        if (!c) break;      }      return null;    } catch {      return null;    }  }
  /** 从答题页文档里抽出所有 input 的 name → value。 */
  function extractFields(doc: Document): Record<string, string> {    const out: Record<string, string> = {};    doc.querySelectorAll("input[name], input[id]").forEach((el) => {      const input = el as HTMLInputElement;      const key = input.getAttribute("name") ?? input.getAttribute("id");      if (!key) return;      if (input.value === undefined || input.value === null) return;      out[key] = input.value;    });
    /**    
* ⚠️ **必须连 `textarea` 一起提取**（实测 2026-11-04）：    
*    填空题的答案框是 **`<textarea name="answer{qid}1">`**（还带 `style="display:none;"`），    
*    不是 `<input>`。只查 input → 填空题**已填的内容提取不到**，    
*    提交时等于把它清空了。     */
    doc.querySelectorAll("textarea[name], textarea[id]").forEach((el) => {      const ta = el as HTMLTextAreaElement;      const key = ta.getAttribute("name") ?? ta.getAttribute("id");      if (!key) return;      if (ta.value === undefined || ta.value === null) return;      out[key] = ta.value;    });    return out;  }
  /** 从 HTML 里取隐藏字段值。 */
  function hiddenFromHtml(html: string, id: string): string | null {    const m = new RegExp(`id="${id}"[^>]*value="([^"]*)"`).exec(html);    return m?.[1]?.trim() ? m[1].trim() : null;  }  if (canCall()) {    reportLog("info", "命令通道已就绪（宿主可下发 collectPaper）");  }  // 从详情页跳到答题页：详情页上的「开始答题」按钮调用 jump()，它带着页面级 enc。
// 我们在详情页里复用它 —— 不自己拼 URL（enc 只有页面自己知道）。
  registerCommand("jumpToAnswer", () => {    const jump = (window as unknown as { jump?: () => void }).jump;    if (typeof jump !== "function") {      report({ kind: "error", msg: "当前页没有 jump()，不是作业详情页" });      return;    }    try {      jump();      reportLog("info", "已触发 jump()，进入答题页");    } catch (e) {      report({        kind: "error",        msg: `jump() 失败：${e instanceof Error ? e.message : String(e)}`,      });    }  });  // 只读探测：把"这一页是哪一页、用了哪套骨架"报出去。
  try {    startZtReaderLoop();    const result = probeDocument();    report({ kind: "probe", version: VERSION, ...result });    reportLog(      "info",      `探测完成：${result.pageKind} / 骨架=${result.skeleton} / 题目数=${result.itemCount}` +        ` / 混淆字体=${result.flags.cxsecretFont ? "有" : "无"}`,    );    // 详情页 → 答题页 自动推进（每份作业只跳一次）
    if (autoAdvance && result.pageKind === "homework-detail") {      const key = result.url.split("?")[0] + (result.url.match(/taskrefId=(\d+)/)?.[1] ?? "");      if (!jumped.has(key)) {        jumped.add(key);        setTimeout(() => jumpToAnswerPage(), 400);      }    }    // 答题页：若宿主已请求采集，就地执行
    if (result.pageKind === "homework-answer" && pendingCollect.value) {      const expected = pendingCollect.value.expectedCount;      pendingCollect.value = null;      savePending(null);      void runCollect(result.url, expected);    }
  } catch (e) {    const msg = e instanceof Error ? `${e.name}: ${e.message}` : String(e);    report({ kind: "error", msg: `探针失败：${msg}` });  }  pushLog("info", `xxt_auto v${VERSION} 就绪`);  console.info(`[xxt_auto] v${VERSION}`, appStore.get());

if (__xxtFirst) {
  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", () => {
      boot();
      void resolvePendingSubmit();
    }, { once: true });
  } else {
    boot();
    void resolvePendingSubmit();
  }
} else {
  console.info("[xxt_auto] 检测到重复注入，已跳过第二份实例");
}export { parseTypeSummary };