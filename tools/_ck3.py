import sqlite3,json,urllib.request
db=sqlite3.connect(r"tools\_cookies.db")
rows=db.execute("select host_key,name,value from cookies").fetchall()
ck="; ".join(f"{n}={v}" for h,n,v in rows if h.endswith("chaoxing.com"))
h={"Cookie":ck,"User-Agent":"Mozilla/5.0 (Linux; Android 14; Mi 14 Pro) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36","Accept":"application/json,text/html,*/*"}
urls=["https://mooc1-api.chaoxing.com/mycourse/backclazzdata?view=json&rss=1",
      "https://mooc2-ans.chaoxing.com/mooc2-ans/visit/courselistdata"]
for u in urls:
    try:
        r=urllib.request.urlopen(urllib.request.Request(u,headers=h),timeout=20)
        b=r.read(1200).decode("utf-8","ignore")
        print(u,r.status,len(b)); print(b[:500].replace("\n"," ")); print("="*40)
    except Exception as e: print(u,"ERR",e)
