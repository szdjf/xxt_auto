import re

b = open(r"E:\xxt_auto\tools\_card_num1.html", encoding="utf-8", errors="ignore").read()
srcs = sorted(set(re.findall(r'<script[^>]+src="([^"]+)"', b)))
print("SCRIPTS:")
for s in srcs:
    print("  ", s)
inline = re.findall(r"<script(?![^>]*src)[^>]*>(.*?)</script>", b, re.S)
print("INLINE blocks:", len(inline))
for i, blk in enumerate(inline):
    for kw in ("doHomeWork", "worktype", "workid", "ans-work"):
        if kw in blk:
            j = blk.find(kw)
            print(f"--- inline#{i} {kw}: ...", re.sub(r"\s+", " ", blk[max(0, j - 300) : j + 400]))
            break
