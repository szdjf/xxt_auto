/**
 * 「这份作业交完还能不能改」—— 探测详情页动作。
 *
 * 背景（用户需求，2026-11-04）：
 * > 「这个可不可以修改答案能不能也显示到每个作业上面，到时候我能知道要不要让ai全权负责，
 * >  他写得不好就算我交了也有挽回的余地」
 *
 * 学习通的详情页（`/work/phone/task-work`）上有一个动作按钮，决定了交分之后能不能补救：
 *
 * | 按钮 | onclick | 含义 |
 * |---|---|---|
 * | 开始答题 / 去做 | jump() | 还没交，随便做 |
 * | **修改答案** | jump() | **已提交但能改** ← 用户要的 |
 * | 重做 | jump() | 能重做（但有次数限制） |
 * | 查看详情 | look(this) | 锁死，改不了 |
 *
 * ⚠️ **列表页拿不到这个信息**（实测：整页 HTML 里没有「修改答案」字样），
 *    必须逐份请求详情页。所以这个探测是**独立的一条命令**，由宿主在列表加载后触发。
 *
 * ⚠️ **代价**：38 份作业 = 38 个请求。所以用**并发 4** + **逐个上报**（不等全部完成）。
 */

export interface ModifiableProbe {
  /** taskrefId（列表项的唯��标识）。 */
  taskrefId: string;
  /**
   * 能不能改：
   *  - `edit` = 有「修改答案」按钮（交完能补救）
   *  - `redo` = 有「重做」按钮（但可能次数用完）
   *  - `lock` = 只能看详情（改不了）
   *  - `open` = 还没交（未提交，随便做）
   *  - `unknown` = 没探测到
   */
  level: "edit" | "redo" | "lock" | "open" | "unknown";
  /** 「重做」还能用几次（只有 level==redo 时有意义）。 */
  redoLeft: number | null;
  score?: number | null;
  /** 探测用的详情页状态文本（调试用）。 */
  detailStatus?: string;
}

const DETAIL_PATH = "/mooc-ans/work/phone/task-work";

/** 构造详情页 URL。 */
export function buildDetailUrl(
  origin: string,
  ref: {
    taskrefId: string;
    courseId: string;
    clazzId: string;
    userId: string;
    encTask: string;
    vx?: string;
  },
  cpi: string,
): string {
  const q = new URLSearchParams({
    taskrefId: ref.taskrefId,
    courseId: ref.courseId,
    classId: ref.clazzId,
    userId: ref.userId,
    role: "",
    source: "0",
    enc_task: ref.encTask,
    cpi,
    vx: ref.vx ?? "0",
    fromGroup: "0",
  });
  return `${origin}${DETAIL_PATH}?${q.toString()}`;
}

/**
 * 从详情页 HTML 里判断动作等级。
 *
 * 判据（实测 2026-11-04，38 份作业全量扫描）：
 *  - 有「修改答案」 → `edit`
 *  - 有「重做」     → `redo`（并解析剩余次数）
 *  - 有「查看详情」 → `lock`
 *  - 都没有         → `open`（未提交，详情页是「开始答题」）
 *
 * ⚠️ **必须匹配"按钮元素"，不能只匹配文字**（实测踩坑）：
 *    详情页的 JS 里**每个作业都有 `function redo(){...}` 定义**，
 *    只用 `/重做/.test(html)` 会把 12 份作业全判成"可重做"（实际只有 1 份）。
 *    所以要匹配 `<span ... onclick="...">重做</span>` 这种**带 onclick 的可点元素**。
 */
export function classifyDetail(html: string): {
  level: ModifiableProbe["level"];
  redoLeft: number | null;
  /** 上次成绩（详情页「上次作业成绩 XX 分」），低分筛选用。没有则 null。 */
  score: number | null;
} {
  // 提取所有带 onclick 的动作按钮的文字
  const actionTexts = extractActionTexts(html);

  // ① 「修改答案」最优先（用户最关心的）
  if (actionTexts.includes("修改答案")) {
    return { level: "edit", redoLeft: parseRedoLeft(html), score: parseScore(html) };
  }
  // ② 「重做」按钮
  if (actionTexts.includes("重做")) {
    return { level: "redo", redoLeft: parseRedoLeft(html), score: parseScore(html) };
  }
  // ③ 「查看详情」= 锁死
  if (actionTexts.includes("查看详情")) {
    return { level: "lock", redoLeft: parseRedoLeft(html), score: parseScore(html) };
  }
  // ④ 都没匹配 → 大概率是未提交（详情页是「开始答题」）
  if (actionTexts.includes("开始答题") || actionTexts.includes("去答题") ||
      actionTexts.includes("开始作答") || actionTexts.includes("继续答题")) {
    return { level: "open", redoLeft: null, score: parseScore(html) };
  }
  return { level: "unknown", redoLeft: parseRedoLeft(html), score: parseScore(html) };
}

/**
 * 提取详情页里**带 onclick 的动作按钮**的文字。
 *
 * 页面上的按钮长这样：
 * ```html
 * <span class="fl" onclick="look(this)">查看详情</span>
 * <span class="fr blueBg" onclick="jump()">重做</span>
 * ```
 * 只看这类元素 —— 避开 JS 函数定义里的同名字符串。
 */
export function extractActionTexts(html: string): string[] {
  const out: string[] = [];
  // 带 onclick 的 span / a / button
  const re = /<(span|a|button)[^>]*\bonclick="[^"]*"[^>]*>([\s\S]{0,40}?)<\/\1>/gi;
  let m: RegExpExecArray | null;
  while ((m = re.exec(html)) !== null) {
    const txt = (m[2] ?? "").replace(/<[^>]+>/g, "").replace(/\s+/g, " ").trim();
    if (txt) out.push(txt);
  }
  return out;
}

/**
 * 解析「还能重做几次」。
 *
 * 页面里的 JS 是：
 * ```js
 * redoTimes = parseInt('0') + parseInt('1') - parseInt('1')
 * ```
 * 三个数分别是「已用 / 上限 / 本次已用」，结果 = 上限 - 已用。
 */
/**
 * 上次成绩（2026-11-14 加，低分筛选用）。
 * 详情页文案：「上次作业成绩 XX 分」—— 分数只在这里有，列表页没有。
 */
/**
 * 从详情页 HTML 里解析「上次成绩」。
 *
 * ## 为什么不能只认一种写法（2026-11-14 修）
 *
 * 用户反馈：「我有一个做完是满分 100 呀，你查不到分数吗？」
 * —— 说明实际页面**不只是**「上次作业成绩 XX 分」这一种写法。
 *
 * 学习通不同版本/不同作业类型的成绩展示差异很大：
 * - `上次作业成绩 100 分`（旧版）
 * - `成绩：100`（新版）
 * - `得分：100` / `得分 100 分`
 * - `100 分`（纯数字 + 分）
 * - `成绩 100.5`
 *
 * ## 多模式按优先级尝试
 *
 * 从「最具体」到「最泛」，命中即返回，避免把无关数字（题号、时间）当分数。
 */
export function parseScore(html: string): number | null {
  /** 去掉标签和多余空白，统一成纯文本再匹配（HTML 里常有 <span> 夹在中间）。 */
  const text = html
    .replace(/<script[\s\S]*?<\/script>/gi, " ")
    .replace(/<style[\s\S]*?<\/style>/gi, " ")
    .replace(/<[^>]+>/g, " ")
    .replace(/&nbsp;/g, " ")
    .replace(/\s+/g, " ");

  const PATTERNS: RegExp[] = [
    /** ① 最明确：上次作业成绩 100 分 */
    /上次作业成绩\s*[:：]?\s*(\d+(?:\.\d+)?)/,
    /**
     * ② ⚠️⚠️ **实际页面就是这个格式**（2026-11-14 真机实测确认）。
     *
     * 抓到的正文：
     * ```
     * 作业 100 分 共15题，客观题15道，主观题0道 查看详情 重做 取消 确定
     * ```
     *
     * 是「作业 **100 分**」——注意「作业」和数字之间有空格，
     * 数字后面跟「分」。之前的所有模式都没覆盖这个写法，所以全返回 null。
     */
    /作业\s*(\d+(?:\.\d+)?)\s*分/,
    /** ③ 我的成绩 / 本次成绩 / 作业成绩 100 分 */
    /(?:本次|我的|作业)?成绩\s*[:：]?\s*(\d+(?:\.\d+)?)\s*分?/,
    /** ④ 得分：100 */
    /得分\s*[:：]?\s*(\d+(?:\.\d+)?)/,
    /** ⑤ 分数：100 */
    /分数\s*[:：]?\s*(\d+(?:\.\d+)?)/,
    /** ⑥ 兜底：纯「100 分」（放在最后，避免误抓题数） */
    /(?:^|\s)(\d+(?:\.\d+)?)\s*分(?:\s|$|，|,)/,
  ];

  for (const p of PATTERNS) {
    const m = p.exec(text);
    if (!m) continue;
    const v = Number(m[1]);
    /**
     * ⚠️ **排除「满分」上下文**（2026-11-14）。
     *
     * 页面里常同时出现「满分 100 分」和「作业 100 分」，
     * 但兜底模式可能先命中「满分 100」。这里检查命中位置前 8 个字里
     * 是否有「满分」，有就跳过（满分不是得分）。
     */
    const before = text.slice(Math.max(0, (m.index ?? 0) - 8), m.index ?? 0);
    if (before.includes("满分")) continue;
    /** 合理范围：0~150（兼容 100 分制 + 少量超分场景）。 */
    if (Number.isFinite(v) && v >= 0 && v <= 150) return v;
  }
  return null;
}

/**
 * 调试用：把页面里所有含「成绩/得分/分数」的片段打出来，
 * 方便定位新写法（`parseScore` 返回 null 时用）。
 */
export function debugScoreFragments(html: string): string[] {
  const text = html
    .replace(/<script[\s\S]*?<\/script>/gi, " ")
    .replace(/<style[\s\S]*?<\/style>/gi, " ")
    .replace(/<[^>]+>/g, " ")
    .replace(/&nbsp;/g, " ")
    .replace(/\s+/g, " ");
  const out: string[] = [];
  for (const kw of ["成绩", "得分", "分数", "满分"]) {
    let idx = 0;
    while (out.length < 12) {
      const at = text.indexOf(kw, idx);
      if (at < 0) break;
      out.push(text.slice(Math.max(0, at - 20), Math.min(text.length, at + 40)).trim());
      idx = at + kw.length;
    }
  }
  return out;
}

export function parseRedoLeft(html: string): number | null {
  const m = /redoTimes\s*=\s*parseInt\('(\d+)'\)\s*\+\s*parseInt\('(\d+)'\)\s*-\s*parseInt\('(\d+)'\)/.exec(html);
  if (!m) return null;
  /**
   * ⚠️⚠️ **必须算完整表达式 `A + B - C`**（2026-11-14 修「重做次数识别不对」）。
   *
   * ## 页面的真实 JS
   * ```js
   * redoTimes = parseInt('0') + parseInt('1') - parseInt('1')
   * ```
   *
   * ## 原来的 bug
   *
   * 只取了后两个数算 `B - C`，**把第一个数 A 丢了**。
   * A 是「之前已经重做过几次」，一旦非 0，结果就错：
   * - 页面实际值：`A + B - C`
   * - 我们算的：  `B - C`
   * - 差值正是 A —— 用户看到的「可重做 N 次」凭空多出 A 次
   *
   * ## 现在
   *
   * 直接按页面表达式求值 `A + B - C`，和浏览器里算出来的完全一致。
   */
  const a = parseInt(m[1] ?? "0", 10) || 0;
  const b = parseInt(m[2] ?? "0", 10) || 0;
  const c = parseInt(m[3] ?? "0", 10) || 0;
  return Math.max(0, a + b - c);
}
