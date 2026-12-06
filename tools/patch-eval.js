// 补丁：① 预判深度闸门放宽 + 未命中打日志 + MultiPV 那步少花时间
//       ② 主界面加「算分」（当前局面评分 + 最好的三步）
const fs = require('fs');
let fail = 0;
function rep(file, from, to, label) {
  const p = file;
  let s = fs.readFileSync(p, 'utf8');
  if (!s.includes(from)) { console.log('MISS  ' + label); fail++; return; }
  if (s.split(from).length - 1 !== 1) { console.log('DUP   ' + label); fail++; return; }
  fs.writeFileSync(p, s.replace(from, to), 'utf8');
  console.log('OK    ' + label);
}

// ---------- Ponder.kt ----------
const P = 'app/src/main/java/com/xq/assist/Ponder.kt';

rep(P,
`    private var cands: Set<String> = emptySet()
    private val results = HashMap<String, UciEngine.Info>()`,
`    private var cands: Set<String> = emptySet()
    private var candMoves: List<String> = emptyList()
    private val results = HashMap<String, UciEngine.Info>()`,
'Ponder 加 candMoves 字段');

rep(P,
`        synchronized(lock) { results.clear(); cands = emptySet() }
        aborted = false`,
`        synchronized(lock) { results.clear(); cands = emptySet(); candMoves = emptyList() }
        aborted = false`,
'Ponder start 清 candMoves');

rep(P,
`                if (twoCandidates) {
                    val step1 = ms * 30 / 100
                    val more = try {
                        PikafishHost.analyzeMulti(app, afterMyMove, step1, depth, 2)
                            .mapNotNull { it.pv.firstOrNull() }
                    } catch (t: Throwable) {
                        emptyList()
                    }
                    for (r in more) if (r.length >= 4 && r !in replies) replies.add(r)
                }`,
`                if (twoCandidates) {
                    // 这一步只是「猜对手第二可能怎么走」，不需要深搜：20% 时间、深度封顶 12 就够。
                    // （原来给 30% 且用满深度，白吃掉候选搜索的时间，实测让每次预判浅了 1~2 层。）
                    val step1 = ms * 20 / 100
                    val more = try {
                        PikafishHost.analyzeMulti(app, afterMyMove, step1, minOf(depth, 12), 2)
                            .mapNotNull { it.pv.firstOrNull() }
                    } catch (t: Throwable) {
                        emptyList()
                    }
                    for (r in more) if (r.length >= 4 && r !in replies) replies.add(r)
                }`,
'Ponder MultiPV 步降到 20%/d12');

rep(P,
`                synchronized(lock) { cands = fens.map { PosCache.key(it) }.toSet() }
                LogFile.w("Ponder", "预判候选应招 \${use.joinToString(" ")}（\${fens.size} 个局面）")
                // 两个候选各分 35%（剩下 30% 已经花在 MultiPV 那一步），单个候选给全部
                val each = if (fens.size >= 2) ms * 35 / 100 else ms`,
`                synchronized(lock) { cands = fens.map { PosCache.key(it) }.toSet(); candMoves = use }
                LogFile.w("Ponder", "预判候选应招 \${use.joinToString(" ")}（\${fens.size} 个局面）")
                // 两个候选各分 40%（剩下 20% 花在 MultiPV 那一步），单个候选给全部
                val each = if (fens.size >= 2) ms * 40 / 100 else ms`,
'Ponder 候选各分 40% + 存 candMoves');

rep(P,
`    /** 预判的候选里有没有这个局面 */
    fun matches(fen: String): Boolean = synchronized(lock) { PosCache.key(fen) in cands }`,
`    /** 预判的候选里有没有这个局面 */
    fun matches(fen: String): Boolean = synchronized(lock) { PosCache.key(fen) in cands }

    /** 上一轮预判猜的是哪几步应招（诊断用） */
    fun candidates(): List<String> = synchronized(lock) { candMoves }`,
'Ponder 加 candidates()');

rep(P,
`        synchronized(lock) { results.clear(); cands = emptySet() }
        running = false`,
`        synchronized(lock) { results.clear(); cands = emptySet() }
        running = false`,
'Ponder abort 保留 candMoves（诊断要用）');

// ---------- AutoDriver.kt ----------
const A = 'app/src/main/java/com/xq/assist/AutoDriver.kt';

rep(A,
`                        var info: xq.UciEngine.Info? = null
                        var tag = ""
                        if (Ponder.matches(fen)) {
                            val p = Ponder.await(fen, thinkMs + 1200L)
                            Ponder.abort()
                            if (p != null && p.depth >= wantDepth) {
                                info = p
                                tag = "预判命中 d\${p.depth}"
                            } else if (p != null) {
                                // 双候选分摊时间后深度会掉；不够本档目标深度就不采用，宁可现搜
                                LogFile.w(TAG, "预判命中但深度 \${p.depth} 不够本档目标 \$wantDepth，照常真搜")
                            }
                        }`,
`                        var info: xq.UciEngine.Info? = null
                        var tag = ""
                        val guessed = Ponder.candidates()
                        if (Ponder.matches(fen)) {
                            val p = Ponder.await(fen, thinkMs + 1200L)
                            Ponder.abort()
                            // 闸门放宽到「本档目标深度 - 2」：真搜在本档时间内实测也只到 d15~d16，
                            // 原来要求 ≥ 目标深度比真搜本身还严，白白扔掉三成命中。
                            val gate = wantDepth - 2
                            if (p != null && p.depth >= gate) {
                                info = p
                                tag = "预判命中 d\${p.depth}"
                            } else if (p != null) {
                                LogFile.w(TAG, "预判命中但深度 \${p.depth} 不够闸门 \$gate（本档目标 \$wantDepth），照常真搜")
                            }
                        } else if (guessed.isNotEmpty()) {
                            LogFile.w(TAG, "预判未命中：猜的是 \${guessed.joinToString(" ")}，对手走了别的，照常真搜")
                        }`,
'AutoDriver 放宽深度闸门 + 未命中日志');

// ---------- MainActivity.kt ----------
const M = 'app/src/main/java/com/xq/assist/MainActivity.kt';

rep(M,
`import xq.Engine
import xq.Explain
import xq.Position
import xq.Reason`,
`import xq.Engine
import xq.Explain
import xq.Notation
import xq.Pc
import xq.Position
import xq.Reason`,
'MainActivity 加 Notation/Pc 导入');

rep(M,
`class GameController {
    var pos by mutableStateOf(Position())`,
`/** 「算分」里最好的一步 */
data class TopMove(
    val ucci: String,
    val chinese: String,
    val redCp: Int,      // 红方视角分数（cp）；杀棋时是 ±(MATE - 步数)
    val mateRed: Int?,   // 正 = 红方杀，负 = 黑方杀，单位步
    val depth: Int
)

/** 「算分」的结果：当前局面谁占优 + 最好的几步 */
data class EvalInfo(
    val fen: String,
    val redCp: Int,
    val mateRed: Int?,
    val depth: Int,
    val elapsedMs: Long,
    val source: String,
    val top: List<TopMove>
)

/** 分数 → 红方胜率百分比（Stockfish 那套 logistic 近似，cp 截到 ±2000） */
private fun winRate(redCp: Int): Int {
    val cp = redCp.coerceIn(-2000, 2000)
    return Math.round(100.0 / (1.0 + Math.exp(-0.00368208 * cp))).toInt()
}

class GameController {
    var pos by mutableStateOf(Position())`,
'MainActivity 加 TopMove/EvalInfo/winRate');

rep(M,
`    var auto by mutableStateOf(false)

    private val undoStack = ArrayList<Pair<Int, Int>>()`,
`    var auto by mutableStateOf(false)
    /** 「算分」的结果；null = 还没算 */
    var evalInfo by mutableStateOf<EvalInfo?>(null)
    var evaluating by mutableStateOf(false)

    private val undoStack = ArrayList<Pair<Int, Int>>()`,
'GameController 加 evalInfo/evaluating');

rep(M,
`    fun compute(scope: CoroutineScope) {`,
`    /**
     * 算当前局面的分数：不是「该走哪步」，是「谁占优」。
     * 用 MultiPV 3 一次拿回最好的三步和它们的分数；拿不到 Pikafish 就退回自研引擎（只给最优一步）。
     */
    fun evaluate(scope: CoroutineScope) {
        val ctx = appCtx
        if (evaluating || thinking) return
        val snapshot = pos.clone()
        evaluating = true
        evalInfo = null
        scope.launch {
            val info = withContext(Dispatchers.Default) {
                val fen = snapshot.toFen()
                val sign = if (snapshot.side == Pc.RED) 1 else -1
                val list = if (ctx != null) runCatching {
                    PikafishHost.analyzeMulti(ctx, fen, thinkMs.toLong(), AutoDriver.depthFor(thinkMs.toLong()), 3)
                }.getOrNull() else null
                if (!list.isNullOrEmpty()) {
                    val top = list.mapNotNull { i ->
                        val m = runCatching { Notation.parseUcci(snapshot, i.bestMove) }.getOrNull() ?: 0
                        if (m == 0) return@mapNotNull null
                        val mateRed = i.mateIn?.let { it * sign }
                        val red = when {
                            mateRed != null -> (if (mateRed > 0) 1 else -1) * (Engine.MATE - kotlin.math.abs(mateRed))
                            i.scoreCp != null -> i.scoreCp * sign
                            else -> 0
                        }
                        TopMove(
                            i.bestMove,
                            runCatching { Notation.move(snapshot, m) }.getOrDefault(i.bestMove),
                            red, mateRed, i.depth
                        )
                    }
                    val b = top.firstOrNull()
                    EvalInfo(fen, b?.redCp ?: 0, b?.mateRed, b?.depth ?: 0, list.first().elapsedMs, "Pikafish", top)
                } else {
                    val eng = Engine(snapshot, ttBits = 16)
                    val r = eng.think(64, thinkMs.toLong())
                    val mateRed = if (!r.isMate) null
                        else (if (r.score > 0) r.mateInMoves else -r.mateInMoves) * sign
                    val red = if (mateRed != null)
                        (if (mateRed > 0) 1 else -1) * (Engine.MATE - kotlin.math.abs(mateRed))
                    else r.redScore(snapshot.side)
                    val m = r.move
                    val top = if (m != 0) listOf(
                        TopMove(
                            Notation.ucci(m),
                            runCatching { Notation.move(snapshot, m) }.getOrDefault(""),
                            red, mateRed, r.depth
                        )
                    ) else emptyList()
                    EvalInfo(fen, red, mateRed, r.depth, r.timeMs, "自研引擎", top)
                }
            }
            evalInfo = info
            evaluating = false
            LogFile.w(
                "MainActivity",
                "算分 \${info?.source} d\${info?.depth} 红方视角=\${info?.redCp} 杀=\${info?.mateRed} 候选=\${info?.top?.size}"
            )
        }
    }

    fun compute(scope: CoroutineScope) {`,
'GameController 加 evaluate()');

rep(M,
`                Ctrl("求招", modifier = Modifier.weight(1f)) { gc.compute(scope) }
                Ctrl("悔棋", modifier = Modifier.weight(1f)) { gc.undo() }
                Ctrl("新局", modifier = Modifier.weight(1f)) { gc.reset() }
                Spacer(Modifier.weight(1f))`,
`                Ctrl("求招", modifier = Modifier.weight(1f)) { gc.compute(scope) }
                Ctrl("算分", modifier = Modifier.weight(1f)) { gc.evaluate(scope) }
                Ctrl("悔棋", modifier = Modifier.weight(1f)) { gc.undo() }
                Ctrl("新局", modifier = Modifier.weight(1f)) { gc.reset() }`,
'主界面加「算分」按钮');

rep(M,
`                    }
                }
            }
        }
    }
}

class MainActivity : ComponentActivity() {`,
`                    }
                }
            }

            // 局面评分卡片（点「算分」才有）
            val ev = gc.evalInfo
            if (ev != null || gc.evaluating) {
                Spacer(Modifier.height(8.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(CardBg)
                        .border(1.dp, Line, RoundedCornerShape(12.dp))
                        .padding(14.dp)
                ) {
                    if (ev == null) {
                        Text("引擎正在算分…", color = TextDim, fontSize = 13.sp, fontFamily = XqFont)
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("局面评分", color = TextDim, fontSize = 12.sp, fontFamily = XqFont)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "\${ev.source}  深度 \${ev.depth}  \${ev.elapsedMs}ms",
                                color = Color(0xFF757575), fontSize = 11.sp, fontFamily = XqFont
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (ev.mateRed != null) {
                                if (ev.mateRed > 0) "红方 \${ev.mateRed} 步内绝杀" else "黑方 \${-ev.mateRed} 步内绝杀"
                            } else Reason.scoreText(ev.redCp),
                            color = if (ev.redCp >= 0) Color(0xFFE57373) else Color(0xFF90CAF9),
                            fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = XqFont
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "红方胜率约 \${winRate(ev.redCp)}%",
                            color = TextMain, fontSize = 13.sp, fontFamily = XqFont
                        )
                        Spacer(Modifier.height(6.dp))
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color(0xFF90CAF9))
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth(winRate(ev.redCp) / 100f)
                                    .height(8.dp)
                                    .background(Color(0xFFE57373))
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        ev.top.forEachIndexed { i, t ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "\${i + 1}.", color = TextDim, fontSize = 12.sp,
                                    fontFamily = XqFont, modifier = Modifier.width(20.dp)
                                )
                                Text(
                                    t.chinese, color = Accent, fontSize = 14.sp,
                                    fontFamily = XqFont, modifier = Modifier.width(92.dp)
                                )
                                Text(
                                    if (t.mateRed != null) {
                                        if (t.mateRed > 0) "红杀\${t.mateRed}" else "黑杀\${-t.mateRed}"
                                    } else String.format("%+.2f", t.redCp / 100.0),
                                    color = TextMain, fontSize = 13.sp,
                                    fontFamily = XqFont, modifier = Modifier.width(84.dp)
                                )
                                Text(
                                    "\${winRate(t.redCp)}%", color = Color(0xFF757575),
                                    fontSize = 12.sp, fontFamily = XqFont
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

class MainActivity : ComponentActivity() {`,
'插入局面评分卡片');
console.log(fail === 0 ? '\nALL OK' : '\nFAIL=' + fail);
process.exit(fail === 0 ? 0 : 1);
