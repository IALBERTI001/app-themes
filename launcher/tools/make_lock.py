"""Makes the Terminal Home lock screen wallpapers (portrait + landscape).

Run: python3 launcher/tools/make_lock.py
Writes launcher/app/src/main/res/drawable-nodpi/wall_lock_land.jpg and wall_lock_port.jpg.

Layout rule: Android's own lock screen draws the clock, date and media/notification
cards in the middle column. Keep that zone empty (grid only) and put the terminal
art in the free corners, so nothing clashes or gets covered.
"""
import math, os
from PIL import Image, ImageDraw, ImageFilter, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, '..', 'app', 'src', 'main', 'res', 'drawable-nodpi')
FONT = os.path.join(HERE, '..', 'app', 'src', 'main', 'assets', 'vt323.ttf')

BG_TOP = (6, 34, 15)
BG_BOT = (3, 22, 9)
GRID = (12, 58, 26)
PH = (51, 255, 102)
DIM = (31, 153, 64)
FAINT = (22, 105, 45)


def base(w, h):
    img = Image.new('RGB', (w, h))
    d = ImageDraw.Draw(img)
    for y in range(h):
        t = y / (h - 1)
        c = tuple(int(BG_TOP[i] * (1 - t) + BG_BOT[i] * t) for i in range(3))
        d.line([(0, y), (w, y)], fill=c)
    step = 64
    for x in range(0, w, step):
        d.line([(x, 0), (x, h)], fill=GRID, width=1)
    for y in range(0, h, step):
        d.line([(0, y), (w, y)], fill=GRID, width=1)
    # soft vignette so the corners fall off like an old CRT
    vig = Image.new('L', (w, h), 0)
    vd = ImageDraw.Draw(vig)
    vd.ellipse([-w * 0.25, -h * 0.25, w * 1.25, h * 1.25], fill=255)
    vig = vig.filter(ImageFilter.GaussianBlur(min(w, h) * 0.12))
    img = Image.composite(img, Image.new('RGB', (w, h), (1, 10, 4)), vig)
    return img


def glow_layer(w, h):
    return Image.new('RGB', (w, h), (0, 0, 0))


def add_glow(img, layer, radius):
    blur = layer.filter(ImageFilter.GaussianBlur(radius))
    out = Image.eval(Image.merge('RGB', [Image.eval(c, lambda v: v) for c in blur.split()]), lambda v: v)
    from PIL import ImageChops
    img = ImageChops.add(img, Image.eval(out, lambda v: int(v * 0.55)))
    return ImageChops.lighter(img, layer)


def text_block(d, x, y, size, lines, font_path=FONT):
    f_big = ImageFont.truetype(font_path, int(size * 1.35))
    f = ImageFont.truetype(font_path, size)
    yy = y
    for i, (txt, col) in enumerate(lines):
        ft = f_big if i == 0 else f
        d.text((x, yy), txt, font=ft, fill=col)
        yy += int((size * 1.35 if i == 0 else size) * 1.25)
    return yy


def radar(d, cx, cy, r):
    for k, rr in enumerate((r, r * 0.66, r * 0.33)):
        d.ellipse([cx - rr, cy - rr, cx + rr, cy + rr], outline=DIM if k == 0 else FAINT, width=3 if k == 0 else 2)
    d.line([(cx - r, cy), (cx + r, cy)], fill=FAINT, width=2)
    d.line([(cx, cy - r), (cx, cy + r)], fill=FAINT, width=2)
    for a in range(0, 360, 10):
        ln = r * (0.08 if a % 30 == 0 else 0.04)
        ca, sa = math.cos(math.radians(a)), math.sin(math.radians(a))
        d.line([(cx + ca * r, cy + sa * r), (cx + ca * (r - ln), cy + sa * (r - ln))], fill=DIM, width=3)
    # sweep
    for i in range(40):
        a = math.radians(-75 + i * 1.2)
        c = tuple(int(v * (0.15 + 0.85 * i / 39)) for v in PH)
        d.line([(cx, cy), (cx + math.cos(a) * r, cy + math.sin(a) * r)], fill=c, width=2)
    for bx, by in ((0.45, 0.10), (-0.40, -0.30), (0.15, 0.55), (-0.20, 0.35)):
        px, py = cx + bx * r, cy + by * r
        d.ellipse([px - 9, py - 9, px + 9, py + 9], fill=PH)


def scanlines(img):
    w, h = img.size
    sl = Image.new('L', (w, h), 255)
    sd = ImageDraw.Draw(sl)
    for y in range(0, h, 4):
        sd.line([(0, y), (w, y)], fill=215)
    black = Image.new('RGB', (w, h), (0, 0, 0))
    return Image.composite(img, black, sl)


def make(w, h, portrait):
    img = base(w, h)
    layer = glow_layer(w, h)
    d = ImageDraw.Draw(layer)
    s = w / 2560 if not portrait else w / 1600
    if not portrait:
        # Landscape: clock + cards use the middle column (about 27%..72% wide).
        # Terminal text top-left, readout bottom-left, radar on the right.
        text_block(d, int(130 * s), int(150 * s), int(74 * s), [
            ('TERMINAL LOCKED', PH), ('> USER: DRAKKAR', DIM), ('> SWIPE TO ACCESS_', DIM)])
        text_block(d, int(130 * s), int(1060 * s), int(50 * s), [
            ('SYSTEM STATUS', DIM), ('SECURITY ..... ACTIVE', FAINT),
            ('AUDIO ........ READY', FAINT), ('LINK ......... STANDBY', FAINT)])
        radar(d, int(2190 * s), int(800 * s), int(290 * s))
    else:
        # Portrait: clock + cards stack down the top/middle. Art goes low, above the shortcut buttons.
        text_block(d, int(110 * s), int(1830 * s), int(66 * s), [
            ('TERMINAL LOCKED', PH), ('> USER: DRAKKAR', DIM), ('> SWIPE TO ACCESS_', DIM)])
        radar(d, int(1300 * s), int(2010 * s), int(200 * s))
    img = add_glow(img, layer, 10 * s)
    img = scanlines(img)
    return img


if __name__ == '__main__':
    make(2560, 1600, False).save(os.path.join(RES, 'wall_lock_land.jpg'), quality=92)
    make(1600, 2560, True).save(os.path.join(RES, 'wall_lock_port.jpg'), quality=92)
    print('ok')
