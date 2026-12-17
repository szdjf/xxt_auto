import json, websocket, urllib.request

tg = json.loads(urllib.request.urlopen("http://127.0.0.1:9223/json").read().decode())
pages = [t for t in tg if t.get("type") == "page"]
if not pages:
    print("no page")
    raise SystemExit
p = pages[0]
print("URL:", p["url"][:110])

expr = r"""
(function(){
  const c = document.querySelectorAll('div.singleQuesId[data]')[1];
  if(!c) return 'no-2nd';
  const uls = [...c.querySelectorAll('ul')].map(u=>u.className||'(no class)');
  const lis = [...c.querySelectorAll('li')].map(li=>({
    cls: li.className, qid: li.getAttribute('qid'), qtype: li.getAttribute('qtype'),
    html: (li.outerHTML||'').replace(/\s+/g,' ').slice(0,260)
  }));
  return JSON.stringify({dataQid: c.getAttribute('data'), uls: uls, liCount: lis.length, lis: lis.slice(0,3)}, null, 1);
})()
"""
ws = websocket.create_connection(p["webSocketDebuggerUrl"], timeout=30)
ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {"expression": expr, "returnByValue": True}}))
while True:
    m = json.loads(ws.recv())
    if m.get("id") == 1:
        r = m.get("result", {}).get("result", {})
        print(r.get("value") or json.dumps(m, ensure_ascii=False)[:1200])
        break
ws.close()
