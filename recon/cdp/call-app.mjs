// 在 App 的注入脚本里下发命令（真模型全链路验证用）。
// 用法： node call-app.mjs <wsUrl> <cmd> <argJsonFile>
import { readFileSync } from "node:fs";

const [wsUrl, cmd, argFile] = process.argv.slice(2);
const arg = argFile ? JSON.parse(readFileSync(argFile, "utf8")) : {};

const expr = `window.__xxtDispatch && window.__xxtDispatch(${JSON.stringify(cmd)}, ${JSON.stringify(JSON.stringify(arg))})`;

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
  awaitPromise: false,
});
const v = r.result?.result?.value;
console.log(typeof v === "undefined" ? JSON.stringify(r.result) : String(v));
ws.close();
process.exit(0);