import html
import json
import re

b = open(r"E:\xxt_auto\tools\_phone_list.xml", encoding="utf-8", errors="ignore").read()
t = html.unescape(b)
i = t.find("265974101")
print(t[max(0, i - 400) : i + 200])
