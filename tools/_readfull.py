"""把《资本论》整本读一遍，验证任务点能不能变绿。

依据 _readtest4.py 的实测：正文页 visitnodedetail 在滚动时会自动加载后续节点，
每进入一个节点就自动发 GET /multimedia/readlog?courseid&chapterid&height&_from_ → 200
（响应体 {}，服务端只认这个上报，不是"停留多久"）。

策略：一直滚到底 → 到底后点"下一页/下一节" → 每 3 秒一次，
连续 90 秒没有新的 chapterid 上报就认为整本读完，打印统计。
"""
import json, time, urllib.request, websocket, re, sys

BOOK = "234909587"
CID, CLAZZ, UID, ENC = "265974101", "151632589", "403963934", "e1f328376076dc17a713aaf0f825ff37"
FROM = f"{CID}_{CLAZZ}_{UID}_{ENC}"
NODE = ("https://mooc1.chaoxing.com/mooc-ans/ztnodedetailcontroller/visitnodedetail"
        f"?courseId={BOOK}&knowledgeId=745371699&_from_={FROM}")
MAX_MIN = 45

ts = [t for t in json.load(urllib.request.urlopen("http://127.0.0.1:9223/json")) if t.get("type") == "page"]
ws = websocket.create_connection(ts[0]["webSocketDebuggerUrl"], timeout=60)
_seq = [0]


def send(method, params=None):
    _seq[0] += 1
    ws.send(json.dumps({"id": _seq[0], "method": method, "params": params or {}}))
    return _seq[0]


def ev(expr, t=12):
    i = send("Runtime.evaluate", {"expression": expr, "returnByValue": True})
    end = time.time() + t
    while time.time() < end:
        try:
            m = json.loads(ws.recv())
        except Exception:
            return None
        if m.get("id") == i:
            return (m.get("result", {}).get("result", {}) or {}).get("value")
    return None


send("Runtime.enable"); ev("1")
send("Network.enable"); ev("1")
send("Page.navigate", {"url": NODE}); ev("1")
time.sleep(9)

seen = []
start = time.time()
last_new = time.time()
step = 0
ws.settimeout(0.8)
while time.time() - start < MAX_MIN * 60:
    if time.time() - last_new > 90:
        print("90 秒无新章节上报 → 判定整本读完", flush=True)
        break
    step += 1
    # 每步：滚到底 + 到底就点下一页
    ev(r"""(() => {
      const se = document.scrollingElement || document.body;
      const atBottom = (window.scrollY + window.innerHeight) >= (se.scrollHeight - 120);
      window.scrollBy(0, 2200);
      if (atBottom) {
        const cands = [...document.querySelectorAll('a,button,div,span')]
          .filter(e => /^(下一页|下一节|下一章)$/.test((e.innerText || '').trim()));
        if (cands.length) { cands[0].click(); return 'next'; }
        return 'bottom-nobtn';
      }
      return 'scroll';
    })()""", 8)
    # 收网络事件
    t0 = time.time()
    while time.time() - t0 < 1.2:
        try:
            m = json.loads(ws.recv())
        except Exception:
            break
        if m.get("method") == "Network.responseReceived":
            u = m["params"]["response"]["url"]
            if "/multimedia/readlog" in u:
                c = re.search(r"chapterid=(\d+)", u)
                if c and c.group(1) not in seen:
                    seen.append(c.group(1))
                    last_new = time.time()
                    print(f"[{int(time.time()-start):>4}s] readlog #{len(seen)} chapter={c.group(1)}", flush=True)

print(f"结束：共上报 {len(seen)} 个章节，耗时 {int(time.time()-start)} 秒", flush=True)
print("结构末尾：", ev(r"""(()=>{const se=document.scrollingElement;return 'URL='+location.href.slice(0,120)+' | sh='+se.scrollHeight+' | y='+Math.round(window.scrollY)+' | 尾='+document.body.innerText.replace(/\s+/g,' ').slice(-120)})()"""))
ws.close()
