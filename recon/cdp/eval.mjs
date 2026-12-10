// 在目标页里执行一段 JS 并打印结果（CDP Runtime.evaluate）。
// 用法： node eval.mjs <wsUrl> <表达式文件>
// 说明：表达式放文件里，避免 PowerShell 引号地狱（这是本机踩过的坑）。
import { readFileSync } from "node:fs";

const [wsUrl, exprFile] = process.argv.slice(2);
if (!wsUrl || !exprFile) {
  console.error("usage: node eval.mjs <wsUrl> <exprFile>");
  process.exit(1);
}

const expression = readFileSync(exprFile, "utf8");
const ws = new WebSocket(wsUrl);
let id = 0;

const timer = setTimeout(() => {
  console.log("TIMEOUT");
  process.exit(3);
}, 25000);

ws.onopen = () => {
  ws.send(
    JSON.stringify({
      id: ++id,
      method: "Runtime.evaluate",
      params: { expression, returnByValue: true, awaitPromise: true },
    }),
  );
};

ws.onmessage = (ev) => {
  const msg = JSON.parse(ev.data);
  if (!msg.id) return;
  const r = msg.result;
  if (r && r.exceptionDetails) {
    console.log("JS_ERROR: " + JSON.stringify(r.exceptionDetails).slice(0, 800));
  } else {
    const v = r && r.result ? r.result.value : undefined;
    console.log(typeof v === "string" ? v : JSON.stringify(v, null, 1));
  }
  clearTimeout(timer);
  ws.close();
  process.exit(0);
};

ws.onerror = (e) => {
  console.log("WS_ERROR: " + String((e && e.message) || e));
  process.exit(2);
};