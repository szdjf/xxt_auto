/**
 * 混合任务点章节的驱动回归测试（2026-12-16）。
 *
 * 背景（真机截图）：《大学体育5》第二章第四节 = 1 个已完成视频 + 1 个未完成 PDF 文档，
 * 共 2 个任务点。自动刷课开着，界面却一直是「已暂停 6:00 / 0:00（0%）」，进度 0%。
 *
 * 根因：已完成的视频模块 iframe 还留在 DOM 里，旧代码把它当当前任务
 * （videos() 拿到它、docFinished() 被它上面的 .ans-job-finished 判成整章完成）。
 *
 * 这里用一个极小的 Fake DOM（够驱动函数用的子集）直接测 shuakeDriver 的导出函数。
 */

import { test } from "node:test";
import assert from "node:assert/strict";

import {
  docFinished,
  documentProgress,
  readSpeed,
  scrollDocument,
} from "../src/adapters/chaoxing/shuakeDriver.ts";

// ── 极简 Fake DOM ─────────────────────────────────────────────
class ClassList {
  el: FakeEl;
  constructor(el: FakeEl) {
    this.el = el;
  }
  contains(c: string): boolean {
    return this.el.cls.split(/\s+/).includes(c);
  }
}

class FakeEl {
  cls: string;
  attrs: Record<string, string>;
  kids: FakeEl[] = [];
  parent: FakeEl | null = null;
  scrollHeight = 0;
  clientHeight = 0;
  scrollTop = 0;
  contentDocument: FakeDoc | null = null;
  contentWindow: object | null = null;
  classList: ClassList;
  text = "";
  tag: string;
  id = "";

  constructor(tag: string, cls = "", attrs: Record<string, string> = {}) {
    this.tag = tag.toLowerCase();
    this.cls = cls;
    this.attrs = attrs;
    this.classList = new ClassList(this);
  }

  append(...kids: FakeEl[]): this {
    for (const k of kids) {
      k.parent = this;
      this.kids.push(k);
    }
    return this;
  }
  getAttribute(name: string): string | null {
    if (name === "class") return this.cls;
    if (name === "id") return this.id || null;
    return this.attrs[name] ?? null;
  }
  querySelectorAll(sel: string): FakeEl[] {
    return descendants(this).filter((e) => matches(e, sel));
  }
  querySelector(sel: string): FakeEl | null {
    return this.querySelectorAll(sel)[0] ?? null;
  }
  closest(sel: string): FakeEl | null {
    let cur: FakeEl | null = this;
    while (cur) {
      if (matches(cur, sel)) return cur;
      cur = cur.parent;
    }
    return null;
  }
  dispatchEvent(): boolean {
    return true;
  }
  getBoundingClientRect(): { width: number; height: number } {
    return { width: 100, height: 30 };
  }
  click(): void {
    /* noop */
  }
}

class FakeDoc {
  docEl: FakeEl;
  body: FakeEl;
  get scrollingElement(): FakeEl {
    return this.docEl;
  }
  constructor() {
    this.docEl = new FakeEl("html");
    this.body = new FakeEl("body");
    this.docEl.append(this.body);
  }
  querySelectorAll(sel: string): FakeEl[] {
    return descendants(this.docEl).filter((e) => matches(e, sel));
  }
  querySelector(sel: string): FakeEl | null {
    return this.querySelectorAll(sel)[0] ?? null;
  }
}

function descendants(root: FakeEl): FakeEl[] {
  const out: FakeEl[] = [];
  const walk = (e: FakeEl) => {
    for (const k of e.kids) {
      out.push(k);
      walk(k);
    }
  };
  walk(root);
  return out;
}

/** 选择器子集：tag / #id / .class / [attr*=v] / [attr=v]，逗号分隔。 */
function matches(el: FakeEl, sel: string): boolean {
  return sel.split(",").some((part) => matchOne(el, part.trim()));
}
function matchOne(el: FakeEl, part: string): boolean {
  let s = part;
  const attrRe = /\[([\w-]+)([*^$]?=)"?([^"\]]*)"?\]/g;
  let m: RegExpExecArray | null;
  while ((m = attrRe.exec(part))) {
    const name = m[1] as string;
    const op = m[2] ?? "";
    const val = m[3] ?? "";
    const actual = el.getAttribute(name) ?? "";
    if (op === "*=" ? !actual.includes(val) : actual !== val) return false;
  }
  s = s.replace(attrRe, "");
  const tagMatch = /^([a-zA-Z][\w-]*)/.exec(s);
  if (tagMatch && el.tag !== (tagMatch[1] as string).toLowerCase()) return false;
  const idMatch = /#([\w-]+)/.exec(s);
  if (idMatch && el.id !== idMatch[1]) return false;
  for (const cm of s.matchAll(/\.([\w-]+)/g)) {
    if (!el.classList.contains(cm[1] as string)) return false;
  }
  return true;
}

/** 建一个「已完成视频模块」的 iframe（里面 video 停在片尾 360s、duration NaN）。 */
function finishedVideoModule(): FakeEl {
  const vdoc = new FakeDoc();
  const v = new FakeEl("video");
  v.scrollHeight = 0;
  vdoc.body.append(v);
  (v as unknown as { currentTime: number; duration: number; paused: boolean; ended: boolean; readyState: number; playbackRate: number }).currentTime = 360;
  (v as unknown as { duration: number }).duration = NaN;
  (v as unknown as { paused: boolean }).paused = true;
  (v as unknown as { ended: boolean }).ended = false;
  (v as unknown as { readyState: number }).readyState = 0;
  (v as unknown as { playbackRate: number }).playbackRate = 1;

  const frame = new FakeEl("iframe", "ans-attach-online ans-insertvideo-online", {
    src: "/ananas/modules/video/index.html?jobid=1",
  });
  frame.contentDocument = vdoc;
  return new FakeEl("div", "ans-attach-ct ans-job-finished").append(frame);
}

/** 建一个「未完成 PDF 文档模块」：同源 iframe，里面有 .doc-content 可滚动。 */
function unfinishedDocModule(): { ct: FakeEl; scroller: FakeEl } {
  const ddoc = new FakeDoc();
  const scroller = new FakeEl("div", "doc-content");
  scroller.scrollHeight = 3000;
  scroller.clientHeight = 800;
  ddoc.body.append(scroller);

  const frame = new FakeEl("iframe", "ans-attach-online insertdoc-online-pdf", {
    src: "/ananas/modules/pdf/index.html?jobid=2",
  });
  frame.contentDocument = ddoc;
  return { ct: new FakeEl("div", "ans-attach-ct").append(frame), scroller };
}

function topDocWith(...kids: FakeEl[]): FakeDoc {
  const d = new FakeDoc();
  d.body.scrollHeight = 5200; // 顶层页面自己也能滚（旧代码会误滚它）
  d.body.clientHeight = 900;
  d.body.append(...kids);
  return d;
}

// ── 用例 ───────────────────────────────────────────────────────

test("混合章节：已完成视频 + 未完成文档 → 不能判整章完成", () => {
  const doc = topDocWith(finishedVideoModule(), unfinishedDocModule().ct);
  assert.equal(docFinished(doc as unknown as Document), false);
});

test("混合章节：已完成视频模块里的 video 不算当前视频 → 走文档分支", () => {
  const doc = topDocWith(finishedVideoModule(), unfinishedDocModule().ct);
  const st = readSpeed(doc as unknown as Document);
  assert.equal(st.videoCount, 0);
  assert.equal(st.isDocument, true);
});

test("混合章节：滚的是文档 iframe 里的容器，不是顶层页面", () => {
  const { ct, scroller } = unfinishedDocModule();
  const doc = topDocWith(finishedVideoModule(), ct);
  assert.equal(documentProgress(doc as unknown as Document), 0);

  assert.equal(scrollDocument(doc as unknown as Document), true);
  assert.ok(scroller.scrollTop > 0, "文档容器应被下滚");
  assert.equal(doc.body.scrollTop, 0, "顶层页面不该被滚");
  assert.ok(documentProgress(doc as unknown as Document) > 0);
});

test("混合章节：文档也完成后 → 整章完成", () => {
  const { ct } = unfinishedDocModule();
  const doc = topDocWith(finishedVideoModule(), ct);
  ct.cls = "ans-attach-ct ans-job-finished";
  assert.equal(docFinished(doc as unknown as Document), true);
});

test("单视频未完成章节：video 正常找到、不误判完成", () => {
  const vdoc = new FakeDoc();
  const v = new FakeEl("video");
  vdoc.body.append(v);
  (v as unknown as { currentTime: number; duration: number; paused: boolean; ended: boolean; readyState: number; playbackRate: number }).currentTime = 10;
  (v as unknown as { duration: number }).duration = 600;
  (v as unknown as { paused: boolean }).paused = false;
  (v as unknown as { ended: boolean }).ended = false;
  (v as unknown as { readyState: number }).readyState = 4;
  (v as unknown as { playbackRate: number }).playbackRate = 1;
  const frame = new FakeEl("iframe", "ans-attach-online ans-insertvideo-online", {
    src: "/ananas/modules/video/index.html",
  });
  frame.contentDocument = vdoc;
  const doc = topDocWith(new FakeEl("div", "ans-attach-ct").append(frame));

  assert.equal(docFinished(doc as unknown as Document), false);
  const st = readSpeed(doc as unknown as Document);
  assert.equal(st.videoCount, 1);
  assert.equal(st.isDocument, false);
  assert.equal(st.playing, true);
});

test("视频 + 章节测验(Work)：视频完成后仍算整章完成（Work 不拖后腿）", () => {
  const workFrame = new FakeEl("iframe", "ans-attach-online ans-insertwork-online", {
    src: "/ananas/modules/work/index.html",
  });
  workFrame.contentDocument = new FakeDoc();
  const workCt = new FakeEl("div", "ans-attach-ct").append(workFrame);
  const doc = topDocWith(finishedVideoModule(), workCt);
  assert.equal(docFinished(doc as unknown as Document), true);
});

test("全完成章节：所有容器都带 ans-job-finished", () => {
  const { ct } = unfinishedDocModule();
  ct.cls = "ans-attach-ct ans-job-finished";
  const doc = topDocWith(finishedVideoModule(), ct);
  const st = readSpeed(doc as unknown as Document);
  assert.equal(docFinished(doc as unknown as Document), true);
  assert.equal(st.videoCount, 0);
});