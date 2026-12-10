import zipfile, re, sys

APK = r"E:\xxt_auto\android\app\build\outputs\apk\release\app-release.apk"
z = zipfile.ZipFile(APK)

keys = []
for n in z.namelist():
    if not n.endswith((".js", ".json", ".xml", ".txt", ".html", ".kt")):
        continue
    try:
        data = z.read(n).decode("utf-8", errors="ignore")
    except Exception:
        continue
    for m in re.finditer(r"sk-[A-Za-z0-9]{20,}", data):
        keys.append((n, "sk-*"))
    for m in re.finditer(r"ark-[A-Za-z0-9-]{20,}", data):
        keys.append((n, "ark-*"))

print("KEY_HITS =", len(keys))
for k in keys[:5]:
    print("  ", k)

print()
print("=== 大图资源（loli 图混淆后仍是 6 张 > 60KB 的 png）===")
big = [(n, z.getinfo(n).file_size) for n in z.namelist()
       if n.endswith(".png") and z.getinfo(n).file_size > 60000]
for n, s in sorted(big, key=lambda x: -x[1]):
    print(f"  {n}  {s/1024:.0f} KB")
print(f"  合计 {len(big)} 张")

z.close()