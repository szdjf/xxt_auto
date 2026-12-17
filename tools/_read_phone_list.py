import html
import re

b = open(r"E:\xxt_auto\tools\_phone_list.xml", encoding="utf-8", errors="ignore").read()
print("文件字节:", len(b))
print("含 马克思主义:", b.count("马克思主义"))
print("含 265974101:", b.count("265974101"))
t = html.unescape(b)
print("uid 线索:", re.findall(r"uid[^A-Za-z0-9]{0,12}(\d{5,})", t)[:5])
titles = re.findall(r'"title":"([^"]{2,40})"', t)
print("课程数:", len(titles))
for x in titles:
    print("  -", x)
