/**
 * USB 反向网络共享（2026-11-14）：手机无外网时，让手机 app 经 PC 出口调 AI API。
 *
 * 用法：node tests/usb-net-proxy.mjs <listenPort> <upstreamBase>
 *   例：node tests/usb-net-proxy.mjs 8787 https://dashscope.aliyuncs.com/compatible-mode/v1
 *       node tests/usb-net-proxy.mjs 8788 https://oai.endpoints.kepler.ai.cloud.ovh.net/v1
 * 配对：adb reverse tcp:<listenPort> tcp:<listenPort>
 * 手机端 baseUrl 填 http://127.0.0.1:<listenPort>/v1
 * 规则：请求路径去掉开头 /v1 后拼到 upstreamBase 上；body/头透传。
 */
import http from "node:http";
import https from "node:https";

const [listenPort, upstreamBase] = process.argv.slice(2);
if (!listenPort || !upstreamBase) {
  console.error("usage: node usb-net-proxy.mjs <port> <upstreamBase>");
  process.exit(1);
}
const UP = new URL(upstreamBase);

http.createServer((req, res) => {
  const chunks = [];
  req.on("data", (c) => chunks.push(c));
  req.on("end", () => {
    const body = Buffer.concat(chunks);
    // 手机请求 /v1/chat/completions → upstream + /chat/completions
    const path = req.url.replace(/^\/v1(?=\/|$)/, "");
    const target = UP.origin + UP.pathname.replace(/\/$/, "") + path;
    const options = {
      method: req.method,
      headers: { ...req.headers, host: UP.host },
    };
    const upstreamReq = (UP.protocol === "https:" ? https : http).request(
      target,
      options,
      (upRes) => {
        res.writeHead(upRes.statusCode ?? 502, upRes.headers);
        upRes.pipe(res);
      },
    );
    upstreamReq.setTimeout(120_000, () => {
      upstreamReq.destroy(new Error("upstream timeout 120s"));
    });
    upstreamReq.on("error", (e) => {
      res.writeHead(502, { "content-type": "application/json" });
      res.end(JSON.stringify({ proxy_error: String(e?.message ?? e) }));
    });
    if (body.length) upstreamReq.write(body);
    upstreamReq.end();
    console.log(`[${new Date().toISOString().slice(11, 19)}] ${req.method} ${req.url} -> ${target}`);
  });
}).listen(listenPort, "127.0.0.1", () => {
  console.log(`proxy up: 127.0.0.1:${listenPort} -> ${upstreamBase}`);
});
