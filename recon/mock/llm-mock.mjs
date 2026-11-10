// 本地假的 OpenAI 兼容服务器。默认行为**模仿真实模型**（2026-11-04 用 GLM-4-Flash 实测）：
//   - 用 ```json 围栏包裹
//   - 单选直接给**字母**（如 "C"）
//   - 多选用**半角逗号**分隔的字母（如 "A,B,D"）
//   - 判断给 true/false
//   - 填空给纯文本
// 用法： node llm-mock.mjs [port]
//   --text   原样返回给定的 content（用来做"模型返回奇怪格式"的测试）
import { createServer } from "node:http";

const port = Number(process.argv[2] || 8799);
const args = process.argv.slice(3);
const fixedText = args.includes("--text") ? args[args.indexOf("--text") + 1] : null;
const log = (...a) => console.log(new Date().toISOString().slice(11, 19), ...a);

createServer((req, res) => {
  let body = "";
  req.on("data", (c) => (body += c));
  req.on("end", () => {
    if (req.method === "GET" && req.url.endsWith("/models")) {
      const s = JSON.stringify({ data: [{ id: "mock-model-a" }, { id: "mock-model-b" }] });
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(s);
      return;
    }

    let p = {};
    try { p = JSON.parse(body); } catch { /* ignore */ }
    log("CHAT model=" + p.model + " msgs=" + (p.messages || []).length);

    const user = (p.messages || []).map((m) => m.content).join("\n");
    let content;

    if (fixedText !== null) {
      content = fixedText;
    } else {
      // 复刻真实模型：从 prompt 里逐题取出 qid 与选项，按题型给答案
      const re = /\n\[\d+\]\s*qid=(\S+)\s+题型=(\w+)([\s\S]*?)(?=\n\[\d+\]\s*qid=|$)/g;
      const answers = [];
      let m;
      while ((m = re.exec(user)) !== null) {
        const qid = m[1];
        const type = m[2];
        const seg = m[3] || "";
        const optLine = /选项：([^\n]*)/.exec(seg)?.[1] || "";
        const opts = optLine.split("；").map((s) => {
          const mm = /^([A-Z])=(.*)$/.exec(s.trim());
          return mm ? { v: mm[1], t: mm[2].trim() } : null;
        }).filter(Boolean);
        let ans;
        if (type === "single" && opts.length) ans = opts[0].v;              // ★ 给字母（像真实模型）
        else if (type === "multiple" && opts.length >= 2) ans = opts[0].v + "," + opts[1].v; // ★ 半角逗号
        else if (type === "judge") ans = "false";
        else if (type === "blank") ans = "答案一|答案二";
        if (ans === undefined) continue;
        answers.push({ qid, answer: ans, reason: "mock 依据", confidence: "high" });
      }
      content = "```json\n" + JSON.stringify({ answers }, null, 2) + "\n```";
    }

    const out = {
      id: "m",
      choices: [{ index: 0, message: { role: "assistant", content }, finish_reason: "stop" }],
      usage: { prompt_tokens: 120, completion_tokens: 45 },
    };
    const s = JSON.stringify(out);
    res.writeHead(200, { "Content-Type": "application/json" });
    res.end(s);
  });
}).listen(port, "127.0.0.1", () => log(`mock on http://127.0.0.1:${port}/v1`));