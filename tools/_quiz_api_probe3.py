"""再探 api/work：这次打印状态码 + 正文前 400 字，看 403 到底是反爬还是参数问题。"""
import re
import sqlite3

import requests

UA = (
    "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) "
    "Version/4.0 Chrome/124.0 Mobile Safari/537.36"
)
WORKID = "9df3ad835a35422a9317a1062756e38c"
JOBID = "work-9df3ad835a35422a9317a1062756e38c"

con = sqlite3.connect(r"file:E:\xxt_auto\tools\_cookies.db?mode=ro", uri=True)
jar = {}
for h, n, v in con.execute("select host_key,name,value from cookies"):
    if "chaoxing" in h and v:
        jar.setdefault(n, v)
print("cookies:", len(jar))

CK = "; ".join(f"{k}={v}" for k, v in jar.items())

cases = [
    (
        "A api/work 全参",
        f"https://mooc1.chaoxing.com/mooc-ans/api/work?api=1&workId={WORKID}"
        f"&jobid={JOBID}&originJobId={JOBID}&needRedirect=true&skipHeader=true",
        {"Referer": "https://mooc1.chaoxing.com/ananas/modules/work/index.html"},
    ),
    (
        "B api/work 只 workId",
        f"https://mooc1.chaoxing.com/mooc-ans/api/work?api=1&workId={WORKID}",
        {"Referer": "https://mooc1.chaoxing.com/mooc-ans/mycourse/studentcourse"},
    ),
    (
        "C 手机版 work",
        f"https://mooc1.chaoxing.com/mooc-ans/work/doHomeWorkNew?courseId=265974101"
        f"&workId={WORKID}&jobid={JOBID}&api=1",
        {"Referer": "https://mooc1.chaoxing.com/mooc-ans/mycourse/studentcourse"},
    ),
]

s = requests.Session()
for name, url, extra in cases:
    h = {
        "User-Agent": UA,
        "Cookie": CK,
        "Accept": "text/html,application/xhtml+xml,*/*",
        "X-Requested-With": "com.chaoxing.mobile",
    }
    h.update(extra)
    try:
        r = s.get(url, headers=h, timeout=25, allow_redirects=True)
    except Exception as e:  # noqa: BLE001
        print(name, "ERR", e)
        continue
    body = r.text
    txt = re.sub(r"<[^>]+>", " ", body)
    txt = re.sub(r"\s+", " ", txt).strip()
    print(f"\n=== {name} → {r.status_code} len={len(body)} final={r.url[:110]}")
    print("   title:", (re.search(r"<title>(.*?)</title>", body, re.S) or [None, ""])[1][:80])
    print("   文字:", txt[:400])
    for kw in ("question", "答題", "答题", "题目", "worktype", "填空题", "单选题"):
        if kw in body:
            print("   命中", kw, body.count(kw))
