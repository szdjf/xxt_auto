from PIL import Image, ImageEnhance, ImageFilter
import glob, os, sys

# 方案：白色→透明（alpha = 255 - 亮度），保留原始颜色
# 这样白发变成半透明，深色线条和紫眼睛保留，直接浮在 App 的粉背景上

SRC = sorted(glob.glob(r'E:\壁纸\小嫂嫂*.png'))
OUT = r'E:\xxt_auto\android\app\src\main\res\drawable'
PREVIEW = r'E:\xxt_auto\recon\shots\loli_preview'

os.makedirs(PREVIEW, exist_ok=True)

# 可调参数
WHITE_CUT = 238     # >= 这个亮度视作全透明
FLOOR = 0.0         # alpha 保留的下限放大系数


def build(path, out_png, preview_png, bg=(255, 247, 248)):
    im = Image.open(path).convert('RGB')

    # 亮度
    lum = im.convert('L')

    # alpha = 255 * clamp((WHITE_CUT - lum) / (WHITE_CUT - 0) * FLOOR_GAIN)
    # 用线性映射：亮度 >= WHITE_CUT -> 0；亮度越低 -> alpha 越高
    px_l = lum.load()
    w, h = im.size
    alpha = Image.new('L', (w, h), 0)
    pa = alpha.load()
    for y in range(h):
        for x in range(w):
            v = px_l[x, y]
            if v >= WHITE_CUT:
                a = 0
            else:
                a = int(255 * ((WHITE_CUT - v) / WHITE_CUT) * 3.4)
                if a > 255:
                    a = 255
            pa[x, y] = a

    # 边缘稍微柔化一点，避免锯齿
    alpha = alpha.filter(ImageFilter.GaussianBlur(0.6))

    rgba = im.convert('RGBA')
    rgba.putalpha(alpha)

    # 直接把 RGBA 存成 png（透明通道交给 Android）
    rgba.save(out_png, optimize=True)

    # 预览：贴到粉背景上看效果
    canvas = Image.new('RGB', (w, h), bg)
    canvas.paste(rgba, (0, 0), rgba)
    canvas.save(preview_png)


for i, p in enumerate(SRC, 1):
    out = os.path.join(OUT, f'loli_{i}.png')
    prev = os.path.join(PREVIEW, f'p{i}.png')
    build(p, out, prev)
    print(f'  loli_{i}.png  {os.path.getsize(out)/1024:.0f} KB')

# 拼一张对比图
imgs = [Image.open(os.path.join(PREVIEW, f'p{i}.png')) for i in range(1, 7)]
cell = 260
sheet = Image.new('RGB', (cell * 3, cell * 2), (255, 247, 248))
for idx, im in enumerate(imgs):
    t = im.resize((cell, cell), Image.LANCZOS)
    sheet.paste(t, ((idx % 3) * cell, (idx // 3) * cell))
sheet.save(os.path.join(PREVIEW, '_sheet.png'))
print('  sheet -> ', os.path.join(PREVIEW, '_sheet.png'))