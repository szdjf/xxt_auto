"""调试：抓一门课的 studentcourse 页面，看任务点统计长什么样。"""
import html as H
import json
import re
import sqlite3
import sys

import requests

DB = r"E:\xxt_auto\tools\_cookies.db"
XML = r"E:\xxt_auto\tools\_list_cache.xml"
UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/124.0 Safari/537.36"
)


def cookie_header() -> str:
    con = sqlite3.connect(f"file:{DB}?mode=ro", uri=True)
    rows = con.execute("select host_key,name,value from cookies").fetchall()
    con.close()
    parts = {n: v for h, n, v in rows if "chaoxing" in h and v}
    return "; ".join(f"{k}={v}" for k, v in parts.items())


raw = open(XML, encoding="utf-8", errors="ignore").read()
m = re.search(r'<string name="courses">(.*?)</string>', raw, re.S)
data = json.loads(H.unescape(m.group(1)))
target = [c for c in data if c.get("courseId") == "265974101"][0]

s = requests.Session()
s.headers.update({"User-Agent": UA, "Cookie": cookie_header(), "Referer": "https://mooc1.chaoxing.com/"})
r = s.get(target["href"], timeout=20)
enc_m = re.search(r'enc["\']?\s*[=:]\s*["\']([0-9a-f]{16,})', r.text) or re.search(r"enc=([0-9a-f]{16,})", r.url)
enc = enc_m.group(1)
sc = (
    "https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/studentcourse"
    f"?courseid={target['courseId']}&clazzid={target['clazzId']}&enc={enc}"
)
t = s.get(sc, timeout=25).text
open(r"E:\xxt_auto\tools\_stu_raw.html", "w", encoding="utf-8").write(t)
print("len", len(t))
for line in t.splitlines():
    if "任务点" in line or "ans-job-finished" in line:
        print(re.sub(r"\s+", " ", line)[:220])
