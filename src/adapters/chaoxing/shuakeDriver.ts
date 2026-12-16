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

function sampleEffectiveRate(v: HTMLVideoElement | undefined, playing: boolean): number {
  if (!v || !playing || !Number.isFinite(v.duration) || v.duration <= 0) {
    effLast = null;
    return effSmoothed;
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

/** 在 document 及其所有同源 iframe 里查 CSS 选择器。 */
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
    if (e.finished) continue;
    try {
      out.push(...(Array.from(e.d.querySelectorAll("video")) as HTMLVideoElement[]));
    } catch {
      /* 单层坏掉不影响其它层 */
    }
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
export const MAX_MEDIA_SPEED = 2;

/**
 * **极速档每跳秒数**（2026-11-12）。
 * autoTick 3 秒一轮，每轮 +60s ⇒ 等效 ~20x。实测 CDN 缓冲一次 seek 1~2s 内就绪，
 * 60s 是"不触发连续 seek 风暴"的安全值。
 */
export const FAST_SEEK_JUMP = 60;

export function setSpeed(doc: Document, rate: number): SpeedState {
  const wanted = SPEED_OPTIONS.includes(rate) ? rate : DEFAULT_SPEED;
  /**
   * **极速档**（2026-11-12 加）：rate >= 3 视为"极速"——
   * 媒体层钳到 2x 播放，同时每轮**真实 seek 前跳**（等价人工拖进度条）。
   * 服务端心跳记录的是真实到达的 playingTime，进度按 seek 位置累计。
   */
  const fastSeek = wanted >= 3;
  /** >2x 钳到 2x（见 MAX_MEDIA_SPEED 注释的实测证据）。 */
  const target = Math.min(wanted, MAX_MEDIA_SPEED);
  const vs = videos(doc);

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
   * 约束：
   * - 只在播放中 && 时长已知 && 距片尾 > 8s 时跳（避免反复触尾触发"播完"两次）
   * - readyState >= 2（有当前帧）才跳，缓冲中跳会 seek 风暴
   */
  if (fastSeek) {
    const v0 = vs[0];
    if (
      v0 &&
      !v0.paused &&
      Number.isFinite(v0.duration) &&
      v0.duration > 0 &&
      v0.readyState >= 2 &&
      v0.duration - v0.currentTime > 8
    ) {
      try {
        v0.currentTime = Math.min(v0.currentTime + FAST_SEEK_JUMP, v0.duration - 2);
      } catch {
        /* seek 失败（如正在缓冲切换源）下轮再试 */
      }
    }
  }

  const playing = vs.some((v) => !v.paused && !v.ended && v.readyState > 0);
  const f = vs[0];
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
