import re
b=open(r"tools\_stu_course.json",encoding="utf-8").read()
for kw in ["knowledge","chapterId","jobcount","cards","chapter","知识点","job"]:
    print(kw, b.count(kw))
i=b.find("cards")
print(re.sub(r"\s+"," ",b[max(0,i-300):i+300])[:600])
