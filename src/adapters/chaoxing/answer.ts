/**
 * 学习通答题页解析（adapter 层）。
 *
 * 所有 selector 均来自 **2026-11-03 真机实测**（见《开发文档》§18.4），不是猜的：
 *  - 题目容器：`div.singleQuesId[data]`（`data` = 题目 id）
 *  - 题型标题：`h2.titType`（文本形如「1. 单选题」）
 *  - 题干：`.ans-cc.timuStyle`
 *  - **选择/判断题选项**：`span.choose[orichoice]`（选择题）/ `span.check[data]`（判断题）
 *  - 填空：`.blankList` 内的 `blankInp`，空数在 `blankNum{qid}`
 *  - 答案字段：`answer{qid}` / `type{qid}` / `score{qid}`
 *
 * ⚠️ 答题页是**一题一页**，所以这里一次只能解析出一道题。
 *    要拿整卷必须"暂存当前题 → 翻到下一题"，那是 M3 的事。
 */

import type { RawQuestion } from "../../core/triage";

export interface AnswerPageQuestion extends RawQuestion {
  /**
   * 页面上的答案字段名（写回时用）。
   *
   * ⚠️ **可能不止一个**（实测 2026-11-04）：填空题是 `answer{qid}1`、`answer{qid}2` ……
   * 每个空一个字段（后缀是**空序号，从 1 开始**），而 `answer{qid}`（无后缀）**根本不存在**。
   * 之前只认 `answer{qid}` → 填空题的答案**一条都写不进去**（用户反馈"填空题全是空"）。
   *
   * 单选/判断/多选都是**一个**字段：
   * - 多选：`answers{qid}`（**两个 s**）
   * - 单选/判断：`answer{qid}`
   */
  answerFields: string[];
  /** 题型码字段名。 */
  typeField: string;
  /** 该题在整卷里的序号（页面 index 字段）。 */
  index: number;
  /** 页面上的作答状态（是否已作答）。 */
  answered: boolean;
  /** 作答记录 id（提交必需）。 */
  workRelationAnswerId: string | null;
  /** 页面级令牌。 */
  enc: string | null;
  /** 作业级令牌。 */
  encWork: string | null;
  /** 提交次数上限。 */
  limitSubmitTimes: string | null;
  /** 选项是否乱序（true 时显示顺序≠提交值，必须按文本定位）。 */
  randomOptions: boolean;
}

/** 从表单里取某个 hidden input 的值。 */
function hiddenValue(doc: Document, id: string): string | null {
  const el = doc.getElementById(id) as HTMLInputElement | null;
  if (!el) return null;
  const v = (el.value ?? "").trim();
  return v.length > 0 ? v : null;
}

/**
 * 取表单里 name 形如 `answer405691362` 的字段值。
 *
 * ⚠️ **必须同时查 `textarea`**（实测 2026-11-04）：
 *    填空题的答案框是 `<textarea name="answer{qid}1">`（带 `display:none`），
 *    不是 `<input>`。只查 input → 字段"不存在" → 空数判断失效。
 */
function fieldValue(doc: Document, name: string): string | null {
  const input = doc.querySelector(`input[name="${name}"]`) as HTMLInputElement | null;
  if (input) {
    const v = (input.value ?? "").trim();
    return v.length > 0 ? v : null;
  }
  const ta = doc.querySelector(`textarea[name="${name}"]`) as HTMLTextAreaElement | null;
  if (ta) {
    const v = (ta.value ?? "").trim();
    return v.length > 0 ? v : null;
  }
  return null;
}

/**
 * 字段**是否存在**（不管有没有值）。
 *
 * 填空题的 textarea 可能存在但值为空 —— 判断"字段存不存在"要用这个，不能用 fieldValue。
 */
function fieldExists(doc: Document, name: string): boolean {
  return (
    doc.querySelector(`input[name="${name}"]`) !== null ||
    doc.querySelector(`textarea[name="${name}"]`) !== null
  );
}

function textOf(node: Element | null | undefined): string {
  if (!node) return "";
  const t = (node as HTMLElement).innerText ?? node.textContent ?? "";
  return t.replace(/\s+/g, " ").trim();
}

/** 判断题选项：`span.check[data]` 的 data 是 true/false。 */
function parseJudgeOptions(container: Element): Array<{ value: string; label: string }> {
  const out: Array<{ value: string; label: string }> = [];
  container
    .querySelectorAll<HTMLElement>("div.clearfix.Answer, div.Answer")
    .forEach((row) => {
      const check = row.querySelector<HTMLElement>("span.check[data]");
      if (!check) return;
      const value = (check.getAttribute("data") ?? "").trim();
      if (!value) return;
      // 选项文本在同行的 <p> 里
      const label = textOf(row.querySelector("p")) || check.getAttribute("aria-label") || value;
      out.push({ value, label: label.replace(/^[AB]\.\s*/, "") });
    });
  return out;
}

/**
 * 选择题选项。
 *
 * ⚠️ **单选和多选的 class 不一样**（实测 2026-11-03）：
 *  - 单选：`<span data="answer{qid}" class="choose"    orichoice="A">`
 *  - 多选：`<span data="{qid}"        class="dxcheck"  orichoice="A">`
 * 所以两个都要查，只查 `span.choose` 会把多选题的选项**全漏掉**。
 *
 * 选项文本在同级的 `div.centerSpan`（id = A/B/C/D）；多选每项后面还有一个
 * `div#redioContent{A}`（音频题用，不影响选项值）。
 */
function parseChoiceOptions(container: Element): Array<{ value: string; label: string }> {
  const out: Array<{ value: string; label: string }> = [];
  /**
   * ⚠️ **2026-11-12 放宽**：之前只认 `span.choose / span.dxcheck`，页面变体
   *    （别的标签带 orichoice）会解析出 0 个选项 → 整题被误标"需人工"。
   *    改成任意带 `orichoice` 属性的元素（值语义相同，是安全的超集）。
   */
  container.querySelectorAll<HTMLElement>("[orichoice]").forEach((el) => {
    const value = (el.getAttribute("orichoice") ?? "").trim();
    if (!value) return;
    // 选项文本在相邻的 div.centerSpan（id = A/B/C/D）
    const sibling = el.parentElement?.querySelector<HTMLElement>("div.centerSpan");
    const aria = el.getAttribute("aria-label") ?? "";
    // aria 形如「选项A.SMTP」→ 取点号后的文本
    const ariaText = aria.includes(".") ? aria.slice(aria.indexOf(".") + 1) : "";
    const label = textOf(sibling) || ariaText || value;
    out.push({ value, label: label.replace(/已选择$/, "") });
  });
  /**
   * **章节测验新版结构**（2026-12-17 加，修「4 题可自动 0」）。
   *
   * ```html
   * <ul class="Zy_ulTop w-top fl">
   *   <li qid="405981497" qtype="0" onclick="addChoice(this)">
   *     <label class="fl before"><span class="num_option" data="A">A</span></label>
   *     <a class="fl after">19世纪40年代</a>
   *   </li>
   * ```
   *
   * 这种页面**没有 `orichoice`**，老解析拿到 0 个选项 → triage 判「没有选项 → 人工」。
   */
  if (out.length === 0) {
    /**
     * **兜底也要认 `li[qid]`**（2026-12-17 加）。
     *
     * 真机马原 1.1 章测：3 题里偏偏有 1 题解析到 0 个选项 → 整题被判「需人工」，
     * 整卷只交 2 题（`可自动 2 / 需人工 1（single×1）`）。
     * 这类页面的选项文本有两个来源，缺一个就会掉：
     *  - `a.fl.after` 的正文（首选）
     *  - `li[aria-label="A 否认人的意识存在的自然唯物主义选择"]`（`a` 为空时唯一来源）
     * 所以：先按 `ul.Zy_ulTop > li`，没命中再按 `li[qid]`，文本取不到就从 aria-label 剥。
     */
    let lis = Array.from(container.querySelectorAll<HTMLElement>("ul.Zy_ulTop > li"));
    if (lis.length === 0) lis = Array.from(container.querySelectorAll<HTMLElement>("li[qid]"));
    lis.forEach((li) => {
      /**
       * **多选题的序号 span 叫 `.num_option_dx`**（2026-12-17 真机实测）。
       *
       * 单选：`<span class="num_option choice405981313" data="A">`
       * 多选：`<span class="num_option_dx choice405981314" data="A">`
       *
       * 只认 `.num_option` 时多选题**整题 0 选项** → triage 判「没解析到选项 → 需人工」，
       * 整卷 3 题只能交 2 题（日志：`分流明细 qid=405981314 type=multiple 选项=0 → manual`）。
       */
      const key = (
        li.querySelector(".num_option, .num_option_dx")?.getAttribute("data") ?? ""
      ).trim();
      let txt = textOf(li.querySelector("a.after") ?? li.querySelector(".after"));
      /** aria-label 形如「A 是各种物质形态的共性选择」→ 去掉字母和尾字。 */
      const aria = (li.getAttribute("aria-label") ?? "").trim();
      if (!txt && aria) txt = aria.replace(/^[A-Za-z][\s.、:：]*/, "").replace(/选择$/, "").trim();
      /** 序号拿不到时，从 aria-label 的首字母兜底（A/B/C/D）。 */
      const letter = key || (aria.match(/^([A-Za-z])/) ?? [])[1] || "";
      if (letter && txt) out.push({ value: letter.toUpperCase(), label: txt.replace(/已选择$/, "").trim() });
    });
  }
  return out;
}

/**
 * 填空题的空数。
 *
 * ⚠️ 实测（2026-11-03）：**不要数 DOM 里的输入框**——页面里 `.blankList` 下的
 * `blankInp` 元素数为 0，但真实空数是 1。权威来源是隐藏字段 `blankNum{qid}`，
 * 它的值形如 `"1,"`（**带逗号**，多空时形如 `"1,2,"`）。
 * 所以：优先读字段，字段读不到再退回数 DOM。
 */
function parseBlankCount(doc: Document, qid: string, container: Element): number {
  const raw = fieldValue(doc, `blankNum${qid}`);
  if (raw) {
    // "1," → 1；"1,2," → 2；也可能是单个数字
    const parts = raw.split(",").map((s) => s.trim()).filter((s) => s.length > 0);
    const nums = parts.map(Number).filter((n) => Number.isFinite(n) && n > 0);
    if (nums.length > 0) return nums.length;
    // 形如 "3" 时直接当空数
    const single = Number(raw);
    if (Number.isFinite(single) && single > 0) return single;
  }
  // 兜底：数 DOM
  const list = container.querySelector(".blankList");
  if (list) {
    const inputs = list.querySelectorAll<HTMLElement>(".blankInp, input.inp, input[type=text]");
    if (inputs.length > 0) return inputs.length;
  }
  /**
   * 再兜底（2026-11-12 加）：数隐藏字段 `answer{qid}1..10`。
   * 填空题每个空一个字段，这是服务端给的权威结构 —— 前两个信号都缺失时
   * （老页面 blankNum 没渲染、DOM 输入框懒加载），按字段数出空数，
   * 否则整题会被误标"不清楚有几空 → 人工"。
   */
  let counted = 0;
  for (let n = 1; n <= 10; n++) {
    if (fieldValue(doc, `answer${qid}${n}`) !== null) counted = n;
    else break;
  }
  return counted;
}

/**
 * 读出题目容器里的选项（供提交时把"选项文本"翻译回"选项字母"）。
 *
 * 导出给提交流程用 —— 编码多选答案时必须知道"哪个文本对应哪个字母"。
 */
export function readOptions(container: Element): Array<{ value: string; label: string }> {
  const opts = parseChoiceOptions(container);
  if (opts.length === 0) return parseJudgeOptions(container);
  return opts;
}

/**
 * 解析答题页当前这一道题。
 *
 * 返回 null 表示这一页不是答题页（或还没渲染完）。
 */
export function parseAnswerPage(
  doc: Document = document,
  /** 可选：指定解析哪个容器（多题同页时用）。不传则取第一个。 */
  target?: HTMLElement,
): AnswerPageQuestion | null {
  const container = target ?? doc.querySelector<HTMLElement>("div.singleQuesId[data]");
  if (!container) return null;

  const qid = (container.getAttribute("data") ?? "").trim();
  if (!qid) return null;

  /**
   * 题型标题：「1. 单选题」。
   *
   * ⚠️ **2026-12-17 补第三套页面结构**（章节测验 `doHomeWorkNew` 新版）：
   *
   * ```html
   * <div class="Zy_TItle clearfix">
   *   <i class="fl">1</i>                                  <!-- 这里是题号，不是题型！ -->
   *   <div class="clearfix font-cxsecret fontLabel">
   *     <span class="newZy_TItle">【单选题】</span>马克思主义产生于（）。
   *   </div>
   * </div>
   * ```
   *
   * 原来只认 `h2.titType`，而这里 `.fl` 放的是题号 → `typeFromText("1")`
   * 认不出题型 → triage 全判 unknown → 「4 题可自动 0」。
   */
  const flText = textOf(container.querySelector(".Zy_TItle .fl"));
  const typeText =
    textOf(container.querySelector("h2.titType")) ||
    textOf(container.querySelector(".newZy_TItle")) ||
    /** 老页面确实把「【单选题】」放在 `.fl` 里 —— 只有带【】才采信。 */
    (/【[^】]{0,10}】/.test(flText) ? flText : "") ||
    undefined;

  // 题干：优先带 aria-label 的那个（更贴近可视题干）
  const stemNode =
    container.querySelector<HTMLElement>(".ans-cc.timuStyle") ??
    container.querySelector<HTMLElement>(".fontLabel.workWrap") ??
    /** 2026-12-17：章节测验新版把题干放在 `.Zy_TItle` 里的 `.fontLabel`。 */
    container.querySelector<HTMLElement>(".Zy_TItle .fontLabel") ??
    container.querySelector<HTMLElement>(".Zy_TItle .font-cxsecret");
  /** 题干里常带「【单选题】」前缀，去掉再交给模型，免得它把题型当题意。 */
  const stem = textOf(stemNode).replace(/^【[^】]{0,10}】\s*/, "").trim();

  /**
   * 题干里有图片 → 需人工。
   *
   * ⚠️ **2026-11-12 放宽**（修「分流准确率低」）：之前只要题干容器里有
   *    任何 `<img>` 就标人工 —— 实测大量题干带小图标/表情/装饰图，
   *    纯文本可答题被误杀成"需人工"。
   *    现在：只有 ① 题干没文字只有图，或 ② 存在大图（宽 ≥120 且无 alt，
   *    通常是题图/公式图）才判图片题；小图标不影响判定。
   */
  const imgEls = [
    ...Array.from(stemNode?.querySelectorAll("img") ?? []),
    ...Array.from(container.querySelectorAll("img.ans-ued-img")),
  ];
  const hasBigImg = imgEls.some((el) => {
    const img = el as HTMLImageElement;
    const w = img.naturalWidth || img.width || 0;
    const alt = (el.getAttribute("alt") ?? "").trim();
    return w >= 120 && alt.length === 0;
  });
  const hasImage = hasBigImg || (imgEls.length > 0 && stem.trim().length === 0);

  /**
   * **题干图片 URL**（2026-11-12 加）：题干没文字只有图时，
   * 把图的绝对 URL 带回去（宿主下载 → 视觉模型作答）。最多 3 张。
   */
  const stemImages = imgEls
    .map((el) => (el as HTMLImageElement).getAttribute("src") ?? "")
    .filter((s) => s.length > 0)
    .slice(0, 3)
    .map((s) => {
      try {
        return new URL(s, location.href).href;
      } catch {
        return s;
      }
    });

  // 题型码
  const typeCode =
    fieldValue(doc, `type${qid}`) ??
    /** 2026-12-17：章节测验新版没有 `type{qid}` 隐藏域，题型码挂在选项 `li[qtype]` 上。 */
    (container.querySelector("[qtype]")?.getAttribute("qtype") ?? null) ??
    "";

  // 选项：先按选择题找，再按判断题找
  let options = parseChoiceOptions(container);
  if (options.length === 0) options = parseJudgeOptions(container);

  const blanks = parseBlankCount(doc, qid, container);

  /**
   * 答案字段名 —— ⚠️ 三种情况（实测 2026-11-04）：
   *
   * | 题型 | 字段 |
   * |---|---|
   * | 多选 | `answers{qid}`（**两个 s**） |
   * | 单选 / 判断 | `answer{qid}` |
   * | **填空** | **`answer{qid}1` … `answer{qid}{n}`**（每个空一个，后缀是空序号） |
   *
   * 填空题**没有** `answer{qid}` 这个字段 —— 所以不能按"存在就用"的逻辑取，
   * 必须**按空数生成**。
   */
  let answerFields: string[];
  if (blanks > 0) {
    // 填空：按空数生成 answer{qid}1..n
    answerFields = Array.from({ length: blanks }, (_, i) => `answer${qid}${i + 1}`);
    // 兜底：页面里若只有部分字段存在，用实际存在的那些
    const exists = answerFields.filter((f) => fieldExists(doc, f));
    if (exists.length > 0) answerFields = exists;
  } else if (fieldExists(doc, `answers${qid}`)) {
    answerFields = [`answers${qid}`];
  } else if (container.querySelector('li[qtype="1"]') && fieldExists(doc, `answercheck${qid}`)) {
    /**
     * **多选题的答案域叫 `answercheck{qid}`**（2026-12-17 真机实测）。
     *
     * 选项 span 上挂着 `name="answercheck405981314"`，而 `answer{qid}` 是另一份空域。
     * 之前只认 `answer{qid}` → 多选题答案写错地方，服务端自然不给分。
     */
    answerFields = [`answercheck${qid}`];
  } else {
    answerFields = [`answer${qid}`];
  }

  const scoreRaw = fieldValue(doc, `score${qid}`);
  const score = scoreRaw ? Number(scoreRaw) : undefined;

  const indexRaw = hiddenValue(doc, "index");
  const answeredRaw = answerFields.some((f) => fieldValue(doc, f) !== null);
  const answered =
    !!answeredRaw ||
    !!container.querySelector("span.check.checked") ||
    !!container.querySelector(".dxchecked") ||
    !!container.querySelector(".check_answer");

  return {
    qid,
    typeCode,
    typeText,
    stem,
    stemImages,
    options,
    blanks: blanks > 0 ? blanks : undefined,
    hasImage,
    score: Number.isFinite(score) ? score : undefined,
    answerFields,
    typeField: `type${qid}`,
    index: indexRaw ? Number(indexRaw) : 0,
    answered,    workRelationAnswerId: hiddenValue(doc, "workRelationAnswerId"),
    enc: hiddenValue(doc, "enc"),
    encWork: hiddenValue(doc, "encWork"),
    limitSubmitTimes: hiddenValue(doc, "limitWorkSubmitTimes"),
    randomOptions: (hiddenValue(doc, "randomOptions") ?? "false") === "true",
  };
}

/**
 * 解析作业详情页（task-work）上的题型构成文本。
 * 形如「共包含9道题目，其中单选题6道，多选题3道。」
 */
export function parseTypeSummaryText(doc: Document = document): string | null {
  const body = doc.body?.innerText ?? "";
  const m = body.match(/共包含[^。]{0,80}。?/);
  return m ? m[0].trim() : null;
}


/**
 * **一次解析页面上所有题目**（2026-11-13 加，修「整卷只采到 1 题」）。
 *
 * ## 背景
 *
 * 新版测验骨架（`div.singleQuesId[data]`）在某些作业里会把**整卷题目一次性
 * 渲染进同一个 HTML**（尤其 `doHomeWork` 直接返回时）。
 *
 * 而老采集逻辑是「按 index 翻页、每题发一次请求」：
 * 第 2 次带 `index=1` 请求，服务端仍返回同一题 → `qid` 重复 →
 * `break` → **整卷只采到 1 题** → 宿主 `paperQuestions` 只有 1 条 →
 * 扫描报「没采到题目」、题型分流算不出东西。
 *
 * ## 现在
 *
 * 先看当前文档里有几个 `div.singleQuesId[data]`：
 * - ≥2 个 → 直接全部解析（零额外请求，最准）
 * - 1 个 → 交给老的翻页逻辑
 */
export function parseAllQuestionsOnPage(doc: Document = document): AnswerPageQuestion[] {
  let containers: HTMLElement[] = [];
  try {
    containers = Array.from(
      doc.querySelectorAll<HTMLElement>("div.singleQuesId[data]"),
    );
  } catch {
    return [];
  }
  if (containers.length === 0) return [];

  const out: AnswerPageQuestion[] = [];
  const seen = new Set<string>();
  for (const c of containers) {
    const q = parseAnswerPage(doc, c);
    if (!q) continue;
    if (seen.has(q.qid)) continue;
    seen.add(q.qid);
    out.push(q);
  }
  return out;
}
