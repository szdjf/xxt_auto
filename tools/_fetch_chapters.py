"""用手机 WebView 导出的 cookie 在 PC 上抓「大学体育5」章节页，分析完成状态标记。"""
import json
import re
import urllib.request

cookies = json.load(open(r"E:\xxt_auto\tools\_cookies.json", encoding="utf-8"))
jar = {}
for c in cookies:
    d = c["domain"].lstrip(".")
    if "chaoxing" in d:
        # 更具体的域优先
        if c["name"] not in jar or d in ("mooc2-ans.chaoxing.com", "chaoxing.com"):
            jar[c["name"]] = c["value"]
cookie = "; ".join(f"{k}={v}" for k, v in jar.items())

url = (
    "https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/studentcourse"
    "?courseid=266057910&clazzid=151853260&cpi=414308353"
    "&enc=39e3d5ca101eba1f309f4c57471ef8f8&ut=s"
)
req = urllib.request.Request(
    url,
    headers={
        "Cookie": cookie,
        "User-Agent": "Mozilla/5.0 (Linux; Android 10; MI 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36 ChaoXingStudy",
        "Referer": "https://mooc2-ans.chaoxing.com/",
    },
)
try:
    r = urllib.request.urlopen(req, timeout=20)
    html = r.read().decode("utf-8", "ignore")
    print("HTTP", r.status, len(html))
except Exception as e:
    print("ERR", e)
    raise SystemExit

open(r"E:\xxt_auto\tools\_stu_course.html", "w", encoding="utf-8").write(html)
print("icon_yiwanc:", html.count("icon_yiwanc"))
print("已完成:", html.count("已完成"))
print("bntHoverTips:", html.count("bntHoverTips"))
print("chapter_item:", html.count("chapter_item"))
m = re.search(r"toOld\s*\(([^)]{0,120})\)", html)
print("toOld sample:", m.group(0)[:150] if m else None)
# 找「已完成」附近文本
for mm in list(re.finditer("已完成", html))[:8]:
    print("...", re.sub(r"\s+", " ", html[max(0, mm.start() - 80):mm.start() + 40]))