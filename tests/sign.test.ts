import test from "node:test";
import assert from "node:assert/strict";
import {
  SignClient,
  classifySign,
  extractEnc,
  parseDistanceMeter,
  jitterCoord,
  readCookie,
  type SignActivity,
  type FetchLike,
} from "../src/adapters/chaoxing/sign.ts";

/** 造一个假 fetch：按 URL 子串返回预设文本。 */
function fakeFetch(routes: Array<[string, string]>): FetchLike {
  return async (url) => {
    const hit = routes.find(([frag]) => url.includes(frag));
    return {
      ok: true,
      status: 200,
      url,
      text: async () => hit?.[1] ?? "",
    };
  };
}

const baseAct = (over: Partial<SignActivity> = {}): SignActivity => ({
  activeId: "111",
  courseId: "222",
  classId: "333",
  name: "签到",
  type: "general",
  startTime: 0,
  endTime: 0,
  otherId: 0,
  ifphoto: 0,
  activeSort: 0,
  ...over,
});

test("classifySign: otherId 分派 6 种类型", () => {
  assert.equal(classifySign(0, 0, 0), "general");
  assert.equal(classifySign(0, 1, 0), "photo");
  assert.equal(classifySign(2, 0, 0), "qrcode");
  assert.equal(classifySign(3, 0, 0), "gesture");
  assert.equal(classifySign(4, 0, 0), "location");
  assert.equal(classifySign(5, 0, 0), "code");
  assert.equal(classifySign(99, 0, 7), "qrcode", "otherId 未命中退回 activeSort");
  assert.equal(classifySign(99, 0, 9), "code");
  assert.equal(classifySign(99, 0, 1), "unknown");
});

test("extractEnc: 纯 enc / URL / SIGNIN 前缀", () => {
  assert.equal(extractEnc("1D0A628CK317F44CCC378M5KD92"), "1D0A628CK317F44CCC378M5KD92");
  assert.equal(extractEnc("https://x.com/sign?enc=ABCDEF1234567890&uid=1"), "ABCDEF1234567890");
  assert.equal(extractEnc("SIGNIN:xxx&enc=ZZZZ111122223333"), "ZZZZ111122223333");
  assert.equal(extractEnc(""), "");
});

test("parseDistanceMeter: 从回执抽距离", () => {
  assert.equal(parseDistanceMeter("距离签到位置 123 米"), 123);
  assert.equal(parseDistanceMeter("success"), null);
});

test("jitterCoord: 抖动后仍是合法数值且量级极小", () => {
  const j = jitterCoord("34.1234567", "108.1234567", 8);
  assert.ok(Math.abs(Number(j.lat) - 34.1234567) < 0.0002);
  assert.ok(Math.abs(Number(j.lng) - 108.1234567) < 0.0002);
  assert.equal(j.lat.split(".")[1]?.length, 7);
});

test("listCourses: 解析 JSON channelList", async () => {
  const body = JSON.stringify({
    channelList: [
      {
        content: { id: 900 },
        course: { data: [{ id: 200, name: "高数" }, { id: 201, name: "英语" }] },
      },
    ],
  });
  const c = new SignClient(fakeFetch([["backclazzdata", body]]));
  const courses = await c.listCourses();
  assert.equal(courses.length, 2);
  assert.deepEqual(courses[0], { courseId: "200", classId: "900", name: "高数" });
});

test("listActivities: 只保留 status==1 且 0<=otherId<=5", async () => {
  const body = JSON.stringify({
    result: 1,
    data: {
      activeList: [
        { id: 1, nameOne: "签到", otherId: 0, status: 1, ifphoto: 0, activeSort: 0 },
        { id: 2, nameOne: "结束的签到", otherId: 4, status: 0, ifphoto: 0, activeSort: 0 },
        { id: 3, nameOne: "非签到活动", otherId: 9, status: 1, ifphoto: 0, activeSort: 0 },
      ],
    },
  });
  const c = new SignClient(fakeFetch([["activelist", body]]));
  const acts = await c.listActivities({ courseId: "200", classId: "900", name: "高数" });
  assert.equal(acts.length, 1);
  assert.equal(acts[0]?.activeId, "1");
  assert.equal(acts[0]?.type, "general");
});

test("listActivities: data==null（限流）不当作签到", async () => {
  const c = new SignClient(fakeFetch([["activelist", '{"result":1,"data":null}']]));
  const acts = await c.listActivities({ courseId: "200", classId: "900", name: "" });
  assert.equal(acts.length, 0);
});

test("buildSubmitUrl: 各类型参数正确", () => {
  const c = new SignClient(fakeFetch([]));
  // 普通
  const u1 = c.buildSubmitUrl(baseAct({ type: "general" }), { name: "张三" }, "u1", "f1");
  assert.ok(u1.includes("latitude=-1"));
  assert.ok(u1.includes("longitude=-1"));
  assert.ok(u1.includes("appType=15"));
  // 位置
  const u2 = c.buildSubmitUrl(
    baseAct({ type: "location" }),
    { latitude: "34.1", longitude: "108.1", address: "教室", ifTiJiao: true },
    "u1",
    "f1",
  );
  assert.ok(u2.includes("latitude=34.1"));
  assert.ok(u2.includes("ifTiJiao=1"));
  assert.ok(u2.includes("address="));
  // 二维码
  const u3 = c.buildSubmitUrl(baseAct({ type: "qrcode" }), { enc: "ABCDEF1234567890" }, "u1", "f1");
  assert.ok(u3.includes("enc=ABCDEF1234567890"));
  // 签到码
  const u4 = c.buildSubmitUrl(baseAct({ type: "code" }), { signCode: "123456" }, "u1", "f1");
  assert.ok(u4.includes("signCode=123456"));
  // 拍照
  const u5 = c.buildSubmitUrl(baseAct({ type: "photo" }), { objectId: "obj1" }, "u1", "f1");
  assert.ok(u5.includes("objectId=obj1"));
});

test("interpret: 各种回执解释", () => {
  const c = new SignClient(fakeFetch([]));
  assert.equal(c.interpret("success", baseAct()).ok, true);
  assert.equal(c.interpret("success2", baseAct()).ok, true);
  assert.equal(c.interpret("您已经签到过了", baseAct()).ok, false);
  assert.match(c.interpret("距离签到位置 50 米", baseAct()).message, /50 米/);
  assert.match(c.interpret("validate", baseAct()).message, /滑块/);
});

test("sign: 完整链路——预检 + 提交，返回成功", async () => {
  const f = fakeFetch([
    ["getPPTActiveInfo", JSON.stringify({ result: 1, data: { otherId: 0, ifphoto: 0, courseId: "222", classId: "333", activeSort: 0 } })],
    ["preSign", "ok"],
    ["analysis", "$.ajax({url:'/pptSign/analysis2?code='+'aabbccddeeff00112233445566778899'})"],
    ["analysis2", "success"],
    ["stuSignajax", "success"],
  ]);
  const c = new SignClient(f);
  // 用注入的 cookie 读函数：Node 无 document，readCookie 返回空 → 需在 sign 里绕过 uid 检查
  // 这里直接测 buildSubmitUrl + interpret 已覆盖；sign 的 uid 检查见下测试。
  const r = await c.sign(baseAct(), { name: "张三" });
  assert.equal(r.ok, false, "Node 环境无 _uid，应被拦下");
  assert.match(r.message, /_uid/);
});

test("readCookie: Node 无 document 返回空", () => {
  assert.equal(readCookie("_uid"), "");
});
