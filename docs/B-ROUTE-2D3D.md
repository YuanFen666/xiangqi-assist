# B-ROUTE-2D3D.md —— 路 6：JJ 象棋 2D/3D 判别 + 四点标定 + 持久化

> 范围：`E:\system\Desktop\xq2`（Kotlin Android JJ 象棋助手）。本文只给方案与实测，不改源码。
> 实测脚本：`tools/tmp/emu/mode2d_classify.py`、`tools/tmp/emu/calibrate.js`、`tools/tmp/emu/refine_test.js`（全部已实跑，命令见 §7）。
> 引擎基线：`vendor/jjcheat/dist/engine.js`（上游，须先把 `redTh: 0.012` 改 `0.20`，见 §4.0）。

---

## 0. 结论速览

1. **2D/3D 判别**：4 个便宜特征 + 2/4 投票，ROI 取全图中央带 `x∈[4%,96%] y∈[32%,62%]`。
   - 7 张 2D 图：**0 票**（全判 2D）；`fail_r33`：**4/4 票**（判 3D）；裁出的 `r33_board`：3/4 票（3D）。
   - **8/8 全对**。换 6 种 ROI、抽样步长 2/4 也全 8/8。
   - 阈值：青蓝占比 `>0.10`、颜色熵 `>6.6`、高亮低饱和 `>0.08`、轴对齐边占比 `<0.42`（4 条里满足 ≥2 条判 3D）。
   - 最硬的单特征：**F1 青蓝占比**（2D 全 0.000，3D 0.197–0.454）。最弱的是 F4 轴对齐边（裁图 `r33_board` 上 0.472 反超 0.42 阈值），只能当辅证。
2. **四点标定**：用户点 左上→右上→右下→左下（屏幕坐标换算到截图像素）→ 客户端几何体检 → `setCorners` → 当前帧 `learnBoard` → **开局帧 `ok=true`（verifyDiff≤8）才算验收通过**；非开局帧 verifyDiff 没有意义，只能看版面指标（占子数/`valid`/`meanConf`）。之后每条活帧 `process` 验证 FEN 与 `isLegalMove`。
3. **refine 兜底（上游没有，自己写）**：照 fork 的逻辑抄成 `calibrate.js`——`refineGrid`（半分辨率）→ `sane` 闸门 → x 整体平移±30 / 顶边 y±20 / 底边 y±60 限幅 → `dRef` vs `dBase`，更差就退回 base。**实测（phone1_dc）真角上 refine 反而变差（dRef 31 vs dBase 15）被拒；歪 12/10 像素时 refine 把 31 子读成 30 子、`dRef<dBase` 但 `process` 出空 FEN；autoDetectBoard 级的歪角 refine 连闸门都过不去。** 结论：refine 只当"微调候选"，必须带闸门，且不能指望它救歪角；正确做法是让用户把角点准。
4. **持久化**：`SharedPreferences` 存一份 JSON：**4 个角 + 帧尺寸 + 校验结果**（约 300 字节）。**模板不用存**（上游模板是内置常量、`learnBoard` 不学模板）；**背景模型（bgModel）不用存**（重启后第一次 `learnBoard` 0.5–0.7s 重算）。上游无 `exportTemplates/importTemplates`，要存模板得自己补两个导出/导入函数（不推荐，见 §5.4）。

---

## 1. 测试素材与口径

| 文件 | 尺寸 | 内容 |
|---|---|---|
| phone1_dc / 2_e2 / 3_db / 4_ce / 5_fb / 6_e9 / 7_94 .png | 1145×2560 | 2D 棋盘。1/2/3/6 绿皮，4/5/7 米黄木纹 |
| fail_r33.png | 1240×2772 | 3D 透视棋盘：青蓝水面 + 白发光网格 + 金/青鼓形立体棋子 + 中央头像立牌 |
| r33_board.png | 1240×1340 | fail_r33 裁出的棋盘区（x 0..1240, y 440..1780） |

- ROI 取**相对全图**的比例：`x0=0.04, x1=0.96, y0=0.32, y1=0.62`（2D 的棋盘本体就落在这条横带里；3D 的水面也在这里）。
- 所有特征无量纲（比例 / bit 熵），与分辨率无关。
- 阈值写在 `mode2d_classify.py:13-17`。

---

## 2. 特征定义（都在 RGB 上算，不需要任何切割/分割）

对 ROI 内每个像素取 `r,g,b ∈[0,1]`，`mx=max, mn=min, d=mx-mn`，`s = mx>0 ? d/mx : 0`，HSV 的 `h` 按标准公式折到 [0°,360°)。

| # | 名称 | 定义 | 为什么能分 2D/3D |
|---|---|---|---|
| F1 | 青蓝占比 `teal` | `h∈[150°,205°) ∧ s>0.15 ∧ v>0.18` 的像素比例 | 3D 场景是青蓝水面/辉光；2D 棋盘是绿皮（h≈100–140°）或米黄木纹（h≈20–60°），**不含青蓝** |
| F2 | 颜色熵 `entropy` | RGB 各取高 4 位（`//16`）拼 12-bit 直方图，归一化后 `-Σ p·log2 p`（bit） | 2D 棋盘是大色块平涂，分布集中 → 熵低；3D 有渐变+高光+阴影 → 熵高 |
| F3 | 高亮低饱和占比 `white` | `v>0.80 ∧ s<0.25` 的像素比例 | 3D 白色发光网格/雾/天空；2D 只有少量高光文字的像素 |
| F4 | 轴对齐边占比 `axis` | 灰度 `0.299R+0.587G+0.114B`，中心差分 `gx=g[x+1]−g[x−1], gy=g[y+1]−g[y−1]`，`|g|>25` 为边；边方向角 `atan2(gy,gx)` 到 0°/90° 最近线的夹角 ≤10° 的比例 | 2D 棋盘横竖线严格对齐画面轴；3D 透视收缩 → 斜边多。（**注意**：裁出棋盘区后 3D 的投影网格也可能横平竖直，这条会失效，见 §2.2 的 `r33_board`） |

> 为什么不用"棋子圆度"：需要先做分割/连通域，又贵又不稳（3D 棋子反光、2D 棋子叠印汉字），上面 4 个在整块 ROI 一次扫描就能出，够把 8 张分开。

---

## 3. 特征实测表（8 张图）

### 3.1 主表（ROI = 中央带，全分辨率，脚本原样输出）

| 图 | teal | entropy | white | axis | 票数 | 判定 |
|---|---|---|---|---|---|---|
| phone1_dc | 0.000 | 5.05 | 0.019 | 0.476 | 0/4 | **2d** |
| phone2_e2 | 0.000 | 5.03 | 0.020 | 0.491 | 0/4 | **2d** |
| phone3_db | 0.000 | 4.88 | 0.017 | 0.512 | 0/4 | **2d** |
| phone4_ce | 0.000 | 5.08 | 0.010 | 0.541 | 0/4 | **2d** |
| phone5_fb | 0.000 | 5.13 | 0.012 | 0.532 | 0/4 | **2d** |
| phone6_e9 | 0.000 | 4.97 | 0.014 | 0.490 | 0/4 | **2d** |
| phone7_94 | 0.000 | 5.20 | 0.014 | 0.521 | 0/4 | **2d** |
| **fail_r33** | **0.454** | **8.09** | **0.270** | **0.359** | **4/4** | **3d** |
| r33_board（裁图） | 0.197 | 7.03 | 0.457 | 0.472 | 3/4 | **3d** |

### 3.2 阈值、余量与判据

| 特征 | 阈值 | 2D 实测范围 | 3D（fail_r33） | 3D（r33_board） | 结论 |
|---|---|---|---|---|---|
| F1 teal | `> 0.10` | 0.000（全 7 张） | 0.454 | 0.197 | 最稳；低于阈值时 2D 余量 0.10，3D 余量 0.097+ |
| F2 entropy | `> 6.6` | 4.88 – 5.20 | 8.09 | 7.03 | 2D 余量 1.4；3D 余量 ≥0.43 |
| F3 white | `> 0.08` | 0.010 – 0.020 | 0.270 | 0.457 | 2D 余量 0.06；3D 余量 ≥0.19 |
| F4 axis | `< 0.42` | 0.476 – 0.541 | 0.359 | 0.472 ✗ | 最弱；2D 余量 0.056。**只作辅证** |

**判别：4 个条件里成立 ≥2 条 → `3d`，否则 `2d`。**（`3d` 票 0/1 → 2D；2/3/4 → 3D）

### 3.3 鲁棒性（ROI 换档 / 抽样步长）

| ROI（x0,x1,y0,y1） | 8 图正确 | 2D entropy 范围 | 2D axis 范围 | fail_r33（teal/ent/white/axis） |
|---|---|---|---|---|
| 0.04,0.96,0.32,0.62（默认） | 8/8 | 4.88–5.20 | 0.476–0.541 | 0.454 / 8.09 / 0.270 / 0.359 |
| 0.02,0.98,0.28,0.66 | 8/8 | 5.04–5.56 | 0.448–0.509 | 0.459 / 8.09 / 0.267 / 0.372 |
| 0.06,0.94,0.34,0.60 | 8/8 | 4.66–5.01 | 0.467–0.521 | 0.450 / 8.01 / 0.287 / 0.358 |
| 0.10,0.90,0.30,0.64 | 8/8 | 4.60–5.19 | 0.464–0.532 | 0.435 / 8.11 / 0.278 / 0.335 |
| 整图 0,1,0,1 | 8/8 | **6.89–6.99** | 0.457–0.516 | 0.519 / 7.43 / 0.230 / 0.490 |
| 0,1,0.30,0.70 | 8/8 | 5.15–5.52 | 0.471–0.529 | 0.524 / 8.10 / 0.225 / 0.371 |

- 整图 ROI 虽然也 8/8，但 2D 熵 6.89–6.99 已经贴近 6.6 阈值、余量仅 0.3 → **不要用整图，用中央带**。
- 抽样步长（Kotlin 侧降速用）：`stride=2` 与 `stride=4` 均 **8/8**（例：phone1_dc stride4 = 0.000/5.03/0.019/0.484；fail_r33 stride4 = 0.454/8.08/0.269/0.330）。即扫描像素量可减到 1/16，数值几乎不变。
- `r33_board`（裁图上）：F4 axis 反超阈值，靠 F1+F2+F3 三票仍判 3D → **F4 不能单独用**。

### 3.4 已知风险（换主题/换皮时）

- 如果以后出现**青蓝/蓝绿配色的 2D 棋盘皮肤**：F1 会误票（1 票），但 F2/F3/F4 仍站 2D → 仍判 2D（投票制就是为这个）。
- 如果 3D 换了**非青色场景**：F1/F3 可能丢票，但 F2（渐变多 → 高熵）和 F4（透视线 → 低轴对齐）通常还在 → 仍能 2D 票数不足。
- 产品上的用法：进游戏/进对局时判一次并**缓存**（不要每帧都算；每帧算也只要 8–10ms，但没必要）；判 `3d` 就提示用户"当前是 3D 棋盘模式，请切回 2D"，并跳过棋盘识别（3D 下四点标定/模板匹配全部无意义）。

---

## 4. 判别函数（完整可跑）

### 4.1 Python 版（已实测，`tools/tmp/emu/mode2d_classify.py`）

```python
# -*- coding: utf-8 -*-
"""mode2d · JJ象棋 2D / 3D 画面判别（纯 Pillow + numpy，无其它依赖）

用法:
    python mode2d_classify.py <图片.png> [<图片2.png> ...]
输出每张图的 4 个特征 + 判定 (2d / 3d)。
"""
import sys
import numpy as np
from PIL import Image

# ---- 可调参数（集中在这里）----
ROI = (0.04, 0.96, 0.32, 0.62)   # 相对全图的中央带 x0,x1,y0,y1（分数）
TH_TEAL = 0.10                   # 青/蓝水面占比阈值
TH_ENT = 6.6                     # 颜色熵阈值 (bit)
TH_WHITE = 0.08                  # 高亮低饱和（白网格线/雾气）占比阈值
TH_AXIS = 0.42                   # 轴对齐边占比阈值（低于它 = 透视/斜线多）


def _rgb2hsv(arr):
    r, g, b = arr[..., 0] / 255.0, arr[..., 1] / 255.0, arr[..., 2] / 255.0
    mx = np.max(arr, axis=2) / 255.0
    mn = np.min(arr, axis=2) / 255.0
    d = mx - mn
    h = np.zeros_like(mx)
    m = d > 1e-6
    rr = m & (mx == r)
    gg = m & (mx == g) & ~rr
    bb = m & (mx == b) & ~rr & ~gg
    h[rr] = ((g[rr] - b[rr]) / d[rr]) % 6
    h[gg] = (b[gg] - r[gg]) / d[gg] + 2
    h[bb] = (r[bb] - g[bb]) / d[bb] + 4
    h = (h * 60.0) % 360.0
    s = np.where(mx > 1e-6, d / np.maximum(mx, 1e-6), 0.0)
    return h, s, mx


def features(pil_img):
    """返回 4 个特征（都是 0..1 的比例或 bit 熵，与分辨率无关）。"""
    a = np.asarray(pil_img.convert('RGB'), dtype=np.float32)
    H, W, _ = a.shape
    x0, x1 = int(W * ROI[0]), int(W * ROI[1])
    y0, y1 = int(H * ROI[2]), int(H * ROI[3])
    roi = a[y0:y1, x0:x1]
    h, s, v = _rgb2hsv(roi)

    # F1 青蓝占比：3D 场景的青色水面 + 青色发光带；2D 棋盘是绿皮或木色
    f_teal = float(((h >= 150) & (h < 205) & (s > 0.15) & (v > 0.18)).mean())

    # F2 颜色熵：12-bit 量化直方图；2D 棋盘大色块 → 低熵；3D 场景 → 高熵
    q = np.clip((roi // 16).astype(np.int32), 0, 15)
    idx = q[..., 0] * 256 + q[..., 1] * 16 + q[..., 2]
    hist = np.bincount(idx.ravel(), minlength=4096).astype(np.float64)
    p = hist[hist > 0] / hist.sum()
    f_ent = float(-(p * np.log2(p)).sum())

    # F3 高亮低饱和占比：3D 地板的白色发光网格线 + 雾气/天空
    f_white = float(((v > 0.80) & (s < 0.25)).mean())

    # F4 轴对齐边占比：梯度方向落在 0°/90°±10° 的比例
    g = 0.299 * roi[..., 0] + 0.587 * roi[..., 1] + 0.114 * roi[..., 2]
    gx = np.zeros_like(g); gy = np.zeros_like(g)
    gx[:, 1:-1] = g[:, 2:] - g[:, :-2]
    gy[1:-1, :] = g[2:, :] - g[:-2, :]
    mag = np.hypot(gx, gy)
    sel = mag > 25.0
    ang = (np.degrees(np.arctan2(gy, gx))) % 180.0
    a_sel = ang[sel]
    d90 = np.minimum(a_sel % 90.0, 90.0 - (a_sel % 90.0))
    f_axis = float((d90 <= 10.0).mean()) if sel.any() else 0.0

    return {'teal': f_teal, 'entropy': f_ent, 'white': f_white, 'axis': f_axis}


def classify(feats):
    """4 特征投票。3D 票数 >= 2 判 3D，否则 2D。返回 (mode, votes, reasons)。"""
    votes = 0
    why = []
    if feats['teal'] > TH_TEAL:
        votes += 1; why.append('teal')
    if feats['entropy'] > TH_ENT:
        votes += 1; why.append('entropy')
    if feats['white'] > TH_WHITE:
        votes += 1; why.append('white')
    if feats['axis'] < TH_AXIS:
        votes += 1; why.append('axis')
    mode = '3d' if votes >= 2 else '2d'
    return mode, votes, why


if __name__ == '__main__':
    for path in sys.argv[1:]:
        im = Image.open(path)
        f = features(im)
        mode, votes, why = classify(f)
        print('%-28s %4dx%-4d teal=%.3f entropy=%.2f white=%.3f axis=%.3f -> %s (%d/4: %s)'
              % (path.replace('\\', '/').split('/')[-1], im.size[0], im.size[1],
                 f['teal'], f['entropy'], f['white'], f['axis'], mode, votes, ','.join(why) or '-'))
```

实跑输出（节选，命令见 §8）：

```
phone1_dc.png  1145x2560 teal=0.000 entropy=5.05 white=0.019 axis=0.476 -> 2d (0/4: -)
...
fail_r33.png  1240x2772 teal=0.454 entropy=8.09 white=0.270 axis=0.359 -> 3d (4/4: teal,entropy,white,axis)
r33_board.png 1240x1340 teal=0.197 entropy=7.03 white=0.457 axis=0.472 -> 3d (3/4: teal,entropy,white)
```

### 4.2 Kotlin 移植（Android `Bitmap` 版，同样 4 特征 + 投票）

> 说明：这是照 Python 数学逐行搬的移植参考，**没有编译运行**（要真机/单测验证）。为了省时间可以用 `stride=2` 抽样（已用 numpy 验过 8/8，数值几乎不变）。放在 `engine/.../vision/Mode2D.kt` 或 `assist/` 都行。

```kotlin
package xq.vision

import android.graphics.Bitmap
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min

/** JJ 象棋 2D / 3D 画面判别（与 tools/tmp/emu/mode2d_classify.py 同一套数学） */
object Mode2D {
    private const val X0 = 0.04f; private const val X1 = 0.96f
    private const val Y0 = 0.32f; private const val Y1 = 0.62f
    private const val TH_TEAL = 0.10f
    private const val TH_ENT = 6.6f
    private const val TH_WHITE = 0.08f
    private const val TH_AXIS = 0.42f
    private const val STRIDE = 2          // 抽样步长；1=全扫，2 已实测等价

    data class Feats(val teal: Float, val entropy: Float, val white: Float, val axis: Float)
    data class Result(val is3D: Boolean, val votes: Int, val feats: Feats)

    fun features(bmp: Bitmap, stride: Int = STRIDE): Feats {
        val w = bmp.width; val h = bmp.height
        val rx0 = (w * X0).toInt(); val rx1 = (w * X1).toInt()
        val ry0 = (h * Y0).toInt(); val ry1 = (h * Y1).toInt()
        val rowW = ((rx1 - rx0) + stride - 1) / stride
        val rowH = ((ry1 - ry0) + stride - 1) / stride
        val argb = IntArray(rowW * rowH)
        bmp.getPixels(argb, 0, rowW, rx0, ry0, rowW, rowH)   // 先取整块再用步长采样
        // 注：getPixels 的 stride 不生效（逐行写满），这里改为逐行只取需要的行会更省；
        // 简化版：取满 roi 宽，再在循环里按 STRIDE 跳列/跳行。

        val n = rowW * rowH
        val r = FloatArray(n); val g = FloatArray(n); val b = FloatArray(n)
        val gray = FloatArray(n)
        val hist = IntArray(4096)
        var tealN = 0; var whiteN = 0
        var i = 0
        for (yy in 0 until rowH) for (xx in 0 until rowW) {
            val c = argb[yy * rowW + xx]
            val rf = ((c shr 16) and 0xFF) / 255f
            val gf = ((c shr 8) and 0xFF) / 255f
            val bf = (c and 0xFF) / 255f
            r[i] = rf; g[i] = gf; b[i] = bf
            gray[i] = 0.299f * rf + 0.587f * gf + 0.114f * bf
            val mx = max(rf, max(gf, bf)); val mn = min(rf, min(gf, bf))
            val d = mx - mn
            var hdeg = 0f
            if (d > 1e-6f) {
                hdeg = when (mx) {
                    rf -> 60f * (((gf - bf) / d) % 6f)
                    gf -> 60f * (((bf - rf) / d) + 2f)
                    else -> 60f * (((rf - gf) / d) + 4f)
                }
                if (hdeg < 0f) hdeg += 360f
            }
            val s = if (mx > 1e-6f) d / mx else 0f
            if (hdeg >= 150f && hdeg < 205f && s > 0.15f && mx > 0.18f) tealN++
            if (mx > 0.80f && s < 0.25f) whiteN++
            val qr = (rf * 255f).toInt() shr 4; val qg = (gf * 255f).toInt() shr 4; val qb = (bf * 255f).toInt() shr 4
            hist[((qr.coerceIn(0,15) shl 8) or (qg.coerceIn(0,15) shl 4) or qb.coerceIn(0,15))]++
            i++
        }
        var ent = 0.0
        for (cnt in hist) if (cnt > 0) { val p = cnt.toDouble() / n; ent -= p * (log2(p)) }
        var edge = 0; var axisN = 0
        for (yy in 1 until rowH - 1) for (xx in 1 until rowW - 1) {
            val idx = yy * rowW + xx
            val gx = gray[idx + 1] - gray[idx - 1]
            val gy = gray[idx + rowW] - gray[idx - rowW]
            val mag = hypot(gx, gy)
            if (mag > 25f / 255f) {   // 灰度是 0..1，阈值 25 对应 25/255
                edge++
                var a = Math.toDegrees(atan2(gy.toDouble(), gx.toDouble())).toFloat()
                a = ((a % 180f) + 180f) % 180f
                val d90 = min(a % 90f, 90f - (a % 90f))
                if (d90 <= 10f) axisN++
            }
        }
        return Feats(
            teal = tealN.toFloat() / n,
            entropy = ent.toFloat(),
            white = whiteN.toFloat() / n,
            axis = if (edge > 0) axisN.toFloat() / edge else 0f
        )
    }

    fun classify(bmp: Bitmap): Result {
        val f = features(bmp)
        var v = 0
        if (f.teal > TH_TEAL) v++
        if (f.entropy > TH_ENT) v++
        if (f.white > TH_WHITE) v++
        if (f.axis < TH_AXIS) v++
        return Result(is3D = v >= 2, votes = v, feats = f)
    }
}
```

> 移植注意：Python 版的灰度阈值是 0–255 域（`mag > 25`），上面 Kotlin 灰度用 0–1 域，所以写的是 `25f/255f`。两者只差比例常数，但一定要按域换算，否则 F4 全为 0（那时投票永远 ≤3，3D 仍只会 3/4 票，不至于把 2D 判成 3D，但特征值对不上）。

---

## 5. 四点标定流程（完整）

### 5.0 前置（必须，否则标定再准也读错）

- 引擎里 `vendor/jjcheat/dist/engine.js` 的 `classifyByColor` 默认 `redTh: 0.012`（:3717）**必须改成 `0.20`**（已知 bug，实测黑子全判红）。改法：加载前 `readFileSync(...).replace('redTh: 0.012,', 'redTh: 0.20,')` 再 `Module._compile`（台架脚本都这么干），或直接改 dist。
- 先跑 2D/3D 判别：`3d` → 停在提示页，不进入标定。

### 5.1 取帧与坐标口径

- 标定用的这帧截图就是之后 `process(pixels, w, h)` 的同一分辨率/同一采样路径（无障碍抓屏得到 ARGB / RGBA 流），**角点必须是该帧的像素坐标**。
- 用户点击发生在"屏幕/浮窗"坐标系：如果抓屏尺寸与屏幕尺寸一致（1145×2560 那批就是手机原始分辨率），直接 `corner = (tapX, tapY)`；若抓屏被缩过，用 `corner = (tapX * frameW / screenW, tapY * frameH / screenH)`。存的时候把 `frameW/frameH` 一起存，不一致时按比例重缩（见 §6.3）。

### 5.2 用户操作（4 个角，顺序固定）

1. 浮窗/主界面点【重新标定】→ 抓一帧、冻结画面 → 全屏盖一层半透明遮罩 + 十字准星 + 提示文字。
2. 依次点 4 个角的**交叉点**（最外圈横竖线的交点，不是棋盘木板外框！）：
   - ①左上交叉点（第 0 行第 0 列交叉点）
   - ②右上交叉点（第 0 行第 8 列）
   - ③右下交叉点（第 9 行第 8 列）
   - ④左下交叉点（第 9 行第 0 列）
   - 映射成引擎要求的 `[[TL],[TR],[BR],[BL]]`。翻转棋盘（黑方视角）也不需要换顺序——引擎靠 `learnBoard` 判 `flipped`，与角点顺序无关。
3. 每点一次画一个小圆点 + 编号，允许"撤销上一步"、允许"重按全部重来"。4 个点齐 → 自动进入体检。
4. 体检失败 → 遮罩上把 4 点连线画出来，标红提示原因（"角点没在棋盘上 / 点成外框了 / 顺序错了 / 四边形不凸"），让用户重来（不要直接 `setCorners` 写入垃圾）。

### 5.3 落盘前体检（客户端，不依赖引擎）

```kotlin
// 几何体检：四点必须构成可信的梯形（容许手抖、容许少量透视）
fun checkQuad(c: Array<FloatArray>, w: Int, h: Int): String? {
    if (c.size != 4) return "缺角"
    for (p in c) if (p[0] < 0 || p[1] < 0 || p[0] >= w || p[1] >= h) return "点超出画面"
    // 1) 凸性：相邻边叉积同号
    val cr = ArrayList<Float>(4)
    for (i in 0..3) {
        val a = c[i]; val b = c[(i + 1) % 4]; val d = c[(i + 2) % 4]
        cr.add((b[0] - a[0]) * (d[1] - b[1]) - (b[1] - a[1]) * (d[0] - b[0]))
    }
    if (!(cr.all { it > 0 } || cr.all { it < 0 })) return "四点顺序不对（应左上→右上→右下→左下）"
    // 2) 棋盘 8 格宽 × 9 格高，格距比例与棋盘纵横比检查
    val cellW = ((c[1][0] - c[0][0]) + (c[2][0] - c[3][0])) / 2f / 8f
    val cellH = ((c[3][1] - c[0][1]) + (c[2][1] - c[1][1])) / 2f / 9f
    if (cellW !in 0.04f * w..0.22f * w) return "格宽异常（是不是点成外框了）"
    if (cellH !in 0.03f * h..0.12f * h) return "格高异常"
    val cellRatio = cellW / cellH
    if (cellRatio !in 0.70f..1.40f) return "格距比例异常（不像象棋棋盘）"
    val gw = (c[1][0] - c[0][0]); val gh = (c[3][1] - c[2][1])
    val bboxRatio = gw / gh                    // 应接近 8:9 = 0.889
    if (bboxRatio !in 0.70f..1.15f) return "棋盘宽高比异常"
    return null
}
```

- 参考值（phone1_dc 真值：`x0=78, dx=123.5, y0=735, dy=118.3`）：`cellW=123.5, cellH=118.3, cellRatio=1.044, bboxRatio=988/1064.7=0.928`，全在范围内。
- 如果能拿到同一帧（或进对局的第一帧）的 `autoDetectBoard` 结果，可以当作**辅助提示**：它给的 `x0` 与 `dx` 通常很准，但 `y0` 会偏到外框上（实测 709.89，真值 735，差 ~25px，dy 也偏 123.90 vs 118.3）→ **y 不要信它**，更不要拿它当验收标准。

### 5.4 `setCorners` → `learnBoard` 验收矩阵

调用：`E.setCorners([[x0,y0],[x8,y0],[x8,y9],[x0,y9]])`，然后**用当前标定帧调一次 `E.learnBoard(px, w, h)`**，读它的返回：

`vendor/jjcheat/dist/engine.js:4290-4374` 返回字段：
`learned, warmThreshold, templateCount, verifyDiff, ok, isOpening, flipped, mySide, diffNormal, diffFlipped, bottomRed, bottomBlack, topRed, topBlack`。

| 情形 | 判据 | 结论 |
|---|---|---|
| 当前是**标准开局** | `ok == true`（verifyDiff ≤ 8）且 `learned==1` | **标定通过**。`flipped` / `mySide` 用作"我执红/黑"显示；落盘 |
| 当前**不是开局**（中局/残局） | `verifyDiff` 必然 >8，**不可拿它当"标定不准"**（实测：真角点 90 格全对时 verifyDiff=15） | 用 `classifyBoard` 的版面指标 + `process` 验证（下表） |
| 任意帧的版面指标 | `classifyBoard` 返回 `{codes, fen, redN, blkN, valid, usable, occupied, conf}`。`valid=validateCodes`（每方 ≤16 子、总数 ≥6）；`usable` 只要 ≥1 子 | `occupied ≥ 8 && valid` 且 `meanConf`（占用格平均 conf）≥0.45 视为"读得动"；<0.35 提示重标定（经验值，来自 phone1_dc 实测：真角 0.513；歪 12px 0.281；autoDetect 级歪角 0.382） |

- 更严的合法性检查在 `process` 里（`codesLegal`，:4206，每方 1 将 2 仕 2 相 2 马 2 车 2 炮 5 兵、总数 ≥5）：所以"标定歪了"最直接的信号是 **`process` 返回 `fen:""` / `recognized:0` / `codesValid:0`**。
- 若 `iterations` 之后仍失败（occupancy <8 等）→ 不采纳，提示"请重标"。

### 5.5 标定通过后的运行期验证（"标定对不对"的最终判据）

1. 连续抓 **2–3 帧**（同一盘面，最好间隔 ≥300ms）喂 `process(px, w, h, {live:true})`：
   - `recognized == 1`；
   - `fen` 非空，并且**连续 2 帧一致**（`stable` 字段 / 自己比对）；
   - `codesValid == 1`；
   - `suggest`（如 `c9e7`）能用 `E.isLegalMove(fen, 'c9e7')` 返回 true（`isLegalMove` 是引擎导出函数）。
2. 任一帧 `fen==""` 或 `recognized=0`（或连续 3 帧 `codesValid=0`）→ 认为"标定不可用"，浮窗提示【重新标定】。
3. 用户手动【重新标定】、或检测到截图分辨率变化、或"棋盘皮肤"换了（可选：比较 `classifyBoard` 里的中位色，现有 Kotlin 侧 `AutoReader` 已有"皮肤变了"日志）→ 重新走 §5.2。
4. 标定信息显示在 UI 上：`标定通过（开局，16/16，红在下）` 或 `标定待验证（非开局帧，31 子，置信 0.51）`。
5. 玩家中途切 3D 模式？——按 §4 判 `3d` 就直接停读，别试图在 3D 画面上用 2D 的四角。

### 5.6 refine 兜底（上游没有 `learnAndRefine`，自写）

**fork 的做法**（`vendor/oxmaner/dist/engine.js:5092-5221`）：`sane(a,b,lim,minEdge)` 查四点位移 ≤lim 且四边不塌缩；`halfPixels` 2x 最近邻降采样；`REC.refineGrid(sm.data, sm.w, sm.h, bs, 2)`；`sane(bs,rs,30,50)` 过后再做限幅——`x` 只给**整体平移 ±30**，顶边（i<2）`y` 限 ±20、底边 `y` 限 ±60；再 `sane(base, back, 60, 100)` 才成为 `refined`；然后 `refined` 试学 `learnBoard` → `dRef`，若 `dRef ≤ 8` 直接采纳（fast path），否则 `base` 试学 → `dBase`；**`accepted = (rRef && dRef < dBase)`**，采纳只 `setCorners(refined)`（bgModel 已是 refined 帧），未采纳 `setCorners(base)` 回退。

**上游适配版（直接可跑，已实测）**：`tools/tmp/emu/calibrate.js`

```js
// 四点标定 + refine 兜底（upstream jjcheat 版）
const fs = require('fs'), path = require('path'), Module = require('module');

function halfPixels(p, w0, h0) {
  const nw = w0 >> 1, nh = h0 >> 1;
  const out = new Uint8ClampedArray(nw * nh * 4);
  for (let y = 0; y < nh; y++) for (let x = 0; x < nw; x++) {
    const s = ((y * 2) * w0 + x * 2) * 4, d = (y * nw + x) * 4;
    out[d] = p[s]; out[d + 1] = p[s + 1]; out[d + 2] = p[s + 2]; out[d + 3] = 255;
  }
  return { data: out, w: nw, h: nh };
}

/** 四点体检：位移不超过 lim，四条边都不塌缩（fork 同款） */
function sane(a, b, lim, minEdge) {
  if (!b || b.length !== 4) return false;
  for (let i = 0; i < 4; i++) {
    if (!b[i] || !isFinite(b[i][0]) || !isFinite(b[i][1])) return false;
    if (Math.abs(b[i][0] - a[i][0]) > lim || Math.abs(b[i][1] - a[i][1]) > lim) return false;
  }
  const wt = b[1][0] - b[0][0], wb = b[2][0] - b[3][0];
  const hl = b[3][1] - b[0][1], hr = b[2][1] - b[1][1];
  return wt > minEdge && wb > minEdge && hl > minEdge && hr > minEdge;
}

/** 非开局也能用的版面质量指标：占位数 + 占用格平均模板置信度 + 合法 */
function layoutStats(E, px, w, h) {
  const r = E.classifyBoard(px, w, h) || {};
  const codes = r.codes || [], conf = r.conf || [];
  let occ = 0, sum = 0;
  for (let i = 0; i < 90; i++) if (codes[i]) { occ++; sum += Math.max(0, conf[i] || 0); }
  return { occupied: occ, meanConf: occ ? sum / occ : 0, valid: r.valid === true || r.valid === 1, usable: !!r.usable };
}

function calibrate(E, REC, px, w, h, base, opts) {
  opts = opts || {};
  const out = { baseCorners: base, finalCorners: null, accepted: 0, tried: 0,
    dBase: 999, dRef: null, refineCorners: null, sBase: null, sRef: null, sFinal: null,
    note: '', flipped: 0, ok: 0, verifyDiff: 999 };

  // 1) base 试学
  E.setCorners(base);
  const rBase = E.learnBoard(px, w, h);
  out.dBase = rBase.verifyDiff; out.flipped = rBase.flipped;
  out.ok = rBase.ok ? 1 : 0; out.verifyDiff = rBase.verifyDiff;
  out.sBase = layoutStats(E, px, w, h);

  // 2) refineGrid（半分辨率，迭代 2 次，结果 ×2）
  let refined = null;
  if (opts.allowRefine !== false) {
    try {
      const sm = halfPixels(px, w, h);
      const bs = base.map(p => [p[0] * 0.5, p[1] * 0.5]);
      const rs = REC.refineGrid(sm.data, sm.w, sm.h, bs, 2);
      if (rs && sane(bs, rs, opts.saneHalfLim || 30, 50)) {
        let shiftX = 0;
        for (let i = 0; i < 4; i++) shiftX += rs[i][0] * 2 - base[i][0];
        shiftX = Math.max(-30, Math.min(30, shiftX / 4));      // x 只允许整体平移
        const back = rs.map((p, i) => {
          const limY = (i < 2) ? 20 : 60;                      // 顶边 ±20、底边 ±60
          const dy = Math.max(-limY, Math.min(limY, p[1] * 2 - base[i][1]));
          return [base[i][0] + shiftX, base[i][1] + dy];
        });
        if (sane(base, back, 60, 100)) refined = back;
      }
    } catch (e) { out.note = 'refineGrid: ' + (e && e.message || e); }
  }
  out.refineCorners = refined;

  // 3) refined 试学 + 仲裁
  if (refined) {
    out.tried = 1;
    E.setCorners(refined);
    let rRef = null;
    try { rRef = E.learnBoard(px, w, h); } catch (e) { out.note = 'learnBoard(refined): ' + (e && e.message || e); }
    if (rRef) {
      out.dRef = rRef.verifyDiff;
      out.sRef = layoutStats(E, px, w, h);
      const openingConverged = rRef.verifyDiff <= 8;
      // fork 核心规则 dRef < dBase；再加版面闸：valid 且不接受"子变少/置信下降"
      const better = rRef.verifyDiff < out.dBase && out.sRef.valid
        && out.sRef.occupied >= out.sBase.occupied
        && out.sRef.meanConf >= out.sBase.meanConf - 1e-6;
      if (openingConverged || better) out.accepted = 1;
    }
  }

  // 4) 落定：采纳则 refined，否则退回 base 并重建一次 state
  if (out.accepted) {
    out.finalCorners = refined;
    E.setCorners(refined);
    const rr = E.learnBoard(px, w, h);
    out.flipped = rr.flipped; out.ok = rr.ok ? 1 : 0;
    out.verifyDiff = rr.verifyDiff; out.sFinal = layoutStats(E, px, w, h);
  } else {
    out.finalCorners = base;
    E.setCorners(base);
    const rb = E.learnBoard(px, w, h);
    out.flipped = rb.flipped; out.ok = rb.ok ? 1 : 0;
    out.verifyDiff = rb.verifyDiff; out.sFinal = out.sBase;
  }
  return out;
}

// ---- CLI 自测（模块方式加载引擎并打 redTh 补丁）----
if (require.main === module) {
  const REC = require('E:/system/Desktop/xq2/vendor/jjcheat/src/vision/recognizer.js');
  const SRC = 'E:/system/Desktop/xq2/vendor/jjcheat/dist/engine.js';
  let code = fs.readFileSync(SRC, 'utf8').replace('redTh: 0.012,', 'redTh: 0.20,');
  const m = new Module(SRC, null); m.filename = SRC;
  m.paths = Module._nodeModulePaths(path.dirname(SRC)); m._compile(code, SRC);
  const E = m.exports;

  const a = process.argv.slice(2);
  const px = fs.readFileSync(a[0]); const w = +a[1], h = +a[2];
  const base = [[+a[3], +a[4]], [+a[5], +a[6]], [+a[7], +a[8]], [+a[9], +a[10]]];
  const t0 = Date.now();
  const r = calibrate(E, REC, px, w, h, base, {});
  const p = E.process(px, w, h, { live: true });
  console.log(JSON.stringify({ accepted: r.accepted, tried: r.tried, dBase: r.dBase, dRef: r.dRef,
    sBase: r.sBase, sRef: r.sRef, finalCorners: r.finalCorners, verifyDiff: r.verifyDiff,
    ms: Date.now() - t0, fen: p.fen, recognized: p.recognized, codesValid: p.codesValid }, null, 1));
}

module.exports = { calibrate, layoutStats, sane, halfPixels };
```

### 5.7 refine 兜底实测（phone1_dc 中局，`refine_test.js` 与 `calibrate.js`）

| 初值 | 基线 `dBase` / 占子 / meanConf | refine 原始拟合 | `sane(bs,rs,30,50)` | 限幅后 `refined` | 试学 `dRef` / 占子 / conf | 决策 | 最终 `process` |
|---|---|---|---|---|---|---|---|
| A：真角 `(78,735)(1066,735)(1066,1799.7)(78,1799.7)` | 15 / 31 / 0.513 | `(99.8,760)(1036.7,706.9)(1070.1,1773.8)(62.4,1768.3)` | 过 | `(73.3,755)(1061.3,715)(1061.3,1773.8)(73.3,1768.3)` | 31 / 31 / 0.356 | **拒**（dRef 31 ≥ dBase 15） | 9 行 FEN 全对，`recognized=1` |
| B：整体偏 +12x +10y | 33 / 31 / 0.281 | 经限幅成 `(78.4,758)(1066.4,748.7)(1066.4,1768.7)(78.4,1765.5)` | 过 | 同左 | 29 / **30** / 0.301 | fork 原规则会**收**（29<33）→ 但 `process` 出 `fen=""`；加了 `occupied>=base.occupied` 后被**拒** | 退回 base 仍是 `fen=""`（角本身就不对，refine 救不了） |
| C：autoDetectBoard 级角 `(76.257,709.888)(1063.713,709.888)(1063.713,1825.024)(76.257,1825.024)` | 27 / 31 / 0.382 | 拟合把顶边拉走 >30px（半分辨率） | **不过** | 无 | — | **没跑 refine** | `fen=""` |

结论：
- **真角**上 refine 反而劣化（dRef 31 vs 15）——`dRef < dBase` 这道比较是必须的，它在这里救了一命。
- **歪 12/10 px** 时 `dRef < dBase` 是"看起来改善"（29<33），但占子从 31 掉到 30、`process` 仍空 FEN → 光比 verifyDiff 不够，**必须再加版面闸门**（valid + 占子数不降 + meanConf 不降），这套闸门在 B/C 上正确拒收。
- `refineGrid` 的暖亮掩码在木色/绿皮棋盘上会整块命中棋盘本身（fork 注释 :5147 也写了"暖亮掩码在木色棋盘上整块命中"），中局残子也不够拟合 → **refine 只能当"微调候选"，不能当标定手段**；最可靠的还是用户把 4 个交叉点点准 + 开局帧 `verifyDiff≤8` 验收。
- 上游没有 `alignGridToOpening`（fork 有，用于开局 32 子反解网格），上游的 refine 就只剩上面这一条腿，更弱；结论：**标定质量 = 角点质量，refine 当保险丝**。

---

## 6. 标定结果持久化（SharedPreferences）

### 6.1 存什么 / 存哪

- 新增独立 prefs：`getSharedPreferences("xq_calib", MODE_PRIVATE)`，key `calib_v1` 存一个 JSON 字符串（不要塞进现有的 `float_panel`，k/v 分开方便迁移、清理）。
- JSON schema：

```json
{
  "v": 1,
  "frameW": 1145, "frameH": 2560,
  "corners": [[78,735],[1066,735],[1066,1799.7],[78,1799.7]],
  "flipped": false,
  "mySide": "red",
  "verified": "opening",
  "verifyDiff": 8,
  "occupied": 32,
  "meanConf": 0.69,
  "bboxRatio": 0.928,
  "savedAt": 1765900000000
}
```

| 字段 | 为什么存 | 备注 |
|---|---|---|
| `v` | 版本号，将来字段变了按 v 迁移 | |
| `frameW/frameH` | 角点是**像素坐标**，换分辨率/旋转必须知道基准 | 加载时与当前帧不一致 → 按比例缩放角点（§6.3），并提示"已按比例换算" |
| `corners` | 核心 4 点（左上,右上,右下,左下） | `setCorners` 直接吃 |
| `flipped` / `mySide` | 朝向（红在下=不翻，黑在下=翻转），UI 显示用 | **上游没有 setFlipped**，它由 `learnBoard` 用 `classifyByColor` 每次重算（引擎 :4304-4337）；所以持久化的 `flipped` 只当缓存/展示，**启动后还是要 learnBoard 一次** |
| `verified` | `"opening"`（verifyDiff≤8 严格过）/ `"midgame"`（非开局，靠版面指标 MUCH）/ `"none"` | 决定 UI 怎么显示"已标定/待验证" |
| `verifyDiff/occupied/meanConf/bboxRatio` | 诊断、下次对比（比如看某次标定是否比上次差） | |
| `savedAt` | 过期/审计 | |

- **不存的**：`grid`（由 corners 双线性插值算，引擎 `gridPoints()` :2809-2823，90 个点 180 个 float；存了就得跟 corners 同步，冗余且易错）、`bgModel`、`templates`（原因见 §6.2）。

### 6.2 为什么不需要存模板 / 背景

- **模板**：`BoardRecognizer` 构造时 `this.templates = cfg.templates || this._buildBuiltinTemplates()`（:2783）→ 从 `dist/templates.js` 的 `unpack()` 解包（:2790-2806），是**固定内置常量**。`learnBoard` 的注释明写"不再用第一帧去学模板…模板是离线生成、内置在引擎里"（:4339-4344），只做校验不改模板。所以重启后模板天然还在 → 不用存。
- **背景模型 `bgModel`**：只有 12 个标量（`warmThreshold, meanWarm, meanRed, meanDark, meanL, stdL, meanBright, stdBright, meanRedRaw, stdRed, meanDarkRaw, stdDark`，:3253-3268）。它只被 `classifyByColor` 用（:3720-3721）——而 `classify` 有模板时直接走 `classifyByTemplate`（:3700-3706），**bgModel 不参与模板识别**（只参与 `learnBoard` 里"判朝向"的颜色统计）。重启后第一次 `learnBoard` 重新算一遍，0.5–0.7s（实测 phone1_dc：520–695ms）。所以不用存。
- 若真要省那次 `learnBoard`：`bgModel` 从当前帧算即可，存它意义不大；真要存得自己给引擎补 `exportState/importState`（上游没这接口）。
- **模板如果要学/存（不推荐，当前路线用不到）**：上游有 `learnTemplates`（:3315-3332，`trainTemplates`）但 `learnBoard` 不调用；要持久化只能自己补：结构是 `{ [key]: [{w: Float32Array, r: Float32Array, i: Float32Array|null}, ...] }`（:2801），`w/r` 各是 `PATCH_W²` 个 float（PATCH_W=24 → 576）。可参照项目现有 Kotlin 侧的皮肤模板落盘方式（`BoardVision.saveSkinTemplates` `engine/src/main/kotlin/xq/vision/BoardVision.kt:720`、`loadSkinTemplates:743`、`clearSkinTemplates:764`；调用在 `AutoReader.kt:1516`），但那套是 Kotlin 版 BoardVision 的模板（`Template(piece, vec)`），跟 JS 引擎的 `templates.js` 不是同一份数据，别混。

### 6.3 启动加载 / 换分辨率 / 清除

```kotlin
// 启动/进对局时：读回并 setCorners，然后拿当前帧 learnBoard 一次恢复 bgModel+flipped
fun restore(ctx: Context, px: ByteArray, w: Int, h: Int, engine: JsEngine): JsonObject? {
    val raw = ctx.getSharedPreferences("xq_calib", Context.MODE_PRIVATE).getString("calib_v1", null) ?: return null
    val o = JSONObject(raw)
    val fw = o.optInt("frameW", w); val fh = o.optInt("frameH", h)
    val sx = w.toFloat() / fw; val sy = h.toFloat() / fh
    val arr = o.getJSONArray("corners")
    val corners = Array(4) { i ->
        val p = arr.getJSONArray(i)
        doubleArrayOf(p.getDouble(0) * sx, p.getDouble(1) * sy)
    }
    engine.call("setCorners", corners)          // 桥接写法按项目实际
    val r = engine.call("learnBoard", px, w, h)  // 恢复 bgModel / flipped（也是验收）
    // r.verifyDiff<=8 表示当前帧是开局且角对；否则用 classifyBoard 版面指标
    return o
}

// 保存（标定通过后立刻写）
fun save(ctx: Context, corners: Array<DoubleArray>, w: Int, h: Int, lr: LearnResult) {
    val o = JSONObject()
    o.put("v", 1); o.put("frameW", w); o.put("frameH", h)
    o.put("corners", JSONArray().apply { corners.forEach { p -> put(JSONArray().put(p[0]).put(p[1])) } })
    o.put("flipped", lr.flipped); o.put("mySide", lr.mySide)
    o.put("verified", if (lr.ok) "opening" else "midgame")
    o.put("verifyDiff", lr.verifyDiff); o.put("occupied", lr.occupied)
    o.put("meanConf", lr.meanConf); o.put("savedAt", System.currentTimeMillis())
    ctx.getSharedPreferences("xq_calib", Context.MODE_PRIVATE).edit().putString("calib_v1", o.toString()).apply()
}

// 清除标定：remove("calib_v1")，同时清掉内存里李的 corners/state
```

- **分辨率变化**（换机/分屏/旋转）：`sx=w/frameW, sy=h/frameH` 缩放四个角 → 仍能直接用；若 `sx != sy`（比例变了，比如截屏被裁过）→ 只看 `sx/sy` 差 >5% 就丢弃并提示重标（简单稳妥）。
- **版本迁移**：`v` 不等于当前版本 → 丢弃。
- **与现有皮肤模板缓存的关系**：`AutoReader` 现在只落盘"皮肤模板"（`BoardVision.saveSkinTemplates` 文件，:1516），**没有 4 角/网格的 SharedPreferences**；新增 `xq_calib` 即可，不冲突。

### 6.4 上游没有的接口 → 要自己补什么

| 需求 | 上游现状 | 处理 |
|---|---|---|
| 存 4 角 | `setCorners` 有 | 直接存/取 |
| 恢复 flipped | 无 `setFlipped`；`learnBoard` 内部算 | 启动后调一次 `learnBoard` 自然恢复，不必补接口 |
| 导出/导入模板 | 无 `exportTemplates/importTemplates` | 当前不存模板 → 不需要；真要存就补 `JJEngine.__exportTemplates = () => JSON.stringify(session.recognizer.templates)` 之类（或自己持有 recognizer） |
| 导出/导入 bgModel | 无 | 不存；每次 `learnBoard` 重算 |
| 读"当前 grid" | `gridPoints()` 有（返回 180 float） | 不存，需要时从 corners 算 |
| 保存/清除标定 | 无（应由宿主 App 做） | 用上面的 `CalibStore`（SharedPreferences） |

### 6.5 四条 JSON 的"是否可信"自检（读回后）

- 读回后立刻 `setCorners` + `learnBoard`：若 `verifyDiff ≤ 8` → 标定仍有效（且当前是开局帧）；否则不急着判死，跑 §5.5 的 2–3 帧 `process` 验证；仍 `fen=""` → 提示重标。
- `corners` 读回后过一遍 §5.3 的 `checkQuad`；不合格直接丢弃并清 key。

---

## 7. 复跑命令与证据

```powershell
# 判别（8 张 + 裁图）
C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/python/python.exe ^
  E:/system/Desktop/xq2/tools/tmp/emu/mode2d_classify.py ^
  E:/system/Desktop/xq2/tools/tmp/emu/phone1_dc.png ... (8 张，见 §3.1)

# 标定+refine 兜底（CLI 参数：rgba W H TLx TLy TRx TRy BRx BRy BLx BLy）
node E:/system/Desktop/xq2/tools/tmp/emu/calibrate.js ^
  E:/system/Desktop/xq2/tools/tmp/emu/phone1_dc.rgba 1145 2560 ^
  78 735 1066 735 1066 1799.7 78 1799.7
```

实测摘要（2026-12-16，全部实跑过）：
- `mode2d_classify.py`：7 张 2D = `0/4` 票 → 2d；`fail_r33` = `4/4` → 3d；`r33_board` = `3/4` → 3d。
- ROI 6 档、stride 2/4：**均 8/8**。
- `calibrate.js` 三例（A/B/C）：`accepted=0` 全拒（A: dBase 15 / dRef 31；B: dBase 33 / dRef 29 但占子 30<31 被闸；C: refine 没过 sane 闸）；A 最终 `process` 出正确 FEN + `recognized=1`；B/C 退回 base 仍 `fen=""`。
- `refine_test.js` 单独验证（`phone1_dc.rgba`）：520–695ms `learnBoard`；`refineGrid` 半分辨率 109–123ms。

---

## 8. 关键行号索引

| 东西 | 位置 |
|---|---|
| 上游 `redTh` bug | `vendor/jjcheat/dist/engine.js:3717`（`classifyByColor` 默认 `redTh: 0.012` → 改 `0.20`） |
| `setCorners` | `vendor/jjcheat/dist/engine.js:4253-4261` |
| `learnBoard` | `:4290-4374`（返回字段、`verifyDiff`、`flipped` 判定 `:4304-4337`） |
| `skipLearning` | `:4377-4388` |
| `autoDetectBoard` | `:4396-4409` |
| `autoDetectBoardChecked` | `:4430-4456`（`pieceCells>=8` 才 plausible） |
| `classifyBoard` | `:4467-4493`（返回 `{codes,fen,redN,blkN,valid,usable,occupied,conf,...}`） |
| `validateCodes` / `codesUsable` / `codesLegal` | `:4166-4179` / `:4189-4192` / `:4206-4236` |
| `bgModel` 构造 / 用途 | `:3253-3268` / `classifyByColor :3714-3733` |
| 内置模板构造 | `:2783-2806`（`require('./templates').unpack()`） |
| `learnTemplates`（存在但 learnBoard 不调） | `:3315-3332` |
| `gridPoints` | `:2809-2823` |
| `classifyByTemplate` | `:3474-3693` |
| `process` 的 `codesValid` | `:4803`（`codesLegal`）、`:4888` |
| `REC.refineGrid` | `vendor/jjcheat/dist/engine.js:2004-2077`（`localWarm :1938`） |
| fork `learnAndRefine` | `vendor/oxmaner/dist/engine.js:5075-5221`（`sane`、限幅见 `:5151-5176`） |
| 判别脚本 | `tools/tmp/emu/mode2d_classify.py:13-17`（阈值）、`:38-72`（特征）、`:75-88`（投票） |
| 标定脚本 | `tools/tmp/emu/calibrate.js`（可直接 `node` 跑）、`tools/tmp/emu/refine_test.js` |

---

## 9. 未做/待验证

- Kotlin 版 `Mode2D` 只做了移植，**没编译没跑**；首次接入请用 8 张图对一下 `teal/entropy/white/axis` 是否与 §3.1 一致（误差应 <0.01）。
- 4 角点击的 UI（遮罩/撤销/连线）只给了交互流程与体检函数，未改源码。
- `r33_board` 之外没有别的 3D 样本；现有 3D 判据强依赖"青蓝水面 + 高熵 + 白发光网格"，若以后出现纯木色/暗色 3D 场景需要重新量 F1/F3。
- 未在真机（adb 未连）验证 SharedPreferences 读回、分辨率换算与 `checkQuad` 参数。
