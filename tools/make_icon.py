"""生成象棋助手 App 图标。

设计：深色底 + 细棋盘线 + 一枚红漆棋子（牌面「帥」）。
自适应图标（Android 8+）拆成 background 色 + foreground 图（安全区 66%），
老系统用带圆角的整图 ic_launcher。

用法: python make_icon.py
输出: app/src/main/res/mipmap-*/ic_launcher*.png、drawable/ic_launcher_foreground.png
"""
import os

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "src", "main", "res")

S = 1080                     # 母版边长
BG_TOP = (16, 22, 27)
BG_BOT = (26, 38, 46)
RED = (198, 52, 43)
RED_DARK = (150, 34, 28)
FACE_HI = (250, 243, 231)
FACE_LO = (230, 217, 198)
INK = (176, 40, 34)

# 优先粗黑体：细体在大尺寸下会显得发散，棋子面撑不住
FONTS = [
    r"C:\Windows\Fonts\msyhbd.ttc",
    r"C:\Windows\Fonts\Dengb.ttf",
    r"C:\Windows\Fonts\simhei.ttf",
]


def load_font(size):
    for p in FONTS:
        if os.path.exists(p):
            try:
                return ImageFont.truetype(p, size)
            except Exception:
                continue
    return ImageFont.load_default()



def draw_glyph(img, cx, cy, r, ch="帥"):
    """把字画成一层，按墨迹裁边后略微横向压紧——「帥」两个字块天然偏松，压 5% 更饱满"""
    f = load_font(int(r * 1.02))
    tmp = Image.new("RGBA", (int(r * 3), int(r * 3)), (0, 0, 0, 0))
    ImageDraw.Draw(tmp).text((r * 0.6, r * 0.6), ch, font=f, fill=INK)
    box = tmp.getbbox()
    if box:
        tmp = tmp.crop(box)
    tmp = tmp.resize((max(1, int(tmp.width * 0.95)), tmp.height), Image.LANCZOS)
    img.alpha_composite(tmp, (int(cx - tmp.width / 2), int(cy - tmp.height / 2)))


def background():
    img = Image.new("RGB", (S, S), BG_TOP)
    d = ImageDraw.Draw(img)
    for y in range(S):
        t = y / (S - 1)
        c = tuple(int(BG_TOP[i] + (BG_BOT[i] - BG_TOP[i]) * t) for i in range(3))
        d.line([(0, y), (S, y)], fill=c)
    # 中心柔光
    glow = Image.new("L", (S, S), 0)
    gd = ImageDraw.Draw(glow)
    gd.ellipse([S * 0.18, S * 0.18, S * 0.82, S * 0.82], fill=46)
    glow = glow.filter(ImageFilter.GaussianBlur(90))
    img = Image.composite(Image.new("RGB", (S, S), (36, 58, 70)), img, glow)
    # 棋盘细线（九宫格感）
    line = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ld = ImageDraw.Draw(line)
    for i in range(1, 8):
        x = S * i / 8
        ld.line([(x, S * 0.10), (x, S * 0.90)], fill=(255, 255, 255, 14), width=3)
    for i in range(1, 6):
        y = S * 0.10 + (S * 0.80) * i / 6
        ld.line([(S * 0.10, y), (S * 0.90, y)], fill=(255, 255, 255, 14), width=3)
    img = Image.alpha_composite(img.convert("RGBA"), line)
    return img


def piece(size_px, with_shadow=True):
    """画一枚棋子，返回 RGBA 图层，边长 = size_px*2 左右"""
    pad = int(size_px * 0.22)
    n = size_px * 2 + pad * 2
    lay = Image.new("RGBA", (n, n), (0, 0, 0, 0))
    cx = cy = n / 2
    r = size_px

    if with_shadow:
        sh = Image.new("RGBA", (n, n), (0, 0, 0, 0))
        ImageDraw.Draw(sh).ellipse(
            [cx - r, cy - r + r * 0.10, cx + r, cy + r + r * 0.10], fill=(0, 0, 0, 150))
        lay = Image.alpha_composite(lay, sh.filter(ImageFilter.GaussianBlur(r * 0.10)))

    d = ImageDraw.Draw(lay)
    # 外圈红漆
    d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=RED)
    # 面
    face = Image.new("RGBA", (n, n), (0, 0, 0, 0))
    fd = ImageDraw.Draw(face)
    fr = r * 0.90
    fd.ellipse([cx - fr, cy - fr, cx + fr, cy + fr], fill=FACE_LO)
    # 顶部高光
    hi = Image.new("L", (n, n), 0)
    ImageDraw.Draw(hi).ellipse([cx - fr, cy - fr, cx + fr, cy - fr + fr * 1.2], fill=255)
    hi = hi.filter(ImageFilter.GaussianBlur(r * 0.18))
    face = Image.composite(Image.new("RGBA", (n, n), FACE_HI + (255,)), face, hi)
    lay = Image.alpha_composite(lay, face)
    # 内圈细线
    d = ImageDraw.Draw(lay)
    ir = r * 0.80
    d.ellipse([cx - ir, cy - ir, cx + ir, cy + ir], outline=RED_DARK, width=int(r * 0.035))
    return lay, n, r


def draw_char(lay, n, r, ch="帥"):
    d = ImageDraw.Draw(lay)
    font = load_font(int(r * 1.12))
    bbox = d.textbbox((0, 0), ch, font=font)
    w = bbox[2] - bbox[0]
    h = bbox[3] - bbox[1]
    d.text((n / 2 - w / 2 - bbox[0], n / 2 - h / 2 - bbox[1]), ch, font=font, fill=INK)
    return lay


def full_icon(round_corner=False):
    base = background()
    lay, n, r = piece(int(S * 0.31))
    base.alpha_composite(lay, (int(S / 2 - n / 2), int(S / 2 - n / 2)))
    full = base.copy()
    draw_glyph(full, S / 2, S / 2, r)

    mask = Image.new("L", (S, S), 0)
    md = ImageDraw.Draw(mask)
    if round_corner:
        md.ellipse([0, 0, S - 1, S - 1], fill=255)
    else:
        md.rounded_rectangle([0, 0, S - 1, S - 1], radius=int(S * 0.22), fill=255)
    out = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    out.paste(full, (0, 0), mask)
    return out


def foreground():
    """自适应图标前景：透明底，棋子只占中间安全区（约 66%）"""
    n = S
    lay = Image.new("RGBA", (n, n), (0, 0, 0, 0))
    p, pn, r = piece(int(S * 0.235), with_shadow=False)
    lay.alpha_composite(p, (int(S / 2 - pn / 2), int(S / 2 - pn / 2)))
    draw_glyph(lay, n / 2, n / 2, r)
    return lay


DENS = [("mdpi", 48, 108), ("hdpi", 72, 162), ("xhdpi", 96, 216),
        ("xxhdpi", 144, 324), ("xxxhdpi", 192, 432)]


def main():
    square = full_icon(False)
    circle = full_icon(True)
    fg = foreground()
    bg = background()

    for name, legacy, fg_px in DENS:
        d = os.path.join(RES, "mipmap-" + name)
        os.makedirs(d, exist_ok=True)
        square.resize((legacy, legacy), Image.LANCZOS).save(os.path.join(d, "ic_launcher.png"))
        circle.resize((legacy, legacy), Image.LANCZOS).save(os.path.join(d, "ic_launcher_round.png"))
        fg.resize((fg_px, fg_px), Image.LANCZOS).save(os.path.join(d, "ic_launcher_foreground.png"))
        bg.resize((fg_px, fg_px), Image.LANCZOS).save(os.path.join(d, "ic_launcher_background.png"))
        print("写入", d)

    prev = os.path.join(ROOT, "docs")
    os.makedirs(prev, exist_ok=True)
    square.resize((512, 512), Image.LANCZOS).save(os.path.join(prev, "icon-preview.png"))
    fg.resize((512, 512), Image.LANCZOS).save(os.path.join(prev, "icon-foreground.png"))
    square.resize((192, 192), Image.LANCZOS).save(os.path.join(prev, "icon-192.png"))
    print("预览图 -> docs/icon-preview.png")


if __name__ == "__main__":
    main()
