import re
b=open(r"tools\_stu_course.json",encoding="utf-8").read()
print("catalog_name",b.count("catalog_name"))
i=b.find("catalog_name")
print(re.sub(r"\s+"," ",b[max(0,i-600):i+900])[:1200])
