"""看 work 模块壳页（ananas/modules/work/index.html）怎么拼真实答题地址。"""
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

u = "https://mooc1.chaoxing.com/ananas/modules/work/index.html?v=2026-1204-2000&castscreen=0"
r = s.get(u, timeout=30)
b = r.text
print("===", r.status_code, len(b))
open(r"E:\xxt_auto\tools\_work_module.html", "w", encoding="utf-8").write(b)
for kw in ("doHomeWork", "workId", "workid", "enc", "postMessage", "parent.", "location.href"):
    print(f"  {kw}: {b.count(kw)}")
for kw in ("doHomeWork", "workId", "location.href"):
    i = b.find(kw)
    if i >= 0:
        print(f"--- {kw} 上下文:", re.sub(r"\s+", " ", b[max(0, i - 300) : i + 400]))
print("\n--- 引用的 js:")
print("\n".join(sorted(set(re.findall(r'<script[^>]+src="([^"]+)"', b)))))
