import re

p = r"E:\xxt_auto\src\main.ts"
s = open(p, encoding="utf-8").read()

# 1)
s2, n1 = re.subn(
    r"(cpi: tree\.cpi,)(\s+)empty: tree\.chapters\.length === 0,",
    r"\1\2pointsDone: tree.pointsDone,\2pointsTotal: tree.pointsTotal,\2empty: tree.chapters.length === 0,",
    s,
)
# 2)
s2, n2 = re.subn(
    r"(cpi: tree\.cpi,)(\s+)empty: false,",
    r"\1\2pointsDone: tree.pointsDone,\2pointsTotal: tree.pointsTotal,\2empty: false,",
    s2,
)
# 3) cpi: tree.cpi, /** ... */ empty: tree.empty
s2, n3 = re.subn(
    r"(cpi: tree\.cpi,)(\s+)(/\*\*\s*\*\s*`empty=true`.*?\*/\s+)empty: tree\.empty,",
    r"\1\2pointsDone: tree.pointsDone,\2pointsTotal: tree.pointsTotal,\2\3empty: tree.empty,",
    s2,
    flags=re.S,
)
# 4)
s2, n4 = re.subn(
    r"(cpi: tree\.cpi,)(\s+)empty: tree\.empty,",
    r"\1\2pointsDone: tree.pointsDone,\2pointsTotal: tree.pointsTotal,\2empty: tree.empty,",
    s2,
)
print("n1..n4 =", n1, n2, n3, n4)
open(p, "w", encoding="utf-8").write(s2)