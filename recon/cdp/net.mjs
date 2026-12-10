// 用 CDP 抓一段时间的网络请求（给"接口形态侦察"用）。
// 用法： node net.mjs <wsUrl> <秒数> [--bodies]
// 输出：每条请求一行 JSON（含 method/status/mime/url，以及对 XHR/fetch/document 的响应体片段）
//
// 说明：只读监听，不改请求。响应体默认截断 1800 字符，避免刷屏；
//      可能会包含账号相关数据，落盘时自行注意。
const [wsUrl, secondsArg, ...flags] = process.argv.slice(2);
const seconds = Number(secondsArg || 30);
const wantBodies = flags.includes("--bodies");

if (!wsUrl) {
  console.error("usage: node net.mjs <wsUrl> <seconds> [--bodies]");
  process.exit(1);
}

const ws = new WebSocket(wsUrl);
const reqs = new Map(); // requestId -> info
let id = 0;
const pending = []; // 待取 body 的 requestId

const send = (method, params) => ws.send(JSON.stringify({ id: ++id, method, params }));

const skipMime = /image\/|font\/|text\/css|javascript/;
const interesting = /json|html|xml|x-www-form-urlencoded|plain/;

ws.onopen = () => {
  send("Network.enable", { maxTotalBufferSize: 50 * 1024 * 1024 });
  send("Page.enable", {});
  send("Runtime.enable", {});
  console.error("# network capture started, " + seconds + "s");
};

ws.onmessage = (ev) => {
  let msg;
  try { msg = JSON.parse(ev.data); } catch { return; }

  if (msg.id && msg.result && msg.result.body !== undefined) {
    const info = reqs.get(msg.__reqId);
    if (info) {
      const body = msg.result.body || "";
      info.body = msg.result.base64Encoded ? "<base64>" : body.slice(0, 1800);
      console.log(JSON.stringify(info));
    }
    return;
  }
  if (!msg.method) return;

  if (msg.method === "Network.requestWillBeSent") {
    const p = msg.params;
    reqs.set(p.requestId, {
      method: p.request.method,
      url: p.request.url,
      type: p.type,
      postData: p.request.postData ? String(p.request.postData).slice(0, 700) : undefined,
    });
    return;
  }

  if (msg.method === "Network.responseReceived") {
    const p = msg.params;
    const info = reqs.get(p.requestId);
    if (!info) return;
    info.status = p.response.status;
    info.mime = p.response.mimeType;
    if (skipMime.test(p.response.mimeType || "")) {
      info.skipped = true;
      console.log(JSON.stringify(info));
      reqs.delete(p.requestId);
      return;
    }
    if (wantBodies && interesting.test(p.response.mimeType || "")) {
      pending.push({ requestId: p.requestId, __reqId: p.requestId });
      send("Network.getResponseBody", { requestId: p.requestId });
    } else {
      console.log(JSON.stringify(info));
      reqs.delete(p.requestId);
    }
    return;
  }

  if (msg.method === "Network.loadingFailed") {
    const info = reqs.get(msg.params.requestId);
    if (info) {
      info.failed = msg.params.errorText;
      console.log(JSON.stringify(info));
      reqs.delete(msg.params.requestId);
    }
  }
};

ws.onerror = (e) => {
  console.error("WS_ERROR: " + String((e && e.message) || e));
  process.exit(2);
};

setTimeout(() => {
  console.error("# network capture finished");
  for (const [, info] of reqs) console.log(JSON.stringify(info));
  process.exit(0);
}, seconds * 1000);