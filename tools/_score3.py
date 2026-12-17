import json, websocket, urllib.request
tg = json.load(urllib.request.urlopen("http://127.0.0.1:9223/json"))
p = [t for t in tg if t["type"]=="page"][0]
ws = websocket.create_connection(p["webSocketDebuggerUrl"], timeout=30)
def ev(expr, i=1, awaitp=False):
    ws.send(json.dumps({"id":i,"method":"Runtime.evaluate","params":{"expression":expr,"returnByValue":True,"awaitPromise":awaitp}}))
    while True:
        m = json.loads(ws.recv())
        if m.get("id")==i:
            r=m.get("result",{}).get("result",{})
            return r.get("value")
print("dispatch:", ev("typeof window.__xxtDispatch"))
print("注入版本:", ev("window.XXT_VERSION||(document.documentElement.innerHTML.match(/xxt_auto v[\\d.]+/)||[''])[0]"))
urls={
 "导论2":"https://mooc1.chaoxing.com/mooc-ans/work/doHomeWorkNew?courseId=265974101&workAnswerId=56626167&workId=55048442&api=1&knowledgeid=1216251236&classId=151632589&oldWorkId=9df3ad835a35422a9317a1062756e38c&jobid=work-9df3ad835a35422a9317a1062756e38c&isphone=false&submit=true&enc=073d410fd79769733e5d14a904dfb5e9&cpi=484499915&mooc2=1&skipHeader=true",
 "导论3":"https://mooc1.chaoxing.com/mooc-ans/work/doHomeWorkNew?courseId=265974101&workAnswerId=56626167&workId=55048482&api=1&knowledgeid=1216251238&classId=151632589&jobid=work-9e9b02b581ab42dda6cb3797f97833b7&isphone=false&submit=true&enc=c30afa37096d4f74275124487452ed4c&cpi=484499915&mooc2=1&skipHeader=true",
}
i=10
for k,u in urls.items():
    i+=1
    expr="fetch(%s,{credentials:'include'}).then(r=>r.text()).then(t=>{const m=t.replace(/<[^>]+>/g,' ').replace(/\\s+/g,' ');const g=m.match(/.{0,40}(得分|分数|成绩)[^0-9]{0,10}[0-9.]+.{0,20}/);return (g?g[0]:'NO_SCORE')+' ||len='+t.length})" % json.dumps(u)
    print(k, "→", ev(expr,i,True))
ws.close()
