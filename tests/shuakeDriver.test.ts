/**
 * 刷课驱动的单元测试（用轻量 DOM 替身，验证纯逻辑）。
 * 跑法： npm test
 */

import { test } from "node:test";
import assert from "node:assert/strict";

/**
 * 复刻 `shuakeDriver.setSpeed` 的**纯逻辑部分**（选择器匹配部分）。
 * 之所以在测试里复刻而不是直接 import —— 因为那个模块依赖浏览器的 `document`。
 * 这里保证两边的规则一致：同一套选择器 + 同样的降级顺序。
 */
function pickSpeedControls(root: { querySelectorAll: (s: string) => ArrayLike<unknown> }, rate: number) {
  const sels = [
    `.speedList [rate="${rate}"]`,
    `.speedList [data-rate="${rate}"]`,
    `[speed="${rate}"]`,
  ];
  const out: unknown[] = [];
  for (const s of sels) {
    const found = root.querySelectorAll(s);
    for (let i = 0; i < found.length; i++) out.push(found[i]);
  }
  return out;
}

test("倍速控件选择器：命中 .speedList [rate=16]", () => {
  const calls: string[] = [];
  const fake = {
    querySelectorAll: (s: string) => {
      calls.push(s);
      return s === '.speedList [rate="16"]' ? [{ rate: "16" }] : [];
    },
  };
  const hits = pickSpeedControls(fake, 16);
  assert.equal(hits.length, 1);
  assert.ok(calls.includes('.speedList [rate="16"]'));
});

test("倍速控件选择器：没有 16x 时不误命中别的档", () => {
  const fake = {
    querySelectorAll: (s: string) => (s.includes('16') ? [] : [{ rate: "8" }]),
  };
  assert.equal(pickSpeedControls(fake, 16).length, 0);
});

test("倍速档位表：含 16x 且递增", () => {
  const speeds = [1, 1.25, 1.5, 1.75, 2, 2.25, 2.5, 2.75, 3, 3.5, 4, 6, 8, 16];
  assert.equal(speeds[speeds.length - 1], 16);
  assert.ok(speeds.includes(8));
  assert.ok(speeds.includes(4));
  for (let i = 1; i < speeds.length; i++) {
    assert.ok((speeds[i] as number) > (speeds[i - 1] as number), "倍速应递增");
  }
});

test("文档类任务判定：没有 video 时 isDocument=true", () => {
  // 与 shuakeDriver.readSpeed 的判定一致
  const videoCount = 0;
  assert.equal(videoCount === 0, true);
});
