import re
import sqlite3
from urllib.parse import urlencode

import requests

UA = (
    "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) "
    "Version/4.0 Chrome/124.0 Mobile Safari/537.36"
)
C, K, CPI = "265974101", "151632589", "484499915"
KNOW = "1216251301"
W = "1a9c7c8c66e9415b870d0abd8f02a409"
WENC = "2d4f2d8c8407dd37c578dc3b61ca3b34"
MID = "5913879494431693206568230"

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
        "Referer": f"https://mooc1.chaoxing.com/mooc-ans/knowledge/cards?clazzid={K}&courseid={C}&knowledgeid={KNOW}&num=1",
    }
)

base = {
    "courseId": C,
    "workId": W,
    "classId": K,
    "cpi": CPI,
    "worktype": "workA",
    "enc": WENC,
    "mooc": "1",
    "knowledgeid": KNOW,
    "jobid": f"work-{W}",
    "mid": MID,
}
variants = [
    "/mooc-ans/work/phone/doHomeWork",
    "/mooc-ans/work/doHomeWork",
    "/mooc-ans/work/task-work",
]
for p in variants:
    u = "https://mooc1.chaoxing.com" + p + "?" + urlencode(base)
    try:
        r = s.get(u, timeout=30)
        b = r.text
        t = re.search(r"<title>(.*?)</title>", b, re.S)
        txt = re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", b))
        print("\n===", r.status_code, len(b), p)
        print("   title:", t.group(1).strip()[:30] if t else None)
        print("   text:", txt[:160])
        print("   题目:", b.count("题目"), "单选题:", b.count("单选题"), "jump(:", b.count("jump("))
        if len(b) > 5000:
            open(rf"E:\xxt_auto\tools\_quiz_{p.strip('/').replace('/', '_')}.html", "w", encoding="utf-8").write(b)
    except Exception as e:
        print("ERR", p, e)
