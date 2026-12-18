"""确认 readlog 的语义：是"读到哪一章/多高"还是"读了多久"。

_readtest3.py 已证明正文页 visitnodedetail 会自动加载后续章节并逐章发
GET /multimedia/readlog?courseid&chapterid&height&_from_  → 200
本脚本连续滚动到底 130 秒，记录：
  1) readlog 触发的 chapterid 序列（能自动串多少章）
  2) readlog 的响应体（服务端认什么）
  3) 页面高度变化（滚动是否真的把下一章拉进来）
"""
import json, time, urllib.request, websocket, re

BOOK = "234909587"
CID, CLAZZ, UID, ENC = "265974101", "151632589", "403963934", "e1f328376076dc17a713aaf0f825ff37"
FROM = f"{CID}_{CLAZZ}_{UID}_{ENC}"
NODE = ("https://mooc1.chaoxing.com/mooc-ans/ztnodedetailcontroller/visitnodedetail"
        f"?courseId={BOOK}&knowledgeId=745371699&_from_={FROM}")

ts = [t for t in json.load(urllib.request.urlopen("http://127.0.0.1:9223/json")) if t.get("type") == "page"]
ws = websocket.create_connection(ts[0]["webSocketDebuggerUrl"], timeout=60)
_seq = [0]


def send(method, params=None):
    _seq[0] += 1
    ws.send(json.dumps({"id": _seq[0], "method": method, "params": params or {}}))
    return _seq[0]


def wait(i, t=15):
    end = time.time() + t
    while time.time() < end:
        try:
            m = json.loads(ws.recv())
        except Exception:
            return None
        if m.get("id") == i:
            return m
    return None


send("Runtime.enable"); wait(_seq[0], 5)
send("Network.enable"); wait(_seq[0], 5)
send("Page.navigate", {"url": NODE}); wait(_seq[0], 10)
time.sleep(9)

chapters, last_req, bodies = [], None, {}
start = time.time()
last_scroll = 0
ws.settimeout(1.0)
while time.time() - start < 130:
    if time.time() - last_scroll > 2:
        last_scroll = time.time()
        send("Runtime.evaluate", {"expression": "window.scrollBy(0,1800);1", "returnByValue": True})
    try:
        m = json.loads(ws.recv())
    except Exception:
        continue
    if m.get("method") == "Network.responseReceived":
        u = m["params"]["response"]["url"]
        if "/multimedia/readlog" in u:
            cid = re.search(r"chapterid=(\d+)", u)
            h = re.search(r"height=(\d+)", u)
            tag = f"{cid.group(1) if cid else '?'}(h={h.group(1) if h else '?'})"
            if tag not in chapters:
                chapters.append(tag)
            last_req = (m["params"]["requestId"], u)

if last_req:
    i = send("Network.getResponseBody", {"requestId": last_req[0]})
    m = wait(i, 10) or {}
    bodies["readlog"] = (m.get("result", {}) or {}).get("body", "NO_BODY")

print("readlog 章节序列（共 %d）：" % len(chapters), " → ".join(chapters))
print("readlog 响应体：", str(bodies.get("readlog"))[:300])
print("页面高度变化：", wait(send("Runtime.evaluate", {"expression":
      "(()=>{const se=document.scrollingElement;return 'sh='+se.scrollHeight+' y='+Math.round(window.scrollY)+' nodes='+document.querySelectorAll('.ztnodedetail,[id^=node]').length})()",
      "returnByValue": True}), 10) and "ok")
print("结构：", (wait(send("Runtime.evaluate", {"expression":
      "(()=>{const se=document.scrollingElement;return 'URL='+location.href.slice(0,110)+' | sh='+se.scrollHeight+' | y='+Math.round(window.scrollY)+' | 正文尾='+document.body.innerText.replace(/\\s+/g,' ').slice(-160)})()",
      "returnByValue": True}), 10) or {}).get("result", {}).get("result", {}).get("value"))
ws.close()
