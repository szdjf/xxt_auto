"""读当前任务卡页里 read-234909587 有没有点亮（.ans-job-finished）。"""
import json, urllib.request, websocket

ts = [t for t in json.load(urllib.request.urlopen("http://127.0.0.1:9223/json")) if t.get("type") == "page"]
ws = websocket.create_connection(ts[0]["webSocketDebuggerUrl"], timeout=30)


def ev(expr):
    ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate",
                        "params": {"expression": expr, "returnByValue": True}}))
    import time
    end = time.time() + 20
    while time.time() < end:
        m = json.loads(ws.recv())
        if m.get("id") == 1:
            return (m.get("result", {}).get("result", {}) or {}).get("value")


print("URL:", ev("location.href.slice(0,120)"))
print("=== read 任务点 ===")
print(ev(r"""(() => {
  const nodes = [...document.querySelectorAll('[data-id]')].filter(e => /read-/.test(e.getAttribute('data-id') || ''));
  if (!nodes.length) return '页面上没有 data-id 含 read- 的节点';
  return nodes.map(e => {
    const ct = e.closest('.ans-attach-ct') || e.parentElement;
    return (e.getAttribute('data-id') || '') + ' | 自身=' + e.className
      + ' | 容器=' + (ct ? ct.className : '-')
      + ' | finished=' + (e.closest('.ans-job-finished') ? 'YES' : 'NO');
  }).join('\n');
})()"""))
print("=== 全部任务点完成情况 ===")
print(ev(r"""(() => {
  const cts = [...document.querySelectorAll('.ans-attach-ct')];
  const out = cts.map(ct => {
    const t = (ct.innerText || '').replace(/\s+/g, ' ').slice(0, 46);
    return (ct.classList.contains('ans-job-finished') || ct.querySelector('.ans-job-finished') ? '[完成] ' : '[未完成] ') + t;
  });
  return '任务点 ' + cts.length + ' 个\n' + out.join('\n');
})()"""))
print("=== 课程头部统计 ===")
print(ev(r"""(() => (document.body.innerText || '').replace(/\s+/g, ' ').match(/已完成\s*\d+[^。]{0,30}/) || ['无'])[0]"""))
ws.close()
