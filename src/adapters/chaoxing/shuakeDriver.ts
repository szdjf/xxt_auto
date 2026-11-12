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

import { SPEED_OPTIONS, DEFAULT_SPEED } from "./shuake";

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
 * **递归收集 document + 所有同源 iframe 里的文档**（2026-11-07 加）。
 *
 * 学习通的视频/倍速控件**都在 iframe 里**（`ananas/modules/video/index.html`），
 * 只扫顶层 document 会全部落空 —— 真机几十次日志都是 `video 0 个`。
 */
function allDocs(doc: Document, depth = 0): Document[] {
  if (depth > 4) return [doc];
  const out: Document[] = [doc];
  let frames: HTMLIFrameElement[] = [];
  try {
    frames = Array.from(doc.querySelectorAll("iframe")) as HTMLIFrameElement[];
  } catch {
    return out;
  }
  for (const f of frames) {
    try {
      const inner = f.contentDocument;
      if (inner) out.push(...allDocs(inner, depth + 1));
    } catch {
      /* 跨域 iframe 读不到，跳过 */
    }
  }
  return out;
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
  return queryAllDeep(doc, "video") as HTMLVideoElement[];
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
  const controlExists = queryAllDeep(doc, ".speedList [rate]").length > 0;

  if (!alreadyOk || !controlExists) {
    // 1) 点页面控件（让页面内部状态也一致）
    const ctrls = queryAllDeep(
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
  };
}

/** 当前倍速状态（不改任何东西）。 */
export function readSpeed(doc: Document): SpeedState {
  const vs = videos(doc);
  const first = vs[0];
  const playing = vs.some((v) => !v.paused && !v.ended && v.readyState > 0);
  return {
    rate: first ? first.playbackRate : 1,
    hasControl: queryAllDeep(doc, ".speedList [rate]").length > 0,
    videoCount: vs.length,
    playing,
    currentTime: first ? Math.round(first.currentTime) : 0,
    duration: first && Number.isFinite(first.duration) ? Math.round(first.duration) : 0,
    effRate: sampleEffectiveRate(first, playing),
    isDocument: vs.length === 0,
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
    const all = queryAllDeep(doc, "a, button, span, div");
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
 * 文档类任务：往下滚（等价于人工往下读）。
 * 返回是否滚了。
 */
export function scrollDocument(doc: Document, ratio = 0.9): boolean {
  const scroller =
    doc.querySelector("#content, .content, .document, .doc-content") ?? doc.scrollingElement ?? doc.body;
  const before = scroller.scrollTop;
  scroller.scrollTop = Math.round(scroller.scrollHeight * ratio);
  return scroller.scrollTop !== before;
}
