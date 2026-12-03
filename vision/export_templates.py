"""导出棋子模板：从一张已标注的棋盘截图里按 FEN 裁出每颗子，存成 56x56 PNG。

用法:
  python export_templates.py <图片> <FEN> [输出目录]
输出:
  <输出目录>/<FEN字符>__<序号>.png   例如 K__0.png / r__1.png
"""
import json
import os
import sys

import numpy as np
from PIL import Image

from read_board import find_grid

TPL = 56


def fen_cells(fen: str) -> dict:
    """FEN -> {(file, rank): 字符}，file 0..8 从左到右，rank 0..9 从黑方底线数起"""
    board = fen.split()[0]
    rows = board.split("/")
    out = {}
    for ri, row in enumerate(rows):          # ri=0 是 black 底线
        f = 0
        for ch in row:
            if ch.isdigit():
                f += int(ch)
            else:
                out[(f, ri)] = ch
                f += 1
    return out


def centers(png, xs, ys):
    a = np.asarray(Image.open(png).convert("RGB")).astype(np.float32)
    gray = a.mean(axis=2)
    dx = (xs[-1] - xs[0]) / 8.0
    dy = (ys[-1] - ys[0]) / 9.0
    R = 0.40 * min(dx, dy)
    yy, xx = np.mgrid[-int(R):int(R) + 1, -int(R):int(R) + 1]
    disc = (xx * xx + yy * yy) <= R * R
    res = {}
    for fi in range(9):
        for ri in range(10):
            cx, cy = xs[fi], ys[ri]
            best = (-1, cx, cy)
            for oy in range(-6, 7, 2):
                for ox in range(-6, 7, 2):
                    px, py = int(cx + ox), int(cy + oy)
                    patch = gray[py - int(R):py + int(R) + 1, px - int(R):px + int(R) + 1]
                    if patch.shape != disc.shape:
                        continue
                    v = patch[disc].mean()
                    if v > best[0]:
                        best = (v, px, py)
            v, px, py = best
            patch = gray[py - int(R):py + int(R) + 1, px - int(R):px + int(R) + 1]
            if patch.shape != disc.shape:
                continue
            bright = float((patch[disc] > 175).mean())
            if bright >= 0.30:
                res[(fi, ri)] = (px, py, v, bright)
    return res, R


def main():
    png = sys.argv[1]
    fen = sys.argv[2]
    out_dir = sys.argv[3] if len(sys.argv) > 3 else os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "tpl")
    os.makedirs(out_dir, exist_ok=True)

    a = np.asarray(Image.open(png).convert("RGB")).astype(np.float32)
    xs, ys = find_grid(a.mean(axis=2))
    got, R = centers(png, xs, ys)
    labels = fen_cells(fen)
    img = Image.open(png).convert("RGB")

    manifest, n = [], 0
    for (fi, ri), (px, py, v, bright) in sorted(got.items()):
        ch = labels.get((fi, ri))
        if ch is None or ch.isdigit():
            print(f"警告：({fi},{ri}) 有子但 FEN 里没有，跳过")
            continue
        half = int(R)
        crop = img.crop((px - half, py - half, px + half, py + half)).resize((TPL, TPL), Image.LANCZOS)
        name = f"{ch}__{n}.png"
        crop.save(os.path.join(out_dir, name))
        manifest.append({"file": name, "piece": ch, "file_idx": fi, "rank_idx": ri})
        n += 1

    with open(os.path.join(out_dir, "manifest.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=1)
    print(f"导出 {n} 张模板到 {out_dir}")


if __name__ == "__main__":
    main()
