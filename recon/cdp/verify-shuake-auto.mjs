// 验证「自动刷课：播完自动下一节」闭环（在本地模拟视频页上跑，不碰真学习通）。
//
// 前提：
//   1) node recon/cdp/local-srv.mjs 8899 E:/xxt_auto/recon
//   2) adb reverse tcp:8899 tcp:8899
//   3) App 的 WebView 已打开 http://127.0.0.1:8899/fake-video.html?chapter=1
//
// 用法： node verify-shuake-auto.mjs <wsUrl>
const wsUrl = process.argv[2];
if (!wsUrl) {
  console.error("usage: node verify-shuake-auto.mjs <wsUrl>");
  process.exit(1);
}

const ws = new globalThis.WebSocket(wsUrl);
await new Promise((r, j) => {
  ws.onopen = r;
  ws.onerror = j;
});
let id = 0;
const pending = new Map();
ws.onmessage = (ev) => {
  const m = JSON.parse(ev.data);
  if (m.id && pending.has(m.id)) {
    pending.get(m.id)(m);
    pending.delete(m.id);
  }
};
function send(method, params) {
  const myId = ++id;
  return new Promise((r) => {
    pending.set(myId, r);
    ws.send(JSON.stringify({ id: myId, method, params }));
  });
}
async function evaluate(expr) {
  const r = await send("Runtime.evaluate", { expression: expr, returnByValue: true, awaitPromise: true });
  if (r.result?.exceptionDetails) {
    return { __err: r.result.exceptionDetails.text || JSON.stringify(r.result.exceptionDetails) };
  }
  return r.result?.result?.value;
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

console.log("=== 第 1 步：确认在模拟视频页 ===");
console.log(await evaluate(`JSON.stringify({ url: location.href, hasVideo: !!document.querySelector("video"), speedCtrls: document.querySelectorAll(".speedList [rate]").length, nextBtn: (function(){var a=document.querySelector("a.nextLesson");return a? a.textContent.trim() : null;})() })`));

console.log("\n=== 第 2 步：启动自动刷课（16x）===");
console.log(
  await evaluate(
    `(() => { if (!window.__xxtDispatch) return "没有 __xxtDispatch"; window.__xxtDispatch("shuakeAuto", JSON.stringify({on:true, rate:16})); return "已下发 shuakeAuto"; })()`,
  ),
);
await sleep(2500);

console.log("\n=== 第 3 步：看倍速是否生效 ===");
console.log(
  await evaluate(
    `JSON.stringify({ rate: document.querySelector("video") ? document.querySelector("video").playbackRate : null, log: window.__log || [] })`,
  ),
);

console.log("\n=== 第 4 步：等视频播完 + 自动下一节（最多 25 秒）===");
let jumped = null;
for (let i = 0; i < 25; i++) {
  await sleep(1000);
  const st = await evaluate(
    `JSON.stringify({ url: location.href, chapter: (new URL(location.href)).searchParams.get("chapter"), log: window.__log || [], t: (function(){var v=document.querySelector("video");return v? Math.round(v.currentTime*10)/10 : null;})() })`,
  );
  let o = {};
  try { o = JSON.parse(st); } catch { /* ignore */ }
  const ch = o.chapter;
  if (ch && ch !== "1") {
    jumped = o;
    console.log(`  → 第 ${i + 1} 秒：**已跳到 chapter=${ch}**  ${o.url}`);
    break;
  }
  if (i % 5 === 4) console.log(`  ${i + 1}s: t=${o.t} log=${JSON.stringify(o.log)}`);
}

if (jumped) {
  console.log("\n=== 第 5 步：确认自动推进仍在继续（再等 15 秒看是否又跳）===");
  let first = jumped.chapter;
  let again = null;
  for (let i = 0; i < 15; i++) {
    await sleep(1000);
    const st = await evaluate(`(new URL(location.href)).searchParams.get("chapter")`);
    if (st && st !== first) {
      again = st;
      break;
    }
  }
  console.log(again ? `  → 又跳到 chapter=${again}（闭环成立）` : "  → 15 秒内没再跳（可能已在最后一节或视频更长）");
} else {
  console.log("\n⚠️ 25 秒内没检测到自动跳转");
  console.log("最后状态：" + (await evaluate(`JSON.stringify({ url: location.href, log: window.__log || [] })`)));
}

console.log("\n=== 第 6 步：停掉自动刷课 ===");
console.log(
  await evaluate(
    `(() => { window.__xxtDispatch("shuakeAuto", JSON.stringify({on:false})); return "已停止"; })()`,
  ),
);

ws.close();
process.exit(0);