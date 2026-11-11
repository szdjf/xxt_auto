/**
 * 决定性实验：内鬼（把倍速改回 1 的逻辑）是事件驱动还是定时器驱动？
 *
 * 方法：在 video 所属 document 的捕获阶段拦掉 ratechange 事件
 * → 若是事件驱动，内鬼失明，倍速能稳住 16
 * → 若是定时器，倍速仍被改回 1
 */

const port = 9222;
const list = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
const page = list.find((t) => t.type === "page");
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
const ev2 = async (expression) => {
  const r = await send("Runtime.evaluate", { expression, returnByValue: true });
  if (r.exceptionDetails) return "EXC: " + (r.exceptionDetails.exception?.description ?? "").slice(0, 200);
  return r.result.value;
};
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// 恢复播放（muted 已 true）
console.log("resume:", await ev2(`(function(){
  const v = window.__probeV;
  if (!v) return 'NO PROBE V';
  v.play();
  return JSON.stringify({playing: !v.paused, t: +v.currentTime.toFixed(1)});
})()`));

// 捕获阶段拦 ratechange
console.log("blocker:", await ev2(`(function(){
  const doc = window.__probeV.ownerDocument;
  doc.addEventListener('ratechange', (e) => e.stopPropagation(), true);
  return 'capture blocker installed';
})()`));

// 设 16 → 每 300ms 采样 4 秒，看是否稳住
console.log("set16:", await ev2(`(function(){ window.__probeV.playbackRate = 16; return window.__probeV.playbackRate; })()`));
const samples = [];
for (let i = 0; i < 13; i++) {
  await sleep(300);
  const s = await ev2(`JSON.stringify({rate: window.__probeV.playbackRate, paused: window.__probeV.paused, t: +window.__probeV.currentTime.toFixed(1)})`);
  samples.push(s);
}
console.log(samples.join("\n"));
ws.close();
process.exit(0);
