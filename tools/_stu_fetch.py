"""用手机导出的 cookie 拉马原章节树，确认每个章节的任务点数量 / 是否有章节测验。"""
import re
import sqlite3

import requests

DB = r"E:\xxt_auto\tools\_cookies.db"
UA = (
    "Mozilla/5.0 (Linux; Android 14; 23116PN5BC Build/UKQ1.230804.001; wv) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/124.0 Mobile Safari/537.36"
)


def cookies():
    con = sqlite3.connect(f"file:{DB}?mode=ro", uri=True)
    rows = con.execute("select host_key,name,value from cookies").fetchall()
    con.close()
    jar = {}
    for host, name, value in rows:
        if "chaoxing" not in host or not value:
            continue
        jar.setdefault(name, value)
    # requests 用 dict 会丢同名不同域，直接用 Cookie 头
    return "; ".join(f"{k}={v}" for k, v in jar.items())


s = requests.Session()
s.headers.update(
    {
        "User-Agent": UA,
        "Cookie": cookies(),
        "Referer": "https://mooc1.chaoxing.com/mycourse/studentcourse",
        "Accept": "text/html,application/xhtml+xml,*/*",
    }
)
url = (
    "https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/studentcourse"
    "?courseid=265974101&clazzid=151632589&enc=e1f328376076dc17a713aaf0f825ff37"
)
r = s.get(url, timeout=25)
print("status", r.status_code, "len", len(r.text))
t = r.text
print("已完成任务点 出现:", len(re.findall(r"已完成任务点", t)))
m = re.search(r'已完成任务点[:：]?\s*</?[^>]*>?\s*(\d+)\s*/\s*(\d+)', t)
print("match", m.group(0)[:80] if m else None)
for mm in re.finditer(r"已完成任务点.{0,120}", t, re.S):
    print(re.sub(r"\s+", " ", mm.group(0))[:140])
    break
open(r"E:\xxt_auto\tools\_stu2.html", "w", encoding="utf-8").write(t)
