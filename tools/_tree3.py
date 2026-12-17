import re
b=open(r"tools\_stu_course.json",encoding="utf-8").read()
idxs=[m.start() for m in re.finditer("knowledge",b)][:3]
for i in idxs:
    print(re.sub(r"\s+"," ",b[max(0,i-250):i+250])[:500]); print("-"*30)
print("chapterId ctx:", re.sub(r"\s+"," ",b[max(0,b.find('chapterId')-300):b.find('chapterId')+300])[:600])
