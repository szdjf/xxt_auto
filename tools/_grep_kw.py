import io, sys, re
sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')
base = r'E:\xxt_auto\tools' + chr(92)
for fn in ['_vjs_ext_deob.js', '_vid_deob.js']:
    c = open(base + fn, encoding='utf-8').read()
    for kw in ['reportUrl', 'media/log', '/log', 'log/a', 'playingTime', 'isdrag', 'otherInfo', 'jobid', 'playTime']:
        idx = [m.start() for m in re.finditer(kw, c)]
        print(fn, kw, len(idx), idx[:6])