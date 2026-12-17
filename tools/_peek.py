import io, sys
sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')
c = open(r'E:\xxt_auto\tools\_vjs_ext_deob.js', encoding='utf-8').read()
a = int(sys.argv[1]); b = int(sys.argv[2])
print(c[a:b])