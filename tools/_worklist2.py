import re,sqlite3,urllib.request
db=sqlite3.connect(r"tools\_cookies.db")
rows=db.execute("select host_key,name,value from cookies").fetchall()
ck="; ".join(f"{n}={v}" for h,n,v in rows if h==".chaoxing.com")
base="https://mooc1.chaoxing.com"
enc="<enc>"
cands=[
 f"{base}/mooc-ans/mooc2/work/list?courseId=<id>&classId=<id>&cpi=<id>&ut=s&enc={enc}",
 f"{base}/mooc-ans/work/list?courseId=<id>&classId=<id>&cpi=<id>&ut=s",
 f"{base}/mooc-ans/mooc2/work/list?courseId=<id>&classId=<id>&cpi=<id>&ut=s&enc={enc}&mooc2=1",
]
for u in cands:
    try:
        r=urllib.request.urlopen(urllib.request.Request(u,headers={"Cookie":ck,"User-Agent":"Mozilla/5.0 (Linux; Android 14) Chrome/120 Mobile Safari/537.36","Referer":f"{base}/visit/stucoursemiddle?courseid=<id>&clazzid=<id>&cpi=<id>"}),timeout=20)
        b=r.read().decode("utf-8","ignore")
        t=re.sub(r"<script.*?</script>","",b,flags=re.S); t=re.sub(r"<[^>]+>"," ",t); t=re.sub(r"\s+"," ",t)
        print(u[-80:],r.status,len(b),"|",t[:200])
    except Exception as e: print(u[-80:],"ERR",e)
