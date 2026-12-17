import re, json, sys, io
sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')
ui = open(r'E:\xxt_auto\tools\_vid_index.js', encoding='utf-8').read()
raw = open(r'E:\xxt_auto\tools\_strtab.txt', encoding='utf-8').read()
m = json.loads(raw[raw.index('{'):raw.rindex('}')+1])
tab = {int(k): v for k, v in m.items()}
pat = re.compile(r"_0x[0-9a-f]+\(0x([0-9a-f]+)\)")
def rep(mo):
    i = int(mo.group(1), 16)
    return json.dumps(tab.get(i, '<?%d>' % i))
out = pat.sub(rep, ui)
a = int(sys.argv[1]); b = int(sys.argv[2])
print(out[a:b])