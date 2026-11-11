/**
 * CDP 倍速交互实验（2026-11-11）。
 *
 * 五个实验，一步步揭露「16x 显示、实际 1.64x」的真相：
 *  E1 读环境：video 状态 + 劫持 setter 的源码
 *  E2 v.playbackRate = 16 → 立刻读回 + 500ms/1s/2s 后再读（守卫 target 揭露）
 *  E3 v.playbackRate = 2  → 读回（guardOn + target 双重判定：16=守卫开且target16，2=守卫关）
 *  E4 挂 ratechange 监听 5 秒，记录每一次变化值
 *  E5 每 150ms 采样 currentTime Δt（seek 跳变 vs 匀速）
 */

const port = 9222;
const list = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
const page = list.find((t) => t.type === "page");
if (!page) {
  console.error("no page target");
  process.exit(1);
}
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

async function ev(expression) {
  const r = await send("Runtime.evaluate", { expression, returnByValue: true, awaitPromise: false });
  if (r.exceptionDetails) return "EXC: " + JSON.stringify(r.exceptionDetails.exception?.description ?? r.exceptionDetails.text).slice(0, 200);
  return r.result.value;
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

/** 找到真视频（递归 iframe），把引用挂到 window.__probeV 供后续实验用 */
console.log("=== E1 环境 ===");
console.log(
  await ev(`(function(){
    let found = null;
    (function walk(doc, win, path, depth) {
      if (depth > 4 || found) return;
      for (const v of doc.querySelectorAll('video')) {
        if (!found) {
          const d = Object.getOwnPropertyDescriptor(win.HTMLMediaElement.prototype, 'playbackRate');
          found = {v, win, path, src: String(d?.set ?? '').slice(0, 600)};
        }
      }
      for (const f of doc.querySelectorAll('iframe')) {
        try { if (f.contentDocument) walk(f.contentDocument, f.contentWindow, path + '>' + (f.src||'').split('/').pop().slice(0,20), depth+1); } catch(e) {}
      }
    })(document, window, 'top', 0);
    if (!found) return 'NO VIDEO';
    window.__probeV = found.v;
    window.__probeLog = [];
    found.v.addEventListener('ratechange', () => window.__probeLog.push({at: Date.now()%100000, rate: found.v.playbackRate}));
    return JSON.stringify({path: found.path, rate: found.v.playbackRate, paused: found.v.paused,
      t: +found.v.currentTime.toFixed(1), dur: Math.round(found.v.duration||0),
      muted: found.v.muted,
      setterSrc: found.src});
  })()`)
);

console.log("=== E2 设 16 后读回（0/300/800/1500/2500ms）===");
console.log(
  await ev(`(function(){
    const v = window.__probeV;
    v.playbackRate = 16;
    return JSON.stringify({set: 16, readback: v.playbackRate});
  })()`),
);
for (const ms of [300, 800, 1500, 2500]) {
  await sleep(ms);
  console.log(`  +${ms}ms: rate=${await ev("window.__probeV.playbackRate")} t=${await ev("+window.__probeV.currentTime.toFixed(1)")}`);
}

console.log("=== E3 设 2 读回（判定守卫 target）===");
console.log(
  await ev(`(function(){
    const v = window.__probeV;
    v.playbackRate = 2;
    return JSON.stringify({set: 2, readback: v.playbackRate,
      判定: v.playbackRate === 16 ? '守卫开,target=16' : (v.playbackRate === 2 ? '守卫关' : '守卫开,target=' + v.playbackRate)});
  })()`),
);

console.log("=== E4 ratechange 事件流（5 秒）===");
await ev("window.__probeLog.length = 0");
await ev(`(function(){ const v = window.__probeV; v.playbackRate = 16; return 'set16@' + Date.now()%100000; })()`);
await sleep(5000);
console.log(await ev("JSON.stringify(window.__probeLog)"));

console.log("=== E5 每 150ms 采 currentTime（找 seek 跳变）===");
console.log(
  await ev(`(function(){
    window.__probeSamples = [];
    window.__probeTimer = setInterval(() => {
      const v = window.__probeV;
      window.__probeSamples.push({t: +v.currentTime.toFixed(2), rate: v.playbackRate, paused: v.paused});
      if (window.__probeSamples.length >= 60) clearInterval(window.__probeTimer);
    }, 150);
    return 'sampling started';
  })()`),
);
await sleep(9500);
console.log(
  await ev(`(function(){
    const s = window.__probeSamples;
    if (!s || s.length < 2) return 'no samples';
    const deltas = [];
    let jumps = 0, smoothSum = 0, smoothN = 0;
    for (let i = 1; i < s.length; i++) {
      const d = +(s[i].t - s[i-1].t).toFixed(2);
      deltas.push(d);
      if (d > 0.45 || d < -0.05) jumps++; else { smoothSum += d; smoothN++; }
    }
    return JSON.stringify({
      n: s.length,
      wall: (s.length * 0.15).toFixed(1) + 's',
      总进度: (s[s.length-1].t - s[0].t).toFixed(1) + 's',
      有效倍速: ((s[s.length-1].t - s[0].t) / (s.length * 0.15)).toFixed(2) + 'x',
      seek跳变次数: jumps,
      平滑段均值Δt: (smoothN ? (smoothSum/smoothN).toFixed(3) : '-') + '（150ms 墙钟下 1x=0.15）',
      rate分布: s.reduce((a,x)=>(a[x.rate]=(a[x.rate]||0)+1,a),{}),
      paused分布: s.reduce((a,x)=>(a[x.paused]=(a[x.paused]||0)+1,a),{}),
      前12个Δt: deltas.slice(0,12).join(','),
    });
  })()`),
);
ws.close();
process.exit(0);
