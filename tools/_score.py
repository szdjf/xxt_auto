import sqlite3, re, requests
c = sqlite3.connect(r"E:\xxt_auto\tools\_ck2.db")
rows = c.execute("select host_key,name,value from cookies").fetchall()
jar = {}
for h,n,v in rows:
    if "chaoxing" in h or "edu" in h:
        jar[n] = v
print("cookie数:", len(jar))
H={"User-Agent":"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"}
urls = {
 "导论2":"https://mooc1.chaoxing.com/mooc-ans/work/doHomeWorkNew?courseId=265974101&workAnswerId=56626167&workId=55048442&api=1&knowledgeid=1216251236&classId=151632589&oldWorkId=9df3ad835a35422a9317a1062756e38c&jobid=work-9df3ad835a35422a9317a1062756e38c&isphone=false&submit=true&enc=073d410fd79769733e5d14a904dfb5e9&cpi=484499915&mooc2=1&skipHeader=true",
}
for k,u in urls.items():
    r = requests.get(u, cookies=jar, headers=H, timeout=30)
    t = r.text
    print(k, r.status_code, len(t))
    for kw in ["得分","分数","我的得分","成绩","stuStatus","已完成"]:
        for m in re.finditer(kw, t):
            s = max(0, m.start()-60); print("  ...", re.sub(r"\s+"," ", t[s:m.start()+80])[:150]); break
