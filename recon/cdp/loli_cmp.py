from PIL import Image, ImageChops, ImageEnhance
import os

SRC = r'E:\壁纸\小嫂嫂1.png'
OUT = r'E:\xxt_auto\recon\shots\loli_preview'
os.makedirs(OUT, exist_ok=True)

im0 = Image.open(SRC).convert('RGB')

variants = []

# A: 全透明（当前）
def variant_alpha(white_cut, gain, blurr=0.6):
    from PIL import ImageFilter
    lum = im0.convert('L')
    w, h = im0.size
    px_l = lum.load()
    alpha = Image.new('L', (w, h), 0)
    pa = alpha.load()
    for y in range(h):
        for x in range(w):
            v = px_l[x, y]
            a = 0 if v >= white_cut else min(255, int(255 * ((white_cut - v) / white_cut) * gain))
            pa[x, y] = a
    alpha = alpha.filter(ImageFilter.GaussianBlur(blurr))
    rgba = im0.convert('RGBA')
    rgba.putalpha(alpha)
    return rgba

# B: Multiply 粉底（保留白毛，粉化）
def variant_multiply(pink, contrast, color):
    out = ImageChops.multiply(im0, Image.new('RGB', im0.size, pink))
    out = ImageEnhance.Contrast(out).enhance(contrast)
    out = ImageEnhance.Color(out).enhance(color)
    return out.convert('RGBA')

# C: Multiply 浅粉 + 强对比（白毛变浅粉，线条清晰）
def variant_soft(pink, contrast):
    out = ImageChops.multiply(im0, Image.new('RGB', im0.size, pink))
    out = ImageEnhance.Contrast(out).enhance(contrast)
    return out.convert('RGBA')

variants.append(("A alpha238_g3.4", variant_alpha(238, 3.4)))
variants.append(("A alpha225_g5", variant_alpha(225, 5.0)))
variants.append(("B pink205_c1.35", variant_multiply((255, 205, 222), 1.35, 1.25)))
variants.append(("B pink230_c1.8", variant_multiply((255, 230, 238), 1.8, 1.3)))
variants.append(("C pink240_c1.6", variant_soft((255, 240, 245), 1.6)))
variants.append(("C pink245_c2.2", variant_soft((255, 245, 248), 2.2)))

# 贴到 App 背景 #FFF7F8 上预览
CELL = 300
sheet = Image.new('RGB', (CELL * 3, CELL * 2), (255, 247, 248))
from PIL import ImageDraw
draw = ImageDraw.Draw(sheet)
for idx, (name, im) in enumerate(variants):
    t = im.resize((CELL, CELL), Image.LANCZOS)
    bg = Image.new('RGB', (CELL, CELL), (255, 247, 248))
    bg.paste(t, (0, 0), t)
    x, y = (idx % 3) * CELL, (idx // 3) * CELL
    sheet.paste(bg, (x, y))
    draw.text((x + 4, y + 4), name, fill=(20, 20, 20))

sheet.save(os.path.join(OUT, '_cmp.png'))
print("ok ->", os.path.join(OUT, '_cmp.png'))