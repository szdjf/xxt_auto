"""按宿主 openReadPage 的原样 URL 打开图书，验证 4.3.15 的自动通读会不会自己动起来。"""
import json, time, urllib.request, websocket

URL = ("https://mooc1.chaoxing.com/mooc-ans/course/234909587.html"
       "?_from_=265974101_151632589_403963934_e1f328376076dc17a713aaf0f825ff37&rtag=&_fromV2_=")

ts = [t for t in json.load(urllib.request.urlopen("http://127.0.0.1:9223/json")) if t.get("type") == "page"]
ws = websocket.create_connection(ts[0]["webSocketDebuggerUrl"], timeout=40)
_seq = [0]


def ask(expr, t=20):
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


STATE = r"""(() => {const se=document.scrollingElement;
  return location.pathname.slice(0,60) + ' | y=' + Math.round(window.scrollY||se.scrollTop)
    + ' | sh=' + (se&&se.scrollHeight) + ' | txt=' + (document.body?document.body.innerText.replace(/\s+/g,' ').slice(0,70):'');})()"""

_seq[0] += 1
ws.send(json.dumps({"id": _seq[0], "method": "Page.navigate", "params": {"url": URL}}))
time.sleep(12)
print("打开后:", ask(STATE))
for i in range(3):
    time.sleep(20)
    print(f"+{20*(i+1)}s:", ask(STATE))
ws.close()
