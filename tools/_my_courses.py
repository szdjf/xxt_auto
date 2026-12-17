"""用手机导出的 cookie 拉课程列表，确认马原在这台机器当前账号里。"""
import re
import sqlite3

import requests

UA = (
    "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) "
    "Version/4.0 Chrome/124.0 Mobile Safari/537.36"
)
con = sqlite3.connect(r"file:E:\xxt_auto\tools\_cookies.db?mode=ro", uri=True)
jar = {}
uid = ""
for h, n, v in con.execute("select host_key,name,value from cookies"):
    if "chaoxing" in h and v:
        jar.setdefault(n, v)
        if n == "_uid":
            uid = v
print("cookie uid:", uid, "条数:", len(jar))

s = requests.Session()
s.headers.update(
    {
        "User-Agent": UA,
        "Cookie": "; ".join(f"{k}={v}" for k, v in jar.items()),
        "Referer": "https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/stu?courseid=1&clazzid=1&enc=1",
    }
)
r = s.get(
    "https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/stu"
    "?courseid=265974101&clazzid=151632589&enc=e1f328376076dc17a713aaf0f825ff37",
    timeout=30,
)
print("course page:", r.status_code, len(r.text))
r2 = s.get("https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/stu?courseid=0&clazzid=0", timeout=30)
print("course list:", r2.status_code, len(r2.text))
for kw in ("马克思主义", "265974101", "马克思主义基本原理概论"):
    print("  list 含", kw, ":", r2.text.count(kw))
titles = re.findall(r'class="course-name"[^>]*>([^<]{2,40})<', r2.text)
print("课程名抽样:", titles[:30])
