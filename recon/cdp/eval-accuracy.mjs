// 评估真模型在**真实学习通作业题**上的准确率。
// 用法： node eval-accuracy.mjs <baseUrl> <model>
import { readFileSync } from "node:fs";

const base = (process.argv[2] || "").replace(/\/$/, "");
const model = process.argv[3] || "glm-4-flash";

function keyFromEnv(name) {
  try {
    const txt = readFileSync("E:/jobfeed/.env", "utf8");
    const m = new RegExp("^\\s*" + name + "\\s*=\\s*(.+?)\\s*$", "m").exec(txt);
    return m ? m[1].replace(/\r/g, "").replace(/^["']|["']$/g, "").trim() : "";
  } catch {
    return "";
  }
}
const key = (() => {
  const n = process.env.EVAL_KEY_NAME;
  if (n === "ARK") {
    try {
      const t = readFileSync("E:/python_project/应用agent学习/vibecoding项目/roadmap-daily-planner/.env", "utf8");
      const m = new RegExp("^\\s*ARK_API_KEY\\s*=\\s*(.+?)\\s*$", "m").exec(t);
      return m ? m[1].replace(/\r/g, "").trim() : "";
    } catch { return ""; }
  }
  return keyFromEnv(n || "GLM_API_KEY");
})();

// ── 真实作业题（来自学习通实测，2026-11-04）＋ 人工核对的正确答案 ──
const BANK = [
  {
    qid: "t1", type: "single",
    stem: "以下( )协议用来将电子邮件下载到客户机。",
    options: [["A","SMTP"],["B","IMAP4"],["C","POP3"],["D","MIME"]],
    answer: "C", note: "POP3 是下载协议；IMAP4 是同步，SMTP 是发送",
  },
  {
    qid: "t2", type: "multiple",
    stem: "Linux 下可用哪些 MTA 服务器( )",
    options: [["A","Postfix"],["B","qmail"],["C","imap"],["D","sendmail"]],
    answer: "ABD", note: "imap 是 IMAP4 客户端，不是 MTA",
  },
  {
    qid: "t3", type: "single",
    stem: "用来控制 Postfix 服务器邮件中继的文件是( )",
    options: [["A","main.cf"],["B","master.cf"],["C","postfix.cf"],["D","/etc/names"]],
    answer: "A", note: "Postfix 主配置是 main.cf",
  },
  {
    qid: "t4", type: "single",
    stem: "默认的邮件别名数据库文件是( )",
    options: [["A","/etc/aliases"],["B","/etc/mail.rc"],["C","/etc/hosts"],["D","/etc/passwd"]],
    answer: "A", note: "aliases 是默认别名字典",
  },
  {
    qid: "t5", type: "judge",
    stem: "判断：TCP/IP 是 OSI 参考模型的第七层协议栈。",
    options: [["true","对"],["false","错"]],
    answer: "false", note: "TCP/IP 是第四层（网络层）",
  },
  {
    qid: "t6", type: "single",
    stem: "( )不是邮件系统的组成部分。",
    options: [["A","用户代理"],["B","邮件发送服务器"],["C","邮件转发服务器"],["D","邮件路由器"]],
    answer: "D", note: "邮件路由器属于 IP 层，不是邮件系统组件",
  },
  {
    qid: "t7", type: "multiple",
    stem: "Postfix 常用 MTA 软件有( )",
    options: [["A","sendmail"],["B","qmail"],["C","postfix"],["D","imap"]],
    answer: "ABC", note: "三个都是 MTA",
  },
  {
    qid: "t8", type: "single",
    stem: "监听队列 listen=YES 的配置文件是( )",
    options: [["A","main.cf"],["B","master.cf"],["C","resolver.cf"],["D","ftpusers"]],
    answer: "B", note: "master.cf 里配队列监听",
  },
  {
    qid: "t9", type: "multiple",
    stem: "Access 数据库中访问控制操作有( )",
    options: [["A","OK"],["B","REJECT"],["C","DENY"],["D","ALLOW"]],
    answer: "ABC", note: "OK/REJECT/DENY 是 tcp_wrappers 风格",
  },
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

// 编码：文本 / 字母 都认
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

const out = { base, model, 结果: [] };

const res = await fetch(base + "/chat/completions", {
  method: "POST",
  headers: { Authorization: `Bearer ${key}`, "Content-Type": "application/json" },
  body: JSON.stringify({
    model,
    temperature: 0.2,
    messages: [
      { role: "system", content: SYSTEM },
      { role: "user", content: buildPrompt(BANK) },
    ],
  }),
});
const txt = await res.text();
if (!res.ok) {
  out.错误 = txt.slice(0, 300);
  console.log(JSON.stringify(out, null, 2));
  process.exit(1);
}
const j = JSON.parse(txt);
const content = j.choices?.[0]?.message?.content ?? "";
out.原始输出 = content;
out.usage = j.usage;

let answers = [];
try {
  const cleaned = (content.match(/```json([\s\S]*?)```/) || [null, content])[1].trim();
  const parsed = JSON.parse(cleaned);
  answers = Array.isArray(parsed) ? parsed : (parsed.answers ?? []);
} catch (e) {
  out.解析错误 = String(e);
}

const byQid = new Map(answers.map((a) => [a.qid, a]));
let ok = 0, encFail = 0;
for (const q of BANK) {
  const a = byQid.get(q.qid);
  const raw = a ? String(a.answer ?? "") : "";
  const enc = a ? encode(q, raw) : null;
  const correct = enc !== null && enc === q.answer;
  if (correct) ok++;
  if (a && enc === null) encFail++;
  out.结果.push({
    qid: q.qid,
    题: q.stem.slice(0, 26),
    类型: q.type,
    模型答: raw.slice(0, 40),
    编码: enc,
    正确答案: q.answer,
    对错: a ? (correct ? "✓" : "✗") : "(缺)",
    置信度: a?.confidence ?? "-",
  });
}
out.统计 = { 总题: BANK.length, 正确: ok, 准确率: Math.round((ok / BANK.length) * 100) + "%", 编码失败: encFail };
out.耗时ms = j.usage ? undefined : undefined;
console.log(JSON.stringify(out, null, 2));