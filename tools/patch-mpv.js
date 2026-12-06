// 一次性补丁：MultiPV 双候选预判 + 深度闸门 + 同色换子修复 + 中文记谱反查
const fs = require('fs');
const path = require('path');
const ROOT = 'E:/system/Desktop/xq2';
let fail = 0;

function rd(p) { return fs.readFileSync(path.join(ROOT, p), 'utf8'); }
function wr(p, s) { fs.writeFileSync(path.join(ROOT, p), s, 'utf8'); }

function rep(s, oldStr, newStr, label, all) {
  const n = s.split(oldStr).length - 1;
  if (n === 0) { console.log('MISS  ' + label); fail++; return s; }
  if (!all && n !== 1) { console.log('AMBIG ' + label + ' 命中 ' + n + ' 次'); fail++; return s; }
  console.log('OK    ' + label + (all ? ' x' + n : ''));
  return s.split(oldStr).join(newStr);
}

// ---------------------------------------------------------------- Notation.kt
{
  const p = 'engine/src/main/kotlin/xq/Notation.kt';
  let s = rd(p);
  const oldStr = `    /** 坐标给人类看：如 "h2 → e2" */
    fun arrow(m: Int): String = "\${sqName(m shr 8)} → \${sqName(m and 255)}"
}`;
  const newStr = `    /** 坐标给人类看：如 "h2 → e2" */
    fun arrow(m: Int): String = "\${sqName(m shr 8)} → \${sqName(m and 255)}"

    /**
     * 中文记谱反查着法：枚举这个局面的合法着法，逐个算它的中文记谱，比字符串。
     *
     * 比手写解析器稳得多 —— 前/后、平/进/退、马相仕按落点路数而车炮兵按步数，
     * 这些规则 move() 已经算过一遍，解析器不用再写一遍，也就不会两处规则不一致。
     * 记谱写错、或者不是这个局面下的着法，都返回 null。
     *
     * 已知局限：同一列有三个以上同种子（只有兵/卒可能）时 move() 只分前/后，
     * 会出现两条着法记谱相同，这时取第一条。棋谱里极少见。
     */
    fun parseCn(pos: Position, s: String): Int? {
        val t = s.trim()
        if (t.isEmpty()) return null
        val buf = IntArray(192)
        val n = pos.generateLegal(buf)
        for (i in 0 until n) if (move(pos, buf[i]) == t) return buf[i]
        return null
    }
}`;
  s = rep(s, oldStr, newStr, 'Notation.parseCn');
  wr(p, s);
}

// -------------------------------------------------------------- UciEngine.kt
{
  const p = 'engine/src/main/kotlin/xq/UciEngine.kt';
  let s = rd(p);
  s = rep(s, '    private val alive = AtomicBoolean(false)',
    '    private val alive = AtomicBoolean(false)\n    private var lastMultiPv = 1', 'UciEngine.lastMultiPv');
  const a = s.indexOf('    /** 分析一个局面，返回最优着法与主变 */');
  const b = s.indexOf('    /** 让正在跑的搜索立刻收尾：发 stop，引擎会马上吐 bestmove */');
  if (a < 0 || b < 0 || b < a) { console.log('MISS  UciEngine.analyze 定位'); fail++; }
  else {
    const NEW = `    /** 分析一个局面，返回最优着法与主变 */
    fun analyze(fen: String, depth: Int = 18, movetimeMs: Long = 2000): Info? =
        search(fen, depth, movetimeMs, 1).firstOrNull()

    /**
     * MultiPV：一次搜索返回引擎排名前 multiPv 的候选着法（按排名升序）。
     *
     * 预判用它猜「对手最可能的两步应招」—— 只猜主变那一步，实测命中率只有 27%，
     * 猜两个能明显提高。对手只有一步棋可走时引擎只会吐一条，拿到几个算几个。
     */
    fun search(fen: String, depth: Int, movetimeMs: Long, multiPv: Int = 1): List<Info> {
        if (!alive.get()) return emptyList()
        logger?.invoke("发送 position fen $fen multipv=$multiPv")
        // 上一次搜索可能还在跑（预判被打断）：先 stop + isready 把数据流对齐，
        // 否则新搜索的等待器会读到上一次残留的 bestmove，拿到旧着法。
        send("stop")
        send("isready")
        waitFor("readyok", 1500)
        lines.clear()
        if (multiPv != lastMultiPv) {
            send("setoption name MultiPV value $multiPv")
            lastMultiPv = multiPv
            send("isready")
            waitFor("readyok", 1500)
        }
        send("position fen $fen")
        send("go depth $depth movetime $movetimeMs")
        val t0 = System.currentTimeMillis()
        val deadline = t0 + movetimeMs + 5000
        val buckets = HashMap<Int, String>()   // multipv 序号 → 最后一条带 pv 的 info
        var best: String? = null
        while (System.currentTimeMillis() < deadline) {
            val l = lines.poll(100, TimeUnit.MILLISECONDS) ?: continue
            if (l.startsWith("info ") && l.contains(" pv ")) buckets[multipvOf(l)] = l
            if (l.startsWith("bestmove")) { best = l; break }
        }
        if (best == null) {
            send("stop")
            val end = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < end) {
                val l = lines.poll(100, TimeUnit.MILLISECONDS) ?: continue
                if (l.startsWith("bestmove")) { best = l; break }
            }
        }
        val elapsed = System.currentTimeMillis() - t0
        val bm = best?.split(" ")?.getOrNull(1)
        val out = ArrayList<Info>()
        for (mp in buckets.keys.sorted()) {
            val line = buckets[mp] ?: continue
            val (cp, mate, d) = parseScore(line)
            val pv = line.substringAfter(" pv ", "").trim().split(" ").filter { it.length >= 4 }
            val mv = pv.firstOrNull() ?: if (mp == 1) bm else null
            if (mv == null || mv.length < 4 || mv == "none" || mv == "0000") continue
            out.add(Info(mv, cp, mate, d, pv, elapsed))
        }
        if (out.isEmpty() && bm != null && bm.length >= 4 && bm != "none" && bm != "0000") {
            // 引擎一条 info 都没吐（极少见）：至少把 bestmove 当结果，别让调用方空手
            out.add(Info(bm, null, null, 0, listOf(bm), elapsed))
        }
        return out
    }

    /** info 行里的 multipv 序号；没写就是 1 */
    private fun multipvOf(info: String): Int {
        val t = info.split(" ")
        for (i in t.indices) if (t[i] == "multipv") return t.getOrNull(i + 1)?.toIntOrNull() ?: 1
        return 1
    }

`;
    s = s.slice(0, a) + NEW + s.slice(b);
    console.log('OK    UciEngine.search');
    wr(p, s);
  }
}

// ----------------------------------------------------------- PikafishHost.kt
{
  const p = 'app/src/main/java/com/xq/assist/PikafishHost.kt';
  let s = rd(p);
  const oldStr = '    /** 是否已经因为环境问题放弃外部引擎 */';
  const newStr = `    /** MultiPV 版：一次搜索拿前 multiPv 个候选（预判用它猜对手的应招）。不走电脑桥。 */
    fun analyzeMulti(ctx: Context, fen: String, ms: Long, depth: Int, multiPv: Int): List<UciEngine.Info> {
        return try {
            val e = engine(ctx) ?: return emptyList()
            val r = synchronized(ENGINE_LOCK) { e.search(fen, depth, ms, multiPv) }
            if (!e.isRunning) {
                LogFile.w("Pikafish", "引擎已退出，下次重新拉起")
                synchronized(this) { if (eng === e) eng = null }
            }
            r
        } catch (t: Throwable) {
            emptyList()
        }
    }

    /** 是否已经因为环境问题放弃外部引擎 */`;
  s = rep(s, oldStr, newStr, 'PikafishHost.analyzeMulti');
  wr(p, s);
}

// ----------------------------------------------------------------- Ponder.kt
{
  const p = 'app/src/main/java/com/xq/assist/Ponder.kt';
  const NEW = `package com.xq.assist

import android.content.Context
import xq.Notation
import xq.Position
import xq.UciEngine

/**
 * 预判（ponder）：我方落子后，趁对手思考，先让引擎搜「对手应招之后」的局面。
 *
 * 对手真走了预判的那步 → 结果直接能用，省掉一整次思考；没走 → 丢掉重搜，只浪费电。
 *
 * 猜应招有两条路：
 *   - 已知应招（我们那次搜索主变的第二步，引擎自己给的最优应法）—— 实测命中率 27%；
 *   - 再用 MultiPV 2 搜一下「我方落子后的局面」，把对手排名第二的应招也一起预判。
 *     分摊时间会让每次搜索变浅，所以只在低档位（≤4 秒）这么做；
 *     AutoDriver 那边还有闸门：预判结果深度不够本档目标深度就不采用，照常真搜。
 *
 * 只对手机本地引擎做「打断」；走电脑桥时打断不了（桥那头是另一个进程）。
 */
object Ponder {
    private val lock = Any()
    @Volatile private var running = false
    @Volatile private var aborted = false
    @Volatile private var ctxRef: Context? = null
    private var cands: Set<String> = emptySet()
    private val results = HashMap<String, UciEngine.Info>()

    val isRunning: Boolean get() = running

    /**
     * @param afterMyMove 我方落子后的完整 FEN（轮到对手走）
     * @param knownReply 我们那次搜索主变里的对手应招（ucci），没有就传空
     * @param twoCandidates true = 再用 MultiPV 2 多猜一个应招，两个各分一半时间
     */
    fun start(
        ctx: Context,
        afterMyMove: String,
        knownReply: String,
        ms: Long,
        depth: Int,
        twoCandidates: Boolean
    ) {
        abort()
        val app = ctx.applicationContext
        ctxRef = app
        synchronized(lock) { results.clear(); cands = emptySet() }
        aborted = false
        running = true
        Thread {
            try {
                val replies = ArrayList<String>()
                if (knownReply.length >= 4) replies.add(knownReply)
                if (twoCandidates) {
                    val step1 = ms * 30 / 100
                    val more = try {
                        PikafishHost.analyzeMulti(app, afterMyMove, step1, depth, 2)
                            .mapNotNull { it.pv.firstOrNull() }
                    } catch (t: Throwable) {
                        emptyList()
                    }
                    for (r in more) if (r.length >= 4 && r !in replies) replies.add(r)
                }
                val use = replies.take(if (twoCandidates) 2 else 1)
                if (use.isEmpty()) return@Thread
                val fens = use.mapNotNull { afterMove(afterMyMove, it) }
                if (fens.isEmpty()) return@Thread
                synchronized(lock) { cands = fens.map { PosCache.key(it) }.toSet() }
                LogFile.w("Ponder", "预判候选应招 \${use.joinToString(" ")}（\${fens.size} 个局面）")
                // 两个候选各分 35%（剩下 30% 已经花在 MultiPV 那一步），单个候选给全部
                val each = if (fens.size >= 2) ms * 35 / 100 else ms
                for (f in fens) {
                    if (aborted) return@Thread
                    val info = try { PikafishHost.analyze(app, f, each, depth) } catch (t: Throwable) { null }
                    if (info == null || info.bestMove.length < 4) continue
                    synchronized(lock) { results[PosCache.key(f)] = info }
                    PosCache.put(f, PosCache.Entry(info.bestMove, info.depth, info.scoreCp, info.mateIn, info.pv))
                    LogFile.w("Ponder", "预判完成 d\${info.depth} 用时\${info.elapsedMs}ms")
                }
            } finally {
                running = false
            }
        }.apply { isDaemon = true; name = "ponder" }.start()
    }

    /** 在 fen 上走一步 ucci（必须是合法着法），返回走完的完整 FEN；不行返回 null */
    private fun afterMove(fen: String, ucci: String): String? = try {
        val p = Position(fen)
        val m = Notation.parseUcci(p, ucci)
        val buf = IntArray(192)
        val n = p.generateLegal(buf)
        if (m == 0 || (0 until n).none { buf[it] == m }) null else {
            p.doMove(m)
            p.toFen()
        }
    } catch (t: Throwable) {
        null
    }

    /** 预判的候选里有没有这个局面 */
    fun matches(fen: String): Boolean = synchronized(lock) { PosCache.key(fen) in cands }

    /** 命中才给结果；没命中返回 null，调用方自己搜 */
    fun take(fen: String): UciEngine.Info? = synchronized(lock) { results[PosCache.key(fen)] }

    /** 等这个局面的结果，最多 ms 毫秒。有结果就立刻返回，不等别的候选搜完。 */
    fun await(fen: String, ms: Long): UciEngine.Info? {
        val k = PosCache.key(fen)
        val end = System.currentTimeMillis() + ms
        while (true) {
            synchronized(lock) { results[k]?.let { return it } }
            if (!running || System.currentTimeMillis() >= end) break
            try { Thread.sleep(30) } catch (_: Exception) { }
        }
        return synchronized(lock) { results[k] }
    }

    fun abort() {
        val was = running
        aborted = true
        synchronized(lock) { results.clear(); cands = emptySet() }
        running = false
        if (was) {
            val c = ctxRef
            if (c != null) {
                try { PikafishHost.abort(c) } catch (_: Throwable) { }
            }
            LogFile.w("Ponder", "预判被打断")
        }
    }
}
`;
  wr(p, NEW);
  console.log('OK    Ponder.kt 整体重写');
}

// -------------------------------------------------------------- AutoDriver.kt
{
  const p = 'app/src/main/java/com/xq/assist/AutoDriver.kt';
  let s = rd(p);

  // A. 回调参数改名 + 局部 var
  s = rep(s, `        AutoReader.readOnce(t) { shot, detail ->
            main.post {
                if (!running) return@post
                lastBeat = System.currentTimeMillis()
                if (shot == null) {`,
`        AutoReader.readOnce(t) { shot0, detail ->
            main.post {
                if (!running) return@post
                lastBeat = System.currentTimeMillis()
                if (shot0 == null) {`, 'AutoDriver A 回调改名');

  // B. 读屏后立刻做同色换子修复
  s = rep(s, `                shotFail = 0
                // 动画中间帧不算数：`,
`                shotFail = 0
                var shot = shot0
                // 同色换子修复：象棋里棋子不会变类型，同一方也不可能两个子叠在一格，
                // 所以「同一格、同色、但类型变了」100% 是识别错（实测对手走子动画时，紧挨着的
                // 那一格常被读成红车，差异形如 ~CR）。按旧值还原就能直接认，省一次重读（约 0.8 秒）。
                // 只在两帧只差几格时才修：差一大片说明根本不是同一盘棋（换局/整片漏读），修了反而错。
                if (lastFen.isNotEmpty() && cellDiff(lastFen, shot.fen) in 1..6) {
                    val fx = repairTypeSwap(lastFen, shot.fen)
                    if (fx != null) {
                        LogFile.w(TAG, "同色换子识别错，按旧值还原：差异=\${diffCells(lastFen, shot.fen)} → $fx")
                        shot = shot.copy(fen = fx)
                    }
                }
                // 动画中间帧不算数：`, 'AutoDriver B 同色换子修复');

  // C. 预判结果深度闸门
  s = rep(s, `                        if (Ponder.matches(fen)) {
                            info = Ponder.await(fen, thinkMs + 1200L)
                            if (info != null) {
                                tag = "预判命中 d\${info.depth}"
                                Ponder.abort()
                            }
                        }`,
`                        if (Ponder.matches(fen)) {
                            val p = Ponder.await(fen, thinkMs + 1200L)
                            Ponder.abort()
                            if (p != null && p.depth >= wantDepth) {
                                info = p
                                tag = "预判命中 d\${p.depth}"
                            } else if (p != null) {
                                // 双候选分摊时间后深度会掉；不够本档目标深度就不采用，宁可现搜
                                LogFile.w(TAG, "预判命中但深度 \${p.depth} 不够本档目标 $wantDepth，照常真搜")
                            }
                        }`, 'AutoDriver C 深度闸门');

  // D. play()：算「我方落子后」的完整 FEN，不再自己算 ponderFen
  s = rep(s, `        val expected = try {
            val p = Position(before)
            p.side = sideOf(shot.grid)
            p.doMove(mv)
            p.toFen().substringBefore(' ')
        } catch (t: Throwable) {
            ""
        }
        lastMine = sideOf(shot.grid)
        // 预判用：对手最可能的应招 = 这次搜索主变的第二步（引擎自己给的最优应法）。
        // 算出「对手应完之后」的完整 FEN，等对手真走了这步就能直接用。
        val ponderFen = try {
            val opp = pv.getOrNull(1)
            if (opp == null || opp.length < 4) "" else {
                val p2 = Position(before)
                p2.side = sideOf(shot.grid)
                p2.doMove(mv)
                val m2 = Notation.parseUcci(p2, opp)
                if (m2 == 0) "" else {
                    p2.doMove(m2)
                    p2.toFen()
                }
            }
        } catch (t: Throwable) {
            ""
        }`,
`        // 走完这步应该长什么样（只取盘面），以及「我方落子后」的完整 FEN（预判用，轮到对手走）
        val afterMyMove = try {
            val p = Position(before)
            p.side = sideOf(shot.grid)
            p.doMove(mv)
            p.toFen()
        } catch (t: Throwable) {
            ""
        }
        val expected = afterMyMove.substringBefore(' ')
        lastMine = sideOf(shot.grid)
        // 预判用：对手最可能的应招 = 这次搜索主变的第二步（引擎自己给的最优应法）。
        // Ponder 还会用 MultiPV 再猜一个（低档位），这里只把已知的那步传过去。
        val knownReply = pv.getOrNull(1)?.takeIf { it.length >= 4 } ?: ""`, 'AutoDriver D play');

  // E. verify 调用点
  s = rep(s, 'later(settleMs) { verify(before, expected, ponderFen) }',
    'later(settleMs) { verify(before, expected, afterMyMove, knownReply) }', 'AutoDriver E verify 调用');

  // F. startPonder
  s = rep(s, `    private fun startPonder(ponderFen: String) {
        if (ponderFen.isEmpty()) return
        val ctx = ctxRef ?: return
        val ms = thinkMs + 1200L
        val d = depthFor(thinkMs) + 4
        try {
            Ponder.start(ctx, ponderFen, ms, d)
            LogFile.w(TAG, "预判启动 fen=$ponderFen 用时上限\${ms}ms 深度上限$d")
        } catch (t: Throwable) {
            LogFile.w(TAG, "预判启动失败：\${t.message}")
        }
    }`,
`    private fun startPonder(afterMyMove: String, knownReply: String) {
        if (afterMyMove.isEmpty()) return
        val ctx = ctxRef ?: return
        val ms = thinkMs + 1200L
        val d = depthFor(thinkMs) + 4
        // 低档位（≤4 秒）才用 MultiPV 2 猜两种应招：分摊后每次搜索变浅，
        // 高档位的目标深度（22/24）会掉到目标以下，那就不如不预判。
        val two = thinkMs <= 4000L
        try {
            Ponder.start(ctx, afterMyMove, knownReply, ms, d, two)
            LogFile.w(TAG, "预判启动 fen=$afterMyMove 已知应招=$knownReply 双候选=$two 用时上限\${ms}ms 深度上限$d")
        } catch (t: Throwable) {
            LogFile.w(TAG, "预判启动失败：\${t.message}")
        }
    }`, 'AutoDriver F startPonder');

  // G. verify 签名 + 同色换子修复
  s = rep(s, `    private fun verify(before: String, expected: String, ponderFen: String = "") {
        if (!running) return
        val t = tpl ?: return
        AutoReader.readOnce(t) { shot, _ ->
            main.post {
                if (!running) return@post
                lastBeat = System.currentTimeMillis()
                val fen = shot?.fen
                when {
                    fen == null -> later(900L) { verify(before, expected, ponderFen) }`,
`    private fun verify(before: String, expected: String, afterMyMove: String = "", knownReply: String = "") {
        if (!running) return
        val t = tpl ?: return
        AutoReader.readOnce(t) { shot, _ ->
            main.post {
                if (!running) return@post
                lastBeat = System.currentTimeMillis()
                val rawFen = shot?.fen
                // 同色换子（把炮读成车之类）100% 是识别错：按 expected 还原再比，
                // 否则会白判成「对手已应招」或「没走成」，多花一轮。
                val fen = if (rawFen != null && expected.isNotEmpty() && cellDiff(expected, rawFen) in 1..6)
                    repairTypeSwap(expected, rawFen) ?: rawFen else rawFen
                when {
                    fen == null -> later(900L) { verify(before, expected, afterMyMove, knownReply) }`,
    'AutoDriver G verify 签名');

  // H. verify 里的两处 startPonder(ponderFen)
  s = rep(s, 'startPonder(ponderFen)', 'startPonder(afterMyMove, knownReply)', 'AutoDriver H startPonder 调用', true);

  // I. 新增工具函数
  s = rep(s, '    private fun fenDiff(a: String, b: String): Int {',
`    /** 两帧差几格（按格子数，不是按字符数；FEN 里空格是数字，字符差会把 9 和 1 算成一样） */
    private fun cellDiff(a: String, b: String): Int {
        val x = fenBoard(a)
        val y = fenBoard(b)
        if (x.size != 90 || y.size != 90) return 99
        var n = 0
        for (i in 0 until 90) if (x[i] != y[i]) n++
        return n
    }

    /**
     * 同色换子修复：把 cur 里「同色但类型变了」的格按 prev 还原，返回修好的 FEN；没有可修的返回 null。
     *
     * 安全性：同色 = 同一方的子，而同一方的子不会被对方吃掉、也不会两个叠在一格，
     * 所以这种差异只可能来自识别。真正危险的只有「prev 本身把空格读成了子」——
     * 那种情况修完会剩下一个「凭空消失」，后面「一步合法着法解释不了就重读」的闸门会挡住。
     */
    private fun repairTypeSwap(prevFen: String, curFen: String): String? {
        val x = fenBoard(prevFen)
        val y = fenBoard(curFen)
        if (x.size != 90 || y.size != 90) return null
        var fixed = 0
        for (i in 0 until 90) {
            if (x[i] == y[i]) continue
            if (x[i] != ' ' && y[i] != ' ' && x[i].isUpperCase() == y[i].isUpperCase()) {
                y[i] = x[i]
                fixed++
            }
        }
        if (fixed == 0) return null
        return boardToFen(y, curFen.substringAfter(' ', ""))
    }

    /** 90 格写回 FEN；tail 是「走子方 - - 0 1」那一截，没有就不补（读屏给的 FEN 只有盘面） */
    private fun boardToFen(b: CharArray, tail: String): String {
        val sb = StringBuilder()
        for (r in 0 until 10) {
            if (r > 0) sb.append('/')
            var empty = 0
            for (c in 0 until 9) {
                val ch = b[r * 9 + c]
                if (ch == ' ') {
                    empty++
                } else {
                    if (empty > 0) { sb.append(empty); empty = 0 }
                    sb.append(ch)
                }
            }
            if (empty > 0) sb.append(empty)
        }
        return if (tail.isEmpty()) sb.toString() else sb.append(' ').append(tail).toString()
    }

    private fun fenDiff(a: String, b: String): Int {`, 'AutoDriver I 新工具函数');

  wr(p, s);
}

console.log(fail === 0 ? '\nALL OK' : '\n失败 ' + fail + ' 处');
process.exit(fail === 0 ? 0 : 1);
