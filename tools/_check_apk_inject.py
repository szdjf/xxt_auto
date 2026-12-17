import zipfile, sys
p = r'E:\xxt_auto\android\app\build\outputs\apk\release\app-release.apk'
z = zipfile.ZipFile(p)
names = [n for n in z.namelist() if n.endswith('inject.js')]
print('inject assets:', names)
for n in names:
    b = z.read(n).decode('utf-8', errors='ignore')
    for kw in ['ans-attach-ct', 'ans-job-finished', 'ans-insertvideo', 'collectDocs', 'queryActive', 'hasAutoJobModule']:
        print(kw, kw in b)
    print('len', len(b))