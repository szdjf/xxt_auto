// 找出火山方舟账号**已开通**的模型（2026-11-04：/models 返回 55 个，
// 但大部分报 "ModelNotOpen" —— 要先在控制台开通）。
import { readFileSync } from "node:fs";

function keyFrom(file, name) {
  try {
    const t = readFileSync(file, "utf8");
    const m = new RegExp("^\\s*" + name + "\\s*=\\s*(.+?)\\s*$", "m").exec(t);
    return m ? m[1].replace(/\r/g, "").trim() : "";
  } catch {
    return "";
  }
}
const ARK_FILE = "E:/python_project/应用agent学习/vibecoding项目/roadmap-daily-planner/.env";
const key = keyFrom(ARK_FILE, "ARK_API_KEY");
const base = "https://ark.cn-beijing.volces.com/api/v3";

// 题目（真实作业题）
const QUESTIONS = [
  { qid: "t1", type: "single", stem: "以下( )协议用来将电子邮件下载到客户机。", options: [["A","SMTP"],["B","IMAP4"],["C","POP3"],["D","MIME"]], answer: "C" },
  { qid: "t2", type: "multiple", stem: "Linux 下可用哪些 MTA 服务器( )", options: [["A","Postfix"],["B","qmail"],["C","imap"],["D","sendmail"]], answer: "ABD" },
  { qid: "t3", type: "single", stem: "用来控制 Postfix 服务器邮件中继的文件是( )", options: [["A","main.cf"],["B","master.cf"],["C","postfix.cf"],["D","/etc/names"]], answer: "A" },
  { qid: "t4", type: "single", stem: "默认的邮件别名数据库文件是( )", options: [["A","/etc/aliases"],["B","/etc/mail.rc"],["C","/etc/hosts"],["D","/etc/passwd"]], answer: "A" },
  { qid: "t5", type: "judge", stem: "判断：TCP/IP 是 OSI 参考模型的第七层协议栈。", options: [["true","对"],["false","错"]], answer: "false" },
  { qid: "t6", type: "single", stem: "( )不是邮件系统的组成部分。", options: [["A","用户代理"],["B","邮件发送服务器"],["C","邮件转发服务器"],["D","邮件路由器"]], answer: "D" },
  { qid: "t7", type: "multiple", stem: "Postfix 常用 MTA 软件有( )", options: [["A","sendmail"],["B","qmail"],["C","postfix"],["D","imap"]], answer: "ABC" },
  { qid: "t8", type: "single", stem: "监听队列 listen=YES 的配置文件是( )", options: [["A","main.cf"],["B","master.cf"],["C","resolver.cf"],["D","ftpusers"]], answer: "B" },
  { qid: "t9", type: "multiple", stem: "Access 数据库中访问控制操作有( )", options: [["A","OK"],["B","REJECT"],["C","DENY"],["D","ALLOW"]], answer: "ABC" },
];

const SYSTEM = `你是考试答题助手。根据给出的题目直接给出答案，只输出 JSON，不要任何解释性文字。
输出格式（必须严格遵守）：
{"answers":[{"qid":"题目id","answer":"答案","reason":"一句话理由","confidence":"high|medium|low"}]}
规则：
- answer 必须只包含答案本身，不要复述题目。
- 单选题 answer 填选项的内容文本；多选题填多个选项内容，用"、"分隔；判断题填"对"或"错"。
- 拿不准就把 confidence 填 low 或 medium，不要编造。`;

function buildPrompt(qs) {
  let s = `共 ${qs.length} 道题，请逐题作答：\n`;
  qs.forEach((q, i) => {
    s += `\n[${i + 1}] qid=${q.qid}  题型=${q.type}\n题干：${q.stem}\n`;
    s += `选项：${q.options.map((o) => `${o[0]}=${o[1]}`).join("；")}\n`;
  });
  s += `\n请输出 JSON，answers 数组长度必须是 ${qs.length}，qid 必须与上面一致。`;
  return s;
}

function encode(q, raw) {
  const a = raw.trim();
  if (!a) return null;
  if (q.type === "judge") {
    if (a === "对") return "true";
    if (a === "错") return "false";
    if (/^true$/i.test(a)) return "true";
    if (/^false$/i.test(a)) return "false";
    return null;
  }
  const parts = a.split(/[、,，\s]+/).filter((s) => s.trim());
  const letters = [];
  for (const p of parts) {
    const t = p.trim();
    const byText = q.options.find((o) => o[1].trim() === t);
    if (byText) { letters.push(byText[0]); continue; }
    const byVal = q.options.find((o) => o[0] === t);
    if (byVal) { letters.push(byVal[0]); continue; }
    const byCi = q.options.find((o) => o[0].toLowerCase() === t.toLowerCase());
    if (byCi) { letters.push(byCi[0]); continue; }
    return null;
  }
  if (!letters.length) return null;
  if (q.type === "single") return letters.length === 1 ? letters[0] : null;
  return letters.length >= 2 ? [...new Set(letters)].sort().join("") : null;
}

async function testModel(model) {
  const t0 = Date.now();
  let res;
  try {
    res = await fetch(base + "/chat/completions", {
      method: "POST",
      headers: { Authorization: `Bearer ${key}`, "Content-Type": "application/json" },
      body: JSON.stringify({
        model,
        temperature: 0.2,
        messages: [
          { role: "system", content: SYSTEM },
          { role: "user", content: buildPrompt(QUESTIONS) },
        ],
      }),
    });
  } catch (e) {
    return { model, 状态: "网络错误", 错: e.message };
  }
  const txt = await res.text();
  if (!res.ok) {
    let code = "";
    try { code = JSON.parse(txt).error?.code || ""; } catch { /* ignore */ }
    return { model, 状态: "HTTP " + res.status, 码: code, 错: txt.slice(0, 120) };
  }
  const j = JSON.parse(txt);
  const content = j.choices?.[0]?.message?.content ?? "";
  let answers = [];
  try {
    const cleaned = (content.match(/```json([\s\S]*?)```/) || [null, content])[1].trim();
    const parsed = JSON.parse(cleaned);
    answers = Array.isArray(parsed) ? parsed : (parsed.answers ?? []);
  } catch (e) {
    return { model, 状态: "解析失败", 错: String(e).slice(0, 80) };
  }
  const byQid = new Map(answers.map((a) => [a.qid, a]));
  let ok = 0;
  const wrong = [];
  for (const q of QUESTIONS) {
    const a = byQid.get(q.qid);
    const enc = a ? encode(q, String(a.answer ?? "")) : null;
    if (enc === q.answer) ok++;
    else wrong.push(q.qid);
  }
  return {
    model,
    状态: "OK",
    准确率: Math.round((ok / QUESTIONS.length) * 100) + "%",
    正确: ok + "/" + QUESTIONS.length,
    错题: wrong.join(","),
    ms: Date.now() - t0,
    tokens: j.usage?.total_tokens,
  };
}

const mr = await fetch(base + "/models", { headers: { Authorization: `Bearer ${key}` } });
const mj = await mr.json();
const all = (mj.data || []).map((x) => x.id);
// 只测文本对话模型
const cands = all.filter((id) => /^(doubao|deepseek|glm|kimi|qwen|minimax)/i.test(id) && !/image|video|audio|tts|asr|omni|seedream|seedance|embedding|rerank|vl/i.test(id));
console.log("候选文本模型 " + cands.length + " 个：");
for (const id of cands) console.log("  " + id);

const results = [];
for (const id of cands) {
  const r = await testModel(id);
  results.push(r);
  console.log(`\n[${id}] ${r.状态} ${r.准确率 || ""} ${r.错题 || ""} ${r.码 || ""} ${(r.错 || "").slice(0, 90)}`);
  await new Promise((r2) => setTimeout(r2, 1200));
}

const ok = results.filter((r) => r.状态 === "OK");
ok.sort((a, b) => parseInt(b.准确率) - parseInt(a.准确率));
console.log("\n=== 可用模型按准确率排序 ===");
for (const r of ok) console.log(`  ${r.准确率.padStart(4)}  ${r.模型 || r.model}  ${r.ms}ms  ${r.tokens}tok  错:${r.错题}`);
if (!ok.length) console.log("  （没有已开通的文本模型）");