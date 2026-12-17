import re

html = open(r"E:\xxt_auto\tools\_stu_course.html", encoding="utf-8").read()
m = re.search(r"toOld\s*\('266057910'", html)
i = m.start()
print(re.sub(r"\s+", " ", html[i - 1200: i + 1800]))
print("=" * 70)
print("catalog_points contexts:")
for mm in list(re.finditer(r"catalog_points", html))[:15]:
    print("  ", re.sub(r"\s+", " ", html[mm.start() - 120: mm.start() + 120]))