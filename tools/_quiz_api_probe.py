"""验证 /mooc-ans/api/work 这条入口能否直接打开章节测验。"""
import re
import sqlite3

import requests

UA = (
    "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) "
    "Version/4.0 Chrome/124.0 Mobile Safari/537.36"
)
W = "1a9c7c8c66e9415b870d0abd8f02a409"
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
        "Referer": "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards?clazzid=151632589&courseid=265974101&knowledgeid=1216251301&num=1",
    }
)
u = (
    "https://mooc1.chaoxing.com/mooc-ans/api/work?api=1"
    f"&workId={W}&jobid=work-{W}&originJobId=work-{W}&needRedirect=true&skipHeader=true"
)
r = s.get(u, timeout=40, allow_redirects=True)
b = r.text
print("=== status", r.status_code, "len", len(b))
print("history:", [h.status_code for h in r.history], "final:", r.url[:160])
t = re.search(r"<title>(.*?)</title>", b, re.S)
print("title:", t.group(1).strip()[:40] if t else None)
txt = re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", b))
print("text:", txt[:200])
for kw in ("单选题", "判断题", "题目", "jump(", "doHomeWork"):
    print("  ", kw, b.count(kw))
open(r"E:\xxt_auto\tools\_quiz_api.html", "w", encoding="utf-8").write(b)
