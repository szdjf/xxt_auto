/**
 * 「交完还能不能改」的判定逻辑单测。
 * 跑法： npm test
 */

import { test } from "node:test";
import assert from "node:assert/strict";

import { classifyDetail, parseRedoLeft, buildDetailUrl } from "../src/adapters/chaoxing/modifiable.ts";

/** 详情页 HTML 片段（实测 2026-11-04 的真实结构）。 */
function detailPage(action: string, onclick = "jump()"): string {
  return `
    <p class="doneAgain"><span>待重做</span> 上次作业成绩27.3分</p>
    <div class="BtmCon">
      <p class="BtnPcon">
        <span class="fl" onclick="look(this)">查看详情</span>
        <span class="fr blueBg" onclick="${onclick}">${action}</span>
      </p>
    </div>`;
}

test("「修改答案」→ edit（用户最关心的：交完能补救）", () => {
  const r = classifyDetail(detailPage("修改答案"));
  assert.equal(r.level, "edit");
});

test("「重做」→ redo", () => {
  const r = classifyDetail(detailPage("重做"));
  assert.equal(r.level, "redo");
});

test("只有「查看详情」→ lock（锁死）", () => {
  const html = `<span class="BlueBtn" onclick="look(this)">查看详情</span>`;
  const r = classifyDetail(html);
  assert.equal(r.level, "lock");
});

test("「开始答题」→ open（还没交，随便做）", () => {
  const html = `<span class="BlueBtn" onclick="jump()">开始答题</span>`;
  const r = classifyDetail(html);
  assert.equal(r.level, "open");
});

test("「修改答案」优先于「查看详情」（两者同时存在）", () => {
  const html = `<span onclick="look(this)">查看详情</span><span onclick="jump()">修改答案</span>`;
  assert.equal(classifyDetail(html).level, "edit");
});

test("「重做」优先于「查看详情」", () => {
  const html = `<span onclick="look(this)">查看详情</span><span onclick="jump()">重做</span>`;
  assert.equal(classifyDetail(html).level, "redo");
});

test("认不出来 → unknown（不瞎猜）", () => {
  assert.equal(classifyDetail("<div>什么都不是</div>").level, "unknown");
});

test("⚠️ JS 里的 function redo() 不算「可重做」（实测踩坑）", () => {
  // 详情页**每个作业**都有这个 JS 函数定义 → 只匹配文字会把 12 份全判成可重做
  const html = `
    <script>function redo(){ var workId = "57191590"; }</script>
    <span class="BlueBtn" onclick="look(this)">查看详情</span>`;
  assert.equal(classifyDetail(html).level, "lock");
});

test("「查看详情」+ JS 里的 redo() → 仍是 lock", () => {
  const html = `
    function redo(){ var x = 1; }
    <span class="BlueBtn" onclick="look(this)">查看详情</span>`;
  assert.equal(classifyDetail(html).level, "lock");
});

test("真正的「重做」按钮 → redo（即使同时有 JS 定义）", () => {
  const html = `
    function redo(){ var x = 1; }
    <span class="fl" onclick="look(this)">查看详情</span>
    <span class="fr blueBg" onclick="jump()">重做</span>`;
  assert.equal(classifyDetail(html).level, "redo");
});

test("解析重做剩余次数", () => {
  const html = `redoTimes = parseInt('0') + parseInt('1') - parseInt('1')`;
  assert.equal(parseRedoLeft(html), 0);
});

test("解析重做剩余次数（还有 4 次）", () => {
  const html = `redoTimes = parseInt('0') + parseInt('5') - parseInt('1')`;
  assert.equal(parseRedoLeft(html), 4);
});

test("没有 redoTimes → null", () => {
  assert.equal(parseRedoLeft("<div>没有</div>"), null);
});

test("详情页 URL 拼装正确", () => {
  const url = buildDetailUrl(
    "https://mooc1-api.chaoxing.com",
    {
      taskrefId: "55377301",
      courseId: "266056900",
      clazzId: "151850451",
      userId: "348936674",
      encTask: "593efc64",
      vx: "0",
    },
    "414308353",
  );
  assert.ok(url.startsWith("https://mooc1-api.chaoxing.com/mooc-ans/work/phone/task-work?"));
  assert.ok(url.includes("taskrefId=55377301"));
  assert.ok(url.includes("enc_task=593efc64"));
  assert.ok(url.includes("cpi=414308353"));
});
