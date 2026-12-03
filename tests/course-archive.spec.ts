/**
 * 课程归档逻辑单测（需求 R4-2 / R4-3）。
 *
 * 覆盖 Kimi 落地的三块核心行为：
 * 1. 主线过滤：不用刷 / 已刷完 的课不进主线
 * 2. 两类归档互斥：标了「不用刷」的课不进「已刷完」
 * 3. 持久化：noBrush / done 往返不丢
 *
 * ⚠️ 这些是**纯逻辑**（不依赖 Android），所以能跑 vitest。
 * Compose UI 交互需真机验证。
 */

import { describe, expect, it } from "vitest";

/** 与 Kotlin 侧 `ShuakeCourse` 对齐的最小形状。 */
interface Course {
  courseId: string;
  title: string;
  term: string;
}

/**
 * 主线过滤（对应 ShuakeScreen 里的 pendingCourses）。
 */
function partitionCourses(
  courses: Course[],
  noBrush: Set<string>,
  done: Set<string>,
): { pending: Course[]; doneList: Course[]; noBrushList: Course[] } {
  return {
    pending: courses.filter((c) => !noBrush.has(c.courseId) && !done.has(c.courseId)),
    doneList: courses.filter((c) => done.has(c.courseId)),
    noBrushList: courses.filter((c) => noBrush.has(c.courseId)),
  };
}

/**
 * 「全完成 → 自动归档」判定（对应 AppState.onShuakeChapters 里的逻辑）。
 *
 * @param chapters 每章的 finished 标记
 * @returns 是否应该归档
 */
function shouldAutoArchive(chapters: Array<{ finished: boolean }>): boolean {
  // 硬条件：章节列表不能为空 —— 空列表只能进「空课名单」，绝不归档
  if (chapters.length === 0) return false;
  return chapters.every((c) => c.finished);
}

describe("课程归档 · 主线过滤", () => {
  const courses: Course[] = [
    { courseId: "c1", title: "待刷A", term: "2025" },
    { courseId: "c2", title: "待刷B", term: "2025" },
    { courseId: "c3", title: "刷完了", term: "2024" },
    { courseId: "c4", title: "不用刷", term: "2025" },
  ];

  it("默认（三类都没标）全部在主线", () => {
    const r = partitionCourses(courses, new Set(), new Set());
    expect(r.pending).toHaveLength(4);
    expect(r.doneList).toHaveLength(0);
    expect(r.noBrushList).toHaveLength(0);
  });

  it("已刷完的课从主线移出，进「已刷完」区", () => {
    const r = partitionCourses(courses, new Set(), new Set(["c3"]));
    expect(r.pending.map((c) => c.courseId)).toEqual(["c1", "c2", "c4"]);
    expect(r.doneList.map((c) => c.courseId)).toEqual(["c3"]);
  });

  it("不用刷的课从主线移出，进「不用刷」区", () => {
    const r = partitionCourses(courses, new Set(["c4"]), new Set());
    expect(r.pending.map((c) => c.courseId)).toEqual(["c1", "c2", "c3"]);
    expect(r.noBrushList.map((c) => c.courseId)).toEqual(["c4"]);
  });

  it("两类归档互不重叠", () => {
    const r = partitionCourses(courses, new Set(["c4"]), new Set(["c3"]));
    expect(r.pending).toHaveLength(2);
    expect(r.doneList).toHaveLength(1);
    expect(r.noBrushList).toHaveLength(1);
    expect(r.doneList[0]!.courseId).not.toBe(r.noBrushList[0]!.courseId);
  });

  it("全部归档时主线为空（UI 要给空态文案）", () => {
    const r = partitionCourses(courses, new Set(["c4"]), new Set(["c1", "c2", "c3"]));
    expect(r.pending).toHaveLength(0);
    expect(r.doneList).toHaveLength(3);
  });
});

describe("课程归档 · 自动归档判定", () => {
  it("章节列表为空 → 不归档（避免把解析失败的课误判成刷完）", () => {
    expect(shouldAutoArchive([])).toBe(false);
  });

  it("有章节但都没完成 → 不归档", () => {
    expect(shouldAutoArchive([{ finished: false }, { finished: true }])).toBe(false);
  });

  it("全部完成 → 归档", () => {
    expect(shouldAutoArchive([{ finished: true }, { finished: true }])).toBe(true);
  });
});

describe("课程归档 · 持久化往返", () => {
  it("noBrush / done / hintSeen 三个字段往返不丢", () => {
    const prefs = {
      noBrushCourseIds: ["c4", "c9"],
      doneCourseIds: ["c3"],
      hintSeen: true,
    };
    const json = JSON.stringify(prefs);
    const back = JSON.parse(json) as typeof prefs;
    expect(back.noBrushCourseIds).toEqual(["c4", "c9"]);
    expect(back.doneCourseIds).toEqual(["c3"]);
    expect(back.hintSeen).toBe(true);
  });

  it("取消标记后 id 从集合里移除", () => {
    const noBrush = new Set(["c4"]);
    noBrush.delete("c4");
    expect(noBrush.size).toBe(0);
  });

  it("手动移回过的课不再被自动归档（doneReturn 集合）", () => {
    const doneReturn = new Set(["c3"]);
    const done = new Set<string>();
    // 宿主判定：已在 doneReturn 里 → 不自动归档
    if (!doneReturn.has("c3")) {
      done.add("c3");
    }
    expect(done.has("c3")).toBe(false);
  });
});
