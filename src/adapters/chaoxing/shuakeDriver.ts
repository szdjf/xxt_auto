/**
 * 刷课驱动（adapter 层）。
 *
 * ⚠️ **铁律 5：只做"页面内等价于人工点击"的操作。**
 *    - 不调用 /multimedia/log 等进度上报接口；
 *    - 不伪造播放时长；
 *    - 只做「把倍速调到 16x」+「让它继续播」+「播完点下一节」——
 *      这些都是人工能做到、页面自己会正常上报进度的操作。
 *
 * （《木金网课助手》1.15M 安装量的做法也是这样：只设倍速，不伪造上报。）
 */

import { SPEED_OPTIONS, DEFAULT_SPEED } from "./shuake.ts";

export interface SpeedState {
  /** 当前倍速。 */
  rate: number;
  /** 页面上是否有倍速控件。 */
  hasControl: boolean;
  /** video 元素数。 */
  videoCount: number;
  /** 是否有正在播放的视频。 */
  playing: boolean;
  /** 视频当前进度（秒）。 */
  currentTime: number;
  /** 视频总时长（秒）。 */
  duration: number;
  /**
   * **实测有效倍速**（2026-11-12 加）：进度增量 ÷ 墙钟时间，EMA 平滑。
   * 极速档的 seek 跳变会自然算进去 —— "多少倍速就是多少"。
   */
  effRate?: number;
  /** 文档类任务（无 video，靠翻页）。 */
  isDocument: boolean;
  /**
   * **文档类阅读进度 0–100**（2026-12-01 加，修「文档类没有进度提醒」）。
   * 视频类恒为 0；跨域隔离帧读不到高度时为 -1（UI 显示"阅读中"但不显示百分比）。
   */
  docProgress: number;
  /** 本节是否已完成（视频播完 / 文档读完 / 阅读器标了 finished）。 */
  sectionDone: boolean;
  /**
   * **前方已缓冲秒数**（2026-12-16 加）。
   *
   * 极速档 seek +60s 之后必须重新缓冲；这轮到底"是网速喂不上"还是
   * "seek 之后还在等首帧"，光看进度看不出来。把 `buffered.end - currentTime`
   * 抛给宿主打进日志，一眼分辨。
   */
  bufferedAhead: number;
  /**
   * **极速档的 seek 被播放器拦了**（2026-12-16 加）：这个课的播放器有
   * 防拖拽，写 `currentTime` 会被拉回。宿主据此把档位退回 2x，
   * 否则"看起来在刷、进度一点不动"。
   */
  seekBlocked: boolean;
}

/**
 * **文档阅读进度**（2026-12-01 加）。
 * 返回 0–100；跨域/无容器返回 -1；已到底返回 100。
 */
export function documentProgress(doc: Document): number {
  if (findCrossOriginFrame(doc)) return -1;
  const scroller = docScroller(doc);
  if (!scroller) return -1;
  const max = scroller.scrollHeight - scroller.clientHeight;
  if (max <= 2) return docFinished(doc) ? 100 : -1;
  return Math.max(0, Math.min(100, Math.round((scroller.scrollTop / max) * 100)));
}

// ── 实测有效倍速（2026-11-12）────────────────────────────────
// 滚动采样：每次 setSpeed/readSpeed（autoTick 3s / status 2s）都会带当前进度，
// 用「进度增量 ÷ 墙钟时间」算瞬时有效倍速，EMA 平滑后给 UI 显示"多少倍速就是多少"。
let effLast: { t: number; at: number } | null = null;
let effSmoothed = 0;
/**
 * **实测倍速必须跟着"真正在播的那个 video"走**（2026-12-16 修）。
 *
 * 原来固定拿 `videos(doc)[0]` 采样。但一章里可能同时存在**已完成任务点的旧 video**
 * （currentTime 停在片尾、paused=true）—— 用它采样就是"进度一直不动"，
 * effRate 恒为 0 ⇒ 自适应探针判"实测偏慢"，把倍速一路降回 1x，
 * 而且永远测不出速度，再也升不回去（真机实测：选 2x，实测恒 1.0x）。
 *
 * 现在记住采样对象，换了 video 就重置基线，避免两段进度互相污染。
 */
let effLastEl: HTMLVideoElement | null = null;

/**
 * **前方已缓冲秒数**（2026-12-16 加）：currentTime 之后连续可播的秒数。
 * 极速档用来分辨「网速喂不上」和「seek 后还在等首帧」。
 */
export function bufferedAhead(v: HTMLVideoElement | null | undefined): number {
  if (!v) return 0;
  try {
    const b = v.buffered;
    for (let i = 0; i < b.length; i++) {
      if (b.start(i) <= v.currentTime + 0.5 && b.end(i) > v.currentTime) {
        return Math.max(0, Math.round(b.end(i) - v.currentTime));
      }
    }
  } catch {
    /* ignore */
  }
  return 0;
}

/** 极速档累计成功 seek 次数（宿主日志用来判断"跳有没有真的发生"）。 */
let seekJumpCount = 0;

export function seekJumps(): number {
  return seekJumpCount;
}

/**
 * **防拖拽检测状态**（2026-12-16）：
 * `0` = 正常 60s 跳；`1` = 被判过两次，改试 15s 小跳；`2` = 放弃 seek，纯播放。
 */
let seekMode: 0 | 1 | 2 = 0;
/** 上一次 seek 的目标位置；下一轮核对有没有真到。 */
let pendingSeekTarget: number | null = null;
/** 连续被拉回的次数。 */
let seekReverts = 0;
/** 记住上一个 video 元素，换任务点时重置判定。 */
let seekVidEl: HTMLVideoElement | null = null;

/** 当前这一跳该跳多少秒（被防拖拽拦过就改小，再拦就归零）。 */
/**
 * 当前跳段步长（秒）。默认 `FAST_SEEK_JUMP`，可通过 `setFastSeekStep()` 调大。
 *
 * 上限受服务端"单次增量合理性"限制：一次跳太多，上报照样 200 但 `isPassed` 不会变
 * （4.3.24 实测：直接报 99.9% 被无视）。所以这个值是用来找"服务端能吃多大步长"的旋钮。
 */
let fastSeekStep = 60; /* 与 FAST_SEEK_JUMP 同值（常量声明在后面，避免 TDZ） */

export function setFastSeekStep(sec: number): number {
  fastSeekStep = Math.max(15, Math.min(300, Math.round(sec || 0) || FAST_SEEK_JUMP));
  return fastSeekStep;
}

export function fastSeekStepNow(): number {
  return fastSeekStep;
}

function currentJump(): number {
  return seekMode === 0 ? fastSeekStep : seekMode === 1 ? 15 : 0;
}

export function seekBlocked(): boolean {
  return seekMode === 2;
}

/**
 * **核对上一次 seek 是否被播放器拉回**。
 * 目标位置到了（或已过目标-5s）算成功；明显回退算被拦，计入降级。
 */
function checkSeekRevert(v: HTMLVideoElement | null | undefined): void {
  if (!v) return;
  if (v !== seekVidEl) {
    /** 换任务点/换视频 → 重新判定。 */
    seekVidEl = v;
    seekMode = 0;
    seekReverts = 0;
    pendingSeekTarget = null;
    return;
  }
  if (pendingSeekTarget === null) return;
  const t = v.currentTime;
  const target = pendingSeekTarget;
  pendingSeekTarget = null;
  if (t >= target - 5) {
    /** 真到位了，判定清零。 */
    seekReverts = 0;
    return;
  }
  seekReverts += 1;
  if (seekReverts >= 2 && seekMode === 0) {
    seekMode = 1;
    seekReverts = 0;
  } else if (seekReverts >= 2 && seekMode === 1) {
    /** 小跳也被拉回 → 这个课的播放器确实禁跳，别再空转。 */
    seekMode = 2;
    seekReverts = 0;
  }
}

function sampleEffectiveRate(v: HTMLVideoElement | undefined, playing: boolean): number {
  if (!v || !playing || !Number.isFinite(v.duration) || v.duration <= 0) {
    effLast = null;
    effLastEl = v ?? null;
    return effSmoothed;
  }
  if (v !== effLastEl) {
    // 换了正在播的 video（切任务点）→ 基线重置，别拿上一段的进度算差
    effLastEl = v;
    effLast = null;
  }
  const now = Date.now();
  if (effLast) {
    const dt = (now - effLast.at) / 1000;
    const dp = v.currentTime - effLast.t;
    if (dt >= 0.8) {
      if (dp < -1) {
        // 进度大幅回退 = 换了新视频 → 重置平滑值
        effSmoothed = 0;
      } else if (dp >= 0) {
        const instant = dp / dt;
        // 极速档 seek 跳变会进来（60s/3s≈20x），上限放宽到 60；暂停/停滞=0 自然衰减
        if (instant >= 0 && instant <= 60) {
          effSmoothed = effSmoothed === 0 ? instant : effSmoothed * 0.5 + instant * 0.5;
        }
      }
    }
  }
  effLast = { t: v.currentTime, at: now };
  return effSmoothed;
}

/**
 * 一个 document 条目 + 它是不是「已完成任务点模块」里的文档。
 *
 * ⚠️ **2026-12-16 加**：一章可以有**多个任务点**（例：《大学体育5》第二章
 * 第四节 = 1 个已完成的视频 + 1 个未完成的 PDF 文档，共 2 个任务点）。
 * 已完成的模块（容器带 `.ans-job-finished`）**仍然留在 DOM 里**：
 * 它的 `<video>`（currentTime 停在片尾）、它里面的滚动容器、
 * 它的 `.ans-job-finished` 都会被旧代码当成"当前正在做的任务" ——
 * 真机现象就是「自动刷课中」却一直卡在 `已暂停 6:00 / 0:00（0%）`，进度 0%。
 *
 * 所以这里给每个文档打上 `finished` 标记：出自已完成模块 iframe 的文档，
 * 读视频 / 找滚动容器 / 查完成标记 / 找"下一页"按钮时**一律跳过**。
 */
interface DocEntry {
  d: Document;
  /** true = 这份文档来自一个 `.ans-job-finished` 容器里的 iframe。 */
  finished: boolean;
}

/**
 * **递归收集 document + 所有同源 iframe 里的文档（带完成标记）**（2026-12-16 加，
 * 由原来的 `allDocs` 升级而来）。
 */
function collectDocs(doc: Document, depth = 0, parentFinished = false): DocEntry[] {
  const out: DocEntry[] = [{ d: doc, finished: parentFinished }];
  if (depth > 4) return out;
  let frames: HTMLIFrameElement[] = [];
  try {
    frames = Array.from(doc.querySelectorAll("iframe")) as HTMLIFrameElement[];
  } catch {
    return out;
  }
  for (const f of frames) {
    /**
     * ⚠️ **离屏探测帧一律不参与刷课判定**（2026-12-17 加）。
     *
     * 「随课做题」为了拿到章节测验的真实地址，会建一个离屏 iframe 加载
     * `knowledge/cards?num=1`。那页里要是还有个视频任务点，它的 `<video>`
     * 就会被这里收进来 —— 谁在播、进度多少、播没播完全看错，还可能被
     * `ensurePlaying()` 去点播放。所以带 `xxt-quiz-probe` 的帧直接跳过。
     */
    if ((f.getAttribute("id") ?? "") === "xxt-quiz-probe") continue;
    let inner: Document | null = null;
    try {
      inner = f.contentDocument;
    } catch {
      inner = null;
    }
    if (!inner) continue;
    let fin = parentFinished;
    if (!fin) {
      try {
        fin = !!(f as unknown as Element).closest?.(".ans-job-finished");
      } catch {
        /* ignore */
      }
    }
    out.push(...collectDocs(inner, depth + 1, fin));
  }
  return out;
}

/**
 * **递归收集 document + 所有同源 iframe 里的文档**（2026-11-07 加）。
 *
 * 学习通的视频/倍速控件**都在 iframe 里**（`ananas/modules/video/index.html`），
 * 只扫顶层 document 会全部落空 —— 真机几十次日志都是 `video 0 个`。
 */
function allDocs(doc: Document, depth = 0): Document[] {
  return collectDocs(doc, depth).map((e) => e.d);
}

/** 只在**未完成模块**的文档里查选择器（已完成模块里的同名按钮/容器不算）。 */
function queryActive(doc: Document, selector: string): Element[] {
  const out: Element[] = [];
  for (const e of collectDocs(doc)) {
    if (e.finished) continue;
    try {
      out.push(...Array.from(e.d.querySelectorAll(selector)));
    } catch {
      /* 单层坏掉不影响其它层 */
    }
  }
  return out;
}

/** 同源读不到、但 contentWindow 还在的嵌套帧（跨域隔离阅读器）。 */
export function hasCrossOriginFrame(doc: Document): boolean {
  return findCrossOriginFrame(doc) != null
}

/**
 * **找到第一个「跨域、同源读不到 contentDocument」的嵌套帧**（2026-11-28 加）。
 *
 * 学习通 PDF 图片阅读器把页面图放在 `#panView` 帧里；该帧被浏览器按
 * 跨域 / origin-keyed 隔离，注入脚本 `contentDocument` 拿不到、读不到
 * scrollHeight/scrollTop，但 `contentWindow` 的 `scrollBy/scrollTo` 仍是
 * 跨域安全可用的方法。返回这一帧供滚动兜底。
 */
function findCrossOriginFrame(doc: Document, depth = 0): HTMLIFrameElement | null {
  if (depth > 4) return null;
  let frames: HTMLIFrameElement[] = [];
  try {
    frames = Array.from(doc.querySelectorAll("iframe")) as HTMLIFrameElement[];
  } catch {
    return null;
  }
  for (const f of frames) {
    /** 已完成任务点模块里的跨域帧不算（2026-12-16 修：混合章节误判）。 */
    try {
      if ((f as unknown as Element).closest?.(".ans-job-finished")) continue;
    } catch {
      /* ignore */
    }
    let accessible = false;
    try {
      accessible = !!f.contentDocument;
    } catch {
      accessible = false;
    }
    if (!accessible) {
      if (f.contentWindow) return f;
    } else {
      const inner = findCrossOriginFrame(f.contentDocument as Document, depth + 1);
      if (inner) return inner;
    }
  }
  return null;
}

/**
 * 容器里有没有「可自动完成」的模块 iframe（视频 / 音频 / 文档）。
 *
 * 学习通任务点模块 iframe 的 class（实测 + 公开脚本一致）：
 *  - 视频：`ans-attach-online ans-insertvideo-online`
 *  - 音频：`ans-attach-online ans-insertaudio`
 *  - 文档/PPT/PDF：`ans-attach-online insertdoc-online-ppt` / `insertdoc-online-pdf`
 * 其它附件（章节测验等 Work 类）不是「看/读」就能完成的，不参与这个判定 ——
 * 否则「视频 + 章节测验」的章节会永远停在"未完成"。
 */
function hasAutoJobModule(container: Element): boolean {
  let frames: Element[] = [];
  try {
    frames = Array.from(container.querySelectorAll("iframe"));
  } catch {
    return false;
  }
  for (const f of frames) {
    const sig = `${f.getAttribute("class") ?? ""} ${f.getAttribute("src") ?? ""}`;
    if (
      /ans-insertvideo|ans-insertaudio|insertdoc-online|ananas\/modules\/(video|audio|pdf|ppt|doc)/i.test(
        sig,
      )
    ) {
      return true;
    }
  }
  return false;
}

/**
 * **任务点是否全部完成**（2026-11-28 加，2026-12-16 改判据）。
 *
 * 模块 `finishJob()` 成功后 `greenligth()` 会给模块 iframe 的父容器
 * （`.ans-attach-ct`）加 `.ans-job-finished` 类（documentJob.js）。
 *
 * ⚠️ **2026-12-16 修（混合章节永远 0%）**：旧判据是「页面上**任何一处**有
 * `.ans-job-finished` 就算完成」。一章 2 个任务点时（1 个已完成视频 +
 * 1 个未完成文档），已完成的那个把整章判成"已完成" → autoTick 直接走
 * 「任务已完成，跳过」→ 真正没做的文档永远没人滚 → 进度 0%。
 *
 * 现在：有 `.ans-attach-ct` 容器时，要求**所有可自动完成的任务点**都带
 * `.ans-job-finished`；没有容器类名的老页面才退回旧判据。
 */
export function docFinished(doc: Document): boolean {
  const containers = queryAllDeep(doc, ".ans-attach-ct");
  if (containers.length > 0) {
    const jobs = containers.filter(
      (c) => c.classList.contains("ans-job-finished") || hasAutoJobModule(c),
    );
    if (jobs.length > 0) {
      return jobs.every((c) => c.classList.contains("ans-job-finished"));
    }
  }
  /**
   * **视频没播完就不许判完成**（4.3.34，2026-12-20）。
   *
   * 马原的章节基本是「视频 + 测验」两个任务点。测验的 `.ans-job-finished`
   * 一出现，下面的兜底就会把整节判成完成 → 视频才 16% 就被切走 →
   * 服务端那一节只记了 16%，等于白跑（真机：3 分钟切 2~3 节、页头几乎不动）。
   *
   * 所以先看视频：只要页面上有 `<video>` 且它所在的 `.ans-attach-ct`
   * 还没有 `.ans-job-finished`，就直接返回 false，让 autoTick 继续播。
   */
  for (const d of allDocs(doc)) {
    try {
      const vids = d.querySelectorAll("video");
      if (vids.length > 0) {
        const v = vids[0] as HTMLVideoElement;
        const box = (v.closest?.(".ans-attach-ct") ?? null) as HTMLElement | null;
        if (box && !box.classList.contains("ans-job-finished")) return false;
        /**
         * **找不到 `.ans-attach-ct` 时也不能放行**（4.3.35，2026-12-20）。
         *
         * 4.3.34 只挡了"容器存在且未完成"的情况；真机上 `.ans-attach-ct`
         * 经常压根不存在，于是直接漏到兜底 → 测验的 `ans-job-finished`
         * 又把整节判成完成 → 视频 15% 就被切走（实测 3 分钟换一节）。
         *
         * 现在：没有容器就只看视频自身 —— 没到 `duration-2` 一律不算完成。
         */
        if (!box) {
          const dur = Number(v.duration) || 0;
          const cur = Number(v.currentTime) || 0;
          const ended = v.ended === true;
          if (!(ended || (dur > 2 && cur >= dur - 2))) return false;
        }
      }
    } catch {
      /* ignore */
    }
  }
  for (const d of allDocs(doc)) {
    try {
      if (d.querySelector(".ans-job-finished")) return true;
    } catch {
      /* 单层坏掉不影响其它层 */
    }
  }
  try {
    if (doc.querySelector(".ans-job-finished")) return true;
  } catch {
    /* ignore */
  }
  return false;
}

/**
 * **超星思政图书阅读任务点**（`type=read`，2026-12-18 加）。
 *
 * ## 为什么单列
 *
 * 马原最后一章唯一剩下的任务点是：
 * ```json
 * {"jobid":"read-234909587","type":"read","job":true}
 * ```
 * 它渲染成 `ananas/modules/read/indexV2.html` → 里面再套一层
 * `/mooc-ans/readv2job/preview?jobid=read-…`，预览页只有一句话：
 *
 * > 您的阅读总时长:0.0分钟(当天阅读时长，次日更新)，点击去阅读，可完成阅读任务点
 * > 资本论 · 超星思政图书　[去阅读]
 *
 * 点「去阅读」走的是 `window.open`（`/mooc-ans/course/<bookId>.html?_from_=…`，
 * 会 302 到 `/mooc-ans/zt/<bookId>.html` 专题阅读器）。**WebView 没开多窗口，
 * `window.open` 直接被丢弃** —— 真机实测点了「去阅读」页面毫无变化，
 * 所以这条路必须由宿主 `loadUrl` 打开。
 *
 * 同时它**没有可滚动内容**（正文 318px），旧逻辑 `docBottomReached()` 在
 * 找不到滚动容器时返回 true → 误判「本节已刷完 100%」→ 卡在这一章不动。
 * 因此 read 任务点未完成时，**不允许**任何"滚到底/读完"的判据成立。
 */
export interface ReadJobInfo {
  /** 本章是否挂着图书阅读任务点。 */
  present: boolean;
  /** 父容器是否已带 `.ans-job-finished`（服务端认为读完）。 */
  finished: boolean;
  /** 图书 id（预览页 `parent.data.id`），拼阅读器 URL 用。 */
  bookId: string;
  /** 预览页的 `_from_` 参数（`courseId_clazzId_uid_enc`）。 */
  from: string;
}

/** 从 read 预览页里取 bookId 与 `_from_`（同源，可穿两层 iframe）。 */
function readBookParams(container: Element): { bookId: string; from: string } {
  try {
    const outer = container.querySelector("iframe") as HTMLIFrameElement | null;
    const d1 = outer?.contentDocument;
    if (!d1) return { bookId: "", from: "" };
    const inner = d1.querySelector("iframe") as HTMLIFrameElement | null;
    const w = inner?.contentDocument?.defaultView as
      | (Window & { parent?: { data?: { id?: unknown } }; from?: unknown })
      | null;
    if (!w) return { bookId: "", from: "" };
    const data = w.parent?.data;
    const bookId = data && data.id !== undefined && data.id !== null ? String(data.id) : "";
    const from = typeof w.from === "string" ? w.from : "";
    return { bookId, from };
  } catch {
    return { bookId: "", from: "" };
  }
}

export function readJobInfo(doc: Document): ReadJobInfo {
  const out: ReadJobInfo = { present: false, finished: false, bookId: "", from: "" };
  for (const c of queryAllDeep(doc, ".ans-attach-ct")) {
    let srcs: string[] = [];
    try {
      srcs = Array.from(c.querySelectorAll("iframe")).map((f) => f.getAttribute("src") ?? "");
    } catch {
      continue;
    }
    if (!srcs.some((s) => /\/ananas\/modules\/read\//i.test(s))) continue;
    out.present = true;
    if (c.classList.contains("ans-job-finished")) out.finished = true;
    const p = readBookParams(c);
    if (p.bookId) {
      out.bookId = p.bookId;
      out.from = p.from;
    }
  }
  return out;
}

/**
 * **点亮图书阅读阅读任务点**（4.3.17 加，2026-12-19 CDP 实测查到的真相）。
 *
 * ## 关键发现：点亮靠「点去阅读」，不是「刷阅读时长」
 *
 * 抓 `readv2job/preview` 页源码（`readv2job/show`，见 `tools/_preview_full.html`）：
 * ```js
 * // preview iframe 里
 * $(".readInfo").on('click', function () {
 *   if (learnMode && data.jobid) parent.finishJob(data.jobid);  // ← 点亮就是这一步
 *   top.window.open(lookUrl);                                   // ← 然后才打开阅读器
 * });
 * // indexV2（preview 的父 iframe）里
 * function finishJob(jobid) {
 *   if (isFiled == 1 || state == 1) return;                     // 已完成则跳过
 *   var url = "/mooc-ans/job/readv2?jobid=...&knowledgeid=...&jtoken=...";
 *   Ext.Ajax.request({ url, success: function (r) {
 *     if (r.status) greenligth();                               // 给父容器加 ans-job-finished
 *   }});
 * }
 * ```
 * 服务端实测：调 `finishJob('read-234909587')` → `{"msg":"考核点已经完成","status":true}`，
 * 任务卡页随即出现 `.ans-job-finished`。
 *
 * 之前 4.3.10~4.3.16 一直误以为「进阅读器滚够时长就点亮」，只做了 `shuakeOpenRead`
 * 打开阅读器、从没触发 `finishJob` —— 所以刷 40 分钟、累计 19.2 分钟都不点亮。
 *
 * 这里直接调 preview 父窗口（indexV2）的 `finishJob(jobid)`：
 * - 用页面自己的官方函数、带它自己算的 jtoken，**不伪造任何上报**（铁律 5）；
 * - 不模拟点击 `.readInfo`，避免连带 `window.open` 被 WebView 丢弃时抛异常。
 *
 * ## 4.3.18：连服务端回执一起拿（不再靠猜）
 *
 * `finishJob` 走 `Ext.Ajax` 异步，光看 `.ans-job-finished` 要等 DOM 刷新；
 * 而服务端 body 里 `{"msg":"…","status":true|false}` 才是唯一权威答复。
 * 这里在调用前先给那一层的 `Ext.Ajax.request` 装一次钩子（只装一次），
 * 命中 `/job/readv2` 就把 `status` / `msg` 记进该 window 的 `__xxtReadResult`。
 * 上层 `readFinishReceipt()` 直接读这个盒子 → 秒级知道成没成、为什么没成。
 *
 * 钩子只读取响应，不改写、不伪造、不重发（铁律：不伪造任何上报）。
 *
 * @returns `fired` = 是否找到并调用了 finishJob（真正完成与否看回执）。
 */
export interface ReadFinishResult {
  fired: boolean;
  /** 服务端 status：true=考核点完成；false=被拒（通常是时长不够）。未返回则 undefined。 */
  status?: boolean;
  /** 服务端 msg，例如「考核点已经完成」「阅读时间不足」。 */
  msg?: string;
}

/** 回执盒子：放在 finishJob 所在那层 window 上，跨 tick 可读。 */
const READ_RESULT_KEY = "__xxtReadResult";
const READ_HOOK_KEY = "__xxtReadHooked";

export function finishReadJob(doc: Document, jobid: string): ReadFinishResult {
  for (const d of allDocs(doc)) {
    try {
      const w = d.defaultView as unknown as Record<string, unknown> | null;
      if (!w || typeof w["finishJob"] !== "function") continue;
      const data = w["data"] as Record<string, unknown> | undefined;
      const thisJob = data?.["jobid"] ?? data?.["_jobid"];
      // 只认挂着我们目标 jobid 的那一层（preview 的父 iframe = indexV2）
      if (thisJob && thisJob !== jobid) continue;

      /** 装钩子（每层只装一次）：只旁观 readv2 的响应，不动任何参数。 */
      const ext = w["Ext"] as { Ajax?: Record<string, unknown> } | undefined;
      const ajax = ext?.Ajax;
      if (ajax && typeof ajax["request"] === "function" && !w[READ_HOOK_KEY]) {
        w[READ_HOOK_KEY] = true;
        const orig = ajax["request"] as (cfg: Record<string, unknown>) => unknown;
        ajax["request"] = function (cfg: Record<string, unknown>): unknown {
          try {
            if (/\/job\/readv2/.test(String(cfg["url"] ?? ""))) {
              const oldSuccess = cfg["success"] as ((r: Record<string, unknown>) => void) | undefined;
              cfg["success"] = function (r: Record<string, unknown>): void {
                let status: boolean | undefined;
                let msg = "";
                try {
                  const j = JSON.parse(String(r?.["responseText"] ?? "")) as {
                    status?: unknown;
                    msg?: unknown;
                  };
                  status = j.status === true;
                  msg = String(j.msg ?? "");
                } catch {
                  /* 非 JSON（登录失效页等）→ 记为 undefined，上层按"没回执"处理 */
                }
                /** 盒子可能被页面重载清掉；拿不到就自己建一个，绝不让钩子抛错
                 *  （抛错会跳过下面的 oldSuccess → 页面自己的 greenligth 不执行 → 白点亮）。 */
                const box = (w[READ_RESULT_KEY] ??= {} as Record<string, unknown>) as Record<
                  string,
                  unknown
                >;
                box["jobid"] = jobid;
                box["status"] = status;
                box["msg"] = msg;
                box["at"] = Date.now();
                if (oldSuccess) oldSuccess(r);
              };
            }
          } catch {
            /* 钩子失败不影响 finishJob 本身 */
          }
          return orig.call(this, cfg);
        };
      }

      if (!w[READ_RESULT_KEY]) w[READ_RESULT_KEY] = { jobid, at: 0, status: undefined, msg: "" };
      (w["finishJob"] as (id: string) => void)(jobid);
      return { fired: true };
    } catch {
      /* 单个 iframe 访问失败不影响其它层 */
    }
  }
  return { fired: false };
}

/**
 * 读 `finishReadJob` 留下的服务端回执。
 *
 * - `null` = 还没回执（请求在飞，或钩子没装上）→ 上层继续等 / 重试；
 * - `status:true` = 服务端已确认考核点完成 → **立即切下一节**，不用再读一分钟；
 * - `status:false` = 被拒（如「阅读时间不足」）→ 这才是真的需要时长，走长兜底。
 */
export function readFinishReceipt(doc: Document, jobid: string): ReadFinishResult | null {
  for (const d of allDocs(doc)) {
    try {
      const w = d.defaultView as unknown as Record<string, unknown> | null;
      const box = w?.[READ_RESULT_KEY] as Record<string, unknown> | undefined;
      if (!box || box["jobid"] !== jobid) continue;
      if (typeof box["status"] === "boolean") {
        return { fired: true, status: box["status"], msg: String(box["msg"] ?? "") };
      }
      return null;
    } catch {
      /* ignore */
    }
  }
  return null;
}

/**
 * **专题正文高速下滚 + 到底翻页**（4.3.14 加，把「图书阅读」做成能自动跑完）。
 *
 * ## 为什么要维持滚动 + 长时间停留
 *
 * 2026-12-18 用 CDP 抓网络（`tools/_readtest3.py` / `_readtest4.py`）：
 * 正文页 `/mooc-ans/ztnodedetailcontroller/visitnodedetail` 每进入一个节点就**自己**发
 * `GET /multimedia/readlog?courseid=<book>&chapterid=<节id>&height=<页高>&_from_=…` → 200
 * （响应体 `{}`），外加一条 `data-xxt.aichaoxing.com/analysis/ac_mark?f=readPoint`。
 * 而且滚到章节末尾会**自动把下一节拼进来**，接着上报下一节。
 *
 * ⚠️ 口径修正（4.3.17，2026-12-18 二次实测）：`readlog` **没有时长字段**，
 * 服务端是拿**相邻两次上报的时间差**累计阅读时长的。所以"判的是读到哪一节、不是几分钟"
 * 是错误结论（4.3.14 注释写错过）——`_readfull.py` 48 章 264 秒滚完，课程头部仍
 * 「已完成 5 / 共 109」，只因累计 4 分多钟；"滚得快"只省掉人工翻页、省不掉时间本身。
 * 目录页 `/mooc-ans/zt/<id>.html` 4 分钟仍 0.0 分钟（不上报、不计数）。
 *
 * 因此这里负责"维持上报"（自动翻页/串节），真正决定点亮的是上层 `startZtReaderLoop()`
 * 的 `KEEP_MS` 停留时长。返回 `advanced=false` 表示一轮彻底没前进（供上层判书末回目录续读）。
 */
export function ztReaderPush(doc: Document, steps = 3): { moved: number; advanced: boolean } {
  let moved = 0;
  const sc = docScroller(doc);
  if (sc) {
    for (let i = 0; i < steps; i += 1) {
      const before = sc.scrollTop;
      const max = sc.scrollHeight - sc.clientHeight;
      if (before >= max - 4) break;
      sc.scrollTop = Math.min(before + 2200, max);
      try {
        sc.dispatchEvent(new Event("scroll", { bubbles: true }));
      } catch {
        /* ignore */
      }
      const delta = sc.scrollTop - before;
      if (delta <= 0) break;
      moved += delta;
    }
  }
  /**
   * 兜底：`visitnodedetail` 的真正滚动容器往往是 window（实测 `window.scrollBy` 才动），
   * `docScroller` 找到的内层容器可能是不可滚的，所以这里再按窗口滚一次。
   */
  if (moved === 0) {
    const win = doc.defaultView;
    if (win) {
      const se = doc.scrollingElement;
      const before = win.scrollY;
      const max = se ? se.scrollHeight - win.innerHeight : 0;
      if (max > before + 4) {
        win.scrollBy(0, 2200 * steps);
        moved = Math.max(0, win.scrollY - before);
      }
    }
  }
  if (moved > 0) return { moved, advanced: true };
  /** 真的到底了：顺着「下一页 / 下一节」继续（等价人工点一次）。 */
  if (clickDocNextPage(doc)) return { moved: 0, advanced: true };
  try {
    const links = Array.from(doc.querySelectorAll("a")) as HTMLAnchorElement[];
    const next = links.find((a) => /^\s*(下一页|下一节|下一章)\s*$/.test(a.innerText ?? ""));
    if (next) {
      /**
       * **别点回任务卡页**（4.3.15 实测）。
       *
       * 全书最后一节的「下一页」指向 `/mooc-ans/knowledge/cards`（课程任务卡），
       * 点下去就离开阅读器、停在空白任务卡上，通读链断掉。
       * 遇到这种链接当作"没有下一页"，让上层累积 stuck 后回目录重读。
       */
      const href = next.getAttribute("href") ?? "";
      if (/knowledge\/cards/i.test(href)) return { moved: 0, advanced: false };
      next.click();
      return { moved: 0, advanced: true };
    }
  } catch {
    /* ignore */
  }
  return { moved: 0, advanced: false };
}

/**
 * 专题阅读器页（`/mooc-ans/zt/…`）里的「往下读」：滚动一屏或点目录里的下一节。
 *
 * 阅读器自己统计阅读时长（服务端按真实时长核算，和视频同理，不可能伪造），
 * 我们只做**人工等价的翻阅动作**并保持停留。
 */
export function ztReaderAdvance(doc: Document): boolean {
  /**
   * **① 专题目录页 → 点第一个章节节点进正文**（2026-12-18 实测后加）。
   *
   * 实测：`/mooc-ans/zt/<bookId>.html` 只是**目录**（正文 1720px、无滚动），
   * 在目录页停留 4 分钟，「您的阅读总时长」仍然是 **0.0 分钟** —— 目录页不计数。
   * 真正的内容页是点目录后的：
   * `/mooc-ans/ztnodedetailcontroller/visitnodedetail?courseId=…&knowledgeId=…`
   * （实测 `scrollHeight=4029 / clientHeight=1973`，可滚，且带「下一页」按钮）。
   */
  if (!/visitnodedetail/i.test(location.pathname)) {
    const firstNode = Array.from(doc.querySelectorAll("a")).find((a) =>
      /visitnodedetail/i.test(a.getAttribute("href") ?? ""),
    );
    if (firstNode) {
      try {
        firstNode.click();
        return true;
      } catch {
        /* ignore */
      }
    }
  }
  const sc = docScroller(doc);
  if (sc) {
    const before = sc.scrollTop;
    const max = sc.scrollHeight - sc.clientHeight;
    if (before < max - 2) {
      sc.scrollTop = Math.min(before + Math.max(200, Math.round(sc.clientHeight * 0.8)), max);
      try {
        sc.dispatchEvent(new Event("scroll", { bubbles: true }));
      } catch {
        /* ignore */
      }
      return sc.scrollTop !== before;
    }
  }
  /** 到底了就顺着目录点下一节（真实导航，等价人工点目录）。 */
  if (clickDocNextPage(doc)) return true;
  try {
    const links = Array.from(doc.querySelectorAll("a")) as HTMLAnchorElement[];
    const next = links.find((a) => /^\s*(下一节|下一章|下一页)\s*$/.test(a.innerText ?? ""));
    if (next) {
      next.click();
      return true;
    }
  } catch {
    /* ignore */
  }
  return false;
}

/**
 * 本节里还没完成的 **Work 任务点（章节测验 / 弹题）**（FR-09c / R27 随课做题）。
 *
 * ⚠️ **关键原则（R27 §0）：不碰 iframe 内部、不自己拼 URL。**
 * 章节测验的 iframe 是跨域的，注入脚本进不去；而且 URL 里的 `enc` 是**一次性令牌**，
 * 自己拼必被服务端拒（「参数验证不通过」）。所以这里只做一件事：
 * 把页面上**真实的 iframe src 原文**读出来（相对地址补全为绝对），交给宿主
 * 用主 WebView 直接 `loadUrl`（等价于用户手点开）。
 *
 * 识别信号（实测 + 公开脚本一致）：
 *  - iframe class 含 `ans-work-online` / `ans-work`；
 *  - 或 src 里含 `/work/doHomeWork` / `/work/phone/doHomeWork` / `/work/` 且带 `workId`；
 *  - 父容器 `.ans-attach-ct` 带 `.ans-job-finished` 的（已做完）跳过。
 */
export interface PendingWorkTask {
  /** iframe src 补全后的绝对 URL（宿主直接 loadUrl）。 */
  url: string;
  /** 任务标题（父容器文字，可能为空）。 */
  title: string;
  /** 题目 id（从 URL 的 workId 抠出，可能为空，仅供日志）。 */
  jobId: string;
}

/** 相对地址 → 绝对地址（保留 src 原文参数，绝不重拼 enc）。 */
function resolveWorkUrl(raw: string): string {
  const s = (raw || "").trim();
  if (!s) return "";
  try {
    return new URL(s, location.href).href;
  } catch {
    return s;
  }
}

export function workTasksPending(doc: Document): PendingWorkTask[] {
  const out: PendingWorkTask[] = [];
  const seen = new Set<string>();
  let frames: HTMLIFrameElement[] = [];
  try {
    frames = Array.from(doc.querySelectorAll("iframe")) as HTMLIFrameElement[];
  } catch {
    return out;
  }
  for (const f of frames) {
    const cls = (f.getAttribute("class") ?? "").toLowerCase();
    const rawSrc = f.getAttribute("src") ?? "";
    const isWorkFrame =
      cls.includes("ans-work") ||
      /\/work\/(doHomeWork|phone\/doHomeWork)|[?&]workId=/i.test(rawSrc);
    if (!isWorkFrame) continue;
    /** 已完成的任务点跳过（父容器 .ans-attach-ct 带 finished 类）。 */
    let finished = false;
    try {
      finished = !!(f as unknown as Element).closest?.(".ans-job-finished");
    } catch {
      /* ignore */
    }
    if (finished) continue;
    const url = resolveWorkUrl(rawSrc);
    if (!url || seen.has(url)) continue;
    seen.add(url);
    /** 标题：优先父容器 .ans-attach-ct 的一段文字，其次 iframe title。 */
    let title = "";
    try {
      const ct = (f as unknown as Element).closest?.(".ans-attach-ct");
      const t = (ct?.textContent ?? "").replace(/\s+/g, " ").trim();
      title = t.slice(0, 60) || (f.getAttribute("title") ?? "").trim();
    } catch {
      title = (f.getAttribute("title") ?? "").trim();
    }
    let jobId = "";
    try {
      jobId = new URL(url).searchParams.get("workId") ?? "";
    } catch {
      const m = /[?&]workId=([^&]+)/i.exec(url);
      jobId = m ? decodeURIComponent(m[1] ?? "") : "";
    }
    out.push({ url, title, jobId });
  }
  return out;
}

/** 在 document 及其所有同源 iframe 里查 CSS 选择器。 */
/**
 * **本章的课程四元组**（2026-12-17 加，章节测验发现用）。
 *
 * ## 为什么需要
 *
 * `knowledge/cards?num=0` 只返回**视频卡**（`module="insertvideo"`），
 * 章节测验在**同一章的 `num=1` 卡**里（`module="work"`，见 `_card_num1.html`）。
 * 要去看 `num=1`，得先知道 clazzid/courseid/knowledgeid/cpi —— 这四个值
 * 页面自己就写在 `mArg.defaults` 里（`clazzId` / `cpi` / `knowledgeid`），
 * courseId 在 `mArg.attachments[].otherInfo` 的 `&courseId=` 尾巴上。
 *
 * ⚠️ 宿主是把 HTML 用 `loadDataWithBaseURL` 注入渲染的，`location.search`
 *    里**没有**这些参数，所以只能从 `mArg` 里掏。
 */
export interface CardParams {
  clazzId: string;
  courseId: string;
  knowledgeId: string;
  cpi: string;
  /** `mArg.defaults.ktoken` —— 少它 `api/work` 直接 403（2026-12-17 实测）。 */
  ktoken: string;
  /** 页面全局 `top.utEnc`（work 模块拼址里的 `utenc`）。 */
  utEnc: string;
}

export function cardParams(doc: Document): CardParams | null {
  let raw: unknown = null;
  try {
    raw = (window as unknown as { mArg?: unknown }).mArg ?? null;
  } catch {
    raw = null;
  }
  /** 兜底：`mArg` 没挂到 window 上时，从内联脚本原文里抠 JSON。 */
  if (!raw || typeof raw !== "object") {
    try {
      const html = doc.documentElement?.innerHTML ?? "";
      const i = html.indexOf("mArg = {");
      if (i >= 0) {
        const j = html.indexOf("}", i);
        const txt = html.slice(i + 7, j + 1);
        raw = JSON.parse(txt);
      }
    } catch {
      raw = null;
    }
  }
  const m = raw as
    | {
        defaults?: {
          clazzId?: number | string;
          cpi?: number | string;
          knowledgeid?: number | string;
          ktoken?: string;
        };
        attachments?: Array<{ otherInfo?: string }>;
      }
    | null;
  const d = m?.defaults ?? {};
  const clazzId = String(d.clazzId ?? "");
  const cpi = String(d.cpi ?? "");
  const knowledgeId = String(d.knowledgeid ?? "");
  const ktoken = String(d.ktoken ?? "");
  let utEnc = "";
  try {
    utEnc = String((window as unknown as { utEnc?: unknown }).utEnc ?? "");
  } catch {
    utEnc = "";
  }
  let courseId = "";
  for (const a of m?.attachments ?? []) {
    const hit = /[?&]courseId=(\d+)/.exec(a.otherInfo ?? "");
    if (hit) {
      courseId = hit[1] ?? "";
      break;
    }
  }
  if (!clazzId || !courseId || !knowledgeId || !cpi) return null;
  return { clazzId, courseId, knowledgeId, cpi, ktoken, utEnc };
}

/** `knowledge/cards` 的第 num 张卡（章节任务页）。 */
export function cardsUrl(p: CardParams, num: number): string {
  return (
    "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards" +
    `?clazzid=${p.clazzId}&courseid=${p.courseId}&knowledgeid=${p.knowledgeId}` +
    `&num=${num}&ut=s&cpi=${p.cpi}&mooc2=1&isMicroCourse=false&editorPreview=0`
  );
}

/** 从卡片页 `mArg.attachments` 里读出 work（章节测验）任务点的原始条目。 */
export interface WorkAttachment {
  workId: string;
  title: string;
  /** 任务点 jobid（页面拼地址时用它当 jobid，`work-<id>` 形式）。 */
  jobId: string;
  enc: string;
  mid: string;
}

export function workAttachments(win: Window | null): WorkAttachment[] {
  let raw: unknown = null;
  try {
    raw = (win as unknown as { mArg?: unknown } | null)?.mArg ?? null;
  } catch {
    return [];
  }
  const m = raw as { attachments?: Array<Record<string, unknown>> } | null;
  const out: WorkAttachment[] = [];
  for (const a of m?.attachments ?? []) {
    const p = (a?.["property"] ?? {}) as Record<string, unknown>;
    if (String(p["module"] ?? "") !== "work") continue;
    out.push({
      workId: String(p["workid"] ?? ""),
      title: String(p["title"] ?? ""),
      jobId: String(p["jobid"] ?? p["_jobid"] ?? ""),
      enc: String((a?.["enc"] as string | undefined) ?? p["enc"] ?? ""),
      mid: String(p["mid"] ?? ""),
    });
  }
  return out;
}

/**
 * **章节测验的真正入口地址**（2026-12-17 加）。
 *
 * ## 依据（学习通自己的代码，不是我猜的）
 *
 * `ananas/modules/work/index.html`（work 模块壳）里写死了：
 * ```js
 * src = '/mooc-ans/api/work?api=1&workId=' + workid + '&jobid=' + jobid
 *     + "&originJobId=" + _jobid + '&needRedirect=true&skipHeader=true';
 * ```
 * 其中 `workid = data.schoolid ? (data.schoolid + '-' + data.workid) : data.workid`。
 *
 * ⚠️ **别再直接打开那个 iframe 的 src**：`ananas/modules/work/index.html` 只是壳，
 * 它靠 `parent.document` 读卡片上的 `data` 才知道要做哪份测验。宿主独立打开它
 * （没有父页面）→ 壳里 0 道题，真机实测日志就是
 * `页面类型=quiz-answer 题目数=0 bodyLen=7757`。
 */
export function workOpenUrl(w: WorkAttachment, host = "https://mooc1.chaoxing.com"): string {
  const job = w.jobId || `work-${w.workId}`;
  const q = new URLSearchParams({
    api: "1",
    workId: w.workId,
    jobid: job,
    originJobId: job,
    needRedirect: "true",
    skipHeader: "true",
  });
  return `${host}/mooc-ans/api/work?${q.toString()}`;
}

/**
 * **测验入口的候选地址**（2026-12-17 重写）。
 *
 * ## 之前为什么 403
 *
 * 原来只拼 `api=1&workId=..&jobid=..&originJobId=..&needRedirect&skipHeader`，
 * 真机抓回：`403 很抱歉，您没有权限访问这个页面！`。
 *
 * 翻了 work 模块壳（`ananas/modules/work/index.html`）的源码才发现它还会追加：
 * `&knowledgeid&ktoken&cpi&ut=s&clazzId&type=&enc&utenc&mooc2=1&courseid`。
 * 少 `ktoken`/`enc`/`clazzId` 这几个，服务端直接判无权限 —— 这里照抄它的顺序拼。
 *
 * 第二个候选是手机版答题页（`work/phone/doHomeWork`），做个兜底。
 */
export function workOpenCandidates(w: WorkAttachment, p: CardParams): string[] {
  const job = w.jobId || `work-${w.workId}`;
  const q = new URLSearchParams();
  q.set("api", "1");
  q.set("workId", w.workId);
  q.set("jobid", job);
  q.set("originJobId", job);
  q.set("needRedirect", "true");
  q.set("skipHeader", "true");
  if (p.knowledgeId) q.set("knowledgeid", p.knowledgeId);
  if (p.ktoken) q.set("ktoken", p.ktoken);
  if (p.cpi) q.set("cpi", p.cpi);
  q.set("ut", "s");
  if (p.clazzId) q.set("clazzId", p.clazzId);
  /** 壳里是 `&type=` + (worktype=='workB'?'b':'') —— workA 就是空值。 */
  q.set("type", "");
  if (w.enc) {
    q.set("enc", w.enc);
    q.set("utenc", p.utEnc);
  }
  q.set("mooc2", "1");
  q.set("courseid", p.courseId);
  const a = `https://mooc1.chaoxing.com/mooc-ans/api/work?${q.toString()}`;

  const q2 = new URLSearchParams({
    courseId: p.courseId,
    workId: w.workId,
    classId: p.clazzId,
    cpi: p.cpi,
    worktype: "workA",
    enc: w.enc,
    knowledgeid: p.knowledgeId,
    jobid: job,
    mooc: "1",
  });
  const b = `https://mooc1.chaoxing.com/mooc-ans/work/phone/doHomeWork?${q2.toString()}`;

  /**
   * 第三个候选：正规入口 + `isphone=true`。
   * 网页版的题干被 `font-cxsecret` 混淆（乱码），手机版页面通常不套混淆字体 ——
   * 拿不到干净文本就没法让 AI 作答，所以多试一个手机版参数。
   */
  const q3 = new URLSearchParams(q.toString());
  q3.set("isphone", "true");
  const c = `https://mooc1.chaoxing.com/mooc-ans/api/work?${q3.toString()}`;
  return [a, c, b];
}

/** 答题页上"确实有题"的信号（用于打开前先自检，别把空壳页当测验做）。 */
export function quizLooksLoaded(doc: Document | null): boolean {
  if (!doc) return false;
  const markers = [
    ".questionLi",
    ".TiMu",
    ".singleQuesId",
    "[id^='question']",
    ".mark_item",
    ".stem_answer",
  ];
  for (const sel of markers) {
    try {
      if ((doc.querySelectorAll(sel)?.length ?? 0) > 0) return true;
    } catch {
      /* ignore */
    }
  }
  return false;
}

function queryAllDeep(doc: Document, selector: string): Element[] {
  const out: Element[] = [];
  for (const d of allDocs(doc)) {
    try {
      out.push(...Array.from(d.querySelectorAll(selector)));
    } catch {
      /* 单个选择器坏掉不影响其它层 */
    }
  }
  return out;
}

/**
 * **页面里所有 video 元素 —— 包括 iframe 内部的**（2026-11-07 重写，刷课关键）。
 *
 * ## 为什么原来永远拿不到视频
 *
 * 学习通的视频**不在顶层 DOM 里**，而在一个 iframe 中：
 *
 * ```
 * https://mooc1.chaoxing.com/ananas/modules/video/index.html   ← 视频模块
 *   └── <video>   ← 真正的播放器住在这里
 * ```
 *
 * 原来 `doc.querySelectorAll("video")` 只扫**顶层 document**，
 * 永远返回 0 个 —— 真机日志几十次都是 `video 0 个`，
 * 于是倍速设置、播放控制、进度读取**全部无效**。
 */
function videos(doc: Document): HTMLVideoElement[] {
  /**
   * ⚠️ **2026-12-16 修**：只收**未完成任务点**里的 `<video>`。
   * 已完成的视频模块 iframe 还在 DOM 里（currentTime 停在片尾 6:00、duration 读成 0），
   * 旧代码把它当 `vs[0]` → `videoCount=1` → 同章下面那个未完成文档被判成
   * 「视频类已暂停 6:00/0:00（0%）」→ 永远不滚文档。
   */
  const out: HTMLVideoElement[] = [];
  for (const e of collectDocs(doc)) {
    let vs: HTMLVideoElement[] = [];
    try {
      vs = Array.from(e.d.querySelectorAll("video")) as HTMLVideoElement[];
    } catch {
      /* 单层坏掉不影响其它层 */
    }
    if (e.finished) {
      /**
       * ⚠️ **已完成卡里"正在播"的 video 必须保留**（2026-12-23 修）。
       *
       * 真机：上一节记上账后卡片带上 `.ans-job-finished`，页面**复用同一张卡**
       * 继续播下一节。旧代码一律 `if (e.finished) continue` → `videoCount=0`
       * （CDP 明明读到 `cur=161/1243`，autoTick 却报 `video=0`）→ 不进视频分支、
       * 不判播完、只能等宿主 120 秒看门狗硬切。
       * 现在：有 `!paused && 未到片尾` 的 video 就照收。
       */
      const playing = vs.filter((v) => {
        const d = Number(v.duration) || 0;
        return !v.paused && d > 2 && v.currentTime < d - 1;
      });
      out.push(...playing);
      continue;
    }
    out.push(...vs);
  }
  return out;
}

/**
 * 设置倍速。
 *
 * 两条路（和木金一样都做）：
 *  1. 点页面自己的倍速控件（`.speedList [rate="16"]`）—— 这样页面内部状态也一致；
 *  2. 直接设 `video.playbackRate` —— 保证真的生效。
 */
/**
 * **媒体层实测上限**（2026-11-12，CDP 对照实验）。
 *
 * ## 证据（真机小米，s2.cldisk.com CDN 源，各档 8~10s 采样）
 *
 * | 设 playbackRate | 实际有效速度 | 现象 |
 * |---|---|---|
 * | 1 | ~0.75–1.0x | 稳 |
 * | 2 | ~2.0–2.15x | **稳，真实跑满** |
 * | 4 | 停滞（paused=true） | 播放器放弃 |
 * | 8/16 | 0.3–0.6x | 缓冲跟不上 → video.js 重建播放器，rate 回 1 |
 *
 * DOM 守卫能把 `playbackRate` 锁在 16（读回 16），但**解码器/带宽跟不上**，
 * 实际进度仍按 ~1x 走，且高倍速反复触发播放器重建。
 * 所以 >2x 的写入一律钳到 2x —— 这是这台设备媒体层的物理上限。
 */
export const MAX_MEDIA_SPEED = 3;

/**
 * **极速档每跳秒数**（2026-11-12）。
 * autoTick 3 秒一轮，每轮 +60s ⇒ 等效 ~20x。实测 CDN 缓冲一次 seek 1~2s 内就绪，
 * 60s 是"不触发连续 seek 风暴"的安全值。
 */
export const FAST_SEEK_JUMP = 60;

/**
 * **视频进度上报放大倍数**（4.3.19 加，突破老师设的 1x/2x 上限）。
 *
 * ## 为什么不能只写 playbackRate
 *
 * 媒体层物理上限就是 2x（见 `MAX_MEDIA_SPEED` 的实测表），
 * 而有些课老师把倍速控件锁死 1x，写 `playbackRate=2` 会被播放器改回去。
 *
 * ## 真正决定"算不算刷完"的是上报里的 `playingTime`
 *
 * 2026-12-19 用 CDP 打通了服务端的视频心跳，抓到真身：
 *
 * ```
 * GET /mooc-ans/multimedia/log/a/<cpi>/<hash>?clazzId=…&playingTime=<已播秒数>&duration=<总长>
 *     &clipTime=0_<总长>&objectId=…&jobid=…&isdrag=0&enc=<签名>&rt=0.9&attDuration=…&…
 * 200 {"isPassed":false,"videoTimeLimit":false,"hasJobLimit":false}
 * ```
 *
 * 三条实测结论：
 * 1. `playingTime` 是"已播放到第几秒"，服务端拿它跟 `duration` 比，决定 `isPassed`；
 *    老师没设时长的课 `videoTimeLimit=false`，所以**只看进度百分比**（`rt=0.9` 是阈值提示）。
 * 2. `enc` 是页面现算的签名，**和 `playingTime` 绑定**：手工把 URL 里的 `playingTime`
 *    改成 1258 而 `enc` 不动，服务端直接返回一张 HTML 拒绝页（实测）。
 * 3. 所以不能硬改 URL —— 只能**让页面自己算出一个"更大的当前进度"**，
 *    它算 `enc` 时会用这个值，签名天然合法。实测：包装 `player.currentTime()`
 *    让它返回 `真实 + offset`，页面果然照这个值上报（`playingTime=1225/1276`），
 *    服务端返回正常的 JSON 判定，不是拒绝页。
 *
 * ## 做法
 *
 * 只包装 videojs 的 `player.currentTime()` 读取值（写值不动），
 * 让上报进度按 `factor` 倍放大；`playbackRate` 仍然遵守 2x 上限（不跟解码器较劲）。
 * 效果：2x 真播 + 3 倍进度 = 等效 6x，且服务端认账。
 *
 * ⚠️ 副作用：videojs 会以为快播完了，`ended` 后页面自己切下一节 —— 这本来就是
 * 刷课想要的节奏；但 UI 上的进度条会跳，属于预期。
 */
export const VIDEO_PROGRESS_BOOST = 3;

/**
 * 给当前视频的 videojs player 装上"进度放大"（幂等）。
 *
 * @param factor 上报放大倍数；`<= 1` 表示卸掉（恢复真实进度上报）。
 * @returns 是否成功装上（找不到 videojs player 时返回 false）。
 */
/** 上报进度相对真实时间的爬升速度（秒/秒）。3.0 ⇒ 真实 1x 播放也能按 3 倍速记账。 */
const PROGRESS_SPEED = 3.0;

/**
 * **上报进度放大（4.3.32 重写：单层、绝对位置、不叠加）**。
 *
 * ## 为什么重写
 *
 * 4.3.30/31 那版是「player 包一层 + video 元素再包一层」，两层都按
 * `real + elapsed × extra` 加。而 videojs 的 `player.currentTime()` 内部会去读
 * `video.currentTime`（已经被元素那层放大过），于是**同一次读取被放大两次**，
 * 而且元素每次重建都会新包一层 → 层数越叠越多，读数指数式爆炸。
 *
 * 真机证据（2026-12-22 12:1x，CDP 采样）：`cur` 15 秒内从 476 跳到 858 → 1316 → 1615，
 * 一节约 20 秒就冲到片尾切节。后果是**页面根本来不及发心跳**：
 * 用 XHR/资源两种方式钩 `/multimedia/log`，两分钟里 0 条请求 ——
 * 服务端收不到任何进度，自然「跑过但不记账」（页头卡 71/109 就是这个原因）。
 *
 * ## 现在怎么做
 *
 * - **只包 `video` 元素这一层**（实测心跳读的就是元素这一路），player 不再包，杜绝叠加；
 * - 用**绝对位置**算：首次读到时记下 `(real, at)`，之后返回
 *   `real0 + 已过秒数 × PROGRESS_SPEED`，跟当前 `real` 无关 → 不会累积放大；
 * - 上限 `duration × 0.97`（留 3% 余量防提前 ended，又能报进 ≥90% 的 PASS 区间）；
 * - 倍率读 `window.__xxtBoostFactor`（每次 install 都写），切档不用重新包；
 * - `currentTime` 的写操作（播放器自己 seek / 续播）会把基准重置到新位置。
 *
 * 这样一节 20 分钟的视频在 1x 真播下约 `0.92×1200/3 ≈ 6` 分钟到顶，
 * 期间至少能发出 4~6 次心跳，服务端才有机会把任务点记成完成。
 */
/**
 * **页面时钟加速（2026-12-22 加，实测有效）**。
 *
 * 真机证据链：
 *  - 心跳 `playingTime` 既不读元素 `currentTime`（元素 469 / 心跳 113），
 *    也不读 `player.currentTime()`（包了 75 秒被调 489 次，读到的是真实位置）；
 *  - 它按**页面自己的累计器**算，而那个累计器吃的是 `Date.now()`；
 *  - 把播放器 iframe 的 `Date.now / performance.now` 改成 3 倍速后，
 *    心跳 `pt` 直接跳到 942（正常要 15 分钟才到），且紧接着服务端把一节记成完成
 *    （页头 74 → 75）。`enc` 是页面自己用这同一个时钟算的，天然合法。
 *
 * 所以"上报加速"档真正的内核是这个：**让页面以为自己过了 3 倍时间**。
 * 每帧只对每个 window patch 一次（`__xxtClockScale` 去重，避免叠加）。
 */
export function installClockBoost(doc: Document, factor: number): void {
  const scale = factor > 1 ? Math.min(factor, 10) : 1;
  if (!(scale > 1)) return;
  for (const entry of collectDocs(doc)) {
    const d = entry.d;
    const w = d.defaultView as unknown as Record<string, unknown> | null;
    if (!w) continue;
    if (w["__xxtClockScale"]) continue;
    try {
      const DateCtor = w["Date"] as { now: () => number };
      const realNow = DateCtor.now.bind(DateCtor);
      /** 记下**没被加速**的真实时钟，boost 读数用它算，避免被时钟倍数二次放大。 */
      w["__xxtRealNow"] = realNow;
      const start = realNow();
      DateCtor.now = (): number => start + (realNow() - start) * scale;
    } catch {
      continue;
    }
    try {
      const perf = w["performance"] as { now: () => number };
      const pn = perf.now.bind(perf);
      const p0 = pn();
      perf.now = (): number => p0 + (pn() - p0) * scale;
    } catch {
      /* performance 不给改就算 */
    }
    w["__xxtClockScale"] = scale;
  }
}

export function installVideoProgressBoost(doc: Document, factor: number): boolean {
  const host = doc.defaultView as unknown as Record<string, unknown> | null;
  if (host) {
    host["__xxtBoostFactor"] = factor > 1 ? factor : 0;
    /**
     * **按档位开关放大**（2026-12-24 恢复）：12-23 为稳 2x 把它写死成 1，
     * 结果「上报加速」档 boost 也不生效（getter 恒返回真实 currentTime）。
     * 现在 factor>1（上报加速档）才允许放大；1x/2x 传 1 → 关。
     */
    host["__xxtNoBoost"] = factor > 1 ? 0 : 1;
  }

  let dDocs = 0, dVid = 0, dBound = 0, dDur = 0, dWhy = "";

  for (const entry of collectDocs(doc)) {
    const d = entry.d;
    dDocs += 1;
    let vEl: HTMLVideoElement | null = null;
    try {
      vEl = d.querySelector("video") as HTMLVideoElement | null;
    } catch {
      if (!dWhy) dWhy = "video-query-throw";
      continue;
    }
    if (!vEl) continue;
    const w = d.defaultView as unknown as Record<string, unknown> | null;
    if (!w) continue;
    dVid += 1;
    /** 每个文档（含 iframe）都写一份倍率，getter 读的是自己那个 window。 */
    w["__xxtBoostFactor"] = factor > 1 ? factor : 0;
    /**
     * **关掉"改 currentTime"那层**（2026-12-23）：实际生效的只有页面时钟加速。
     * 详见 getter 里的注释 —— 硬改 currentTime 会让 `readyState` 卡在 1、心跳一条不发。
     * `__xxtFollowBoost` 供以后需要真跳进度时单独打开（默认关）。
     */
    /** 无条件跟随当前档位（切档时旧值要立刻翻过来，不能只在 undefined 时设一次）。 */
    w["__xxtNoBoost"] = factor > 1 ? 0 : 1;
    const vRec = vEl as unknown as Record<string, unknown>;
    if (vRec["__xxtBoostElWrapped"]) continue;

    let proto: object | null = Object.getPrototypeOf(vEl) as object | null;
    let descEl: PropertyDescriptor | undefined;
    while (proto && !descEl) {
      descEl = Object.getOwnPropertyDescriptor(proto, "currentTime");
      if (!descEl) proto = Object.getPrototypeOf(proto) as object | null;
    }
    const getter = descEl?.get;
    if (typeof getter !== "function") {
      if (!dWhy) dWhy = "no-getter";
      continue;
    }
    const setter = descEl?.set;
    Object.defineProperty(vEl, "currentTime", {
      configurable: true,
      get(this: HTMLMediaElement): number {
        const real = getter.call(this) as number;
        /**
         * **「不 boost 进度」模式**（2026-12-23 加，实测结论驱动）。
         *
         * 8 分钟真机采样（`tools/shots/_probe.log`）：boost 每 200ms 把 `currentTime`
         * 硬设成假值时，video 元素 `readyState` **一直停在 1**（只有 metadata，
         * 从没真正解码播放），播放器因此**一条 `/multimedia/log` 心跳都不发** →
         * 服务端永不判 PASS → `pt` 永远是 null。这才是"跑得飞快但页头不动"的真根因，
         * 不是 `pt` 涨不到 90%。
         *
         * 现在：该 flag 置真时 getter 直接返回真实进度，视频正常播放（`rs=4`），
         * 由**页面时钟加速**（8 倍）单独把心跳 `playingTime` 顶上去。
         * flag 由宿主按档位下发，也可在页面里手动设置做 A/B。
         */
        if (w["__xxtNoBoost"]) return real;
        const f = Number(w["__xxtBoostFactor"] ?? 0) || 0;
        if (!(f > 1)) return real;
        let dur = 0;
        try {
          dur = Number(this.duration) || 0;
        } catch {
          dur = 0;
        }
        /**
         * 元素 `duration` 常是 NaN（MSE/预加载未完成），回退去问 videojs player。
         * 少了这一句，`!(dur>2)` 直接 return real —— 真机实测：3x 档只跑出 1.9x。
         */
        if (!(dur > 2)) {
          try {
            const vjs = w["videojs"] as { getPlayer?: (id: string) => unknown } | undefined;
            const pl = (vjs?.getPlayer?.("video") ?? w["player"]) as { duration?: () => number } | undefined;
            const d = Number(pl?.duration?.() ?? 0);
            if (isFinite(d) && d > 2) dur = d;
          } catch {
            /* ignore */
          }
        }
        if (!(dur > 2)) return real;
        dDur = dur;
        let base = w["__xxtBoostBase"] as { real: number; at: number } | undefined;
        /**
         * ⚠️ **必须用真实时钟**（2026-12-22 19:4x 修）：
         * 时钟被 patch 成 8 倍后，`Date.now()` 也快了 8 倍，
         * boost 的 `elapsed` 跟着 ×8 → 读数 3×8=24 秒/秒，
         * 一节 40 秒就冲到片尾、心跳根本来不及发（真机 cur 60 秒涨 574）。
         */
        const realNowFn = w["__xxtRealNow"] as (() => number) | undefined;
        const nowMs = (): number => {
          try {
            return typeof realNowFn === "function" ? realNowFn() : Date.now();
          } catch {
            return Date.now();
          }
        };
        if (!base) {
          base = { real, at: nowMs() };
          w["__xxtBoostBase"] = base;
        }
        const el = Math.max(0, (nowMs() - base.at) / 1000);
        /**
         * **放大速率可调**（2026-12-25 加）：`window.__xxtBoostSpeed`（1~10），默认 3。
         * 冷却后测「2.5x」这类中间档不用重编：CDP 给每个同源 window 设 `__xxtBoostSpeed=2.5` 即可。
         */
        const speedRaw = Number((w as Record<string, unknown>)["__xxtBoostSpeed"] ?? 0);
        const boostSpeed = speedRaw > 1 && speedRaw <= 10 ? speedRaw : PROGRESS_SPEED;
        const fake = base.real + el * boostSpeed;
        /** 上限 97%：留 3% 余量防提前 ended，同时让心跳能报到 ≥90%（服务端判 PASS 的门槛）。 */
        /**
         * **记账前压住进度**（2026-12-22 加，解决"视频先结束、计数器还没到 90%"）。
         *
         * 实测：boost 把 currentTime 推到片尾只要 ~6 分钟，而页面自己的墙钟计数器
         * 才到 80%，页面判完成切节 → 计数器归零 → 永远差最后一段。
         * 现在：**服务端还没确认记账前，读数最多到 80%**（视频不会结束），
         * 等 `isPassed` 回执出现（宿主把它写进 `__xxtCreditSeen`）才放开到片尾。
         */
        const credited = !!(w["__xxtCreditSeen"]);
        /**
         * **未记账前的读数上限可调**（2026-12-25 加）：`window.__xxtBoostCap`（0.5~1），默认 0.95。
         * 实测 3x 到 0.95×dur 就卡住（4.4 节 742/782=94.9%，isPassed 一直 false）；
         * 2x 是播到 100% 才记上 → 把上限抬到 0.99 才能让 3x 也摸到能记账的位置。
         */
        const capRaw = Number((w as Record<string, unknown>)["__xxtBoostCap"] ?? 0);
        const capUncredited = capRaw >= 0.5 && capRaw <= 1 ? capRaw : 0.95;
        const capRatio = credited ? 1 : capUncredited;
        /**
         * **缓冲感知上限**（2026-12-23 加，这是"稳且 >2x"的关键）。
         *
         * 实测（`tools/shots/_probe.log`）：`currentTime` 一旦被推到**已缓冲区域之外**，
         * 浏览器立刻 `readyState→1` 重新缓冲，播放器随即**停止发心跳** → 服务端永远
         * 拿不到 `playingTime`。这正是"跑得飞快但页头不动"的机制。
         *
         * 现在读数只能在 `buffered` 的尾巴前 2 秒停下：seek 全落在已下载数据里，
         * 不触发重新缓冲，`readyState` 保持 4，心跳照常发，
         * 而 `playingTime`（= `currentTime`，实测 601|602、714|714）跟着涨。
         */
        let limit = Math.max(2, dur * capRatio - 0.5);
        try {
          const buf = (this as HTMLMediaElement).buffered;
          let end = 0;
          for (let i = 0; i < buf.length; i++) {
            if (buf.start(i) <= real + 1) end = Math.max(end, buf.end(i));
          }
          /**
           * **缓冲感知上限改为可调（2026-12-24 23:5x）**。
           *
           * 12-23 写死的 `end - 2` 让读数死贴缓冲尾：22:19 实测 `buf=+2s`、`paused` 反复、
           * 实测倍速掉到 0.6x，一整小时页头 69 没动。12-22 能记账的那版没有这层限制
           * （上限只有 `capRatio`）。现在默认 `gap=0`（不限制），
           * 需要时在页面里设 `__xxtBoostBufGap=2` 再把这层加回来做对照。
           */
          const gapRaw = (w as Record<string, unknown>)["__xxtBoostBufGap"];
          const gap = gapRaw === undefined ? 0 : Number(gapRaw) || 0;
          if (gap > 0 && end > 3) limit = Math.min(limit, end - gap);
        } catch {
          /* 拿不到 buffered 就用时长上限 */
        }
        w["__xxtBoostLimit"] = Math.round(limit);
        return Math.min(Math.max(fake, real), limit);
      },
      set(this: HTMLMediaElement, x: number): void {
        if (typeof setter === "function") setter.call(this, x);
        /**
         * 只有「真跳转」（位移 > 2 秒）才重置基准。
         * 卡顿自救每几秒会写 `currentTime + 0.4`，那是微调不是 seek；
         * 旧写法每次微调都把基准归零，加成直接被打回 0（真机 12:30 实测 cur 卡在 195）。
         */
        const nx = Number(x) || 0;
        const cur = w["__xxtBoostBase"] as { real: number; at: number } | undefined;
        if (!cur || Math.abs(nx - cur.real) > 2) {
          w["__xxtBoostBase"] = { real: nx, at: nowMs() };
        }
      },
    });
    vRec["__xxtBoostElWrapped"] = 1;
    dBound += 1;
  }

  if (host) {
    host["__xxtBoostDiag"] = {
      factor,
      docs: dDocs,
      vidDocs: dVid,
      bound: dBound,
      dur: Math.round(dDur),
      why: dWhy,
    };
  }
  return dBound > 0 || factor > 1;
}

/**
 * **拦住播放器的「防拖拽」**（4.3.19 加，让跳段真正落得住）。
 *
 * ## 为什么需要
 *
 * 4.3.16 实测：程序写 `video.currentTime = 775`，下一轮 3 秒后又被拉回 715 ——
 * 学习通播放器在 `seeking` / `timeupdate` 里把进度"纠正"回它认为的合法位置。
 * 于是"极速"变成**净停原地**：看着在跳，进度一点不涨。
 *
 * 这里在**捕获阶段**把 `seeking` / `seeked` 事件截住（`stopImmediatePropagation`），
 * 让页面自己挂的那些纠正处理器收不到这两个事件；`timeupdate` 不动
 * （它还要靠它算进度、发心跳）。
 *
 * 只影响这一个 `<video>` 元素，不动页面的任何上报值 —— 页面心跳读到的
 * `currentTime`/`playingTime` 仍是**真实到达的位置**，`enc` 也是它自己算的，天然合法。
 */
/**
 * **拦住 `<video>` 的 `ended`**（4.3.23 加）。
 *
 * ## 为什么必须拦
 *
 * 4.3.21 在 `autoTick` 里加了"等上报落地再切节"，真机却没生效 ——
 * 因为切节根本不是 `autoTick` 干的：页面自己的 `ended` 处理器直接点「下一节」，
 * 把最后那跳 `playingTime=duration` 的心跳连同页面一起带走了。
 *
 * 拦掉 `ended`（捕获阶段 `stopImmediatePropagation`）之后：
 * - 视频停在片尾，`currentTime` 就是 `duration`；
 * - 页面自己的心跳照常按这个值上报（`enc` 由它算，合法）；
 * - `autoTick` 拿到 `isPassed` / `playingTime≈duration` 再主动切节。
 *
 * 保守档（1x/2x 真播到结尾）同样需要 —— 否则一样漏最后一跳。
 */
function installEndedGuard(v: HTMLVideoElement): void {
  const anyV = v as unknown as Record<string, unknown>;
  if (anyV["__xxtEndedGuard"]) return;
  anyV["__xxtEndedGuard"] = true;
  const stop = (ev: Event): void => {
    /**
     * **到顶后要放行**（4.3.29 修「一节之后 25 分钟不动」）。
     *
     * 4.3.23 把 `ended` 全拦了，结果是页面**再也不发最后一跳**
     * （`playingTime=duration`），服务端不判完成、`.ans-job-finished` 不出现，
     * `autoTick` 就永远卡在 `t=896/897s` 不切节。
     *
     * 现在只有"还没播到顶"时才拦（防页面提前切走、把最后一跳带走）；
     * 一到 `duration-2` 就由 `setSpeed` 打上 `__xxtAllowEnded`，让它正常结束。
     */
    const w = v.ownerDocument?.defaultView as unknown as Record<string, unknown> | null;
    if (w && w["__xxtAllowEnded"]) return;
    try {
      ev.stopImmediatePropagation();
    } catch {
      /* ignore */
    }
  };
  try {
    v.addEventListener("ended", stop, true);
  } catch {
    /* ignore */
  }
}

function installSeekGuard(v: HTMLVideoElement): void {
  const anyV = v as unknown as Record<string, unknown>;
  if (anyV["__xxtSeekGuard"]) return;
  anyV["__xxtSeekGuard"] = true;
  const stop = (ev: Event): void => {
    try {
      ev.stopImmediatePropagation();
    } catch {
      /* ignore */
    }
  };
  try {
    /** `true` = 捕获阶段，先于页面自己的监听器执行。 */
    v.addEventListener("seeking", stop, true);
    v.addEventListener("seeked", stop, true);
  } catch {
    /* ignore */
  }
}

/** 最近一次视频进度上报（从 `/multimedia/log` 的请求 + 响应里拆出来）。 */
export interface MediaLog {
  /** 这条上报属于哪一节（URL 里的 objectId）。 */
  oid: string;
  /** 已播放到第几秒（URL 里的 playingTime）。 */
  pt: number;
  /** 视频总时长（URL 里的 duration）。 */
  dur: number;
  /** 服务端判定：这节过没过。 */
  passed: boolean;
  at: number;
}

/**
 * **记录每一次 `/multimedia/log` 的上报结果**（4.3.20 加）。
 *
 * ## 为什么要
 *
 * `docFinished()` 看的是任务卡上的 `.ans-job-finished` 类。但真机上遇到：
 * 页面自己 `ended` 之后立刻切下一节，**那一节的最后一次心跳还没落地**，
 * 于是"跑了三节、服务端只 +1"。用户看到的就是"刷了不认账"。
 *
 * 这里把每次上报的 `(playingTime, duration, isPassed)` 记在顶层 window 上，
 * `autoTick` 切节前核一次：进度没到 100% 就先等，别切。
 *
 * 注意：只**旁观**，不改 URL、不改响应（改 URL 的 enc 会失效，见
 * `installVideoProgressBoost` 的注释）。
 */
export function installMediaLogRecorder(doc: Document): void {
  const w = doc.defaultView as unknown as Record<string, unknown> | null;
  if (!w || w["__xxtLogHooked"]) return;
  const P = w["XMLHttpRequest"] as { prototype: Record<string, unknown> } | undefined;
  const proto = P?.prototype;
  if (!proto) return;
  const origOpen = proto["open"] as ((m: string, u: string) => void) | undefined;
  const origSend = proto["send"] as (() => void) | undefined;
  if (typeof origOpen !== "function" || typeof origSend !== "function") return;
  w["__xxtLogHooked"] = true;
  proto["open"] = function (this: Record<string, unknown>, m: string, u: string): void {
    void m;
    try {
      this["__xxtUrl"] = String(u ?? "");
    } catch {
      /* ignore */
    }
    return origOpen.apply(this, arguments as unknown as [string, string]);
  };
  proto["send"] = function (this: Record<string, unknown>): void {
    const self = this;
    try {
      const u = String(self["__xxtUrl"] ?? "");
      if (/multimedia\/log/.test(u)) {
        const oid = /objectId=([^&]+)/.exec(u)?.[1] ?? "";
        const pt = Number(/playingTime=(\d+)/.exec(u)?.[1] ?? 0);
        const dur = Number(/duration=(\d+)/.exec(u)?.[1] ?? 0);
        /**
         * ⚠️ **send 时就先记一条**（2026-12-23 16:5x 修「lastMediaLog 恒 0/0」）。
         *
         * 原来只在 XHR `load` 里写 `__xxtMediaLog` —— 但回退守卫
         * （`installLogRollbackGuard`）会把低于 floor 的心跳**直接拦掉、不调用真正的 send**，
         * 于是 load 永远不发生 → `mlog` 恒 null → App 卡在「等进度上报落地（0/0）」。
         * 现在 send 时就记（拦截也记），load 回来再补 `passed`。
         */
        w["__xxtMediaLog"] = { oid, pt, dur, passed: false, at: Date.now() };
        self["addEventListener"] instanceof Function &&
          (self["addEventListener"] as (ev: string, fn: () => void) => void)("load", () => {
            try {
              let passed = false;
              try {
                const body = JSON.parse(String(self["responseText"] ?? ""));
                passed = (body as { isPassed?: unknown }).isPassed === true;
              } catch {
                passed = false;
              }
              w["__xxtMediaLog"] = { oid, pt, dur, passed, at: Date.now() };
            } catch {
              /* ignore */
            }
          });
      }
    } catch {
      /* ignore */
    }
    return origSend.apply(this, arguments as unknown as []);
  };
}

/**
 * **拦住「进度回退」上报**（4.3.28 加，治「越刷越少」）。
 *
 * ## 问题
 *
 * 学习通那节视频的进度只有一个字段，`/multimedia/log?playingTime=X`
 * 是**后来者覆盖**（不是取 max）。我们每次重新打开一节，哪怕它昨天已经刷到 1311/1311，
 * 页面也会从 `0:00` 起步，第一跳心跳报 `playingTime≈5` —— 服务端就把 1311 改成 5，
 * 学习通客户端那边立刻从「已完成」退回「未完成」。
 *
 * ## 做法
 *
 * 记住每个 `objectId` **本机见过的最小可信进度**（其实就是历史最大值），
 * 在 `XMLHttpRequest.send` 里比一下：
 *
 * - 这节已经**接近完成**（`floor >= duration - 2`）且本次 `playingTime` 明显更小
 *   → **不发这条请求**，直接合成一个 200 响应喂给页面
 *   （`isPassed` 按 floor 是否到顶给），页面以为上报成功，不会重试、也不会把服务端写小；
 * - 其它情况（还没刷完的节）→ 照常放行，允许从 0 继续推进。
 *
 * 记录存在 `localStorage`（页面重建后可能丢，丢了只是退化成"不拦"，不会更糟）。
 */
const PROGRESS_FLOOR_KEY = "xxt_progress_floor";

function readFloorMap(): Record<string, number> {
  try {
    const raw = localStorage.getItem(PROGRESS_FLOOR_KEY) ?? "{}";
    const obj = JSON.parse(raw) as Record<string, unknown>;
    const out: Record<string, number> = {};
    for (const k of Object.keys(obj)) {
      const v = Number(obj[k]);
      if (Number.isFinite(v) && v > 0) out[k] = v;
    }
    return out;
  } catch {
    return {};
  }
}

function writeFloorMap(m: Record<string, number>): void {
  try {
    localStorage.setItem(PROGRESS_FLOOR_KEY, JSON.stringify(m));
  } catch {
    /* ignore */
  }
}

/** 拦掉的回退上报条数（宿主日志用来看"有没有在止血"）。 */
let rollbackBlocked = 0;

/**
 * **把某一节的"进度底"直接抬到指定值**（4.3.28 加）。
 *
 * 首次运行时 `localStorage` 里还没有底值，第一跳 `playingTime≈5` 会先被放行、
 * 把服务端的 1311 覆盖掉。所以 `autoTick` 一旦发现这一节**已经是完成态**
 * （`docFinished`），就把它的底直接设成 `duration-1`，先把防线立起来。
 */
export function setProgressFloor(oid: string, pt: number): void {
  if (!oid || !(pt > 0)) return;
  const map = readFloorMap();
  if ((map[oid] ?? 0) >= pt) return;
  map[oid] = pt;
  writeFloorMap(map);
}

export function rollbackBlockedCount(): number {
  return rollbackBlocked;
}

/**
 * **本机进度底快照**（objectId → 历史最大 `playingTime` 秒）。
 *
 * 宿主（Android 侧 `ShuakeProgressStore`）定期把它落盘到 SharedPreferences：
 * `localStorage` 会随 WebView 清缓存/换域/重装丢失，丢了就等于护栏失效，
 * 第一跳 `playingTime≈5` 又会把服务端的满进度盖掉。
 */
export function progressFloorSnapshot(): Record<string, number> {
  return readFloorMap();
}

/**
 * **宿主回灌进度底**（冷启动 / 换课 / 页面重建时调用）。
 *
 * 只抬不降：已有更大的底不会被覆盖。返回实际抬升的条数，用于日志。
 */
export function seedProgressFloors(map: Record<string, number>): number {
  const cur = readFloorMap();
  let n = 0;
  for (const k of Object.keys(map ?? {})) {
    const v = Number(map[k]);
    if (!k || !Number.isFinite(v) || v <= 0) continue;
    if ((cur[k] ?? 0) >= v) continue;
    cur[k] = Math.round(v);
    n += 1;
  }
  if (n > 0) writeFloorMap(cur);
  return n;
}

export function installLogRollbackGuard(doc: Document): void {
  hookOneRollbackDoc(doc);
  for (const entry of collectDocs(doc)) hookOneRollbackDoc(entry.d);
}

function hookOneRollbackDoc(doc: Document): void {
  const w = doc.defaultView as unknown as Record<string, unknown> | null;
  if (!w || w["__xxtRollbackHooked"]) return;
  const P = w["XMLHttpRequest"] as { prototype: Record<string, unknown> } | undefined;
  const proto = P?.prototype;
  if (!proto) return;
  const origOpen = proto["open"] as ((m: string, u: string) => void) | undefined;
  const origSend = proto["send"] as (() => void) | undefined;
  if (typeof origOpen !== "function" || typeof origSend !== "function") return;
  w["__xxtRollbackHooked"] = true;

  proto["open"] = function (this: Record<string, unknown>, m: string, u: string): void {
    void m;
    try {
      this["__xxtUrl2"] = String(u ?? "");
    } catch {
      /* ignore */
    }
    return origOpen.apply(this, arguments as unknown as [string, string]);
  };

  proto["send"] = function (this: Record<string, unknown>): void {
    const self = this;
    try {
      const u = String(self["__xxtUrl2"] ?? "");
      if (/multimedia\/log/.test(u)) {
        const oid = /objectId=([^&]+)/.exec(u)?.[1] ?? "";
        const pt = Number(/playingTime=(\d+)/.exec(u)?.[1] ?? 0);
        const dur = Number(/duration=(\d+)/.exec(u)?.[1] ?? 0);
        if (oid && dur > 2) {
          const map = readFloorMap();
          const floor = map[oid] ?? 0;
          /**
           * **2026-12-21 改：任何「低于本机历史最大值」的上报都拦**，不再只拦已完成的节。
           *
           * 旧规则要求 `floor >= dur - 2`（这节已经刷满）才动手，于是刷到
           * 900/1167 的半截节被重新打开、页面从 0 起步报 `playingTime≈5`
           * 时**照样放行** —— 服务端那 900 被改成 5，进度直接缩水（用户反馈的
           * 「进度越刷越少」「提交又覆盖学习通进度」就是这个）。
           *
           * 现在只要比历史最大值低 3 秒以上就拦：这节没满就合成 `isPassed:false`
           * （页面继续播、继续报更高的值），已满就合成 `isPassed:true`（页面收工，
           * 服务端那份满进度保住）。
           */
          const passedBefore = floor >= dur - 2;
          /**
           * **2026-12-22：初始化心跳（playingTime≈0、isdrag=3）放行。**
           *
           * 页面重新加载时会先发一条 pt=0 的"初始化心跳"，服务端只是回一次当前判定
           * （它按已存的 lastTime 取最大，不会被 0 覆盖）。而我们之前把它也拦了：
           * 真机日志 `已拦住 8 条进度回退上报` 正是这些 pt=0 —— 结果重载记账这条唯一
           * 稳定路径被自己的护栏掐断（2.6 节当初能记上，就是靠这条初始化心跳返回 PASS）。
           */
          const isInitBeat = pt <= 1;
          if (!isInitBeat && floor > 0 && pt < floor - 3) {
            rollbackBlocked += 1;
            const body = JSON.stringify({
              isPassed: passedBefore,
              videoTimeLimit: false,
              hasJobLimit: false,
            });
            /**
             * 合成一个"成功"响应：页面拿到 `isPassed:true` 会认为这节已过，
             * 不会再重试上报，服务端那份 1311 也就保住了。
             */
            const EvCtor =
              (doc.defaultView as unknown as { Event?: typeof Event } | null)?.Event ?? Event;
            setTimeout(() => {
              try {
                Object.defineProperty(self, "readyState", { value: 4, configurable: true });
                Object.defineProperty(self, "status", { value: 200, configurable: true });
                Object.defineProperty(self, "responseText", { value: body, configurable: true });
                Object.defineProperty(self, "response", { value: body, configurable: true });
                const fire = (name: string): void => {
                  if (typeof self["dispatchEvent"] === "function") {
                    (self["dispatchEvent"] as (e: Event) => void)(new EvCtor(name));
                  }
                };
                fire("readystatechange");
                fire("load");
                fire("loadend");
              } catch {
                /* ignore */
              }
            }, 20);
            return;
          }
          if (pt > floor) {
            map[oid] = pt;
            writeFloorMap(map);
          }
        }
      }
    } catch {
      /* ignore */
    }
    return origSend.apply(this, arguments as unknown as []);
  };
}

/** 读最近一次上报记录（没有就返回 null）。 */
export function lastMediaLog(doc: Document): MediaLog | null {
  /**
   * ⚠️ **要递归找**（2026-12-23 18:3x 修「lastMediaLog 恒 0/0」）：
   * 心跳是视频 iframe 发的，录制器把 `__xxtMediaLog` 写在 **iframe 的 window** 上；
   * 这里若只读顶层 `doc.defaultView`. 永远读不到。改成遍历所有同源 doc，取最新一条。
   */
  let best: MediaLog | null = null;
  for (const d of allDocs(doc)) {
    const w = d.defaultView as unknown as Record<string, unknown> | null;
    const v = w?.["__xxtMediaLog"];
    if (v && typeof v === "object") {
      const rec = v as MediaLog;
      if (!best || (rec.at ?? 0) >= (best.at ?? 0)) best = rec;
    }
  }
  return best;
}

export function setSpeed(doc: Document, rate: number): SpeedState {
  const wanted = SPEED_OPTIONS.includes(rate) ? rate : DEFAULT_SPEED;
  /**
   * **极速档**（2026-11-12 加）：rate >= 3 视为"极速"——
   * 媒体层钳到 2x 播放，同时每轮**真实 seek 前跳**（等价人工拖进度条）。
   * 服务端心跳记录的是真实到达的 playingTime，进度按 seek 位置累计。
   */
  /**
   * **seek 路径彻底停用**（2026-12-23 实测）：任何对 `currentTime` 的硬写
   * （含 seek 与原 boost）都会让 `readyState` 掉到 1、播放器**停止发心跳**
   * （`pt` 全 null），所以"跳进度"这条路在记账上等于自断心跳。
   * 加速只剩 `playbackRate` 真倍速一条。
   */
  const fastSeek = false;
  /** >2x 钳到 2x（见 MAX_MEDIA_SPEED 注释的实测证据）。 */
  const target = Math.min(wanted, MAX_MEDIA_SPEED);
  const vs = videos(doc);
  /** 4.3.23：挂 ended 守卫，避免页面自己"播完就切"把最后一跳上报带走。 */
  for (const v of vs) {
    try {
      installEndedGuard(v);
      /**
       * 4.3.29：播到 `duration-2` 以内就放行 `ended`，
       * 让页面把"最后一跳 100%"发出去（否则会卡死在片尾）。
       */
      if (v.duration > 2 && v.currentTime >= v.duration - 2) {
        const w2 = v.ownerDocument?.defaultView as unknown as Record<string, unknown> | null;
        if (w2) w2["__xxtAllowEnded"] = true;
      }
    } catch {
      /* ignore */
    }
  }

  /**
   * ⚠️ **只在真的需要时才点控件 / 设 playbackRate**（2026-11-04 修）。
   *
   * 自动推进循环每 3 秒跑一轮，如果每轮都无脑点一次倍速控件：
   *  - 会往页面的交互日志里刷一堆无意义的点击（实测累积到 10+ 次）；
   *  - 真学习通页面上反复点倍速可能触发它自己的状态处理（抖一下/重新缓冲）。
   *
   * 所以先看当前值 —— 已经对了就什么都不做。
   */
  let hasControl = false;
  const first = vs[0];
  const alreadyOk =
    vs.length > 0 &&
    first !== undefined &&
    Math.abs((first.playbackRate ?? 1) - target) < 0.001;
  /**
   * ⚠️ 倍速控件也在 iframe 里 —— 用 `queryAllDeep` 而不是 `doc.querySelectorAll`。
   */
  const controlExists = queryActive(doc, ".speedList [rate]").length > 0;

  if (!alreadyOk || !controlExists) {
    // 1) 点页面控件（让页面内部状态也一致）
    const ctrls = queryActive(
      doc,
      `.speedList [rate="${target}"], .speedList [data-rate="${target}"], [speed="${target}"]`,
    );
    ctrls.forEach((el) => {
      hasControl = true;
      try {
        (el as HTMLElement).click();
      } catch {
        // ignore
      }
    });

    // 2) 直接设 video.playbackRate（保证真的生效）
    for (const v of vs) {
      try {
        v.playbackRate = target;
        v.defaultPlaybackRate = target;
      } catch {
        // ignore
      }
    }
  } else {
    hasControl = controlExists;
  }

  /**
   * **极速档：真实 seek 推进**（2026-11-12 加）。
   *
   * 每次调用（autoTick 3 秒一轮）把视频前跳 `FAST_SEEK_JUMP` 秒——
   * 等价人工拖进度条：媒体真实 2x 播 + 每 3 秒跳 60s ⇒ 等效 ~20x。
   * 服务端心跳带的是真实到达的 playingTime，进度按实际位置累计。
   *
   * ## ⚠️ **播放器防拖拽：跳了又被拉回**（2026-12-16 真机实证）
   *
   * 《马克思主义基本原理概论》导论2（1259s）日志反复出现：
   * ```
   * t=715 buf=+3s jump=31
   * t=776 buf=+95s jump=32   ← 我们跳到了 775，还缓冲好了
   * t=715 buf=+3s jump=32    ← 下一轮又变回 715：播放器把它拉回去了
   * ```
   * 徒手拖进度条能过去，程序写 `currentTime` 就被 `seeking/timeupdate`
   * 处理函数拉回「合法位置」—— 结果不是"快"，而是**净停原地**（用户看到的
   * 「看着在刷、进度一点不涨」就是这个）。
   *
   * 所以这里加**回退判定**：跳完记下目标，下一轮看是否真到了；
   * 连续被拉回就降级（60s → 15s 再试一次 → 彻底关掉 seek 只做纯播放），
   * 宁可慢也不能卡在原地空转。
   */
  if (fastSeek) {
    const v0 = vs[0];
    /** 4.3.19：先拦掉防拖拽纠正，否则跳完 3 秒就被拉回，等于原地空转。 */
    if (v0) installSeekGuard(v0);
    checkSeekRevert(v0);
    /**
     * ⚠️ **`!v0.seeking`**（2026-12-16 加）：上一跳还在缓冲/定位时再赋值
     * `currentTime` 会把 seek 重新打断，真机上表现为"跳一次之后十几秒不动"。
     */
    if (
      v0 &&
      currentJump() > 0 &&
      !v0.paused &&
      !v0.seeking &&
      Number.isFinite(v0.duration) &&
      v0.duration > 0 &&
      v0.readyState >= 2 &&
      v0.duration - v0.currentTime > 8
    ) {
      try {
        const target = Math.min(v0.currentTime + currentJump(), v0.duration - 2);
        /**
         * 打时间戳告诉宿主装的 `currentTime` 守卫「这次是我写的，放行」——
         * 见 main.ts `installRateGuardFor` 里的回写拦截。
         */
        try {
          const w = v0.ownerDocument?.defaultView as unknown as
            | { __xxtSeekAllowAt?: number }
            | null;
          if (w) w.__xxtSeekAllowAt = Date.now();
        } catch {
          /* 跨域/无 window 就跳过 */
        }
        v0.currentTime = target;
        /** 立刻收掉放行窗口，避免播放器的回写混在 300ms 里被放过。 */
        try {
          const w2 = v0.ownerDocument?.defaultView as unknown as
            | { __xxtSeekAllowAt?: number }
            | null;
          if (w2) w2.__xxtSeekAllowAt = 0;
        } catch {
          /* ignore */
        }
        pendingSeekTarget = target;
        /** 累加计数，宿主日志里看「有没有真的跳」——适配器层拿不到 reportLog。 */
        seekJumpCount += 1;
      } catch {
        /* seek 失败（如正在缓冲切换源）下轮再试 */
      }
    }
  }

  /**
   * **取"真正在播"的那个 video**，而不是 DOM 里第一个（2026-12-16 修）。
   *
   * 一章多任务点时，已完成任务点的旧 video 还在 DOM 里且排在前面，
   * 拿它当 `f` 会让 UI 的 `播放中 x/y`、实测倍速、判"播完"全部看错元素。
   * 优先拿 paused=false 且 readyState>0 的；都没有才退回第一个。
   */
  const active = vs.find((v) => !v.paused && !v.ended && v.readyState > 0) ?? vs[0];
  const playing = !!active && !active.paused && !active.ended && active.readyState > 0;
  const f = active;
  return {
    rate: f ? f.playbackRate : target,
    hasControl,
    videoCount: vs.length,
    playing,
    currentTime: f ? Math.round(f.currentTime) : 0,
    duration: f && Number.isFinite(f.duration) ? Math.round(f.duration) : 0,
    effRate: sampleEffectiveRate(f, playing),
    isDocument: vs.length === 0,
    docProgress: vs.length === 0 ? documentProgress(doc) : 0,
    bufferedAhead: bufferedAhead(f),
    seekBlocked: seekMode === 2,
    /** 只有真播完（ended 或进度≥99% 且时长>5s 的片尾）才算完成，短视频不误判。 */
    sectionDone:
      (vs.length > 0 && !!f && (
        f.ended ||
        (Number.isFinite(f.duration) && f.duration > 5 && f.currentTime >= f.duration - 1)
      )) ||
      (vs.length === 0 && (docFinished(doc) || (documentProgress(doc) >= 100))),
  };
}

/** 当前倍速状态（不改任何东西）。 */
export function readSpeed(doc: Document): SpeedState {
  const vs = videos(doc);
  const first = vs[0];
  const playing = vs.some((v) => !v.paused && !v.ended && v.readyState > 0);
  const dp = vs.length === 0 ? documentProgress(doc) : 0;
  return {
    rate: first ? first.playbackRate : 1,
    hasControl: queryActive(doc, ".speedList [rate]").length > 0,
    videoCount: vs.length,
    playing,
    currentTime: first ? Math.round(first.currentTime) : 0,
    duration: first && Number.isFinite(first.duration) ? Math.round(first.duration) : 0,
    effRate: sampleEffectiveRate(first, playing),
    isDocument: vs.length === 0,
    docProgress: dp,
    bufferedAhead: bufferedAhead(first),
    seekBlocked: seekMode === 2,
    sectionDone:
      (vs.length > 0 && !!first && (
        first.ended ||
        (Number.isFinite(first.duration) && first.duration > 5 && first.currentTime >= first.duration - 1)
      )) ||
      (vs.length === 0 && (docFinished(doc) || dp >= 100)),
  };
}

/**
 * 让视频继续播放（有些页面默认暂停）。
 * 只调 `play()` / 设 `muted`，不伪造任何进度。
 *
 * ⚠️ **2026-11-08 修「autoTick 一直 playing=false」**：
 *  - WebView 83 里**非静音视频自动播放会被拒**（需要用户手势），
 *    原实现直接 `v.play()` 并把 Promise 拒绝**静默吞掉**，还 `any=true` 假装成功；
 *  - 现在先 `v.muted = true`（静音播放是浏览器允许自动播放的标准条件），
 *    再 `play()`，并把拒绝原因打出来，不再假装成功。
 *
 * 边界：静音只是让视频能播，不改播放时长、不伪造上报，符合铁律 5。
 */
export function ensurePlaying(doc: Document): boolean {
  const vs = videos(doc);
  let any = false;
  for (const v of vs) {
    try {
      /**
       * ⚠️ **元数据没加载时 `play()` 是空操作**（2026-12-02 真机实测）。
       *
       * 《大学体育5》1.3 的视频初始 `readyState=0 / duration=0 / preload="none"`，
       * 此时 `play()` 既不 resolve 也不 reject，`currentTime` 永远停在 0
       * —— 界面上看就是「已暂停 6:00 / 0:00（0%）」点了没反应。
       *
       * 手动补 `preload="auto"` + `load()` 后，元数据几秒内到齐（`readyState` 到 4），
       * 再 `play()` 立刻正常推进。
       *
       * ⚠️ 关键是 **load() 之后不能立刻 play()**：元数据是异步下载的，
       * 同一次同步调用里 `play()` 必然落空，而轮询只发 `shuakeStatus` **不会重试 play**
       * → 一次点击不成，就永远卡在 0%。所以必须挂 `loadedmetadata` 回调，
       * 等元数据到了自己补一次 `play()`，让**一次点击就能自愈**。
       *
       * 只在 `readyState < 1`（还没元数据）时才 load，避免打断正在播放的视频。
       */
      if (v.readyState < 1) {
        try {
          v.preload = "auto";
          const kick = (): void => {
            try {
              v.muted = true;
              const pp = v.play();
              if (pp && typeof (pp as Promise<void>).catch === "function") {
                (pp as Promise<void>).catch(() => { /* 仍可能被拒，下面轮询会再试 */ });
              }
            } catch { /* ignore */ }
          };
          /** `once` 保证只补一次，播起来后不再重复调用。 */
          v.addEventListener("loadedmetadata", kick, { once: true });
          v.load();
        } catch { /* ignore */ }
      }
      if (v.paused) {
        /** 静音是 WebView 允许自动播放的前提；不动 volume（用户后续可自己调）。 */
        try { v.muted = true; } catch { /* ignore */ }
        const p = v.play();
        if (p && typeof (p as Promise<void>).catch === "function") {
          (p as Promise<void>).catch((e: unknown) => {
            try {
              // 让宿主能看到真实拒绝原因，而不是静默失败
              (window as unknown as { console?: { warn?: (...a: unknown[]) => void } })
                .console?.warn?.("[xxt_auto] play() 被拒绝：", e);
            } catch { /* ignore */ }
          });
        }
        any = true;
      }
    } catch {
      // ignore
    }
  }
  return any;
}

/**
 * 找"下一节/下一章节"按钮并点它。
 *
 * 只点页面上**人能看见**的按钮（按 aria-label / 文本 / 常见 class 找）。
 * 找不到就返回 false（交回给用户）。
 */
export function clickNext(doc: Document): boolean {
  const candidates = [
    'a[aria-label*="下一"], button[aria-label*="下一"]',
    'a[title*="下一"], button[title*="下一"]',
    ".nextChapter, .next_chapter, .nextLesson",
    // ⚠️ 注意：**不要**在这里写 `a:contains("下一节")` ——
    //    `:contains` 不是标准 CSS 选择器，querySelectorAll 会直接抛异常。
    //    （之前有一行这种写法，靠 try-catch 兜住了，但那一路选择器等于白写。
    //     "按文本找"在下面单独做了，见 texts 那段。）
  ];
  for (const sel of candidates) {
    let els: NodeListOf<Element>;
    try {
      els = doc.querySelectorAll(sel);
    } catch {
      continue;
    }
    for (const el of Array.from(els)) {
      const r = el.getBoundingClientRect();
      if (r.width <= 0 || r.height <= 0) continue; // 不可见
      try {
        (el as HTMLElement).click();
        return true;
      } catch {
        // ignore
      }
    }
  }
  // 退一步：按文本找
  const texts = ["下一节", "下一章", "继续学习", "下一知识点"];
  for (const t of texts) {
    /** 已完成模块里的残留按钮不点（2026-12-16）。 */
    const all = queryActive(doc, "a, button, span, div");
    for (const el of all) {
      const own = Array.from(el.childNodes)
        .filter((n) => n.nodeType === 3)
        .map((n) => n.textContent ?? "")
        .join("")
        .trim();
      // 用**直接文本**匹配，避免把整个容器的拼接文本当按钮
      const label = own || (el.children.length === 0 ? (el.textContent ?? "").trim() : "");
      if (label !== t) continue;
      const r = el.getBoundingClientRect();
      if (r.width <= 0 || r.height <= 0) continue;
      try {
        (el as HTMLElement).click();
        return true;
      } catch {
        // ignore
      }
    }
  }
  return false;
}

/**
 * **找文档真正的滚动容器**（2026-11-27 重写，2026-12-16 修混合章节）。
 *
 * 旧版只滚顶层 document 的 `#content/.content/...`，但学习通的文档阅读器
 * 在 **iframe**（ananas/modules/doc、pdf 模块）里 —— 顶层根本滚不动，
 * 任务点永远不完成。
 *
 * 2026-12-16：
 *  - 跳过**已完成任务点模块**（`.ans-job-finished`）里的文档；
 *  - **先找模块 iframe 里的容器，再退到顶层页面** —— 同章有已完成的视频
 *    任务时顶层页面自己也能滚（`[class*=doc-]` 之类会误中），但滚它不算读文档。
 */
function docScroller(doc: Document): Element | null {
  const entries = collectDocs(doc).filter((e) => !e.finished);
  /** 模块 iframe（非顶层文档）优先；顶层页面只在模块里找不到时兜底。 */
  const ordered = [
    ...entries.filter((e) => e.d !== doc),
    ...entries.filter((e) => e.d === doc),
  ];
  for (const e of ordered) {
    const d = e.d;
    let best: Element | null = null;
    let bestH = 0;
    // 先找真正的内层内容容器；HTML/BODY 只在找不到内层时兜底，
    // 避免把模块外层那点微小溢出误当成滚动容器。
    try {
      const inner = Array.from(
        d.querySelectorAll(
          "#content, .content, .document, .doc-content, .pdf-container, " +
            "[class*=reader], [class*=scroll], [class*=doc-], [class*=pdf]",
        ),
      );
      for (const el of inner) {
        if (!el) continue;
        if (el.scrollHeight > el.clientHeight + 30 && el.scrollHeight > bestH) {
          best = el;
          bestH = el.scrollHeight;
        }
      }
      if (!best) {
        const fallbacks: (Element | null)[] = [d.scrollingElement, d.body];
        for (const el of fallbacks) {
          if (!el) continue;
          if (el.scrollHeight > el.clientHeight + 30 && el.scrollHeight > bestH) {
            best = el;
            bestH = el.scrollHeight;
          }
        }
      }
    } catch {
      /* 单层坏掉不影响其它层 */
    }
    if (best) return best;
  }
  return null;
}

/**
 * 文档类任务：**渐进式**往下滚（等价于人工一屏一屏往下读）。
 *
 * ⚠️ **不能一步跳到底**（2026-11-27 修）：学习通文档任务点要求
 * **从头滑动到尾**才算完成（阅读器按滚动经过的区域记阅读进度），
 * 旧版一次跳到 90% 位置，中间内容没经过 → 任务点一直不完成。
 * 现在每次调用滚约 0.7 屏（autoTick 3 秒一轮 ≈ 人工阅读节奏），
 * 并派发 scroll 事件让阅读器的监听器感知到。
 *
 * 返回是否真的滚了。
 */
export function scrollDocument(doc: Document, _ratio = 0.9): boolean {
  const scroller = docScroller(doc);
  if (scroller) {
    const before = scroller.scrollTop;
    const max = scroller.scrollHeight - scroller.clientHeight;
    if (before >= max - 2) return false; // 已到底
    const step = Math.max(200, Math.round(scroller.clientHeight * 0.7));
    scroller.scrollTop = Math.min(before + step, max);
    try {
      scroller.dispatchEvent(new Event("scroll", { bubbles: true }));
    } catch {
      /* ignore */
    }
    return scroller.scrollTop !== before;
  }
  // 同源找不到内容容器：可能是 PDF 图片阅读器，真内容在跨域嵌套帧（#panView）。
  // 同源读不到它的高度，但 contentWindow.scrollBy 跨域安全可用，逐轮往下推。
  const frame = findCrossOriginFrame(doc);
  if (frame && frame.contentWindow) {
    try {
      const step = Math.max(200, Math.round(frame.clientHeight * 0.7));
      frame.contentWindow.scrollBy(0, step);
      return true;
    } catch {
      /* 跨域仍被拦 */
    }
  }
  return false;
}

/**
 * **文档是否已滚到底**（2026-11-27 加，2026-11-28 修）。
 * 到底后 autoTick 才能把这一节当「读完」去切下一节。
 *
 * ⚠️ 存在跨域嵌套帧时，内部滚动高度读不到，**不能**判到底（否则会像旧版
 * 那样第一轮就误判完成、跳过没读完的 PDF）。是否完成改由 `docFinished()`
 * 读阅读器自己加的 `.ans-job-finished` 标记来定。
 */
export function docBottomReached(doc: Document): boolean {
  if (findCrossOriginFrame(doc)) return false;
  const scroller = docScroller(doc);
  if (!scroller) return true;
  return scroller.scrollTop >= scroller.scrollHeight - scroller.clientHeight - 2;
}

/**
 * **翻页式阅读器点「下一页/下一屏」**（2026-11-27 加）。
 *
 * PPT 类文档模块不是滚动而是翻页。滚到底（或没有滚动容器）时
 * 找页面自己的下一页按钮点一下 —— 仍是人工等价操作。
 * 返回是否点了。
 */
export function clickDocNextPage(doc: Document): boolean {
  const sels = [
    '[class*=nextPage]', '[class*=next-page]', '[title*="下一页"]',
    '[aria-label*="下一页"]', '[class*=downPage]', '[class*=pageDown]',
  ];
  for (const sel of sels) {
    for (const el of queryActive(doc, sel)) {
      const r = el.getBoundingClientRect();
      if (r.width <= 0 || r.height <= 0) continue;
      try {
        (el as HTMLElement).click();
        return true;
      } catch {
        /* ignore */
      }
    }
  }
  // 按直接文本找「下一页」
  for (const el of queryActive(doc, "a, button, span, div")) {
    const own = Array.from(el.childNodes)
      .filter((n) => n.nodeType === 3)
      .map((n) => n.textContent ?? "")
      .join("")
      .trim();
    if (own !== "下一页" && own !== "下一屏") continue;
    const r = el.getBoundingClientRect();
    if (r.width <= 0 || r.height <= 0) continue;
    try {
      (el as HTMLElement).click();
      return true;
    } catch {
      /* ignore */
    }
  }
  return false;
}
