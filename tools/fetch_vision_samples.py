"""
从设备 WebView 的 Cookies.db 提取学习通 cookie，下载真实题图样本。

用途：视觉模型准确率回归基线的样本获取（只读 GET，不触发任何提交）。

用法：
  python fetch_vision_samples.py
"""

import sqlite3
import urllib.request
from pathlib import Path

DB = Path(r"E:\xxt_auto\recon\Cookies.db")
OUT = Path(r"E:\xxt_auto\recon\vision_baseline\samples")

# paper_cache 里提取到的真实题图（学习通 star3 原图）
URLS = [
    "https://p.ananas.chaoxing.com/star3/origin/058b4e6e8878f98611a5336f7d5b9471.png",
    "https://p.ananas.chaoxing.com/star3/origin/0b00e79e7cf98f5930d3dc7a81d3f1ed.png",
    "https://p.ananas.chaoxing.com/star3/origin/4361f62697c8f70ce190363acfe14cb2.png",
    "https://p.ananas.chaoxing.com/star3/origin/a386ece0616daa3d953f339b12cc6318.png",
    "https://p.ananas.chaoxing.com/star3/origin/b07c9ea6e3d58ff46f25010325b8657c.png",
    "https://p.ananas.chaoxing.com/star3/origin/b1ea67881768747869be742cb59709fd.png",
    "https://p.ananas.chaoxing.com/star3/origin/f63f45f65d5f9a0c0c6fc99fd6604ff2.png",
]


def cookie_header() -> str:
    con = sqlite3.connect(DB)
    rows = con.execute(
        "select host_key, name, value from cookies where host_key like '%chaoxing%' "
        "and length(value) > 0"
    ).fetchall()
    con.close()
    # 优先用 mooc1 域，同名去重
    seen = {}
    for host, name, value in rows:
        if name not in seen or host == "mooc1.chaoxing.com":
            seen[name] = value
    return "; ".join(f"{k}={v}" for k, v in seen.items())


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    if not DB.exists():
        print(f"缺少 {DB}。先跑：\n  adb -s b6c3e379 shell 'su -c \"cp /data/data/top.xxtauto.app/app_webview/Default/Cookies /sdcard/Cookies.db\"'\n  adb -s b6c3e379 pull /sdcard/Cookies.db {DB}")
        return
    ck = cookie_header()
    print(f"cookie 头长度: {len(ck)}")
    ok = 0
    for u in URLS:
        name = u.rsplit("/", 1)[-1]
        dst = OUT / name
        req = urllib.request.Request(
            u,
            headers={
                "User-Agent": (
                    "Mozilla/5.0 (Linux; Android 13; MI 8) AppleWebKit/537.36 "
                    "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
                ),
                "Referer": "https://mooc1.chaoxing.com/",
                "Cookie": ck,
            },
        )
        try:
            with urllib.request.urlopen(req, timeout=25) as r:
                data = r.read()
            dst.write_bytes(data)
            print(f"OK   {name}  {len(data)} bytes")
            ok += 1
        except Exception as e:  # noqa: BLE001
            print(f"FAIL {name}  {e}")
    print(f"\n成功 {ok}/{len(URLS)} -> {OUT}")


if __name__ == "__main__":
    main()
