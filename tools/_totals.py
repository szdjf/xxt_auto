"""统计每门课的 已完成/总任务点（PC 侧，只读，不影响手机刷课）。"""
import html as H
import json
import re
import sqlite3
import sys

import requests

DB = r"E:\xxt_auto\tools\_cookies.db"
XML = r"E:\xxt_auto\tools\_list_cache.xml"

UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/124.0 Safari/537.36"
)


def cookie_header() -> str:
    con = sqlite3.connect(f"file:{DB}?mode=ro", uri=True)
    rows = con.execute("select host_key,name,value from cookies").fetchall()
    con.close()
    parts = {}
    for host, name, value in rows:
        if "chaoxing" not in host or not value:
            continue
        parts[name] = value
    return "; ".join(f"{k}={v}" for k, v in parts.items())


def courses():
    raw = open(XML, encoding="utf-8", errors="ignore").read()
    m = re.search(r'<string name="courses">(.*?)</string>', raw, re.S)
    if not m:
        return []
    data = json.loads(H.unescape(m.group(1)))
    return data


def main():
    ck = cookie_header()
    print(f"cookie 条数 {ck.count('=')}", file=sys.stderr)
    s = requests.Session()
    s.headers.update({"User-Agent": UA, "Cookie": ck, "Referer": "https://mooc1.chaoxing.com/"})
    total_done = total_all = 0
    rows = []
    for c in courses():
        cid = c.get("courseId", "")
        title = c.get("title", "")
        href = c.get("href", "")
        try:
            r = s.get(href, timeout=20)
            url = r.url
            enc_m = re.search(r'enc["\']?\s*[=:]\s*["\']([0-9a-f]{16,})', r.text)
            if not enc_m:
                enc_m = re.search(r"enc=([0-9a-f]{16,})", url)
            enc = enc_m.group(1) if enc_m else ""
            clazz = c.get("clazzId", "")
            sc = (
                "https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/studentcourse"
                f"?courseid={cid}&clazzid={clazz}&enc={enc}"
            )
            t = s.get(sc, timeout=25).text
            mm = re.search(r"已完成任务点[:：]?\s*(\d+)\s*/\s*(\d+)", t)
            ch = len(set(re.findall(r'id="cur(\d+)"', t)))
            if mm:
                d, a = int(mm.group(1)), int(mm.group(2))
                total_done += d
                total_all += a
                rows.append((title, d, a, ch))
            else:
                rows.append((title, -1, -1, ch))
        except Exception as e:
            rows.append((title + f" ERR {e}", -1, -1, 0))
    for title, d, a, ch in rows:
        mark = "" if d >= 0 else "  (未取到)"
        print(f"{title[:30]:<32} {d}/{a}  章节{ch}{mark}")
    print(f"\n合计 已完成 {total_done} / 总任务点 {total_all}")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
