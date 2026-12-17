import re

html = open(r"E:\xxt_auto\tools\_stu_course.html", encoding="utf-8").read()
i = html.find("1234806042")
print(re.sub(r"\s+", " ", html[i - 400: i + 1600]))
print("=" * 60)
for kw in ["catalog_state", "catalog_points_yi", "catalog_points_wei", "catalog_jindu", "icon_yiwanc", "icon_weiwanc", "已完成任务点", "待完成任务点"]:
    print(kw, html.count(kw))