import json, urllib.request, websocket

targets = json.load(urllib.request.urlopen("http://127.0.0.1:9223/json"))
ts = [t for t in targets if t.get("type") == "page"]
ws = websocket.create_connection(ts[0]["webSocketDebuggerUrl"], timeout=25)

JS = r"""
(() => {
  const out = [];
  const f = document.querySelector('.ans-attach-ct iframe');
  out.push('iframe src=' + (f && f.getAttribute('src')));
  let d = null;
  try { d = f.contentDocument; } catch (e) { out.push('跨域: ' + e.message); }
  if (!d) return out.join('\n');
  out.push('内层 title=' + d.title + ' bodyLen=' + (d.body ? d.body.innerHTML.length : -1));
  // 滚动容器候选
  const cands = [...d.querySelectorAll('#content,.content,.document,.doc-content,[class*=reader],[class*=scroll],[class*=page],[class*=doc]')].slice(0, 14);
  cands.forEach(el => {
    out.push(`  C ${el.tagName}.${(el.className||'').toString().slice(0,40)} sh=${el.scrollHeight} ch=${el.clientHeight} st=${el.scrollTop}`);
  });
  const se = d.scrollingElement;
  out.push('scrollingElement sh=' + (se && se.scrollHeight) + ' ch=' + (se && se.clientHeight) + ' st=' + (se && se.scrollTop));
  // 按钮和页码
  const btns = [...d.querySelectorAll('a,button,span,div')].filter(e => {
    const t = (e.innerText || '').trim();
    return t && t.length < 12 && /下一页|下一屏|下页|继续|完成|已读|下一页/.test(t);
  }).slice(0, 8);
  btns.forEach(b => out.push(`  BTN <${b.tagName} class="${(b.className||'').toString().slice(0,30)}"> "${(b.innerText||'').trim()}"`));
  const txt = (d.body ? d.body.innerText : '').replace(/\s+/g, ' ').slice(0, 260);
  out.push('正文: ' + txt);
  return out.join('\n');
})()
"""

ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {"expression": JS, "returnByValue": True}}))
while True:
    msg = json.loads(ws.recv())
    if msg.get("id") == 1:
        print(msg.get("result", {}).get("result", {}).get("value") or json.dumps(msg)[:1200])
        break
ws.close()
