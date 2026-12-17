# 路 3 · engine：upstream JS 搜索引擎有没有增量价值（2026-12-17 实测版）

日期：2026-12-17　范围：纯离线判断（Node 直接跑 + 源码/日志核对），不连手机、不改 vendor/app/engine 任何源码。
测量机：Windows 本机；Node v24.22.3（`C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/node/bin/node.exe`）。

**结论：保留 Pikafish，JS 只当可选补充（桌面离线校验用，不进 APK、不替换 Pikafish、也不替换现有自研兜底）。**
没有硬证据表明 JS 更强；本轮实测反而给出 JS 更弱、结果不稳、候选表符号错的数字。

---

## 0. 一句话版

1. **Pikafish 在 xq2 里接得完整，真机日志实测可用**：`live_r23_base.log` 里 `uciok` 2 次、`readyok` 72 次、`bestmove` 48 条，`退回自研|起不来|没给出着法|抛异常|进程退出` 全部 **0** 条；启动参数 6 线程 / 256MB 哈希 / 8 核。
2. **upstream `analyzeTop` 纯 Node 离线可跑，不需要任何引擎二进制**：同一手机真局 FEN，`{timeMs:1200,count:8}` 实际 wall 961ms → `bestmove c9e7, score -170, depth 7, nodes 494818`。但同一 FEN 连跑 5 次，bestmove 在 `c9e7`/`g9e7` 之间跳、depth 5–8、score −212~−170，**不稳定**。
3. **它声称的增量字段 xq2 全有**：`chinese` ↔ `Notation.move`（`engine/.../Notation.kt:36`）、`winrate` ↔ `EvalText.winRate`（`engine/.../EvalText.kt:24`）、多候选 `rows` ↔ `PikafishHost.analyzeMulti(..., 3)`（`PikafishHost.kt:279`，`MainActivity.kt:232` / `Scorer.kt:62`）。**`analyzeTop` 没有 `mate`、没有 `pv`**（`analyzeFen` 才有）。
4. **rows 实测有符号 bug**：非最优候选的 `score/winrate` 取反了（`dist/engine.js:1520` `push(m, -r.score, ...)`，而 `search()` 已在 `src/cst/search.js:144-145` 把分数归一成红方视角），红劣局面会把最差着排最前，甚至把 `bestmove` 挤出 `rows`（实测 5/5 次 `hasBestInRows=false`）。
5. **坐标不是同一套**：FEN 同一套（黑上红下），但走法串的 rank 数字是镜像的（`rank_std = 9 - rank_js`）。upstream `h7e7` = Pikafish `h2e2` = 炮二平五；upstream `c6c5`（合法）= Pikafish `c3c4`（合法）。
6. **兜底已有两套**：Pikafish 起不来时 xq2 已有自研 Kotlin 引擎 `xq.Engine` 兜底（`MainActivity.kt:251-267`、`Scorer.kt:64-71`、`AutoDriver.kt:983`）。APK 目前**没有 JS 运行时**（`app/build.gradle.kts` 无任何 JS 引擎依赖；assets 只有 `pik/`、`tpl/`、`poscache.txt`；jniLibs 只有 `libpikafish.so`），为了它再带一个 QuickJS/V8 不划算。

---

## 1. 问题 1：Pikafish 在 xq2 里怎么接的

### 1.1 代码链路

| 文件 | 关键行 | 干什么 |
|---|---|---|
| `engine/src/main/kotlin/xq/UciEngine.kt` | `start()` 49-84 | `ProcessBuilder(exe)` → `uci`→等 `uciok`；`setoption Threads/Hash/EvalFile`；`isready`→等 `readyok` |
| `UciEngine.kt` | `search()` 96-146 | 先 `stop`+`isready` 对齐流；`MultiPV` 变了才重设；`position fen $fen`；`go depth $depth movetime $movetimeMs`；按 `multipv` 收每条带 `pv` 的 `info`，等 `bestmove` |
| `UciEngine.kt` | `parseScore()` 197-213 | 解析 `info depth D ... score cp N` / `score mate N`；`Info(bestMove, scoreCp, mateIn, depth, pv, elapsedMs)`（29-36） |
| `app/.../PikafishHost.kt` | `engine()` 81-146 | 二进制用 `nativeLibraryDir/libpikafish.so`（Android 10+ W^X，不能从 filesDir exec）；NNUE 解包到 `filesDir/pik/pikafish.nnue` |
| `PikafishHost.kt` | 117-128 | 0 号实例：8 核→6 线程、哈希 256MB；1 号（预判）：2 线程、32MB |
| `PikafishHost.kt` | `analyze()` 231-250 | 失败自动重试/重建一次，最终 null 交上层回退 |
| `PikafishHost.kt` | `analyzeMulti()` 279-290 | MultiPV 版候选（`search(fen, depth, ms, multiPv)`） |
| `app/.../MainActivity.kt` | 231-250 | 先 `PikafishHost.analyzeMulti(..., 3)`，返回 list 就映射成 `TopMove(ucci, chinese, redCp, mateRed, depth)`（`TopMove` 定义 96-102） |
| `app/.../MainActivity.kt` | 251-267 | list 为空 → `Engine(snapshot, ttBits=16).think(64, thinkMs)` 自研兜底，`source="自研引擎"` |
| `app/.../Scorer.kt` | 61-72 | 先 `analyzeMulti(..., 3)`；空 → `xq.Engine(...).think(64, ms)` 兜底，注释原话「Pikafish 起不来：退回自研引擎」 |
| `app/.../AutoDriver.kt` | 185-193、175-182 | 思考档位 / 深度映射；`thinkMs` 默认 4000，档位 2000/3000/4000/6000/9000 对应 d16/18/20/22/24 |

### 1.2 真机实测证据（已有日志，本轮未连手机）

`tools/tmp/emu/live_r23_base.log`：

- 636-637：`Pikafish 用 nativeLibraryDir 里的二进制 .../libpikafish.so`、`启动参数：线程=6 哈希=256MB 核心=8`
- 638-653：引擎输出 UCI option 表（Threads/Hash/MultiPV/EvalFile 等）到 `653: Pikafish out: uciok`
- 654：`readyok`；655：`引擎已就绪`
- 656：`发送 position fen rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1 multipv=1`
- 660：`Pikafish out: bestmove c3c4 ponder h7e7`
- 全文件计数（本轮用 `Select-String` 重数）：`uciok` 2、`readyok` 72、`bestmove` 48；`退回自研` 0、`起不来` 0、`没给出着法` 0、`抛异常` 0、`进程退出` 0。

**结论：真机 Pikafish 完全可用；「模拟器上进程退出/UCI 无响应」是模拟器特有，不外推。默认方案保持保留 Pikafish。**

---

## 2. 问题 2：upstream `analyzeTop` 纯离线实测原文（必做）

### 2.1 手机真局 FEN：对象 opts（本轮原文）

FEN（phone1_dc 真值，红先）：
`rnbakab2/9/1c2c1n2/p1p1p1p1p/9/6P2/P1r1P3P/1CN2CN2/9/R1BAKABR1 w - - 0 1`

运行：
```bash
node -e "const E=require('./vendor/jjcheat/dist/engine.js');
const f='rnbakab2/9/1c2c1n2/p1p1p1p1p/9/6P2/P1r1P3P/1CN2CN2/9/R1BAKABR1 w - - 0 1';
const t=Date.now(); const a=E.analyzeTop(f,{timeMs:1200,count:8});
console.log('wall',Date.now()-t); console.log(JSON.stringify(a));"
```

本轮输出（wall 961ms）：

```json
{"bestmove":"c9e7","score":-170,"depth":7,"nodes":494818,"ms":470,
 "rows":[
  {"move":"f7f6","chinese":"炮四进一","score":712,"winrate":0.983675057533446,"depth":5},
  {"move":"a6a5","chinese":"兵九进一","score":662,"winrate":0.9783482271435652,"depth":5},
  {"move":"i6i5","chinese":"兵一进一","score":662,"winrate":0.9783482271435652,"depth":5},
  {"move":"b7b9","chinese":"炮八退二","score":662,"winrate":0.9783482271435652,"depth":5},
  {"move":"e6e5","chinese":"兵五进一","score":660,"winrate":0.9781030013517666,"depth":4},
  {"move":"b7b8","chinese":"炮八退一","score":650,"winrate":0.9768355779567848,"depth":5},
  {"move":"b7a7","chinese":"炮八平九","score":650,"winrate":0.9768355779567848,"depth":4},
  {"move":"b7b6","chinese":"炮八进一","score":612,"winrate":0.9713339041975821,"depth":5}]}
```

key 实测：顶层 `["bestmove","score","depth","nodes","ms","rows"]`；每行 `["move","chinese","score","winrate","depth"]`。

### 2.2 `analyzeTop(fen, 3)`（数字当 opts）

源码 `dist/engine.js:1448-1453`：`const o = opts || {}; const timeMs = Math.max(120, o.timeMs || 1200); const want = Math.min(12, Math.max(3, o.count || 8)); const quickDepth = Math.max(4, Math.min(10, o.depth || 7));`
→ 传数字 3 时 `o.timeMs/o.count/o.depth` 全是 undefined，**全部落默认值**：timeMs=1200、count=8、quickDepth=7（不是 count=3）。

本轮实测（wall 943ms，8 行）：

```json
{"bestmove":"c9e7","score":-172,"depth":8,"nodes":570292,"ms":434,
 "rows":[
  {"move":"f7f6","chinese":"炮四进一","score":722,"winrate":0.9845741735991271,"depth":6},
  {"move":"a6a5","chinese":"兵九进一","score":662,"winrate":0.9783482271435652,"depth":5},
  {"move":"i6i5","chinese":"兵一进一","score":662,"winrate":0.9783482271435652,"depth":5},
  {"move":"b7b9","chinese":"炮八退二","score":662,"winrate":0.9783482271435652,"depth":5},
  {"move":"b7b8","chinese":"炮八退一","score":650,"winrate":0.9768355779567848,"depth":5},
  {"move":"b7a7","chinese":"炮八平九","score":648,"winrate":0.9765736302784175,"depth":5},
  {"move":"e6e5","chinese":"兵五进一","score":630,"winrate":0.9740823468931378,"depth":4},
  {"move":"b7b6","chinese":"炮八进一","score":612,"winrate":0.9713339041975821,"depth":5}]}
```

（lead 早先给的 `analyzeTop(fen,3)` `depth:9,nodes:1473883,ms:663` 与本次同参数、同默认值，数值差异来自按墙钟切停 + 跨调用复用的置换表，见 §2.4。）

### 2.3 `analyzeFen(fen, 1000)`（包装层，带 pv/mate）

`dist/engine.js:5092-5109` 实测输出（wall 754ms）：

```json
{"bestmove":"c9e7","chinese":"相七进五","score":-172,"scoreText":"-1.72",
 "winrate":27.1,"depth":9,
 "pv":["c9e7","b2b6","g7f5","e2e6","c7e6","b6e6","d9e8","e6a6","i6i5","e3e4","f5g3","g2e3"],
 "nodes":471978,"mate":0,"from":83,"to":67}
```

key 实测：`["bestmove","chinese","score","scoreText","winrate","depth","pv","nodes","mate","from","to"]`。
注意 `analyzeFen` 的 `chinese` 是「最佳着法」的中文（相七进五），不是候选表的；`scoreText` 也只在 `analyzeFen` 里有。

### 2.4 时间/深度/稳定性实测

| timeMs | wall(ms) | bestmove | score | depth | nodes | rows 数 |
|---|---|---|---|---|---|---|
| 300 | 707 | c9e7 | −194 | 2 | 92860 | 8 |
| 1200 | 1221 | g9e7 | −200 | 6 | 305660 | 8 |
| 3000 | 2767 | g9e7 | −172 | 9 | 1111934 | 8 |

同一 FEN、同一参数 `{timeMs:1200,count:8}` 连跑 5 次（同进程）：

| 次序 | wall(ms) | bestmove | score | depth | nodes | rows[0] | bestmove 在 rows 里？ |
|---|---|---|---|---|---|---|---|
| 0 | 1030 | c9e7 | −212 | 5 | 153433 | f7f6 712 | **false** |
| 1 | 1048 | c9e7 | −170 | 7 | 412897 | f7f6 712 | **false** |
| 2 | 1256 | c9e7 | −170 | 7 | 372117 | f7f6 722 | **false** |
| 3 | 1321 | g9e7 | −170 | 7 | 360232 | f7f6 722 | **false** |
| 4 | 1288 | g9e7 | −172 | 8 | 390275 | f7f6 722 | **false** |

- 1200ms 预算下实际 wall 1.03–1.32s（因为每个候选 probe 也按预算跑，总耗时 > timeMs）。
- 同局面 5 次：bestmove 两种（c9e7 ×3 / g9e7 ×2）、depth 5–8、score −212~−170。按 1.2s 档位说「稳定 d7-9」不成立。
- `rows` 里**一次都没有包含 bestmove**：`rows.sort((a,b)=>b.score-a.score)` 后 `rows.slice(0, want)` 把负分的最优着挤掉了（原因见 §3.4）。
- 其它边界（实测）：
  - 开局 FEN `analyzeTop(START,{timeMs:600,count:3})` → 命中内置开局库（dist `engine.js:4205-4207` 已 `ENG.setBook(BOOK)`）：
    `{"bestmove":"h7e7","score":0,"depth":0,"nodes":0,"ms":0,"book":1,"rows":[{"move":"h7e7","chinese":"炮二平五","score":0,"winrate":0.5,"depth":0}]}`
  - 非法 FEN `analyzeTop('garbage',{timeMs:300,count:3})` 不抛异常，返回 `{"bestmove":"","score":0,"depth":0,"nodes":0,"ms":0,"rows":[]}`。
  - `dist/engine.js` 当前工作区里 `redTh: 0.20`（`vendor/jjcheat/dist/engine.js:3806`，`src/vision/recognizer.js:2036` 也是 0.20）；fork `vendor/oxmaner/dist/engine.js:3067` 仍是 `0.012`。`analyzeTop` 直接吃 FEN，不进图像分类路径，本节所有数字不受 `redTh` 影响。本轮未改任何文件。

---

## 3. 问题 5：字段含义（winrate 量纲、mate/pv）

### 3.1 winrate

- **`analyzeTop` rows[].winrate = 0..1 小数**。`dist/engine.js:1427-1430`：
  ```js
  function scoreToWinrate(cpRed, sideToMove) {
    const v = Math.max(-1500, Math.min(1500, cpRed));
    return 1 / (1 + Math.pow(10, -v / 400));
  }
  ```
  第二个参数 `sideToMove` 传了但函数里**没用**。本轮实测（直接 require `src/cst/search.js` 的 `scoreToWinrate`）：`-1500=>0.0002, -400=>0.0909, 0=>0.5000, 400=>0.9091, 1500=>0.9998`。
- **`analyzeFen` 的 `.winrate` = 0..100 百分数**（保留 1 位小数）：`dist/engine.js:5101` `winrate: Math.round(res.winrate * 1000) / 10`。实测同一局面 27.1（对应 score −172），红多一车 99.9、红少一车 0.6、开局 53.6。**两个接口不是同一量纲。**
- `analyzeTop` 顶层**没有** winrate 字段（只有 bestmove/score/depth/nodes/ms/rows；book 命中时多 `book:1`）。
- xq2 已有等价物：`EvalText.winRate(redCp)` = `100/(1+exp(-0.00368208*cp))`，0~100，截到 ±2000（`engine/src/main/kotlin/xq/EvalText.kt:15-27`）；工程里浮窗/面板统一走它（`EvalBus.kt`）。

### 3.2 mate / pv

- **`analyzeTop` rows[] 里没有 `mate`、没有 `pv`**：实测每行 key 固定 5 个 `move, chinese, score, winrate, depth`（`dist/engine.js:1486-1492` push 只写这 5 个）。
- `analyzeTop` 顶层也没有 mate/pv：`bestmove, score, depth, nodes, ms, rows`（`dist/engine.js:1533-1540`）。
- **`mate` / `pv` 只在 `analyzeFen`（即 `search`）里**：实测 `analyzeFen` 有 `mate:0`、`pv:(12~13 步)`；`search` 末尾构造 `mate`（`src/cst/search.js:155-157`）。
- xq2 Pikafish 对接层两样都有：`UciEngine.parseScore` 收 `score mate N` → `Info.mateIn`（`UciEngine.kt:29-36,197-213`），`search()` 收 `pv` → `Info.pv`；`MainActivity.TopMove` 也有 `mateRed`（`MainActivity.kt:96-102`）。**JS 的 `analyzeTop` 反而比 Pikafish 对接层少字段。**

### 3.3 score 视角

`search()` 在返回前统一成红方视角：`src/cst/search.js:143-145`
```js
let score = bestScore;
// 报告时换成「红方视角」，方便 UI 直接显示
if (pos.side === C.BLACK) score = -score;
```
`analyzeTop` 的 `best.score` 因此是红方视角；实测四对称局面（下节）交叉印证：红多一车红走 +1289 / 黑走 +881，红少一车红走 −881 / 黑走 −1273，正负方向合理。

### 3.4 实测 bug：rows 非最优候选的 score/winrate 符号反了

`dist/engine.js:1504-1521` 对每个非最优根着法在「对手走子」的局面 `p2` 上跑 `probe.search(p2, budget, quickDepth)`，然后 `push(m, -r.score, r.depth)`。但 `probe.search` 与 `_shared.search` 共用同一个 `Searcher.search()`，**返回前已经把分数归一成红方视角**（`search.js:144-145`）；再取反就变成黑方视角。

四对称局面实测（只删一只黑/红车；`analyzeTop {timeMs:500,count:3}` 与 `analyzeFen(...,500)` 同轮）：

| 局面 | 走子方 | analyzeFen.score（红视角） | analyzeTop best / score | analyzeTop rows（非最优） |
|---|---|---|---|---|
| 红多一车（删黑 a9 车） | 红 | b7b0 +1273 | b7b0 / +1289 | i6i5 −868, b7b6 −876 |
| 红多一车 | 黑 | b2c2 +874 | b2c2 / +881 | b0a2 −886, b0c2 −962 |
| 红少一车（删红 a0 车） | 红 | b7c7 −882 | b7c7 / −881 | i6i5 +1295, b7b6 +1293, a6a5 +1273 |
| 红少一车 | 黑 | b2b9 −1283 | b2b9 / −1273 | b0c2 +878, c0e2 +873, c0a2 +852 |

后两行红优/红劣一目了然：**红劣时非最优候选是正分 +1273~+1295（胜率 0.999），红优时非最优候选是负分 −868/−876（胜率 0.006）**。`rows.sort((a,b)=>b.score-a.score)` 于是在红劣局面把最差着排最前，`rows.slice(0,want)` 还把真正的 `bestmove` 挤掉（§2.4 五次运行 `hasBestInRows=false` 同源）。只有 `bestmove/score` 来自 `best` 搜索，是对的。

**含义：如果只为 `rows` 而引入 JS，等于引入一个实测排序/符号都错的候选表。**

---

## 4. 问题 4：坐标约定——upstream 与 Pikafish 是不是同一套？

**FEN 同一套：都是黑在上、红在下（标准象棋 FEN，10 行 9 列）。走法串（ucci）不是同一套：rank 数字镜像。**

- xq2 / Pikafish 的标准 UCCI：`rank 0 = 红方底线（屏幕最下）`，`rank 9 = 黑方底线（屏幕最上）`。
  - `engine/src/main/kotlin/xq/Notation.kt:11-15` `sqName(sq) = ('a'+col) + (9 - row)`（内部 row=屏幕行 0 最上）；
  - `Notation.kt:19-25` `parseUcci`：`sq = col + (9 - digit)*9`。
  - 真机日志 `live_r23_base.log:660` 开局红先 `bestmove c3c4`（红兵进一，标准 UCCI）。
- upstream：`rank = 屏幕行号（0 = 黑方底线/最上，9 = 红方底线/最下）`。
  - 实测开局 FEN：`isLegalMove(start,'h7e7')=1`（炮二平五）、`isLegalMove(start,'h2e2')=0`；`isLegalMove(start,'c6c5')=1`（兵七进一）、`isLegalMove(start,'c3c4')=0`。
  - `moveInfo(start,'h7e7') = {"chinese":"炮二平五","from":70,"to":67}`；`moveInfo(start,'c6c5') = {"chinese":"兵七进一","from":56,"to":47}` → `from/to = row*9+col`（row 是屏幕行，0 最上），和 xq2 内部 `row*9+col` 一致。
- **换算式：`rank_std = 9 - rank_js`，列字母不变；`from/to` 整数可直接给 xq2 内部用，走法字符串必须逐字节镜像 rank 数字。**
- 对照锚点（同一局面」炮二平五」）：upstream `h7e7`；Pikafish 标准 `h2e2`。同一着红兵进一：upstream `c6c5`；Pikafish `c3c4`。
- 若直接用 upstream 的 `move` 喂 `Notation.parseUcci`，解析出来是棋盘上另一个位置（有时非法、有时是另一个子），**会上下颠倒**。

---

## 5. 问题 3：增量价值清单（逐项对照 xq2 现状）

| upstream JS 能力 | 本轮实测/源码 | xq2 是否已有 | 结论 |
|---|---|---|---|
| 中文记谱 `chinese` | `analyzeTop` 每行都有，红方"炮四进一"、黑方全角"炮２平３"（`src/cst/notation.js`） | 已有 `Notation.move`（`engine/.../Notation.kt:36-80`），`TopMove.chinese`（`MainActivity.kt:98`），黑方用半角数字 | **无增量** |
| 胜率 `winrate` | analyzeTop rows 0..1 逻辑斯蒂 `1/(1+10^(-cp/400))`（±1500 截断） | 已有 `EvalText.winRate` 0..100（`EvalText.kt:24-27`，±2000 截断），全工程统一入口 | **无增量**（量纲还不同） |
| 多候选 `rows` | 3..12 行（`count` 夹在 3..12），每行 move/chinese/score/winrate/depth | 已有 `PikafishHost.analyzeMulti(..., 3)`（`PikafishHost.kt:279-290`）→ `MainActivity.kt:232` / `Scorer.kt:62` / `AutoDriver.kt:93` 用 | **无增量**，且 JS rows 有 §3.4 符号 bug |
| `mate` | analyzeTop **没有**；仅 analyzeFen 有 | Pikafish `UciEngine.parseScore` 给 `score mate N`→`Info.mateIn`，`TopMove.mateRed` 已有 | **无增量，JS 更少** |
| `pv` | analyzeTop **没有**；仅 analyzeFen 有 | Pikafish `search()` 收完整 `pv`（`UciEngine.kt:115-136`），`Info.pv` 已有 | **无增量，JS 更少** |
| 合法性/着法 `isLegalMove/moveInfo` | 有 | 已有 Kotlin `Position.generateLegal` + `Notation.parseUcci/move` | **无增量**，且坐标反向 |
| 开局库 `book` | 开局 FEN 直接返回 `h7e7`/score 0/winrate 0.5，不搜索 | xq2 有 `ReplyBook.kt`（对手应招库），Pikafish 用 NNUE 真搜 | 价值低，不是 Pikafish 对手 |
| 纯 Node 离线可跑（无二进制） | 实测可跑（本节全部数字） | 桌面测试/回归脚本有价值 | **唯一干净的增量：仅限桌面离线校验，不进 APK** |
| 当 Pikafish 起不来时的兜底 | 能跑 | **已有自研 Kotlin 引擎 `xq.Engine` 兜底**（`MainActivity.kt:251-267`、`Scorer.kt:64-71`、`AutoDriver.kt:983`） | **不需要第三套兜底** |
| 棋力 | 1.2s→d5~8；3.0s→d9（本轮同机实测）；1.2s 连跑 5 次结果还会跳 | 真机 Pikafish 6 线程/256MB：`PikafishHost.kt:109-115` 注释实测 3 秒稳定 d22~d25；`live_r23_base.log:636-660` 实机 d 级别着法 | **JS 弱约 13–17 层** |
| 进 APK 的运行成本 | 需要 JS 运行时；`app/build.gradle.kts` 无 JS 引擎依赖，assets 只有 `pik/`、`tpl/`、`poscache.txt`，jniLibs 只有 `libpikafish.so` | 无需再带运行时 | **成本高、收益低** |
| 源码体积 | `src/cst/`：eval.js 7,469B / search.js 17,655B / notation.js 2,549B / position.js 15,347B / constants.js 4,914B / book.js 2,352B；仅 eval+search 约 25KB；dist 单文件 253,947B / 4,718 行 | — | 带进 Android 还要加 JS 运行时体积 |

---

## 6. 最终判断（明确回答）

**保留 Pikafish，JS 只当可选补充。** 没有硬证据表明 JS 更强；本轮全部是反向证据。

理由（按权重）：
1. **Pikafish 真机实测可用**：`live_r23_base.log` 48 条 bestmove、`uciok`/`readyok` 正常、0 条退回自研；6 线程 / 256MB / 8 核；注释实测 3 秒 d22~d25。本轮离线实测 JS 1.2s 只有 d5~8、3s 只有 d9，**差 13~17 层**，且同一 FEN 5 次里 bestmove 跳两次、depth 5–8（§2.4）。
2. **JS 名义上的三个「增量字段」xq2 全有**：`chinese`（`Notation.move`）、`winrate`（`EvalText.winRate`）、多候选（`PikafishHost.analyzeMulti` MultiPV=3 + `TopMove` 列表）。而 `analyzeTop` 独有的缺口恰恰是 Pikafish 有的 `mate` / `pv`（JS 的 `analyzeTop` 没有）。
3. **JS 候选表实测有硬 bug**：非最优 rows 的 score/winrate 取反（§3.4 四对称局面数据），红劣时把最差着排最前、把 bestmove 挤出 rows（5/5）。它的 `rows` 不能拿来当候选补充。
4. **兜底已有自研 Kotlin 引擎**：`MainActivity.kt:251-267` / `Scorer.kt:64-71` / `AutoDriver.kt:983` 在 Pikafish 返回空时自动 `xq.Engine(...).think(64, ms)`；再塞 JS 引擎要做第三套兜底 + 新 JS 运行时（build.gradle 里没有任何 JS 引擎依赖）。
5. **坐标不是同一套**：upstream ucci rank 与标准 UCCI 镜像（`rank_std = 9 - rank_js`），接入必须维护转换层，接错就是棋盘上下颠倒。
6. **唯一干净的增量是桌面离线工具**：Node 直接跑 `analyzeTop`/`analyzeFen`，0 二进制、0 手机，可在桌面测试脚本里给「识别出的 FEN/着法是否合理」做交叉校验——**不需要进 APK**。若将来真在桌面用它交叉校验，注意：① 只用 `bestmove/score` 或 `analyzeFen`（带 pv/mate），不要用 `analyzeTop.rows` 的分数/排序；② 坐标先做 rank 镜像；③ 开局 FEN 会命中内置 book。

### 「不删 Pikafish」的边界

本轮没有连手机、也没有做真机对照实测（Pikafish 起不来/被替换后的实战胜率对照），因此**不写「删 Pikafish」**；默认方案维持「保留 Pikafish」，JS 只作为桌面离线校验的可选补充。

---

## 7. 复现命令（本轮实际跑过，可直接复跑）

```bash
cd E:\system\Desktop\xq2
NODE="C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/node/bin/node.exe"

# 1) 手机真局 analyzeTop 原文（object opts）
"$NODE" -e "const E=require('./vendor/jjcheat/dist/engine.js');const f='rnbakab2/9/1c2c1n2/p1p1p1p1p/9/6P2/P1r1P3P/1CN2CN2/9/R1BAKABR1 w - - 0 1';const t=Date.now();const a=E.analyzeTop(f,{timeMs:1200,count:8});console.log('wall',Date.now()-t);console.log(JSON.stringify(a));"

# 2) analyzeTop(fen,3) 数字参数落默认值（8 行、timeMs 1200）
"$NODE" -e "const E=require('./vendor/jjcheat/dist/engine.js');const f='rnbakab2/9/1c2c1n2/p1p1p1p1p/9/6P2/P1r1P3P/1CN2CN2/9/R1BAKABR1 w - - 0 1';const a=E.analyzeTop(f,3);console.log(JSON.stringify(a));"

# 3) analyzeFen（带 pv/mate，winrate 0..100）
"$NODE" -e "const E=require('./vendor/jjcheat/dist/engine.js');const f='rnbakab2/9/1c2c1n2/p1p1p1p1p/9/6P2/P1r1P3P/1CN2CN2/9/R1BAKABR1 w - - 0 1';console.log(JSON.stringify(E.analyzeFen(f,1000)));"

# 4) 坐标镜像锚点
"$NODE" -e "const E=require('./vendor/jjcheat/dist/engine.js');const s='rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1';console.log('h7e7',E.isLegalMove(s,'h7e7'),'h2e2',E.isLegalMove(s,'h2e2'),'c6c5',E.isLegalMove(s,'c6c5'),'c3c4',E.isLegalMove(s,'c3c4'));console.log(JSON.stringify(E.moveInfo(s,'h7e7')));"

# 5) rows 符号 bug（红少一车、红走；非最优行应负，实测 +1273~+1295）
"$NODE" -e "const E=require('./vendor/jjcheat/dist/engine.js');const f='rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/1NBAKABNR w - - 0 1';const a=E.analyzeTop(f,{timeMs:500,count:3});console.log(JSON.stringify(a));console.log('hasBest',a.rows.some(r=>r.move===a.bestmove));"

# 6) 开局库命中
"$NODE" -e "const E=require('./vendor/jjcheat/dist/engine.js');const s='rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1';console.log(JSON.stringify(E.analyzeTop(s,{timeMs:600,count:3})));"
```
