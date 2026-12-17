import re
b=open(r"tools\_stu_course.json",encoding="utf-8").read()
print("测验 count",b.count("测验"),"| work count",b.count("work"))
kids=list(dict.fromkeys(re.findall(r"knowledgeid=(\d+)",b)))
print("kids",len(kids),kids[:12])
for m in re.finditer(r"章节测验",b):
    print("CTX:",re.sub(r"\s+"," ",b[max(0,m.start()-200):m.start()+120])[:320]); break
# chapter titles
titles=re.findall(r'class="[^"]*chapter_item[^"]*"[^>]*>\s*([^<]{2,60})',b)
print("titles",titles[:12])
