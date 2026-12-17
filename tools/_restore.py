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
u="https://mooc1.chaoxing.com/mooc-ans/work/doHomeWorkNew?courseId=265974101&workAnswerId=56627237&workId=55048508&api=1&knowledgeid=1216251240&classId=151632589&oldWorkId=cac3ebbe65954f8db5fd1b5f4a9f949c&jobid=work-cac3ebbe65954f8db5fd1b5f4a9f949c&isphone=false&submit=false&enc=2aff5b9390a463ecfcdac8e38e63a49a&cpi=484499915&mooc2=1&skipHeader=true"
call("Page.navigate",{"url":u}); time.sleep(6)
r=call("Runtime.evaluate",{"expression":"location.href+' || '+document.title","returnByValue":True})
print(r.get("result",{}).get("value"))
ws.close()
