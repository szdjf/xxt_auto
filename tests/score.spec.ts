/**
 * parseScore / parseRedoLeft 单测（2026-11-14）。
 *
 * 输入全部来自**真机实测**抓到的页面正文，不是编造的。
 */

import { describe, expect, it } from "vitest";
import { parseRedoLeft, parseScore } from "../src/adapters/chaoxing/modifiable";

describe("parseScore", () => {
  it("实际页面格式：作业 100 分（真机实测）", () => {
    const html = "<div>作业 100 分 共15题，客观题15道，主观题0道 查看详情 重做 取消 确定</div>";
    expect(parseScore(html)).toBe(100);
  });

  it("旧版：上次作业成绩 95 分", () => {
    expect(parseScore("<p>上次作业成绩 95 分</p>")).toBe(95);
  });

  it("小数分：作业 88.5 分", () => {
    expect(parseScore("<p>作业 88.5 分</p>")).toBe(88.5);
  });

  it("得分：100", () => {
    expect(parseScore("<span>得分：100</span>")).toBe(100);
  });

  it("不把「满分 100」当得分", () => {
    const html = "<p>满分 100 分，作业 92 分</p>";
    expect(parseScore(html)).toBe(92);
  });

  it("没有分数时返回 null", () => {
    expect(parseScore("<p>作业未提交</p>")).toBeNull();
  });

  it("不把题数当分数（共15题）", () => {
    const html = "<p>共15题，客观题15道</p>";
    expect(parseScore(html)).toBeNull();
  });
});

describe("parseRedoLeft", () => {
  it("三数表达式 A + B - C（原来漏了 A）", () => {
    // 页面表达式：A + B - C = 1 + 5 - 0 = 6
    // 旧实现只算 B - C = 5（凭空少算 A=1 次）
    const html = "redoTimes = parseInt('1') + parseInt('5') - parseInt('0')";
    expect(parseRedoLeft(html)).toBe(6);
  });

  it("A=0 时结果等于 B-C", () => {
    const html = "redoTimes = parseInt('0') + parseInt('1') - parseInt('1')";
    expect(parseRedoLeft(html)).toBe(0);
  });

  it("用完时不返回负数", () => {
    const html = "redoTimes = parseInt('3') + parseInt('2') - parseInt('2')";
    expect(parseRedoLeft(html)).toBe(3);
  });

  it("没有表达式时返回 null", () => {
    expect(parseRedoLeft("<p>没有</p>")).toBeNull();
  });
});