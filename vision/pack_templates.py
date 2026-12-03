"""把模板 PNG 目录打包成二进制，供 Kotlin 端直接读取（避免依赖 javax.imageio）。

格式:
  int32 magic 'XQT1' | int32 count |
  count 次: int32 棋子码位(UTF-16) | 2*48*48 个 float32 LE（灰度 + 红度） (z 归一化灰度)
"""
import os
import struct
import sys

import numpy as np
from PIL import Image

TPL = 48


def load(path):
    img = Image.open(path).convert("RGB").resize((TPL, TPL), Image.LANCZOS)
    a = np.asarray(img).astype(np.float32)
    g = a[:, :, 0] * 0.299 + a[:, :, 1] * 0.587 + a[:, :, 2] * 0.114
    r = a[:, :, 0] - a[:, :, 2]
    def zn(x):
        m, sd = x.mean(), x.std()
        if sd < 1e-3:
            sd = 1.0
        return ((x - m) / sd).astype(np.float32)
    return np.concatenate([zn(g).ravel(), zn(r).ravel()])


def main():
    src = sys.argv[1]
    out = sys.argv[2]
    files = sorted(f for f in os.listdir(src) if f.endswith(".png"))
    with open(out, "wb") as f:
        f.write(b"XQT1")
        f.write(struct.pack("<i", len(files)))
        for name in files:
            piece = name.split("__")[0]
            code = ord(piece) if len(piece) == 1 else ord(piece[0])
            vec = load(os.path.join(src, name))
            f.write(struct.pack("<i", code))
            f.write(vec.astype("<f4").tobytes())
    print(f"{len(files)} 个模板 -> {out} ({os.path.getsize(out)} 字节)")


if __name__ == "__main__":
    main()
