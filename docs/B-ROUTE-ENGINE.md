# 路 3 · engine：upstream JS 搜索引擎有没有增量价值

日期：2026-12-16　范围：只做离线判断，不接手机、不改源码。

**结论：保留 Pikafish，JS 引擎不进 APK，只当可选补充（更准确地说：现在连"补充"都不必带）。**

---

## 0. 一句话版

1. Pikafish 在 xq2 里接得完整、真机实测能用（`UciEngine.kt` + `PikafishHost.kt`，两实例、MultiPV 3、真机日志 48 条 bestmove、0 条失败/退回）。
2. upstream 的 `analyzeTop` 纯 Node 就能跑（无任何二进制依赖），但它的字段（chinese / winrate / 多候选）xq2 已经全有：`Notation.move` 出中文记谱、`EvalText.winRate` 算胜率、`PikafishHost.analyzeMulti`（MultiPV=3）给多候选。
3. 它的候选表 `rows` 的分数/胜率**符号是反的**（实测证据见 §3.4），`rows` 里也没有 mate / pv。
4. 坐标和 Pikafish **不是同一套**：行号镜像（`rank_std = 9 - rank_js`），直接喂/直接接会把棋盘上下颠倒。
5. xq2 已经有 Kotlin 自研引擎做兜底（`MainActivity.kt:260-267`、`Scorer.kt:66`），再塞一个 JS 引擎还要额外带 JS 运行时（app 里目前没有任何 JS/WebView 运行环境）。

---

## 1. Pikafish 在 xq2 里怎么接的

### 1.1 入口与握手

| 文件 | 关键行 | 干什么 |
|---|---|---|
| `engine/src/main/kotlin/xq/UciEngine.kt` | `start()` 55-91 | `uci`→等 `uciok`；`setoption name Threads/Hash/EvalFile`；`isready`→等 `readyok` |
| `UciEngine.kt` | `search()` 106-152 | 每次搜索前 `stop`+`isready` 对齐流；`MultiPV` 变了才重设；`position fen $fen`；`go depth $depth movetime $movetimeMs` |
| `UciEngine.kt` | `parseScore()` 205-222 | 解析 `info depth .. score cp N / score mate N .. pv ..` |
| `UciEngine.kt` | `Info` 24-31 | `bestMove, scoreCp, mateIn（正=我方能几步杀）, depth, pv, elapsedMs` |
| `app/.../PikafishHost.kt` | `engine()` 81-146 | 二进制来自 `nativeLibraryDir/libpikafish.so`（Android 10+ W^X，不能从 filesDir exec），NNUE 解包到 `filesDir/pik/pikafish.nnue` |
| `PikafishHost.kt` | 122-127 | 0 号实例（真搜/求招）：8 核 6 线程、256MB 哈希；1 号（预判）：2 线程 32MB |
| `PikafishHost.kt` | `analyze()` 231-250 | 失败自动重试/重建一次，最终返回 null 交由上层回退 |
| `PikafishHost.kt` | `analyzeMulti()` 279-290 | `MultiPV` 版，预判与浮窗候选用 |
| `app/.../MainActivity.kt` | 232 / 260-267 | 先 `PikafishHost.analyzeMulti(..., 3)`，拿不到就 `Engine(snapshot, ttBits=16).think(...)` 自研引擎 |
| `app/.../AutoDriver.kt` | 93 / 1012 | 预判 `analyzeMulti`（3 候选）、主招 `analyze` |
| `app/.../Scorer.kt` | 62 / 66 | 算分也是 Pikafish 优先、自研引擎兜底 |
| `app/.../PikafishHost.kt` | 151-193 | 另有电脑桥 `RemoteEngine`（`tools/pcbridge.js`），默认关 |

### 1.2 真机实测（已有日志，本轮未连手机）

`tools/tmp/emu/live_r23_base.log:636-670`：

- 636-640：`Pikafish 用 nativeLibraryDir 里的二进制 ... libpikafish.so`、`启动参数：线程=6 哈希=256MB 核心=8`
- 649-660：`uciok` 前完整 option 表；661：`readyok`；662：`引擎已就绪`
- 664：`发送 position fen rnbakabnr/9/1c5c1/... w - - 0 1`；669：`bestmove c3c4 ponder h7e7`
- 全文件统计：`bestmove` 48 行，`退回自研|起不来|没给出着法|抛异常|进程退出` 0 行。

**结论：真机 Pikafish 完全可用，默认方案保持保留 Pikafish。**

### 1.3 Pikafish 的坐标约定（实测自真机日志）

- FEN：标准象棋 FEN，黑方在上、红方在下（日志里就是 `rnbakabnr/.../RNBAKABNR`）。
- 走法串：标准 UCCI，**红底线的 rank 是 0，黑底线是 9**。证据：开局 FEN 红先，Pikafish 输出 `bestmove c3c4`——c3 是红兵（屏幕从下往上第 3 行、c 列），c3→c4 是红兵进一，合法。
- xq2 自己的 `Notation` 同标准：`Notation.sqName` = `('a'+c) + (9-r)`（r 是屏幕行，0=最上）；`Notation.parseUcci` = `(9 - digit)` 还原屏幕行（`engine/src/main/kotlin/xq/Notation.kt:11-25`）。

---

## 2. upstream analyzeTop 纯离线实测

直接用 Node 跑 `vendor/jjcheat/dist/engine.js`（不需要任何引擎二进制）：

```bash
NODE=C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/node/bin/node.exe
$NODE -e "const E=require('./vendor/jjcheat/dist/engine.js'); console.log(JSON.stringify(E.analyzeTop(FEN,{timeMs:1200,count:8}),null,1))"
```

### 2.1 手机真局（`phone1_dc` 真值 FEN）实测原文

FEN = `rnbakab2/9/1c2c1n2/p1p1p1p1p/9/6P2/P1r1P3P/1CN2CN2/9/R1BAKABR1 w - - 0 1`

`analyzeTop(fen, {timeMs:1200, count:8})`，wall 1001ms：

```json
{"bestmove":"c9e7","score":-170,"depth":7,"nodes":661646,"ms":465,
 "rows":[
  {"move":"f7f6","chinese":"炮四进一","score":722,"winrate":0.9845741735991271,"depth":6},
  {"move":"a6a5","chinese":"兵九进一","score":662,"winrate":0.9783482271435652,"depth":5},
  {"move":"i6i5","chinese":"兵一进一","score":662,"winrate":0.9783482271435652,"depth":5},
  {"move":"b7b9","chinese":"炮八退二","score":662,"winrate":0.9783482271435652,"depth":5},
  {"move":"e6e5","chinese":"兵五进一","score":660,"winrate":0.9781030013517666,"depth":4},
  {"move":"b7b8","chinese":"炮八退一","score":650,"winrate":0.9768355779567848,"depth":5},
  {"move":"b7a7","chinese":"炮八平九","score":648,"winrate":0.9765736302784175,"depth":5},
  {"move":"b7b6","chinese":"炮八进一","score":612,"winrate":0.9713339041975821,"depth":5}]}
```

`analyzeTop(fen, {timeMs:1200, count:3})`，wall 1096ms：

```json
{"bestmove":"c9e7","score":-172,"depth":8,"nodes":986769,"ms":666,
 "rows":[
  {"move":"e6e5","chinese":"兵五进一","score":722,"winrate":0.9845741735991271,"depth":6},
  {"move":"a6a5","chinese":"兵九进一","score":630,"winrate":0.9740823468931378,"depth":7},
  {"move":"i6i5","chinese":"兵一进一","score":630,"winrate":0.9740823468931378,"depth":7}]}
```

`analyzeTop(fen, 3)`（**数字当 opts 会被忽略**，见 §2.2）：wall 1029ms，depth 9，rows 8，best c9e7。
（lead 给的 `analyzeTop(fen,3)` 实测 `depth:9, nodes:1473883, ms:663, bestmove:c9e7` 同源。）

### 2.2 接口行为（实测）

- `opts` 必须是对象 `{timeMs, count, depth}`；传数字（`analyzeTop(fen, 3)`）时 `o.timeMs || 1200` 全是默认值，`count` 默认 8。源码 `engine.js:1448-1450`。
- `timeMs` 下限 120；`count` 夹在 3..12；`depth`（快速搜索深度上限）夹在 4..10。
- 返回的 `ms` 只是「最优着那一搜」的耗时（465/666ms），不是总耗时（wall 1001/1096ms）；`nodes` 包含所有 probe 搜索。
- **开局库会拦截**：开局 FEN 直接返回 book 结果，不走搜索：
  `{"bestmove":"h7e7","score":0,"depth":0,"nodes":0,"ms":0,"book":1,"rows":[{"move":"h7e7","chinese":"炮二平五","score":0,"winrate":0.5,"depth":0}]}`。
- 非法 FEN（`"garbage"`）不抛异常，返回 `{"bestmove":"","score":0,"depth":0,"nodes":0,"ms":0,"rows":[]}`。
- 这个 FEN 上 `analyzeTop` 最优着 `c9e7`、分数 -170（红劣），候选表第一名却是 炮四进一 +722 / 胜率 0.985——**最优着和候选表互相打架**（见 §3.4）。
- 耗时量级：1.2s 预算下实际 ~1.0-1.1s，depth 7-9，节点 0.66M-0.99M。对照 `PikafishHost.kt:109-115` 真机实测注释：8 核 6 线程 3 秒稳定到 d22~d25。**JS 引擎深度差 15 层以上量级。**

---

## 3. 字段含义与增量价值清单

### 3.1 字段（实测）

`analyzeTop` 返回：`bestmove, score, depth, nodes, ms, rows[]`；
`rows[]` 每项：`move, chinese, score, winrate, depth`（实测 `Object.keys` 只有这 5 个）。
- **没有 `mate`**。
- **没有 `pv`**。

`analyzeFen(fen, ms)` 才带 `pv`/`mate`（实测：`{"bestmove":"c7e8","chinese":"马七退五","score":-174,"scoreText":"-1.74","winrate":26.9,"depth":8,"pv":["c7e8","e2e6",...],"nodes":413386,"mate":0,"from":65,"to":76}`）；且它的 `winrate` 是 **0..100** 百分数，和 `analyzeTop` rows 的 **0..1** 小数不是同一量纲（同一个 `scoreToWinrate` 而已，包装层乘了 100 再四舍五入到 0.1）。

### 3.2 winrate 公式（源码 + 实测）

`engine.js:1427-1430`：
```js
function scoreToWinrate(cpRed, sideToMove) {
  const v = Math.max(-1500, Math.min(1500, cpRed));
  return 1 / (1 + Math.pow(10, -v / 400));
}
```
- 量纲 **0..1**（实测 0.9846 / 0.9783），`10^(-v/400)` 的逻辑斯蒂；±1500 cp 外截断。
- 第二个参数 `sideToMove` 传了但**函数里没用**。
- `best.score` 实测是红方视角（下面 §3.4 四个对称局面：红多一车走红 +1284、走黑 +882；红少一车走红 -878、走黑 -1286，符合红方视角）。
- **xq2 已有等价物**：`EvalText.winRate(redCp)` = `100/(1+exp(-WDL_K*cp))`（`engine/src/main/kotlin/xq/EvalText.kt`，全工程统一入口，`EvalBus.kt:22` 转发）。JS 这个 0..1 版本的胜率对 xq2 没有新增信息。

### 3.3 rows 里的坐标与记谱

- `move` 是 upstream 自己的 ucci：**行号 = 屏幕行（黑底=0，红底=9）**。实测 `isLegalMove(start,'h7e7')=1`、`isLegalMove(start,'h2e2')=0`；`moveInfo(start,'h7e7')={"chinese":"炮二平五","from":70,"to":67}`（70=7*9+7）。
- 同一着 Pikafish 写 `h2e2`（`isLegalMove(start,'c3c4')=0`，因为 c3 在 upstream 坐标系是空位）。**换算式：`rank_std = 9 - rank_js`，列一样。**
- `chinese` 是中文记谱，基本可用（"炮二平五"），黑方用全角数字（"马２进１"）——xq2 的 `Notation.move` 已有同功能且黑方用半角数字，还不依赖 JS。

### 3.4 实测发现的硬伤：rows 分数/胜率符号反了

四个对称局面（只删一个车）实测，`analyzeFen` 的 score 是红方视角（不妨当基准）：

| 局面 | 谁走 | analyzeFen score | analyzeTop best / score | analyzeTop rows（其余候选） |
|---|---|---|---|---|
| 红多一车 | w | b7b0 +1273 | b7b0 / +1284 | `[b7b0 1284, i6i5 -868, a6a5 -871]` |
| 红多一车 | b | b2c2 +882 | b2c2 / +882 | `[b2c2 882, b0a2 -886, b0c2 -977]` |
| 红少一车 | w | b7c7 -874 | b7e7 / -878 | `[b7b6 1275, a6a5 1273, i6i5 1273]` |
| 红少一车 | b | b2b9 -1289 | b2b9 / -1286 | `[c0e2 889, b0c2 863, c0a2 852]` |

看后两行：红少一车（红必劣）时，非最优候选分数全是正数 +889/+1275 且 winrate 0.99；红方视角下明显是反的。源码 `engine.js:1520` 是 `push(m, -r.score, r.depth)`，注释说"必须取反，probe 搜的是对手走完的局面、r.score 是对手视角"——但实测 `search` 返回的是**红方视角**（`analyzeFen` 直接透传 `res.score` 在黑走局面给出 +882 = 红多一车，说明 search 恒红方视角），于是这个取反把非最优候选的符号翻反了。`rows` 按 score 降序排序，结果**红劣局面时把最差着排最前**。

后果：
- `bestmove` 还是对的（来自 best 搜索），但 `rows` 的分数/胜率/排序不可信；
- 红优局面里最优行（来自 best.score）和非最优行（取反后）正好符号相反，看起来"最优一骑绝尘、其余全崩"，其实是 bug；
- 黑方走子时 rows 的胜率是红优上翻成 0.99 这种值。

**也就是说：如果只为 rows（多候选+winrate）而引入 JS，等于引入一个实测有符号 bug 的表。**

---

## 4. 增量价值清单（逐项对照 xq2 现状）

| upstream JS 能力 | 实测内容 | xq2 是否已有 | 结论 |
|---|---|---|---|
| 中文记谱 `chinese` | "炮二平五" / "马２进１" | 已有 `Notation.move`（`engine/.../Notation.kt`），覆盖前/后、进/退/平、马相仕按落点 | **无增量** |
| 胜率 `winrate` | 0..1 逻辑斯蒂 `1/(1+10^(-cp/400))` | 已有 `EvalText.winRate` 0..100（含定性词阈值） | **无增量** |
| 多候选 `rows` | 3..12 个候选 | 已有 `PikafishHost.analyzeMulti(..., 3)`（MultiPV）→ `MainActivity.kt:232-250` / `AutoDriver.kt:93` / `Scorer.kt:62` | **无增量**，且 JS 的 rows 有符号 bug |
| mate | `analyzeTop.rows` 里没有；`analyzeFen` 有 | Pikafish `parseScore` 直接拿 `score mate N`，且带回 `mateIn` | **无增量**（还少字段） |
| pv | `analyzeTop.rows` 里没有；`analyzeFen` 有 `pv[]` | Pikafish `parseScore`/`search()` 给 `pv`，`AutoDriver.kt:1039` 已用 `Explain.pvChinese` | **无增量**（还少字段） |
| 合法性/着法信息 `isLegalMove/moveInfo` | 有 | Kotlin `Position.generateLegal`、`Notation.move` 已有 | **无增量**，且坐标是反的 |
| 开局库 `book` | 开局直接返回 `h7e7` 0 分 0.5 胜率 | 无（但有 `ReplyBook.kt` 对手应招库；Pikafish 自己有 NNUE，不需要这个） | 已知局面库，价值低；真要比也不是 Pikafish 的对手 |
| 离线/无二进制可跑 | Node 直接跑 | 桌面端有价值（测试/回归脚本）；Android 端要带 JS 运行时（QuickJS/J2V8 等），app 目前**没有任何 JS 运行时**（`app/src/main/java/com/xq/assist/*.kt` 无 WebView/QuickJS 引用，assets 只有 `pik/`、`tpl/`、`jj_piece_model.onnx`、`poscache.txt`） | **进 APK 成本高、收益低** |
| 当兜底（模拟器 / 某台设备 Pikafish 起不来） | 能跑 | **已有自研 Kotlin 引擎** `xq.Engine` 兜底：`MainActivity.kt:260-267`、`Scorer.kt:66`、`AutoDriver.kt:424` 注释（12:36 实测退回过自研 d6） | **不需要第三套兜底** |
| 棋力 | 1.2s → depth 7-9、0.66-0.99M 节点 | 真机 Pikafish 3s → d22-25（`PikafishHost.kt:109-115` 实测注释）；手机 6 线程 ~795k nps（同上） | JS 明显更弱 |
| 代码体积 | `src/cst/{constants,position,notation,eval,search}.js` = 153+484+74+247+561 = **1519 行**（eval+search 只是其中 808 行），还要 book 数据；打包好的 `dist/engine.js` 整包 5015 行 / 247,885 字节（含视觉识别 2200+ 行） | — | 只抽搜索引擎也要 ~1500 行 + JS 运行时 |

---

## 5. 坐标约定结论（问题 4 的明确回答）

- **FEN 同一套**：都是黑上红下、10 行 9 列（`0`=空、`b`/`B` 等标准字母），upstream `Position(fen)` 与 Pikafish `position fen` 可以吃同一个 FEN 字符串。实测 upstream 的 `analyzeTop` 对标准 FEN 开局给出 book 着 `h7e7`（= 炮二平五），FEN 解析方向是对的。
- **走法 ucci 不是同一套**：upstream 的 rank 数字 = 屏幕从上往下的行号（0=黑底线，9=红底线）；Pikafish / xq2 `Notation` 的 rank = 从红底线往上（0=红底线，9=黑底线）。**rank 镜像**：`standard_rank = 9 - upstream_rank`。
- 实测锚点：同一开局炮二平五，upstream 写 `h7e7`（`isLegalMove(start,'h7e7')=1`），Pikafish 写 `h2e2`（`isLegalMove(start,'h2e2')=0`）；Pikafish 真机日志 red pawn 走 `c3c4`，upstream 坐标下是非法（`isLegalMove(start,'c3c4')=0`）。
- upstream 的 `moveInfo` 里 `from/to` 是 `row*9+col`（row=屏幕行）：`h7e7` → `from:70,to:67`，与 xq2 `Position` 的 `row*9+col` 反而一致（xq2 内部也是屏幕行 0..9，`Notation.sqName` 再转 9-r）。所以接 xq2 内部结构时，`from/to` 可直接用、走法字符串必须镜像。

---

## 6. 最终判断

**保留 Pikafish，JS 只当可选补充；没有硬证据表明 JS 更强，反而是实测更弱且候选表有符号 bug。**

理由（按权重）：
1. **Pikafish 真机实测可用**（`live_r23_base.log` 48 条 bestmove、0 退回），线程 6 / 哈希 256MB，3 秒 d22-25；JS 引擎 1.2s d7-9。量级差 15 层。
2. **JS 能"补充"的三个字段 xq2 全有**：中文记谱（`Notation.move`）、胜率（`EvalText.winRate`）、多候选（`PikafishHost.analyzeMulti` MultiPV=3）。mate/pv 是 JS 的 `analyzeTop` 缺的（只在 `analyzeFen` 有），不是它的强项。
3. **抖动兜底已有自研 Kotlin 引擎**（`MainActivity.kt:260-267` / `Scorer.kt:66`），JS 再进来是第三套引擎 + 新 JS 运行时，纯增成本。
4. **坐标不一致**（rank 镜像），接入还要维护转换层。
5. **候选表实测有 bug**：非最优 rows 分数/胜率符号取反（§3.4 四个对称局面数据），红劣时把最差着排最前。

### 可选的"补充"用法（不修改本次代码，建议性）

- **桌面测试/回归工具**：Node 直接跑 `analyzeTop`/`analyzeFen`（0 依赖、不用安卓、不用 NNUE），可在 CI 里给「识别到的 FEN 是否走法合理」做交叉校验。这是它唯一比较干净的增量；不需要进 APK。
- 若将来真要做「没有 Pikafish 也没有自研引擎的设备」的极端兜底，JS 引擎的 `analyzeFen`（带 pv/mate）比 `analyzeTop` 更合适，但必须：① 先修 `push(m, -r.score)` 的符号 bug；② 用 `isLegalMove` 校验前做 rank `9 - r` 转换；③ 补一个 JS 运行时依赖评估。现阶段**不建议做**。

---

## 7. 复现命令（都可直接跑，无需手机/二进制）

```bash
cd E:\system\Desktop\xq2
NODE="C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/node/bin/node.exe"

# 1) 手机真局 analyzeTop 原文
"$NODE" -e "const E=require('./vendor/jjcheat/dist/engine.js');const f='rnbakab2/9/1c2c1n2/p1p1p1p1p/9/6P2/P1r1P3P/1CN2CN2/9/R1BAKABR1 w - - 0 1';console.log(JSON.stringify(E.analyzeTop(f,{timeMs:1200,count:8})))"

# 2) 坐标互换性
"$NODE" -e "const E=require('./vendor/jjcheat/dist/engine.js');const s='rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1';console.log('h7e7',E.isLegalMove(s,'h7e7'),'h2e2',E.isLegalMove(s,'h2e2'),'c3c4',E.isLegalMove(s,'c3c4'))"

# 3) rows 符号 bug（红少一车，红走；rows 非最优行应为负，实测为正）
"$NODE" -e "const E=require('./vendor/jjcheat/dist/engine.js');const f='rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/1NBAKABNR w - - 0 1';console.log(JSON.stringify(E.analyzeTop(f,{timeMs:500,count:3})))"
```
