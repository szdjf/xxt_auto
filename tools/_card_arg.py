import re

b = open(r"E:\xxt_auto\tools\_card111.html", encoding="utf-8", errors="ignore").read()
i = b.find("mArg")
seg = b[i : i + 2500]
print(re.sub(r"\s+", " ", seg)[:2200])
print("\n--- 页面里出现的参数键:")
for kw in ("clazzid", "courseid", "knowledgeid", "cpi", "ut=", "mooc2"):
    n = b.count(kw)
    print(f"  {kw}: {n}")
print("\n--- location/url 线索:")
for m in re.findall(r"(?:var|let)\s+(\w+)\s*=\s*['\"][^'\"]{0,120}knowledge/cards[^'\"]*['\"]", b):
    print("  var", m)
for m in re.findall(r"['\"]([^'\"]*knowledge/cards[^'\"]*)['\"]", b)[:6]:
    print("  url:", m[:180])
