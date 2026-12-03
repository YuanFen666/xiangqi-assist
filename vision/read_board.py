"""读盘：检测棋盘网格 + 定位棋子 + 输出裁剪拼图，供人/模板识别。

用法:
  python read_board.py <图片路径> [输出前缀]
输出:
  <前缀>_montage.png   每颗子的裁剪图（带索引与坐标标注）
  stdout               网格坐标 + 每颗子的中心、颜色、亮度
"""
import sys
import numpy as np
from PIL import Image, ImageDraw, ImageFont


def boxblur(im, r):
    p = np.pad(im, ((r + 1, r), (r + 1, r)), mode='edge')
    c = np.cumsum(np.cumsum(p, 0), 1)
    k = 2 * r + 1
    ys = np.arange(im.shape[0]); xs = np.arange(im.shape[1])
    return (c[np.ix_(ys + k, xs + k)] - c[np.ix_(ys, xs + k)]
            - c[np.ix_(ys + k, xs)] + c[np.ix_(ys, xs)]) / (k * k)


def peaks(prof, min_gap, tr=0.35):
    t = prof.max() * tr
    idx = []
    i = 0
    n = len(prof)
    while i < n:
        if prof[i] >= t:
            j = i
            while j + 1 < n and prof[j + 1] >= t:
                j += 1
            idx.append(i + int(np.argmax(prof[i:j + 1])))
            i = j + 1
        else:
            i += 1
    m = []
    for k in idx:
        if m and k - m[-1] < min_gap:
            if prof[k] > prof[m[-1]]:
                m[-1] = k
        else:
            m.append(k)
    return m


def find_grid(gray):
    hp = gray - boxblur(gray, 18)
    x0, x1, y0, y1 = 80, 1070, 730, 1835
    sub = np.clip(hp[y0:y1, x0:x1], 0, None)
    cols = [c + x0 for c in peaks(sub.sum(axis=0), 60)]
    rows = [r + y0 for r in peaks(sub.sum(axis=1), 60)]
    if len(cols) != 9 or len(rows) != 10:
        raise SystemExit(f"网格检测失败：cols={len(cols)} rows={len(rows)}")
    return cols, rows


def main():
    src = sys.argv[1]
    prefix = sys.argv[2] if len(sys.argv) > 2 else r"E:\system\Desktop\xiangqi-assist\vision\board"
    img = Image.open(src).convert("RGB")
    a = np.asarray(img).astype(np.float32)
    gray = a.mean(axis=2)
    XS, YS = find_grid(gray)
    dx = (XS[-1] - XS[0]) / 8.0
    dy = (YS[-1] - YS[0]) / 9.0
    R = 0.40 * min(dx, dy)

    yy, xx = np.mgrid[-int(R):int(R) + 1, -int(R):int(R) + 1]
    disc = (xx * xx + yy * yy) <= R * R

    found = []
    for fi in range(9):
        for ri in range(10):
            cx, cy = XS[fi], YS[ri]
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
            patch = a[py - int(R):py + int(R) + 1, px - int(R):px + int(R) + 1]
            if patch.shape[:2] != disc.shape:
                continue
            lum = patch.mean(axis=2)[disc]
            bright = float((lum > 175).mean())
            if bright < 0.30:
                continue
            # 字形像素（盘内偏暗或偏红的像素）判断红/黑
            ring = patch[disc]
            dark = ring[(ring.mean(axis=1) < 140) | ((ring[:, 0] - ring[:, 2]) > 45)]
            if len(dark) < 40:
                continue
            redness = float((dark[:, 0] - dark[:, 2]).mean())
            color = "红" if redness > 28 else "黑"
            found.append((fi, ri, px, py, bright, color))

    print(f"网格 cols={XS}")
    print(f"网格 rows={YS}")
    print(f"棋子 {len(found)} 颗：")
    for i, (fi, ri, px, py, bright, color) in enumerate(found):
        print(f"  #{i:02d} 第{fi+1}列 第{ri+1}行 ({px},{py}) {color} bright={bright:.2f}")

    # 拼图
    cell = 132
    cols_n = min(5, max(1, len(found)))
    rows_n = (len(found) + cols_n - 1) // cols_n
    m = Image.new("RGB", (cols_n * cell, rows_n * (cell + 22)), (24, 24, 24))
    d = ImageDraw.Draw(m)
    try:
        font = ImageFont.truetype("msyh.ttc", 16)
    except Exception:
        font = ImageFont.load_default()
    half = int(R)
    for i, (fi, ri, px, py, bright, color) in enumerate(found):
        crop = img.crop((px - half, py - half, px + half, py + half)).resize((cell, cell))
        gx = (i % cols_n) * cell
        gy = (i // cols_n) * (cell + 22)
        m.paste(crop, (gx, gy))
        d.text((gx + 4, gy + cell + 3), f"#{i:02d} {fi+1}c{ri+1}r {color}", fill=(240, 240, 240), font=font)
    m.save(prefix + "_montage.png")
    print("拼图:", prefix + "_montage.png")
    # 机读结果
    import json
    with open(prefix + "_pieces.json", "w", encoding="utf-8") as f:
        json.dump([[fi, ri, px, py, color] for (fi, ri, px, py, b, color) in found], f, ensure_ascii=False)
    print("结果:", prefix + "_pieces.json")


if __name__ == "__main__":
    main()
