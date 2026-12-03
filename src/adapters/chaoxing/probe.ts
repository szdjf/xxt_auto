/**
 * 学习通页面探针（adapter 层，唯一允许出现站点耦合的地方之一）。
 *
 * 目的：在拿到真实抓包快照之前，先用**真实浏览器环境**回答《考察报告》§f 里最关键的几条：
 *   这一页是哪一页？用的是三套 DOM 骨架中的哪一套？有没有混淆字体？
 * 等价于把 docs/04-M0抓包清单.md 的动作 B5 做成自动上报版本。
 *
 * ⚠️ 下表中所有 selector 均【待验证】：三套骨架来自三个互相独立的参考实现，
 *    出处见 docs/03-考察报告.md §b.3。请勿把这里的命中数当成"已确认"。
 *
 * 例外：作业列表页（`work/stu-work`）的结构已由 **2026-11-03 真机实测**确认，
 * 其解析在 `./worklist.ts`，并且只在列表页调用。
 */

import { parseWorklist, type WorklistItem } from "./worklist";
import { parseAnswerPage, parseTypeSummaryText, type AnswerPageQuestion } from "./answer";
import { summarize, triage, parseTypeSummary, estimateFromTypeSummary, type TriageSummary } from "../../core/triage";

/** adapter 的题目结构 → core 的分流输入。 */
function triageOne(q: AnswerPageQuestion) {
  return triage({
    qid: q.qid,
    typeCode: q.typeCode,
    typeText: q.typeText,
    stem: q.stem,
    options: q.options,
    blanks: q.blanks,
    hasImage: q.hasImage,
    /** ⚠️ 必须传 stemImages：缺了 hasImgs 恒为 false，带图选择题会跌到「有图但没取到地址」人工分支。 */
    stemImages: q.stemImages,
    score: q.score,
  });
}

export type PageKind =
  | "login"
  | "home"
  | "homework-list"
  | "homework-detail"
  | "homework-answer"
  | "quiz-answer"
  | "course"
  | "other";

/** 候选 selector 表。键名会原样上报，方便和学习通页面对照。 */
export const CANDIDATE_SELECTORS: Readonly<Record<string, string>> = {
  "题目容器.旧版作业": "div.TiMu",
  "题目容器.新版作业": "div.TiMu.newTiMu",
  "题目容器.新版测验": "div.singleQuesId",
  "题型头.旧版": ".Cy_TItle1",
  "题型头.新版": ".newZy_TItle",
  "题干.旧版": "h3.mark_name.colorDeep.fontLabel",
  "题干.容器版": ".Zy_TItle, .fontLabel",
  "选项.列表项": ".Zy_ulTop > li, ul.Zy_ulBottom > li, ul.Zy_ulTk > li",
  "选项.aria": "div.answerBg",
  "选项.data单选": "span.num_option",
  "选项.data多选": "span.num_option_dx",
  "填空.输入框": "input.inp",
  "填空.富文本": "textarea[id^=answer]",
  "填空.空位": ".blankItemDiv",
  "列表容器.全局作业": "ul.nav > li",
  "列表容器.全局作业[带data]": "ul.nav > li[data]",
  "列表容器.课程内作业": "li.lookLi",
  "已选标记": "span.check_answer, span.check_answer_dx",
  "iframe.内容框": "#frame_content",
};

/** 页面隐藏字段：它们是"能不能作答/怎么作答"的锚点，值得逐页记录。 */
export const HIDDEN_INPUT_IDS: readonly string[] = [
  // 登录页：自绘登录（v1.2）依赖这两个一次性令牌，必须实测确认还在
  "uuid",
  "enc",
  // 作业/测验页
  "workLibraryId",
  "workRelationId",
  "workEnc",
  "randomOptions",
  "totalQuestionNum",
  "workAnswerId",
  "enc_work",
  "standardEnc",
  "paperId",
];

export interface ProbeFlags {
  /** 页面是否注入 font-cxsecret 混淆字体（决定 M2 要不要做字形还原）。 */
  cxsecretFont: boolean;
  /** 是否存在 UEditor（简答/填空的富文本编辑器）。 */
  ueditor: boolean;
  /** 是否存在 jQuery（老页面的实现特征）。 */
  jquery: boolean;
}

export interface ProbeSamples {
  /** 列表页第一个作业项的 outerHTML（用来验证 "li[data] + div[role=option] + p/span/.fr" 这套结构）。 */
  firstListItemHtml: string | null;
  /** 第一个题目容器的 outerHTML（用来定版三套骨架里到底用哪一套）。 */
  firstQuestionHtml: string | null;
}

export interface ProbeResult {
  url: string;
  title: string;
  pageKind: PageKind;
  /** 探测出的 DOM 骨架代次；三套都没命中时为 "none"。 */
  skeleton: string;
  counts: Record<string, number>;
  ids: Record<string, string | null>;
  flags: ProbeFlags;
  /** 第一道题的题干预览（用来判断有没有被混淆字体搞成乱码）。 */
  stemSample: string | null;
  /** 探测到的题目条数（取三套骨架里命中数最大的那个）。 */
  itemCount: number;
  /** 关键 DOM 片段样本（截断），供定版 selector 用。 */
  samples: ProbeSamples;
  /** 仅当本页是作业列表页时存在：解析好的作业列表（原生侧直接渲染，无需再写 HTML 解析）。 */
  worklist?: WorklistItem[];
  /** 仅当本页是答题页时存在：当前这一道题的解析结果。 */
  question?: AnswerPageQuestion;
  /** 仅当本页是答题页时存在：该题的题型分流判定。 */
  triage?: TriageSummary;
  /** 仅当本页是作业详情页时存在：题型构成原文（如「共包含9道题目，其中单选题6道，多选题3道。」）。 */
  typeSummaryText?: string;
  /** 详情页阶段的估算分流（仅凭题型构成，没有具体题目时用）。 */
  triageEstimate?: { auto: number; manual: number; total: number };
}

function classifyByUrl(url: string): PageKind {
  let u: URL;
  try {
    u = new URL(url);
  } catch {
    return "other";
  }
  const host = u.hostname;
  const path = u.pathname;

  if (host.startsWith("passport2") || path.includes("/login") || host === "passport.chaoxing.com") {
    return "login";
  }
  if (path.includes("stu-work") || path.includes("getAllWork") || path.includes("work/list")) {
    return "homework-list";
  }
  // 作业详情页（task-work）：只显示题型构成与「开始答题」入口
  if (path.includes("/work/phone/task-work") || path.includes("/work/task-work")) {
    return "homework-detail";
  }
  if (path.includes("doHomeWorkNew") || path.includes("doHomeWork") || path.includes("mworkspecial")) {
    return "homework-answer";
  }
  /**
   * ⚠️ **自测用的本地模拟页**（`recon/cdp/local-srv.mjs` 的 /fake-homework.html）。
   * 它模拟学习通答题页的 DOM，用来在**没有可提交的作业**时验证
   * 「采集 → AI 作答 → 编码 → 提交」整条链路。
   *
   * 判据是**页面骨架**（`.singleQuesId` + 选项），所以只在真的长成答题页时才命中。
   */
  if (path.includes("fake-homework")) {
    return "homework-answer";
  }
  if (path.includes("/ananas/modules/work/") || path.includes("mooc-ans/api/work")) {
    return "quiz-answer";
  }
  if (path.includes("studentstudy") || path.includes("mycourse")) {
    return "course";
  }
  if (host.startsWith("i.") || path.includes("/space/index")) {
    return "home";
  }
  return "other";
}

/** 三套骨架的"代次"判定：谁命中数最多算谁。 */
function detectSkeleton(counts: Record<string, number>): { skeleton: string; itemCount: number } {
  const candidates: Array<{ name: string; key: string }> = [
    { name: "旧版作业(.TiMu)", key: "题目容器.旧版作业" },
    { name: "新版作业(.TiMu.newTiMu)", key: "题目容器.新版作业" },
    { name: "新版测验(.singleQuesId)", key: "题目容器.新版测验" },
  ];
  let best = { skeleton: "none", itemCount: 0 };
  for (const c of candidates) {
    const n = counts[c.key] ?? 0;
    if (n > best.itemCount) best = { skeleton: c.name, itemCount: n };
  }
  return best;
}

function textOf(node: Element | null): string | null {
  if (!node) return null;
  const t = (node as HTMLElement).innerText ?? node.textContent ?? "";
  const trimmed = t.replace(/\s+/g, " ").trim();
  return trimmed.length > 0 ? trimmed.slice(0, 200) : null;
}

/** 对当前页面做一次只读探测。不修改页面、不派发事件、不发请求。 */
export function probeDocument(doc: Document = document, url: string = location.href): ProbeResult {
  const counts: Record<string, number> = {};
  for (const [label, selector] of Object.entries(CANDIDATE_SELECTORS)) {
    try {
      counts[label] = doc.querySelectorAll(selector).length;
    } catch {
      counts[label] = -1;
    }
  }

  const ids: Record<string, string | null> = {};
  for (const id of HIDDEN_INPUT_IDS) {
    const el = doc.getElementById(id) as HTMLInputElement | null;
    if (el === null) {
      ids[id] = null;
    } else if (typeof el.value === "string" && el.value.length > 0) {
      // 只记录"是否存在与非空"，不记录真实值（可能是一次性令牌）
      ids[id] = `<${el.value.length} chars>`;
    } else {
      ids[id] = "<empty>";
    }
  }

  const headStyles = Array.from(doc.querySelectorAll("style"))
    .map((s) => s.textContent ?? "")
    .join(" ");

  const anyWin = window as unknown as { UE?: unknown; $?: unknown };
  const { skeleton, itemCount } = detectSkeleton(counts);
  const pageKind = classifyByUrl(url);

  const stemNode =
    doc.querySelector("h3.mark_name.colorDeep.fontLabel") ??
    doc.querySelector(".newZy_TItle") ??
    doc.querySelector(".Zy_TItle");

  // 关键 DOM 片段：用来给 selector 定版（截断，避免日志爆掉）
  const listItem =
    doc.querySelector("ul.nav > li[data]") ?? doc.querySelector("ul.nav > li");
  const questionItem =
    doc.querySelector("div.TiMu.newTiMu") ??
    doc.querySelector("div.singleQuesId") ??
    doc.querySelector("div.TiMu");

  const result: ProbeResult = {
    url,
    title: doc.title,
    pageKind,
    skeleton,
    counts,
    ids,
    flags: {
      cxsecretFont: headStyles.includes("font-cxsecret"),
      ueditor: typeof anyWin.UE !== "undefined",
      jquery: typeof anyWin.$ !== "undefined",
    },
    stemSample: textOf(stemNode),
    itemCount,
    samples: {
      firstListItemHtml: listItem ? listItem.outerHTML.slice(0, 1600) : null,
      firstQuestionHtml: questionItem ? questionItem.outerHTML.slice(0, 2200) : null,
    },
  };

  // 列表页附带解析好的作业列表，原生侧可直接渲染（不用再写一套 HTML 解析）
  if (pageKind === "homework-list") {
    try {
      result.worklist = parseWorklist(doc);
    } catch {
      // 解析失败不影响探针本身
    }
  }

  // 作业详情页：题型构成文本 + 估算分流
  if (pageKind === "homework-detail") {
    try {
      const t = parseTypeSummaryText(doc);
      if (t) {
        result.typeSummaryText = t;
        const summary = parseTypeSummary(t);
        const est = estimateFromTypeSummary(summary);
        result.triage = summarize(
          Object.entries(summary)
            .filter(([k]) => k !== "__total")
            .map(([type]) => ({
              qid: type,
              type,
              verdict: (type === "single" || type === "multiple" || type === "judge")
                ? ("auto" as const)
                : ("manual" as const),
              reason: type === "blank" ? "填空题要逐题确认空数" : undefined,
            })),
        );
        result.triageEstimate = est;
      }
    } catch {
      // ignore
    }
  }

  // 答题页：解析当前这一题 + 题型分流（自动/人工）
  if (pageKind === "homework-answer" || pageKind === "quiz-answer") {
    try {
      const q = parseAnswerPage(doc);
      if (q) {
        result.question = q;
        result.triage = summarize([triageOne(q)]);
      }
    } catch {
      // 解析失败不影响探针本身
    }
  }

  return result;
}
