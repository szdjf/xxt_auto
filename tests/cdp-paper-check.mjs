/** 抓答题页第 idx 题的 HTML，判断题干是文字还是图片。用法：node tests/cdp-paper-check.mjs 2 8 */
const port = 9222;
const IDX = (process.argv.slice(2).length ? process.argv.slice(2) : ["1", "7"]).map(Number);
const list = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
const page = list.find((t) => t.type === "page");
const ws = new WebSocket(page.webSocketDebuggerUrl);
let id = 0;
const pending = new Map();
const send = (m, p) => new Promise((res) => { const i = ++id; pending.set(i, res); ws.send(JSON.stringify({ id: i, method: m, params: p })); });
ws.onmessage = (ev) => { const m = JSON.parse(ev.data); if (m.id && pending.has(m.id)) { pending.get(m.id)(m.result); pending.delete(m.id); } };
await new Promise((r) => { ws.onopen = r; });
const ev2 = async (e) => {
  const r = await send("Runtime.evaluate", { expression: e, returnByValue: true, awaitPromise: true });
  return r.exceptionDetails ? "EXC: " + JSON.stringify(r.exceptionDetails.exception?.description || "").slice(0, 200) : r.result.value;
};
const EXPR = [
  "(async function(){",
  "  const out = [];",
  "  for (const idx of " + JSON.stringify(IDX) + ") {",
  "    const u = new URL(location.href);",
  "    const p = new URLSearchParams();",
  "    p.set('courseId', u.searchParams.get('courseId')||'');",
  "    p.set('classId', u.searchParams.get('classId')||'');",
  "    p.set('workId', u.searchParams.get('workId')||'');",
  "    const wa = document.querySelector('input#workRelationAnswerId,input[name=workRelationAnswerId]');",
  "    if (wa && wa.value) p.set('workAnswerId', wa.value);",
  "    const enc = document.querySelector('input#enc,input[name=enc]');",
  "    if (enc && enc.value) p.set('enc', enc.value);",
  "    p.set('knowledgeid','0'); p.set('mooc','1'); p.set('source','0'); p.set('index', String(idx));",
  "    const res = await fetch(u.origin + u.pathname + '?' + p.toString(), {credentials:'include'});",
  "    const t = await res.text();",
  "    const segMatch = t.match(/class=\"ans-cc[\\s\\S]*?<\\/div>/);",
  "    const seg = segMatch ? segMatch[0] : '';",
  "    const textLen = seg.replace(/<[^>]*>/g, '').replace(/\\s+/g, '').length;",
  "    const imgW = [];",
  "    for (const mm of seg.matchAll(/width[=:\\s\"']+(\\d+)/g)) imgW.push(Number(mm[1]));",
  "    const ori = [...t.matchAll(/orichoice=\"([A-Z])\"/g)].map(x => x[1]).join('');",
  "    out.push({idx, http: res.status, len: t.length, stemTextLen: textLen, imgWidths: imgW, ori});",
  "  }",
  "  return JSON.stringify(out, null, 1);",
  "})()",
].join("\n");
console.log(await ev2(EXPR));
ws.close();
process.exit(0);
