import numpy as np
from PIL import Image, ImageDraw

SRC = r"C:\Users\11977\.dsh\attachments\v1\objects\d5\d5ec4fcb3d78752d5db95fc2c5fedbaee61b54d3a165bf140782bc8e03868da8"
OUT = r"E:\system\Desktop\xiangqi-assist\vision\level1_solution.png"

img = Image.open(SRC).convert("RGB")
d = ImageDraw.Draw(img, "RGBA")

XS = [80, 200, 326, 450, 575, 699, 824, 948, 1069]
YS = [745, 863, 982, 1099, 1218, 1336, 1456, 1576, 1697, 1820]

def P(fi, ri):
    return (XS[fi], YS[ri])

def arrow(a, b, color, width=7):
    d.line([a, b], fill=color, width=width)
    v = np.array(b) - np.array(a)
    L = float(np.hypot(*v))
    if L < 1e-6:
        return
    u = v / L
    n = np.array([-u[1], u[0]])
    tip = np.array(b)
    p1 = tip - u * 46 + n * 26
    p2 = tip - u * 46 - n * 26
    d.polygon([tuple(tip), tuple(p1), tuple(p2)], fill=color)

# 1) 马三进四：g6(6,3) -> f8(5,1)
a = P(6, 3); b = P(5, 1)
d.ellipse([a[0]-46, a[1]-46, a[0]+46, a[1]+46], outline=(40, 200, 80, 255), width=6)
arrow(a, b, (40, 200, 80, 230))
r = 34
d.ellipse([b[0]-r, b[1]-r, b[0]+r, b[1]+r], outline=(40, 200, 80, 255), width=5)
d.text((b[0]-10, b[1]-64), "1", fill=(40, 220, 90, 255))

# 2) 车三进一：g8(6,1) -> g9(6,0)  （黑将平5时）
a2 = P(6, 1); b2 = P(6, 0)
arrow(a2, b2, (255, 210, 40, 220))
# 3) 车三退三：g8(6,1) -> g5(6,4)  （黑将进1时，吃象带将）
b3 = P(6, 4)
arrow(a2, b3, (255, 120, 40, 220))
for p, t in ((b2, "2a"), (b3, "2b")):
    rr = 32
    d.ellipse([p[0]-rr, p[1]-rr, p[0]+rr, p[1]+rr], outline=(255, 240, 120, 255), width=4)
    d.text((p[0]+38, p[1]-14), t, fill=(255, 245, 160, 255))

img.save(OUT)
print("saved", OUT, img.size)
