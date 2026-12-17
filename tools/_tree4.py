import re
b=open(r"tools\_stu_course.json",encoding="utf-8").read()
pats=["knowledgeId","knowledgeid","data-knowledge","chapterid","chapterId="]
for p in pats: print(p,b.count(p))
m=re.findall(r"knowledgeid[\"']?\s*[=:]\s*[\"']?(\d+)",b,re.I)
print("ids",len(set(m)),list(dict.fromkeys(m))[:10])
m2=re.findall(r"chapterId[\"']?\s*[=:]\s*[\"']?(\d+)",b,re.I)
print("chap ids",len(set(m2)),list(dict.fromkeys(m2))[:10])
print(re.sub(r"\s+"," ",b[max(0,b.find('chapterId=')-200):b.find('chapterId=')+200])[:400])
