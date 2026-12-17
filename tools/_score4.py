import json, websocket, urllib.request, time
tg = json.load(urllib.request.urlopen("http://127.0.0.1:9223/json"))
p = [t for t in tg if t["type"]=="page"][0]
ws = websocket.create_connection(p["webSocketDebuggerUrl"], timeout=40)
mid=0
def call(method, params=None):
    global mid; mid+=1
    ws.send(json.dumps({"id":mid,"method":method,"params":params or {}}))
    while True:
        m=json.loads(ws.recv())
        if m.get("id")==mid: return m.get("result",{})
def ev(e, awaitp=False):
    r=call("Runtime.evaluate",{"expression":e,"returnByValue":True,"awaitPromise":awaitp})
    return r.get("result",{}).get("value")
back = ev("location.href")
u="https://mooc1.chaoxing.com/mooc-ans/work/doHomeWorkNew?courseId=265974101&workAnswerId=56626167&workId=55048442&api=1&knowledgeid=1216251236&classId=151632589&oldWorkId=9df3ad835a35422a9317a1062756e38c&jobid=work-9df3ad835a35422a9317a1062756e38c&isphone=false&submit=true&enc=073d410fd79769733e5d14a904dfb5e9&cpi=484499915&mooc2=1&skipHeader=true"
call("Page.navigate",{"url":u})
time.sleep(6)
print("URL:", str(ev("location.href"))[:100])
t=ev("document.body.innerText.replace(/\\n{2,}/g,'\\n')")
print("---导论2结果页---")
print((t or "")[:1200])
ws.close()
