import json, websocket, urllib.request
tg = json.load(urllib.request.urlopen("http://127.0.0.1:9223/json"))
p = [t for t in tg if t["type"]=="page"][0]
ws = websocket.create_connection(p["webSocketDebuggerUrl"], timeout=20)
def ev(expr, i=1):
    ws.send(json.dumps({"id":i,"method":"Runtime.evaluate","params":{"expression":expr,"returnByValue":True}}))
    while True:
        m = json.loads(ws.recv())
        if m.get("id")==i:
            return m["result"]["result"].get("value")
print("URL:", ev("location.href")[:120])
print("---TEXT---")
print(ev("document.body.innerText.replace(/\\n{2,}/g,'\\n').slice(0,1800)"))
ws.close()
