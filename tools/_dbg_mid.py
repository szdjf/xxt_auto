import html as H
import json
import re
import sqlite3

import requests

raw = open(r"E:\xxt_auto\tools\_list_cache.xml", encoding="utf-8", errors="ignore").read()
m = re.search(r'<string name="courses">(.*?)</string>', raw, re.S)
data = json.loads(H.unescape(m.group(1)))
c = [x for x in data if x.get("courseId") == "265974101"][0]
con = sqlite3.connect(r"file:E:\xxt_auto\tools\_cookies.db?mode=ro", uri=True)
ck = "; ".join(f"{n}={v}" for h, n, v in con.execute("select host_key,name,value from cookies") if "chaoxing" in h and v)
s = requests.Session()
s.headers.update({"User-Agent": "Mozilla/5.0", "Cookie": ck})
r = s.get(c["href"], timeout=20)
print("status", r.status_code)
print("url", r.url[:220])
print("len", len(r.text))
print(re.sub(r"\s+", " ", r.text[:500]))
