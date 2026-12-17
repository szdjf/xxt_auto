import re

html = open(r"E:\xxt_auto\tools\_stu_course.html", encoding="utf-8").read()
blocks = re.split(r'(?=<div class="chapter_item")', html)[1:]
for b in blocks:
    m = re.search(r'title="([^"]+)"', b)
    title = m.group(1) if m else "?"
    cid = re.search(r"toOld\('(\d+)',\s*'(\d+)'", b)
    pend = re.search(r'<span class="catalog_points_yi">(\d+)</span>', b)
    tip = re.search(r'<span class="bntHoverTips">([^<]*)<', b)
    tot = re.search(r'class="knowledgeJobCount"[^>]*value="(\d+)"', b) or re.search(r'value="(\d+)"[^>]*class="knowledgeJobCount"', b)
    print(f"{cid.group(2) if cid else '?':>12} {title[:24]:<26} pending={pend.group(1) if pend else '-'} total={tot.group(1) if tot else '-'} tip={tip.group(1) if tip else 'NONE'}")
print("count", len(blocks))