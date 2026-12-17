"""同一章节试 num=0/1/2 张卡片，看测验（work）是否在后面的卡片里。"""
import re
import sqlite3

import requests

UA = (
    "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) "
    "Version/4.0 Chrome/124.0 Mobile Safari/537.36"
)
COURSE, CLAZZ, CPI = "265974101", "151632589", "484499915"
ENC = "e1f328376076dc17a713aaf0f825ff37"
KID = "1216251301"  # 当前章 4.10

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

for num in (0, 1, 2):
    u = (
        "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards"
        f"?clazzid={CLAZZ}&courseid={COURSE}&knowledgeid={KID}&num={num}&ut=s&cpi={CPI}"
        f"&v=20160407-1&mooc2=1&enc={ENC}"
    )
    r = s.get(u, timeout=25)
    b = r.text
    mods = re.findall(r'module="([^"]+)"', b)
    print(f"num={num} status={r.status_code} len={len(b)} modules={mods}")
    for kw in ("doHomeWork", "workId", "workid", "ans-work", "测验"):
        c = b.count(kw)
        if c:
            i = b.find(kw)
            print("   ", kw, c, "→", re.sub(r"\s+", " ", b[max(0, i - 90) : i + 120])[:200])
