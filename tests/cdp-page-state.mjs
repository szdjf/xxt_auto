/**
 * 查看 WebView 当前页面状态：URL、是否有验证码表单、表单结构。
 * 用法：node tests/cdp-page-state.mjs
 */
const port = 9222;
const list = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
const page = list.find((t) => t.type === "page");
if (!page) { console.error("no page target"); process.exit(1); }
console.log("attach:", page.url.slice(0, 120));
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
  const r = await send("Runtime.evaluate", { expression, returnByValue: true });
  if (r.exceptionDetails) return "EXC: " + (r.exceptionDetails.exception?.description ?? "").slice(0, 300);
  return r.result.value;
};
console.log(await ev2(`(function(){
  const out = {url: location.href.slice(0,150), title: document.title};
  out.forms = [...document.querySelectorAll('form')].map(f => ({
    id: f.id, action: (f.action||'').slice(0,80),
    inputs: [...f.querySelectorAll('input')].map(i => ({id: i.id, name: i.name, type: i.type, value: (i.value||'').slice(0,20)}))
  }));
  out.buttons = [...document.querySelectorAll('button, input[type=submit], a.btn, .btn')].slice(0,10).map(b => ({tag: b.tagName, id: b.id, text: (b.textContent||b.value||'').trim().slice(0,30)}));
  out.hasUcode = !!document.querySelector('#ucode');
  out.hasIdentify = !!document.querySelector('#identifyCodeRandom');
  out.bodySnippet = document.body ? document.body.innerText.slice(0, 300) : '';
  return JSON.stringify(out, null, 1);
})()`));
ws.close();
process.exit(0);
