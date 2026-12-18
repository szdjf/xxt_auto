import json, urllib.request, websocket

targets = json.load(urllib.request.urlopen("http://127.0.0.1:9223/json"))
ts = [t for t in targets if t.get("type") == "page"]
ws = websocket.create_connection(ts[0]["webSocketDebuggerUrl"], timeout=25)

JS = r"""
(() => {
  const out = [];
  const walk = (doc, depth) => {
    if (depth > 3) return;
    const pad = '  '.repeat(depth);
    let ifr = [];
    try { ifr = [...doc.querySelectorAll('iframe')]; } catch (e) { return; }
    for (const f of ifr) {
      let ok = true, inner = null;
      try { inner = f.contentDocument; } catch (e) { ok = false; }
      const b = inner && inner.body ? inner.body.innerText.replace(/\s+/g,' ').slice(0,120) : '';
      out.push(pad + 'IFRAME depth=' + depth + ' src=' + (f.getAttribute('src')||'').slice(0,100) + ' 同源=' + ok + ' text="' + b + '" len=' + (inner && inner.body ? inner.body.innerHTML.length : -1));
      if (inner) walk(inner, depth + 1);
    }
    if (depth === 1) {
      out.push('  片段: ' + (doc.body ? doc.body.innerHTML.replace(/\s+/g,' ').slice(0, 700) : ''));
    }
  };
  walk(document, 0);
  return out.join('\n');
})()
"""

ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {"expression": JS, "returnByValue": True}}))
while True:
    msg = json.loads(ws.recv())
    if msg.get("id") == 1:
        print(msg.get("result", {}).get("result", {}).get("value") or json.dumps(msg)[:1500])
        break
ws.close()
