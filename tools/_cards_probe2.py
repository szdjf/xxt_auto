"""拉 5.10 / 5.11 / 6.1 章节卡，数一下每章有几个任务模块（视频 / 文档 / 测验）。"""
import re
import sqlite3

import requests

UA = (
    "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) "
    "Version/4.0 Chrome/124.0 Mobile Safari/537.36"
)
CLAZZ, COURSE, CPI = "151632589", "265974101", "484499915"
ENC = "e1f328376076dc17a713aaf0f825ff37"

con = sqlite3.connect(r"file:E:\xxt_auto\tools\_cookies.db?mode=ro", uri=True)
jar = {}
for h, n, v in con.execute("select host_key,name,value from cookies"):
    if "chaoxing" in h and v:
        jar.setdefault(n, v)
ck = "; ".join(f"{k}={v}" for k, v in jar.items())
s = requests.Session()
s.headers.update({"User-Agent": UA, "Cookie": ck, "Referer": "https://mooc1.chaoxing.com/mycourse/studentcourse"})

t = open(r"E:\xxt_auto\tools\_stu2.html", encoding="utf-8", errors="ignore").read()
ids = list(dict.fromkeys(re.findall(r'id="cur(\d+)"', t)))
print("章节数", len(ids))

for idx in (34, 35, 37):
    kid = ids[idx]
    u = (
        "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards"
        f"?clazzid={CLAZZ}&courseid={COURSE}&knowledgeid={kid}&num=0&ut=s&cpi={CPI}"
        f"&v=20160407-1&mooc2=1&enc={ENC}"
    )
    r = s.get(u, timeout=25)
    body = r.text
    mods = re.findall(r'module="([^"]+)"', body)
    names = re.findall(r"&quot;name&quot;:&quot;([^&]{2,80})&quot;", body)
    print(f"\n=== 第{idx+1}章 kid={kid} len={len(body)}")
    print("module:", mods)
    print("name 前几个:", names[:6])
    for kw in ("work", "测验", "作业", "doHomeWork", "jobid"):
        print("   ", kw, body.count(kw))
