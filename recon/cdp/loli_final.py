from PIL import Image, ImageEnhance
import glob, os
from collections import Counter

# ⚠️ v4（2026-11-05）——真正的 bug 修好了：
#
# 之前 v3 的顺序是「先归一化背景色 → 再 Contrast」。这是错的：
#   归一化把背景精确映射到 BG=(255,247,248)，
#   Contrast(1.55) 以 127.5 为支点把 (255,247,248) 推到 → 1.55*(247-127.5)+127.5 ≈ 312 → 截断成 255
#   ⇒ 背景又变回纯白，屏幕上还是白方块。
#
# 正确顺序：**先提对比度，最后再归一化**。这样归一化是最后一步，不会再被破坏。
#
# 另外：原图背景色并不统一（有白、有淡粉、有灰）。
# 所以逐图采样真实背景色 bg_src（边缘众数），再按通道比例映射到 BG。

BG = (255, 247, 248)   # = App 背景 BgPageLight #FFF7F8
CONTRAST = 1.55

SRC = sorted(glob.glob(r'E:\壁纸\小嫂嫂*.png'))
OUT = r'E:\xxt_auto\android\app\src\main\res\drawable'


def sample_bg(im):
    """取边缘一圈像素的众数（量化到 8 级）作为该图背景色。"""
    w, h = im.size
    px = im.load()
    edge = []
    step = max(1, w // 60)
    for x in range(0, w, step):
        edge.append(px[x, 0])
        edge.append(px[x, h - 1])
    for y in range(0, h, step):
        edge.append(px[0, y])
        edge.append(px[w - 1, y])
    q = [(c[0] // 8 * 8, c[1] // 8 * 8, c[2] // 8 * 8) for c in edge]
    common = Counter(q).most_common(1)[0][0]
    exact = [c for c in edge if (c[0] // 8 * 8, c[1] // 8 * 8, c[2] // 8 * 8) == common]
    n = len(exact)
    return tuple(sum(c[i] for c in exact) // n for i in range(3))


for i, p in enumerate(SRC, 1):
    im = Image.open(p).convert('RGB')

    # ① 先提对比度（让角色细节清晰）
    im = ImageEnhance.Contrast(im).enhance(CONTRAST)

    # ② 在**提完对比度之后**采样背景色（这样才和最终要对齐的颜色一致）
    bg_src = sample_bg(im)

    # ③ 逐通道比例映射：bg_src → BG（精确，且是最后一步不会被破坏）
    ratios = [(BG[ch] / bg_src[ch]) if bg_src[ch] > 0 else 1.0 for ch in range(3)]
    w, h = im.size
    px = im.load()
    out = Image.new('RGB', (w, h))
    po = out.load()
    for y in range(h):
        for x in range(w):
            c = px[x, y]
            po[x, y] = (
                min(255, int(c[0] * ratios[0])),
                min(255, int(c[1] * ratios[1])),
                min(255, int(c[2] * ratios[2])),
            )

    dst = os.path.join(OUT, f'loli_{i}.png')
    out.save(dst, optimize=True)
    print(f'  loli_{i}.png  背景{bg_src} → BG  {os.path.getsize(dst)/1024:.0f} KB')

print()
print('=== 四角校验（应全为 255,247,248）===')
allok = True
for i in range(1, 7):
    im = Image.open(os.path.join(OUT, f'loli_{i}.png')).convert('RGB')
    w, h = im.size
    px = im.load()
    cs = [px[0, 0], px[w - 1, 0], px[0, h - 1], px[w - 1, h - 1]]
    ok = all(abs(c[0] - BG[0]) <= 3 and abs(c[1] - BG[1]) <= 3 and abs(c[2] - BG[2]) <= 3 for c in cs)
    if not ok:
        allok = False
    print(f'  loli_{i}.png  {cs[0]} {cs[1]}  {"OK" if ok else "MISMATCH"}')
print('全部通过' if allok else '仍有不匹配（见上）')

CELL = 300
sheet = Image.new('RGB', (CELL * 3, CELL * 2), BG)
for idx in range(6):
    im = Image.open(os.path.join(OUT, f'loli_{idx+1}.png'))
    t = im.resize((CELL, CELL), Image.LANCZOS)
    sheet.paste(t, ((idx % 3) * CELL, (idx // 3) * CELL))
prev = r'E:\xxt_auto\recon\shots\loli_preview\_final4.png'
sheet.save(prev)
print('  preview ->', prev)