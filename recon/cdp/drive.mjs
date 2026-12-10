// 用 CDP 直接驱动页面（不依赖坐标点击）。
// 用法： node drive.mjs <wsUrl> <step>
//   step = openHomework  → 打开「作业20261022」详情页
//   step = showList      → 回列表页
const [wsUrl, step] = process.argv.slice(2);

const expr = `
(async () => {
  const step = ${JSON.stringify(step)};
  const dec = (s) => String(s).replace(/&amp;/g, "&").replace(/\\\\u002F/g, "/").replace(/\\\\\\//g, "/");
  const out = { step, url: location.href };

  if (step === "showList") {
    location.href = "https://mooc1-api.chaoxing.com/work/stu-work";
    return JSON.stringify(out);
  }

  const li = [...document.querySelectorAll("ul.nav > li[data]")].find((x) => {
    const p = x.querySelector('div[role="option"] p');
    return p && p.innerText.trim() === "作业20261022";
  });
  if (!li) return JSON.stringify({ err: "列表里没有该作业", url: location.href });
  const q = {};
  new URL(li.getAttribute("data")).searchParams.forEach((v, k) => { q[k] = v; });

  const twUrl = location.origin + "/mooc-ans/work/phone/task-work?taskrefId=" + q.taskrefId +
    "&courseId=" + q.courseId + "&classId=" + q.clazzId + "&userId=" + q.userId +
    "&role=&source=0&enc_task=" + q.enc_task + "&cpi=414308353&vx=0&fromGroup=0";
  const twHtml = await (await fetch(twUrl, { credentials: "include" })).text();
  const jump = dec((twHtml.match(/\\/work\\/phone\\/doHomeWork\\?[^'"\\\\]+/) || [""])[0]);
  if (!jump) return JSON.stringify({ err: "详情页没有跳转", head: twHtml.replace(/\\s+/g, " ").slice(0, 150) });
  out["跳转"] = jump.slice(0, 140);
  location.href = location.origin + jump;
  return JSON.stringify(out);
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
console.log(JSON.stringify(r.result?.result?.value ?? r.result, null, 1));
ws.close();
process.exit(0);