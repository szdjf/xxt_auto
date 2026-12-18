import json, time, urllib.request, websocket

BOOK = "234909587"
FROM = "265974101_151632589_403963934_e1f328376076dc17a713aaf0f825ff37"
LOOK = f"https://mooc1.chaoxing.com/mooc-ans/course/{BOOK}.html?_from_={FROM}&rtag=&_fromV2_="


def connect(url_filter=None):
    ts = [t for t in json.load(urllib.request.urlopen("http://127.0.0.1:9223/json")) if t.get("type") == "page"]
    ts.sort(key=lambda t: -t.get("id", 0) if isinstance(t.get("id"), int) else 0)
    return websocket.create_connection(ts[0]["webSocketDebuggerUrl"], timeout=30)


def ev(expr):
    ws = connect()
    ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {"expression": expr, "returnByValue": True}}))
    end = time.time() + 25
    while time.time() < end:
        try:
            m = json.loads(ws.recv())
        except Exception:
            break
        if m.get("id") == 1:
            r = m.get("result", {}).get("result", {})
            ws.close()
            return r.get("value") if r.get("value") is not None else json.dumps(m.get("result"))[:400]
    ws.close()
    return "TIMEOUT"


ws = connect()
ws.send(json.dumps({"id": 9, "method": "Page.navigate", "params": {"url": LOOK}}))
time.sleep(1)
ws.close()
time.sleep(9)

print("目录页链接:", ev(r"""(() => {
  const as = [...document.querySelectorAll('a')];
  const out = [];
  as.slice(0, 12).forEach(a => out.push((a.innerText||'').trim().slice(0,18) + ' → ' + (a.getAttribute('href')||'').slice(0,70)));
  return out.join('\n');
})()"""))

print("点第一章:", ev(r"""(() => {
  const as = [...document.querySelectorAll('a')];
  const t = as.find(a => /前言/.test((a.innerText||'').trim())) ||
            as.find(a => /导读/.test((a.innerText||'').trim())) ||
            as.find(a => (a.getAttribute('href')||'').length > 5);
  if (!t) return 'no link';
  const href = t.getAttribute('href') || '';
  t.click();
  return 'clicked "' + (t.innerText||'').trim().slice(0,16) + '" href=' + href.slice(0,80);
})()"""))
time.sleep(10)

print("内容页:", ev(r"""(() => {
  const out = ['URL=' + location.href.slice(0, 130), 'title=' + document.title];
  const se = document.scrollingElement;
  out.push('sh=' + (se && se.scrollHeight) + ' ch=' + (se && se.clientHeight));
  out.push('iframe=' + document.querySelectorAll('iframe').length);
  out.push('正文=' + (document.body ? document.body.innerText.replace(/\s+/g,' ').slice(0, 220) : ''));
  const btns = [...document.querySelectorAll('a,button,div,span')].filter(e => /下一[页章节]|上一[页章节]|听书|自动播放/.test((e.innerText||'').trim()) && (e.innerText||'').trim().length < 8).slice(0,6);
  btns.forEach(b => out.push('  BTN "' + (b.innerText||'').trim() + '"'));
  return out.join('\n');
})()"""))
