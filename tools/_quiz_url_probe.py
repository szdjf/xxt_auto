"""验证章节测验的打开地址（PC 侧只读，不提交）。"""
import re
import sqlite3

import requests

UA = (
    "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) "
    "Version/4.0 Chrome/124.0 Mobile Safari/537.36"
)
COURSE, CLAZZ, CPI = "265974101", "151632589", "484499915"
ENC = "e1f328376076dc17a713aaf0f825ff37"
WORK = "1a9c7c8c66e9415b870d0abd8f02a409"

con = sqlite3.connect(r"file:E:\xxt_auto\tools\_cookies.db?mode=ro", uri=True)
jar = {}
for h, n, v in con.execute("select host_key,name,value from cookies"):
    if "chaoxing" in h and v:
        jar.setdefault(n, v)
s = requests.Session()
s.headers.update(
    {
        "User-Agent": UA,
        "Cookie": "; ".join(f"{k}={v}" for k, v in jar.items()),
        "Referer": "https://mooc1.chaoxing.com/mycourse/studentcourse",
    }
)

cands = [
    f"https://mooc1.chaoxing.com/mooc-ans/work/phone/doHomeWork?courseId={COURSE}&workId={WORK}&classId={CLAZZ}&cpi={CPI}&mooc=1&worktype=workA&enc={ENC}",
    f"https://mooc1.chaoxing.com/mooc-ans/work/doHomeWork?courseId={COURSE}&workId={WORK}&classId={CLAZZ}&cpi={CPI}&mooc=1&worktype=workA&enc={ENC}",
]
for u in cands:
    try:
        r = s.get(u, timeout=25)
        b = r.text
        title = re.search(r"<title>(.*?)</title>", b, re.S)
        print("\n===", r.status_code, len(b), u[:120])
        print("   title:", (title.group(1).strip()[:40] if title else None))
        txt = re.sub(r"<[^>]+>", " ", b)
        print("   题干样本:", re.sub(r"\s+", " ", txt)[:200])
        for kw in ("单", "选题", "jump(", "workAnswerId", "题目"):
            print("   ", kw, b.count(kw))
    except Exception as e:
        print("ERR", e)
