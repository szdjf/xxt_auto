"""把 adb logcat 里 XXT 的刷课/做题相关行抽出来（去掉 autoTick/bridge 噪声）。"""
import re
import subprocess
import sys

ADB = r"E:\JDK\platform-tools\adb.exe"
lines = int(sys.argv[1]) if len(sys.argv) > 1 else 120
out = subprocess.run([ADB, "logcat", "-d"], capture_output=True, text=True, encoding="utf-8", errors="replace")
keep = []
for ln in out.stdout.splitlines():
    if " XXT " not in ln:
        continue
    if re.search(r"autoTick|\[bridge\]|\[shell\]|派发", ln):
        continue
    keep.append(ln)
for ln in keep[-lines:]:
    print(ln[18:])
