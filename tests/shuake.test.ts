/**
 * 刷课逻辑的单元测试。
 * 跑法： npm test
 */

import { test } from "node:test";
import assert from "node:assert/strict";

import {
  parseCourseList,
  parseChapterTree,
  parseTaskCards,
  parseJobId,
  isAutoable,
  SPEED_OPTIONS,
  DEFAULT_SPEED,
} from "../src/adapters/chaoxing/shuake.ts";

const COURSE_HTML = `
<html><body>
  <div class="course-list" id="courseList">
    <div class="course clearfix learnCourse stu_158647418" info="158647418_414308353" id="c_268738219">
      <div class="course-cover">
        <input type="hidden" class="clazzId" name="clazzId" value="158647418"/>
        <input type="hidden" class="courseId" name="courseId" value="268738219"/>
        <input type="hidden" class="curPersonId" value="414308353"/>
      </div>
      <div class="course-info">
        <h3 class="inlineBlock">
          <a class="color1" href="https://mooc1.chaoxing.com/visit/stucoursemiddle?courseid=268738219&clazzid=158647418&cpi=414308353&ismooc2=1">
            <span class="course-name overHidden2" style="word-break: break-all;" title="机器学习">机器学习</span>
          </a>
        </h3>
      </div>
    </div>
    <div class="course clearfix learnCourse stu_151295872" id="c_265837809">
      <div class="course-cover">
        <input type="hidden" class="clazzId" name="clazzId" value="151295872"/>
        <input type="hidden" class="courseId" name="courseId" value="265837809"/>
      </div>
      <div class="course-info">
        <h3><a href="https://mooc1.chaoxing.com/visit/stucoursemiddle?courseid=265837809&clazzid=151295872&cpi=414308353&x=1">
          <span class="course-name overHidden2" title="离散数学">离散数学</span>
        </a></h3>
      </div>
    </div>
  </div>
</body></html>`;

test("解析课程列表", () => {
  const cs = parseCourseList(COURSE_HTML);
  assert.equal(cs.length, 2);
  const c0 = cs[0];
  assert.ok(c0);
  assert.equal(c0.courseId, "268738219");
  assert.equal(c0.clazzId, "158647418");
  assert.equal(c0.cpi, "414308353");
  assert.equal(c0.title, "机器学习");
  /**
   * href 是课程的真实入口 URL（2026-11-06 加）。
   * 实测只有它带齐正确的 cpi + enc，用它请求才能拿到章节。
   */
  assert.equal(
    c0.href,
    "https://mooc1.chaoxing.com/visit/stucoursemiddle?courseid=268738219&clazzid=158647418&cpi=414308353&ismooc2=1",
  );
  /** raw 是该课程的列表块原文（诊断用）。 */
  assert.ok(c0.raw.includes("268738219"));
  assert.equal(cs[1]?.title, "离散数学");
});

const TREE_HTML = `
<html><body>
  <input id="courseId" value="265837809">
  <input id="clazzId" value="151295872">
  <input id="cpi" value="414308353">
  <input id="enc" value="f66378fa31dac7ccfb2cfae6233ad906">
  <div class="chapter_item" id="">
    <div class="catalog_name newCatalog_name"><a class="clicktitle"><span title="第一单元">第一单元</span></a></div>
  </div>
  <div class="chapter_item" id="cur1210560267" title="第一课时">
    <div class="catalog_name newCatalog_name"><a class="clicktitle"><span class="catalog_sbar">1.1</span> 第一课时 </a></div>
  </div>
  <div class="chapter_item" id="cur1210560268" title="第二课时">
    <div class="catalog_name newCatalog_name"><a class="clicktitle"><span class="catalog_sbar">1.2</span> 第二课时 </a></div>
  </div>
</body></html>`;

test("解析章节树 + 课程级 enc", () => {
  const t = parseChapterTree(TREE_HTML);
  assert.equal(t.enc, "f66378fa31dac7ccfb2cfae6233ad906");
  assert.equal(t.courseId, "265837809");
  assert.equal(t.clazzId, "151295872");
  assert.equal(t.cpi, "414308353");
  assert.equal(t.chapters.length, 2);
  assert.equal(t.chapters[0]?.chapterId, "1210560267");
  assert.equal(t.chapters[0]?.title, "第一课时");
  assert.equal(t.chapters[0]?.index, "1.1");
  assert.equal(t.chapters[0]?.unit, "第一单元");
  assert.equal(t.chapters[1]?.index, "1.2");
});

const CARD_HTML = `
<html><body>
  <div class="job ans-job-icon videoJob" otherInfo="jobid=1001&amp;otherinfo=xx&amp;duration=600">
    <span>第一章 视频</span>
  </div>
  <div class="job ans-job-icon documentJob" otherInfo="jobid=1002&amp;documenturl=http://x/doc.pdf">
    <span>课件</span>
  </div>
  <div class="job ans-job-finished videoJob" otherInfo="jobid=1003">
    <span>已看完的视频</span>
  </div>
</body></html>`;

test("解析任务卡片", () => {
  const ts = parseTaskCards(CARD_HTML);
  assert.equal(ts.length, 3);
  assert.equal(ts[0]?.jobId, "1001");
  assert.equal(ts[0]?.type, "VIDEO");
  assert.equal(ts[0]?.duration, 600);
  assert.equal(ts[0]?.finished, false);
  assert.equal(ts[1]?.type, "Document");
  assert.equal(ts[2]?.finished, true);
});

test("jobId 解析：两种格式", () => {
  assert.equal(parseJobId("jobid=123&x=1"), "123");
  assert.equal(parseJobId("&jobid:456&"), "456");
  assert.equal(parseJobId("nodeId_abc-789"), "789");
  assert.equal(parseJobId("没有"), "");
});

test("能不能自动刷", () => {
  const video = { jobId: "1", type: "VIDEO", title: "", duration: null, finished: false, url: null, raw: "" };
  const doc = { ...video, type: "Document" };
  const work = { ...video, type: "Work" };
  const done = { ...video, finished: true };

  assert.equal(isAutoable(video).ok, true);
  assert.equal(isAutoable(doc).ok, true);
  assert.equal(isAutoable(work).ok, false);
  assert.equal(isAutoable(work).reason, "是作业题，不在刷课范围");
  assert.equal(isAutoable(done).ok, false);
  assert.equal(isAutoable(done).reason, "已完成");
});

test("倍速档位与默认 16x", () => {
  assert.equal(DEFAULT_SPEED, 16);
  assert.ok(SPEED_OPTIONS.includes(16));
  assert.ok(SPEED_OPTIONS.includes(1));
  assert.equal(SPEED_OPTIONS[0], 1);
});
