"""逐章拉 knowledge/cards，看每章有几个任务点、有没有章节测验（ans-work / doHomeWork）。"""
import re
import sqlite3

import requests

DB = r"E:\xxt_auto\tools\_cookies.db"
UA = (
    "Mozilla/5.0 (Linux; Android 14; 23116PN5BC Build/UKQ1.230804.001; wv) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/124.0 Mobile Safari/537.36"
)
CLAZZ, COURSE, CPI = "151632589", "265974101", "484499915"
ENC = "e1f328376076dc17a713aaf0f825ff37"


def cookies():
    con = sqlite3.connect(f"file:{DB}?mode=ro", uri=True)
    rows = con.execute("select host_key,name,value from cookies").fetchall()
    con.close()
    jar = {}
    for host, name, value in rows:
        if "chaoxing" not in host or not value:
            continue
        jar.setdefault(name, value)
    return "; ".join(f"{k}={v}" for k, v in jar.items())


s = requests.Session()
s.headers.update({"User-Agent": UA, "Cookie": cookies(), "Referer": "https://mooc1.chaoxing.com/mycourse/studentcourse"})

tree = open(r"E:\xxt_auto\tools\_stu2.html", encoding="utf-8", errors="ignore").read()
ids = re.findall(r'id="cur(\d+)"', tree)
ids = list(dict.fromkeys(ids))
print("章节节点数", len(ids), ids[:5])

for kid in ids[:6]:
    url = (
        "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards"
        f"?clazzid={CLAZZ}&courseid={COURSE}&knowledgeid={kid}&num=0&ut=s&cpi={CPI}"
        f"&v=20160407-1&mooc2=1&enc={ENC}"
    )
    r = s.get(url, timeout=25)
    t = r.text
    marks = {
        "ans-attach-ct": t.count("ans-attach-ct"),
        "ans-work": t.count("ans-work"),
        "doHomeWork": t.count("doHomeWork"),
        "章节测验": t.count("章节测验"),
        "video": t.count("<video"),
        "jobid": len(re.findall(r"jobid", t)),
    }
    print(kid, r.status_code, len(t), marks)
