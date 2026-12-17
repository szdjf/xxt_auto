import re,sqlite3,urllib.request,json,time
b=open(r"tools\_stu_course.json",encoding="utf-8").read()
kids=list(dict.fromkeys(re.findall(r'id="cur(\d+)"',b)))
print("knowledge points:",len(kids))
enc="e1f328376076dc17a713aaf0f825ff37"
db=sqlite3.connect(r"tools\_cookies.db")
rows=db.execute("select host_key,name,value from cookies").fetchall()
ck="; ".join(f"{n}={v}" for h,n,v in rows if h==".chaoxing.com")
h={"Cookie":ck,"User-Agent":"Mozilla/5.0 (Linux; Android 14) Chrome/120 Mobile Safari/537.36","Referer":"https://mooc1.chaoxing.com/"}
out=[]
for k in kids:
    url=f"https://mooc1.chaoxing.com/mooc-ans/knowledge/cards?clazzid=151632589&courseid=265974101&knowledgeid={k}&num=0&ut=s&cpi=484499915&v=20160407-1&mooc2=1&enc={enc}"
    try:
        html=urllib.request.urlopen(urllib.request.Request(url,headers=h),timeout=20).read().decode("utf-8","ignore")
    except Exception as e:
        out.append({"kid":k,"err":str(e)}); continue
    works=re.findall(r'jobid="?(\w+)"?[^>]*?(?:data="[^"]*")?[^>]*>',html)
    # find work-type attachments
    wk=re.findall(r'<div[^>]*class="[^"]*ans-attach-ct[^"]*"[^>]*>',html)
    rec={"kid":k,"len":len(html),"att":len(wk),"work":html.count("workid"),"finished":html.count("ans-job-finished")}
    # titles
    titles=re.findall(r'title="([^"]{2,40})"',html)
    rec["t"]=titles[:3]
    out.append(rec)
json.dump(out,open(r"tools\_cards_summary.json","w",encoding="utf-8"),ensure_ascii=False,indent=1)
print(json.dumps(out[:3],ensure_ascii=False)[:600])
