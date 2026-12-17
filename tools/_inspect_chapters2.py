import re

html = open(r"E:\xxt_auto\tools\_stu_course.html", encoding="utf-8").read()
idx = html.find("chapter_item")
print("first chapter_item at", idx)
print(re.sub(r"\s+", " ", html[idx - 200: idx + 2500]))
print("=" * 70)
for kw in ["icon_yiwanc", "icon_weiwanc", "yiwanc", "weiwanc", "catalog_points", "jobUnfinishCount", "unfinish", "finish"]:
    print(kw, html.count(kw))