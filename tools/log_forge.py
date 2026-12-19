"""按破解出的公式给学习通 /multimedia/log 生成合法 enc（并可实发）。

用法（先抓一条真实心跳 URL 存到 tools/_last_log.txt，或用 --url 传入）：

  python tools/log_forge.py --url "<把一条真实 /multimedia/log 的完整 URL 粘这里>" --playing-time 1258 --send

只算不发：去掉 --send。

公式（逆向 videojs-ext.min.js 得到）：
  md5("[clazzId][userid][jobid][objectId][playingTime*1000][d_yHJ!$pdA~5][duration*1000][clipTime]")
"""
from __future__ import annotations

import argparse
import hashlib
import re
import sqlite3
import sys
import urllib.parse
import urllib.request

SALT = "d_yHJ!$pdA~5"


def calc_enc(clazz: str, userid: str, jobid: str, oid: str, pt: int, dur: int, clip: str) -> str:
    raw = (
        f"[{clazz}][{userid}][{jobid}][{oid}]"
        f"[{pt * 1000}][{SALT}][{dur * 1000}][{clip}]"
    )
    return hashlib.md5(raw.encode()).hexdigest()


def cookies() -> str:
    con = sqlite3.connect(r"file:E:/xxt_auto/tools/_cookies.db?mode=ro", uri=True)
    jar = {}
    for host, name, value in con.execute("select host_key,name,value from cookies"):
        if "chaoxing" in host and value:
            jar.setdefault(name, value)
    return "; ".join(f"{k}={v}" for k, v in jar.items())


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--url", default="")
    ap.add_argument("--playing-time", type=int, default=-1)
    ap.add_argument("--send", action="store_true")
    a = ap.parse_args()

    url = a.url.strip()
    if not url:
        try:
            url = open(r"E:/xxt_auto/tools/_last_log.txt", encoding="utf-8").read().strip()
        except OSError:
            print("需要一条真实 /multimedia/log URL（--url 或 tools/_last_log.txt）")
            sys.exit(1)

    q = urllib.parse.urlparse(url)
    qs = urllib.parse.parse_qs(q.query)
    need = ["clazzId", "userid", "jobid", "objectId", "duration", "clipTime"]
    missing = [k for k in need if k not in qs]
    if missing:
        print("URL 缺少参数:", missing)
        sys.exit(1)

    clazz = qs["clazzId"][0]
    userid = qs["userid"][0]
    jobid = qs["jobid"][0]
    oid = qs["objectId"][0]
    dur = int(qs["duration"][0])
    clip = qs["clipTime"][0]
    old_pt = int(qs["playingTime"][0])

    pt = a.playing_time if a.playing_time >= 0 else dur - 1
    enc = calc_enc(clazz, userid, jobid, oid, pt, dur, clip)
    new_url = re.sub(r"playingTime=\d+", f"playingTime={pt}", url)
    new_url = re.sub(r"enc=[0-9a-f]+", f"enc={enc}", new_url)

    print(f"原进度 {old_pt}s → 目标 {pt}s / 总长 {dur}s")
    print(f"enc = {enc}")
    print(f"URL = {new_url[:200]}…")

    if not a.send:
        print("\n（未发送；加 --send 实发）")
        return

    req = urllib.request.Request(
        new_url,
        headers={
            "User-Agent": "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) "
            "Version/4.0 Chrome/124.0 Mobile Safari/537.36",
            "Cookie": cookies(),
            "Referer": "https://mooc1.chaoxing.com/anans/",
        },
    )
    try:
        r = urllib.request.urlopen(req, timeout=30)
        body = r.read().decode("utf-8", "replace")
        print("HTTP", r.status, body[:400])
    except Exception as e:  # noqa: BLE001
        print("发送失败:", e)


if __name__ == "__main__":
    main()
