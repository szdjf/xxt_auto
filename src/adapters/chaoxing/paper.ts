/**
 * 整卷收集（adapter 层）。
 *
 * 背景（实测 2026-11-03）：**答题页是一题一页**，`doHomeWork` 一次只返回一道题。
 * 但只要带上 `workAnswerId` + `enc`，用 `&index=<n>` 就能按顺序取到整卷的每一题，
 * **不需要真的答题、也不需要暂存**（服务端会一直给第一题，但 index 生效）。
 *
 * 实测：9 题的作业用 index=0..8 能取到 9 道不同的题；index≥9 会重复最后一题。
 *
 * ⚠️ 全部用**同源 fetch**（credentials: include）——不发跨域请求、不导航、不改页面。
 */

import { parseAnswerPage, parseAllQuestionsOnPage, type AnswerPageQuestion } from "./answer.ts";
import { decodeCxText } from "./cxsecret.ts";
import { triage, type TriageResult } from "../../core/triage.ts";

export interface PaperResult {
  /** 收集到的题目（按 index 顺序）。 */
  questions: AnswerPageQuestion[];
  /** 每题的分流结论。 */
  triage: TriageResult[];
  /** 实际抓到的题数。 */
  count: number;
  /** 期望题数（来自详情页的题型构成，或从 `totalQuestionNum` 字段）。 */
  expected: number | null;
  /** 令牌（提交时要用）。 */
  workRelationAnswerId: string | null;
  enc: string | null;
  encWork: string | null;
  limitSubmitTimes: string | null;
  randomOptions: boolean;
  /** 抓取过程中的问题（不致命，但要报给用户）。 */
  warnings: string[];
}

const MAX_QUESTIONS = 100;

/** 从 HTML 里取隐藏字段值。 */
function hiddenFromHtml(html: string, id: string): string | null {
  const re = new RegExp(`id="${id}"[^>]*value="([^"]*)"`);
  const m = re.exec(html);
  const v = m?.[1]?.trim();
  return v && v.length > 0 ? v : null;
}

/**
 * **识别学习通的「提示页」并取出提示文字**（2026-11-29 加）。
 *
 * ## 提示页长什么样
 *
 * 不是题目页，而是一个很小的页面（约 4KB），主体是：
 * ```html
 * <div class="ybox blankTips">…</div>
 * ```
 * 文字形如：**「信息提示 已过时效，不能操作!」**
 *
 * ## 为什么要专门识别
 *
 * 这类页面对采集来说就是「0 题」。如果不识别，用户看到的是
 * 「AI 作答了好久都没显示完成」—— 以为是 App 卡住。
 * 识别出来才能告诉他**真正的原因**（这份作业服务端已经不让答了）。
 *
 * @returns 提示文字；不是提示页则返回 null
 */
export function extractTipText(html: string): string | null {
  /**
   * 只在**明显是提示页**时才提取 —— 避免从正常题目页里抓出题干文字。
   * 两个信号：`blankTips` 容器 或 `ybox` 容器 + 页面很短。
   */
  const isTipPage =
    /class="[^"]*\bblankTips\b[^"]*"/.test(html) ||
    (/class="[^"]*\bybox\b[^"]*"/.test(html) && html.length < 12_000);
  if (!isTipPage) return null;

  /** 去掉 script/style，再把标签拆成空格，取中间的短句。 */
  const text = html
    .replace(/<script[\s\S]*?<\/script>/gi, " ")
    .replace(/<style[\s\S]*?<\/style>/gi, " ")
    .replace(/<[^>]+>/g, " ")
    .replace(/&nbsp;/g, " ")
    .replace(/\s+/g, " ")
    .trim();

  if (text.length === 0 || text.length > 120) return null;

  /** 常见提示关键词 —— 只在这些词出现时才认为是「提示」。 */
  const tipKeywords = [
    "已过时效",
    "不能操作",
    "信息提示",
    "已过期",
    "暂不可",
    "无权限",
    "请重新",
    "已关闭",
    "不在可",
  ];
  if (!tipKeywords.some((k) => text.includes(k))) return null;
  return text;
}

/**
 * 收集整卷。
 *
 * @param answerBaseUrl 答题页 URL（含 courseId/workId/classId/enc 等，不含 index）
 * @param expectedCount 期望题数（详情页题型构成里的总数）；拿不到就传 null
 */
export async function collectPaper(
  answerBaseUrl: string,
  expectedCount: number | null = null,
): Promise<PaperResult> {
  const warnings: string[] = [];
  const questions: AnswerPageQuestion[] = [];
  const seen = new Set<string>();

  // 先取第一题，顺便拿到令牌
  const firstHtml = await fetchDecoded(answerBaseUrl);
  const enc = hiddenFromHtml(firstHtml, "enc");
  const encWork = hiddenFromHtml(firstHtml, "encWork");
  const workRelationAnswerId = hiddenFromHtml(firstHtml, "workRelationAnswerId");
  const limitSubmitTimes = hiddenFromHtml(firstHtml, "limitWorkSubmitTimes");
  const randomOptions = (hiddenFromHtml(firstHtml, "randomOptions") ?? "false") === "true";

  /**
   * ⚠️⚠️ **优先从第一份 HTML 里一次性解析全部题目**（2026-11-13 加）。
   *
   * ## 修的 bug
   *
   * 新版测验（`div.singleQuesId[data]`）有些作业会把**整卷题目一次性渲染**在
   * 同一个 HTML 里。而老逻辑是「按 index 翻页、每题一次请求」：
   * 带 `index=1` 请求时服务端仍返回第 1 题 → `qid` 重复 → `break`
   * → **整卷只采到 1 题**。
   *
   * 后果链：`paperQuestions` 只有 1 条 → 扫描报「没采到题目」→
   * 题型分流算不出 → 用户看到「0 题能自动做 / 15 题要你自己做」。
   *
   * ## 现在
   *
   * 用 DOMParser 解析 firstHtml，若发现 **≥2 个题目容器**就直接全部收下
   * （零额外请求），跳过 index 翻页。
   */
  try {
    const parsedDoc = new DOMParser().parseFromString(firstHtml, "text/html");
    const multi = parseAllQuestionsOnPage(parsedDoc);
    if (multi.length >= 2) {
      warnings.push(`单页内解析到 ${multi.length} 题（跳过 index 翻页）`);
      /** 临时诊断：首题容器结构（0.5KB），排「题型/题干解析为空」。 */
      try {
        const c0 = parsedDoc.querySelector("div.singleQuesId[data]");
        if (c0) warnings.push(`首题结构=${c0.outerHTML.slice(0, 1600).replace(/\s+/g, " ")}`);
      } catch {
        /* 忽略 */
      }
      return {
        questions: multi,
        triage: multi.map((q) =>
          triage({
            qid: q.qid,
            typeCode: q.typeCode,
            typeText: q.typeText,
            stem: q.stem,
            options: q.options,
            blanks: q.blanks,
            hasImage: q.hasImage,
            stemImages: q.stemImages,
            score: q.score,
          }),
        ),
        enc: enc ?? "",
        encWork: encWork ?? "",
        workRelationAnswerId: workRelationAnswerId ?? "",
        limitSubmitTimes: limitSubmitTimes ?? "",
        randomOptions,
        count: multi.length,
        expected: expectedCount,
        warnings,
      } as PaperResult;
    }
  } catch (e) {
    warnings.push(`单页多题解析失败：${e instanceof Error ? e.message : String(e)}`);
  }

  /**
   * 拼出带 index 的翻页 URL。
   *
   * ⚠️ **必须重建整个 query，不能在原 URL 上 `set`**。
   *    原 URL 里有 `oldWorkId=`（空值）和 `keyboardDisplayRequiresUserAction=1` 这种
   *    带 `=` 的参数，原地改会得到 `oldWorkId=&…&oldWorkId=&…` 之类的畸形 query，
   *    服务端解析后 index 失效 → 一直返回第一题（实测踩过）。
   *
   * 实测可用的参数集（照抄）：
   *   courseId, classId, workId, workAnswerId, knowledgeid=0, enc, mooc=1, source=0, index=N
   */
  const makeUrl = (index: number): string => {
    const src = new URL(answerBaseUrl, location.origin);
    const cp = src.searchParams;
    const p = new URLSearchParams();
    p.set("courseId", cp.get("courseId") ?? "");
    p.set("classId", cp.get("classId") ?? "");
    p.set("workId", cp.get("workId") ?? "");
    if (workRelationAnswerId) p.set("workAnswerId", workRelationAnswerId);
    p.set("knowledgeid", "0");
    if (enc) p.set("enc", enc);
    p.set("mooc", "1");
    p.set("source", "0");
    p.set("index", String(index));
    return src.origin + src.pathname + "?" + p.toString();
  };

  // 题数上限：expectedCount 为 0/负数/空 → 不限制（最多 MAX_QUESTIONS）
  const limit = expectedCount && expectedCount > 0 ? expectedCount : MAX_QUESTIONS;
  const total = Math.min(limit, MAX_QUESTIONS);

  /**
   * **分批并发翻页**（2026-11-28 提速，用户反馈「扫描作业有点慢」）。
   *
   * 原来是严格串行：一题一次 fetch，11 题 = 11 次排队往返，移动网络上
   * 一份作业光采集就要 20~60 秒。现在每批 4 个 index 并发取
   * （`Promise.all`，与题图并发 IMAGE_CONCURRENCY=4 同级，风控可接受），
   * **解析仍按 index 顺序**：遇到解析失败 / 重复 qid 就在该处停，
   * 语义与串行版完全一致，只是网络等待重叠了。
   *
   * 代价：卷尾所在的那一批可能多发 ≤3 个「重复最后一题」的请求 —— 
   * 服务端对越界 index 本来就返回最后一题（实测），无副作用。
   *
   * ⚠️ 每一题仍**显式带 index（包括第 0 题）**：不带 index 的请求服务端会
   * 返回"上次访问到的那一题"（服务端记位置），并发下更会互相踩位置 —— 
   * 全部走 `makeUrl(i)` 就没这个问题（2026-11-13 实测踩过）。
   */
  const BATCH = 4;
  outer: for (let start = 0; start < total; start += BATCH) {
    const end = Math.min(start + BATCH, total);
    const htmls = await Promise.all(
      Array.from({ length: end - start }, (_, k) =>
        fetchDecoded(makeUrl(start + k)).catch(
          (e): Error => (e instanceof Error ? e : new Error(String(e))),
        ),
      ),
    );
    for (let k = 0; k < htmls.length; k++) {
      const i = start + k;
      const html = htmls[k];
      if (html === undefined || html instanceof Error) {
        warnings.push(
          `第 ${i + 1} 题抓取失败：${html instanceof Error ? html.message : "无响应"}`,
        );
        break outer;
      }

      const q = parseFromHtml(html);
      if (!q) {
        warnings.push(`第 ${i + 1} 题没解析出内容`);
        /**
         * ⚠️⚠️ **识别学习通的「提示页」**（2026-11-29 加）。
         *
         * ## 实测
         *
         * 《大数据编程技术作业二》的答题页不是题目页，而是一个 4KB 的提示页：
         * ```html
         * <div class="ybox blankTips">…</div>
         * ```
         * 页面文字是：**「信息提示 已过时效，不能操作!」**
         *
         * 也就是说 —— **这份作业服务端已经不让答了**（老师关了提交入口 /
         * 或过了有效期），但列表页还显示「未提交 · 剩余20小时8分钟」，
         * **列表状态和服务器实际状态不一致**。
         *
         * ## 为什么必须识别
         *
         * 不识别的话，用户看到的是「AI 作答了好久都没显示完成」——
         * 以为是 App 卡住了，反复点、反复等。
         * 识别出来就能直接告诉他「这份作业已经不能做了」。
         */
        const tip = extractTipText(html);
        if (tip) {
          warnings.push(`学习通提示页：${tip}`);
        }
        break outer;
      }
      /**
       * **诊断：每轮打印 index → qid**（2026-11-13 加）。
       *
       * 用于确认「翻页失效」这个假设：若 index=0/1/2 拿到的 qid 全一样，
       * 就是服务端不认 index 参数（需要换翻页方式）。
       * ⚠️ 这里只能用 `warnings`（adapter 层拿不到 bridge 的 reportLog），
       *    最终会随 `整卷采集完成` 一起打到日志里。
       */
      /**
       * **选项明细诊断**（2026-11-29 加）。
       *
       * ## 背景
       *
       * 用户反馈「确认答案页只显示 A. B.，没有选项内容」。
       * 要区分两种情况，必须看到**采集时读到的原始选项**：
       * ① 页面 DOM 本来就没选项文字（题干+选项都在图里）→ `label` 全空是正常的
       * ② 页面 DOM 有选项文字但选择器没命中 → 解析器 bug，要改选择器
       *
       * adb 广播在 HyperOS 上被「Greezer Denial」挡了，
       * 所以把诊断挂到**采集流程本来就有的 warnings** 上 —— 那条路走 logcat。
       */
      /** `RawQuestion.options` 是可选的，采集时先兜底成空数组，避免运行时炸。 */
      const opts = q.options ?? [];
      warnings.push(
        `[collectOpts] index=${i} qid=${q.qid} 选项数=${opts.length} ` +
          opts
            .map(
              (o) =>
                `{值=${o.value} 文本="${String(o.label).slice(0, 40)}"}`,
            )
            .join(" ") +
          (opts.length === 0 ? " ⚠️一个选项都没读到" : "") +
          /**
           * **选项内容在图里**的标记（2026-11-29）。
           *
           * 页面 DOM 里只有 `<label>A.</label>` 这种占位时，
           * `parseChoiceOptions` 拿不到文本，回退成 `label = value`（或空）。
           * 这时**不是解析失败**，是**页面本来就没有文字** ——
           * 题干和选项内容全在图片里。
           */
          (opts.length > 0 &&
            opts.every(
              (o) =>
                o.label.trim() === "" ||
                (o.label.trim().length <= 2 &&
                  o.label.trim().toLowerCase() === o.value.trim().toLowerCase()),
            )
            ? " ⚠️选项内容在图里（DOM 只有占位）"
            : ""),
      );
      /**
       * **题目区域原始 HTML**（2026-11-29 诊断选项文本丢失）。
       *
       * 只截 `singleQuesId` 之后的一段（题目区），
       * 避免把整页 head/脚本带出来刷爆日志。
       */
      {
        const at = html.indexOf("singleQuesId");
        const from = at >= 0 ? at : 0;
        const seg = html.slice(from, from + 2600).replace(/\s+/g, " ");
        const parts: string[] = [];
        for (let j = 0; j < seg.length; j += 1200) {
          parts.push(`OPTHTML${Math.floor(j / 1200)}=${seg.slice(j, j + 1200)}`);
        }
        warnings.push(`[collectOptsRaw] index=${i} ` + parts.join(" ## "));
      }
      warnings.push(
        `[collect] index=${i} qid=${q.qid} type=${q.typeCode} ` +
          `stemLen=${q.stem.length} imgs=${(q.stemImages ?? []).length} hasImage=${q.hasImage}` +
          /**
           * **题干/图片都为空时把「题目区域」HTML 带出来**（2026-11-13 诊断用）。
           *
           * 直接从 `singleQuesId` 起点截，避免 dump 全是 `<head>` 看不到题目结构。
           */
          (q.stem.length === 0 && (q.stemImages ?? []).length === 0
            ? (() => {
                const at = html.indexOf("singleQuesId");
                const from = at >= 0 ? Math.max(0, at - 60) : 0;
                const seg = html.slice(from, from + 3600).replace(/\s+/g, " ");
                /**
                 * 分 3 段拼进 warnings —— 单条日志过长会被宿主截断，
                 * 分段后每段 ~1200 字符，能完整看到题目结构。
                 */
                const parts: string[] = [];
                for (let j = 0; j < seg.length; j += 1200) {
                  parts.push(`RAWP${Math.floor(j / 1200)}=${seg.slice(j, j + 1200)}`);
                }
                return " " + parts.join(" ## ");
              })()
            : ""),
      );
      if (seen.has(q.qid)) {
        // 服务端开始重复最后一题 → 说明已经到卷尾
        warnings.push(`index=${i} 返回重复 qid=${q.qid}，停止翻页`);
        break outer;
      }
      seen.add(q.qid);
      questions.push(q);
    }
  }

  if (expectedCount !== null && questions.length < expectedCount) {
    warnings.push(`只抓到 ${questions.length}/${expectedCount} 题`);
  }

  return {
    questions,
    triage: questions.map((q) =>
      triage({
        qid: q.qid,
        typeCode: q.typeCode,
        typeText: q.typeText,
        stem: q.stem,
        options: q.options,
        blanks: q.blanks,
        hasImage: q.hasImage,
        /**
         * ⚠️⚠️ **必须传 stemImages**（2026-11-13 修「15 道单选全判人工」）。
         *
         * 之前这里漏了这一行 —— `triage` 拿到 `stemImages=undefined`，
         * `hasImgs` 判为 false，于是「有图的选择题 → auto」那条新规则
         * **永远不命中**，直接跌到 `if (q.hasImage) → manual`。
         *
         * 真机证据：15 题全是 `type=0 stemLen=0 imgs=3 hasImage=true`，
         * 采集层明明拿到了 3 张图，但分流结果仍是「可自动 0 / 需人工 15」。
         *
         * 上面「单页多题」那条路径传了 stemImages，所以只有走翻页的老路径出错
         * —— 这正是难查的原因：两条路径行为不一致。
         */
        stemImages: q.stemImages,
        score: q.score,
      }),
    ),
    count: questions.length,
    expected: expectedCount,
    workRelationAnswerId,
    enc,
    encWork,
    limitSubmitTimes,
    randomOptions,
    warnings,
  };
}

/** 同源 fetch 取 HTML。 */
async function fetchHtml(url: string): Promise<string> {
  const res = await fetch(url, { credentials: "include" });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  /**
   * **记住「真正的答题页 URL」**（2026-12-17 加，修「取不到该题页面」）。
   *
   * 章节测验是从 `…/mooc-ans/api/work?api=1&workId=…` 打开的，服务端 302 到
   * `…/mooc-ans/work/doHomeWorkNew?courseId=…&workId=…&workAnswerId=…&classId=…`。
   * 采集时跟着跳转拿到的是**后者**的 HTML（有 workAnswerId 等参数），
   * 但提交时若拿**前者**（api/work）当基准去拼 `questionId/index`，
   * 服务端一律回「取不到该题页面」→ 4 题全 0 成功（真机 20:51 实测）。
   *
   * 这里把 `res.url`（跟完跳转的最终地址）记下来，提交时优先用它。
   */
  if (/\/work\/(doHomeWorkNew|doHomeWork)/.test(res.url)) {
    resolvedAnswerUrl = res.url;
  }
  return await res.text();
}

/** 采集时跟跳转后拿到的真实答题页 URL（提交要用它拼 questionId/index）。 */
let resolvedAnswerUrl = "";

/** 读真实答题页 URL（空串 = 还没采过）。 */
export function getResolvedAnswerUrl(): string {
  return resolvedAnswerUrl;
}

/**
 * 带重试的 fetch。
 *
 * 为什么要重试：实测偶发 `Failed to fetch`（移动网络抖动 / WebView 连接池瞬断）。
 * 一道题抓失败就整卷作废太浪费，所以每题重试 2 次、间隔递增。
 */
/** 抓 HTML 并顺手把 `font-cxsecret` 假字还原（映射表由字形图识别得到）。 */
export async function fetchDecoded(url: string, retries = 2): Promise<string> {
  return decodeCxText(await fetchWithRetry(url, retries));
}

async function fetchWithRetry(url: string, retries = 2): Promise<string> {
  let lastErr: unknown = null;
  for (let attempt = 0; attempt <= retries; attempt++) {
    try {
      return await fetchHtml(url);
    } catch (e) {
      lastErr = e;
      if (attempt < retries) {
        await new Promise((r) => setTimeout(r, 400 * (attempt + 1)));
      }
    }
  }
  throw lastErr instanceof Error ? lastErr : new Error(String(lastErr));
}

/**
 * 从 HTML 字符串里解析一道题。
 *
 * 用 `DOMParser` 而不是活 DOM —— 不碰当前页面，也不会触发页面的任何脚本。
 */
function parseFromHtml(html: string): AnswerPageQuestion | null {
  const doc = new DOMParser().parseFromString(html, "text/html");
  return parseAnswerPage(doc);
}

/** 从详情页 URL 里推出答题页 URL（含 index 的那部分去掉）。 */
export function deriveAnswerUrl(taskWorkUrl: string): string | null {
  const m = /\/work\/phone\/doHomeWork\?[^'"\\]+/.exec(taskWorkUrl);
  return m ? m[0] : null;
}

/** 测试专用别名（避免改动导出面）。 */
export const extractTipTextForTest = extractTipText;
