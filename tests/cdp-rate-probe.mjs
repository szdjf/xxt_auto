/**
 * CDP 倍速拉锯探针（2026-11-11）。
 *
 * 用途：诊断「16x 芯片选中但实际只有 ~1.7x」的拉锯 ——
 * 每 400ms 采样一次 WebView 里所有 <video> 的真实状态：
 *   - playbackRate 实际值（不止脚本上报值）
 *   - paused 翻转（谁在暂停）
 *   - 该 iframe 的 HTMLMediaElement.prototype.playbackRate 是否已被守卫劫持
 *   - 有效倍速 = (末样本 currentTime - 首样本 currentTime) / 墙钟时间
 *
 * 用法：node tests/cdp-rate-probe.mjs [采样数=60] [间隔ms=400]
 * 前置：adb forward tcp:9222 localabstract:webview_devtools_remote_<pid>
 */

const port = 9222;
const N = Number(process.argv[2] ?? 60);
const GAP = Number(process.argv[3] ?? 400);

const list = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
const page =
  list.find((t) => t.type === "page" && t.url.includes("knowledge/cards")) ??
  list.find((t) => t.type === "page");
if (!page) {
  console.error("no page target");
  process.exit(1);
}
console.log("attach:", page.url.slice(0, 90));

const ws = new WebSocket(page.webSocketDebuggerUrl);
let id = 0;
const pending = new Map();
function send(method, params) {
  return new Promise((res) => {
    const mid = ++id;
    pending.set(mid, res);
    ws.send(JSON.stringify({ id: mid, method, params }));
  });
}
ws.onmessage = (ev) => {
  const m = JSON.parse(ev.data);
  if (m.id && pending.has(m.id)) {
    pending.get(m.id)(m.result);
    pending.delete(m.id);
  }
};
await new Promise((r) => {
  ws.onopen = r;
});

const EXPR = `(function(){
  const out = {videos: []};
  function walk(doc, win, path, depth) {
    if (depth > 4) return;
    for (const v of doc.querySelectorAll('video')) {
      let proto = 'native';
      try {
        const d = Object.getOwnPropertyDescriptor(win.HTMLMediaElement.prototype, 'playbackRate');
        if (d && d.get && !String(d.get).includes('[native code]')) proto = 'hijacked';
      } catch (e) {}
      let own = false;
      try { own = !!Object.getOwnPropertyDescriptor(v, 'playbackRate'); } catch (e) {}
      out.videos.push({path, rate: +v.playbackRate.toFixed(2), paused: v.paused,
        t: Math.round(v.currentTime*10)/10, dur: Math.round(v.duration||0),
        muted: v.muted, proto, own});
    }
    for (const f of doc.querySelectorAll('iframe')) {
      try { if (f.contentDocument) walk(f.contentDocument, f.contentWindow,
        path + '>' + (f.src || '').split('/').pop().slice(0, 24), depth + 1); } catch (e) {}
    }
  }
  walk(document, window, 'top', 0);
  return JSON.stringify(out);
})()`;

const samples = [];
for (let i = 0; i < N; i++) {
  try {
    const r = await send("Runtime.evaluate", { expression: EXPR, returnByValue: true });
    samples.push(JSON.parse(r.result.value));
  } catch (e) {
    samples.push(null);
  }
  await new Promise((r2) => setTimeout(r2, GAP));
}

const ok = samples.filter(Boolean);
console.log("=== samples:", ok.length, "/", N);
const flat = ok.map((s) => s.videos[0]).filter(Boolean);
if (!flat.length) {
  console.log("没有找到 video —— 播放器未渲染");
  console.log(JSON.stringify(ok[ok.length - 1]).slice(0, 800));
} else {
  const rates = {};
  for (const v of flat) rates[v.rate] = (rates[v.rate] || 0) + 1;
  console.log("rate 分布:", JSON.stringify(rates));
  let pauses = 0;
  for (let i = 1; i < flat.length; i++) if (flat[i].paused && !flat[i - 1].paused) pauses++;
  console.log("暂停翻转次数:", pauses);
  const t0 = flat[0];
  const t1 = flat[flat.length - 1];
  const wall = ((flat.length - 1) * GAP) / 1000;
  console.log(
    `进度: ${t0.t} → ${t1.t} / ${t1.dur}s，墙钟 ${wall.toFixed(1)}s，有效倍速 ${((t1.t - t0.t) / wall).toFixed(2)}x`,
  );
  console.log("最后样本:", JSON.stringify(flat[flat.length - 1]));
  console.log(
    "守卫状态分布:",
    JSON.stringify(
      flat.reduce((a, v) => ((a[`${v.proto}${v.own ? "+own" : ""}`] = (a[`${v.proto}${v.own ? "+own" : ""}`] || 0) + 1), a), {}),
    ),
  );
}
ws.close();
process.exit(0);
