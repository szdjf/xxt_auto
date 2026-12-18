"""找 read-234909587 挂在哪个章节（走中间页，浏览器自己跟随 302）。"""
import json, time, urllib.request, websocket

MID = ("https://mooc1.chaoxing.com/visit/stucoursemiddle"
       "?courseid=265974101&clazzid=151632589&cpi=484499915&ismooc2=1&v=2")

ts = [t for t in json.load(urllib.request.urlopen("http://127.0.0.1:9223/json")) if t.get("type") == "page"]
ws = websocket.create_connection(ts[0]["webSocketDebuggerUrl"], timeout=40)
_seq = [0]


def ask(expr, t=25):
    _seq[0] += 1
    mid = _seq[0]
    ws.send(json.dumps({"id": mid, "method": "Runtime.evaluate",
                        "params": {"expression": expr, "returnByValue": True}}))
    end = time.time() + t
    while time.time() < end:
        m = json.loads(ws.recv())
        if m.get("id") == mid:
            return (m.get("result", {}).get("result", {}) or {}).get("value")
    return None


_seq[0] += 1
ws.send(json.dumps({"id": _seq[0], "method": "Page.navigate", "params": {"url": MID}}))
time.sleep(11)

print(ask(r"""(() => {
  const h = document.documentElement.outerHTML;
  const i = h.indexOf('read-234909587');
  const out = ['URL=' + location.href.slice(0, 130), 'HTML=' + h.length + 'B'];
  out.push('read命中=' + (i >= 0));
  if (i >= 0) out.push('CTX=' + h.slice(Math.max(0, i - 900), i + 200).replace(/\s+/g, ' '));
  return out.join('\n');
})()"""))
ws.close()
