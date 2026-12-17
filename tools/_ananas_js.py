"""从学习通 ananas JS 里找章节测验 iframe 的 URL 拼法。"""
import re
import sqlite3

import requests

UA = (
    "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) "
    "Version/4.0 Chrome/124.0 Mobile Safari/537.36"
)
con = sqlite3.connect(r"file:E:\xxt_auto\tools\_cookies.db?mode=ro", uri=True)
jar = {}
for h, n, v in con.execute("select host_key,name,value from cookies"):
    if "chaoxing" in h and v:
        jar.setdefault(n, v)
s = requests.Session()
s.headers.update({"User-Agent": UA, "Cookie": "; ".join(f"{k}={v}" for k, v in jar.items())})

urls = [
    "https://mooc1.chaoxing.com/ananas/ext-4.2.0.663/all-classes.js",
]
for u in urls:
    r = s.get(u, timeout=60)
    b = r.text
    print("===", r.status_code, len(b))
    for kw in ("doHomeWork", "worktype", "ans-work-module"):
        idxs = [m.start() for m in re.finditer(kw, b)][:6]
        print(f"  {kw}: {len(idxs)} 处")
        for i in idxs[:3]:
            print("    ...", re.sub(r"\s+", " ", b[max(0, i - 220) : i + 260]))
