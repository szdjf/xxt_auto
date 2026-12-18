import json, time, urllib.request, websocket

LOOK = ("https://mooc1.chaoxing.com/mooc-ans/course/234909587.html"
        "?_from_=265974101_151632589_403963934_e1f328376076dc17a713aaf0f825ff37&rtag=&_fromV2_=")

targets = json.load(urllib.request.urlopen("http://127.0.0.1:9223/json"))
ts = [t for t in targets if t.get("type") == "page"]
ws = websocket.create_connection(ts[0]["webSocketDebuggerUrl"], timeout=30)


def ev(i, expr):
    ws.send(json.dumps({"id": i, "method": "Runtime.evaluate",
                        "params": {"expression": expr, "returnByValue": True}}))
    while True:
        m = json.loads(ws.recv())
        if m.get("id") == i:
            r = m.get("result", {}).get("result", {})
            return r.get("value") if r.get("value") is not None else json.dumps(m.get("result"))[:500]


ws.send(json.dumps({"id": 90, "method": "Page.navigate", "params": {"url": LOOK}}))
t0 = time.time()
while time.time() - t0 < 30:
    m = json.loads(ws.recv())
    if m.get("method") == "Page.loadEventFired":
        break
time.sleep(6)

print(ev(1, r"""(() => {
  const out = ['URL=' + location.href.slice(0, 150)];
  out.push('title=' + document.title);
  out.push('bodyLen=' + (document.body ? document.body.innerHTML.length : -1));
  out.push('iframe数=' + document.querySelectorAll('iframe').length);
  [...document.querySelectorAll('iframe')].slice(0,4).forEach(f => out.push('  iframe=' + (f.getAttribute('src')||'').slice(0,110)));
  out.push('正文=' + (document.body ? document.body.innerText.replace(/\s+/g,' ').slice(0, 320) : ''));
  const btns = [...document.querySelectorAll('a,button,div,span')].filter(e => /下一页|下一屏|下页|开始阅读|继续阅读/.test((e.innerText||'').trim()) && (e.innerText||'').trim().length < 10).slice(0,6);
  btns.forEach(b => out.push('  BTN "' + (b.innerText||'').trim() + '" <' + b.tagName + '>'));
  return out.join('\n');
})()"""))
ws.close()
