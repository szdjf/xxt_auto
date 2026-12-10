import zipfile

APK = r"E:\xxt_auto\android\app\build\outputs\apk\release\app-release.apk"
z = zipfile.ZipFile(APK)

print("=== res/ 下所有文件 ===")
res = [n for n in z.namelist() if n.startswith("res/")]
print("res 文件数:", len(res))
# 找出大小 >= 50KB 的（loli 图都是 80KB+）
big = [(n, z.getinfo(n).file_size) for n in res if z.getinfo(n).file_size > 50000]
print("大于 50KB 的:", len(big))
for n, s in sorted(big, key=lambda x: -x[1])[:20]:
    print(f"  {n}  {s/1024:.0f} KB")

print()
print("=== assets/ ===")
assets = [n for n in z.namelist() if n.startswith("assets/")]
for n in assets[:20]:
    print(f"  {n}  {z.getinfo(n).file_size/1024:.0f} KB")

z.close()