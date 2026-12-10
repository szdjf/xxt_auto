// 通过 CDP 下发命令给注入脚本（绕过 UI 坐标点击）。
// 用法： node call.mjs <wsUrl> <cmd> [jsonArg | @file]
// ⚠️ 用 @file 传参可以避开 shell 的引号转义（URL 里有 & ? = 等字符）。
import { readFileSync } from "node:fs";

const [wsUrl, cmd, argRaw] = process.argv.slice(2);
if (!wsUrl || !cmd) {
  console.error("usage: node call.mjs <wsUrl> <cmd> [jsonArg | @file]");
  process.exit(1);
}
let arg = "{}";
if (argRaw) {
  arg = argRaw.startsWith("@") ? readFileSync(argRaw.slice(1), "utf8") : argRaw;
}

// arg 已经是 JSON 文本（由调用方拼好），**不要再 stringify** ——
// 注入脚本的 dispatchCommand 会 JSON.parse 一次；再 stringify 就成了双重编码。

const expr = `(function () {
  if (typeof window.__xxtDispatch !== "function") return JSON.stringify({ err: "没有 __xxtDispatch" });
  try {
    window.__xxtDispatch(${JSON.stringify(cmd)}, ${JSON.stringify(arg)});
    return JSON.stringify({ ok: true, cmd: ${JSON.stringify(cmd)} });
  } catch (e) {
    return JSON.stringify({ err: String(e) });
  }
})()`;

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

const r = await send("Runtime.evaluate", {
  expression: expr,
  returnByValue: true,
});
console.log(JSON.stringify(r.result?.result?.value ?? r.result, null, 1));
ws.close();
process.exit(0);