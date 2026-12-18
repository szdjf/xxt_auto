import json, urllib.request, websocket

targets = json.load(urllib.request.urlopen("http://127.0.0.1:9223/json"))
ts = [t for t in targets if t.get("type") == "page"]
print("targets:", [(t.get("url", "")[:70]) for t in ts])
if not ts:
    raise SystemExit("no page target")
ws = websocket.create_connection(ts[0]["webSocketDebuggerUrl"], timeout=25)

JS = r"""
(() => {
  const out = [];
  const conts = document.querySelectorAll('.ans-attach-ct');
  out.push('页面: ' + location.href.slice(0, 130));
  out.push('ans-attach-ct 数量: ' + conts.length);
  conts.forEach((c, i) => {
    const t = (c.innerText || '').replace(/\s+/g, ' ').trim().slice(0, 80);
    out.push(`  [${i}] class="${c.className}" text="${t}"`);
    c.querySelectorAll('iframe').forEach(f => out.push('     iframe: ' + (f.getAttribute('src') || '').slice(0, 110)));
  });
  out.push('.ans-job-finished 命中: ' + document.querySelectorAll('.ans-job-finished').length);
  // mArg attachments
  const html = document.documentElement.outerHTML;
  const m = /"attachments"\s*:\s*(\[[\s\S]{0,1500}?\])/.exec(html);
  if (m) {
    try {
      const arr = JSON.parse(m[1]);
      arr.forEach(a => out.push(`  ATT jobid=${a.jobid} type=${a.type} job=${JSON.stringify(a.job)} name=${(a.property && a.property.name) || ''}`));
    } catch (e) { out.push('ATT 解析失败 ' + e.message); }
  } else { out.push('未找到 attachments JSON'); }
  return out.join('\n');
})()
"""

ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {"expression": JS, "returnByValue": True}}))
while True:
    msg = json.loads(ws.recv())
    if msg.get("id") == 1:
        r = msg.get("result", {}).get("result", {})
        print(r.get("value") or json.dumps(msg)[:1500])
        break
ws.close()
