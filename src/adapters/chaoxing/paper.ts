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

import { parseAnswerPage, type AnswerPageQuestion } from "./answer";
import { triage, type TriageResult } from "../../core/triage";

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
  const firstHtml = await fetchWithRetry(answerBaseUrl);
  const enc = hiddenFromHtml(firstHtml, "enc");
  const encWork = hiddenFromHtml(firstHtml, "encWork");
  const workRelationAnswerId = hiddenFromHtml(firstHtml, "workRelationAnswerId");
  const limitSubmitTimes = hiddenFromHtml(firstHtml, "limitWorkSubmitTimes");
  const randomOptions = (hiddenFromHtml(firstHtml, "randomOptions") ?? "false") === "true";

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

  for (let i = 0; i < total; i++) {
    let html: string;
    try {
      /**
       * ⚠️ **每一题都要显式带 index（包括第 0 题）**。
       *
       * 原因（实测踩过）：不带 `index` 的请求，服务端会返回**"上次访问到的那一题"**
       * （服务端会记住位置）。我们反复调试后停在第 7 题，于是第 0 次请求拿到了
       * 第 7 题 → 后面 index=1 拿到第 2 题 → **整卷错位，第 7 题重复 → 提前结束**。
       *
       * 所以第 0 题也走 `makeUrl(0)`，保证从第 1 题开始、顺序严格对齐。
       */
      html = await fetchWithRetry(makeUrl(i));
    } catch (e) {
      warnings.push(`第 ${i + 1} 题抓取失败：${e instanceof Error ? e.message : String(e)}`);
      break;
    }

    const q = parseFromHtml(html);
    if (!q) {
      warnings.push(`第 ${i + 1} 题没解析出内容`);
      break;
    }
    if (seen.has(q.qid)) {
      // 服务端开始重复最后一题 → 说明已经到卷尾
      break;
    }
    seen.add(q.qid);
    questions.push(q);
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
  return await res.text();
}

/**
 * 带重试的 fetch。
 *
 * 为什么要重试：实测偶发 `Failed to fetch`（移动网络抖动 / WebView 连接池瞬断）。
 * 一道题抓失败就整卷作废太浪费，所以每题重试 2 次、间隔递增。
 */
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
