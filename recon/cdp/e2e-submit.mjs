// 端到端自测：在学习通作业页上跑一遍「采集 → 提交（暂存）→ 回读校验」。
//
// 用法： node e2e-submit.mjs <wsUrl>
// 前提：当前页是「作业20261022」的答题页（或列表页）。
//
// ⚠️ 只做**暂存**（tempSave=true）：不交分、不占提交次数。
import { writeFileSync } from "node:fs";

const [wsUrl] = process.argv.slice(2);

const expr = `
(async () => {
  const dec = (s) => String(s).replace(/&amp;/g, "&").replace(/\\\\u002F/g, "/").replace(/\\\\\\//g, "/");
  const CP = "/mooc-ans";
  const out = { steps: [] };
  const log = (s) => out.steps.push(s);

  // ── 1. 定位作业参数 ──────────────────────────────────────
  const li = [...document.querySelectorAll("ul.nav > li[data]")].find((x) => {
    const p = x.querySelector('div[role="option"] p');
    return p && p.innerText.trim() === "作业20261022";
  });
  let enc = "", waid = "", cw = "", cl = "", wk = "";
  if (li) {
    const q = {};
    new URL(li.getAttribute("data")).searchParams.forEach((v, k) => { q[k] = v; });
    const twUrl = location.origin + CP + "/work/phone/task-work?taskrefId=" + q.taskrefId +
      "&courseId=" + q.courseId + "&classId=" + q.clazzId + "&userId=" + q.userId +
      "&role=&source=0&enc_task=" + q.enc_task + "&cpi=414308353&vx=0&fromGroup=0";
    const twHtml = await (await fetch(twUrl, { credentials: "include" })).text();
    const j = dec((twHtml.match(/\\/work\\/phone\\/doHomeWork\\?[^'"\\\\]+/) || [""])[0]);
    if (!j) return JSON.stringify({ err: "详情页没有跳转" });
    const first = await (await fetch(location.origin + j, { credentials: "include" })).text();
    enc = (first.match(/id="enc"[^>]*value="([^"]*)"/)||[])[1]||"";
    waid = (first.match(/id="workRelationAnswerId"[^>]*value="([^"]*)"/)||[])[1]||"";
    cw = j.match(/courseId=(\\d+)/)?.[1]||""; cl = j.match(/classId=(\\d+)/)?.[1]||"";
    wk = j.match(/workId=(\\d+)/)?.[1]||"";
    log("从列表页定位到作业");
  } else {
    const u = new URL(location.href);
    enc = u.searchParams.get("enc") || "";
    waid = u.searchParams.get("workAnswerId") || "";
    cw = u.searchParams.get("courseId") || "";
    cl = u.searchParams.get("classId") || "";
    wk = u.searchParams.get("workId") || "";
    log("从当前答题页取参数");
  }
  if (!enc || !wk) return JSON.stringify({ err: "缺参数", enc: !!enc, wk });

  const mk = (i) => {
    const p = new URLSearchParams();
    p.set("courseId",cw); p.set("classId",cl); p.set("workId",wk);
    p.set("workAnswerId",waid); p.set("knowledgeid","0"); p.set("enc",enc);
    p.set("mooc","1"); p.set("source","0"); p.set("index",String(i));
    return location.origin + CP + "/work/phone/doHomeWork?" + p.toString();
  };

  // ── 2. 采集 9 题（题型 + 选项 + 字段名）────────────────────
  const items = [];
  for (let i=0;i<9;i++){
    const h = await (await fetch(mk(i),{credentials:"include"})).text();
    const doc = new DOMParser().parseFromString(h,"text/html");
    const c = doc.querySelector("div.singleQuesId[data]");
    if (!c) break;
    const qid = c.getAttribute("data");
    const typeCode = (doc.querySelector('input[name="type'+qid+'"]')||{}).value || "0";
    const hasAnswers = !!doc.querySelector('input[name="answers'+qid+'"]');
    const answerField = hasAnswers ? "answers"+qid : "answer"+qid;
    const opts = [];
    c.querySelectorAll("span.choose[orichoice], span.dxcheck[orichoice]").forEach((el)=>{
      const v = el.getAttribute("orichoice");
      const sib = el.parentElement ? el.parentElement.querySelector("div.centerSpan") : null;
      opts.push({ value: v, label: sib ? sib.textContent.trim() : v });
    });
    items.push({ qid, typeCode, answerField, options: opts });
  }
  out.采集题数 = items.length;
  out.题型 = items.map((x)=>x.typeCode).join(",");
  log("采集到 " + items.length + " 题");

  // ── 3. 编码：单选/多选 → 字母；判断 → true/false ─────────
  // 模拟 AI 的答案：每题选第一个选项（多选选前两个）
  const answers = [];
  for (const it of items){
    let value = null;
    if (it.typeCode === "0" && it.options.length){
      value = it.options[0].label;
    } else if (it.typeCode === "1" && it.options.length >= 2){
      value = it.options[0].label + "、" + it.options[1].label;
    } else if (it.typeCode === "3"){
      value = "对";
    } else if (it.typeCode === "2"){
      value = "答案一";
    }
    if (value === null) continue;
    answers.push({ qid: it.qid, typeCode: it.typeCode, answerField: it.answerField, value, options: it.options });
  }
  out.待提交 = answers.length;

  // ── 4. 逐题暂存 ─────────────────────────────────────────
  const results = [];
  for (const a of answers){
    const h = await (await fetch(mk(a.qid === items[0].qid ? 0 : (items.findIndex((x)=>x.qid===a.qid))),{credentials:"include"})).text();
    const doc = new DOMParser().parseFromString(h,"text/html");
    const body = new URLSearchParams();
    doc.querySelectorAll("input[name], input[id]").forEach((el)=>{
      const k = el.getAttribute("name") || el.getAttribute("id");
      if (!k || k === "answer" || k === "answers") return;
      if (k === a.answerField || k === "type"+a.qid) return;
      body.set(k, el.value ?? "");
    });
    // 编码答案（与注入脚本 encodeAnswer 同一套规则）
    let enc2 = null;
    if (a.typeCode === "0" || a.typeCode === "1"){
      const parts = a.value.split(/[、,，\\s]+/).filter((x)=>x.trim());
      const letters = [];
      for (const p of parts){
        const hit = a.options.find((o)=>o.label.trim()===p.trim() || o.value===p.trim());
        if (!hit) { letters.length = 0; break; }
        letters.push(hit.value);
      }
      if (letters.length === 0) { results.push({ qid: a.qid, ok:false, msg:"编码失败" }); break; }
      if (a.typeCode === "0") enc2 = letters.length===1 ? letters[0] : null;
      else enc2 = letters.length>=2 ? [...new Set(letters)].sort().join("") : null;
    } else if (a.typeCode === "3"){
      enc2 = a.value === "对" ? "true" : "false";
    } else {
      enc2 = a.value;
    }
    if (enc2 === null) { results.push({ qid: a.qid, ok:false, msg:"编码不了" }); break; }
    body.set(a.answerField, enc2);
    body.set("type"+a.qid, a.typeCode);
    body.set("tempSave", "true");

    const res = await fetch(location.origin + CP + "/work/phone/doNormalHomeWorkSubmit?tempSave=true", {
      method: "POST", credentials: "include",
      headers: { "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8" },
      body: body.toString(),
    });
    const txt = await res.text();
    let j = {};
    try { j = JSON.parse(txt); } catch {}
    results.push({ qid: a.qid, typeCode: a.typeCode, 原值: a.value, 编码值: enc2, ok: j.status===true, msg: j.msg||txt.slice(0,80) });
    if (j.status !== true) break;
  }
  out.提交结果 = results;
  out.成功数 = results.filter((r)=>r.ok).length;

  // ── 5. 回读校验（服务端真的存了吗）────────────────────────
  const saved = [];
  for (let i=0;i<items.length;i++){
    const h = await (await fetch(mk(i),{credentials:"include"})).text();
    const doc = new DOMParser().parseFromString(h,"text/html");
    const c = doc.querySelector("div.singleQuesId[data]");
    if (!c) continue;
    const qid = c.getAttribute("data");
    const a1 = doc.querySelector('input[name="answer'+qid+'"]');
    const a2 = doc.querySelector('input[name="answers'+qid+'"]');
    saved.push({ qid, 存的值: a1 ? a1.value : (a2 ? a2.value : null) });
  }
  out.回读 = saved;
  out.有值的题数 = saved.filter((s)=>s.存的值).length;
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
const r = await send("Runtime.evaluate", {
  expression: expr,
  awaitPromise: true,
  returnByValue: true,
});
const v = r.result?.result?.value ?? JSON.stringify(r.result);
console.log(v);
writeFileSync("E:/xxt_auto/recon/e2e-submit-result.json", String(v), "utf8");
ws.close();
process.exit(0);