import numpy as np
from PIL import Image

SRC = r"C:\Users\11977\.dsh\attachments\v1\objects\d5\d5ec4fcb3d78752d5db95fc2c5fedbaee61b54d3a165bf140782bc8e03868da8"
img = Image.open(SRC).convert("RGB")
a = np.asarray(img).astype(np.float32)
gray = a.mean(axis=2)
W, H = img.size

XS = [80, 200, 326, 450, 575, 699, 824, 948, 1069]
YS = [745, 863, 982, 1099, 1218, 1336, 1456, 1576, 1697, 1820]
dx = (XS[-1] - XS[0]) / 8.0
dy = (YS[-1] - YS[0]) / 9.0
R = 0.40 * min(dx, dy)

yy, xx = np.mgrid[-int(R):int(R)+1, -int(R):int(R)+1]
disc = (xx*xx + yy*yy) <= R*R
feat = []
for fi in range(9):
    for ri in range(10):
        cx, cy = XS[fi], YS[ri]
        # local refine: search +-6 px for brightest disc center
        best = (-1, cx, cy)
        for oy in range(-6, 7, 2):
            for ox in range(-6, 7, 2):
                px, py = int(cx+ox), int(cy+oy)
                patch = gray[py-int(R):py+int(R)+1, px-int(R):px+int(R)+1]
                if patch.shape != disc.shape: continue
                v = patch[disc].mean()
                if v > best[0]: best = (v, px, py)
        v, px, py = best
        patch = a[py-int(R):py+int(R)+1, px-int(R):px+int(R)+1]
        if patch.shape[:2] != disc.shape: continue
        lum = patch.mean(axis=2)[disc]
        bright = (lum > 175).mean()
        feat.append((fi, ri, px, py, float(lum.mean()), float(bright), float(v)))
        print(f"file{fi+1} rank{ri+1}  center=({px},{py})  meanLum={lum.mean():6.1f} bright%={bright:.2f}")
