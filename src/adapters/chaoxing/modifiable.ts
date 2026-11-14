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
export function parseScore(html: string): number | null {
  const m = /上次作业成绩\s*(\d+(?:\.\d+)?)\s*分/.exec(html);
  if (!m) return null;
  const v = Number(m[1]);
  return Number.isFinite(v) ? v : null;
}

export function parseRedoLeft(html: string): number | null {
  const m = /redoTimes\s*=\s*parseInt\('(\d+)'\)\s*\+\s*parseInt\('(\d+)'\)\s*-\s*parseInt\('(\d+)'\)/.exec(html);
  if (!m) return null;
  const limit = parseInt(m[2] ?? "0", 10);
  const used = parseInt(m[3] ?? "0", 10);
  return Math.max(0, limit - used);
}
