/**
 * 登录页 hidden input 解析单测。
 *
 * 背景（2026-11-04 实测发现的真 bug）：
 * 学习通登录页把 value 放在 id 前面：
 *   <input type="hidden" value="08cc82ea..." id="uuid"/>
 * 旧正则要求 id 在前 → 永远匹配不到 → 自绘登录静默失败。
 */
import { test } from "node:test";
import assert from "node:assert/strict";

/** 与 LoginClient.hiddenValue 同逻辑的 JS 版（用于回归验证）。 */
function hiddenValue(html: string, id: string): string | null {
  const tagRe = new RegExp(`<input\\b[^>]*\\bid="${id}"[^>]*>`);
  const tag = tagRe.exec(html)?.[0] ?? null;
  if (!tag) return null;
  return new RegExp(`\\bvalue="([^"]*)"`).exec(tag)?.[1] ?? null;
}

/** 2026-11-04 从 passport2.chaoxing.com/login 抓到的真实片段。 */
const REAL_PAGE = `
  <input type="hidden" id="pcxxtpage" name="pcxxtpage" value="0"/>
  <input type="hidden" id="needVcode" name="needVcode" value=""/>
  <input type="hidden" value="08cc82eac40a4777a6ddfbef881c90bc" id="uuid"/>
  <input type="hidden" value="effd7eb0a1de063ee36c02c8289e2b89" id="enc"/>
  <input type="hidden" value="" id="QRCodeTip"/>`;

test("真实页面：能取到 uuid（value 在 id 前）", () => {
  assert.equal(hiddenValue(REAL_PAGE, "uuid"), "08cc82eac40a4777a6ddfbef881c90bc");
});

test("真实页面：能取到 enc（value 在 id 前）", () => {
  assert.equal(hiddenValue(REAL_PAGE, "enc"), "effd7eb0a1de063ee36c02c8289e2b89");
});

test("旧写法（id 在前）也要兼容", () => {
  assert.equal(
    hiddenValue(`<input id="uuid" value="abc123"/>`, "uuid"),
    "abc123",
  );
});

test("属性带 name/type 等干扰项也不影响", () => {
  assert.equal(
    hiddenValue(`<input type="hidden" name="x" value="v1" class="c" id="enc"/>`, "enc"),
    "v1",
  );
});

test("不存在的 id 返回 null（不误取别的 input）", () => {
  assert.equal(hiddenValue(REAL_PAGE, "not-exist"), null);
});

test("id 是另一个 id 的子串时不能误匹配", () => {
  // 用 \b + 完整引号，避免 id="uuid" 命中 id="uuid2"
  assert.equal(hiddenValue(`<input value="wrong" id="uuid2"/>`, "uuid"), null);
});

test("⚠️ 旧正则会漏掉 value 在前的页面（记录这个坑）", () => {
  const oldRe = /id="uuid"[^>]*value="([^"]*)"/;
  assert.equal(oldRe.exec(REAL_PAGE)?.[1] ?? null, null);
});
