import json, urllib.request, urllib.error
c=json.load(open(r"tools\_cookies.json",encoding="utf-8"))
ck="; ".join(f"{x['name']}={x['value']}" for x in c)
req=urllib.request.Request("https://i.chaoxing.com/base", headers={"Cookie":ck,"User-Agent":"Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/120 Safari/537.36"})
try:
    r=urllib.request.urlopen(req,timeout=15)
    body=r.read(1500).decode("utf-8","ignore")
    print("status",r.status,"len",len(body))
    print("login_page" , "passport" in r.geturl())
    print(body[:300].replace("\n"," "))
except Exception as e:
    print("ERR",type(e).__name__,e)
