"""一次性侦察：找到《保护生物学》里「小测验」章节，打印它的任务点（attachments）结构。

目的：确认章节测验（Work 类型）在 cards 页里的真实字段（type / jobid / enc / otherInfo），
以及它对应的 iframe URL 形态，供刷课「随课做题」复用作业链。
"""
import json
import re
import sys

import requests

CK = json.load(open(r"E:\xxt_auto\tools\_cookies.json", encoding="utf-8"))
S = requests.Session()
for c in CK:
    if isinstance(c, dict) and "name" in c:
        S.cookies.set(c["name"], c["value"], domain=c.get("domain", "").lstrip("."))

UA = (
    "Mozilla/5.0 (Linux; Android 15; 23116PN5BC) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
)
S.headers.update({"User-Agent": UA})

COURSE_ID = "266148006"
CLAZZ_ID = "152110033"
CPI = "484499915"

mid = (
    "https://mooc1.chaoxing.com/visit/stucoursemiddle"
    f"?courseid={COURSE_ID}&clazzid={CLAZZ_ID}&cpi={CPI}&ismooc2=1&v=2"
)
r = S.get(mid, timeout=20, allow_redirects=True)
html = r.text
print("chapters page:", r.status_code, len(html), r.url[:120])

# 章节行：<div class="chapter_item" id="cur123456" onclick="toOld('123456',...)" ...>
items = re.findall(r'id="cur(\d+)"', html)
print("chapter count:", len(items))

# 找「小测验」
target = None
for m in re.finditer(r'<div[^>]*class="[^"]*chapter_item[^"]*"[^>]*id="cur(\d+)"[^>]*>(.{0,400}?)</div>', html, re.S):
    cid, body = m.group(1), m.group(2)
    text = re.sub(r"<[^>]+>", " ", body)
    text = re.sub(r"\s+", " ", text).strip()
    if "小测验" in text:
        target = (cid, text)
        print("FOUND chapter:", cid, text[:60])
        break

if not target:
    # 退化：打印全部章节名，人工找
    for m in re.finditer(r'<div[^>]*class="[^"]*chapter_item[^"]*"[^>]*id="cur(\d+)"[^>]*>(.{0,200}?)</div>', html, re.S):
        t = re.sub(r"<[^>]+>", " ", m.group(2))
        t = re.sub(r"\s+", " ", t).strip()
        if t:
            print("  ch", m.group(1), t[:40])
    sys.exit(0)

chap_id = target[0]
cards = (
    "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards"
    f"?clazzid={CLAZZ_ID}&courseid={COURSE_ID}&knowledgeid={chap_id}"
    f"&num=0&ut=s&cpi={CPI}&v=20160407-1&mooc2=1&isMicroCourse=false&editorPreview=0"
)
rc = S.get(cards, timeout=20)
print("cards page:", rc.status_code, len(rc.text))
body = rc.text
m = re.search(r"mArg\s*=\s*(\{.*?\})\s*;?\s*\n", body, re.S)
if not m:
    m = re.search(r'"attachments"\s*:\s*\[', body)
    print("mArg 未直接匹配，含 attachments 片段:", bool(m))
    i = body.find('"attachments"')
    print(body[max(0, i - 300): i + 2500])
else:
    raw = m.group(1)
    try:
        data = json.loads(raw)
    except Exception as e:
        print("json 解析失败:", e)
        print(raw[:1500])
        data = {}
    atts = data.get("attachments") or []
    print("attachments:", len(atts))
    for a in atts:
        keep = {k: a.get(k) for k in ("type", "jobid", "name", "objectId", "job", "enc", "otherInfo", "property")}
        print(json.dumps(keep, ensure_ascii=False)[:800])
