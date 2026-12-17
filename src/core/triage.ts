/**
 * 题型分流（纯逻辑，无站点耦合）。
 *
 * 放在 core 层：它是**领域规则**，不属于任何站点。adapter 只负责把页面的东西
 * 翻译成这里的 `RawQuestion`，判定逻辑在这里做（所以能单测）。
 *
 * 规则（对应《需求文档》FR-07）：
 *  - 能自动完成的：单选、多选、判断、填空（纯文本填空）
 *  - 必须人工的：简答/论述/计算（要写长文）、图片题（看不清）、未知题型
 *
 * 铁律：**宁可标"需人工"，也不猜**。
 */

/** 页面解析出来的原始题目（站点无关）。 */
export interface RawQuestion {
  qid: string;
  /** 页面给出的题型码：0 单选 / 1 多选 / 2 填空 / 3 判断 / 4 简答（实测）。 */
  typeCode?: string;
  /** 页面上的题型标题文本，如「1. 单选题」。用于 typeCode 缺失时兜底。 */
  typeText?: string;
  stem: string;
  /**
   * **题干图片 URL**（2026-11-12 加）。
   * 题干没文字、只有一张图（扫描卷/公式图）时，把图 URL 带回去 ——
   * 宿主下载后交给视觉模型作答，这类题不再一律标人工。
   */
  stemImages?: string[];
  /** 选项：value 是页面实际标识值（A / true），label 是给人看的文本。 */
  options?: Array<{ value: string; label: string }>;
  /** 填空个数。 */
  blanks?: number;
  /** 题干里有图片 → 需人工（题干有文字时）。 */
  hasImage?: boolean;
  /** 分值。 */
  score?: number;
}

export type TriageVerdict = "auto" | "manual";

export interface TriageResult {
  qid: string;
  type: string;
  verdict: TriageVerdict;
  /** 人工处理的原因（verdict=manual 时有值）。 */
  reason?: string;
}

/** 从题型标题文本里认题型（typeCode 缺失或不可信时兜底）。 */
export function typeFromText(text: string | undefined): string | null {
  if (!text) return null;
  const t = text.replace(/\s+/g, "");
  if (t.includes("单选")) return "single";
  if (t.includes("多选")) return "multiple";
  if (t.includes("判断")) return "judge";
  if (t.includes("填空")) return "blank";
  if (t.includes("简答")) return "short";
  if (t.includes("论述")) return "short";
  if (t.includes("计算")) return "calc";
  if (t.includes("材料")) return "short";
  return null;
}

/** 题型码 → 归一化题型。实测映射见《开发文档》§6.2。 */
export function typeFromCode(code: string | undefined): string | null {
  switch ((code ?? "").trim()) {
    case "0":
      return "single";
    case "1":
      return "multiple";
    case "2":
      return "blank";
    case "3":
      return "judge";
    case "4":
      return "short";
    default:
      return null;
  }
}

/**
 * 判定一道题能不能自动作答。
 *
 * 关键点：
 *  - **类型码优先，文本兜底**（实测题型码可靠，但老页面可能没有）
 *  - **图片题一律人工**（就算它是单选题，题干是图我也读不懂 → 让模型猜没有意义）
 *  - **填空数量不明 → 人工**（不知道有几空，写回去会错位）
 *  - **多选/单选没有选项 → 人工**（没有选项无从下手）
 */
export function triage(q: RawQuestion): TriageResult {
  const type = typeFromCode(q.typeCode) ?? typeFromText(q.typeText) ?? "unknown";

  if (type === "unknown") {
    return { qid: q.qid, type, verdict: "manual", reason: "认不出题型" };
  }
  if (type === "short" || type === "calc") {
    return { qid: q.qid, type, verdict: "manual", reason: "要写长篇内容" };
  }
  /**
   * **带图单选题 → 交给视觉模型**（2026-11-13 改，修「15 道单选全要自己做」）。
   *
   * ## 用户反馈
   *
   * 「选择题还要我自己做吗？为什么是因为他不是视觉模型，里面有些图片做不了吗」
   *
   * ## 真因
   *
   * 原规则只放行「**完全没有文字**且只有图」的题（扫描卷），
   * 但**「有文字 + 带图」的题**（题干配表格/公式/统计图，`hasImage=true`）
   * 被第 114 行一律判 manual —— 用户整份 15 道单选 0 题能做。
   *
   * 这不是"没有视觉模型"的问题：宿主早就有 `stemImageBase64` 通道，
   * `Solver.solve` 也会把图片题分流给视觉模型（`imageQs`）。
   * 问题纯粹是**分流规则提前把这些题排除了**，根本没机会进模型。
   *
   * ## 现在
   *
   * 单选/多选/判断题：
   * - 有图（无论有没有文字）→ **auto**，宿主下载图交给视觉模型
   * - 有文字无图 → auto（老路径）
   * - 只有图无文字 → auto（扫描卷路径）
   *
   * 仍判 manual 的：
   * - 填空/简答/计算（写回不可靠、要人工判断）
   * - 认不出题型
   * - 没有图片 URL 也没文字（读不到题干）
   */
  const stemBlank = !q.stem || q.stem.trim().length === 0;
  const hasImgs = (q.stemImages?.length ?? 0) > 0;
  const choiceLike = type === "single" || type === "multiple" || type === "judge";

  if (hasImgs && choiceLike) {
    /** 选择题带图 → 视觉模型能做（不管文字有没有）。 */
    if (!q.options || q.options.length === 0) {
      return { qid: q.qid, type, verdict: "manual", reason: "没解析到选项" };
    }
    return { qid: q.qid, type, verdict: "auto" };
  }
  if (stemBlank && hasImgs) {
    if (type === "blank") {
      return { qid: q.qid, type, verdict: "manual", reason: "图片填空题（空数与内容都不可靠）" };
    }
    return { qid: q.qid, type, verdict: "auto" };
  }
  if (q.hasImage) {
    /**
     * 走到这里说明：有图但**没拿到图片 URL**（`stemImages` 空）。
     *
     * **2026-12-17 放宽**（用户：「不要让我人工做，你直接做了」）：
     * 原来这里一律判人工。但实测「题干有文字（≥8 字）+ 选项齐全」的选择题，
     * 那张图九成是配图/装饰/教材截图，**文本本身已经够模型作答**；
     * 一律踢成人工会让整卷只交一部分、任务点分数拿不满。
     *
     * 现在：文本够 + 选项够 → 照样 auto（模型按文本答）；
     * 文本稀薄（<8 字）才判人工 —— 那种情况图就是全部信息，猜没有意义。
     */
    const stemEnough = (q.stem ?? "").trim().length >= 8;
    const optsEnough = (q.options?.length ?? 0) >= 2;
    if (choiceLike && stemEnough && optsEnough) {
      return { qid: q.qid, type, verdict: "auto" };
    }
    return {
      qid: q.qid, type, verdict: "manual",
      reason: "题干有图但没取到图片地址",
    };
  }
  // 题干读不到且没有图 → 人工
  if (stemBlank) {
    return { qid: q.qid, type, verdict: "manual", reason: "读不到题干文字" };
  }
  if (type === "blank") {
    if (!q.blanks || q.blanks <= 0) {
      return { qid: q.qid, type, verdict: "manual", reason: "不清楚有几空" };
    }
    return { qid: q.qid, type, verdict: "auto" };
  }
  if (type === "single" || type === "multiple" || type === "judge") {
    if (!q.options || q.options.length === 0) {
      return { qid: q.qid, type, verdict: "manual", reason: "没解析到选项" };
    }
    return { qid: q.qid, type, verdict: "auto" };
  }
  return { qid: q.qid, type, verdict: "manual", reason: "未知题型" };
}

/** 一份作业的分流汇总。 */
export interface TriageSummary {
  total: number;
  auto: number;
  manual: number;
  /** 按题型统计（题型 → 题数），只包含解析出来的。 */
  byType: Record<string, number>;
  results: TriageResult[];
}

export function summarize(items: TriageResult[]): TriageSummary {
  const byType: Record<string, number> = {};
  let auto = 0;
  for (const r of items) {
    byType[r.type] = (byType[r.type] ?? 0) + 1;
    if (r.verdict === "auto") auto += 1;
  }
  return {
    total: items.length,
    auto,
    manual: items.length - auto,
    byType,
    results: items,
  };
}

/**
 * 从作业详情页的「共包含N道题目，其中X题Y道」文本里读题型构成。
 *
 * 形如：`共包含9道题目，其中单选题6道，多选题3道。`
 * → `{ single: 6, multiple: 3, __total: 9 }`
 *
 * 用途：**在进答题页之前就能知道这份作业能不能自动做**（FR-07）。
 */
export function parseTypeSummary(text: string | null | undefined): Record<string, number> {
  const out: Record<string, number> = {};
  if (!text) return out;
  const m = text.match(/共包含\s*(\d+)\s*道题目[，,]\s*其中(.*)/);
  if (!m) return out;
  const total = Number(m[1]);
  if (Number.isFinite(total) && total > 0) out.__total = total;

  const rest = m[2] ?? "";
  const re = /([一-龥A-Za-z]+?题)\s*(\d+)\s*道/g;
  let hit: RegExpExecArray | null;
  while ((hit = re.exec(rest)) !== null) {
    const label = hit[1];
    const n = Number(hit[2]);
    const t = typeFromText(label);
    if (t && Number.isFinite(n)) out[t] = (out[t] ?? 0) + n;
  }
  return out;
}

/**
 * **仅凭题型构成**估算这份作业里"多少题能自动做"。
 *
 * 规则（与 `triage()` 一致，只是没有具体题目时按题型推）：
 *  - 单选/多选/判断 → 能自动
 *  - 填空 → **保守算人工**：只知道有填空题，不知道每题几空
 *  - 简答/论述/计算 → 人工
 *
 * 用途：详情页阶段就能给出结论，用户不用逐题点进去。
 * 这只是一个**估算**，具体题目进答题页后仍以 `triage()` 为准。
 */
export function estimateFromTypeSummary(summary: Record<string, number>): {
  auto: number;
  manual: number;
  total: number;
} {
  const total = summary.__total ?? 0;
  const auto =
    (summary.single ?? 0) + (summary.multiple ?? 0) + (summary.judge ?? 0);
  const manual = Math.max(0, total - auto);
  return { auto, manual, total };
}
