import re

html = open(r"E:\xxt_auto\tools\_stu_course.html", encoding="utf-8").read()
# 已完成任务点
m = re.search(r"已完成任务点[^<]*<[^>]*>([^<]*)", html)
print("已完成任务点:", m.group(1) if m else None)
i = html.find("已完成任务点")
print(re.sub(r"\s+", " ", html[max(0, i - 600):i + 400]))
print("=" * 60)
# excerpt around chapter_item
for mm in list(re.finditer(r'bntHoverTips', html))[:6]:
    print(re.sub(r"\s+", " ", html[mm.start() - 200:mm.start() + 200]))
    print("---")