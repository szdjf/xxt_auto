// 用真实的 OpenAI 兼容厂商验证「Solver 的 prompt + JSON 解析 + 编码」这条链路。
// 用法： node llm-real-test.mjs <baseUrl> <apiKey> [model]
import { readFileSync } from "node:fs";

const base = (process.argv[2] || "").replace(/\/$/, "");
// ⚠️ PowerShell 会**吞掉空参数**（"" 传不进去），所以 key 只从环境变量或 .env 取，
//    命令行只传 base 与 model。
const apiKeyArg = process.env.LLM_TEST_KEY || "";
const model = process.argv[3] || "glm-4-flash";

// 从 E:\jobfeed\.env 读 key（避免命令行里出现明文）
function keyFromEnv(file, name) {
  try {
    const txt = readFileSync(file, "utf8");
    // ⚠️ .env 可能是 CRLF → 值后面会带 \r，要一起剥掉
    const m = new RegExp("^\\s*" + name + "\\s*=\\s*(.+?)\\s*$", "m").exec(txt);
    return m ? m[1].replace(/\r/g, "").replace(/^["']|["']$/g, "").trim() : "";
  } catch {
    return "";
  }
}
const key =
  apiKeyArg ||
  keyFromEnv("E:/jobfeed/.env", "GLM_API_KEY") ||
  keyFromEnv("E:/jobfeed/.env", "SENSENOVA_API_KEY");
if (!key) {
  console.error("没找到 key（GLM_API_KEY / SENSENOVA_API_KEY）");
  process.exit(1);
}
console.error(`[debug] base=${base} model=${model} key前缀=${key.slice(0, 6)} 长度=${key.length}`);

// ── 复用真实的题目（来自学习通实测）────────────────────────────
const QUESTIONS = [
  {
    qid: "405691362",
    type: "single",
    stem: "以下( )协议用来将电子邮件下载到客户机。",
    options: [
      { value: "A", label: "SMTP" },
      { value: "B", label: "IMAP4" },
      { value: "C", label: "POP3" },
      { value: "D", label: "MIME" },
    ],
  },
  {
    qid: "405691368",
    type: "multiple",
    stem: "Linux 下可用哪些 MTA 服务器( )",
    options: [
      { value: "A", label: "Postfix" },
      { value: "B", label: "qmail" },
      { value: "C", label: "imap" },
      { value: "D", label: "sendmail" },
    ],
  },
  {
    qid: "406685407",
    type: "judge",
    stem: "判断：TCP/IP 是 OSI 参考模型的第七层协议栈。",
    options: [
      { value: "true", label: "对" },
      { value: "false", label: "错" },
    ],
  },
  {
    qid: "405690105",
    type: "blank",
    stem: "ftp 命令的格式如下:____。",
    blanks: 1,
    options: [],
  },
];

// ── 与 Kotlin Solver.buildUserPrompt 完全一致的 prompt 构造 ────
function buildUserPrompt(questions) {
  let s = `共 ${questions.length} 道题，请逐题作答：\n`;
  questions.forEach((q, i) => {
    s += `\n[${i + 1}] qid=${q.qid}  题型=${q.type}`;
    if (q.blanks > 0) s += `（${q.blanks} 空）`;
    s += `\n题干：${q.stem || "（无文字，图片题）"}`;
    if (q.options.length) {
      s += `\n选项：${q.options.map((o) => `${o.value}=${o.label}`).join("；")}`;
    }
    s += "\n";
  });
  s += `\n请输出 JSON，answers 数组长度必须是 ${questions.length}，qid 必须与上面一致。`;
  return s;
}

const SYSTEM_PROMPT = `你是考试答题助手。根据给出的题目直接给出答案，只输出 JSON，不要任何解释性文字。
输出格式（必须严格遵守）：
{"answers":[{"qid":"题目id","answer":"答案","reason":"一句话理由","confidence":"high|medium|low"}]}
规则：
- answer 必须只包含答案本身，不要复述题目。
- 单选题 answer 填选项的内容文本；多选题填多个选项内容，用"、"分隔；判断题填"对"或"错"；填空题按空位顺序用"|"分隔。
- 拿不准就把 confidence 填 low 或 medium，不要编造。`;

const out = { base, model, 步骤: [] };

// ① 连通性 + 模型列表
try {
  const mr = await fetch(base + "/models", { headers: { Authorization: `Bearer ${key}` } });
  out.models状态 = mr.status;
  if (mr.ok) {
    const mj = await mr.json();
    out.可用模型 = (mj.data || []).map((x) => x.id).slice(0, 12);
  }
} catch (e) {
  out.步骤.push("models 失败：" + e.message);
}

// ② 真实调用
try {
  const t0 = Date.now();
  const res = await fetch(base + "/chat/completions", {
    method: "POST",
    headers: {
      Authorization: `Bearer ${key}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify({
      model,
      temperature: 0.2,
      messages: [
        { role: "system", content: SYSTEM_PROMPT },
        { role: "user", content: buildUserPrompt(QUESTIONS) },
      ],
    }),
  });
  const txt = await res.text();
  out.步骤.push(`chat 状态=${res.status} 用时=${Date.now() - t0}ms`);
  if (!res.ok) {
    out.错误响应 = txt.slice(0, 400);
  } else {
    const j = JSON.parse(txt);
    const content = j.choices?.[0]?.message?.content ?? "";
    out.模型原始输出 = content;
    out.usage = j.usage;

    // ③ 用与 Kotlin 端同样的规则解析（复刻 JsonExtract + Solver.parseAnswers）
    const m = content.match(/```json([\s\S]*?)```/);
    const cleaned = (m ? m[1] : content).trim();
    let answers = [];
    try {
      const arr = JSON.parse(cleaned);
      answers = Array.isArray(arr) ? arr : (arr.answers ?? []);
    } catch (e) {
      out.步骤.push("JSON 解析失败：" + e.message);
    }
    out.解析出答案数 = answers.length;

    // ④ 编码（复刻 encodeAnswer 的规则）
    const byQid = new Map(QUESTIONS.map((q) => [q.qid, q]));
    out.编码结果 = [];
    for (const a of answers) {
      const q = byQid.get(a.qid);
      if (!q) {
        out.编码结果.push({ qid: a.qid, ok: false, 原因: "qid 对不上" });
        continue;
      }
      const raw = String(a.answer ?? "").trim();
      let enc = null;
      if (q.type === "single" || q.type === "multiple") {
        const parts = raw.split(/[、,，\s]+/).filter((s) => s.trim().length > 0);
        const letters = [];
        for (const p of parts) {
          const hit = q.options.find((o) => o.label.trim() === p.trim() || o.value === p.trim());
          if (!hit) { letters.length = 0; break; }
          letters.push(hit.value);
        }
        if (letters.length === 0) {
          out.编码结果.push({ qid: a.qid, ok: false, 原因: `认不出选项：${raw}`, 原值: raw });
          continue;
        }
        if (q.type === "single") {
          if (letters.length !== 1) {
            out.编码结果.push({ qid: a.qid, ok: false, 原因: "单选却给了多个", 原值: raw });
            continue;
          }
          enc = letters[0];
        } else {
          if (letters.length < 2) {
            out.编码结果.push({ qid: a.qid, ok: false, 原因: "多选只给一个", 原值: raw });
            continue;
          }
          enc = [...new Set(letters)].sort().join("");
        }
      } else if (q.type === "judge") {
        enc = raw === "对" ? "true" : raw === "错" ? "false" : raw.toLowerCase() === "true" ? "true" : raw.toLowerCase() === "false" ? "false" : null;
      } else {
        enc = raw;
      }
      out.编码结果.push({ qid: a.qid, ok: enc !== null, 编码值: enc, 原值: raw, 置信度: a.confidence });
    }
    out.全部编码成功 = out.编码结果.every((x) => x.ok);
  }
} catch (e) {
  out.步骤.push("调用失败：" + e.message);
}

console.log(JSON.stringify(out, null, 2));