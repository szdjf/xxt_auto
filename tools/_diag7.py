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
  return d2.documentElement.outerHTML.slice(0, 4600);
})()
"""
ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {"expression": JS, "returnByValue": True}}))
while True:
    m = json.loads(ws.recv())
    if m.get("id") == 1:
        print(m.get("result", {}).get("result", {}).get("value"))
        break
ws.close()
