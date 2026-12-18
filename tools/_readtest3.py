"""正文页停留是否真的计阅读时长 —— 抓网络请求判定（不伪造任何上报）。

之前 _readtest.py 已证明：专题**目录页** /mooc-ans/zt/<id>.html 停留 4 分钟，
预览页阅读总时长仍 0.0 分钟（目录页不计时）。
这个脚本测**正文节点页** /mooc-ans/ztnodedetailcontroller/visitnodedetail：
停留 150 秒、每 20 秒往下滚一屏，全程监听 CDP Network，
看页面自己有没有周期性发出计时上报（有 → 自动化只要"停着+翻页"就能完成；没有 → 该任务点不可自动化）。
"""
import json, time, urllib.request, websocket, re

BOOK = "234909587"
CID, CLAZZ, UID, ENC = "265974101", "151632589", "403963934", "e1f328376076dc17a713aaf0f825ff37"
FROM = f"{CID}_{CLAZZ}_{UID}_{ENC}"
NODE = ("https://mooc1.chaoxing.com/mooc-ans/ztnodedetailcontroller/visitnodedetail"
        f"?courseId={BOOK}&knowledgeId=745371699&_from_={FROM}")
PREV = f"https://mooc1.chaoxing.com/mooc-ans/readv2job/preview?jobid=read-{BOOK}&type=read"

ts = [t for t in json.load(urllib.request.urlopen("http://127.0.0.1:9223/json")) if t.get("type") == "page"]
ws = websocket.create_connection(ts[0]["webSocketDebuggerUrl"], timeout=60)
_seq = [0]


def send(method, params=None):
    _seq[0] += 1
    ws.send(json.dumps({"id": _seq[0], "method": method, "params": params or {}}))
    return _seq[0]


def wait(i, t=20):
    end = time.time() + t
    while time.time() < end:
        try:
            m = json.loads(ws.recv())
        except Exception:
            return None
        if m.get("id") == i:
            return m
    return None


def ev(expr, t=20):
    i = send("Runtime.evaluate", {"expression": expr, "returnByValue": True})
    m = wait(i, t) or {}
    return (m.get("result", {}).get("result", {}) or {}).get("value")


send("Runtime.enable"); wait(_seq[0], 5)
send("Network.enable"); wait(_seq[0], 5)
send("Page.navigate", {"url": NODE}); wait(_seq[0], 10)
time.sleep(9)

print("=== 正文页 ===")
print(ev(r"""(() => {const se = document.scrollingElement;
  return 'URL=' + location.href.slice(0, 130) + '\nTITLE=' + document.title
    + '\nsh=' + (se && se.scrollHeight) + ' ch=' + (se && se.clientHeight)
    + '\nTXT=' + (document.body ? document.body.innerText.replace(/\s+/g, ' ').slice(0, 260) : '');})()"""))

print("=== 停留 150s 观测网络（每 20s 滚一屏）===")
start = time.time()
last_scroll = 0
hits = []
ws.settimeout(1.0)
while time.time() - start < 150:
    if time.time() - last_scroll > 20:
        last_scroll = time.time()
        send("Runtime.evaluate", {"expression": "window.scrollBy(0,700);1", "returnByValue": True})
    try:
        m = json.loads(ws.recv())
    except Exception:
        continue
    meth = m.get("method")
    if meth == "Network.requestWillBeSent":
        u = m["params"]["request"]["url"]
        if re.search(r"read|study|time|log|progress|duration|book", u, re.I):
            t = int(time.time() - start)
            hits.append(f"[{t:>3}s] {m['params']['request']['method']} {u[:150]}")
    elif meth == "Network.responseReceived":
        u = m["params"]["response"]["url"]
        if re.search(r"read|study|time|log|progress|duration|book", u, re.I):
            t = int(time.time() - start)
            hits.append(f"[{t:>3}s]   ← {m['params']['response']['status']} {u[:130]}")

print("命中的计时类请求：" if hits else "150 秒内没有任何计时类请求")
for h in hits[:40]:
    print(h)

print("=== 回预览页读时长 ===")
send("Page.navigate", {"url": PREV}); wait(_seq[0], 10)
time.sleep(8)
print(ev(r"""(() => {const t = (document.body ? document.body.innerText : '').replace(/\s+/g, ' ');
  const m = t.match(/阅读总时长[^0-9]{0,4}([\d.]+)\s*分钟/);
  return (m ? '阅读总时长=' + m[1] + ' 分钟 | ' : '') + t.slice(0, 220);})()"""))
ws.close()
