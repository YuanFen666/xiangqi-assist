# B-ROUTE-HARDENING：fork（oxmaner）比 upstream（jjcheat）多出来的硬化逐段评估

日期：2026-12-17（重测版，覆盖 2026-12-16 旧版）
对象：`vendor/jjcheat/src/vision/recognizer.js`（**当前 2171 行**） vs `vendor/oxmaner/src/vision/recognizer.js`（**2627 行**）。
当前差异：`diff --no-index` 共 837 行（+504 / −48），净 +456 行。简报里的「2046 行 / 581 行」是上一轮移植前的旧基线——**当前 upstream 已经吃进了 H1/H2/H3 + redTh 0.20**（`docs/B-KOTLIN-PORT.md:10` 也写明「2171 行，含 H1/H2/H3 + redTh 0.20 补丁」）。`vendor/jjcheat/dist/engine.js` 现在 `redTh` 也是 0.20（dist:3806），旧文档说的 `dist/engine.js:3717 redTh: 0.012` 已不存在；`vendor/probe-upstream-e2e.js` 因为还按 `0.012` 查找补丁点，现在会打印「没找到 redTh: 0.012, 中止」并 `exit(1)`，属于过期台架。

---

## 0. 结论（先看这一段）

- **现在不用移植任何一段。** 当前 upstream（已含 H1/H2/H3 + redTh 0.20）在 7 张 2D JJ 截图上，`classifyByColor`（学背景后，即实际使用的档 2）**7/7 全部 90/90**；fork 原样反而只有 **88~89/90**。把 fork 的 H4 在内存里关掉之后，fork 与当前 upstream 的 4 档成绩 **逐张完全一致**（见 §2）。也就是说：这 456 行里**没有任何一段在现有 7 图上给 fork 挣到分**，唯一还在起作用的 H4 是净负分。
- **H4（2.1.56 自适应墨迹兜底）禁止原样移植。** 它在 7 张图上给 35~65 个空格/张凭空造出墨迹（最高 inkR 0.234~0.260），导致档 1 多 8~34 个误报、档 2 多 1~2 个误报（phone1 是 r1c4、r8c4）。fork 关掉 H4 后档 1/档 2 与 upstream 完全持平。
- **H5（faceR）是死字段**（只写不读，全仓库没有消费者）；**H9（BOARD_PRIOR）没有任何实测证据**（未验证）；**H6（dark 阈值 72→100）** 改了 46~75/90 格的 `darkR`，但 7 张图的 `darkInkR` 与 4 档成绩 0 变化；**H7（findPipRect ROI）** 纯性能，2.24× 加速但一次只省约 8ms；**H8（alignGridToOpening）** 对「手动四角 ±20~30px 平移误差」这个它自称要修的主场景**直接短路不生效**（`already=true`），只有整体缩放类粗错位能救（3 张图 scale=0.88 分别 77→90、65→82、71→76），而且要动 bundle 管线 + Kotlin 移植，**暂不移植**。
- **反向差异**：upstream 的 `classifyByTemplate` 有 `strongInk` 分支（`UP:1855-1862`），fork 没有；这是 upstream 比 fork 好的地方，**保留 upstream 现状，不要回退**。
- **若将来必须为换皮肤/换光照做储备，按这个顺序**：① 先拿到真机失败帧再决定 H4（必须收紧触发条件后重测，不是原样移）→ ② 真机出现「无 bgModel / 纯颜色兜底」下黑子漏判时再移 H6（2 行常量）→ ③ 真机出现整体缩放类粗错位 + 开局锚盘时再重构 H8 → ④ H7 只在性能有诉求时顺手移。H5、H9 不移；`estimateGain` 的 ★2.1.96 注释不移（描述的是不存在的函数）。

---

## 1. 差异全景（当前 2171 vs 2627）

### 1.1 已经在当前 upstream 里的 fork 特性（不是差异，别重复移植）

| 特性 | 当前 upstream 位置 | 当前 fork 位置 | 说明 |
| --- | --- | --- | --- |
| `inkCoreR / redInkCoreR / darkInkCoreR` | `UP:1264-1266`，消费者 `UP:1378`、`UP:1830-1832` | `FK:1356-1358` | 已移植 |
| `devL` 背景亮度偏差模型 | `UP:2064-2068`，`calibrateBoardLevel` `UP:1540` | `FK:1663` 起 | 已移植 |
| `isRiverSq` 河带特殊判据 `redInkR>=0.06 \|\| darkInkR>=0.15 \|\| devL>0.25` | `UP:2062-2076` | `FK:2215` 附近 | 已移植（fork 只是把 0.06/0.15 提成局部变量 `RIVER_RED_OCC/RIVER_DARK_OCC`，逻辑相同） |
| `inkOtsuThreshold` / `inkThOcc` 墨迹占位阈值 | `UP:960`、`UP:2060-2061` | `FK:979`、`FK:2211-2212` | 已移植（仅注释不同） |
| `matchCell` 亮度预筛、`classifyByTemplate` 河带 `hasInk` | `UP` 对应函数 | `FK` 对应函数 | 已移植（仅注释/变量名不同） |
| `redTh: 0.20` | `UP:2036`；dist `3806` | fork 是 `0.012`（`FK:2188`） | 保持 upstream 的 0.20，别抄 fork 的 0.012 |

### 1.2 当前仍是 fork-only 的差异（逐段）

| 编号 | 函数 / 行号（UP / FK） | 内容与触发条件 | 能否独立移植 / 耦合 | 移植难度 + 预计行数 | 优先级 |
| --- | --- | --- | --- | --- | --- |
| **H4** | `sampleCell` 内的自适应墨迹兜底<br>UP：无（`sampleCell` 1113 起）<br>FK：1288–1343（注释 1290–1299，代码 1300–1343）；配套数组 FK:1140、1149–1151、1228–1230 | 触发：`wantPatch && patchL && n>0`，且整格绝对判据抓到的墨点 `absInk<8`，且 `hi>=190` 且 `contrast>=45`；用 `thr=lo+0.40*contrast` 对该格重新二值化，覆盖 `ink/redInk/darkInk/core*`；若 `mInk>n*0.55` 则清空。它想解决的是「象牙白盘面 L≈208、字一个墨点都抓不到 → matchCell 恒 0 → 整盘棋子全丢、verifyDiff=32」（来自 fork 注释，**本仓库 7 张图复现不到**，未独立验证） | 与 fork 其它改动无耦合，但需要 `patchL/patchRi/patchDi` 三个数组（两个采样循环里都要填）。可单独摘出，但**摘出即带毒** | 单函数，约 **66 行**（代码 44 + 数组 ~10 + 注释 ~12） | **禁止原样移植**（P0-no）。若将来有真机 `hi>=190 且 absInk=0` 的失败帧，改造触发条件后重测 |
| **H5** | `faceR` 白面检测<br>UP：无<br>FK：`face` 变量 1134、计数 1209 / 1277、返回 1351 | 在 `L>=186 && rb>20` 时统计 `faceN/face`，输出 `faceR`。**全仓库只有 FK:1351 与 dist 里 `faceR: face/denom` 本身，没有任何消费者** | 独立（但无用）；无耦合 | 纯常量/3 行 | **不移**（死字段） |
| **H6** | `sampleCell` 暗像素阈值<br>UP：1178、1240（`L<72`）<br>FK：1204、1274（`L<100`） | 把 `darkN++` / `dark++` 的亮度门限从 72 放宽到 100。只影响 `darkR`（`redR/darkR` 在 FK:1347-1348 返回）。fork 注释称真机黑子 `(88,78,65)=79.5`、`(112,79,69)=87` 会被 L<72 漏掉——**未验证** | 完全独立，纯字面量 | 纯常量，**2 行**（+3 行注释） | **P3 低**；仅在真机出现「无 bgModel 纯颜色兜底」且暗色棋子漏判时再移 |
| **H7** | `findPipRect` ROI 扫描<br>UP：2125–2146；调用 UP:1330<br>FK：2314–2396；调用 FK:1445 | 给 `findPipRect(pixels,w,h,pts)` 加第 4 参，用 `pts` 外接框 + `pad=max(24,(maxX-minX)/8*0.6)` 只扫棋盘附近找洋红浮窗。纯性能，不改变结果 | 独立；可选参数，不传 `pts` 行为同旧版 | 单函数，约 **25 行** + 调用点 1 行 | **P3 低**（性能优化，不是正确性） |
| **H8** | `alignGridToOpening`<br>UP：无<br>FK：2397–2619（函数体），导出 FK:2626；接线在 fork `tools/bundle.js:822-923`（`learnAndRefine`，调用 865–875，跳过 refineGrid 898） | 用「开局 32 子」分布对整帧做匹配滤波，反解网格。触发：需 `openingIdx>=24`、`emptyIdx>=40`；恒等网格 `occHit>=22` 直接判 `already=true` 返回（FK:2522）；采纳闸门 `score>idScore+150 && occHit>=18 && occHit>=idOccHit+6 && emptyHit<=14`（FK:2601-2604） | 函数本体只依赖 `bilinear`、`inkOtsuThreshold`（upstream 都有）和 `startPieceMap`（upstream tracker 也有）；**但上游 bundle 没有 `learnAndRefine` 这个 API**（只有 `learnBoard` UP:320、`autoDetectBoard` UP:426），要新接线；另外 Android 实际跑的是 Kotlin 移植版 `engine/src/main/kotlin/xq/vision/jj/JjRecognizer.kt`（无 `alignGridToOpening`），JS 层改了 app 也不会自动获得 | **需重构**：函数 ~227 行 + bundle 接线 ~25 行 + 可能 Kotlin 移植 ~200 行；每次调用 30~131ms | **P2 暂不移植**；仅当真机出现整体缩放/粗错位且是标准开局时再评估 |
| **H9** | `BOARD_PRIOR` 常量<br>UP：475–479<br>FK：491–495 | 初始搜索先验：UP `x0:0.065731, cw:0.108391, y0:0.277100, ch:0.048350`；FK `x0:0.0666, cw:0.1078, y0:0.2773, ch:0.0484`。只影响 `refineByPieces` 的起点 | 完全独立，纯常量 | 纯常量，**4 个数字** | **不移**（无证据；未验证差异影响） |
| **C** | 颜色常量 + `classifyByColor` 默认 `redTh`<br>FK：26–32、2188（`redTh:0.012`）<br>UP：2036（`redTh:0.20`，其余为内联字面量） | fork 把 `COLOR_INK_MIN=0.05, COLOR_DARK_MIN=0.20, COLOR_DARK_FACE=0.45, COLOR_RED_INK_MIN=0.01, COLOR_RED_INK_RATIO=0.30` 提成顶部常量；默认 `redTh` 0.012 只在旧 stats 没有 `inkR` 时走 `s.redR>redTh` 兜底。**fork 的 0.012 是已知 bug，不能抄** | 独立 | 纯常量 | **保持 upstream 0.20；不移 fork 的 0.012** |
| **注释类** | `estimateGain` 上方 ★2.1.96 注释 FK:1369–1394（函数体 1395–1419 与 upstream 1284–1311 相同）；`inkOtsuThreshold`（FK:979 / UP:960）、`learnBackground`、`calibrateBoardLevel`、`matchCell`、`classifyByTemplate` 的其余差异 | 纯注释/变量名；★2.1.96 注释描述的「真正的自动标定」**在 fork 里并不存在**（`estimateGain` 仍是旧的增益估计函数） | 不适用 | 0 行功能 | **不移**（误导性注释） |
| **反向** | `classifyByTemplate` 的 `strongInk`<br>UP：1855–1862；FK：约 2003–2009（无） | upstream 独有：`const strongInk = (inkR >= Math.max(0.18, inkTh * 1.5)); if (r.score < 0.10 && !strongInk) {...} if (r.score < 0.10 && strongInk) tplFail++;` | 不适用 | — | **保留 upstream** |

---

## 2. 实测证据（2026-12-17，7 张 2D 截图，未改任何源码）

方法：把两版 `recognizer.js` 读进内存用 `Module._compile` 编译（fork 变体只做字符串替换），每张图建 `new BoardRecognizer({ corners, enableLowConfRefine:false, cellRadiusRatio:0.30 })`，分别跑：
- 档 1：`sampleAll(..., true)` → `classifyByColor`（未学背景）
- 档 2：`learnBackground(stats, emptyIdx)` → `classifyByColor`（实际使用的档）
- 档 3：重新采样 → `learnBackground` → `learnTemplates` → `classifyByTemplate`
- 档 4：`classify()`

网格用 `tools/tmp/emu/gt7.json`：phone1/2/3/6 `[78,123.5,735,118.3]`；phone4/5/7 `[78,123.6,736.5,120.0]`。真值取 gt7.json 的 truth。

### 2.1 7 图 × 5 变体（格式：档1 / 档2 / 档3 / 档4，满分 90）

| 图 | UP（当前 2171 行版） | FK（原样） | FK_noH4 | FK_noH6 | FK_noH4_noH6 |
| --- | --- | --- | --- | --- | --- |
| phone1_dc | **90 / 90 / 70 / 70** | 77(fp13) / 88(fp2: r1c4,r8c4) / 69(fp1) / 69 | **90 / 90 / 70 / 70** | 同 FK | **90 / 90 / 70 / 70** |
| phone2_e2 | **90 / 90 / 73 / 73** | 82(fp8) / 89(fp1: r8c4) / 73 / 73 | **90 / 90 / 73 / 73** | 同 FK | **90 / 90 / 73 / 73** |
| phone3_db | **90 / 90 / 73 / 73** | 80(fp10) / 89(fp1: r8c4) / 73 / 73 | **90 / 90 / 73 / 73** | 同 FK | **90 / 90 / 73 / 73** |
| phone4_ce | **90 / 90 / 71 / 71** | 56(fp34) / 88(fp2: r1c4,r8c4) / 70(fp1) / 70 | **90 / 90 / 71 / 71** | 同 FK | **90 / 90 / 71 / 71** |
| phone5_fb | **90 / 90 / 71 / 71** | 58(fp32) / 88(fp2: r1c4,r8c4) / 70(fp1) / 70 | **90 / 90 / 71 / 71** | 同 FK | **90 / 90 / 71 / 71** |
| phone6_e9 | **90 / 90 / 71 / 71** | 81(fp9) / 88(fp2: r1c4,r8c4) / 70(fp1) / 70 | **90 / 90 / 71 / 71** | 同 FK | **90 / 90 / 71 / 71** |
| phone7_94 | **88(fp2) / 90 / 70 / 70** | 56(fp34) / 89(fp1: r8c4) / 70 / 70 | **88(fp2) / 90 / 70 / 70** | 同 FK | **88(fp2) / 90 / 70 / 70** |

要点：
- 当前 upstream 在 7 张图上学背景后 **7/7 满分**（phone7 档 1 的 2 个 fp 被 `learnBackground` 修掉，档 2 满分）。
- fork 原样在 7 张图档 2 全部低于 upstream（88~89），误报点就是 r1c4 / r8c4 这类「亮面 + 有对比度但没墨」的空格。
- **H4 关掉（FK_noH4）后，fork 与 UP 在全部 7 张图的 4 个档位完全一致，一格不差**。
- **H6 开/关（L<100 vs L<72）在 7 张图上 4 个档位成绩完全不变**（`FK_noH4` 与 `FK_noH4_noH6` 逐格一致）。

### 2.2 H4 的伤害面（逐格统计，FK vs FK_noH4）

| 图 | H4 改动过的空格数 | 改动过的有子格 | 空格上被抬到的最高 inkR |
| --- | --- | --- | --- |
| phone1_dc | 59 / 59 | 0 / 31 | 0.243 |
| phone2_e2 | 62 / 63 | 0 / 27 | 0.260 |
| phone3_db | 65 / 68 | 0 / 22 | 0.260 |
| phone4_ce | 37 / 58 | 0 / 32 | 0.234 |
| phone5_fb | 36 / 58 | 0 / 32 | 0.234 |
| phone6_e9 | 58 / 58 | 0 / 32 | 0.242 |
| phone7_94 | 35 / 58 | 0 / 32 | 0.234 |

机制（phone1_dc 复跑 `tools/tmp/harden/diag-phone1.js` 同款逻辑）：
- H4 关闭时 fork 学背景后 `inkThOcc=0.1957`，所有空格 inkR 都在阈值下，档 2 为 90/90。
- H4 开启时，空格的假墨把 `inkThOcc` 抬到 0.1957，而 r1c4 的 inkR=0.238、r8c4 的 inkR=0.243 仍高过它 → 两个误报（fork 档 2 = 88/90）。
- H4 只命中空格、不命中任何有子格（0/22~0/32），说明它的触发条件（`hi>=190 && contrast>=45`）在亮底棋盘上对空格几乎是恒真，兜底变成了「给空格造字」。

### 2.3 H6 的实际影响（FK_noH4 vs FK_noH4_noH6）

- `darkR` 有变化：phone1 46/90 格、phone2 56/90、phone3 52/90、phone4 73/90、phone5 74/90、phone6 51/90、phone7 75/90，最大差 0.087~0.183。
- 但 `darkInkR` 变化 **0/90（7 张图全部）**，4 档识别成绩 0 变化。
- 原因：当前主路径（`lvOK` 为真，即学过背景）里 `classifyByColor` 只用 `inkR / redInkR / darkInkR / devL`（`UP:2071-2078`），`darkR` 只在没有背景模型的旧路径 `occupied = (warmR>=warmTh || darkR>=darkFace) && (...)`（`UP:2080-2081`）和旧 stats 的 `redR>redTh` 兜底（`UP:2087`）里被读。fork 注释说的「真机黑子 L=79.5/87 被 L<72 漏掉」属于 `darkR` 通道失效，**本仓库 7 张图没有这种画面，未独立验证**。

### 2.4 H5 faceR：死字段

- `faceR` 在 fork 全仓库只出现在 `vendor/oxmaner/src/vision/recognizer.js:1351`（写入返回值）和 `vendor/oxmaner/dist/engine.js:2230`（打包后的同一行）；没有任何读取方。上游无此字段。
- 结论：移植它不会改变任何行为。

### 2.5 H7 findPipRect：纯性能

phone1_dc（1145×2560，30 次循环）：
- 无 pts（upstream 版）：429.4ms，14.31ms/次
- 带 pts（fork 版）：191.3ms，6.38ms/次
- 两次返回值完全一致（都是 `null`，这张图没有浮窗）

即 2.24× 加速，每次省约 8ms；对单帧识别总耗时不是主要矛盾。`findPipRect` 在 `sampleAll` 里每帧调一次（`UP:1330` / `FK:1445`）。

### 2.6 H8 alignGridToOpening：对 ±20~30px 平移短路，只救整体缩放类粗错位

用 fork 的 `alignGridToOpening(pixels,w,h,corners,op,em)`（`op`/`em` 来自 `tracker.startPieceMap()`，32 子 / 58 空）在 3 张图上跑：

| 图 | 四角输入 | 结果 | 耗时 | 识别（关 H4） |
| --- | --- | --- | --- | --- |
| phone1_dc | 真值四角 | `accepted=false already=true occ=25/25 empty=6/6 evals=1` | 109ms | 90 |
| phone1_dc | 整体平移 +20,+20 | `already=true occ=25/25`（不动四角） | 130ms | 90 |
| phone1_dc | 整体平移 −30,+15 | `already=true occ=25/25` | 42ms | 90 |
| phone1_dc | 底边右移 +25（梯形） | `already=true occ=25/25` | 41ms | 90 |
| phone1_dc | 整体缩放 0.88 | `accepted=true occ=25/13 empty=6/9 score=710.5 id=143.0 evals=145`，cornerΔ=45/29/15/17 | 43ms | **77 → 90** |
| phone1_dc | 平移 +45,+45 | `null` | 111ms | 89（救不回） |
| phone1_dc | 平移 +60,+60 | `null` | 46ms | 62（救不回） |
| phone1_dc | 缩放 1.12 | `null` | 38ms | 81（救不回） |
| phone4_ce | 整体缩放 0.88 | `accepted=true occ=29/13 evals=159`，cornerΔ=51/4/21/15 | 84ms | **65 → 82** |
| phone4_ce | 平移 +20,+20 / −30,+15 / 梯形 +25 | `already=true occ=29/29` | 72 / 37 / 30ms | 79 / 76 / 87（不动） |
| phone7_94 | 整体缩放 0.88 | `accepted=true occ=21/10 evals=149`，cornerΔ=19/25/39/142 | 131ms | **71 → 76** |
| phone7_94 | 平移 +20,+20 / −30,+15 / 梯形 +25 | `already=true occ=24/24` | 88 / 75 / 48ms | 77 / 74 / 84（不动） |

关键发现：
1. **它修不了自己注释里写的主场景（手动四点 ±30px 误差）**：`shift+20,+20`、`shift-30,+15`、底边 +25 的梯形，恒等网格下 `occHit` 都还有 24~29/32，命中 FK:2522 的 `if (idr.occHit >= 22) return already` 直接退出，一个像素都不调。注释里的「±30px 手指误差」场景在这个闸门下根本不会进入搜索。
2. **平移超过约 45px 反而返回 `null`**：四角被推出图像边界，`probeL` 在 `x0<0 || x1>roiW-1` 时返回 −1，`evalCorners` 直接作废（如 phone1 shift+45,+45 → `null`，此时识别已掉到 89/90）。
3. **只有整体缩放 0.88 这类「恒等网格命中 <22」的粗错位会被救**，且救回来后的四角不一定贴着真网格（phone7 cornerΔ 最大 142px，成绩只从 71 到 76）。3 张图里 2 张提升明显（+13、+17），1 张提升有限（+5）。
4. **成本**：即使 `already=true` 也要建积分图并跑 1 次 `evalCorners`，每帧/每次 learnBoard 40~130ms；真正采纳时 `evals=145~159`（每图约 40~131ms）。
5. **接线耦合**：fork 是在 `learnAndRefine`（`vendor/oxmaner/tools/bundle.js:822`）里先调用 align（865–875），采纳后跳过 `refineGrid`（898）；当前 upstream bundle 没有 `learnAndRefine`，只有 `learnBoard`（`UP:320`）和 `autoDetectBoard`（`UP:426`）。Android 实际调用的是 Kotlin 移植 `engine/src/main/kotlin/xq/vision/jj/JjEngine.kt:137` 的 `learnBoard`，Kotlin 版 `JjRecognizer.kt` 里没有 `alignGridToOpening`。所以移植 H8 = JS 识别器 227 行 + JS bundle 接线 + Kotlin 移植三处，不能「只摘一个函数」。

### 2.7 H9 BOARD_PRIOR / 其它

- `BOARD_PRIOR` 两版 4 个数字略有差异（UP:475-479 vs FK:491-495），只影响 `refineByPieces` 的初始搜索点。本轮没有构造出「因这 4 个数字导致结果不同」的帧，**未验证**，不建议动。
- `estimateGain`（FK:1395-1419 / UP:1284-1311）函数体完全相同；fork 只是在其上方贴了一段 ★2.1.96「真正的自动标定」注释（FK:1369-1394），描述的方法在 fork 代码里不存在（`sampleCell` 后直接就是 `estimateGain` 旧实现）。纯噪音注释，不移植。
- upstream `classifyByTemplate` 的 `strongInk`（`UP:1855-1862`）是 upstream 比 fork 多出来的保护：模板分 <0.10 但有强墨迹时不清空为空格、计 `tplFail`。fork 没有这段。保持 upstream，不要为了「对齐 fork」把它删掉。

---

## 3. 优先级排序（若要为未来皮肤/光照做储备）

1. **P0（现在不做）**：不移植任何 fork-only 段。当前 upstream 在 7 张 2D 图上档 2 全部 90/90；fork 456 行净增量为负。
2. **P1（先有真机失败帧才做）**：H4。触发条件 `hi>=190 && contrast>=45 && absInk<8` 在亮底棋盘上对空格近乎恒真（35~65/张），必须先收紧（例如同时要求该格 `warmR` 或 `face` 已显示有子 / 要求重新二值化后的墨迹集中在内圈 `core` / 把 `mInk` 上限从 0.55 降到更小并排除均匀亮面），再在 7 图上回归到 0 新增误报，才考虑移植。当前形态**禁止**。
3. **P2（有证据再做）**：H6。2 行常量，但只在 `lvOK=false` 的旧路径有意义；先找到一张 `darkR` 通道失效、`darkInkR` 也抓不到黑子的真机帧，再移。
4. **P2（需重构）**：H8。只在真机出现整体缩放/粗错位、且开局锚盘可用时再考虑；需同时改 JS recognizer + bundle 管线 + Kotlin 移植，且要重写 `occHit>=22` 的短路闸门（否则 ±20~30px 主场景不生效）。
5. **P3（可选性能）**：H7，约 25 行，2.24× 加速（14.31→6.38ms/次），无正确性风险。
6. **不移**：H5（死字段）、H9（无证据）、fork 的 `redTh:0.012`（已知 bug）、`estimateGain` ★2.1.96 注释（不存在的方法）、各函数纯注释差异。

---

## 4. 复跑方式（本次用过的临时脚本，均在 `%TEMP%`，未写入仓库）

- 7 图 × 5 变体对照：`%TEMP%\harden2_bench.js`（把两版 recognizer 读入内存，fork 变体用 `code.split(a).join(b)` 关闭 H4 `if (wantPatch && patchL && n > 0) {` → `if (false && ...)`，H6 `if (L < 100) darkN++;` → `L < 72` 等，再用 `new Module(...)._compile`）。
- H8 行为：`%TEMP%\harden2_align.js`、`%TEMP%\harden2_align2.js`（真四角 / 平移 / 缩放 / 梯形输入，输出 accepted/already/occHit/evals 与关 H4 后的 90 格命中数）。
- H6 darkR：`%TEMP%\harden2_h6.js`。
- 旧台架 `tools/tmp/harden/diag-phone1.js` 仍可用，但第 86 行 `trk.startPieceMap()` 会抛 `TypeError: trk.startPieceMap is not a function`（tracker 导出的是函数不是方法）；档 1~4 输出在崩之前已打印。
- 现成 `vendor/probe-upstream-e2e.js` 因按旧 `redTh: 0.012` 查找补丁点，当前 dist 已无该字符串，会 `exit(1)`；要跑 e2e 需先把脚本里的补丁检测去掉或改成可选。

---

## 5. 一句话给决策者

**现在不用移植。** 当前 upstream（2171 行，含 H1/H2/H3 + redTh 0.20）在 7 张图上档 2 已 7/7 满分；fork 多出来的 456 行里，H4 是唯一在 7 图上实际生效的改动，而它给 35~65 个空格/张造假墨、把 90/90 拉低到 88~89/90，关掉后 fork 与 upstream 逐格一致。其余段要么是死字段（H5）、无影响（H6 在 7 图 0 变化、H9 未验证）、纯性能（H7），要么对自称的主场景短路（H8）。若以后换皮肤/换光照，先拿真机失败帧，再按「收紧后的 H4 → H6 → H8」顺序评估。
