import json, websocket

ws_url = "ws://127.0.0.1:9223/devtools/page/1972ED47314461433743A0A682A176F9"
expr = r"""
(function(){
  const out=[];
  document.querySelectorAll('.TiMu').forEach((el,i)=>{
    const tt=(el.querySelector('.newZy_TItle, .Zy_TItle, .fontLabel')||{}).innerText||'';
    const stemEl=el.querySelector('.Zy_TItle .clearfix, .TiMu .clearfix');
    const stem=(stemEl?stemEl.innerText:'').trim();
    const ul=el.querySelector('ul.Zy_ulTop, ul.mark_letter, .Zy_ulTop');
    const opts=el.querySelectorAll('li.clearfix, .answerList li, ul li');
    const optTxt=[...opts].map(o=>o.innerText.trim()).filter(Boolean);
    const imgs=[...el.querySelectorAll('.Zy_TItle img, .TiMu img')].map(im=>im.getAttribute('src')||'');
    const inputs=[...el.querySelectorAll('input')].map(a=>({t:a.type,v:a.value||'',n:a.name||''}));
    out.push({i:i, typeHead:tt.replace(/\s+/g,' ').slice(0,40), stemRaw:stem.slice(0,60),
      stemLen:stem.length, optCount:optTxt.length, opts:optTxt.slice(0,8),
      imgs:imgs.slice(0,3), inputs:inputs.slice(0,8)});
  });
  return JSON.stringify({title:document.title, count:out.length, qs:out,
    hasCx: document.querySelectorAll('.font-cxsecret').length}, null, 1);
})()
"""
ws = websocket.create_connection(ws_url, timeout=30)
ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate",
                    "params": {"expression": expr, "returnByValue": True, "awaitPromise": True}}))
while True:
    m = json.loads(ws.recv())
    if m.get("id") == 1:
        r = m.get("result", {}).get("result", {})
        print(r.get("value") or json.dumps(m, ensure_ascii=False)[:2000])
        break
ws.close()
