# B 路线交接文档：借 jjcheat 识别架构重做 xq2

> **总纲（2026-12-10 13:10 主人拍板）：一切测试和结论以手机真机是否可行为准，模拟器结果不能当结论。**
> 活例子：Pikafish 曾因模拟器「进程秒退」被误判不可用，真机 `live_r23_base.log:636-670` 实测
> uciok/readyok/37 条 bestmove/0 次退回自研引擎 —— 真机完全可用，不替换。


> 写于 2026-12-09。目标读者：接手的新对话。
> 主人拍板：**走 B 路线（借 jjcheat 的识别架构），C 路线（修 xq2 现有模板匹配）作为后备；只要手机端能跑。**
> 本轮**只做准备工作，没有改 xq2 的实现**。下面全是实测结论，每条都能复现。

---

## 0. 一句话结论

**B 路线可行，且已经用真机截图证到 90/90 全对。**

**⭐ 用上游 `vendor/jjcheat/`，改一行 `redTh: 0.012` → `0.20` 即可**（见 2.3）。
端到端走 `setCorners → learnBoard → process`，phone1_dc 上 **90/90、FEN 十行全对**，
**而且它自带 JS 搜索引擎**（`analyzeTop` depth 9 / 147 万节点 / 663ms，带中文记谱和胜率），
可以不依赖 Pikafish（更正：真机实测 Pikafish 完全可用、保留，JS 搜索只当可选补充/兜底，见 §10.0）。

**fork `vendor/oxmaner/` 降级为补丁来源** —— 它在同一张图上只有 84/90，
而且**拒输出 FEN**（`recognized=0 / fen="" / skipReason=illegal`，`currentFen()` 回退到开局），
因为它的 `process` 要求从开局锚盘追合法走法，冷喂一张中局帧会被判「illegal」。
只借它多出来的 581 行硬化（河带特殊处理 / `devL` / `face` / `alignGridToOpening`）。

**但有一个前置条件必须先解决：JJ象棋有 3D 模式，3D 画面下 2D 网格识别必然全错。**
（见第 3 节，这是本轮最重要的发现。）

**⚠ 本文档在 2026-12-09 21:40 更正过一次**：先前写「必须用 Oxmaner 版，上游有红黑判反 bug」，
实测证明**那个 bug 就是一个数**，改掉后上游反超。所有更正点都标了 ⚠ 并保留原话，方便回溯。

---

## 1. 现状：xq2 现在卡在哪

### 1.1 已经能用的部分（不要动）

| 能力 | 状态 | 证据 |
| --- | --- | --- |
| 无障碍抓屏 | 可用 | 真机 7/7 用例通过 |
| 计时牌 OCR（`mm:ss`） | 可用 | 离线 14/14 读数正确 |
| 头像倒计时环判定 | 可用 | 离线 7/7、ClockJudge 自检 12/12 |
| 浮窗（3.2 A 方案：棋盘下方横条） | 可用 | 模拟器 / 真机 `--panel on` 各 7/7 |
| 落子点击坐标换算 | 未验 | 见 6.3 |

### 1.2 坏掉的部分

**棋盘识别（`engine/src/main/kotlin/xq/vision/BoardVision.kt`）在真机 2D 棋盘上也不准。**

实测（`tools/tmp/emu/phone1_dc.png`，1145x2560，真 2D 棋盘，31 子中局）：

```
java -Dfile.encoding=UTF-8 -cp "pc/build/classes/kotlin/main;engine/build/classes/kotlin/main;\
E:/system/Desktop/xq-tools/gradle-home/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/1.9.23/\
dbaadea1f5e68f790d242a91a38355a83ec38747/kotlin-stdlib-1.9.23.jar" \
  xq.pc.VisionMainKt tools/tmp/emu/phone1_dc.png app/src/main/assets/tpl/pieces.bin dump
→ # 11 64.0 60.0     ← 只找到 11 个子（真值 31 个）
```

同一张图 jjcheat 读出 31 个全对。**xq2 的识别器不是「差一点」，是差一个量级。**

真机上更糟：r33 加了网格合理性闸门后，原生 1240x2772 上定位直接失败：

```
AutoTap 识别开始 1240x2772
AutoTap 识别进行中 6001ms 阶段= 定位= 轨迹[入=33MB 灰度=46MB 红度=59MB locate=112MB]
AutoTap 识别进行中 12001ms … 圆盘晶格=99MB
AutoTap 识别结束 16517ms
AutoTap 读屏失败（没找到棋盘）：定位= 原因=投影网格不方（dx=480 dy=2160）被筛掉；
        圆盘晶格 inl=10/53 不够（<16）且没比投影好
```

**16.5 秒全花在定位层，一无所获。**

### 1.3 r33 已落地但没解决问题的改动（了解即可，别重复）

`tools/tmp/emu/patch_r33.py`（备份 `.bak-r33`）：

1. `BoardVision.locate()`（`BoardVision.kt:246`）开头加 `checkCancel()`，在 `boxMean` 之前 —— 原来第一次检查在整图均值滤波之后，25 秒预算形同虚设。
2. `AutoReader.kt` 新增 `gridPlausible(g, w, h)`：`xs.size==9 && ys.size==10`、单调递增、全在屏内、`|dx-dy| ≤ max(dx,dy)*0.10`、`dx ∈ [w/16, w/5]`、`dy ∈ [h/22, h/5]`。三处接闸：像素未变快路径、识别结果在 `updateClocks` 之前、交叉点差小时的日志分流。
3. ⚠ **`dy` 下界 `h/22` 太紧**：原生 1240x2772 上真棋盘 `dy≈114`，而 `2772/22=126`，会误拒。**要放宽到 `h/30`。**

**为什么这些没用**：`gridPlausible` 只是「筛掉坏网格」，而 `BoardVision` 自己的 `sane()` 早就筛掉了。
真正的问题是**定位器根本找不到网格**，闸门再严也只是把「读错」变成「不读」。

---

## 2. jjcheat 是什么，为什么值得借

### 2.1 核心算法（README 原话：「它不认字」）

1. **开局固定**，32 子位置是死数
2. 每步拿「上一局面」枚举**全部合法走法**（约 40 步）
3. 每个候选走法模拟走完，压成 **「空 / 红子 / 黑子」三分类图**
4. 跟屏幕像素的三分类图逐格比对，**差异格数为 0（实为 ≤3）的那一步就是真实走法**

**兵种身份全部由规则反推**（马走日、象走田、炮要隔子）；
两个同兵种都能走到同一格时，起点格「变空」的差异自动排除另一个。

⇒ **识别只需要分清「空 / 红 / 黑」三类，不需要认字。** 这是整个架构的杠杆点，
也是 xq2 现在完全没利用的地方（xq2 在做 14 类模板匹配）。

### 2.2 两个仓库已下载到 `vendor/`

`git clone` 两个仓库都失败（`fatal: early EOF` / `fetch-pack: unexpected disconnect while reading sideband packet`），
改用 `curl raw.githubusercontent.com` 逐文件下载成功。

| 路径 | 来源 | 说明 |
| --- | --- | --- |
| `E:\system\Desktop\xq2\vendor\jjcheat\` | 上游 `lichengyang51/jjcheat`，128 commits | ⭐ **用这个**（改一行 `redTh` 即可，见 2.3） |
| `E:\system\Desktop\xq2\vendor\oxmaner\` | fork，190 commits | **降级为补丁来源**：只借它多出来的 581 行硬化 |

> **⚠ 本节结论在 2026-12-09 21:40 被实测推翻并更正。** 先前写的「必须用 Oxmaner 版，上游有红黑判反 bug」
> **只对了一半**：上游确实有 bug，但**那个 bug 就是一个数（`redTh: 0.012`）**，
> 改掉之后上游在这张图上 **90/90 全对**，而 Oxmaner 只有 84/90 **且拒输出 FEN**。
> 完整实测见 2.3 / 4.7。

### 2.3 ⭐ 上游的「红黑判反」bug 精确位置与修法

`vendor/jjcheat/src/vision/recognizer.js` 与 **`vendor/jjcheat/dist/engine.js:3717`**：

```js
redTh: 0.012,
...
grid[sq] = (s.redR > o.redTh) ? RED_PC : BLK_PC;   // jjcheat/dist/engine.js:3732
```

phone1_dc 有子格的 `redR` 实测：

| | `redR` 范围 |
| --- | --- |
| 黑子（16 个） | 0.0171 ~ **0.0599** |
| 红子（15 个） | **0.4292** ~ 0.5890 |

黑子最小值 **0.0171 > 门槛 0.012** ⇒ **16 个黑子全部被判成红子**。
不是「判反」，是**门槛低了一个数量级**。Oxmaner 的注释说「`redR` 判据会把木色背景里的偏红像素算成红」，
方向对但归因错了 —— 真因是这个硬编码门槛。

**修法：`redTh: 0.012` → `redTh: 0.20`。** 阈值扫描（`vendor/probe-redth.js`，不改源码，
`classifyByColor(stats, {redTh})` 本来就接受覆盖）：

| redTh | 对/90 | 假阳 | 假阴 | 颜色错 |
| --- | --- | --- | --- | --- |
| 0.012（原值） | 72 | 2 | 0 | **16** |
| 0.020 | 73 | 2 | 0 | 15 |
| 0.050 | 83 | 2 | 0 | 5 |
| **0.08 / 0.10 / 0.15 / 0.20 / 0.25 / 0.30 / 0.40** | **88** | 2 | 0 | **0** |

**0.08 ~ 0.40 整段都是 88/90**，区间宽到随便挑。`warmTh` 扫描（0.4127 ~ 0.75）全部 88/90，不敏感。

**7 图稳健性**（`vendor/probe-redr-gap.js`，`redR` 排序后相邻最大跳变）：

| 图 | 最大跳变 | 建议 redTh | 倍数 |
| --- | --- | --- | --- |
| phone1_dc | 0.0599 → 0.4292 | 0.2446 | 7.2x |
| phone2_e2 | 0.0786 → 0.4384 | 0.2585 | 5.6x |
| phone3_db | 0.0867 → 0.4322 | 0.2595 | 5.0x |
| phone6_e9 | 0.0248 → 0.4430 | 0.2339 | 17.8x |
| phone4_ce / phone5_fb / phone7_94 | — | — | **n=90，网格对不上，数字无意义** |

分界下界一律 **≤ 0.087**、上界一律 **≥ 0.43** ⇒ **`redTh = 0.20` 通用，最小余量 2.3 倍**。
（phone4/5/7 用 phone1 的 `78/123.5/735/118.3` 时 90 格全被判有子，得各自量网格。）

### 2.4 两个 vendor 的实际差异（逐项量过）

| | upstream `jjcheat/` | fork `oxmaner/` |
| --- | --- | --- |
| `recognizer.js` | 2046 行 | **2627 行**（多 581 行硬化） |
| `src/cst/` | `constants.js`(153) + `position.js`(484) + `notation.js`(74) + **`eval.js`(247) + `search.js`(561)** | 只有前 3 个，**删了 eval/search** |
| `dist/engine.js` | **247,885 字节 / 9 模块 / 23 导出**（2026-10-30T10:54:04） | 320,991 字节 / 7 模块 / 16 导出（version 2.1.0） |
| 搜索引擎 | **JS 自带**（`analyzeTop` / `analyzeFen`） | 无（iOS 用 `ios/tweak/Engine/libpikafish.a`） |
| 独有文件 | `README.md`、`tools/test-bundle.js` | `src/app/board.js`(590)、`HANDOFF.md`、`alignGridToOpening`、三套测试 + `xq-try.js`/`xq-verify.js` |

upstream `dist/engine.js` 的 23 个导出：
`version, C, setCorners, reset, learnBoard, skipLearning, autoDetectBoard, autoDetectDebug,
autoDetectBoardChecked, autoCalibrate, classifyBoard, debugCell, isLegalMove, moveInfo,
setScoreMode, debugSample, process, analyzeTop, analyzeFen, currentFen, forceSetFen, fenToGrid, gridPoints`

**upstream 搜索引擎实测可用**（`analyzeTop(fen, 3)`）：
```json
{"bestmove":"c9e7","score":-172,"depth":9,"nodes":1473883,"ms":663,
 "rows":[{"move":"f7f6","chinese":"炮四进一","score":722,"winrate":0.9846,"depth":6},
         {"move":"i6i5","chinese":"兵一进一","score":662, ...}, ...]}
```
**663ms / depth 9 / 147 万节点 / 带中文记谱与胜率** ⇒ **走 upstream 可以不依赖 Pikafish（更正：真机实测 Pikafish 完全可用、保留，JS 搜索只当可选补充/兜底，见 §10.0），一个 JS 文件搞定识别 + 搜索。**

**Oxmaner 那 581 行硬化的具体内容**（唯一值得继续参考它的理由）：
`isRiverSq` 河带特殊处理（`RIVER_RED_OCC=0.06` / `RIVER_DARK_OCC=0.15`，来自 2026-11-22 真机实测）、
`devL` 背景亮度偏差模型、`face` 白面检测（`L>=186 && rb>20`）、`alignGridToOpening`、
`inkCoreR / redInkCoreR / darkInkCoreR`。
**这张图上没吃亏，但换棋盘皮肤/光照可能吃亏。**

### 2.5 文件清单（两个 vendor 都已 `node require` 可加载）

**`vendor/jjcheat/`（⭐ 首选）**：

```
README.md                               上游说明
dist/engine.js             247885 字节   ★★ 自包含单文件 bundle（9 模块，自带 __require shim）
src/vision/recognizer.js     2046 行     识别器（核心）
src/vision/tracker.js         229 行     走子追踪（三分类 diff 匹配）
src/vision/templates.js       128 行     65KB 内嵌模板数据
src/cst/constants.js          153 行
src/cst/position.js           484 行     局面 + 走法生成 + Zobrist
src/cst/notation.js            74 行     中文记谱
src/cst/eval.js               247 行     ★ 局面评估（fork 删了）
src/cst/search.js             561 行     ★ 搜索引擎（fork 删了）
tools/bundle.js                          打包器
tools/test-bundle.js                     自带测试
```

**`vendor/oxmaner/`（补丁来源）**：

```
HANDOFF.md                    5919 字节   ★ fork 作者的交接说明，先读这个
dist/engine.js             320991 字节   自包含单文件 bundle（7 模块）
src/vision/recognizer.js     2627 行     识别器（多 581 行硬化）
src/vision/tracker.js         229 行
src/vision/templates.js       128 行
src/cst/constants.js          160 行
src/cst/position.js           484 行
src/cst/notation.js            74 行
src/app/board.js              590 行     盘面状态 / FEN 互转 / 合法性
tools/bundle.js             89069 字节
tools/diag-vision.js         1968 字节   识别诊断用法范例
tools/diag-e2e.js            2039 字节
tools/test-enum.js           3340 字节   ★ 自带测试
tools/test-enum2.js          4979 字节   ★ 自带测试
tools/test-catchup.js        3583 字节   ★ 自带测试（追赶能力）
tools/check-syntax.sh        6862 字节
tools/gen-engine-c.py        2248 字节
tools/xq-try.js                          我写的台架
tools/xq-verify.js                       我写的台架（给真值）
```

> 仓库地址：上游 `https://github.com/lichengyang51/jjcheat`，fork `https://github.com/Oxmaner/jjcheat.git`（`HANDOFF.md:96`），分支都是 `main`。
> `git clone` 都会失败（`fatal: early EOF`），用 `curl raw.githubusercontent.com` 逐文件下。


**fork 自带测试全绿**（我实跑过）：

```
node tools/test-enum.js     → ===== 7 通过 / 0 失败 =====
node tools/test-enum2.js    → ===== 13 通过 / 0 失败 =====
node tools/test-catchup.js  → 连续追上 3/3 步 ✓ 追赶能力成立
```

其中 `test-enum.js` 用例 4（黑方走子）实测输出
`{"move":1152,"sig":0,"noise":0,"candidates":1,"diff":2}` ——
**`diff:2` 直接证明「2 个常驻 artifact」在容差内**，和我在 4.4 的推断一致。

### 2.6 ⭐ `dist/engine.js`：真正该嵌进手机的东西

**这是本轮第二个重要发现。** `dist/engine.js` 是**自包含单文件 bundle**（自带 `__require` / `__resolve`
模块 shim，文件里的 `require(` 全在 shim 内，不是真 Node require），
头部注释写明目标运行环境 **iOS JavaScriptCore / Node / 浏览器**。

**⭐ 现在首选 `vendor/jjcheat/dist/engine.js`（247,885 字节 / 9 模块 / 23 导出）**，
不是 Oxmaner 的 320,991 字节 / 7 模块 / 16 导出。原因是它**多带一个搜索引擎**（`analyzeTop` / `analyzeFen`），
而且 `process` 在中局帧上能直接出 FEN（Oxmaner 的会拒输出，见 4.7）。

```js
const E = require('./vendor/jjcheat/dist/engine.js');
// 23 导出：version, C, setCorners, reset, learnBoard, skipLearning,
//   autoDetectBoard, autoDetectDebug, autoDetectBoardChecked, autoCalibrate,
//   classifyBoard, debugCell, isLegalMove, moveInfo, setScoreMode, debugSample,
//   process, analyzeTop, analyzeFen, currentFen, forceSetFen, fenToGrid, gridPoints
```

**upstream `process` 的返回键**（比 Oxmaner 多一整套搜索结果）：
`grid, fen, moveDetected, mySide, bottomRed, bottomBlack, stable, pipOverlap, pipRect, hiddenCells,
recognized, conf90, tops90, engineFen, sideToMove, codesValid, codesSettled,
suggest, suggestChinese, from, to, score, scoreText, winrate, depth, pv, nodes, elapsed, mate`

**Oxmaner `process` 的 16 导出**（对照用）：
`version, featureMark, C, setCorners, autoDetect, reset, exportTemplates, importTemplates,
learnBoard, learnAndRefine, moveInfo, process, currentFen, setMarkerConfirmFrames,
getMarkerConfirmFrames, gridPoints`，同时挂 `global.JJEngine`。

| API | 签名 / 说明 |
| --- | --- |
| `setCorners(corners)` | 人工四点标定，`[左上, 右上, 右下, 左下]` |
| `learnBoard(pixels, w, h)` | 在**开局帧**上学习（背景 + 模板 + 朝向），返回含 `verifyDiff` 的诊断字段 |
| `learnAndRefine(px, w, h, baseCorners)`（仅 Oxmaner） | **学 + refine，并自动兜底**：内部跑 `refineGrid` → `learnBoard(refined)` 得 `dRef`，再 `learnBoard(base)` 得 `dBase`，**refine 更差就 `setCorners(base)` 退回去**（`oxmaner/dist/engine.js:5106-5210`）。upstream 没有这个函数，要自己照抄这段兜底逻辑 |
| **`process(pixels, w, h, opts)`** | 主流程，`opts = { live }`。**upstream 直接带搜索结果**（`suggest` / `score` / `depth` / `pv` / `winrate`）；Oxmaner 2.1.0 起只识别不搜索，输出 `needSearch=1` + `searchFen`（引擎坐标 FEN，红在下 + w/b 走子方） |
| `currentFen()` | 当前局面（没有 tracker 时返回 `C.START_FEN`） |
| `moveInfo(fen, ucci)` | 中文记谱 |
| **`gridPoints()`** | **90 个交叉点在该帧中的像素坐标**（`[[x,y], ...]`），注释原文「给 UI 画箭头用」 |
| **`analyzeTop(fen, n)`**（仅 upstream） | **搜索 top-N**：`{bestmove, score, depth, nodes, ms, rows:[{move, chinese, score, winrate, depth}]}` |
| `analyzeFen(fen, opts)`（仅 upstream） | 搜索任意 FEN |
| `isLegalMove(fen, ucci)` / `forceSetFen(fen)` / `fenToGrid(fen)` / `classifyBoard(...)` / `autoCalibrate(...)` / `debugCell(...)` / `debugSample(...)` / `setScoreMode(...)`（仅 upstream） | 辅助 |
| `exportTemplates()` / `importTemplates()`（仅 Oxmaner） | 模板持久化 |
| `reset(null, true)` | 复位但**保留 `learnBoard` 刚建立的开局锚盘**（`process` 首次建 tracker 时会自动调） |

**三条直接可用的结论**：

1. **QuickJS 只需嵌 `dist/engine.js` 这一个文件**（upstream 248KB），不用拼 CommonJS 模块 + 模块加载器。
2. **我 4.6 里「`refineGrid` 不能用」的结论要修正**：不是不能用，是**别自己裸调**。
   Oxmaner 的 `learnAndRefine` 内部已经做了「refine 更差就退回 base」的兜底 —— upstream 没有这个函数，
   **用 upstream 的话要自己照抄这段兜底逻辑**（`oxmaner/dist/engine.js:5106-5210`）。
3. **落子点击用 `gridPoints()`**，别自己算 `x0 + c*dx`（那正是 autoDetectBoard 有 4.6% y 偏差的地方）。

**⚠ Oxmaner 的 JS 侧不含搜索引擎**：`process` 只输出 `searchFen`，引擎是 iOS 侧的
`ios/tweak/Engine/libpikafish.a`（3,079,800 字节）+ `JJPikafish.m`（34,936 字节）。
**upstream 的 JS 侧自带搜索引擎（`src/cst/eval.js` 247 行 + `search.js` 561 行），xq2 可以不依赖 Pikafish（更正：真机实测 Pikafish 完全可用、保留，JS 搜索只当可选补充/兜底，见 §10.0）。**

**⚠ r51–r55 在 iOS Objective-C 层，不在 JS 里**：`grep turnChar|myTurnChar|waitingOpponent src/app/board.js` 无命中。
改动落在 `ios/tweak/Game/JJGameController.m`（91,953 字节，**未下载**），只在 `HANDOFF.md` 里有文字记录。
JS 侧（`src/`）是纯 vision + 规则 + 盘面状态。

### 2.7 Oxmaner fork 的架构四刀（**直接否掉 xq2 的 3.1 路线**）


`vendor/oxmaner/HANDOFF.md` 里记的：

| 改动 | 内容 |
| --- | --- |
| **r51 走子方永远写我方** | `turnChar = myTurnChar`，`waitingOpponent` 恒 false。曾改成「按真实轮次」要维护 `movePly / lastMoverSide / waitingOpponent` 三套状态 —— **真机上全部失步** |
| **r52 盘面只由识别定盘** | 锚盘/重锚/悔棋/新局 6 处全部中和，唯一来源 `settled（连续一致）+ legalNow（合法）+ 700ms 限流 + illegalStreak>12 清盘` |
| **r53 停用「低置信格子 > 6 就不出建议」** | 真机上反复变成死锁 |
| **r54 king 安全闸** | 改成检查「真正要喂引擎的盘面」 |
| **r55 删除锚盘/枚举整层** | −753 行，只留 6 行兼容桩 |

> **⚠ r51 是对本项目 3.1 的直接证伪**：xq2 现在的「读计时牌 + 判头像环来定轮到谁走」，
> 前人已经试过并放弃。**新对话里不要再走这条路**，改成 jjcheat 的「我方恒在下方、走子方永远写我方」。

**已知行为（保持现状）**：将军之后盘面变成「我方走 + 对方被将」→ Pikafish 不容忍
→ `skipReason='king'` 箭头消失直到对手应招。主人已决定保持现状。

**真机验证记录**：`23:56 执黑局 12 手 n=1..12 连续无跳号，红黑严格交替，记谱全对`。

### 2.8 recognizer.js 导出 API（Oxmaner 版 `:2621-2627`）

```js
module.exports = {
  BoardRecognizer, EMPTY, RED_PC, BLK_PC,          // EMPTY=0 RED_PC=1 BLK_PC=2
  bilinear, homography, applyH,
  autoDetectBoard, findEvenlySpacedPeaks, refineByPieces, refineGrid,
  fitEvenLines, findPeaks1D, findPipRect, gridAlignScore, alignGridToOpening
};
```

`BoardRecognizer`（`:1009` 起）方法：
`gridPoints() cellSize() sampleCell() estimateGain() sampleAll() refineLowConfidence()
learnBackground() calibrateBoardLevel() normalizePatch() normalizePatchW()
learnTemplates() matchCell() classifyByTemplate() classify() classifyByColor() matchTemplate()`

顶层函数：`refinePeak(:83) findEvenlySpacedPeaks(:98) localWarm(:179) solve4(:199) fitAxis(:221)
refineGrid(:245) fitEvenLines(:331) findPeaks1D(:413) buildDiskIntegral(:499) findPipRectBeige(:535)
gridAlignScore(:612) refineByPieces(:649) autoDetectBoard(:845) edgeDetectBoard(:872)
inkOtsuThreshold(:979) findPipRect(:2314) alignGridToOpening(:2397)`

常量：`PATCH_W = 24`（24×24 采样）、`COLOR_INK_MIN=0.05 COLOR_DARK_MIN=0.20 COLOR_DARK_FACE=0.45
COLOR_RED_INK_MIN=0.01 COLOR_RED_INK_RATIO=0.30`

**标准用法**（`tools/diag-vision.js` 原文，四角顺序 `[左上, 右上, 右下, 左下]`）：

```js
const rec = new REC.BoardRecognizer({ corners, enableLowConfRefine: false });
const stats = rec.sampleAll(px, W, H, true);
rec.learnBackground(stats, emptyIdx);      // emptyIdx = 已知空位的格子编号（row*9+col）
const { grid } = rec.classifyByColor(stats);
```

**正常流程**：**人工四点标定**（长按悬浮球，存 NSUserDefaults）→ **学习棋盘**
（需一帧标准开局，采 58 空位背景 + 32 子模板）→ 之后自动。

---

## 3. ⭐ 本轮最重要的发现：JJ象棋有 3D 模式

`tools/tmp/emu/fail_r33.png`（1240x2772，App 抓的失败帧）**根本不是 2D 棋盘**。
裁出 `tools/tmp/emu/r33_board.png`（x 0..1240, y 440..1780）目视确认：

- **透视棋盘躺在地上**（3D 平面，向远处收缩）
- **棋子是悬浮的青金色鼓形石块**，不是平面圆盘
- **中央是玩家头像立牌**

**没有任何 2D 网格。** 之前所有「定位器读错网格」的调试，**都是在 3D 透视画面上做的，方向错了。**

对比：同一台手机上 `r33_prompt_s.png` 那一刻是标准 2D 棋盘（玉石底 + 橙色木棋子 + 楚河汉界）。
之后对局重开，**进了 3D 模式**。

### 3.1 新对话第一件事

**先确认并锁定 JJ象棋的 2D 模式**（设置里找「2D/3D 棋盘」开关），并在对局中截图确认。
在 3D 画面上做任何识别调试都是浪费时间。

### 3.2 2D 棋盘长什么样（`tools/tmp/emu/p1_board.png` 是范例）

- 底：浅灰绿玉石砖，带格线；`楚河` / `JJ象棋` 水印 / `汉界` 横带
- 子：**橙/浅褐木圆盘**，黑方字是黑色、红方字是红色
- **九宫格有对角线**（cols 3-5，rows 0-2 与 7-9），交叉点在 **r1c4 / r8c4**
- **棋盘边缘有坐标数字**（右上「8 9」、右下「7 6」、左下「人」）
- 走子后有**白色高亮圈**（半径 22~30px）和**落点白点**
- 我的棋子带**红色内圈**

---

## 4. ⭐ B 路线可行性实测（本轮的核心证据）

### 4.1 台架工具（我写的，可以直接用）

**旧台架（在 `vendor/oxmaner/tools/`，配 Oxmaner）**：

| 文件 | 用途 |
| --- | --- |
| `vendor/oxmaner/tools/xq-try.js` | 跑 `autoDetectBoard` + 可选 `refineGrid` / `alignGridToOpening` + 分类 + 与标准开局对比 |
| `vendor/oxmaner/tools/xq-verify.js` | **给真值**，统计逐格对错，对比「不学背景 / 学背景 / 学模板 / classify()」四档 |

**⭐ 新台架（在 `vendor/`，2026-12-09 21:40 加，4.7 的证据来源）**：

| 文件 | 用途 |
| --- | --- |
| `vendor/cmp-vendors.js` | **两版四档并排对比**（upstream vs Oxmaner，逐格列出假阳/假阴/颜色错） |
| `vendor/probe-upstream-stats.js` | 逐格量 upstream 的 `redR` / `redInkR` / `darkInkR` 等，看可分性 |
| `vendor/probe-redth.js` | **`redTh` / `warmTh` 阈值扫描** + 打印最佳盘面 |
| `vendor/probe-upstream-e2e.js` | **打补丁（`redTh`→0.20）后端到端** `setCorners→learnBoard→process`，再跑 `analyzeTop` |
| `vendor/probe-oxmaner-fair.js` | Oxmaner 的 5 种尝试（learnBoard / learnAndRefine / skipLearning / autoDetect / 连续 process） |
| `vendor/probe-redr-gap.js` | 7 张图上量 `redR` 双峰间隔，判 `redTh` 单值能否通吃 |

```bash
# xq-try.js：不给网格参数就自动定位
node vendor/oxmaner/tools/xq-try.js <截图.rgba> <W> <H> [x0 dx y0 dy] [--refine] [--align]

# xq-verify.js：必须给真网格 + 真值
node vendor/oxmaner/tools/xq-verify.js <截图.rgba> <W> <H> <x0> <dx> <y0> <dy> "<真值10行，每行9字符，空格分隔>" [--ratio=0.30]

# ⭐ 新台架统一调用格式（真值 10 行、每行 9 字符、空格分隔）
node vendor/cmp-vendors.js tools/tmp/emu/phone1_dc.rgba 1145 2560 78 123.5 735 118.3 \
  "BBBBBBB.. ......... .B..B.B.. B.B.B.B.B ......... ......R.. R.B.R...R .RR..RR.. ......... R.RRRRRR." --ratio=0.30
```

**7 张 `.rgba` 已全部生成**在 `tools/tmp/emu/`（`phone{1_dc,2_e2,3_db,4_ce,5_fb,6_e9,7_94}.rgba`，各 11,724,800 字节）。

RGBA 转换（Pillow）：
```bash
"C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/python/python.exe" -c "
from PIL import Image
im=Image.open('X.png').convert('RGBA'); open('X.rgba','wb').write(im.tobytes())"
```

Node：`C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/node/bin/node.exe`（v24.21.0）。
**没有 scipy**（`import scipy` 失败），连通域分析要自己写。

### 4.2 实测结果（`tools/tmp/emu/phone1_dc.png`，1145x2560，真 2D 棋盘，31 子中局）

**真值**（我逐格目视 `p1_board.png` 读出来的）：
```
BBBBBBB..   車馬象士將士象 . .
.........   全空
.B..B.B..   . 砲 . . 砲 . 馬 . .
B.B.B.B.B   卒 . 卒 . 卒 . 卒 . 卒
.........   全空
......R..   . . . . . . 兵 . .
R.B.R...R   兵 . 車 . 兵 . . . 兵
.RR..RR..   . 炮 傌 . . 炮 傌 . .
.........   全空
R.RRRRRR.   俥 . 相 仕 帥 仕 相 俥 .
```
（红 15 + 黑 16 = 31 子；这不是开局，是中局。）

**真网格**（目视量）：`x0=78  dx=123.5  y0=735  dy=118.3`

**四档结果（⚠ 已更正：下表是 **Oxmaner** 的数字，upstream 修 `redTh` 后见 4.7）**：

| 档 | 做法 | Oxmaner 对 | 假阳 | 假阴 | 颜色错 | upstream 对 | 假阳 | 假阴 | 颜色错 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | `classifyByColor`，**不学背景** | 77/90 | 13 | 0 | 0 | 61/90 | 13 | 0 | **16** |
| **2** | **`learnBackground(真值空位)` + `classifyByColor`** | **88/90** | **2** | **0** | **0** | 72/90 | 2 | 0 | **16** |
| 3 | 再 `learnTemplates(真值有子位)` + `classifyByTemplate` | 69/90 | 1 | **20** | 0 | 70/90 | 0 | **20** | 0 |
| 4 | `classify()`（内部会走档 3） | 69/90 | 1 | **20** | 0 | 70/90 | 0 | **20** | 0 |

> 复跑：`node vendor/cmp-vendors.js tools/tmp/emu/phone1_dc.rgba 1145 2560 78 123.5 735 118.3 "<真值10行>" --ratio=0.30`
> **档 1 两版假阳格完全相同**（r1c4 r2c2 r2c3 r3c1 r4c2 r4c3 r4c4 r5c3 r5c4 r5c5 r6c5 r6c6 r7c7）
> ⇒ **两版差异全在红黑判定，不在占位判定**；upstream 档 2 的「颜色错 16」就是 `redTh: 0.012` 那个 bug。

**结论**：
- ✅ **档 2 是可用形态**：假阴 0、颜色错 0 —— **所有真实棋子都读对了**
- ❌ **档 3/4（模板分类）灾难性失败，不要用**。原因：`learnTemplates` 的第一个参数按**类别**（红/黑）分组
  （返回 `{"1":[{"w":{...}}]}`，key `1` = `RED_PC`），学到的是「红子长什么样」，
  但红子有 5 种（俥傌相仕帥兵炮），模板只学到一种 → 20 个假阴。
  **jjcheat 的 tracker 本来就只用三分类，兵种靠规则反推，所以模板分类在这个架构里是多余的。**
  ⚠ **但 `dist/engine.js` 的 `process` 内部调的就是 `classify()`（档 4），它额外有「逐格置信度 +
  保留上一稳定值」逻辑，实测把档 2 的 2 个假阳都吃掉了** —— 所以别凭孤立测试就砍 `classify()`，
  直接用 `process`（见 4.7）。

**档 2 剩下的 2 个假阳**（`--ratio=0.30`）：
```
r1c4:读B≠真.   r8c4:读B≠真.
```
**两个都是九宫格对角线的交叉点** —— 固定的棋盘装饰，每次都在。


### 4.3 采样半径系数 `cellRadiusRatio` 扫描

`recognizer.js:1019` 默认 `0.34`，注释里有调参历史：
`0.42` → 上一步高亮圈整个落进 patch 外圈，红俥被判成红傌/红仕（5 张图共错 7 格）；
`0.34` → 圈在 patch 外，只采到字形（450 格剩 2 格错）；`0.30` → 采得太小字形被切掉，反而变差。

**我在真截图上重新扫了一遍**（同一张 `phone1_dc.png`，档 2）：

| ratio | 对 | 假阳 | 假阴 |
| --- | --- | --- | --- |
| 0.34（默认） | 87/90 | 3（r0c8 r1c4 r8c4） | 0 |
| **0.30** | **88/90** | **2（r1c4 r8c4）** | **0** |
| 0.26 | 88/90 | 2 | 0 |
| 0.22 | 84/90 | 6 | 0 |

**⇒ 用 `cellRadiusRatio: 0.30`。** 它把 `r0c8`（右上角列标数字）消掉了，只剩两个九宫交点。

### 4.4 tracker 的容差正好吸收这 2 个假阳

`vendor/oxmaner/src/vision/tracker.js:92-118`：

```js
tryAdvance(grid, maxDiff) {
  const tol = (maxDiff === undefined) ? 3 : maxDiff;
  ...
  if (totalDiff <= tol && !(emptied.length >= 1 && filled.length >= 1)) { ... }
}
```

**默认 `tol = 3`**。2 个常驻假阳 → 正确走法的 `totalDiff = 2 ≤ 3` ✅ **通过，且还剩 1 的余量。**
这解释了为什么 Oxmaner 在真机上「12 手连续无跳号」。

> ⚠ 余量只有 1。如果 JJ 出现第 3 个常驻 artifact（比如新的提示标记），就会失步。
> **建议**：在 `learnBackground` 之后加一层**逐格基线**（见 6.2），把假阳压到 0。

### 4.5 `autoDetectBoard` 的精度：x 准，y 系统性偏

同一张图上：

| | x0 | x8 | dx | y0 | y9 | dy |
| --- | --- | --- | --- | --- | --- | --- |
| `autoDetectBoard`（27ms） | 76.26 | 1063.71 | 123.43 | **709.89** | **1825.02** | **123.90** |
| 目视真值 | 78 | 1066 | 123.5 | **735** | **1800** | **118.3** |
| 偏差 | −1.7 | −2.3 | −0.07 | **−25.1** | **+25.0** | **+5.6（+4.6%）** |

**x 方向只差 2px（0.02 格），y 方向上下各差 25px（0.2 格）。**

**原因推断**：`autoDetectBoard` 找到的是**棋盘外框**，不是**棋子中心网格**。
上下外框各多出约 25px 的**坐标数字带**（右上「8 9」、右下「7 6」），左右两边是紧贴的。

**⇒ 两条路**：
1. **人工四点标定**（jjcheat 的原设计，最稳）：长按悬浮球标 4 个角，存起来。
2. **自动定位 + 垂直内缩 25px**：如果能确认这个内缩量在所有分辨率/主题下稳定，
   就能免掉人工标定。**建议新对话先验证这个内缩量是否恒定**（在 7 张截图上量）。

`alignGridToOpening` 在这张图上返回 `{accepted:false, already:true, corners:null, occHit:25, emptyHit:6, score:579.9, evals:1}`
—— **不接受**，`emptyHit` 只有 6/58，说明它也救不了 autoDetectBoard 的 y 偏差。

### 4.6 三个坑（都踩过，别再踩）

| 函数 | 坑 |
| --- | --- |
| 裸调 `refineGrid(px,W,H,corners,3)` | **把矩形四角拧成歪四边形**：`[[24.0,604.9],[1087.4,478.9],[966.5,1621.9],[182.4,1450.5]]`。<br>**修正：不是不能用，是别裸调** —— `dist/engine.js` 的 `learnAndRefine` 内部已经做了「refine 更差就 `setCorners(base)` 退回」的兜底（`:5106-5210`），直接用它 |
| 裸调 `refineByPieces(px,W,H,corners)` | **内部重新跑一遍检测，把人工标的真四角直接覆盖成 autoDetectBoard 的错解**。**别用** |
| `xq-try.js` 的「与标准开局对比」 | **只在开局局面有意义**。中局用它会得到「差异 15 格」这种误导性数字（我一开始就被骗了，实际 31 个子全对）。**判对错必须用 `xq-verify.js` 给真值** |

**还有一个坑**：`dist/engine.js` 的 `process` 内部调的是 `session.recognizer.classify(stats)`（`:5267`），
而 `classify()` 在我的孤立测试里是 68/90（走模板那条路，20 个假阴）。
**但 `process` 额外有「逐格置信度 + 保留上一稳定值」逻辑 —— 4.7 实测证明它把档 2 的 2 个假阳都吃掉了。**
⇒ **别凭 4.2 的孤立测试就砍掉 `classify()`，直接用 `process`。**

---

### 4.7 ⭐⭐ 端到端对比：upstream 90/90，Oxmaner 拒输出（2026-12-09 21:40 新增）

**这一节推翻了我先前「必须用 Oxmaner」的结论。**

#### 4.7.1 upstream 打补丁后端到端 90/90

`vendor/probe-upstream-e2e.js`：`require('./jjcheat/dist/engine.js')` **编译前**把 `redTh: 0.012,`
替换成 `redTh: 0.20,`，然后 `setCorners → learnBoard → process(px, w, h, {live:true})`：

```
process grid: 90/90 全对
fen = rnbakab2/9/1c2c1n2/p1p1p1p1p/9/6P2/P1r1P3P/1CN2CN2/9/R1BAKABR1 w - - 0 1
```

**逐行核对真值，10 行全对 / 90 格全对。** 连我单独测 `classifyByColor` 时的 2 个假阳
（r4c4 / r5c4 河带）都被 `process` 内部逻辑吃掉了。

> ⚠ `learnBoard` 的诊断仍报 `verifyDiff:15, ok:false, isOpening:false, bottomRed:7, bottomBlack:0,
> topRed:0, topBlack:7` —— **该诊断走另一条阈值，不影响 `process` 输出，别被它误导。**

**搜索引擎实测**（同脚本，`analyzeTop(fen, 3)`）：
```json
{"bestmove":"c9e7","score":-172,"depth":9,"nodes":1473883,"ms":663,
 "rows":[{"move":"f7f6","chinese":"炮四进一","score":722,"winrate":0.9846,"depth":6},
         {"move":"i6i5","chinese":"兵一进一","score":662, ...}, ...]}
```
**663ms / depth 9 / 147 万节点 / 带中文记谱与胜率** ⇒ **走 upstream 可以不依赖 Pikafish（更正：真机实测 Pikafish 完全可用、保留，JS 搜索只当可选补充/兜底，见 §10.0）。**

#### 4.7.2 Oxmaner 在同一张图上反而失败

`vendor/probe-oxmaner-fair.js`，同样四角、同样真值，**5 种尝试结果完全一样**：

| 尝试 | 说明 | recognized | fen | skipReason | grid |
| --- | --- | --- | --- | --- | --- |
| A | `setCorners` + `learnBoard` | 0 | `""` | `illegal` | 84/90（6 假阳） |
| B | A + `learnAndRefine` | 0 | `""` | `illegal` | 同上 |
| C | `skipLearning` 不学背景 | 0 | `""` | `illegal` | 同上 |
| D | `autoDetect` + `learnBoard` | 0 | `""` | `illegal` | 85/90（假阴 r0c0 r0c3 r6c2，假阳 r8c4 r8c6） |
| E | 连续 `process` 3 次 | 0 | `""` | `illegal` | 同 A |

```
recognized=0  needSearch=0  fen=""  skipReason=illegal  anchorRejected=0  enumAccepted=0  chainLen=0
grid: 84/90（6 假阳：r1c4 r4c3 r4c4 r5c3 r5c5 r6c6），假阴 0，颜色错 0
currentFen = rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1   ← 回退到开局
```

**根因**：Oxmaner 的 `process` 要靠**开局锚盘追合法走法**（字段 `legalNow / illegalStreak /
enumAccepted / chainLen / anchorFen`），**冷喂一张中局帧会被判 `skipReason=illegal` 直接拒输出 FEN**。
它是「从开局跟到底」的外挂，**不是「读任意局面」的识别器** —— 而 xq2 要的恰恰是后者
（用户可能中途打开 App、可能看残局、可能从任意局面切入）。

Oxmaner `learnBoard` 的诊断（同样别被它误导）：
`verifyDiff:18, ok:false, isOpening:false, calibRejected:1, occludedN:34, cell:123.5, radius:42, gain:1.26,
meanL:183, boardL:188, hiTh:234, loTh:142, mad:15.3, inkThOcc:0.181, boardInkMed:0.103, inkGap:0.207,
bootTried:1, bootOccDiff:1`；autoDetect 给 `[[76.257,709.888],[1063.705,709.888],[1063.705,1825.024],[76.257,1825.024]]`。

#### 4.7.3 结论与保留 Oxmaner 的唯一理由

| | upstream `jjcheat` | fork `oxmaner` |
| --- | --- | --- |
| 单帧 `classifyByColor` | 88/90（`redTh=0.20`） | 88/90 |
| **`process` 端到端** | **90/90，FEN 全对** | **84/90，`fen=""` 拒输出** |
| 中局帧冷启动 | **可用** | **不可用**（`skipReason=illegal`） |
| 搜索引擎 | **JS 自带**（663ms / depth 9） | 无（iOS `libpikafish.a`） |
| 硬化（河带/`devL`/`face`/`alignGridToOpening`） | 无 | **有（581 行）** |

**⇒ 用 upstream，改 `redTh: 0.012` → `0.20`。Oxmaner 降级为补丁来源。**

**唯一保留 Oxmaner 的理由**：它那 581 行硬化
（`isRiverSq` 河带特殊处理 `RIVER_RED_OCC=0.06` / `RIVER_DARK_OCC=0.15`，来自 2026-11-22 真机实测；
`devL` 背景亮度偏差模型；`face` 白面检测 `L>=186 && rb>20`；`alignGridToOpening`；
`inkCoreR / redInkCoreR / darkInkCoreR`）**在这张图上没吃亏，但换棋盘皮肤/光照可能吃亏**。
**建议：先按 upstream 落地跑通真机，等真机出现具体误判再针对性地把 Oxmaner 那几段移植过来。**

---

## 5. 后备 C 路线（如果 B 走不通）

修 xq2 现有的 `BoardVision` 模板匹配。**当前证据不乐观**：在真 2D 棋盘上只读出 11/31 子。
但没做系统性排查（模板库 `app/src/main/assets/tpl/pieces.bin` 是按哪个分辨率/主题生成的可能有问题）。
**先别碰，等 B 明确走不通再说。**

---

## 6. 建议的实施顺序（给新对话）

### 6.1 第一步（必做，10 分钟）

**锁定 JJ象棋 2D 模式**，截图确认。然后在真机 2D 画面上截一帧（**原生 1240x2772**），用
`vendor/probe-upstream-e2e.js` 跑一遍，确认端到端 **90/90** 在原生分辨率上也成立。
（现在的 90/90 是在 1145x2560 的旧截图上量的。）

**顺手做两件事**（现在只有 phone1 有真值）：
1. 把另 6 张的棋盘真值逐格读出来，在 `vendor/cmp-vendors.js` 上全量验一遍，把准确率基线打扎实。
2. 给 phone4/5/7 各自量网格（用 phone1 的 `78/123.5/735/118.3` 时它们 90 格全被判有子）。


### 6.2 第二步：把识别器落到 Android

**⭐ 首选：QuickJS 嵌 `vendor/jjcheat/dist/engine.js` 这一个文件（248KB，自包含，9 模块 23 导出）。**
不用拼 CommonJS 模块，不用自己写模块加载器，不用自己接 `recognizer` + `tracker`。
它暴露的就是生产级 API：`setCorners` → `learnBoard` → `process` → `currentFen` / `gridPoints` / `analyzeTop`。
（详见 2.6 的 API 表。）

**⚠ 嵌之前必须改一行**：`vendor/jjcheat/dist/engine.js:3717` 的 **`redTh: 0.012` → `redTh: 0.20`**。
不改的话 16 个黑子全被判成红子（见 2.3）。改成 0.08~0.40 任意值都可用，取 0.20 余量最大。

**决策点：QuickJS 嵌 JS，还是把 2046 + 229 + 808 行译成 Kotlin？**

| 方案 | 优点 | 缺点 |
| --- | --- | --- |
| **QuickJS 嵌 `dist/engine.js`（推荐）** | 逐字照抄，行为与实测 90/90 一致；只嵌一个文件；`global.JJEngine` 直接可用 | 包体 +1~2MB；JS↔Kotlin 传 1240×2772×4 = 13.7MB 像素数组的开销；调试栈隔一层 |
| 译 Kotlin | 性能好、无桥接 | 2046 + 229 + 808（eval 247 + search 561）行要人工翻译，**翻译引入的 bug 会毁掉「已实测 90/90」这个最大优势** |

**建议先 QuickJS**（保真优先），像素数组用 `ArrayBuffer` 零拷贝传进去。
性能后面再优化（`sampleAll` 只采 90 格 × 24×24 patch，其实很快）。

**必做的小改动**：
1. **`redTh: 0.012` → `0.20`**（`dist/engine.js:3717`，**唯一必须改的一行**）。
2. `cellRadiusRatio` 传 **0.30**（见 4.3）—— 注意 `dist/engine.js` 内部创建 recognizer 时可能写死 0.34，
   要在 `learnBoard` 之后 / `process` 之前确认实际生效值，必要时改 `src/vision/recognizer.js` 后重新 `node tools/bundle.js` 打包。
3. **不要裸调 `refineGrid` / `refineByPieces`**。upstream 没有 `learnAndRefine`，
   **要自己照抄 Oxmaner 的兜底逻辑**（`oxmaner/dist/engine.js:5106-5210`：refine 后 `learnBoard` 对比 `dRef` vs `dBase`，
   更差就 `setCorners(base)` 退回）。
4. **直接用 `process`，别自己接 `tracker`** —— `process` 内部走 `classify()`（档 4，孤立测只有 70/90），
   但它额外有「逐格置信度 + 保留上一稳定值」逻辑，**4.7 实测把档 2 的 2 个假阳都吃掉了，端到端 90/90**。
   **不要凭 4.2 的孤立测试去砍 `classify()`。**

**可选的增强（能消掉那 2 个九宫交点假阳）**：
`learnBackground` 之后存一份**逐格基线墨迹量**（90 个 float，标定时用开局采一次），
分类时用「本格墨迹 − 基线」而不是全局 `inkThOcc` 阈值。
`r1c4` / `r8c4` 的对角线交点墨迹恒定偏高，逐格基线能直接吃掉。
（**优先级不高**：`process` 已经把假阳吃掉了，tracker `tol=3` 也还有余量。）

**Oxmaner 那 581 行硬化先不移植**（河带 / `devL` / `face` / `alignGridToOpening`）：
这张图上没吃亏，**等真机出现具体误判再针对性地移植**。

### 6.3 第三步：接 `process`（不是裸 tracker）

**用 `vendor/jjcheat/dist/engine.js` 的 `process(pixels, w, h, {live})` 作主入口**，别自己接 `MoveTracker.tryAdvance`。
它内部已经串好：`sampleAll` → `classify` → 逐格置信度 → 保留上一稳定值 → tracker → 输出。

**⭐ upstream 的 `process` 直接带搜索结果**（不用再喂 Pikafish），返回键：
`grid, fen, moveDetected, mySide, bottomRed, bottomBlack, stable, pipOverlap, pipRect, hiddenCells,
recognized, conf90, tops90, engineFen, sideToMove, codesValid, codesSettled,
suggest, suggestChinese, from, to, score, scoreText, winrate, depth, pv, nodes, elapsed, mate`

**Oxmaner 的 `process` 才是「只识别不搜索」**（`oxmaner/dist/engine.js:5246-5251` 注释原文）：

> 2.1.0 起只识别、不搜索。轮到我方且盘面可信时输出 `needSearch=1` + `searchFen`
> （引擎坐标 FEN，红在下 + w/b 走子方），由 ObjC 侧 JJPikafish 拿去问独立进程 Pikafish；
> 局面没变就输出 `needSearch=0`，上层沿用上一次的引擎结论（原生缓存）。

**⚠ Oxmaner 的 `process` 在中局帧上会拒输出**（`recognized=0 / fen="" / skipReason=illegal`，
见 4.7.2）—— 因为它要求从开局锚盘追合法走法。**这是选 upstream 的决定性理由之一。**

⇒ **xq2 的对接点**：`process` 直接拿 `suggest` / `from` / `to` / `score` / `chinese`；
要更深的搜索就自己调 `analyzeTop(fen, n)`（实测 663ms / depth 9 / 147 万节点）。
落子点击用 `gridPoints()`。

**⚠ 走子方按 r51 永远写我方**（`turnChar = myTurnChar`），**不要**再接计时牌/头像环去判轮次。

**xq2 现有要保留的**：
- 无障碍抓屏（`AutoReader`）
- 浮窗（`FloatPanel`，A 方案：棋盘下方横条）
- 落子点击（**未验**，见 6.4）

**xq2 要保留的**：Pikafish（真机实测完全可用：37 条 bestmove / 0 次退回自研引擎，见 §10.0）。
**B 路线下不再需要**：3.1 的计时牌/头像环判轮次（走子方永远写我方，见上）。

### 6.4 第四步：标定 UI + 落子点击

**标定**：jjcheat 用「长按悬浮球标 4 个角」。xq2 的浮窗已经是横条了，加一个「标定」按钮：
点进去后依次点棋盘 4 个角（左上→右上→右下→左下），调 `JJEngine.setCorners(corners)`，存 SharedPreferences。
**这是 B 路线最稳的一环**，能绕开 4.5 里 autoDetectBoard 的 y 偏差（上下各 25px）。
标定完在开局帧上调一次 `learnBoard`。
⚠ **upstream 没有 `exportTemplates` / `importTemplates`**（那是 Oxmaner 的），
模板持久化要自己存 `learnBoard` 之后的 recognizer 状态，或者每次开局重新学一次。

**落子点击**：`process` 给出 `from` / `to`（ucci 如 `c3c4`）→ 用 `JJEngine.gridPoints()` 取 90 个交叉点的像素坐标
→ 点对应格。**别自己算 `x0 + c*dx`**（那正是 autoDetectBoard 有 4.6% y 偏差的地方）。
**这个换算从没在真机上验证过**，是第 4 步的重点。


---

## 7. 已知问题清单（按优先级）

| # | 问题 | 状态 |
| --- | --- | --- |
| 0 | ⭐ **`vendor/jjcheat/dist/engine.js:3717` 的 `redTh: 0.012`** | **嵌进手机前必须改成 `0.20`**，否则 16 个黑子全判成红子（见 2.3） |
| 1 | **JJ 3D 模式** | 必须先切 2D，否则全盘皆输 |
| 2 | xq2 `BoardVision` 在 2D 棋盘上只读出 11/31 子 | B 路线整体替换 |
| 3 | r33 `gridPlausible` 的 `dy` 下界 `h/22` 太紧 | 放宽到 `h/30`（原生 2772 下 `dy≈114 < 126`） |
| 4 | 落子点击坐标换算 | **从未在真机验证** |
| 5 | 2 个九宫交点假阳 | `process` 端到端已吃掉（90/90）；tracker `tol=3` 也有余量。逐格基线是可选增强 |
| 6 | ColorOS 无障碍提示窗反复弹出 | `bench.py:211`/`:252` 每个用例 `accessibility_enabled 0→1` 都会触发；真实使用影响待确认 |
| 7 | 中部三行幻子（河界亮带 / JJ 水印） | 旧 xq2 识别器的问题，B 路线下大概率消失 |
| 8 | 将军之后 `skipReason='king'` 箭头消失 | Oxmaner 已决定保持现状 |
| 9 | 3D 棋盘不支持 | 已知限制 |
| 10 | **90/90 只有 phone1_dc 一张图有真值** | 另 6 张的真值还没人读过；**phone4/5/7 连网格都对不上**（用 phone1 的 `78/123.5/735/118.3` 时 90 格全被判有子），得各自量网格 |
| 11 | upstream 缺 Oxmaner 的 581 行硬化 | 河带 / `devL` / `face` / `alignGridToOpening`；这张图上没吃亏，**等真机出现具体误判再针对性移植** |
| 12 | upstream 没有 `learnAndRefine` / `exportTemplates` / `importTemplates` | refine 兜底逻辑要自己照抄 `oxmaner/dist/engine.js:5106-5210`；模板持久化要自己存 recognizer 状态 |
| 13 | `dist/engine.js` 内部可能写死 `cellRadiusRatio: 0.34` | 要确认实际生效值；必要时改 `src/vision/recognizer.js` 后 `node tools/bundle.js` 重新打包 |

---

## 8. 环境速查

```bash
# 工具链
export JAVA_HOME="C:/Program Files/Microsoft/jdk-21.0.13.21-hotspot"
export GRADLE_USER_HOME="E:/system/Desktop/xq-tools/gradle-home"
/e/system/Desktop/xq-tools/gradle-8.9/bin/gradle --no-daemon :app:assembleDebug

# 装机（真机）
D:/Tools/platform-tools/adb.exe -s YHS8QOVCZH9LRWIF install -r app/build/outputs/apk/debug/app-debug.apk
python tools/tmp/emu/grant_overlay.py          # 开悬浮窗权限（uninstall 会抹）

# bench
python tools/tmp/emu/bench.py --panel on --no-install --no-push \
  --serial YHS8QOVCZH9LRWIF --adb D:/Tools/platform-tools/adb.exe

# Python
# 跑 bench/补丁（无 PIL）：C:/Users/11977/AppData/Local/Programs/Python/Python312-32/python.exe
# 图像分析（Pillow 12.3.0 + numpy 2.3.5，无 scipy）：
#   C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/python/python.exe

# Node
C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/node/bin/node.exe   # v24.21.0
```

**设备**：真机 PHP110，序列号 `YHS8QOVCZH9LRWIF`，ColorOS，物理 1240x2772@560dpi
（bench 期间用 `wm size` override 成 1145x2560 + density 3.5；**r33 取证时是原生 1240x2772**）。
模拟器 MuMu `emulator-5554`，1145x2560@480。

**7 张 bench 用例截图**（都是 1145x2560 的 2D JJ 棋盘，**都带真值**）：
`E:\system\Desktop\xq2\tools\tmp\emu\phone{1_dc,2_e2,3_db,4_ce,5_fb,6_e9,7_94}.png`
期望值（`bench.py:50-57`）：
```python
("phone1_dc.png", "04:51", "04:15", 1, 1),
("phone2_e2.png", "03:25", "02:31", 1, 1),
("phone3_db.png", "03:29", "02:22", 1, 1),
("phone4_ce.png", "07:53", "05:22", 1, 1),
("phone5_fb.png", "07:47", "04:40", 1, 1),
("phone6_e9.png", "14:52", "14:37", 1, 1),
("phone7_94.png", "07:39", "05:05", 0, -1),
```
**这 7 张的棋盘真值还没人逐格读过**（我只读了 phone1）。新对话可以把剩下 6 张也读一遍，
在 `xq-verify.js` 上全量验一遍，把 B 路线的准确率基线打扎实。

**⚠ 手机当前已断开**（`error: device 'YHS8QOVCZH9LRWIF' not found`），需要主人插线。

---

## 9. 交接原文

**User said (m05841): "B，不行再继续尝试C，我只想要在手机上运行，你可以做一些准备工作，先不直接开工，准备好后给出交接文档和提示词，我开新对话执行工作"**

**User said (m04260): "手机已经连接，现在主要目的是先让软件能够使用，后续再修复不影响使用的问题"**

⇒ 优先级：**先让软件真能用**。识别准确率、落子点击、无障碍提示窗这些都排后面。

---

## 10. ⭐ 多智能体并行验证方案（新对话开工第一件事）

> 主人 2026-12-09 22:01 拍板：**开新对话后先派多个智能体，各自验证一个大方向，看有哪几条路线走得通**。
> 主人 2026-12-10 12:53 追问「是否效率最高」→ 给过两批方案（§10.7）；
> 主人 2026-12-10 13:01 明确「**不需要省 token，改成六路全派**」→ **默认六路全派，两批降级为可选**。
> 模型分工（2026-12-16 主人拍板）：**前端（界面层）用 `cn:minimax-m4`（x0.35）、后端（识别/引擎/驱动层）用 `cn:deepseek-v4.1-flash`（x0.11）**；
> 派单传 `provider: "wb2api"` + `model: "…"`（两字段一起，见 §10.4）。白名单已启用（原 976-1055 的 `subagent-model-selection-settings` 已解注释 + 补 `minimax-m4` 两条），只对新开的顶层会话生效。
> **本节是给父智能体的派单手册**：为什么拆、拆几路、各查什么、每路 prompt 原文、怎么收回怎么抽验。

**⚠ 执行顺序（最终版）：一条消息 6 个 `subagent` 并发** → 用 §10.2 公共上下文 + §10.3 路 1~6 prompt
→ §10.4 抽验 → 合成路线可行度表。§10.7 的两批方案只在主人明确要省 token / 抽验精力时才用。

### 10.0 ⭐ 关于 Pikafish：真机可用，engine 路的任务改成「要不要多一个 JS 引擎」

**⚠ 2026-12-10 13:06 重大更正**：先前写「替换 Pikafish 的三条硬证据」是**过度推广模拟器的失败**，
主人指出「我手机实测是可以用皮卡鱼的」后核实真机日志，**主人是对的**：

**真机实测（`tools/tmp/emu/live_r23_base.log:636-670`）**：
```
Pikafish out: uciok
Pikafish out: readyok
Pikafish 引擎已就绪：/data/app/.../lib/arm64/libpikafish.so
Pikafish out: bestmove c3c4 ponder h7e7
```
- **37 条 bestmove，0 次「退回自研引擎」**
- 真机配置：线程=6 哈希=256MB 核心=8（模拟器是 2/64/4）
- 着法正常：`c3c4` / `e2e6` / `h0g2` / `h7i7` / `c6c5` ……

**⇒ 错在我**：`emu_test_report.md:226-233` 那条「Pikafish 进程退出、UCI 无响应」是 **MuMu 模拟器特有**的
（可能是模拟器的 arm64 翻译层或资源问题），**不能推广到真机**。真机这条链路一直是好的。

#### 那 `engine` 路还要不要跑？要，但问题变了

| 原问题（错） | 新问题（对） |
| --- | --- |
| 「upstream JS 引擎能不能**替掉** Pikafish？」 | 「upstream JS 引擎能不能当**第二引擎/兜底**，值不值得多带 247+561 行 JS？」 |
| 替换理由：模拟器起不来 | **真机不需要替换** —— Pikafish 已稳定工作 37 手 |
| 替换理由：占包体 62.7% | 仍是事实（NNUE 50.7MB + .so 2.4MB / APK 84.7MB），但**Pikafish 已经能用，这不是删它的理由** |
| 替换理由：自带 JS 引擎 | 仍是事实（`analyzeTop` 663ms/depth9 带中文记谱），但**是增量能力，不是替代品** |

**`engine` 路的新验收标准**（写进它的 prompt）：
1. upstream `analyzeTop` 实测（纯 JS，Node 直接跑）—— 必做
2. 找出 JS 引擎相对 Pikafish 的**增量价值**：有没有 Pikafish 没有的字段（中文记谱 / winrate / 多候选 rows）？
   能不能当「Pikafish 起不来时的兜底」（比如模拟器、或将来某台设备）？
3. **默认结论应为「保留 Pikafish，JS 引擎只当可选补充」** —— 除非有硬证据表明 JS 引擎在真机上明显更强/更快
4. 不要写「删 Pikafish」这种结论，除非同时给出真机对照实测（本机没有 PC 版 pikafish.exe，
   真机对拍要连手机，这一轮不做）

### 10.1 为什么拆、拆几路、各查什么

判据：同一个动作要对 **≥3 个互不依赖目标**各跑一次 ⇒ 直接派。**6 路，互不依赖，都不需要手机**
（7 张截图和 `.rgba` 都在盘上，手机当前未连接）。

| 路 | 方向 | 要回答的问题 | 产出文件（写作用域） |
| --- | --- | --- | --- |
| **qjs** | QuickJS 落地 | `dist/engine.js` 能不能整段 evaluate 进 Android？13.7MB 像素怎么传？耗时量级？ | `docs/B-ROUTE-QJS.md` |
| **gt7** | 7 图准确率基线 | 另 6 张的真值是多少？phone4/5/7 的网格在哪？upstream 在 7 张上各多少分？ | `docs/B-ROUTE-GT7.md` + `tools/tmp/emu/gt7.json` |
| **engine** | 搜索引擎 | upstream 自带的 `analyzeTop` 有没有增量价值？Pikafish 真机已可用，不替换 | `docs/B-ROUTE-ENGINE.md` |
| **harden** | Oxmaner 硬化移植 | 那 581 行具体是哪些函数？各自解决什么、触发条件、能不能独立摘出来？ | `docs/B-ROUTE-HARDENING.md` |
| **xq2diff** | xq2 资产改造 | `AutoReader`/`FloatPanel`/`AutoDriver` 怎么接？像素格式/坐标系对不对？3.1 拆掉影响谁？ | `docs/B-ROUTE-XQ2-DIFF.md` |
| **mode2d** | 2D/3D 判别 + 标定 | 怎么便宜地判 JJ象棋是 2D 还是 3D？四点标定流程怎么走、要不要 refine？ | `docs/B-ROUTE-2D3D.md` |

**六路的写作用域互不重叠**（各写各的 `docs/B-ROUTE-*.md`；`gt7` 额外写 `tools/tmp/emu/gt7.json`）。
**收工时跑 `git status` 核对有没有越界。**

### 10.2 公共上下文（每路 prompt 开头都要贴这一段）

```
项目根 E:\\system\\Desktop\\xq2（Kotlin + Android 的 JJ象棋手机助手）。

两个 vendor：
- vendor/jjcheat/   = 上游 lichengyang51/jjcheat，⭐首选
- vendor/oxmaner/   = fork Oxmaner/jjcheat，补丁来源（多 581 行硬化，但 process 在中局帧会拒输出）

⚠ 上游有一个已知 bug：vendor/jjcheat/dist/engine.js:3717 的 redTh: 0.012 必须改成 0.20，
   否则 16 个黑子全被判成红子。台架脚本已经处理好，别的脚本要自己改。

已知实测结论（别重新论证）：
- 改 redTh 后 upstream 端到端 setCorners→learnBoard→process 在 phone1_dc 上 90/90，FEN 十行全对
- fork 在同一张图上 84/90 且 fen="" / skipReason=illegal（它要求从开局锚盘追合法走法，冷喂中局帧被判非法）
- upstream 自带 JS 搜索引擎 src/cst/eval.js(247行) + search.js(561行)；analyzeTop 实测 663ms / depth 9 / 147万节点 / 带中文记谱和胜率

测试素材：tools/tmp/emu/phone{1_dc,2_e2,3_db,4_ce,5_fb,6_e9,7_94}.png 和同名 .rgba（都是 1145x2560 的 2D JJ 棋盘）
phone1_dc 的真网格：x0=78 dx=123.5 y0=735 dy=118.3
phone1_dc 的真值（10 行、每行 9 字符、. =空 R=红 B=黑、空格分隔）：
"BBBBBBB.. ......... .B..B.B.. B.B.B.B.B ......... ......R.. R.B.R...R .RR..RR.. ......... R.RRRRRR."
另 6 张的真值还没人逐格读过；phone4/5/7 用 phone1 的网格时 90 格全被判有子，得各自量。

现成台架（vendor/ 根目录，可直接复跑）：
cmp-vendors.js / probe-upstream-stats.js / probe-redth.js / probe-upstream-e2e.js /
probe-oxmaner-fair.js / probe-redr-gap.js
调用格式：node vendor/cmp-vendors.js <截图.rgba> <W> <H> <x0> <dx> <y0> <dy> "<真值10行>" --ratio=0.30

工具链：
Node    C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/node/bin/node.exe
Python（图像分析，Pillow 12.3.0 + numpy 2.3.5，无 scipy）
        C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/python/python.exe
Python（跑 bench/补丁，无 PIL）
        C:/Users/11977/AppData/Local/Programs/Python/Python312-32/python.exe
手机当前未连接，不要试图连 adb。

0 / 空 / 没有 / 不确定 也是合法答案，直接报，不要为了确认它再查一轮。
```

### 10.3 六路 prompt 原文（把 10.2 的公共上下文拼在每段前面一起发）

#### 路 1 · `qjs` —— QuickJS 落地可行性

```
任务：验证「QuickJS 嵌 vendor/jjcheat/dist/engine.js」这条落地路线在 Android 上走不走得通。

已经跑出来的（不用重跑，直接引用）：
1. dist/engine.js（247,885 B）放进 vm.createContext 裸上下文（require/module/exports/process/
   Buffer/setTimeout/TextDecoder/structuredClone 全 undefined）→ LOAD OK 10.67ms，
   23 个导出全在，冒烟 analyzeFen(START,300) 返回 {"bestmove":"b7c7","chinese":"炮八平七","score":9,
   "depth":6,"nodes":162199}，中文记谱正常。⇒ bundle 对宿主零依赖。
2. 像素入参是扁平 RGBA，全代码统一 i=(y*w+x)*4，只读 pixels[i]/[i+1]/[i+2]
   ⇒ Kotlin 侧给 Uint8Array / Uint8ClampedArray 即可，不必转 JS Array。
3. ⚠ 性能假设要纠正：process 不是「只采 90 格 × 24×24」。sampleAll() 除 90 格采样
   （24×24×4 ≈ 2,304 读/格）外，还有 estimateGain()（2,250 点）和 findPipRect() 的整帧扫描
   （for y+=2, x+=2，1240×2772 约 859,320 点 × 3 次读 + 比较）；autoDetectBoard 更重，
   还有 buildDiskIntegral() 和 findPipRectBeige()（16×16 分块、全帧逐像素无步长）。
   ⇒ 13.7MB 确实会被扫一遍，QuickJS 上 process 的量级要按「~1M 次像素访问 + 90 格模板匹配」估。

你还要查清并给出证据：
1. QuickJS-Android 的 maven 坐标、版本、有没有 arm64-v8a 的 so、包体增量（给出核实来源）
2. QuickJS 侧 ArrayBuffer / Uint8Array 的零拷贝或低拷贝 API，Kotlin 最小可跑代码（完整，不给片段）
3. 按上面第 3 条的真实访问量，估 QuickJS（比 V8 慢一个量级）上 process 的耗时量级，
   并给出「能不能接受 / 需要怎么优化（比如把 findPipRect 换成只在标定时跑一次）」
4. 已知坑：QuickJS 的 ES 版本、globalThis、顶层 var 泄漏、JSON 支持、中文字符串编码

验收：结论写进 E:\\system\\Desktop\\xq2\\docs\\B-ROUTE-QJS.md，含 ① 依赖坐标与来源 ② Kotlin 完整片段
③ 耗时量级估算与依据 ④ 明确写「走得通」还是「走不通」+ 卡点。只写这一个文件。
```

#### 路 2 · `gt7` —— 7 图准确率基线（补真值 + 量网格）

```
任务：把 B 路线的准确率基线从 1 张图扩到 7 张图。

现在只有 phone1_dc 有真值和网格（见公共上下文）。另 6 张要你补：
1. 逐张打开 tools/tmp/emu/phone{2_e2,3_db,4_ce,5_fb,6_e9,7_94}.png，用 read_image 目视读出
   棋盘 10 行真值（. =空 R=红 B=黑）。⚠ 这是 3D 还是 2D 也要一起判（3D 的直接标注，不要硬读）。
2. 逐张量真网格 x0/dx/y0/dy。已知 phone4/5/7 用 phone1 的网格（78/123.5/735/118.3）时
   90 格全被判有子，说明网格不对 —— 要重新量。
   提示：可以用 vendor/probe-upstream-stats.js 的 occupied 分布辅助定位，
   或直接看图上棋盘四条边线的像素位置。
3. 7 张全部跑 node vendor/cmp-vendors.js <rgba> 1145 2560 <x0> <dx> <y0> <dy> "<真值>" --ratio=0.30
   把 upstream 和 fork 的对/假阳/假阴/颜色错都记下来。
4. 汇总成一张 7 行的表：图 | 2D/3D | 网格 | upstream 对/90 | fork 对/90 | 假阳格 | 假阴格 | 颜色错格

验收：
- 真值 + 网格写进 E:\\system\\Desktop\\xq2\\tools\\tmp\\emu\\gt7.json，
  格式 {"phone1_dc":{"grid":[78,123.5,735,118.3],"truth":"BBBBBBB.. ...","is2d":true}, ...}
- 汇总表 + 结论写进 E:\\system\\Desktop\\xq2\\docs\\B-ROUTE-GT7.md
- 明确回答：upstream 在 7 张上的最差成绩是多少？有没有哪张低于 85/90？
只写这两个文件。
```

#### 路 3 · `engine` —— 自带搜索引擎 vs Pikafish

```
任务：判断 upstream 自带的 JS 搜索引擎**有没有增量价值**，要不要作为可选补充/兜底（**不是替掉 Pikafish**）。

**⚠ 前提（2026-12-10 13:06 更正，主人实测纠正）**：Pikafish 在真机**完全可用** ——
tools/tmp/emu/live_r23_base.log:636-670 实测 uciok / readyok / 37 条 bestmove / 0 次退回自研引擎，
配置线程=6 哈希=256MB。**默认结论就是「保留 Pikafish」，不要写「删掉」**。
模拟器上那次「进程退出、UCI 无响应」是模拟器特有，不能推广到真机。

已知：upstream 有 src/cst/eval.js(247行) + src/cst/search.js(561行)，
vendor/jjcheat/dist/engine.js 导出 analyzeTop / analyzeFen / isLegalMove / moveInfo。
实测 analyzeTop(fen,3) 返回 {"bestmove":"c9e7","score":-172,"depth":9,"nodes":1473883,"ms":663,
"rows":[{"move":"f7f6","chinese":"炮四进一","score":722,"winrate":0.9846,"depth":6}, ...]}。

要查清：
1. Pikafish 在 xq2 里怎么接的（找 PikafishHost / UCI 握手 / 坐标约定），确认它真机能用这条结论
2. upstream analyzeTop 纯离线实测（Node 直接跑，不需要任何引擎二进制）—— 必做
3. **增量价值**：JS 引擎有没有 Pikafish 对接层没有的字段（中文记谱 chinese / winrate / 多候选 rows）？
   能不能当「Pikafish 起不来时的兜底」（模拟器 / 将来某台设备）？值不值得多带 247+561 行 JS？
4. 坐标约定：upstream 的 ucci 和 Pikafish 的 ucci 是不是同一套（红在下还是黑在下）？
5. 字段含义：winrate 是 0~1 还是 0~100？rows 里有没有 mate / pv？

验收：结论写进 E:\\system\\Desktop\\xq2\\docs\\B-ROUTE-ENGINE.md，含 ① analyzeTop 实测原文
② 增量价值清单 ③ 明确写「**保留 Pikafish，JS 只当可选补充**」还是「有硬证据表明 JS 更强」+ 理由。
**不要写「删 Pikafish」**，除非给出真机对照实测（这一轮不连手机，做不到）。只写这一个文件。
```

#### 路 4 · `harden` —— Oxmaner 581 行硬化的移植清单

```
任务：把 fork 比 upstream 多出来的 581 行硬化逐段拆开，判断哪几段值得移植到 upstream。

做法：diff vendor/jjcheat/src/vision/recognizer.js（2046 行）vs vendor/oxmaner/src/vision/recognizer.js（2627 行），
按函数粒度列出差异。已知 fork 独有：isRiverSq 河带特殊处理（RIVER_RED_OCC=0.06 / RIVER_DARK_OCC=0.15，
来自 2026-11-22 真机实测）、devL 背景亮度偏差模型、face 白面检测（L>=186 && rb>20）、
alignGridToOpening、inkCoreR / redInkCoreR / darkInkCoreR。

每段要给出：
1. 函数名 + 行号范围（两个文件都标）
2. 它解决什么问题、触发条件是什么（什么棋盘/光照/局面下 upstream 会因此出错）
3. 能不能独立摘出来移植（有没有跟 fork 其它改动耦合）
4. 移植难度（纯常量 / 单函数 / 需重构）+ 预计行数
5. 优先级建议

⚠ 关键：现在 phone1_dc 上 upstream 改 redTh 后已经是 90/90，所以这 581 行「在这张图上没吃亏」。
要判断的是「什么情况下会吃亏」，不要凭想象编场景 —— 找不到证据就写「未验证」。

验收：结论写进 E:\\system\\Desktop\\xq2\\docs\\B-ROUTE-HARDENING.md，含逐段表格 + 优先级排序 +
明确写「现在不用移植」还是「必须先移植哪几段」。只写这一个文件。
```

#### 路 5 · `xq2diff` —— xq2 现有资产保留/改造清单

```
任务：给出「xq2 现有代码接 B 路线」的逐文件改造清单。

要读的文件（都在 E:\\system\\Desktop\\xq2）：
- app/src/main/kotlin/xq/auto/AutoReader.kt      无障碍抓屏（保留）
- app/src/main/kotlin/xq/auto/AutoDriver.kt      落子点击
- app/src/main/kotlin/xq/ui/FloatPanel.kt        浮窗（A 方案：棋盘下方横条）
- app/src/main/kotlin/xq/auto/ClockJudge.kt      3.1 计时牌 + 头像环判轮次（B 路线要去掉）
- engine/src/main/kotlin/xq/vision/BoardVision.kt  C 路线要修的（B 路线整体替换）
- app/src/main/AndroidManifest.xml

逐个回答：
1. AutoReader 抓到的 Bitmap 是什么像素格式（ARGB_8888？）、行序、有没有预乘 alpha？
   B 路线的 process 要扁平 RGBA（i=(y*w+x)*4，只读 [i]/[i+1]/[i+2]）—— 转换要多少开销？
2. AutoDriver 现在怎么算点击坐标？B 路线要用 gridPoints() 返回的 90 个交叉点像素坐标 ——
   那是「截图像素坐标系」还是「屏幕坐标系」？截图是 1145x2560（wm size override）而物理屏是
   1240x2772 时怎么换算？这是落子点击能不能用的关键。
3. FloatPanel 加「标定」按钮：点进去依次点棋盘 4 个角（左上→右上→右下→左下）→ setCorners(corners)
   → 存 SharedPreferences。给出具体要改哪些函数。
4. 去掉 3.1（ClockJudge / 计时牌 OCR / 头像环）会连带影响哪些调用点？列全。
5. 哪些文件可以整个删掉？

验收：结论写进 E:\\system\\Desktop\\xq2\\docs\\B-ROUTE-XQ2-DIFF.md，含逐文件表格
（文件 | 保留/改造/删除 | 具体改什么 | 风险）。⚠ 只写这一个文件，不要动任何源码。
```

#### 路 6 · `mode2d` —— 2D/3D 自动判别 + 标定流程

```
任务：给出「JJ象棋是不是 2D 模式」的便宜判别办法，以及四点标定的完整流程。

素材：
- tools/tmp/emu/phone{1_dc,2_e2,3_db,4_ce,5_fb,6_e9,7_94}.png  —— 7 张 2D 棋盘（1145x2560）
- tools/tmp/emu/fail_r33.png —— 3D 透视棋盘（1240x2772，棋子是悬浮的青金色鼓形石块、中央有头像立牌）
- tools/tmp/emu/r33_board.png —— 上面那张裁出来的棋盘区（x 0..1240, y 440..1780）

要查清：
1. 找出 2~3 个便宜的特征把 2D / 3D 分开。候选思路（自己验证，别照抄）：
   棋盘区域的主色/亮度、棋盘边线是否水平垂直（3D 有透视收缩）、棋子区域的圆度、
   棋子与棋盘的亮度差。给出每个特征在 8 张图上的实测值 + 阈值。
2. 判别函数草案（Python 或 Kotlin 都行，完整可跑），要求 7 张 2D 全判 2D、fail_r33 判 3D。
3. 四点标定流程：用户点 4 个角 → setCorners([左上,右上,右下,左下]) → 然后怎么验证标定对不对？
   upstream 没有 learnAndRefine（fork 有），所以 refine 兜底要自己写 ——
   给出「refine 后 learnBoard 对比 dRef vs dBase，更差就退回 base」的具体实现
   （可参考 vendor/oxmaner/dist/engine.js:5106-5210）。
4. 标定结果怎么持久化（SharedPreferences 存 4 个角 + 网格 + 学的背景/模板）？
   upstream 没有 exportTemplates / importTemplates，要自己存什么？

验收：结论写进 E:\\system\\Desktop\\xq2\\docs\\B-ROUTE-2D3D.md，含 ① 特征实测表 ② 完整判别函数
③ 标定流程 + refine 兜底实现 ④ 持久化方案。只写这一个文件。
```

### 10.4 父智能体怎么派、怎么收、怎么抽验

**派单（一条消息，6 个 `subagent` 并发）**：

```js
subagent({ name: "qjs", description: "QuickJS 落地可行性",
           provider: "wb2api", model: "cn:deepseek-v4.1-flash",
           prompt: "<10.2 公共上下文> + <10.3 路1 正文>" })
// …另外 5 路同理，每路 prompt = 公共上下文 + 该路正文
```

**模型分工（2026-12-16 主人拍板）**：

| 层 | 归谁 | 派单写法 |
| --- | --- | --- |
| 前端（界面层） | `FloatPanel.kt` / `MainActivity.kt` / `BoardCanvas.kt` / `TestBench.kt` / `TestShowActivity.kt` 及浮窗几何、点击坐标、UI 交互 | `provider: "wb2api", model: "cn:minimax-m4"` |
| 后端（识别/引擎/驱动层） | `AutoReader.kt` / `AutoDriver.kt` / `engine/**` / `vendor/**` / QuickJS 桥 | `provider: "wb2api", model: "cn:deepseek-v4.1-flash"` |

- 六路离线验证（qjs/gt7/engine/harden/xq2diff/mode2d）**全是后端分析** ⇒ 统一 `provider: "wb2api", model: "cn:deepseek-v4.1-flash"`。
- **`provider` 和 `model` 一起传**；`reasoning_effort` 可省不传。别只传 `reasoning_effort`（`dsh-tool-subagent/lib/index.js:67` 直接抛错）。
- 白名单在 `cordis.patch.yml` 的 `subagent-model-selection-settings`（2026-12-16 已解注释，`global:` / `cn:` 两套都在，含 `cn:minimax-m4` / `cn:deepseek-v4.1-flash`）；**只对 2026-12-16 12:37 之后新开的顶层会话生效**，老会话显式指定会报 `child LLM route "..." is not allowed for this Session`。开新对话时自己选 `cn:deepseek-v4.1-flash` + high，子代理继承也不会错。
- 已实测：`cn:minimax-m4`、`cn:deepseek-v4.1-flash`、`global:minimax-m4` 网关直连均 HTTP 200；12-16 12:40 新会话里两次带 model 的 subagent 调用全部成功（`work/verify-m4-20261216.md`，当时用的是 `global:minimax-m4` / `cn:deepseek-v4.1-flash`）。

**收回**：等 6 路都完成通知。**每路只收结论，不看它的中间步骤。**

**抽验（每路至少验 1 条，不许直接转述）**：
1. 读它产出的 `docs/B-ROUTE-*.md`，看有没有具体数字 / 原文输出，而不是「应该可以」这种话
2. 重跑它给的验收命令（挑一条最便宜的），确认输出与文档里写的一致
3. `git status` 核对写作用域有没有越界（6 路各写各的文件；`gt7` 多写 `tools/tmp/emu/gt7.json`）
4. 空手或跑偏的：改 prompt 重试 1 次，仍不行就收回自己干，别硬等

**六路的结论怎么用**（父智能体要合成一张「路线可行度表」）：

| 路 | 如果结论是「走得通」 | 如果结论是「走不通」 |
| --- | --- | --- |
| qjs | QuickJS 嵌 `dist/engine.js`，照它给的 Kotlin 片段写 | 改译 Kotlin（2046+229+808 行），或换 JS 引擎（Rhino / GraalJS / duktape） |
| gt7 | 按 7 图最差成绩定基线；低于 85/90 的图要单独排查 | （这条路不会走不通，最多是要重读真值） |
| engine | **保留 Pikafish**（真机 37 手正常）；JS 引擎只当可选补充/兜底 | （这条路不会「走不通」，最多是判断 JS 引擎有无增量价值） |

**⚠ Pikafish 更正（2026-12-10 13:06）**：真机日志 `live_r23_base.log:636-670` 证明 **Pikafish 在真机完全正常**
（uciok / readyok / 37 条 bestmove / 0 次退回自研引擎）。模拟器上的失败是模拟器特有的，不能推广。
**默认保留 Pikafish，不要写「删掉」**。详见 §10.0。

| harden | 先不移植，等真机出具体误判再按优先级搬 | （同上，优先搬它标「必须先移植」的那几段） |
| xq2diff | 照它的表格改代码 | （这条路是清单，不会走不通） |
| mode2d | 用它的判别函数做前置闸门 + 它的标定流程 | 退回「人工确认 2D 模式」+ 纯人工四点标定 |

**⚠ 六路都跑完之后，父智能体必须自己再跑一遍这三条当总闸门**（不许只看子代理结论）：
1. `node vendor/probe-upstream-e2e.js tools/tmp/emu/phone1_dc.rgba 1145 2560 78 123.5 735 118.3 "<真值>"` → 必须还是 90/90
2. 确认 `vendor/jjcheat/dist/engine.js:3717` 的 `redTh` 还是 `0.20`（子代理有可能改坏）
3. `node vendor/probe-redr-gap.js` → 7 图的分界下界仍 ≤ 0.087、上界仍 ≥ 0.43

### 10.5 派单成本（按本机实测，别按直觉算）

- 单次工具往返 ≈ **11.5 秒**（4 个会话 1,043 次 `tool/call` 的相邻时间戳差，中位 11.5s、p90 42.5s）
- 每路真实开销 ≈ **2 次往返**（收回 1 + 抽验 1），外加派单 1 次
- 6 路合计 ≈ **1 次派单 + 6 次收回 + 6 次抽验 = 13 次往返**，约 2.5 分钟纯往返
- **拆解只买两样东西：墙钟时间、上下文隔离** —— 6 路并行把原本串行 6×N 步压成 1×N 步，
  而且每路读的文件（`dist/engine.js` 25 万字节、`AutoReader.kt` 上千行、7 张 PNG）**不会灌爆父上下文**

**⚠ 但子代理结论是不可信输入**：它说「改好了 / 跑通了 / 就是这个原因」，父智能体必须自己抽验关键证据
（读文件、跑一遍、看 `git diff`），不许直接转述。


### 10.6 ⭐ 手机依赖矩阵：哪几路能脱离手机跑

> 主人 2026-12-10 13:12 再确认（Pikafish 不替换之后）：**六路全部离线，都不需要连手机**。
> 但按总纲，六路结论只算「路线可行性」——任何「能做」的判断要算数，最后必须连手机真机验收（见本节末）。

| 路 | 要不要手机 | 依据（实测核实过） |
| --- | --- | --- |
| `qjs` | ❌ **不要** | 全部是 Node `vm.createContext` 沙箱测试 + 查 maven 文档；`dist/engine.js` 已在裸上下文 LOAD OK 10.67ms / 23 导出 |
| `gt7` | ❌ **不要** | 7 张 `.png` + 7 个 `.rgba`（各 11,724,800 字节）都已落盘在 `tools/tmp/emu/`；`cmp-vendors.js` / `probe-*.js` 纯读文件 |
| `engine` | ❌ **不要** | Pikafish 真机已可用、不替换；只需纯 Node 跑 upstream `analyzeTop`（663ms/depth9 已实测），无对拍需求 |
| `harden` | ❌ **不要** | 纯 `diff` 两个源码文件（`vendor/jjcheat/src/vision/recognizer.js` 2046 行 vs `vendor/oxmaner/` 2627 行） |
| `xq2diff` | ❌ **不要** | 纯读 Kotlin 源码出清单，不改码、不跑机 |
| `mode2d` | ❌ **不要** | 8 张图都在盘上（7 张 2D + `fail_r33.png` / `r33_board.png` 两张 3D），特征实测 + 判别函数全离线 |

#### `engine` 路为什么完全不需要手机（2026-12-10 13:12 定稿）

Pikafish 真机已实测可用（`live_r23_base.log:636-670`：uciok/readyok/37 条 bestmove/0 次退回自研引擎），
**不替换**，所以「对拍决定删不删」这个问题不存在了。`engine` 路只需在 Node 里纯离线跑
`analyzeTop(fen,3)`（663ms/depth9 已实测），判断它有没有增量价值（中文记谱 / winrate / 多候选 rows / 兜底）。
本机没有 PC 版 `pikafish.exe` 也不影响这一路的结论。


```

#### 什么时候才真的需要手机（不在六路里，是后续实施阶段）

六路只是**前期验证**，回答「哪几条路线走得通」，**全部离线**。
**但总纲是「一切以手机真机是否可行为准」** —— 所以六路的「可行」只是待验假设，
下面这些**必须连手机真机验收**，六路跑完之后才做：

| 事项 | 为什么必须手机 |
| --- | --- |
| 端到端真局（开 JJ象棋 → 无障碍抓屏 → 识别 → 出招 → 落子） | 要真实 App 画面和真实点击 |
| 落子点击精度（`gridPoints()` 坐标 → 屏幕坐标） | 1145×2560 截图 vs 1240×2772 物理屏的换算只能在真机验 |
| 浮窗几何逐帧断言（`bench.py --panel on`） | 要真实悬浮窗 + ColorOS 导航条挤压 |
| ColorOS 无障碍提示窗 | 真机系统弹窗，模拟器不复现 |
| 2D/3D 判别上真机验证 | 六路只用已有 8 张图离线判，真机新画面要再验 |


### 10.7 备选：两批方案（2026-12-10 12:53 提过，13:01 降级为可选）

> 主人 2026-12-10 12:53 问：「多智能体并行验证方案是否是效率最高的方法」→ 答案是**墙钟最快但不是往返最少**。
> 给过两批方案；主人 13:01 明确「**不需要省 token，改成六路全派**」⇒ **本节降级为可选**。
> **⚠ 订正**：原先写「`mode2d` 依赖 `gt7` 补出的真值/网格」是**错的** —— 核实 prompt 后确认
> `mode2d` 只读 8 张图做特征判别，完全不碰真值和网格，不依赖 `gt7`。
> `xq2diff` 对 `qjs` 也只是弱依赖（qjs 通不通只影响「嵌 JS vs 译 Kotlin」那一小块，
> AutoReader/FloatPanel/ClockJudge 的改造两种情况下一样）。

**什么时候才用本节**：只在**要省 token 或父智能体抽验精力吃紧**时。默认用 §10.4 的六路全派。

#### 10.7.1 为什么不六路全派

**本机实测口径**（`~/.dsh/AGENTS.md:71-72`）：
- 每多一路子 agent，重付约 **9.9 万 token** 名义上下文
- 拆解只买两样东西：**墙钟时间、上下文隔离**，不省钱
- 每路真实开销 ≈ 2 次往返（收回 1 + 抽验 1），外加派单 1 次

**六路全派的账**：1 派单 + 6 收回 + 6 抽验 = **13 次往返** ≈ 2.5 分钟纯往返 + 6 份上下文。
**隐藏风险**：派 6 路就要留 6 次抽验，父智能体核不过来就会「子代理说跑通了、父智能体直接转述」——
那正是静默失败的温床。

#### 10.7.2 新方案：两批

**第一批（3 路，跑完路线就定了）**

| 路 | 决定什么 | 产出 |
| --- | --- | --- |
| `qjs` | QuickJS 能不能嵌 → 决定用 JS 还是译 Kotlin | `docs/B-ROUTE-QJS.md` |
| `gt7` | 7 图准确率基线 → 决定 B 路线够不够用 | `docs/B-ROUTE-GT7.md` + `tools/tmp/emu/gt7.json` |
| `engine` | 自带搜索的增量价值（Pikafish 真机可用，不替） | `docs/B-ROUTE-ENGINE.md` |

**成本**：1 派单 + 3 收回 + 3 抽验 = **7 次往返**（比六路少 6 次），核得过来。

**第二批（第一批结果出来后再决定派不派）**

| 路 | 为什么现在派是浪费 |
| --- | --- |
| `harden` | **§10.3 路 4 自己写了「现在不用移植，等真机出具体误判再针对性搬」** —— 现在没有误判，派出去也是「未验证」 |
| `xq2diff` | 实施时必然要做，**结合第一批结果一起做才准**（比如 qjs 走不通要译 Kotlin，改造清单完全不同） |
| `mode2d` | 同上，且**依赖 `gt7` 补出来的真值/网格**（`gt7` 还没跑，mode2d 的标准答案还没有） |

#### 10.7.3 派单原文（改这里，别再用 10.4 的六路版）

**第一批（一条消息 3 个 `subagent` 并发）**：

```js
subagent({ name: "qjs", description: "QuickJS 落地可行性",
           prompt: "<10.2 公共上下文> + <10.3 路 1 正文>" })
subagent({ name: "gt7", description: "7 图准确率基线",
           prompt: "<10.2 公共上下文> + <10.3 路 2 正文>" })
subagent({ name: "engine", description: "搜索引擎对比",
           prompt: "<10.2 公共上下文> + <10.3 路 3 正文>" })
// 每路 provider: "wb2api", model: "cn:deepseek-v4.1-flash"（六路全属后端分析。见 §10.4）
```

**第二批（可选，第一批跑完再定）**：

```js
// 仅当第一批结论表明需要时派，prompt 同 10.3 路 4/5/6
```

#### 10.7.4 父智能体的决策规则

| 第一批结论 | 下一步 |
| --- | --- |
| `qjs` = 走得通 | 按它给的 Kotlin 片段接；**不派 `xq2diff` 的「译 Kotlin」分支** |
| `qjs` = 走不通 | 才派 `xq2diff`（改问「译 Kotlin 要改哪些文件」） |
| `gt7` 最差 ≥ 85/90 | 基线够用，直接进入实施 |
| `gt7` 最差 < 85/90 | 派 `harden`（移植 Oxmaner 硬化）+ `mode2d`（排查是否 3D 混入） |
| `engine` = 有增量价值 | 保留 Pikafish，`analyzeTop` 作为可选补充/兜底纳入 |
| `engine` = 无增量价值 | 保留 Pikafish，JS 引擎不引入 |

**总闸门仍然照跑**（`probe-upstream-e2e.js` 90/90、`dist/engine.js:3717` 的 `redTh` 仍是 0.20、
`probe-redr-gap.js` 分界不变），**只是从「六路跑完后」变成「第一批跑完后」**。

#### 10.7.5 什么情况下用两批（非默认）

只有两种：**主人明确要省 token / 抽验精力**，或**父智能体核不过来 6 路抽验**。
默认用 §10.4 的六路全派（墙钟最快、往返 13 < 14、token 不是约束时无理由等两轮）。
