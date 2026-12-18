import json, urllib.request, websocket

targets = json.load(urllib.request.urlopen("http://127.0.0.1:9223/json"))
ts = [t for t in targets if t.get("type") == "page"]
ws = websocket.create_connection(ts[0]["webSocketDebuggerUrl"], timeout=30)

JS = r"""
(() => {
  const f1 = document.querySelector('.ans-attach-ct iframe');
  let d1 = f1 && f1.contentDocument;
  const f2 = d1 && d1.querySelector('iframe');
  let d2 = f2 && f2.contentDocument;
  if (!d2) return 'no d2';
  const w = d2.defaultView;
  const p = w.parent;
  const data = p && p.data;
  const out = [];
  out.push('parent.data keys=' + (data ? Object.keys(data).slice(0, 25).join(',') : '无'));
  if (data) out.push('id=' + data.id + ' title=' + data.title + ' cover=' + (data.coverurl || '').slice(0, 60));
  const from = '265974101_151632589_403963934_e1f328376076dc17a713aaf0f825ff37';
  if (data) out.push('lookUrl=https://mooc1.chaoxing.com/mooc-ans/course/' + data.id + '.html?_from_=' + from + '&rtag=&_fromV2_=');
  // 顺便看顶层有没有 read 的 jobid
  return out.join('\n');
})()
"""
ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {"expression": JS, "returnByValue": True}}))
while True:
    m = json.loads(ws.recv())
    if m.get("id") == 1:
        print(m.get("result", {}).get("result", {}).get("value") or json.dumps(m)[:800])
        break
ws.close()
