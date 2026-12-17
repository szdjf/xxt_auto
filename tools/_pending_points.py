"""按章节统计「待完成任务点」数量，找出哪些章不止 1 个点。"""
import re
import sys

t = open(r"E:\xxt_auto\tools\_stu2.html", encoding="utf-8", errors="ignore").read()

# 每个章节行里同时有 catalog_name（标题）和 catalog_jindu（待完成点数）
rows = re.findall(
    r'<div class="catalog_name[^"]*"[^>]*>\s*(?:<[^>]+>\s*)*([^<]{2,60}?)\s*<.*?catalog_points_yi">(\d+)<',
    t,
    re.S,
)
if not rows:
    # 退化：按 cur 节点切块
    chunks = re.split(r'id="cur\d+"', t)
    rows = []
    for c in chunks[1:]:
        m1 = re.search(r'catalog_name[^>]*>\s*(?:<[^>]+>\s*)*([^<]{2,60})', c)
        m2 = re.search(r'catalog_points_yi">(\d+)<', c)
        if m1 and m2:
            rows.append((m1.group(1).strip(), m2.group(1)))

total = 0
multi = []
for name, n in rows:
    n = int(n)
    total += n
    if n > 1:
        multi.append((name, n))
print("章节数", len(rows), "待完成任务点合计", total)
print("多任务点的章节：")
for name, n in multi:
    print(f"  {name[:40]}  待完成 {n}")
sys.stdout.reconfigure(encoding="utf-8")
