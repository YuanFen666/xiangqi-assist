# B-ROUTE-2D3D.md —— JJ 象棋 2D/3D 判别、四点标定与持久化（2026-12-17 实测版）

> 范围：`E:\system\Desktop\xq2`。只读分析 `vendor/`、`app/`、`engine/`，本文档是唯一写入文件。
> 引擎对象：`vendor/jjcheat/dist/engine.js`（上游 lichengyang51/jjcheat）。
> 本机实测工具链：Node `C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/node/bin/node.exe`（v24.22.3）；Python `C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/python/python.exe`（Pillow 12.3.0 + numpy 2.3.5，无 scipy）。
> 素材目录：`tools/tmp/emu/`。已有台架：`cmp-vendors.js` / `probe-upstream-stats.js` / `probe-redth.js` / `probe-upstream-e2e.js` / `probe-oxmaner-fair.js` / `probe-redr-gap.js`、`mode2d_classify.py`、`calibrate.js`、`refine_test.js`。

---

## 0. 结论速览

| 问题 | 实测结论 |
|---|---|
| 2D/3D 判别 | 4 个廉价特征 + 2/4 投票；先等比缩放到**高 1280**再算，10/10 全对（7 张 2D + fail_r33 + r33_board + fail_r33_s），单图 Python 耗时 132–267 ms。阈值：`teal>0.10`、`entropy>6.5`、`white>0.08`、`axis<0.36`，≥2 票判 **3D**，否则 **2D**。 |
| 8 张指定素材判别 | 7 张 2D 全部 **0 票 → 2D**；`fail_r33` **4/4 票 → 3D**；裁图 `r33_board` **3/4 票 → 3D**。 |
| 四点标定 | 用户按 `[左上, 右上, 右下, 左下]` 点 → 几何体检 → `setCorners` → `learnBoard` → `classifyBoard` 体检 → `process` 端到端体检 → 持久化。 |
| ⚠ 关键坑 | **`learnBoard().ok / verifyDiff` 不能当标定正确性判据**。`phone1_dc` 用像素级精确四点跑 `learnBoard`，结果是 `learned=1, templateCount=86, verifyDiff=15, ok=false`（因为 `verifyDiff` 是把当前盘面与标准开局比，中局必然差）；但同一组四点 `classifyBoard` 占子 31、`valid=true`，`process` 90/90、`recognized=1, codesValid=1`。 |
| refine 兜底 | `refineGrid` 在精确四点上反而变差：`dBase=15 → dRef=38`，`classifyBoard occupied 32, valid=false`，`process recognized=0`，**拒绝并退回 base**。验收矩阵里除 all+15 外 refine 全部更差；all+15 虽然 `dRef 30 < dBase 34`，但 `process` 出空 FEN，被端到端闸门拒掉。最终有效策略：**用户点准 + 严格闸门；refine 只是候选，不能救歪角**。 |
| 持久化 | 只存 **4 个角 + 帧尺寸 + bgModel**（约 0.5–0.7 KB JSON）；**不存 90 点网格**（由四角双线性确定，重算即可）；**不存模板**（上游内置 86 个模板，对象 JSON 3,776,929 字节，两实例 sha1 相同，没必要存也存不起）。 |
| 持久化恢复实测 | 在内存中给 `engine.js` 补 `exportState/importState` 后：新引擎 `importState(531 字节状态) → process` 得 `recognized=1, codesValid=1, grid 90/90`，FEN 与基线一致。 |

---

## 1. 2D / 3D 判别特征与实测

### 1.1 特征定义

**预处理（重要）**：先等比缩放到**高度 = 1280**（`w' = round(w * 1280 / h)`，bilinear），再取 ROI：

- `x ∈ [0.04·W, 0.96·W]`，`y ∈ [0.32·H, 0.62·H]`（2D 棋盘主体与 3D 棋盘水面/发光区都落在这条横带）
- 调色板量化熵：RGB 每通道右移 4 位成 16 级，组合成 4096 桶，`H = -Σ p·log2(p)`
- 边缘角度：亮度 `Y=0.299R+0.587G+0.114B`，中心差分 `gx=g[x+1]-g[x-1]`, `gy=g[y+1]-g[y-1]`；取 `mag>25` 的边，角度 mod 180°，统计离 0°/90° ≤10° 的占比

| 代号 | 定义 | 直觉 |
|---|---|---|
| **F1 teal** | HSV 下 `H∈[150,205) ∧ S>0.15 ∧ V>0.18` 的像素占比 | 3D 场景的青蓝水面；2D 绿/木皮肤色相都不在这个区间，占比为 0 |
| **F2 entropy** | ROI 的 RGB 4-bit 调色板香农熵（bit） | 2D 棋盘是平涂/木纹大色块，熵低；3D 有水面反光、立绘、发光渐变，熵高 |
| **F3 white** | `V>0.80 ∧ S<0.25` 的像素占比 | 3D 网格白发光边 + 棋子高光；2D 棋盘几乎无高亮低饱和大块 |
| **F4 axis** | 边缘中轴对齐（水平/垂直 ±10°）的占比 | 2D 棋盘边线、棋盘格严格横平竖直；3D 有透视收缩 + 水面波纹，轴对齐边占比低 |

阈值：

| 特征 | 判 3D 条件 | 2D 实测范围（下表） | 3D 实测最小/最大 | 余量 |
|---|---|---|---|---|
| F1 teal | `> 0.10` | 0.000 | 0.195（r33_board） | +0.095 |
| F2 entropy | `> 6.5` | 4.81–5.09 | 7.01（r33_board） | +0.51 |
| F3 white | `> 0.08` | 0.005–0.011 | 0.270（fail_r33） | +0.190 |
| F4 axis | `< 0.36` | 0.445–0.489 | 0.406（r33_board） | −0.046 |

> 投票规则：4 条命中 ≥2 条判 `3d`，否则 `2d`。F4 单独区分力最弱（裁图 `r33_board` 的 axis=0.406 反而投 2D 票），所以必须投票、不能只看 axis；F1/F3 是最硬的单特征。

### 1.2 实测值（判别器口径：先缩放到高 1280）

素材：`tools/tmp/emu/phone{1_dc,2_e2,3_db,4_ce,5_fb,6_e9,7_94}.png`、`fail_r33.png`、`r33_board.png`、`fail_r33_s.png`。

| 文件 | 内容 | F1 teal | F2 entropy | F3 white | F4 axis | 票数 | 判定 |
|---|---|---:|---:|---:|---:|---:|---|
| phone1_dc.png | 2D（绿） | 0.000 | 4.97 | 0.009 | 0.445 | 0 | 2d |
| phone2_e2.png | 2D（绿） | 0.000 | 4.96 | 0.011 | 0.461 | 0 | 2d |
| phone3_db.png | 2D（绿） | 0.000 | 4.81 | 0.008 | 0.483 | 0 | 2d |
| phone4_ce.png | 2D（米黄木纹） | 0.000 | 4.96 | 0.005 | 0.489 | 0 | 2d |
| phone5_fb.png | 2D（米黄木纹） | 0.000 | 5.02 | 0.006 | 0.480 | 0 | 2d |
| phone6_e9.png | 2D（绿） | 0.000 | 4.88 | 0.005 | 0.459 | 0 | 2d |
| phone7_94.png | 2D（米黄木纹） | 0.000 | 5.09 | 0.007 | 0.471 | 0 | 2d |
| fail_r33.png | 3D 透视棋盘 | 0.451 | 8.07 | 0.271 | 0.273 | 4 | 3d |
| r33_board.png | 3D 棋盘裁图（1240×1340） | 0.195 | 7.01 | 0.457 | 0.406 | 3 | 3d |
| fail_r33_s.png | 3D 降采样图（620×1386） | 0.451 | 8.08 | 0.270 | 0.268 | 4 | 3d |

**8/8 指定素材全对；连带裁图/降采样共 10/10 全对。** 7 张 2D 的 4 条特征全部是 0 票，离任何阈值都有明显余量。

### 1.3 缩放鲁棒性（为什么先归一化到高 1280）

同一批素材直接缩放后测（特征定义、ROI 比例不变）：

| 输入缩放 | 7 张 2D：teal / entropy / white / axis | fail_r33：teal / entropy / white / axis |
|---|---|---|
| 1.0（原图 1145×2560；fail 1240×2772） | 0.000 / 4.88–5.20 / 0.010–0.020 / 0.476–0.541 | 0.454 / 8.09 / 0.270 / 0.359 |
| 0.5 | 0.000 / 4.81–5.09 / 0.005–0.011 / 0.445–0.489 | 0.451 / 8.08 / 0.271 / 0.279 |
| 0.25 | 0.000 / 4.67–4.91 / 0.001–0.006 / 0.405–0.464 | 0.446 / 8.05 / 0.271 / 0.289 |
| **固定高 1280（判别器采用）** | 0.000 / 4.81–5.09 / 0.005–0.011 / 0.445–0.489 | 0.451 / 8.07 / 0.271 / 0.273 |

结论：

- teal、entropy、white 在 0.25×–1.0× 全程可分（teal 恒 0 vs ≥0.446；entropy ≤5.20 vs ≥8.05；white ≤0.020 vs ≥0.270）。
- axis 在 0.25× 下 2D 会掉到 0.405；若阈值写死 0.42，会有 3 张 2D 各多 1 张 axis 票（仍只有 1 票，不会误判 3D）。先归一化到高 1280 后 axis 阈值可收紧到 0.36，2D 最小 0.445、3D 最大 0.406（r33_board）/0.273（fail_r33），最稳。
- ROI 换成 `y∈[0.25,0.70]` 原图复测：2D entropy 5.17–5.67、white 0.009–0.017、axis 0.453–0.512；fail 0.477/8.02/0.272/0.360，仍可分。ROI 不必卡得很死。

---

## 2. 完整判别函数（Python，可直接跑）

```python
# -*- coding: utf-8 -*-
# 用法: python mode2d_classify.py <screenshot.png> [更多.png ...]
import sys, time
import numpy as np
from PIL import Image

NORM_H = 1280

def rgb2hsv(a):
    r, g, b = a[..., 0]/255.0, a[..., 1]/255.0, a[..., 2]/255.0
    mx = np.max(a, axis=2)/255.0
    mn = np.min(a, axis=2)/255.0
    d = mx - mn
    h = np.zeros_like(mx); m = d > 1e-6
    rr = m & (mx == r); gg = m & (mx == g) & ~rr; bb = m & (mx == b) & ~rr & ~gg
    h[rr] = ((g[rr]-b[rr])/d[rr]) % 6
    h[gg] = (b[gg]-r[gg])/d[gg] + 2
    h[bb] = (r[bb]-g[bb])/d[bb] + 4
    h = (h * 60.0) % 360.0
    s = np.where(mx > 1e-6, d / np.maximum(mx, 1e-6), 0.0)
    return h, s, mx

def features(im):
    w, h = im.size
    if h != NORM_H:  # 固定高度，保证 axis 阈值稳定
        im = im.resize((max(1, round(w * NORM_H / h)), NORM_H), Image.BILINEAR)
    a = np.asarray(im.convert('RGB'), dtype=np.float32)
    H, W, _ = a.shape
    x0, x1 = int(W * 0.04), int(W * 0.96)
    y0, y1 = int(H * 0.32), int(H * 0.62)
    roi = a[y0:y1, x0:x1]
    h, s, v = rgb2hsv(roi)
    teal = float(((h >= 150) & (h < 205) & (s > 0.15) & (v > 0.18)).mean())
    white = float(((v > 0.80) & (s < 0.25)).mean())
    q = np.clip((roi // 16).astype(np.int32), 0, 15)
    idx = q[..., 0]*256 + q[..., 1]*16 + q[..., 2]
    hist = np.bincount(idx.ravel(), minlength=4096).astype(np.float64)
    p = hist[hist > 0] / hist.sum()
    ent = float(-(p * np.log2(p)).sum())
    g = 0.299*roi[..., 0] + 0.587*roi[..., 1] + 0.114*roi[..., 2]
    gx = np.zeros_like(g); gy = np.zeros_like(g)
    gx[:, 1:-1] = g[:, 2:] - g[:, :-2]
    gy[1:-1, :] = g[2:, :] - g[:-2, :]
    mag = np.hypot(gx, gy); sel = mag > 25.0
    ang = (np.degrees(np.arctan2(gy, gx))) % 180.0
    a2 = ang[sel]
    d90 = np.minimum(a2 % 90.0, 90.0 - (a2 % 90.0))
    axis = float((d90 <= 10.0).mean()) if sel.any() else 0.0
    return teal, ent, white, axis

def classify(im):
    teal, ent, white, axis = features(im)
    votes = (int(teal > 0.10) + int(ent > 6.5) +
             int(white > 0.08) + int(axis < 0.36))
    return ('3d' if votes >= 2 else '2d'), votes, (teal, ent, white, axis)

if __name__ == '__main__':
    for path in sys.argv[1:]:
        t = time.time()
        mode, votes, (te, en, wh, ax) = classify(Image.open(path))
        print('%-14s %-2s votes=%d teal=%.3f ent=%.2f white=%.3f axis=%.3f  %.0fms' %
              (path.split('/')[-1], mode, votes, te, en, wh, ax, (time.time()-t)*1000))
```

实跑输出（8 张指定素材 + 2 张额外图）：

```text
phone1_dc   2d  votes=0 teal=0.000 ent=4.97 white=0.009 axis=0.445  255ms  OK
phone2_e2   2d  votes=0 teal=0.000 ent=4.96 white=0.011 axis=0.461  260ms  OK
phone3_db   2d  votes=0 teal=0.000 ent=4.81 white=0.008 axis=0.483  237ms  OK
phone4_ce   2d  votes=0 teal=0.000 ent=4.96 white=0.005 axis=0.489  201ms  OK
phone5_fb   2d  votes=0 teal=0.000 ent=5.02 white=0.006 axis=0.480  183ms  OK
phone6_e9   2d  votes=0 teal=0.000 ent=4.88 white=0.005 axis=0.459  177ms  OK
phone7_94   2d  votes=0 teal=0.000 ent=5.09 white=0.007 axis=0.471  190ms  OK
fail_r33    3d  votes=4 teal=0.451 ent=8.07 white=0.271 axis=0.273  218ms  OK
r33_board   3d  votes=3 teal=0.195 ent=7.01 white=0.457 axis=0.406  267ms  OK
fail_r33_s  3d  votes=4 teal=0.451 ent=8.08 white=0.270 axis=0.268  132ms  OK
wrong = 0
```

使用建议：

- 在活帧里连续 2–3 帧都判 `2d` 才允许进入四点标定，避免一帧偶发反光/弹窗造成误判。
- 一旦判 `3d`，UI 直接提示"检测到 3D 棋盘，本助手只支持 2D 棋盘"并停止走识别流程，不要拿 2D 识别器硬读。
- 如果将来出现青蓝色 2D 主题，F1 可能误投一票，但 F2/F3/F4 仍会 2D，votes 只有 1，不会误判；反之 3D 至少 3 票，阈值安全。

---

## 3. 四点标定完整流程

### 3.1 步骤

1. **截屏**：拿到整屏 RGBA 像素 `px`、尺寸 `w×h`（必须和用户点击坐标同一套坐标；若悬浮窗坐标是物理屏坐标而截图已按 DPI 缩放，先统一换算）。
2. **2D 判别**：跑 §2；非 `2d` 不往下走。
3. **用户点四角**：顺序固定 `[左上, 右上, 右下, 左下]`（即棋盘四个交叉点的外角，第 0 行第 0 列、第 0 行第 8 列、第 9 行第 8 列、第 9 行第 0 列）。
4. **几何体检**（便宜，先挡明显歪点）：
   - 4 点都有限且在 `[0,w)×[0,h)` 内；
   - `TL.x < TR.x`、`BL.x < BR.x`、`TL.y < BL.y`、`TR.y < BR.y`；
   - 四边形是凸的（相邻边叉积同号）；
   - 面积占画面 20%–95%；
   - 上/下边长度差、左/右边长度差 ≤ 较长边的 10%；
   - `cellW=(TR.x-TL.x)/8`，`cellH=(BL.y-TL.y)/9`（带斜边时用两条横/竖边均值），`cellW/cellH ∈ [0.75, 1.30]`。
   - 真实 `phone1_dc` 网格：`x0=78 dx=123.5 y0=735 dy=118.3`，四角 `[[78,735],[1066,735],[1066,1799.7],[78,1799.7]]`，`cellW/cellH = 123.5/118.3 = 1.044`，通过。
5. **`JJEngine.setCorners(corners)`**（`vendor/jjcheat/dist/engine.js:4379-4387`）：首次调用会 `new REC.BoardRecognizer({corners, enableLowConfRefine:true})`；之后调用只更新 `recognizer.corners`。
6. **`JJEngine.learnBoard(px, w, h)`**（`engine.js:4416`）：`sampleAll(px,w,h,true)` → `learnBackground(stats,[])` 学背景模型（写入 `recognizer.bgModel`）→ 颜色朝向判定 → `classify(stats)` 校验 → 返回 `{learned, warmThreshold, templateCount, verifyDiff, ok, ...}`。**不学模板**（`engine.js:4465-4470` 注释明确：模板是离线内置，`learnBoard` 只做校验）。
7. **体检**（见 3.2）：`classifyBoard` + `process`。不通过则 `skipLearning()` / 清状态让用户重点。
8. **持久化**（见 §4）：`exportState()` 写 SharedPreferences。

### 3.2 怎么验证标定对不对（实测数字）

**不要用 `learnBoard.ok` / `verifyDiff` 当标定正确性。** 实测 `phone1_dc` 用精确四点：

```text
learnBoard -> {"learned":1,"warmThreshold":0.4126984126984127,"templateCount":86,
               "verifyDiff":15,"ok":false,"isOpening":false,"flipped":0,"mySide":"red",
               "diffNormal":15,"diffFlipped":-1,"bottomRed":7,"bottomBlack":0,"topRed":0,"topBlack":7}
```

`phone1_dc` 是中局盘面，`verifyDiff` 是"识别结果 vs 标准开局 32 子"的差异，15 是正常值；`ok:false` 不代表标定失败。只有**开局帧**才能用 `verifyDiff ≤ 8` 做验收。真正通用的验证用下面三层：

| 闸门 | 调用 | 正确标准 | `phone1_dc` 精确四点实测 |
|---|---|---|---|
| G1 学习成功 | `learnBoard` | `learned === 1 && templateCount === 86`，`warmThreshold` 为有限数值 | `learned=1, templateCount=86, warmThreshold=0.4127` |
| G2 单帧分类 | `classifyBoard(px,w,h)`（`engine.js:4593-4619`） | `occupied ∈ [4,32]`，`valid === true`，`usable === true`，非零 `conf` 均值 ≥0.35 | `occupied=31, redN=15, blkN=16, valid=true, usable=true`, 31 格 `conf` 均值 **0.5131**，最小值 0.4128 |
| G3 端到端 | `process(px,w,h,{live:false})`（`engine.js:4727`） | `recognized===1 && codesValid===1 && fen 非空`，且 readback 90 格与期望 90/90（有真值时可查） | `recognized=1, codesValid=1`，90/90；FEN=`rnbakab2/9/1c2c1n2/p1p1p1p1p/9/6P2/P1r1P3P/1CN2CN2/9/R1BAKABR1 w - - 0 1` |

> 说明：`process` 的 FEN 兵种名（`n/b/a/c/...`）来自"颜色 + 合法性反推"，与真值文件只标颜色不同；验收看 `recognized/codesValid` 与 90 格红黑空判定。G2 中 `classifyBoard` 的 `usable=true` 只说明码型可用（`codesUsable`），不代表棋理合法（本帧 `valid=true` 已过 `validateCodes`）。G2 若 `valid=false`（例如 refine 后 occupied=32、valid=false）直接拒。

如果 G1–G3 任一不过：

- 若刚加载了持久化状态：清掉该状态（见 §4.4），退回冷启动再 `learnBoard` 试一次；
- 仍不过：不要保存这套四角，回到步骤 3 让用户重选四点（多半是手指点到棋子而非交叉点、悬浮窗挡住、或当前帧不是棋盘）。

### 3.3 refine 兜底（上游没有 `learnAndRefine`，自己写）

参考 `vendor/oxmaner/dist/engine.js:5106-5210` 的 fork 实现，但这里做成更严格的 **base vs refine 仲裁**：refine 只当候选，任何一项不过就 `setCorners(base)` + 重新 `learnBoard` 退回 base。

**前置补丁**：上游 `JJEngine` 没导出 `REC.refineGrid`，需要在 `engine.js` 的 `JJEngine` 对象里补一个包装（见 §4.2 同一处补丁）：

```js
refineCorners: function (pixels, w, h, iters) {
  return REC.refineGrid(pixels, w, h, session.corners, iters || 3);
},
```

`REC.refineGrid(pixels, w, h, corners, iterations)` 的签名见 `vendor/jjcheat/src/vision/recognizer.js:235`；`REC` 在 `engine.js:4208` 已经从闭包内 `__require('vision/recognizer')` 拿到，且 recognizer 模块导出表含 `refineGrid`（`engine.js:3940`）。

**可抄的完整仲裁函数（Node / WebView 均可用）**：

```js
// E: 打上 §4.2 补丁的 JJEngine；px: RGBA(Uint8ClampedArray|Uint8Array)；w,h: 截图像素尺寸
// baseCorners: 用户点的 4 角 [[x,y]x4]（顺序 [TL,TR,BR,BL]）
function calibrateWithRefine(E, px, w, h, baseCorners, opts) {
  opts = opts || {};
  var CELL_MIN = 40;      // 塌缩最小边长（px）
  var MIN_GAIN = 1;       // dRef 至少比 dBase 小 1
  var MIN_OCC = 4, MAX_OCC = 32, MIN_CONF = 0.35;

  function num(x) { return typeof x === 'number' && isFinite(x); }
  function sane(a, b, maxMove, minEdge) {
    if (!b || b.length !== 4) return false;
    for (var i = 0; i < 4; i++) {
      if (!b[i] || !num(b[i][0]) || !num(b[i][1])) return false;
      if (Math.abs(b[i][0] - a[i][0]) > maxMove || Math.abs(b[i][1] - a[i][1]) > maxMove) return false;
    }
    var wt = b[1][0] - b[0][0], wb = b[2][0] - b[3][0];
    var hl = b[3][1] - b[0][1], hr = b[2][1] - b[1][1];
    return wt > minEdge && wb > minEdge && hl > minEdge && hr > minEdge;
  }
  function measure() {
    var lb = E.learnBoard(px, w, h);
    var cb = E.classifyBoard(px, w, h);
    var cs = (cb && cb.conf) ? Array.prototype.slice.call(cb.conf).filter(function (v) { return v > 0; }) : [];
    var meanConf = cs.length ? cs.reduce(function (s, v) { return s + v; }, 0) / cs.length : 0;
    return {
      diff: lb.verifyDiff, learned: lb.learned, occupied: cb.occupied,
      valid: !!cb.valid, usable: !!cb.usable, meanConf: meanConf
    };
  }
  function gate(m) {
    return m.learned === 1 && m.occupied >= MIN_OCC && m.occupied <= MAX_OCC &&
           m.valid && m.usable && m.meanConf >= MIN_CONF;
  }
  function processOk() {
    var r = E.process(px, w, h, { live: false });
    return r && r.recognized === 1 && r.codesValid === 1 && !!r.fen;
  }
  function restore(c) {
    E.setCorners(c);
    var m = measure();
    return { corners: c, accepted: false, metrics: m, processOk: processOk() };
  }

  // 1) base
  E.setCorners(baseCorners);
  var baseM = measure();
  if (!gate(baseM) || !processOk()) {
    return { corners: baseCorners, accepted: false, reason: 'base_invalid', metrics: baseM };
  }

  // 2) refine 候选（全分辨率 3 轮；实测 phone1_dc 约 266ms）
  var ref = null;
  try { ref = E.refineCorners(px, w, h, 3); } catch (e) { ref = null; }
  var lim = Math.max(30, Math.round((baseCorners[1][0] - baseCorners[0][0]) / 8 * 0.45)); // ≈0.45 格
  if (!ref || !sane(baseCorners, ref, lim, CELL_MIN)) {
    return restore(baseCorners);
  }

  // 3) 在 ref 上重新学并测
  E.setCorners(ref);
  var refM = measure();
  var dBetter = refM.diff <= baseM.diff - MIN_GAIN;
  var confBetter = refM.meanConf >= baseM.meanConf;
  var accept = dBetter && confBetter && gate(refM) && processOk();

  if (!accept) {
    // 更差/不合法/端到端不过 → 退回 base（重新学一遍，避免 bgModel 停在 ref 上）
    return restore(baseCorners);
  }
  return { corners: ref, accepted: true, metrics: refM, baseMetrics: baseM };
}
```

**实测结果（phone1_dc）**：

| 场景 | dBase (`verifyDiff`) | dRef | base/ref 占子 | base/ref `valid` | base/ref meanConf | process | 仲裁 |
|---|---:|---:|---|---|---|---|---|
| 精确四点（用户真网格） | 15 | **38**（当前全分辨率 `refineCorners` 包装；`ref=[[103.7,737.2],[996.2,688.5],[1088.8,1766.1],[57,1762.5]]`） | 31 / **32** | true / false | 0.5131 / — | base `recognized=1 codesValid=1`；ref `recognized=0 codesValid=0 fen=""` | **拒绝，退回 base** |
| 之前半分辨率 refine 的同一精确四点 | 15 | 31 | 31 / 31 | true / true(usable) | 0.513 / 0.356 | ref 更差 | 拒绝，退回 base |

**更早一轮 `calibrate.js` 误差矩阵**（同一套 `dRef vs dBase` 思路；每格 `dBase/dRef`，全部最终 `final=base`）：

| 扰动 | dBase | dRef | 说明 |
|---|---:|---:|---|
| exact | 15 | 31 | 精确角也被 refine 改坏 |
| all +8 px | 30 | 31 | 更差 |
| bottom_y +25 | 23 | 29 | 更差 |
| BR_y +25 | 17 | 29 | 更差 |
| right_x −15 | 23 | 28 | 更差 |
| bottom_tilt（bl+25, br−15） | 21 | 27 | 更差 |
| all +5 | 24 | 28 | 更差 |
| all +15（旧矩阵里 accepted=1 的唯一样本） | 34 | 30 | `dRef<dBase` 且 conf 0.188→0.278，但 `process recognized=0 codesValid=0 fen=""`，**新加 G3 端到端闸门后拒绝** |

**结论**：

1. 对手动四角，refine 通常把精确角改坏（dRef 15→31/38），必须自带 `sane` + 位移限幅 + `dRef < dBase` + `confRef ≥ confBase` + `process` 闸门；任何一条不过就恢复 base `setCorners` 并**重新 learnBoard**（否则 `bgModel` 会残留在 ref 上）。
2. 不要用 `autoDetectBoard` 顶替用户点角：实测 `autoDetectBoard(phone1_dc)` 返回四角 y 偏 24–26 px（`[[75.26,709.38],[1068.12,709.38],[1068.12,1823.36],[75.26,1823.36]]`，真值 y=735/1799.7），`learnBoard verifyDiff=24`，`classifyBoard valid=true` 但码型错、`process recognized=0, codesValid=0`。`autoDetectBoardChecked` 还报 `ok=true, pieceCells=31, plausible=true`，极具误导性。
3. 正确路线 = **高精度四点 + G1/G2/G3 验证**；refine 仅当低风险兜底，不指望救明显歪掉的角。

---

## 4. 标定结果持久化

### 4.1 存什么 / 不存什么

上游 `JJEngine` **没有** `exportTemplates/importTemplates/save/load/exportState`（`vendor/jjcheat/dist/engine.js` 导出对象 4375-5135 无这些键）；`session` 是闭包私有。能持久化的只有四角与背景模型，需要一个小补丁（§4.2）。

| 数据 | 存不存 | 位置/格式 | 实测大小 | 理由 |
|---|---|---|---|---|
| 4 个角 | **存** | `corners: [[x,y],[x,y],[x,y],[x,y]]`，顺序 `[TL,TR,BR,BL]`，截图像素 | ~70 B | 恢复网格唯一必需 |
| 帧尺寸 `w,h` | **存** | 两个整数 | ~16 B | 旋转/分辨率/悬浮窗缩屏后旧角失效；加载时与当前帧不一致就丢弃重标 |
| 背景模型 `bgModel` | **存** | JSON 对象 21 字段（见下） | **455 B**（JSON 455–469 B） | 保存本机/本皮肤的光照阈值；启动恢复后不用再找一帧调用 `learnBoard` |
| 90 点网格 | **不存** | 由 4 角经 `recognizer.gridPoints()` 双线性重算（`recognizer.js:1071`） | 0 | 4 角唯一决定 90 点，重复存反而会与角不一致 |
| 棋子模板 | **不存** | 内置于 `dist/engine.js`（`templates.js`） | 0（若导出 JSON 则 **3,776,929 B**、86 个模板） | 两个新实例模板对象 sha1 同为 `e4d4412ed034581f8a6dd0237aa6e7b89a1a1107`；`learnBoard` 不学模板（`engine.js:4465-4470`），上游无导出接口也不需要 |
| 版本/校验 | **存** | `v:2`（schema 版本） | ~7 B | 升级字段或坏 JSON 时能识别并重标 |

`bgModel` 字段列表（21 个，来自 `engine.js` 内置 recognizer 的 `learnBackground`；`src/vision/recognizer.js:1517` 同构）：
`warmThreshold, meanWarm, meanRed, meanDark, meanL, stdL, meanBright, stdBright, meanRedRaw, stdRed, meanDarkRaw, stdDark, boardL, mad, hiTh, loTh, levelN, inkThOcc, boardInkMed, inkGap, inkOk`。

`phone1_dc` 精确四点实测 `learnBoard` 后的 `bgModel` 数值：

```json
{"warmThreshold":0.4126984126984127,"meanWarm":0.36762786746124343,"meanRed":0.0960906592782255,"meanDark":0.07297308478094854,"meanL":0,"stdL":1,"meanBright":0,"stdBright":1,"meanRedRaw":0.0960906592782255,"stdRed":0.01,"meanDarkRaw":0.07297308478094854,"stdDark":0.01,"boardL":187.72065769000676,"mad":15.26993986608258,"hiTh":233.5304772882545,"loTh":141.91083809175902,"levelN":90,"inkThOcc":0.13,"boardInkMed":0,"inkGap":0.2922088368388148,"inkOk":1}
```

> 说明：`learnTemplateFromOpening` 在 `src/vision/recognizer.js:1607` 存在，但 upstream `engine.js` 不调用它；`skipLearning`（`engine.js:4503-4511`）也只是把 `bgModel=null` 并重建内置模板，进一步证明模板是常量、不用持久化。另外 `recognizer.js:1001` 构造函数支持 `cfg.bgModel`，但 `engine.setCorners` 没传——补丁里把它接上即可。

### 4.2 engine.js 最小补丁（3 处；已在内存中编译实测）

> 当前 `vendor/jjcheat/dist/engine.js:3806` 的 `redTh` 已经是 `0.20`（源码 `src/vision/recognizer.js:2036` 也是 0.20）；若从干净上游重拉，先确认 `redTh: 0.012` 已改 `0.20`，否则 16 个黑子全被判红。下面补丁在内存 `Module._compile` 中验证通过，未改 vendor 文件。

**补丁 1**（`engine.js:4382`，`setCorners` 新建 recognizer 时注入已恢复的背景模型）：

```js
// 改前
session.recognizer = new REC.BoardRecognizer({ corners: corners, enableLowConfRefine: true });
// 改后
session.recognizer = new REC.BoardRecognizer({ corners: corners, enableLowConfRefine: true, bgModel: session.bgModel || null });
```

**补丁 2**（插在 `engine.js:4389` `reset` 之前，同一 JJEngine 对象里）：

```js
  /** 导出可落盘的标定态：4 角 + 背景模型；模板内置不导出 */
  exportState: function () {
    var r = session.recognizer;
    return {
      v: 2,
      corners: session.corners ? session.corners.map(function (p) { return [p[0], p[1]]; }) : null,
      bgModel: r && r.bgModel ? JSON.parse(JSON.stringify(r.bgModel)) : (session.bgModel || null)
    };
  },

  /** 导入标定态：先设四角，再把 bgModel 塞给 recognizer */
  importState: function (st) {
    if (!st || !st.corners || st.corners.length !== 4) return false;
    this.setCorners(st.corners);
    if (st.bgModel) {
      session.bgModel = st.bgModel;
      if (session.recognizer) session.recognizer.bgModel = JSON.parse(JSON.stringify(st.bgModel));
    }
    return true;
  },

  /** refine 候选（仅仲裁流程用；REC.refineGrid 在 engine.js:3940 已导出） */
  refineCorners: function (pixels, w, h, iters) {
    return REC.refineGrid(pixels, w, h, session.corners, iters || 3);
  },
```

**补丁 3**（可选但建议，`setCorners` 对已有 recognizer 时同步 bgModel，防止 session 与新 recognizer 不一致）：

```js
  } else {
    session.recognizer.corners = corners.map(function (p) { return [p[0], p[1]]; });
    if (session.bgModel) session.recognizer.bgModel = session.bgModel;   // 新增行
  }
```

Android 侧建议打成构建脚本（如 `tools/patch-engine-state.mjs`，按上面三个锚点字符串替换），对打进 APK 的 `engine.js` 副本在构建期打补丁；**不要运行时改 vendor 原文件**。若担心补丁锚点漂移，直接检查替换前后 `exportState/importState` 是否都为 `function` 并在失败时中止构建。

### 4.3 SharedPreferences 读写方案（Android / Kotlin）

上游引擎若在 WebView/JS 桥里跑，导出/导入都走 JSON 字符串：

```kotlin
// SharedPreferences 名沿用现有 "jj_vision"，但用新键 jj_calib_v2，避免与现有 Kotlin 端口的 "jj_corners"（8 float）/ "jj_templates.bin" 混格式
private const val PREF = "jj_vision"
private const val KEY_CALIB = "jj_calib_v2"
private const val KEY_CALIB_VER = 2

// 保存：json = JSON.stringify(JJEngine.exportState()) + 附加 frameW/frameH
fun saveCalibration(ctx: Context, stateJson: String) {
    val prefs = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    prefs.edit().putString(KEY_CALIB, stateJson).apply()
}

// 加载：校验版本/四角/帧尺寸 → importState → 用 classifyBoard 复验
fun loadCalibration(ctx: Context, currentW: Int, currentH: Int): JSONObject? {
    val raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_CALIB, null) ?: return null
    val o = try { JSONObject(raw) } catch (e: Exception) { return null }
    if (o.optInt("v") != KEY_CALIB_VER) return null
    if (o.optInt("frameW", -1) != currentW || o.optInt("frameH", -1) != currentH) return null // 分辨率/旋转变了 → 作废重标
    if (o.optJSONArray("corners")?.length() != 4) return null
    return o
}
```

JS 桥调用示例：

```js
// 保存前
const st = JJEngine.exportState();
st.frameW = w; st.frameH = h;
const json = JSON.stringify(st);          // 实测 531 字节（不含 frameW/H 时）；加帧尺寸约 560 B
// 加载
if (JSON.parse(json).v === 2) {
  if (!JJEngine.importState(st)) { /* 清状态，提示重标 */ }
}
```

**加载后复验**（防止旧数据/坏状态）：

1. `importState(st)` 返回 `true`；
2. 用当前任一帧 `classifyBoard(px,w,h)`：`occupied ∈ [4,32]`、`valid`、`usable`、`meanConf ≥ 0.35`；
3. 否则清掉 `jj_calib_v2`，当作未标定，引导用户重新四点标定；
4. 通过则**不需要**再调 `learnBoard`（`bgModel` 已在 recognizer 里），直接进入 `process` 识别循环；`learnBoard` 只在首次标定或用户主动重标时调用。

**`SharedPreferences` 里建议的最终 JSON 结构**：

```json
{
  "v": 2,
  "corners": [[78,735],[1066,735],[1066,1799.7],[78,1799.7]],
  "frameW": 1145,
  "frameH": 2560,
  "bgModel": { "warmThreshold": 0.4126984126984127, "hiTh": 233.5304772882545, "loTh": 141.91083809175902, "inkThOcc": 0.13, "...": "共 21 字段" }
}
```

不存 `grid`、不存 `templates`；`grid` 由 `JJEngine.gridPoints()`（`engine.js:5129`）/`recognizer.gridPoints()` 在运行时从 `corners` 双线性重算 90 个点，式子是 `bilinear(TL,TR,BR,BL, c/8, r/9)`（`src/vision/recognizer.js` 的 `gridPoints`）。若为了调试想缓存网格点，只当派生缓存，加载时用重算值覆盖，不要当权威数据。

### 4.4 恢复实测（内存补丁，不改 vendor）

用 `Module._compile` 在内存里给 `engine.js` 打上 §4.2 补丁，实测：

| 步骤 | 结果 |
|---|---|
| `learnBoard` 后 `exportState()` | JSON **531 字节**（其中 `bgModel` **455 字节**） |
| 新引擎 `importState({v:2, corners, bgModel})` | 返回 `true` |
| 随后 `reset()` + `process(px,w,h,{live:false})`，**不调 `learnBoard`** | `recognized=1`，`codesValid=1`，90 格与真值比对 **90/90**，FEN=`rnbakab2/9/1c2c1n2/p1p1p1p1p/9/6P2/P1r1P3P/1CN2CN2/9/R1BAKABR1 w - - 0 1` |
| `importState` 后 `learnBoard` 仍可正常工作 | `verifyDiff=15, ok=false`（中局正常），与未恢复一致 |
| 冷启动对照：新引擎只 `setCorners`、**不设 bgModel、不 learnBoard** 直接 `process` | 本张 `phone1_dc` 同样 `recognized=1, codesValid=1, 90/90` |
| 模板确定性 | 两个新实例模板对象 JSON sha1 都是 `e4d4412ed034581f8a6dd0237aa6e7b89a1a1107`，数量 86 |

> 诚实说明：对 `phone1_dc` 这张光照干净、默认阈值与学习阈值接近的图，冷启动也能 90/90；持久化 bgModel 的价值不是修这张图的冷启动，而是保存**你的设备/皮肤下 `learnBackground` 学到的 `hiTh/loTh/inkThOcc`**、省一次开局/残局帧的 `learnBoard`，并在暗光/别的皮肤上保持首次标定时的判定阈值。它只占 455 字节，没有理由不存。不存模板则是因为模板是内置常量、且导出体积 3.78 MB（比 SharedPreferences 适合的体积大三个数量级）。

---

## 5. 复跑与证据索引

```powershell
# 判别器（§2 代码存成 mode2d_classify.py 后）
& "C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/python/python.exe" `
  E:\system\Desktop\xq2\tools\tmp\emu\mode2d_classify.py `
  E:\system\Desktop\xq2\tools\tmp\emu\phone1_dc.png `
  E:\system\Desktop\xq2\tools\tmp\emu\fail_r33.png

# 端点（vendor 根目录）
& "C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/node/bin/node.exe" `
  vendor/probe-upstream-e2e.js tools/tmp/emu/phone1_dc.rgba 1145 2560 78 123.5 735 118.3 "BBBBBBB.. ......... .B..B.B.. B.B.B.B.B ......... ......R.. R.B.R...R .RR..RR.. ......... R.RRRRRR."
```

关键源码位置（只读）：

- `vendor/jjcheat/dist/engine.js:4379-4387` `setCorners`；`:4390` `reset`；`:4416-4500` `learnBoard`；`:4503-4511` `skipLearning`；`:4593-4619` `classifyBoard`；`:4700` `debugSample`；`:4727` `process`；`:4522` `autoDetectBoard`；`:4556-4583` `autoDetectBoardChecked`；`:4585-4590` `autoCalibrate`；`:5085` `analyzeTop`；`:5129` `gridPoints`；`:5138-5139` 导出。
- `vendor/jjcheat/src/vision/recognizer.js:235` `refineGrid`；`:1001` 构造器 `this.bgModel = cfg.bgModel || null`；`:1071` `gridPoints`；`:1311` `sampleAll`；`:1475-1532` `learnBackground`（写 `this.bgModel`）；`:1607` `learnTemplates`（engine 不调用）；`:1777-2090` `classifyByTemplate` / `classifyByColor`。
- `vendor/jjcheat/dist/engine.js:3940` 识别器模块导出表含 `refineGrid, refineByPieces, fitEvenLines, ...`（`src/vision/recognizer.js` 导出表在文件末尾）。
- `vendor/oxmaner/dist/engine.js:5075-5210` fork 的 `learnAndRefine`（参考，不直接用）。
- 现有 Kotlin 端口：`engine/src/main/kotlin/xq/vision/jj/JjEngine.kt:81` `setCorners`、`:137` `learnBoard`、`:183/:292` `forceRefineCells`、`:220` `classifyBoard`、`:274` `process`；`JjRecognizer.kt:35` `bgModel`、`:735` `learnBackground`、`:835` `calibrateBoardLevel`；`JjTypes.kt:37` `class JjBgModel`（21 个字段同构）；`app/src/main/java/com/xq/assist/JjVision.kt:18-22` 现有 SharedPreferences `"jj_vision"` / `"jj_corners"` / `"jj_templates.bin"`。**注意：现有 Kotlin 端口没有把 `bgModel` 落盘**（grep 仅引擎内部使用）；且 `app/build.gradle.kts` 没有 JS 运行时，上游 JS 路线要落地需另带 QuickJS/V8 或改用 Kotlin 端口（详见 `docs/B-ROUTE-ENGINE.md`）。
- `docs/B-ROUTE-ENGINE.md` 已实测：当前 APK 无 JS 引擎，`analyzeTop` 只能桌面离线用；本路线若采用，需先解决 JS 运行时接入与桥接。

---

## 6. 限制 / 未做

- 未改动 `vendor/`、`app/`、`engine/` 任何源码；`§4.2` 的补丁只在 Node 内存里 `Module._compile` 验证（已实跑 `exportState/importState/refineCorners`），没有写入 vendor。
- `mode2d_classify.py` 现有文件与 §2 内嵌版本思路相同；现有文件是原分辨率阈值（axis 0.42 / entropy 6.6），§2 采用固定高 1280（axis 0.36 / entropy 6.5）以消除缩放对 axis 的影响，10 张图实跑全对。
- `refine` 的完整 `learnAndRefine` 等价物（对齐开局 32 位模板、多尺度尝试等）未照抄 fork；这里只做上游缺的「refine 候选 vs base 仲裁」并实测必要闸门。现有 7 个误差场景里 refine 无一被接受（all+15 被端到端 `process` 拒掉），因此主路径仍是让用户点准四点。
- 3D 判别只用 `fail_r33.png` 一张 3D 素材（另含其裁图/降采样两张派生图）；没有第二款 3D 皮肤/第二台设备的 3D 图可测。阈值在这 1 张 3D 原图上余量很大，但上线前最好再补一两张不同 3D 场景验证。
- 持久化的 Android 端代码是调用示例，未在真机上跑（手机未连接，按要求没尝试 adb）；JavaScript 侧恢复/判别/refine 均为本机实跑数据。
