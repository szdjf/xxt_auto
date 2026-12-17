import sqlite3,urllib.request,urllib.parse,json
db=sqlite3.connect(r"tools\_cookies.db")
rows=db.execute("select host_key,name,value from cookies").fetchall()
ck="; ".join(f"{n}={v}" for h,n,v in rows if h==".chaoxing.com")
h={"Cookie":ck,"User-Agent":"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36","Referer":"https://mooc2-ans.chaoxing.com/","X-Requested-With":"XMLHttpRequest"}
enc="d1474692f8c"
url="https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/studentcourse?courseid=265974101&clazzid=151632589&enc="+enc
try:
    r=urllib.request.urlopen(urllib.request.Request(url,headers=h),timeout=25)
    b=r.read().decode("utf-8","ignore")
    print("status",r.status,"len",len(b)); print(b[:300])
    open(r"tools\_stu_course.json","w",encoding="utf-8").write(b)
except Exception as e: print("ERR",e)
