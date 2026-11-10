/**
 * 作业列表解析（adapter 层）。
 *
 * 数据来源：`https://mooc1-api.chaoxing.com/work/stu-work`（手机版，服务端渲染 HTML）。
 * 结构与字段全部来自 **2026-11-03 真机实测**，见 `recon/m0-probe-log.md` §2：
 *
 *   ul.nav > li[data="…mtaskmsgspecial?taskrefId=…&courseId=…&clazzId=…&type=work&enc_task=…"]
 *     └ div[role=option]
 *         ├ p                     → 标题
 *         ├ span:nth-of-type(1)   → 状态（未提交 / 待批阅 / 已完成）
 *         ├ span:nth-of-type(2)   → 《课程名》（长名会被截断）
 *         ├ span.fr               → 剩余630小时26分钟
 *         └ span[aria-label]      → 全字段兜底
 *
 * 为什么用 DOM 解析而不是在原生侧写正则：我们的注入脚本跑在真实页面里，
 * `querySelectorAll` 就是最可靠的解析器，且页面改版时只需改这一个文件。
 */

/** 状态归一化。实测只有三种取值，且 **className 分不出来**，必须按文本判定。 */
export type WorkStatusKind = "todo" | "pending" | "redo" | "done" | "unknown";

export interface WorklistItem {
  index: number;
  title: string;
  /** 原始状态文本，如「未提交」。 */
  status: string;
  statusKind: WorkStatusKind;
  /** 课程名（列表页可能被截断成《Linux操...》）。 */
  course: string;
  /** 剩余时间原始文本，如「剩余630小时26分钟」；无截止时间为空串。 */
  left: string;
  /** 解析出的剩余分钟数；解析不出为 null。 */
  leftMinutes: number | null;
  taskrefId: string | null;
  courseId: string | null;
  clazzId: string | null;
  /** 32 位一次性令牌，进入作业必需（scriptcat 那个脚本没提过它）。 */
  encTask: string | null;
  /** li[data] 的完整 URL，用于后续导航。 */
  url: string | null;
  /** 无障碍标签原文（含标题/状态/课程/剩余时间）。 */
  aria: string | null;
  /**
   * 进入这份作业需要的全套参数。
   * 跳转链（实测四跳）：
   *   ① work/stu-work（本页）
   *   ② /mooc-ans/android/mtaskmsgspecial?…&vx=<vx>   ← **必须带 vx，否则报「班级id不正确」**
   *   ③ /mooc-ans/work/phone/task-work?…             （详情页）
   *   ④ /mooc-ans/work/phone/doHomeWork?…            （答题页）
   */
  ref: {
    taskrefId: string;
    courseId: string;
    clazzId: string;
    userId: string;
    encTask: string;
    /** 页面上的 vx 值（实测 "0"）。 */
    vx: string;
  } | null;
}

function normStatus(text: string): WorkStatusKind {
  const t = text.replace(/\s+/g, "");
  if (t.includes("未提交")) return "todo";
  /**
   * ⚠️ **「待重做」必须单独识别**（实测 2026-11-04）：
   *    老师把作业**打回**后，列表状态是「待重做」，详情页有
   *    「上次作业成绩 XX 分」+「打回理由：…」+「重做」按钮。
   *
   *    之前没有这一档 → 落到 `unknown` → 在总览页**混在"已交"里被漏掉**，
   *    用户以为没有可做的事，其实是可以重做的。
   */
  if (t.includes("待重做") || t.includes("重做")) return "redo";
  if (t.includes("待批阅")) return "pending";
  if (t.includes("已完成")) return "done";
  return "unknown";
}

/** 「剩余630小时26分钟」/「剩余14天」/「剩余30分钟」 → 分钟数。 */
export function parseLeftMinutes(text: string): number | null {
  if (!text) return null;
  const t = text.replace(/\s+/g, "");
  let minutes = 0;
  let matched = false;
  const day = /(\d+)天/.exec(t);
  const hour = /(\d+)小时/.exec(t);
  const min = /(\d+)分钟?/.exec(t);
  if (day) {
    minutes += Number(day[1]) * 24 * 60;
    matched = true;
  }
  if (hour) {
    minutes += Number(hour[1]) * 60;
    matched = true;
  }
  if (min) {
    minutes += Number(min[1]);
    matched = true;
  }
  return matched ? minutes : null;
}

function textOf(node: Element | null): string {
  if (!node) return "";
  const t = (node as HTMLElement).innerText ?? node.textContent ?? "";
  return t.replace(/\s+/g, " ").trim();
}

function paramsOf(url: string): Record<string, string> {
  const out: Record<string, string> = {};
  try {
    const u = new URL(url);
    u.searchParams.forEach((v, k) => {
      out[k] = v;
    });
  } catch {
    // data 不是合法 URL 时返回空表
  }
  return out;
}

/** 解析当前页面上的作业列表。页面不是列表页时返回空数组（不发请求、不报错）。 */
export function parseWorklist(doc: Document = document): WorklistItem[] {
  const nodes = doc.querySelectorAll("ul.nav > li");
  const items: WorklistItem[] = [];
  let index = 0;

  nodes.forEach((li) => {
    const opt = li.querySelector('div[role="option"]');
    if (!opt) return; // 不是作业项（列表里可能有其它行）

    const dataUrl = li.getAttribute("data") ?? "";
    const q = paramsOf(dataUrl);

    const title = textOf(opt.querySelector("p"));
    if (!title) return;

    const statusNode = opt.querySelector("span:nth-of-type(1)");
    const status = textOf(statusNode);

    const courseNode = opt.querySelector("span:nth-of-type(2)");
    const course = textOf(courseNode);

    const left = textOf(opt.querySelector(".fr"));

    const ariaNode = opt.querySelector("span[aria-label]");
    const aria = ariaNode ? ariaNode.getAttribute("aria-label") : null;

    const taskrefId = q.taskrefId ?? null;
    const courseId = q.courseId ?? null;
    const clazzId = q.clazzId ?? null;
    const userId = q.userId ?? null;
    const encTask = q.enc_task ?? null;

    // 进作业的四要素齐全才算可跳转（实测：缺任一项服务端会报错）
    const ref =
      taskrefId && courseId && clazzId && userId && encTask
        ? {
            taskrefId,
            courseId,
            clazzId,
            userId,
            encTask,
            // vx 是页面级变量，实测为 "0"；列表页 li[data] 里没有，由页面 JS 补
            vx: q.vx ?? "0",
          }
        : null;

    items.push({
      index: index++,
      title,
      status,
      statusKind: normStatus(status),
      course,
      left,
      leftMinutes: parseLeftMinutes(left),
      taskrefId,
      courseId,
      clazzId,
      encTask,
      url: dataUrl || null,
      aria: aria ? aria.slice(0, 200) : null,
      ref,
    });
  });

  return items;
}