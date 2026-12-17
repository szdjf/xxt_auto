import json, websocket, urllib.request, time
tg = json.load(urllib.request.urlopen("http://127.0.0.1:9223/json"))
p = [t for t in tg if t["type"]=="page"][0]
ws = websocket.create_connection(p["webSocketDebuggerUrl"], timeout=40)
mid=0
def call(m,params=None):
    global mid; mid+=1
    ws.send(json.dumps({"id":mid,"method":m,"params":params or {}}))
    while True:
        x=json.loads(ws.recv())
        if x.get("id")==mid: return x.get("result",{})
call("Page.navigate",{"url":"https://mooc1.chaoxing.com/visit/courses"}); time.sleep(7)
r=call("Runtime.evaluate",{"expression":"location.href+' || '+document.title+' || '+(document.body?document.body.innerText.slice(0,120):'')","returnByValue":True})
print(r.get("result",{}).get("value"))
ws.close()
