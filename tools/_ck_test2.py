import json, urllib.request
c=json.load(open(r"tools\_cookies.json",encoding="utf-8"))
ck="; ".join(f"{x['name']}={x['value']}" for x in c)
h={"Cookie":ck,"User-Agent":"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"}
for url in ["https://mooc1-api.chaoxing.com/mycourse/backclazzdata?view=json&rss=1",
            "https://mooc2-ans.chaoxing.com/mooc2-ans/visit/courselistdata"]:
    try:
        r=urllib.request.urlopen(urllib.request.Request(url,headers=h),timeout=20)
        b=r.read(800).decode("utf-8","ignore")
        print(url,"->",r.status,len(b)); print(b[:400].replace("\n"," ")); print("-"*40)
    except Exception as e:
        print(url,"ERR",type(e).__name__,e)
