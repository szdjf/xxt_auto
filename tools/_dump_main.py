import io, sys
p = r'E:\xxt_auto\src\main.ts'
t = io.open(p, encoding='utf-8').read()
marker = sys.argv[1]
n = int(sys.argv[2]) if len(sys.argv) > 2 else 4000
i = t.find(marker)
if i < 0:
    print('NOT FOUND', marker)
else:
    print(t[i:i + n])