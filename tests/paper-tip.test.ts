/**
 * 学习通「提示页」识别单测（2026-11-29 建，2026-12-07 从 vitest 迁到 node:test）。
 *
 * ## 背景（2026-11-29 实测）
 *
 * 《大数据编程技术作业二》的答题页不是题目页，而是学习通的提示页：
 *
 * ```html
 * <div class="ybox blankTips">… 信息提示 已过时效，不能操作! …</div>
 * ```
 *
 * 页面只有 4KB，采集结果必然是 0 题。
 * 不识别它的话，用户看到的是「AI 作答了好久都没显示完成」。
 *
 * 迁移原因：项目没有装 vitest，原 `paper-tip.spec.ts` 从未被执行过。
 */

import { test } from "node:test";
import assert from "node:assert/strict";

import { extractTipTextForTest } from "../src/adapters/chaoxing/paper.ts";

test("识别「已过时效，不能操作」提示页", () => {
  const html = `
      <html><head><title>作业</title></head><body>
        <div class="top-div"><div class="ybox blankTips">
          信息提示 已过时效，不能操作!
        </div></div>
        <script>var a=1;</script>
      </body></html>`;
  const tip = extractTipTextForTest(html);
  assert.ok(tip, "应识别出提示文字");
  assert.ok(tip.includes("已过时效"), `应包含「已过时效」，实际：${tip}`);
  assert.ok(tip.includes("不能操作"), `应包含「不能操作」，实际：${tip}`);
});

test("提示文字里不残留 script/style", () => {
  const html = `
      <html><body>
        <script>var secret = "SHOULD_NOT_LEAK";</script>
        <style>.x{color:red}</style>
        <div class="ybox blankTips">信息提示 已过时效，不能操作!</div>
      </body></html>`;
  const tip = extractTipTextForTest(html) ?? "";
  assert.ok(tip.includes("已过时效"));
  assert.ok(!tip.includes("SHOULD_NOT_LEAK"), "script 内容不能泄漏进提示文字");
  assert.ok(!tip.includes("color:red"), "style 内容不能泄漏进提示文字");
});

test("正常题目页不误判", () => {
  const html = `
      <html><body>
        <div class="TiTi1"><span class="qstem">下面哪个是正确的</span></div>
        <ul class="mark_letter">
          <li><input type="radio" name="answer215435117" value="A"><span>A.</span>正确</li>
          <li><input type="radio" name="answer215435117" value="B"><span>B.</span>错误</li>
        </ul>
      </body></html>`;
  assert.equal(extractTipTextForTest(html), null);
});

test("带 blankTips 但没有提示关键词 → 不误判", () => {
  const html = `
      <html><body><div class="ybox blankTips">
        请填写您的个人信息以继续
      </div></body></html>`;
  assert.equal(extractTipTextForTest(html), null);
});

test("空页面返回 null", () => {
  assert.equal(extractTipTextForTest(""), null);
  assert.equal(extractTipTextForTest("<html></html>"), null);
});
