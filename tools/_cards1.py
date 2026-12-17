import re,sqlite3,urllib.request
db=sqlite3.connect(r"tools\_cookies.db")
rows=db.execute("select host_key,name,value from cookies").fetchall()
ck="; ".join(f"{n}={v}" for h,n,v in rows if h==".chaoxing.com")
h={"Cookie":ck,"User-Agent":"Mozilla/5.0 (Linux; Android 14) Chrome/120 Mobile Safari/537.36","Referer":"https://mooc1.chaoxing.com/"}
url="https://mooc1.chaoxing.com/mooc-ans/knowledge/cards?clazzid=151632589&courseid=265974101&knowledgeid=1216251234&num=0&ut=s&cpi=484499915&v=20160407-1&mooc2=1&enc=e1f328376076dc17a713aaf0f825ff37"
r=urllib.request.urlopen(urllib.request.Request(url,headers=h),timeout=20)
b=r.read().decode("utf-8","ignore")
print(r.geturl()[:160])
t=re.sub(r"<script.*?</script>","",b,flags=re.S); t=re.sub(r"<[^>]+>"," ",t); t=re.sub(r"\s+"," ",t)
print(t[:500])
