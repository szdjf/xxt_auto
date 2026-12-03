/**
 * 题型分流与题型构成解析的单元测试（纯逻辑，不依赖浏览器）。
 * 跑法： npm test
 */

import { test } from "node:test";
import assert from "node:assert/strict";

import {
  triage,
  summarize,
  typeFromCode,
  typeFromText,
  parseTypeSummary,
  estimateFromTypeSummary,
} from "../src/core/triage.ts";

test("题型码映射（实测映射表）", () => {
  assert.equal(typeFromCode("0"), "single");
  assert.equal(typeFromCode("1"), "multiple");
  assert.equal(typeFromCode("2"), "blank");
  assert.equal(typeFromCode("3"), "judge");
  assert.equal(typeFromCode("4"), "short");
  assert.equal(typeFromCode("99"), null);
  assert.equal(typeFromCode(undefined), null);
});

test("题型标题兜底", () => {
  assert.equal(typeFromText("1. 单选题"), "single");
  assert.equal(typeFromText("2. 多选题"), "multiple");
  assert.equal(typeFromText("3. 判断题"), "judge");
  assert.equal(typeFromText("4. 填空题"), "blank");
  assert.equal(typeFromText("5. 简答题"), "short");
  assert.equal(typeFromText("6. 论述题"), "short");
  assert.equal(typeFromText("7. 计算题"), "calc");
  assert.equal(typeFromText("材料分析题"), "short");
  assert.equal(typeFromText("什么鬼"), null);
});

test("单选/多选/判断 有选项 → 自动", () => {
  const opts = [{ value: "A", label: "SMTP" }];
  assert.equal(triage({ qid: "1", typeCode: "0", stem: "x", options: opts }).verdict, "auto");
  assert.equal(triage({ qid: "2", typeCode: "1", stem: "x", options: opts }).verdict, "auto");
  assert.equal(triage({ qid: "3", typeCode: "3", stem: "x", options: opts }).verdict, "auto");
});

test("选择题没有选项 → 人工（原因写清）", () => {
  const r = triage({ qid: "1", typeCode: "0", stem: "x", options: [] });
  assert.equal(r.verdict, "manual");
  assert.equal(r.reason, "没解析到选项");
});

test("填空有空数 → 自动；空数不明 → 人工", () => {
  assert.equal(triage({ qid: "1", typeCode: "2", stem: "x", blanks: 3 }).verdict, "auto");
  const r = triage({ qid: "2", typeCode: "2", stem: "x" });
  assert.equal(r.verdict, "manual");
  assert.equal(r.reason, "不清楚有几空");
});

test("简答/论述/计算 → 人工（要写长篇）", () => {
  for (const code of ["4"]) {
    const r = triage({ qid: "1", typeCode: code, stem: "x" });
    assert.equal(r.verdict, "manual");
    assert.equal(r.reason, "要写长篇内容");
  }
  const calc = triage({ qid: "2", typeText: "计算题", stem: "x" });
  assert.equal(calc.verdict, "manual");
});

test("图片题 → 人工（哪怕它是单选）", () => {
  const r = triage({
    qid: "1",
    typeCode: "0",
    stem: "看图",
    options: [{ value: "A", label: "x" }],
    hasImage: true,
  });
  assert.equal(r.verdict, "manual");
  /**
   * ⚠️ 文案在 2026-11-13 改过（`triage.ts` 第 152 行），当时测试没同步。
   * 现在是「题干有图但没取到图片地址」——比旧的「题干里有图片」更具体，
   * 能区分「有图但没抓到地址」和「纯图片题」。
   */
  assert.equal(r.reason, "题干有图但没取到图片地址");
});

test("题干读不到（纯图片题）→ 人工", () => {
  // 实测：判断题第一题的题干就是一张图，文本为空
  const r = triage({
    qid: "1",
    typeCode: "3",
    stem: "",
    options: [{ value: "true", label: "对" }],
  });
  assert.equal(r.verdict, "manual");
  assert.equal(r.reason, "读不到题干文字");
});

test("认不出的题型 → 人工（不猜）", () => {
  const r = triage({ qid: "1", typeCode: "", stem: "x" });
  assert.equal(r.verdict, "manual");
  assert.equal(r.reason, "认不出题型");
  assert.equal(r.type, "unknown");
});

test("题型码优先于标题文本", () => {
  // 码说单选，文本说简答 → 以码为准
  const r = triage({
    qid: "1",
    typeCode: "0",
    typeText: "1. 简答题",
    stem: "x",
    options: [{ value: "A", label: "x" }],
  });
  assert.equal(r.type, "single");
  assert.equal(r.verdict, "auto");
});

test("summarize 汇总自动/人工与题型分布", () => {
  const s = summarize([
    triage({ qid: "1", typeCode: "0", stem: "x", options: [{ value: "A", label: "y" }] }),
    triage({ qid: "2", typeCode: "0", stem: "x", options: [{ value: "A", label: "y" }] }),
    triage({ qid: "3", typeCode: "3", stem: "x", options: [{ value: "true", label: "对" }] }),
    triage({ qid: "4", typeCode: "4", stem: "x" }),
    triage({ qid: "5", typeCode: "9", stem: "x" }),
  ]);
  assert.equal(s.total, 5);
  assert.equal(s.auto, 3);
  assert.equal(s.manual, 2);
  assert.equal(s.byType.single, 2);
  assert.equal(s.byType.judge, 1);
  assert.equal(s.byType.short, 1);
  assert.equal(s.byType.unknown, 1);
});

test("题型构成文本解析（实测两种样本）", () => {
  const a = parseTypeSummary("共包含9道题目，其中单选题6道，多选题3道。");
  assert.equal(a.single, 6);
  assert.equal(a.multiple, 3);
  assert.equal(a.__total, 9);

  const b = parseTypeSummary("共包含1道题目，其中简答题1道。");
  assert.equal(b.short, 1);
  assert.equal(b.__total, 1);

  const c = parseTypeSummary("共包含11道题目，其中单选题6道，填空题1道，填空题1道，简答题3道。");
  assert.equal(c.single, 6);
  assert.equal(c.short, 3);
  assert.equal(c.__total, 11);
});

test("题型构成文本解析失败返回空", () => {
  assert.deepEqual(parseTypeSummary(null), {});
  assert.deepEqual(parseTypeSummary("没有这段话"), {});
});

test("估算分流：只凭题型构成算 auto/manual", () => {
  // 6 单选 + 3 多选 = 9 题全可自动
  const a = estimateFromTypeSummary(parseTypeSummary("共包含9道题目，其中单选题6道，多选题3道。"));
  assert.deepEqual(a, { auto: 9, manual: 0, total: 9 });

  // 6 单选 + 2 填空 + 3 简答 = 11 题 → 填空按保守算人工
  const b = estimateFromTypeSummary(
    parseTypeSummary("共包含11道题目，其中单选题6道，填空题1道，填空题1道，简答题3道。"),
  );
  assert.equal(b.auto, 6);
  assert.equal(b.manual, 5);
  assert.equal(b.total, 11);

  // 3 判断 + 2 计算
  const c = estimateFromTypeSummary(parseTypeSummary("共包含5道题目，其中判断题3道，计算题2道。"));
  assert.equal(c.auto, 3);
  assert.equal(c.manual, 2);
});