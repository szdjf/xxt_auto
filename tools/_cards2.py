import re,sqlite3,urllib.request
db=sqlite3.connect(r"tools\_cookies.db")
rows=db.execute("select host_key,name,value from cookies").fetchall()
ck="; ".join(f"{n}={v}" for h,n,v in rows if h==".chaoxing.com")
h={"Cookie":ck,"User-Agent":"Mozilla/5.0 (Linux; Android 14) Chrome/120 Mobile Safari/537.36","Referer":"https://mooc1.chaoxing.com/"}
url="https://mooc1.chaoxing.com/mooc-ans/knowledge/cards?clazzid=151632589&courseid=265974101&knowledgeid=1216251234&num=0&ut=s&cpi=484499915&v=20160407-1&mooc2=1&enc=e1f328376076dc17a713aaf0f825ff37"
b=urllib.request.urlopen(urllib.request.Request(url,headers=h),timeout=20).read().decode("utf-8","ignore")
for kw in ["ans-attach","jobid","workid","attach","任务点","视频","测验"]:
    print(kw,b.count(kw))
i=b.find("视频")
print(re.sub(r"\s+"," ",b[max(0,i-400):i+400])[:800])
