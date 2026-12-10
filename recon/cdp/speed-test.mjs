// 在**本地测试页**上验证倍速驱动的逻辑（不依赖学习通）。
// 用法： node speed-test.mjs <wsUrl>
// 前提：当前页是 file:///E:/xxt_auto/recon/icons/speed-test.html
const [wsUrl] = process.argv.slice(2);

const expr = `
(() => {
  const out = { 步骤: [] };
  const vs = [...document.querySelectorAll("video")];
  out.步骤.push("video 数=" + vs.length);
  if (!vs.length) return JSON.stringify({ err: "没有 video" });

  // 复刻 shuakeDriver.setSpeed 的逻辑（点控件 + 设 playbackRate）
  const target = 16;
  const ctrls = document.querySelectorAll('.speedList [rate="' + target + '"], .speedList [data-rate="' + target + '"]');
  out.步骤.push("匹配到控件 " + ctrls.length + " 个");
  ctrls.forEach((el) => el.click());
  vs.forEach((v) => { v.playbackRate = target; v.defaultPlaybackRate = target; });

  out.页面的picked = window.__picked;
  out.video的playbackRate = vs[0].playbackRate;
  out.页面的log = (document.getElementById("log")||{}).textContent;

  // 读状态
  out.读状态 = {
    rate: vs[0].playbackRate,
    hasControl: document.querySelectorAll(".speedList [rate]").length > 0,
    videoCount: vs.length,
    playing: vs.some((v) => !v.paused && !v.ended && v.readyState > 0),
    currentTime: Math.round(vs[0].currentTime),
    duration: Math.round(vs[0].duration) || 0,
    isDocument: vs.length === 0,
  };
  out.成功 = out.页面的picked === "16" && out.video的playbackRate === 16;
  return JSON.stringify(out, null, 1);
})()
`;

const ws = new globalThis.WebSocket(wsUrl);
await new Promise((r, j) => {
  ws.onopen = r;
  ws.onerror = j;
});
let id = 0;
const pending = new Map();
ws.onmessage = (ev) => {
  const msg = JSON.parse(ev.data);
  if (msg.id && pending.has(msg.id)) {
    pending.get(msg.id)(msg);
    pending.delete(msg.id);
  }
};
function send(method, params) {
  const myId = ++id;
  return new Promise((r) => {
    pending.set(myId, r);
    ws.send(JSON.stringify({ id: myId, method, params }));
  });
}
const r = await send("Runtime.evaluate", { expression: expr, returnByValue: true });
console.log(r.result?.result?.value ?? JSON.stringify(r.result));
ws.close();
process.exit(0);