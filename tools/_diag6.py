import json, time, urllib.request, websocket

targets = json.load(urllib.request.urlopen("http://127.0.0.1:9223/json"))
ts = [t for t in targets if t.get("type") == "page"]
ws = websocket.create_connection(ts[0]["webSocketDebuggerUrl"], timeout=30)


def ev(expr):
    ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate",
                        "params": {"expression": expr, "returnByValue": True, "awaitPromise": True}}))
    while True:
        m = json.loads(ws.recv())
        if m.get("id") == 1:
            r = m.get("result", {}).get("result", {})
            return r.get("value") if r.get("value") is not None else json.dumps(m.get("result"))[:600]


FIND = r"""
(() => {
  const out = [];
  const f1 = document.querySelector('.ans-attach-ct iframe');
  let d1 = f1 && f1.contentDocument;
  if (!d1) return 'no inner doc';
  const f2 = d1.querySelector('iframe');
  let d2 = f2 && f2.contentDocument;
  out.push('d2 url=' + (f2 ? f2.src.slice(0, 120) : '无'));
  if (!d2) return out.join('\n');
  const all = [...d2.querySelectorAll('a,button,div,span')];
  const hit = all.filter(e => (e.innerText || '').trim() === '去阅读');
  out.push('“去阅读”命中 ' + hit.length);
  hit.forEach(e => out.push('  ' + e.outerHTML.slice(0, 260).replace(/\s+/g, ' ')));
  return out.join('\n');
})()
"""

print(ev(FIND))

CLICK = r"""
(() => {
  const f1 = document.querySelector('.ans-attach-ct iframe');
  let d1 = f1 && f1.contentDocument;
  const f2 = d1 && d1.querySelector('iframe');
  let d2 = f2 && f2.contentDocument;
  if (!d2) return 'no d2';
  const el = [...d2.querySelectorAll('a,button,div,span')].find(e => (e.innerText || '').trim() === '去阅读');
  if (!el) return 'not found';
  el.click();
  return 'clicked <' + el.tagName + '>';
})()
"""
print(ev(CLICK))
time.sleep(5)

AFTER = r"""
(() => {
  const out = ['顶层URL=' + location.href.slice(0, 120)];
  const f1 = document.querySelector('.ans-attach-ct iframe');
  out.push('f1=' + (f1 && f1.getAttribute('src')));
  let d1 = f1 && f1.contentDocument;
  const f2 = d1 && d1.querySelector('iframe');
  out.push('f2=' + (f2 && f2.getAttribute('src')));
  let d2 = f2 && f2.contentDocument;
  if (d2) out.push('d2正文=' + (d2.body ? d2.body.innerText.replace(/\s+/g, ' ').slice(0, 200) : ''));
  out.push('窗口数=' + window.frames.length);
  return out.join('\n');
})()
"""
print(ev(AFTER))
ws.close()
