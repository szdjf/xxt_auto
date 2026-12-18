import json, time, urllib.request, websocket

BOOK = "234909587"
FROM = "265974101_151632589_403963934_e1f328376076dc17a713aaf0f825ff37"
LOOK = f"https://mooc1.chaoxing.com/mooc-ans/course/{BOOK}.html?_from_={FROM}&rtag=&_fromV2_="
PREVIEW = ("https://mooc1.chaoxing.com/mooc-ans/readv2job/preview"
           f"?jobid=read-{BOOK}&djobid=read-{BOOK}&type=read&knowledgeid=1216251336"
           "&ut=s&isphone=false&clazzId=151632589"
           "&enc=8183c7e5aa259ac0592ca7ad8aa70922&utenc=undefined&courseid=265974101")


def page_target():
    ts = [t for t in json.load(urllib.request.urlopen("http://127.0.0.1:9223/json")) if t.get("type") == "page"]
    return ts[0]


def connect():
    t = page_target()
    return websocket.create_connection(t["webSocketDebuggerUrl"], timeout=30)


def navigate(url):
    ws = connect()
    ws.send(json.dumps({"id": 1, "method": "Page.navigate", "params": {"url": url}}))
    time.sleep(1)
    try:
        ws.close()
    except Exception:
        pass
    time.sleep(10)


def ev(expr, timeout_ms=None):
    ws = connect()
    ws.send(json.dumps({"id": 2, "method": "Runtime.evaluate",
                        "params": {"expression": expr, "returnByValue": True}}))
    deadline = time.time() + 25
    while time.time() < deadline:
        try:
            m = json.loads(ws.recv())
        except Exception:
            break
        if m.get("id") == 2:
            r = m.get("result", {}).get("result", {})
            ws.close()
            return r.get("value") if r.get("value") is not None else json.dumps(m.get("result"))[:300]
    ws.close()
    return "TIMEOUT"


def read_time():
    """回预览页读「您的阅读总时长:N.N分钟」。"""
    navigate(PREVIEW)
    return ev(r"""(() => {
      const t = document.body ? document.body.innerText.replace(/\s+/g,' ') : '';
      const m = /阅读总时长[:：]\s*([0-9.]+)\s*分钟/.exec(t);
      return m ? ('时长=' + m[1] + '分钟') : ('未匹配: ' + t.slice(0, 120));
    })()""")


print("基线:", read_time())

navigate(LOOK)
print("阅读器:", ev(r"""(() => {
  const out = [];
  out.push('URL=' + location.href.slice(0, 110));
  out.push('title=' + document.title);
  const se = document.scrollingElement || document.body;
  out.push('sh=' + (se && se.scrollHeight) + ' ch=' + (se && se.clientHeight) + ' st=' + (se && se.scrollTop));
  out.push('iframe=' + document.querySelectorAll('iframe').length);
  out.push('正文=' + (document.body ? document.body.innerText.replace(/\s+/g,' ').slice(0, 160) : ''));
  return out.join(' | ');
})()"""))

# 每 8 秒往前翻一屏，持续 4 分钟（真实停留 + 真实翻阅）
for i in range(30):
    moved = ev(r"""(() => {
      const cands = [document.scrollingElement, document.body,
        ...document.querySelectorAll('#content,.content,[class*=reader],[class*=scroll],[class*=page]')];
      for (const el of cands) {
        if (!el || el.scrollHeight <= el.clientHeight + 20) continue;
        const before = el.scrollTop, max = el.scrollHeight - el.clientHeight;
        if (before >= max - 2) continue;
        el.scrollTop = Math.min(before + Math.max(200, Math.round(el.clientHeight * 0.85)), max);
        el.dispatchEvent(new Event('scroll', {bubbles: true}));
        if (el.scrollTop !== before) return 'scroll ' + Math.round(el.scrollTop) + '/' + max;
      }
      const a = [...document.querySelectorAll('a')].find(x => /^(下一节|下一章|下一页)$/.test((x.innerText||'').trim()));
      if (a) { a.click(); return 'click 下一节'; }
      return 'no-move';
    })()""")
    print(f"  第{i+1}轮: {moved}", flush=True)
    time.sleep(8)

print("4 分钟后:", read_time())
