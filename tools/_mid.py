import sqlite3,urllib.request,re
db=sqlite3.connect(r"tools\_cookies.db")
rows=db.execute("select host_key,name,value from cookies").fetchall()
ck="; ".join(f"{n}={v}" for h,n,v in rows if h==".chaoxing.com")
h={"Cookie":ck,"User-Agent":"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36","Referer":"https://i.chaoxing.com/"}
url="https://mooc1.chaoxing.com/visit/stucoursemiddle?courseid=265974101&clazzid=151632589&cpi=484499915&ismooc2=1&v=2"
r=urllib.request.urlopen(urllib.request.Request(url,headers=h),timeout=25)
b=r.read().decode("utf-8","ignore")
print("len",len(b),"final",r.geturl()[:120])
open(r"tools\_course_mid.html","w",encoding="utf-8").write(b)
links=set(re.findall(r'href="([^"]*(?:work|cards|knowledge)[^"]*)"',b))
for l in list(links)[:15]: print("L:",l[:200])
for kw in ["章节测验","work","章节"]:
    print(kw, b.count(kw))
