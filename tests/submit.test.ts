/**
 * 答案编码与提交结果解析的单元测试。
 * 跑法： npm test
 */

import { test } from "node:test";
import assert from "node:assert/strict";

import { encodeAnswer, applyAnswer } from "../src/adapters/chaoxing/submit.ts";

const OPTS = [
  { value: "A", label: "SMTP" },
  { value: "B", label: "IMAP4" },
  { value: "C", label: "POP3" },
  { value: "D", label: "MIME" },
];

test("单选：答选项文本 → 字母", () => {
  assert.equal(encodeAnswer("single", "SMTP", OPTS), "A");
  assert.equal(encodeAnswer("single", "POP3", OPTS), "C");
});

// ── 填空题字段（2026-11-04 修：填空题之前全是空）─────────────────

test("填空题：两个空要写成两个字段", () => {
  const body = new URLSearchParams();
  applyAnswer(body, {
    qid: "406050610",
    typeCode: "2",
    answerFields: ["answer4060506101", "answer4060506102"],
    value: "第一空|第二空",
  });
  assert.equal(body.get("answer4060506101"), "第一空");
  assert.equal(body.get("answer4060506102"), "第二空");
});

test("填空题：三个空", () => {
  const body = new URLSearchParams();
  applyAnswer(body, {
    qid: "406050608",
    typeCode: "2",
    answerFields: ["answer4060506081", "answer4060506082"],
    value: "甲|乙",
  });
  assert.equal(body.get("answer4060506081"), "甲");
  assert.equal(body.get("answer4060506082"), "乙");
});

test("填空题：模型只给了一个值，第二个空留空（不编造）", () => {
  const body = new URLSearchParams();
  applyAnswer(body, {
    qid: "q1",
    typeCode: "2",
    answerFields: ["answerq11", "answerq12"],
    value: "只有第一个",
  });
  assert.equal(body.get("answerq11"), "只有第一个");
  assert.equal(body.get("answerq12"), "");
});

test("填空题：不能写成 answer{qid}（那个字段不存在）", () => {
  const body = new URLSearchParams();
  applyAnswer(body, {
    qid: "406050609",
    typeCode: "2",
    answerFields: ["answer4060506091"],
    value: "根号三",
  });
  assert.equal(body.get("answer406050609"), null, "不该出现无后缀字段");
  assert.equal(body.get("answer4060506091"), "根号三");
});

test("单选/判断：单字段直接写", () => {
  const body = new URLSearchParams();
  applyAnswer(body, {
    qid: "q2",
    typeCode: "0",
    answerFields: ["answerq2"],
    value: "C",
  });
  assert.equal(body.get("answerq2"), "C");
});

test("多选：字段是 answers{qid}（两个 s）", () => {
  const body = new URLSearchParams();
  applyAnswer(body, {
    qid: "q3",
    typeCode: "1",
    answerFields: ["answersq3"],
    value: "ABD",
  });
  assert.equal(body.get("answersq3"), "ABD");
});

test("单选：直接给字母也能认", () => {
  assert.equal(encodeAnswer("single", "B", OPTS), "B");
});

test("单选：认不出的选项返回 null（宁可不写）", () => {
  assert.equal(encodeAnswer("single", "HTTP", OPTS), null);
  assert.equal(encodeAnswer("single", "", OPTS), null);
});

test("单选：给了多个答案返回 null", () => {
  assert.equal(encodeAnswer("single", "SMTP、POP3", OPTS), null);
});

test("多选：多个文本 → 升序拼接字母", () => {
  assert.equal(encodeAnswer("multiple", "POP3、SMTP", OPTS), "AC");
  assert.equal(encodeAnswer("multiple", "MIME、SMTP、POP3", OPTS), "ACD");
  assert.equal(encodeAnswer("multiple", "D、A", OPTS), "AD");
});

test("多选：只给一个返回 null（页面要求 ≥2）", () => {
  assert.equal(encodeAnswer("multiple", "SMTP", OPTS), null);
});

test("判断：中文与英文都能转", () => {
  assert.equal(encodeAnswer("judge", "对", []), "true");
  assert.equal(encodeAnswer("judge", "错", []), "false");
  assert.equal(encodeAnswer("judge", "true", []), "true");
  assert.equal(encodeAnswer("judge", "false", []), "false");
  assert.equal(encodeAnswer("judge", "也许", []), null);
});

test("填空：原样保留（各空用 | 分隔）", () => {
  assert.equal(encodeAnswer("blank", "a|b", []), "a|b");
  assert.equal(encodeAnswer("blank", "答案", []), "答案");
});

test("模型直接给选项字母（实测 GLM 会这样）", () => {
  // 单选给 "C"（不是 "POP3"）→ 必须认得出
  assert.equal(encodeAnswer("single", "C", OPTS), "C");
  // 多选给 "A,B,D"（半角逗号 + 字母）→ 升序拼接
  const multi = [
    { value: "A", label: "Postfix" },
    { value: "B", label: "qmail" },
    { value: "C", label: "imap" },
    { value: "D", label: "sendmail" },
  ];
  assert.equal(encodeAnswer("multiple", "A,B,D", multi), "ABD");
  // 字母大小写不一致
  assert.equal(encodeAnswer("single", "c", OPTS), "C");
});

test("模型给既不是文本也不是字母 → 认不出（返回 null，留人工）", () => {
  assert.equal(encodeAnswer("single", "HTTP", OPTS), null);
  assert.equal(encodeAnswer("multiple", "A,HTTP", OPTS), null);
});

test("简答等文本题不由本函数编码", () => {
  assert.equal(encodeAnswer("short", "一段话", []), null);
});

test("题型码与归一化题型等价", () => {
  assert.equal(encodeAnswer("0", "SMTP", OPTS), "A");
  assert.equal(encodeAnswer("1", "SMTP、POP3", OPTS), "AC");
  assert.equal(encodeAnswer("3", "对", []), "true");
  assert.equal(encodeAnswer("2", "a|b", []), "a|b");
});
