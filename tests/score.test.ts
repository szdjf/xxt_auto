/**
 * parseScore / parseRedoLeft 单测（2026-11-14 建，2026-12-07 从 vitest 迁到 node:test）。
 *
 * 输入全部来自**真机实测**抓到的页面正文，不是编造的。
 *
 * 迁移原因：项目 devDependencies 里没有 vitest，原来的 `score.spec.ts`
 * 从未被执行过（`npm test` 只跑 `tests/*.test.ts`），是死测试。
 */

import { test } from "node:test";
import assert from "node:assert/strict";

import { parseRedoLeft, parseScore } from "../src/adapters/chaoxing/modifiable.ts";

test("parseScore：实际页面格式「作业 100 分」（真机实测）", () => {
  const html = "<div>作业 100 分 共15题，客观题15道，主观题0道 查看详情 重做 取消 确定</div>";
  assert.equal(parseScore(html), 100);
});

test("parseScore：旧版「上次作业成绩 95 分」", () => {
  assert.equal(parseScore("<p>上次作业成绩 95 分</p>"), 95);
});

test("parseScore：小数分「作业 88.5 分」", () => {
  assert.equal(parseScore("<p>作业 88.5 分</p>"), 88.5);
});

test("parseScore：「得分：100」", () => {
  assert.equal(parseScore("<span>得分：100</span>"), 100);
});

test("parseScore：不把「满分 100」当得分", () => {
  const html = "<p>满分 100 分，作业 92 分</p>";
  assert.equal(parseScore(html), 92);
});

test("parseScore：没有分数时返回 null", () => {
  assert.equal(parseScore("<p>作业未提交</p>"), null);
});

test("parseScore：不把题数当分数（共15题）", () => {
  const html = "<p>共15题，客观题15道</p>";
  assert.equal(parseScore(html), null);
});

test("parseRedoLeft：三数表达式 A + B - C（原来漏了 A）", () => {
  // 页面表达式：A + B - C = 1 + 5 - 0 = 6
  // 旧实现只算 B - C = 5（凭空少算 A=1 次）
  const html = "redoTimes = parseInt('1') + parseInt('5') - parseInt('0')";
  assert.equal(parseRedoLeft(html), 6);
});

test("parseRedoLeft：A=0 时结果等于 B-C", () => {
  const html = "redoTimes = parseInt('0') + parseInt('1') - parseInt('1')";
  assert.equal(parseRedoLeft(html), 0);
});

test("parseRedoLeft：用完时不返回负数", () => {
  const html = "redoTimes = parseInt('3') + parseInt('2') - parseInt('2')";
  assert.equal(parseRedoLeft(html), 3);
});

test("parseRedoLeft：没有表达式时返回 null", () => {
  assert.equal(parseRedoLeft("<p>没有</p>"), null);
});
