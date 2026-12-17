import sqlite3,urllib.request,re
db=sqlite3.connect(r"tools\_cookies.db")
rows=db.execute("select host_key,name,value from cookies").fetchall()
ck="; ".join(f"{n}={v}" for h,n,v in rows if h.endswith("chaoxing.com"))
h={"Cookie":ck,"User-Agent":"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36","Referer":"https://mooc1.chaoxing.com/"}
url="https://mooc1.chaoxing.com/mooc-ans/mooc2/work/list?courseId=265974101&classId=151632589&cpi=484499915&ut=s&enc="
try:
    r=urllib.request.urlopen(urllib.request.Request(url,headers=h),timeout=25)
    b=r.read().decode("utf-8","ignore")
    open(r"tools\_work_list.html","w",encoding="utf-8").write(b)
    print("status",r.status,"len",len(b))
    for m in re.findall(r"<li[^>]*>(.*?)</li>", b, re.S)[:5]:
        t=re.sub(r"<[^>]+>"," ",m); t=re.sub(r"\s+"," ",t).strip()
        if t: print("LI:",t[:160])
except Exception as e: print("ERR",e)
