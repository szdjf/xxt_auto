"""PC 侧再验：doHomeWork 候选入口 + api/work，看是否出题（带完整浏览器指纹头）。"""
import re
import sqlite3

import requests

UA = (
    "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) "
    "Version/4.0 Chrome/124.0 Mobile Safari/537.36"
)
C, K, CPI, KNOW = "265974101", "151632589", "484499915", "1216251301"
W = "1a9c7c8c66e9415b870d0abd8f02a409"
ENC = "2d4f2d8c8407dd37c578dc3b61ca3b34"
JOB = f"work-{W}"

con = sqlite3.connect(r"file:E:\xxt_auto\tools\_cookies.db?mode=ro", uri=True)
jar = {}
for h, n, v in con.execute("select host_key,name,value from cookies"):
    if "chaoxing" in h and v:
        jar.setdefault(n, v)
cookie = "; ".join(f"{k}={v}" for k, v in jar.items())
ref = f"https://mooc1.chaoxing.com/mooc-ans/knowledge/cards?clazzid={K}&courseid={C}&knowledgeid={KNOW}&num=1"

cands = {
    "api/work": f"https://mooc1.chaoxing.com/mooc-ans/api/work?api=1&workId={W}&jobid={JOB}&originJobId={JOB}&needRedirect=true&skipHeader=true",
    "phone/doHomeWork": f"https://mooc1.chaoxing.com/mooc-ans/work/phone/doHomeWork?courseId={C}&workId={W}&classId={K}&cpi={CPI}&worktype=workA&enc={ENC}&knowledgeid={KNOW}&jobid={JOB}&mooc=1",
    "doHomeWork(no enc)": f"https://mooc1.chaoxing.com/mooc-ans/work/doHomeWork?courseId={C}&workId={W}&classId={K}&cpi={CPI}&worktype=workA&knowledgeid={KNOW}&jobid={JOB}&mooc=1",
}
for name, u in cands.items():
    h = {
        "User-Agent": UA,
        "Cookie": cookie,
        "Referer": ref,
        "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "X-Requested-With": "com.chaoxing.mobile",
    }
    try:
        r = requests.get(u, headers=h, timeout=40, allow_redirects=True)
        b = r.text
        title = re.search(r"<title>(.*?)</title>", b, re.S)
        txt = re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", b))[:160]
        print(f"\n=== {name}: {r.status_code} len={len(b)} 跳转={[x.status_code for x in r.history]}")
        print("   final:", r.url[:130])
        print("   title:", title.group(1).strip()[:30] if title else None)
        print("   text:", txt)
        print("   题目/单选/判断:", b.count("题目"), b.count("单选题"), b.count("判断题"))
    except Exception as e:
        print(name, "ERR", e)
