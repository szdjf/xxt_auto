"""找课程里的章节测验列表：试几个 学习通 作业/任务 列表入口。"""
import re
import sqlite3

import requests

UA = (
    "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) "
    "Version/4.0 Chrome/124.0 Mobile Safari/537.36"
)
COURSE, CLAZZ, CPI = "265974101", "151632589", "484499915"
ENC = "e1f328376076dc17a713aaf0f825ff37"

con = sqlite3.connect(r"file:E:\xxt_auto\tools\_cookies.db?mode=ro", uri=True)
jar = {}
for h, n, v in con.execute("select host_key,name,value from cookies"):
    if "chaoxing" in h and v:
        jar.setdefault(n, v)
ck = "; ".join(f"{k}={v}" for k, v in jar.items())
s = requests.Session()
s.headers.update({"User-Agent": UA, "Cookie": ck, "Referer": "https://mooc1.chaoxing.com/mycourse/studentcourse"})

cands = [
    f"https://mooc1.chaoxing.com/mooc-ans/work/list?courseId={COURSE}&classId={CLAZZ}&cpi={CPI}&ut=s&enc={ENC}&v=2&mooc2=1",
    f"https://mooc1.chaoxing.com/mooc-ans/work/list?courseId={COURSE}&clazzId={CLAZZ}&cpi={CPI}&ut=s&enc={ENC}&mooc2=1",
    f"https://mooc2-ans.chaoxing.com/mooc2-ans/work/list?courseid={COURSE}&clazzid={CLAZZ}&cpi={CPI}&ut=s&enc={ENC}&mooc2=1",
]
for u in cands:
    try:
        r = s.get(u, timeout=25)
        b = r.text
        print("\n===", r.status_code, len(b), u[:110])
        print("  提示:", re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", b))[:160])
        for kw in ("章节测验", "测验", "workid", "未交", "待做"):
            print("   ", kw, b.count(kw))
    except Exception as e:
        print("ERR", e)
