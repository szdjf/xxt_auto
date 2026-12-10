// 用 CDP 点原生 UI 元素（Compose 的无障碍节点）。
// 用法： node tap.mjs <wsUrl> <text-or-desc> [index]
//   在当前页里找到 text 或 content-desc 匹配的节点，算出中心点并用 Input.dispatchMouseEvent 点。
const [wsUrl, needle, idxArg] = process.argv.slice(2);
const wantIndex = Number(idxArg ?? 0);

const expr = `
(() => {
  const needle = ${JSON.stringify(needle)};
  const hits = [];
  const walk = (el) => {
    const txt = (el.getAttribute && el.getAttribute("text")) || "";
    const desc = (el.getAttribute && el.getAttribute("content-desc")) || "";
    if ((txt && txt.includes(needle)) || (desc && desc.includes(needle))) {
      const r = el.getBoundingClientRect();
      if (r.width > 0 && r.height > 0) {
        hits.push({ x: r.left + r.width / 2, y: r.top + r.height / 2, w: r.width, h: r.height, txt, desc });
      }
    }
    const kids = el.children || [];
    for (let i = 0; i < kids.length; i++) walk(kids[i]);
  };
  walk(document.documentElement);
  return JSON.stringify({ needle, 命中数: hits.length, hits: hits.slice(0, 10) });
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
const info = JSON.parse(r.result?.result?.value ?? "{}");
if (!info.命中数) {
  console.log(JSON.stringify(info));
  ws.close();
  process.exit(1);
}
const hit = info.hits[Math.min(wantIndex, info.hits.length - 1)];
console.log(`点 "${needle}" #${wantIndex} → (${Math.round(hit.x)}, ${Math.round(hit.y)})`);
await send("Input.dispatchMouseEvent", {
  type: "mousePressed",
  x: hit.x,
  y: hit.y,
  button: "left",
  clickCount: 1,
});
await send("Input.dispatchMouseEvent", {
  type: "mouseReleased",
  x: hit.x,
  y: hit.y,
  button: "left",
  clickCount: 1,
});
ws.close();
process.exit(0);