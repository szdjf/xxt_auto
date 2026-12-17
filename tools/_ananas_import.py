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
s.headers.update(
    {
        "User-Agent": UA,
        "Cookie": "; ".join(f"{k}={v}" for k, v in jar.items()),
        "Referer": "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards",
    }
)

for u in [
    "https://mooc1.chaoxing.com/ananas/ext/import-all-classes.js?v=2026-1212-0000",
]:
    r = s.get(u, timeout=90)
    b = r.text
    print("===", r.status_code, len(b), u)
    print("  含 importScript / .js 次数:", len(re.findall(r"\.js(['\"]|$)", b)))
    print("  head:", re.sub(r"\s+", " ", b)[:600])
    for kw in ("doHomeWork", "worktype", "workType", "ans-work"):
        n = b.count(kw)
        print(f"  {kw}: {n}")
        if n:
            i = b.find(kw)
            print("    ...", re.sub(r"\s+", " ", b[max(0, i - 400) : i + 500]))
