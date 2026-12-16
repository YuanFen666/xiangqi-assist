# B 路线 Kotlin 移植契约（2026-12-16）

把 `vendor/jjcheat` 的视觉识别管线（JS）移植到 xq2 的 `engine` 模块（Kotlin，纯 JVM），
让 xq2 的 app 层直接调用，不再依赖旧 `BoardVision`。**本轮只做离线可验证的部分，不连手机。**

## 0. 必读材料

| 材料 | 用途 |
|---|---|
| `vendor/jjcheat/src/vision/recognizer.js`（2171 行，含 H1/H2/H3 + redTh 0.20 补丁） | 识别器原版，逐行对照移植 |
| `vendor/jjcheat/src/vision/tracker.js`（229 行） | 着法追踪原版 |
| `vendor/jjcheat/tools/bundle.js`（1058 行） | glue 原版：setCorners/learnBoard/classifyBoard/process/reset/gridPoints/debugSample |
| `vendor/jjcheat/src/vision/templates.js`（已转成 `JjTemplates.kt`） | 86 个模板，不用再动 |
| `docs/B-ROUTE-XQ2-DIFF.md` | app 层改造方案（§4 删 3.1、§6 逐文件表、§7 顺序） |
| `tools/tmp/emu/jj_golden.txt` | 七图金标准（Node 版 dist/engine.js 跑出来的），验收就比它 |
| `tools/gen-jj-golden.js` / `tools/gen-jj-templates.js` | 上面两个文件的生成脚本 |

金标准图片数据：`tools/tmp/emu/<name>.rgba`（7 张，1145×2560，RGBA 字节，行优先），名字
`phone1_dc phone2_e2 phone3_db phone4_ce phone5_fb phone6_e9 phone7_94`；真值在 `tools/tmp/emu/gt7.json`。

## 1. 文件归属（写作用域，互不重叠）

| 负责方 | 文件 |
|---|---|
| A（识别器） | `engine/src/main/kotlin/xq/vision/jj/JjTypes.kt`、`JjRecognizer.kt`、`JjCodes.kt`、`JjRecogCheck.kt` |
| B（追踪 + glue） | `engine/src/main/kotlin/xq/vision/jj/JjTracker.kt`、`JjEngine.kt` |
| C（金标准校验） | `engine/src/main/kotlin/xq/vision/jj/JjVerify.kt` |
| D1（app 数据流） | `app/src/main/java/com/xq/assist/AutoReader.kt`、`AutoPlayer.kt`、`AutoDriver.kt`、`Adviser.kt`、新建 `JjVision.kt` |
| D2（app 界面） | `app/src/main/java/com/xq/assist/FloatPanel.kt`、`MainActivity.kt`、`TestBench.kt` |

`JjTemplates.kt` 已生成，**不要改**。旧 `BoardVision.kt` 等本轮**不删**（D1 接线时旧代码可以留着当对照，最后一步才清）。
任何人都不许改 `vendor/jjcheat/**`。

## 2. 公共约定

- **像素格式**：`px: IntArray`，长度 `w*h`，ARGB 整型 `0xAARRGGBB`（和 `Bitmap.getPixels` 一致）。
  取色：`R = (p shr 16) and 0xFF; G = (p shr 8) and 0xFF; B = p and 0xFF`。
  JS 原版是 `Uint8ClampedArray` RGBA，逐字节对应。
- **像素坐标**：`Float`/`Double` 混用都行，但**计算顺序要与 JS 完全一致**（IEEE double 语义），
  否则 4 位小数的金标准对不上。JS 的 `Math.round(x)` = Kotlin `Math.round(x)`（返回 Long）或 `kotlin.math.round(x)`（银行家舍入！**不要用 `round`**，要用 `Math.round`）。
- **模板/兵种编码**：JS 编码 红 1..7、黑 8..14（8 将 9 士 10 象 11 马 12 车 13 炮 14 卒），
  `PC2FEN = ['', 'K','A','B','N','R','C','P','k','a','b','n','r','c','p']`（下标 0..14）。
  xq2 `xq.Position` 的编码是 红 1..7、黑 **9..15**（`Pc.of` = `type or 8`）。
  两套换算：`xq = if (js < 8) js else js + 1`，`js = if (xq < 9) xq else xq - 1`。
- **棋盘格序号**：`sq = r*9 + c`，r=0 是屏幕最上面一行（JS 原版）。xq2 的 Position 同样 r=0 在最上。
- **朝向**：`flipped = true` 表示玩家执黑、屏幕上是黑在下（红在上）。`flipCodes`/`flipGrid` 是**旋转 180°**：
  `out[(9-r)*9 + (8-c)] = in[r*9+c]`。
- **grid**（三分类网格）取值：`0` 空、`1` 红子、`2` 黑子。
- **代码/检查**：每步改完跑
  `E:\system\Desktop\xq-tools\gradle-8.9\bin\gradle.bat --offline --no-daemon -q :engine:compileKotlin`（工作目录 `E:\system\Desktop\xq2`，环境变量 `JAVA_HOME=C:/Program Files/Microsoft/jdk-21.0.13.21-hotspot`、`GRADLE_USER_HOME=E:/system/Desktop/xq-tools/gradle-home`）。
  **不要用 gradle test**（离线缺 kotlin-test）。验证一律走 `main` 类 + `java -cp`。
  Kotlin stdlib 路径：`E:/system/Desktop/xq-tools/gradle-home/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.0.21/618b539767b4899b4660a83006e052b63f1db551/kotlin-stdlib-2.0.21.jar`；
  engine 编译产物在 `engine/build/classes/kotlin/main`。
  运行示例：`"C:/Program Files/Microsoft/jdk-21.0.13.21-hotspot/bin/java.exe" -cp "engine/build/classes/kotlin/main;<stdlib.jar>" xq.vision.jj.JjVerifyKt`。

## 3. 识别器（A 负责）

`JjTypes.kt`（A 定义，B/C 只用不写）：

```kotlin
package xq.vision.jj

/** 单格采样结果（对应 JS sampleCell 返回对象） */
class JjSample {
    var meanL = 0f; var redR = 0f; var darkR = 0f; var brightR = 0f
    var warmR = 0f; var inkR = 0f; var redInkR = 0f; var darkInkR = 0f
    var inkCoreR = 0f; var redInkCoreR = 0f; var darkInkCoreR = 0f
    var coreN = 0; var n = 0; var skipped = 0
    var patchW: FloatArray? = null   // 576 个 0/1（24×24）
    var patchR: FloatArray? = null
    var patchI: FloatArray? = null
    var patchValid: ByteArray? = null  // 576，1=有效
}

class JjBgModel {
    var warmThreshold = 0.25f
    var hiTh = 0f; var loTh = 0f; var inkTh = 0.30f
    // 其余字段按 recognizer.js learnBackground / classifyByColor 实际用到的补齐
}

class JjClassifyResult {
    var grid: IntArray = IntArray(90)
    var conf: FloatArray = FloatArray(90)
    var codes: IntArray = IntArray(90)     // JS 编码（红 1..7 黑 8..14），空 0
    var tplFail = 0; var repaired = 0
    var hidden: IntArray = IntArray(90); var hiddenCount = 0
}

class JjColorOpts(
    var warmTh: Float = 0.20f, var redTh: Float = 0.20f, var inkMin: Float = 0.05f,
    var darkMin: Float = 0.20f, var darkFace: Float = 0.45f,
    var redInkMin: Float = 0.01f, var redInkRatio: Float = 0.30f
)

class JjColorResult {
    var grid: IntArray = IntArray(90); var conf: FloatArray = FloatArray(90)
    var codes: IntArray = IntArray(90)
}
```

`JjCodes.kt`（顶层 `object JjCodes`）：

```kotlin
object JjCodes {
    const val EMPTY = 0; const val RED_PC = 1; const val BLK_PC = 2
    val PC2FEN = arrayOf("", "K","A","B","N","R","C","P","k","a","b","n","r","c","p")
    fun codesToBoardFen(codes: IntArray): String            // 只拼棋盘部分，空用数字压缩
    fun flipGrid(grid: IntArray): IntArray                  // 180° 旋转
    fun flipCodes(codes: IntArray): IntArray
    fun validateCodes(codes: IntArray): Boolean
    fun codesUsable(codes: IntArray): Boolean
    fun codesLegal(codes: IntArray): Boolean
    fun jsToXq(codes: IntArray): IntArray                   // 黑子 +1
    fun xqToJs(codes: IntArray): IntArray
    fun boardToGrid(board: IntArray): IntArray              // xq board → 0/1/2
    fun startCodes(): IntArray                              // 开局 90 格 JS 编码
    fun compare(a: IntArray, b: IntArray): Int
}
```

`JjRecognizer.kt`：

```kotlin
class JjRecognizer(corners: FloatArray, enableLowConfRefine: Boolean = true) {
    var corners: FloatArray                // 8 个数：[x00,y00, x10,y10, x11,y11, x01,y01] 左上、右上、右下、左下
    var cellRadiusRatio = 0.34
    var scoreMode = "mass"                 // 'mass' | 'dot' | 'f1' | 'mass:K'（setScoreMode 语义）
    var massK = 0.70f
    var bgModel: JjBgModel? = null
    var occluded: BooleanArray? = null     // 90 格，浮窗盖住的格
    var occludedCount = 0
    var lastConf: FloatArray? = null
    var lastRanked: Array<Array<String>>? = null   // 每格前 3 候选 key（JS lastRanked 结构见源码）
    val templateCount: Int

    fun gridPoints(): FloatArray                     // 180 个 float：pts[sq*2], pts[sq*2+1]
    fun cellSize(pts: FloatArray): Float
    fun estimateGain(px: IntArray, w: Int, h: Int, pts: FloatArray): Float
    fun sampleCell(px: IntArray, w: Int, h: Int, cx: Float, cy: Float, radius: Float,
                   wantPatch: Boolean, gain: Float): JjSample
    fun sampleAll(px: IntArray, w: Int, h: Int, wantPatch: Boolean): Array<JjSample>
    fun learnBackground(stats: Array<JjSample>, emptySquares: IntArray)
    fun classifyByColor(stats: Array<JjSample>, opts: JjColorOpts = JjColorOpts()): JjColorResult
    fun classify(stats: Array<JjSample>): JjClassifyResult   // 同时写 lastConf / lastRanked
    fun normalizePatch(patch: FloatArray): FloatArray?       // 高斯权重加权归一化，见源码 :1578
}
```

移植要点（其余逐行照 `recognizer.js`）：

- `gridPoints` 双线性：`p00 + (p10-p00)*u + (p01-p00)*v + (p00-p10-p11+p01)*u*v`，`u=c/8, v=r/9`。
- `sampleCell` 的亚像素/跳过规则/阈值/`Float32` 累加精度必须与 JS 一致；**JS 的 `Math.round` 对应 `Math.round`**。
- 模板：`_buildBuiltinTemplates` → 遍历 `JjTemplates.ITEMS`，对 `w/r/i` 各自 `normalizePatch` 后按 key 分桶
  （`Map<String, List<Tpl>>`）。`normalizePatch` 用 24×24 高斯 `exp(-(dx²+dy²)*1.2)`（`dx=(px-11.5)/11.5`）加权求和归一化。
- `classify`：有模板走 `classifyByTemplate`（`matchCell` 打分 + `LIMIT`/`MARGIN_MAX=0.35`/`MAX_REPAIR=4`/`strongInk`/`repairKings`），
  无模板走 `classifyByColor`。`refineLowConfidence`（`enableLowConfRefine=true` 时，budget=18，OFFS[-1,0,1]，SCALES[0.90,0.95,1.05,1.10,1.20,1.30]）也要移植。
- `learnBackground(stats, emptySquares)`：warmR 直方图 Otsu → `warmThreshold`；亮度三峰 → `hiTh/loTh`；`inkOtsuThreshold` → `inkTh`。

A 的自检 main：`JjRecogCheck.kt`（`main`）读 `tools/tmp/emu/jj_golden.txt` 和 `<name>.rgba`，
对每图：`JjRecognizer(corners)` → `learnBackground(sampleAll(true), IntArray(0))` → 比较
`warmThreshold`（4 位小数）、`templateCount`、`debugSample` 的 7 列（3 位小数）、`classify` 的 `codes`（90 格全等）、`conf`（4 位小数全等）、`grid`（全等）。
打印每图每项 PASS/FAIL 与第一处差异；全过打印 `RECOG OK 7/7`。这步只依赖 `JjRecognizer` + `JjCodes` + `JjTemplates`。

## 4. 追踪 + glue（B 负责）

`JjTracker.kt`：逐行照 `tracker.js`，基于 `xq.Position`：

```kotlin
class JjTracker(fen: String? = null) {
    val pos = xq.Position(fen ?: xq.START_FEN)
    var fen: String = pos.toFen()          // 与 JS tracker.fen 对齐（JS 里 fen 是 pos.toFen() 缓存）
    var lastGrid: IntArray? = null
    var lastMove = 0
    var pendingMove = 0; var pendingCount = 0
    var confirmFrames = 3
    fun tryAdvance(grid: IntArray, maxDiff: Int = 3): AdvanceResult?   // fail 时返回 fail=true 的结果
    fun startPieceMap(): IntArray          // 开局 90 格 JS 编码（或 xq 编码，注明）
    companion object { fun boardToGrid(board: IntArray): IntArray }
}
```

注意：JS 用 `POS.Position`（其编码红 1..7 黑 8..14 还是 9..15？——**读 tracker.js 确认**，`boardToGrid` 里 `pc<8` 说明 JS Position 是红 1..7 黑 8..14）。
xq.Position 黑子从 9 起，所以 `boardToGrid` 判断要改成 `Pc.side(p)==Pc.RED`（或 `p in 1..7` / `p >= 9`）。
走法编码两边一致：`(from shl 8) or to`；UCCI 用 `xq.Notation.ucci(m)`；中文着法用 `xq.Notation.move(pos, m)`。
`tryAdvance` 返回字段：`move, ucci, chinese, captured, from, to, diff, sigDiff, noiseDiff, candidates, side, fen, fail`。
（JS 的 `genLegalMoves` → xq `pos.generateLegal(IntArray(192))`；`makeMove/unmakeMove` → `doMove/undoMove`。）

`JjEngine.kt`：逐行照 `bundle.js` 的 `setCorners / reset / learnBoard / classifyBoard / process / gridPoints / debugSample`，
**不移植搜索**（BOOK/ENG/analyzeTop/analyzeFen/forceSetFen）。API：

```kotlin
class JjEngine {
    var flipped: Boolean = false
    var mySide: String = "red"
    var lastBoardFen: String = ""
    var lastRawFen: String = ""
    fun setCorners(corners: FloatArray): Boolean
    fun reset(fen: String? = null): String
    fun learnBoard(px: IntArray, w: Int, h: Int): JjLearnResult
    fun classifyBoard(px: IntArray, w: Int, h: Int): JjClassifyBoard?
    fun process(px: IntArray, w: Int, h: Int, live: Boolean = false, nowMs: Long = System.currentTimeMillis()): JjProcess
    fun gridPoints(): FloatArray      // 180 个 float，屏幕坐标；未标定时返回 FloatArray(0)
    fun debugSample(px: IntArray, w: Int, h: Int): Array<Array<Float>>   // 90 行 [i, inkR, warmR, redInkR, darkInkR, redR, skipped]
    fun setOccluded(mask: BooleanArray?)   // 透传给 recognizer.occluded / occludedCount
}
```

结果类字段（命名固定，C/D1 依赖）：

```kotlin
class JjLearnResult(
    val learned: Boolean, val warmThreshold: Float, val templateCount: Int, val verifyDiff: Int,
    val ok: Boolean, val isOpening: Boolean, val flipped: Boolean, val mySide: String,
    val diffNormal: Int, val diffFlipped: Int,
    val bottomRed: Int, val bottomBlack: Int, val topRed: Int, val topBlack: Int
)
class JjClassifyBoard(
    val codes: IntArray, val fen: String, val redN: Int, val blkN: Int,
    val valid: Boolean, val usable: Boolean, val occupied: Int,
    val conf: FloatArray?, val ranked: Any?
)
class JjProcess(
    var grid: IntArray = IntArray(90),          // 屏幕朝向三分类（0/1/2）
    var fen: String = "",                       // 屏幕原样 FEN（含走子方）
    var engineFen: String = "",                 // 引擎坐标 FEN（红永远在下）
    var moveDetected: Boolean = false,
    var mySide: String = "red",
    var bottomRed: Int = 0, var bottomBlack: Int = 0,
    var stable: Boolean = false,
    var recognized: Boolean = false,
    var codesValid: Boolean = false, var codesSettled: Boolean = false,
    var move: String = "", var moveChinese: String = "",
    var conf90: FloatArray? = null,
    var pipOverlap: Int = 0, var hiddenCells: Int = 0,
    var sideToMove: String = ""
)
```

`process` 细节（bundle.js:631-982，必须照抄）：

1. 没 tracker 先 `reset()`；`stats = sampleAll(true)`；`cls = classify(stats)`。
2. `LOWCONF=0.55`；`live` 时 `mergedCodes = raw` 直接采信；非 live 时逐格：
   - `occluded[sm]` 为真 → 沿用 `stableCodes[sm]`（无则 0），`lowStreak[sm]=0`；
   - `raw==0` 时 `okCell = warmR < 0.12`，否则 `okCell = conf >= 0.55`；
   - `okCell` 或无 `prevCodes` → 采信 raw 且 `lowStreak[sm]=0`；否则 `lowStreak[sm]++`，到 8 才采信新值，不然沿用 `prevCodes[sm]`。
   - `cls.codes = mergedCodes`。
3. 朝向投票 `detectOrientation(codes)`：红帅(row>=5:+6)/黑将(row<=4:+6)/红仕±2/黑士±2/红相±1/黑象±1；s>=3→'red'，s<=-3→'black'；否则退回底两行(8,9) r2/b2 差≥3；vote 与 `orientVote` 相同则 `orientCount++` 否则重置为 1；`!orientSeen || orientCount>=2` 时 `flipped = (vote=='black')`。
4. `grid = flipped ? flipGrid(cls.grid) : cls.grid`；`mySideDetected = flipped?'black':'red'`；`bottomRed/bottomBlack`。
5. `gridHash = fold(*31+grid[i])`（int 溢出语义）；连续相同 → `gridStable++` 否则 0；`isStable = gridStable>=1`。
6. `codesHash = fold(*31+codes[i])`；`codesStable` 同理；`codesSettled = live ? true : codesStable>=2`；`firstLatch = lastBoardFen.isEmpty()`。
7. `legalNow = cls.codes && codesLegal(flipped ? flipCodes(codes) : codes)`；不合法 `illegalStreak++`，>12 清 `lastBoardFen/lastRawFen`；合法 `illegalStreak=0`。
8. 落地条件 `legalNow && (firstLatch || codesSettled) && codesUsable(codes)`：
   - `rawFen = codesToBoardFen(codes)`；`engCodes = flipped ? flipCodes(codes) : codes`；`boardFen = codesToBoardFen(engCodes)`；
   - `canUpdate = live || lastFenUpdateTime==0L || nowMs-lastFenUpdateTime > 700`；
   - `lastRawFen = rawFen`；若 `boardFen != lastBoardFen && canUpdate` 或 `lastBoardFen` 为空 → 更新 `lastBoardFen/lastFenUpdateTime`、`moveDetected=true`、`stableCodes=mergedCodes.copyOf()`；
   - `stableCodes` 为空则补上；
   - `directFen = lastBoardFen + " " + (if (mySideDetected=="red") "w" else "b") + " - - 0 1"`；
   - `out.fen = (lastRawFen.ifEmpty{lastBoardFen}) + " " + sideChar + " - - 0 1"`；`recognized=true`；`out.engineFen=directFen`；`out.sideToMove=mySideDetected`；`tracker.pos` 用 directFen 重置（JS 里 `tracker.pos.setFen(directFen)`）。
9. 否则：`out.fen = lastRawFen.ifEmpty{lastBoardFen}`；`recognized = out.fen.isNotEmpty()`；若 `isStable` → `tracker.tryAdvance(grid,1)`，非 fail 则 `moveDetected=true, move=ucci, moveChinese=chinese`。
10. `codesValid = codesOk`；`codesSettled`。**不移植搜索部分**，`out` 不含 suggest/score 等。
11. 其他：`learnBoard`（bundle.js:320-424）、`classifyBoard`（:497-523）、`debugSample`（:604-630）、`gridPoints`（:1033-1039）。

## 5. 金标准校验（C 负责）

`JjVerify.kt`（`main`，package `xq.vision.jj`）：读 `tools/tmp/emu/jj_golden.txt`（路径可用系统属性或默认相对路径 `tools/tmp/emu/jj_golden.txt`，工作目录 `E:\system\Desktop\xq2`），
逐图读 `<name>.rgba`（RGBA 字节 → `IntArray` ARGB：`p = (a shl 24) or (r shl 16) or (g shl 8) or b`），构造 `JjEngine()`，**严格按金标准的调用顺序**：

```
setCorners(corners)                       // CORNERS 行 8 个数（FloatArray）
learnBoard(px, W, H)                      // 比 LEARN 行全部字段
classifyBoard(px, W, H)                   // 比 CLASS 行 + CONF 行（4 位小数）
process(px, W, H, live=true, nowMs=...)   // 比 PROC 行 + CONF90 行
gridPoints()                              // 比 POINTS 行（2 位小数，容差 ±0.02）
debugSample(px, W, H)                     // 比 SAMPLE 90 行（3 位小数）
process(px, W, H, live=true) × 2          // 比 SEQ k=2,3 行
新 JjEngine：setCorners → learnBoard → process(live=false) × 3   // 比 PHOTO k=1..3 行（nowMs 需可控：PHOTO 里连续调用会触发 700ms 限流 → 必须传入递增/固定 nowMs，见下）
```

- 金标准里 FEN 里的空格写成 `_`；比较时把实际值 `.replace(' ', '_')` 再比。
- 数值比较：CONF/CONF90 用 4 位小数四舍五入后字符串相等；POINTS 容差 0.02；SAMPLE 3 位小数。
- **时间参数**：`gen-jj-golden.js` 里 Node 连续调用耗时 <700ms，所以 PHOTO k=2/3 走了限流分支。
  Kotlin 验证时给 `process` 传固定的 `nowMs`（例如每次都传 `0L`，让 `canUpdate` 只由 `live || lastFenUpdateTime==0L` 决定；但 `lastFenUpdateTime` 在 k=1 时被设为 0 → 之后 `nowMs - 0 > 700` 为假 → 与 Node 一致）。
  **C 必须把 `JjEngine.process` 的 `nowMs` 参数当作可注入时钟，PHOTO 三次都传 `0L`**，并在 `JjVerify.kt` 里写注释说明原因；如与实际不符，以金标准行文本为准调整并记录。
- 输出：每图每项 `PASS/FAIL`，第一处差异（字段名、期望、实际）；全过打印 `VERIFY OK 7/7`，有失败退出码 1。
- C 还需要做一次**独立抽验**：自己用 `node tools/gen-jj-golden.js` 重跑生成脚本对比（确认金标准不是手改的），并把七图的 `CLASS codes` 与 `gt7.json` 真值对比（应 630/630），在报告里给出数字。

## 6. app 层接线（D1 / D2）

方案见 `docs/B-ROUTE-XQ2-DIFF.md`（§4 删 3.1、§5 最后才删旧文件、§6 逐文件表、§7 顺序）。补充约定：

- **D1 新建 `app/src/main/java/com/xq/assist/JjVision.kt`**（`object`）：
  - 持有 `JjEngine` 单例；标定 4 角存 `SharedPreferences`（键 `jj_corners`，8 个 float，按 左上→右上→右下→左下 顺序，见 §3）；
  - `fun setCorners(x0,y0, x1,y1, x2,y2, x3,y3)`、`fun hasCorners(): Boolean`、`fun clearCorners()`；
  - `fun learnFrom(px: IntArray, w: Int, h: Int): JjLearnResult`（开局点「标定」时调）；
  - `fun read(px: IntArray, w: Int, h: Int, live: Boolean, nowMs: Long = System.currentTimeMillis()): JjProcess`（直接转发 `engine.process`）；
  - `fun gridFromCorners(flipped: Boolean): BoardVision.Grid`：`xs[c] = Math.round(bilinear(u=c/8, v=0).x)`，`ys[r] = Math.round(bilinear(u=0, v=r/9).y)`，`flipped` 取 `engine.flipped`（xq2 的 `Grid(xs: IntArray(9), ys: IntArray(10), flipped)` 语义见 `BoardVision.kt:75-82`，`xOf(file)= if(flipped) xs[8-file] else xs[file]`，`yOf(rank)= if(flipped) ys[9-rank] else ys[rank]`）；
  - `fun points(): FloatArray` 透传 `engine.gridPoints()`（屏幕坐标，给 UI 画箭头）；
  - `fun occludeFrom(rect: android.graphics.Rect?)`：按 `gridPoints` 每格半径 = `cellSize*0.34` 与 rect 相交算 `BooleanArray(90)` 调 `engine.setOccluded`（浮窗挡格用；`FloatHost.panelRect()` 已有）。
- **D1 `AutoReader`**：保留 `Shot` 数据结构与 `takeScreenshot` 通路，识别核心改成 `JjVision.read`：
  - 截图 `Bitmap` → `IntArray`（`bmp.getPixels` 已有）；`Shot.fen` 用 **`engineFen`**（红在下，给引擎/Adviser 用）；
  - `Shot.low` 用 0（或 `if (!recognized) 1 else 0`）；`Shot.grid = JjVision.gridFromCorners(engine.flipped)`；
  - 删掉旧 `BoardVision`/`PieceNet` 调用与 3.1 时钟相关字段（`updateClocks/glowSide/greenPixels` 等，见 diff 文档 §4 清单）；
  - 没有标定（`!JjVision.hasCorners()`）时返回 null / 明确状态，不要崩。
- **D1 `AutoPlayer`**：`points/playMove` 签名保持 `BoardVision.Grid` 不动（Grid 由 JjVision 生成）。
- **D1 `AutoDriver`**：`shot.grid`/`shot.fen` 用法不变；`sideOf(grid)` 保持；删除 `clockTurn` 等 3.1 字段与调用。
- **D1 `Adviser`**：`pos.side = AutoDriver.sideOf(shot.grid)`、`AutoReader.stickyGrid = shot.grid.xs + shot.grid.ys` 保持。
- **D2 `FloatPanel`**：加「标定」入口（4 点取点层：依次点屏幕上的 左上→右上→右下→左下 四个棋盘角，画准星；存 `JjVision.setCorners`；提示「请把棋盘摆成开局后点标定」→ 下一帧调 `JjVision.learnFrom`）；去掉 `clockBand`；其余浮窗逻辑不动。
- **D2 `MainActivity`/`TestBench`**：加标定入口/状态显示；删 3.1 落盘字段（diff 文档 §4）。
- **3.1 删除清单**（D1/D2 各自删自己文件里的引用，文件本体最后统一删）：`ClockJudge.kt`、`ClockReader.kt`、`ClockTemplates.kt`；`AutoReader` 的 `updateClocks/glowSide/greenPixels` 等 7 字段；`AutoDriver` 的 `clockTurn` 等 4 字段 5 处调用；`FloatPanel` 的 `clockBand`；`TestBench` 的 7 个落盘字段。**本轮先不删文件本体**，只删引用并让编译通过。
- D1/D2 改完各自跑 `gradle --offline --no-daemon -q :app:compileDebugKotlin`（等 A/B 的类文件就位后；若 A/B 未完成，先 `--offline -q :engine:compileKotlin` 看 engine 部分，或等他们）。

## 7. 验收总标准（父智能体做）

1. `:engine:compileKotlin` 通过；`JjVerifyKt` 输出 `VERIFY OK 7/7`（含 LEARN/CLASS/CONF/PROC/CONF90/POINTS/SAMPLE/SEQ/PHOTO 全项）。
2. `:app:compileDebugKotlin` 通过（或 `:app:assembleDebug` 离线成功）。
3. 抽验：独立重跑 `node tools/gen-jj-golden.js` 比对、`node vendor/verify7.js` 仍是 630/630。
4. 汇报里写明：没验证到的部分（真机截图、标定手感、点击坐标、浮窗遮挡）留给连手机验收。

## 8. 命令速查

```powershell
$env:JAVA_HOME="C:/Program Files/Microsoft/jdk-21.0.13.21-hotspot"
$env:GRADLE_USER_HOME="E:/system/Desktop/xq-tools/gradle-home"
cd E:\system\Desktop\xq2
& E:\system\Desktop\xq-tools\gradle-8.9\bin\gradle.bat --offline --no-daemon -q :engine:compileKotlin
& "C:/Program Files/Microsoft/jdk-21.0.13.21-hotspot/bin/java.exe" -cp "engine/build/classes/kotlin/main;E:/system/Desktop/xq-tools/gradle-home/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.0.21/618b539767b4899b4660a83006e052b63f1db551/kotlin-stdlib-2.0.21.jar" xq.vision.jj.JjVerifyKt
node tools\gen-jj-golden.js
node vendor\verify7.js
```

## 9. 隔离编译（并行期间用）

多个子代理同时在 `engine/src/main/kotlin/xq/vision/jj/` 下写文件，整模块编译可能被别人的半成品卡住。
要单独验自己的文件，在 `tools/tmp/iso-<你的代号>/` 建一个最小 gradle 工程：

- `settings.gradle.kts`：照抄根目录 `settings.gradle.kts` 的 `pluginManagement { repositories { ... } }` 和
  `dependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS); repositories { ... } }` 两段，
  `rootProject.name = "iso"`；
- `build.gradle.kts`：
  ```kotlin
  plugins { id("org.jetbrains.kotlin.jvm") version "2.0.21" }
  java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
  kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
  ```
- 把你的文件（加上依赖的 `JjTemplates.kt`、`xq/Board.kt`、`xq/Notation.kt` 等，按需）**复制**到 `src/main/kotlin/xq/vision/jj/`（保持包路径），
  用 `& E:\system\Desktop\xq-tools\gradle-8.9\bin\gradle.bat --offline --no-daemon -q compileKotlin`（工作目录 `tools/tmp/iso-<代号>`，环境变量同上）编译，
  `java -cp "build/classes/kotlin/main;<kotlin-stdlib.jar>" xq.vision.jj.xxxKt` 运行。
  **最终交付文件是 `engine/src/main/kotlin/xq/vision/jj/` 下的原件**，隔离目录只是验证用（交付前同步一次、确认与原件一致）。

## 10. 交付汇报格式

每个子代理结束时用中文白话给：①改了/新建了哪些文件（绝对路径）；②跑了什么命令、看到什么输出（贴关键行）；③哪些项 PASS/FAIL、有没有没验到的；④有没有卡点。
