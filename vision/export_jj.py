"""从一张已知局面的截图里导出模板，网格坐标由 Kotlin 识别器给出（不写死棋盘区域）。

用法:
  python export_jj.py <截图> <FEN> <输出.bin>
流程:
  1. 调 java xq.pc.VisionMainKt 拿 "网格 x0=.. dx=.. y0=.. dy=.." 这一行
  2. 每个交叉点 ±8px 内找最亮圆心（和 Python 老版本同法）
  3. 按 FEN 标注裁 48x48，z 归一化灰度，写 XQT1 二进制
"""
import re
import struct
import subprocess
import sys

import numpy as np
from PIL import Image

TPL = 48
ROOT = r"E:\system\Desktop\xiangqi-assist"
JAVA = "java"
CP = ";".join([
    ROOT + r"\pc\build\libs\pc.jar",
    ROOT + r"\engine\build\libs\engine.jar",
    ROOT + r"\.gradlehome\caches\modules-2\files-2.1\org.jetbrains.kotlin\kotlin-stdlib\2.0.21\618b539767b4899b4660a83006e052b63f1db551\kotlin-stdlib-2.0.21.jar",
])


def grid_from_kotlin(img, tpl_bin):
    out = subprocess.run(
        [JAVA, "-Dstdout.encoding=UTF-8", "-cp", CP, "xq.pc.VisionMainKt", img, tpl_bin],
        capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=180)
    m = re.search(r"网格 x0=(-?[\d.]+) dx=(-?[\d.]+)\s+y0=(-?[\d.]+) dy=(-?[\d.]+)", out.stdout)
    if not m:
        raise SystemExit("拿不到网格：" + (out.stdout or out.stderr)[:400])
    return tuple(float(x) for x in m.groups())


def fen_cells(fen):
    out = {}
    for ri, row in enumerate(fen.split()[0].split("/")):
        f = 0
        for ch in row:
            if ch.isdigit():
                f += int(ch)
            else:
                out[(f, ri)] = ch
                f += 1
    return out


def main():
    img_path, fen, out_bin = sys.argv[1], sys.argv[2], sys.argv[3]
    x0, dx, y0, dy = grid_from_kotlin(img_path, ROOT + r"\vision\tpl_ab.bin")
    print(f"网格 x0={x0} dx={dx} y0={y0} dy={dy}")

    a = np.asarray(Image.open(img_path).convert("RGB")).astype(np.float32)
    gray = a[:, :, 0] * 0.299 + a[:, :, 1] * 0.587 + a[:, :, 2] * 0.114
    h, w = gray.shape
    R = 0.40 * min(dx, dy)
    labels = fen_cells(fen)

    entries = []
    for (fi, ri), ch in sorted(labels.items(), key=lambda kv: (kv[0][1], kv[0][0])):
        cx, cy = x0 + fi * dx, y0 + ri * dy
        # 圆心搜索必须和 Kotlin 端一致：圆盘均值（不是方框均值），先 ±6 步长 2 再 ±3 步长 1
        def disc_mean(px, py):
            x1, x2 = px - r, px + r
            y1, y2 = py - r, py + r
            if x1 < 0 or y1 < 0 or x2 >= w or y2 >= h:
                return -1.0
            sub = gray[y1:y2, x1:x2]
            yy, xx = np.mgrid[0:sub.shape[0], 0:sub.shape[1]]
            cyy, cxx = yy - r, xx - r
            m = (cxx * cxx + cyy * cyy) <= R * R
            return float(sub[m].mean()) if m.any() else -1.0

        r = int(R)
        bx, by, bv = int(cx), int(cy), -1.0
        for oy in range(-6, 7, 2):
            for ox in range(-6, 7, 2):
                v = disc_mean(int(cx) + ox, int(cy) + oy)
                if v > bv:
                    bv, bx, by = v, int(cx) + ox, int(cy) + oy
        fx, fy, fv = bx, by, -1.0
        for oy in range(-3, 4):
            for ox in range(-3, 4):
                v = disc_mean(bx + ox, by + oy)
                if v > fv:
                    fv, fx, fy = v, bx + ox, by + oy
        px, py = fx, fy
        r = int(R)
        crop = Image.fromarray(a[py - r:py + r, px - r:px + r].astype(np.uint8))
        crop = crop.resize((TPL, TPL), Image.LANCZOS)
        arr = np.asarray(crop).astype(np.float32)
        gg = arr[:, :, 0] * 0.299 + arr[:, :, 1] * 0.587 + arr[:, :, 2] * 0.114
        rb = arr[:, :, 0] - arr[:, :, 2]

        def zn(x):
            m, s = x.mean(), x.std()
            return ((x - m) / (s if s > 1e-3 else 1.0)).astype(np.float32)

        entries.append((ord(ch), np.concatenate([zn(gg).ravel(), zn(rb).ravel()])))
        print(f"  ({fi},{ri}) {ch} @ {px},{py}")

    with open(out_bin, "wb") as f:
        f.write(b"XQT1")
        f.write(struct.pack("<i", len(entries)))
        for code, vec in entries:
            f.write(struct.pack("<i", code))
            f.write(vec.tobytes())
    print(f"{len(entries)} 个模板 -> {out_bin}")


if __name__ == "__main__":
    main()
