import json, time, urllib.request, websocket

LOOK = ("https://mooc1.chaoxing.com/mooc-ans/course/234909587.html"
        "?_from_=265974101_151632589_403963934_e1f328376076dc17a713aaf0f825ff37&rtag=&_fromV2_=")


def pages():
    return [t for t in json.load(urllib.request.urlopen("http://127.0.0.1:9223/json")) if t.get("type") == "page"]


ts = pages()
ws = websocket.create_connection(ts[0]["webSocketDebuggerUrl"], timeout=20)
ws.send(json.dumps({"id": 1, "method": "Page.navigate", "params": {"url": LOOK}}))
time.sleep(1)
try:
    ws.close()
except Exception:
    pass
time.sleep(11)

ts = pages()
print("targets:", [(t.get("url", "")[:90]) for t in ts])
if not ts:
    raise SystemExit("no target")
ws = websocket.create_connection(ts[0]["webSocketDebuggerUrl"], timeout=25)
JS = r"""(() => {
  const out = ['URL=' + location.href.slice(0, 160)];
  out.push('title=' + document.title);
  out.push('bodyLen=' + (document.body ? document.body.innerHTML.length : -1));
  out.push('iframe数=' + document.querySelectorAll('iframe').length);
  [...document.querySelectorAll('iframe')].slice(0,5).forEach(f => out.push('  iframe=' + (f.getAttribute('src')||'').slice(0,120)));
  out.push('正文=' + (document.body ? document.body.innerText.replace(/\s+/g,' ').slice(0, 300) : ''));
  return out.join('\n');
})()"""
ws.send(json.dumps({"id": 2, "method": "Runtime.evaluate", "params": {"expression": JS, "returnByValue": True}}))
while True:
    m = json.loads(ws.recv())
    if m.get("id") == 2:
        print(m.get("result", {}).get("result", {}).get("value") or json.dumps(m["result"])[:600])
        break
ws.close()
