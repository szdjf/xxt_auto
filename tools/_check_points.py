"""核对马原当前任务点完成数（服务端真值）+ 当前登录 uid。"""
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
print("uid cookie:", jar.get("_uid"), "| 姓名cookie:", jar.get("_uname"))
s = requests.Session()
s.headers.update(
    {
        "User-Agent": UA,
        "Cookie": "; ".join(f"{k}={v}" for k, v in jar.items()),
        "Referer": "https://mooc1.chaoxing.com/mycourse/studentcourse",
    }
)
u = (
    "https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/studentcourse"
    "?courseid=265974101&clazzid=151632589&enc=e1f328376076dc17a713aaf0f825ff37"
)
r = s.get(u, timeout=40)
b = r.text
print("status", r.status_code, len(b))
m = re.search(r"已完成任务点[：:]\s*<[^>]*>?\s*(\d+)\s*/\s*(\d+)", b)
print("已完成任务点:", m.groups() if m else "未匹配")
if not m:
    i = b.find("已完成任务点")
    print("上下文:", re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", b[max(0, i - 80) : i + 200])))
chaps = re.findall(r'id="cur(\d+)"', b)
print("章节节点数:", len(chaps))
open(r"E:\xxt_auto\tools\_stu_now.html", "w", encoding="utf-8").write(b)
