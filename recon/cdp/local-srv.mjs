// 本地假的学习通答题页（用于验证「App 内真模型 → 编码 → 提交」全链路）。
// 它模拟：单选 / 多选 / 判断 三种题型，走和真学习通一样的 DOM 结构与字段名。
//
// 用法： node local-srv.mjs 8899 E:/xxt_auto/recon
// 然后浏览器打开 http://127.0.0.1:8899/fake-homework.html
import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { join, extname } from "node:path";

const port = Number(process.argv[2] || 8899);
const root = process.argv[3] || "E:/xxt_auto/recon";

/**
 * 模拟学习通的**章节视频页**（用于验证刷课自动推进闭环）。
 *
 * 结构对齐真学习通：
 *  - `<video>`（这里用极短的 data URI，1 秒就播完，方便测"播完自动下一节"）
 *  - 倍速控件 `.speedList [rate=...]`
 *  - 「下一节」按钮（文本节点，测按文本匹配）
 *  - `?chapter=N` 切不同的"节"，用于验证真的推进了
 */
function fakeVideo(chapter) {
  const total = 5;
  const n = Math.max(1, Math.min(total, Number(chapter) || 1));
  return `<!doctype html>
<html><head><meta charset="utf-8"><title>模拟视频页 第${n}节</title></head>
<body>
<div class="wid750">
  <h2 class="chapterTitle">第 ${n} 节（共 ${total} 节）</h2>

  <!-- 倍速控件：和真学习通同名 class -->
  <div class="speedList">
    <span rate="1">1x</span><span rate="2">2x</span><span rate="4">4x</span>
    <span rate="8">8x</span><span rate="16">16x</span>
  </div>

  <!-- 视频：用极短的数据 URI，1.5 秒就播完 -->
  <video id="v" width="320" height="180" controls
    src="data:video/mp4;base64,AAAAIGZ0eXBpc29tAAACAGlzb21pc28yYXZjMW1wNDEAAAAIZnJlZQAAA1xtZGF0"></video>

  <div class="jobCount">任务点：<span id="progress">未完成</span></div>

  <div class="nextBox">
    ${n < total ? `<a href="/fake-video.html?chapter=${n + 1}" class="nextLesson">下一节</a>` : `<span>已是最后一节</span>`}
  </div>
</div>
<script>
  // 记录页面上发生过的交互（用来断言"倍速真的被设过、且没有重复乱点"）
  window.__log = [];
  document.querySelectorAll(".speedList [rate]").forEach(function (el) {
    el.addEventListener("click", function () {
      window.__log.push("click:" + el.getAttribute("rate"));
      var v = document.getElementById("v");
      if (v) v.playbackRate = Number(el.getAttribute("rate"));
    });
  });

  /**
   * ⚠️ **模拟一个真的会播完的视频**。
   *
   * 为什么不用真视频数据：内嵌一个有效的 mp4/webm base64 太长，而且解码行为
   * 在不同内核上不一致（WebView 83 对某些编码直接拒绝播放）。
   * 这里改成**用 JS 覆盖 duration / currentTime / ended / paused**，
   * 让 video 元素表现得像一个正在播放、会在 N 秒后结束的视频 ——
   * 这样能精确验证**驱动逻辑**（播完 → 点下一节），而不受编解码干扰。
   */
  var v = document.getElementById("v");
  var DURATION = 6; // 6 秒"播完"
  var state = { t: 0, ended: false, paused: true };

  Object.defineProperty(v, "duration", { get: function () { return DURATION; }, configurable: true });
  Object.defineProperty(v, "currentTime", {
    get: function () { return state.t; },
    set: function (x) { state.t = Number(x) || 0; },
    configurable: true,
  });
  Object.defineProperty(v, "ended", { get: function () { return state.ended; }, configurable: true });
  Object.defineProperty(v, "paused", { get: function () { return state.paused; }, configurable: true });
  Object.defineProperty(v, "readyState", { get: function () { return 4; }, configurable: true });

  // play()：开始推进时间
  v.play = function () {
    window.__log.push("play");
    state.paused = false;
    if (v.__timer) clearInterval(v.__timer);
    v.__timer = setInterval(function () {
      if (state.paused || state.ended) return;
      // 按当前倍速推进（这样 16x 会播得更快，跟真视频一致）
      state.t += 0.25 * (v.playbackRate || 1);
      if (state.t >= DURATION) {
        state.t = DURATION;
        state.ended = true;
        state.paused = true;
        clearInterval(v.__timer);
        window.__log.push("ended");
        v.dispatchEvent(new Event("ended"));
      }
    }, 250);
    return Promise.resolve();
  };
  v.pause = function () {
    state.paused = true;
    window.__log.push("pause");
  };
</script>
</body></html>`;
}

const FAKE = `<!doctype html>
<html><head><meta charset="utf-8"><title>模拟作业</title></head>
<body>
<form id="workForm">
  <input type="hidden" id="enc" name="enc" value="fakeenc1234567890abcdef">
  <input type="hidden" id="workRelationAnswerId" name="workRelationAnswerId" value="55501">
  <input type="hidden" id="workRelationId" name="workRelationId" value="55500">
  <input type="hidden" id="courseId" name="courseId" value="266056900">
  <input type="hidden" id="classId" name="classId" value="151850451">
  <input type="hidden" id="cpi" name="cpi" value="414308353">
  <input type="hidden" id="limitWorkSubmitTimes" name="limitWorkSubmitTimes" value="100">
  <input type="hidden" id="addTimes" name="addTimes" value="0">
  <input type="hidden" id="randomOptions" name="randomOptions" value="false">

  <div class="singleQuesId" data="900001">
    <div class="mark_subject"><span>以下( )协议用来将电子邮件下载到客户机。</span></div>
    <ul class="mark_letter">
      <li class="clearfix"><span class="choose" orichoice="A" aria-label="A.SMTP">A.SMTP</span></li>
      <li class="clearfix"><span class="choose" orichoice="B" aria-label="B.IMAP4">B.IMAP4</span></li>
      <li class="clearfix"><span class="choose" orichoice="C" aria-label="C.POP3">C.POP3</span></li>
      <li class="clearfix"><span class="choose" orichoice="D" aria-label="D.MIME">D.MIME</span></li>
    </ul>
    <input type="hidden" name="type900001" value="0">
    <input type="hidden" name="score900001" value="11.1">
    <input type="hidden" name="answer900001" value="">
  </div>

  <div class="singleQuesId" data="900002">
    <div class="mark_subject"><span>Linux 下可用哪些 MTA 服务器( )</span></div>
    <ul class="mark_letter">
      <li class="clearfix"><span class="dxcheck" orichoice="A" aria-label="A.Postfix">A.Postfix</span></li>
      <li class="clearfix"><span class="dxcheck" orichoice="B" aria-label="B.qmail">B.qmail</span></li>
      <li class="clearfix"><span class="dxcheck" orichoice="C" aria-label="C.imap">C.imap</span></li>
      <li class="clearfix"><span class="dxcheck" orichoice="D" aria-label="D.sendmail">D.sendmail</span></li>
    </ul>
    <input type="hidden" name="type900002" value="1">
    <input type="hidden" name="score900002" value="11.1">
    <input type="hidden" name="answers900002" value="">
  </div>

  <div class="singleQuesId" data="900003">
    <div class="mark_subject"><span>判断：TCP/IP 是 OSI 参考模型的第七层协议栈。</span></div>
    <ul class="mark_letter">
      <li class="clearfix"><span classchoose="choose" orichoice="true" aria-label="true.对">对</span></li>
      <li class="clearfix"><span classchoose="choose" orichoice="false" aria-label="false.错">错</span></li>
    </ul>
    <input type="hidden" name="type900003" value="3">
    <input type="hidden" name="score900003" value="20">
    <input type="hidden" name="answer900003" value="">
  </div>
</form>
</body></html>`;

const QUESTIONS = [
  {
    qid: "900001", type: "0", score: "11.1", ansField: "answer900001",
    stem: "以下( )协议用来将电子邮件下载到客户机。",
    opts: [["A", "SMTP", "choose"], ["B", "IMAP4", "choose"], ["C", "POP3", "choose"], ["D", "MIME", "choose"]],
  },
  {
    qid: "900002", type: "1", score: "11.1", ansField: "answers900002",
    stem: "Linux 下可用哪些 MTA 服务器( )",
    opts: [["A", "Postfix", "dxcheck"], ["B", "qmail", "dxcheck"], ["C", "imap", "dxcheck"], ["D", "sendmail", "dxcheck"]],
  },
  {
    qid: "900003", type: "3", score: "20", ansField: "answer900003",
    stem: "判断：TCP/IP 是 OSI 参考模型的第七层协议栈。",
    opts: [["true", "对", "choose"], ["false", "错", "choose"]],
  },
];

/** 按 index 返回一道题（真学习通是 `?index=n` 一题一页）。 */
function fakeHomework(index) {
  const q = QUESTIONS[index];
  if (!q) {
    return `<!doctype html><html><body><div class="mark_subject">没有第 ${index} 题</div></body></html>`;
  }
  const opts = q.opts
    .map(
      ([v, t, cls]) =>
        `<li class="clearfix"><span class="${cls}" orichoice="${v}" aria-label="${v}.${t}">${v}.${t}</span></li>`,
    )
    .join("\n");
  return `<!doctype html>
<html><head><meta charset="utf-8"><title>模拟作业</title></head>
<body>
<form id="workForm">
  <input type="hidden" id="enc" name="enc" value="fakeenc1234567890abcdef">
  <input type="hidden" id="workRelationAnswerId" name="workRelationAnswerId" value="55501">
  <input type="hidden" id="workRelationId" name="workRelationId" value="55500">
  <input type="hidden" id="courseId" name="courseId" value="266056900">
  <input type="hidden" id="classId" name="classId" value="151850451">
  <input type="hidden" id="cpi" name="cpi" value="414308353">
  <input type="hidden" id="limitWorkSubmitTimes" name="limitWorkSubmitTimes" value="100">
  <input type="hidden" id="addTimes" name="addTimes" value="0">
  <input type="hidden" id="randomOptions" name="randomOptions" value="false">

  <div class="singleQuesId" data="${q.qid}">
    <div class="mark_subject"><span>${q.stem}</span></div>
    <ul class="mark_letter">
${opts}
    </ul>
    <input type="hidden" name="type${q.qid}" value="${q.type}">
    <input type="hidden" name="score${q.qid}" value="${q.score}">
    <input type="hidden" name="${q.ansField}" value="">
  </div>
</form>
</body></html>`;
}

const types = {
  ".html": "text/html; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".png": "image/png",
  ".svg": "image/svg+xml",
  ".json": "application/json",
};

createServer(async (req, res) => {
  const p = decodeURIComponent((req.url || "/").split("?")[0]);

  // ── 假的提交端点：回显收到的答案，用来验证编码值 ──────────────
  if (p.endsWith("/doNormalHomeWorkSubmit")) {
    let body = "";
    for await (const chunk of req) body += chunk;
    const params = new URLSearchParams(body);
    const answers = {};
    for (const [k, v] of params.entries()) {
      if (k.startsWith("answer")) answers[k] = v;
    }
    console.log("SUBMIT", JSON.stringify({
      tempSave: params.get("tempSave"),
      answerwqbid: params.get("answerwqbid"),
      answers,
    }));
    // 写一份结果文件，方便断言
    const fs = await import("node:fs/promises");
    await fs.writeFile(
      "E:/xxt_auto/recon/tmp-submit.json",
      JSON.stringify({ tempSave: params.get("tempSave"), answerwqbid: params.get("answerwqbid"), answers }, null, 2),
      "utf8",
    );
    res.writeHead(200, { "Content-Type": "application/json" });
    res.end(JSON.stringify({ msg: "success！", answerId: "99999", stuStatus: params.get("tempSave") === "true" ? 1 : 3, status: true }));
    return;
  }

  if (p === "/fake-video.html") {
    const u = new URL(req.url, "http://127.0.0.1");
    res.writeHead(200, { "Content-Type": "text/html; charset=utf-8" });
    res.end(fakeVideo(u.searchParams.get("chapter")));
    return;
  }

  if (p === "/fake-homework.html") {
    const u = new URL(req.url, "http://127.0.0.1");
    const idx = u.searchParams.get("index");
    res.writeHead(200, { "Content-Type": "text/html; charset=utf-8" });
    res.end(idx === null ? fakeHomework(0) : fakeHomework(Number(idx)));
    return;
  }
  const file = join(root, p === "/" ? "/index.html" : p);
  try {
    const buf = await readFile(file);
    res.writeHead(200, { "Content-Type": types[extname(file)] || "application/octet-stream" });
    res.end(buf);
  } catch {
    res.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" });
    res.end("not found: " + file);
  }
}).listen(port, "127.0.0.1", () => console.log("fake-homework on http://127.0.0.1:" + port + "/fake-homework.html"));