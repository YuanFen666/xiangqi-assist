import sys, json
import numpy as np
from PIL import Image

SRC = r"C:\Users\11977\.dsh\attachments\v1\objects\d5\d5ec4fcb3d78752d5db95fc2c5fedbaee61b54d3a165bf140782bc8e03868da8"
img = Image.open(SRC).convert("RGB")
W, H = img.size
print("size", W, H)
a = np.asarray(img).astype(np.float32)
gray = a.mean(axis=2)

def boxblur(im, r):
    p = np.pad(im, ((r+1, r), (r+1, r)), mode='edge')
    c = np.cumsum(np.cumsum(p, axis=0), axis=1)
    k = 2*r+1
    # integral image over padded
    def S(y, x):
        return c[y, x]
    out = np.zeros_like(im)
    ys = np.arange(im.shape[0]); xs = np.arange(im.shape[1])
    # vectorized
    c0 = c[np.ix_(ys, xs)]
    c1 = c[np.ix_(ys + k, xs)]
    c2 = c[np.ix_(ys, xs + k)]
    c3 = c[np.ix_(ys + k, xs + k)]
    return (c3 - c2 - c1 + c0) / (k * k)

blur = boxblur(gray, 18)
hp = gray - blur

# rough board region (original coords)
x0, x1 = 80, 1070
y0, y1 = 730, 1835

sub = hp[y0:y1, x0:x1]
colprof = np.clip(sub, 0, None).sum(axis=0)
rowprof = np.clip(sub, 0, None).sum(axis=1)

def peaks(prof, min_gap, thresh_ratio=0.35):
    t = prof.max() * thresh_ratio
    idx = []
    i = 0
    n = len(prof)
    while i < n:
        if prof[i] >= t:
            j = i
            while j + 1 < n and prof[j+1] >= t:
                j += 1
            seg = prof[i:j+1]
            k = i + int(np.argmax(seg))
            idx.append(k)
            i = j + 1
        else:
            i += 1
    # merge close
    merged = []
    for k in idx:
        if merged and k - merged[-1] < min_gap:
            if prof[k] > prof[merged[-1]]:
                merged[-1] = k
        else:
            merged.append(k)
    return merged

cols = peaks(colprof, 60)
rows = peaks(rowprof, 60)
print("cols(x):", [c + x0 for c in cols])
print("rows(y):", [r + y0 for r in rows])
print("n cols", len(cols), "n rows", len(rows))
