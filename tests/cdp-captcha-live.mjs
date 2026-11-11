/**
 * 页面内走站点自己的验证码流程（绕开 app 弹窗的错位图）：
 *  1. 给 img#ccc 换一次 src（单次请求，等 onload）
 *  2. canvas 读图 → base64 存到 window.__cap64
 *  用法：node tests/cdp-captcha-live.mjs          → 换图并输出 base64 到文件
 *       node tests/cdp-captcha-live.mjs 提交 cEMn → 填 #ucode 并点提交
 */
import { writeFileSync } from "node:fs";
const port = 9222;
const list = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
const page = list.find((t) => t.type === "page");
if (!page) { console.error("no page target"); process.exit(1); }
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
  if (m.id && pending.has(m.id)) { pending.get(m.id)(m.result); pending.delete(m.id); }
};
await new Promise((r) => { ws.onopen = r; });
const ev2 = async (expression) => {
  const r = await send("Runtime.evaluate", { expression, returnByValue: true, awaitPromise: true });
  if (r.exceptionDetails) return "EXC: " + (r.exceptionDetails.exception?.description ?? "").slice(0, 300);
  return r.result.value;
};

const mode = process.argv[2] ?? "reload";

if (mode === "reload") {
  const b64 = await ev2(`(async function(){
    const img = document.querySelector('#ccc') || document.querySelector('.yzmImg img');
    if (!img) return 'NO IMG';
    const p = new Promise(res => {
      let done = false;
      const f = () => { if (!done) { done = true; res(); } };
      img.addEventListener('load', f, {once: true});
      img.addEventListener('error', f, {once: true});
      setTimeout(f, 5000);
    });
    img.src = '/processVerifyPng.ac?t=' + Math.floor(2147483647 * Math.random());
    await p;
    const cv = document.createElement('canvas');
    cv.width = img.naturalWidth; cv.height = img.naturalHeight;
    cv.getContext('2d').drawImage(img, 0, 0);
    const d = cv.toDataURL('image/png');
    window.__cap64 = d.split(',')[1];
    return window.__cap64;
  })()`);
  if (b64.startsWith("EXC") || b64 === "NO IMG") { console.log(b64); process.exit(1); }
  writeFileSync("E:/xxt_auto/tests/captcha-live.png", Buffer.from(b64, "base64"));
  console.log("saved captcha-live.png, bytes:", b64.length);
} else {
  const code = process.argv[3] ?? "";
  console.log(await ev2(`(function(){
    const inp = document.querySelector('#ucode');
    if (!inp) return 'NO INPUT';
    inp.value = ${JSON.stringify(code)};
    const form = inp.closest('form');
    if (!form) return 'NO FORM';
    form.submit();
    return 'submitted ' + inp.value;
  })()`));
}
ws.close();
process.exit(0);
