package xq

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pikafish（UCI 引擎）客户端。
 *
 * 只用 java.io，不依赖 Android，PC 上可以拿 Windows 版 exe 直接跑同一套代码做验证。
 * 协议要点：
 *   uci            -> uciok
 *   isready        -> readyok
 *   position fen X
 *   go depth D movetime M
 *   info depth .. score cp N / score mate N .. pv <ucci 着法串>
 *   bestmove X ponder Y
 */
class UciEngine(
    private val exe: File,
    private val workDir: File = exe.parentFile ?: File("."),
    private val evalFile: String = "pikafish.nnue"
) {
    data class Info(
        val bestMove: String,
        val scoreCp: Int?,
        val mateIn: Int?,      // UCI mate N：正数=我方能 N 步杀，负数=对方能 N 步杀；1 步 = 2N-1 ply，见 MateSteps
        val depth: Int,
        val pv: List<String>,  // ucci 着法串
        val elapsedMs: Long,
        val settled: Boolean = false,
        val stopReason: String = ""
    )

    private var proc: Process? = null
    private var stdin: BufferedWriter? = null
    private val lines = LinkedBlockingQueue<String>()
    private val alive = AtomicBoolean(false)
    private var lastMultiPv = 1
    /** 0.3.87：当前这次 smart 搜索到过的最深层（预判命中时判断「接着搜划不划算」用） */
    @Volatile var lastDepth: Int = 0

    val isRunning: Boolean get() = alive.get()

    /** 调试用：引擎的非 info 输出与退出原因都往这里打（app 侧接到 LogFile） */
    var logger: ((String) -> Unit)? = null

    fun start(threads: Int = 2, hashMb: Int = 64, readyTimeoutMs: Long = 15000): Boolean {
        if (alive.get()) return true
        val pb = ProcessBuilder(exe.absolutePath)
            .directory(workDir)
            .redirectErrorStream(true)
        val p = pb.start()
        proc = p
        stdin = BufferedWriter(OutputStreamWriter(p.outputStream, Charsets.UTF_8))
        lines.clear()
        Thread {
            val tail = ArrayDeque<String>()
            try {
                BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8)).forEachLine {
                    lines.offer(it)
                    if (!it.startsWith("info ") || it.contains("ERROR") || it.contains("error")) {
                        tail.addLast(it)
                        if (tail.size > 15) tail.removeFirst()
                        logger?.invoke("out: $it")
                    }
                }
            } catch (_: Exception) {
            } finally {
                alive.set(false)
                logger?.invoke("进程退出，最后输出：${tail.joinToString(" | ")}")
            }
        }.apply { isDaemon = true; name = "pikafish-reader" }.start()
        alive.set(true)

        send("uci")
        if (!waitFor("uciok", readyTimeoutMs)) return false
        send("setoption name Threads value $threads")
        send("setoption name Hash value $hashMb")
        send("setoption name EvalFile value $evalFile")
        send("isready")
        return waitFor("readyok", readyTimeoutMs)
    }

    /** 分析一个局面，返回最优着法与主变 */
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

    /**
     * 质量收敛搜索：边搜边判断主变是否稳定，稳定或算到将死就立刻 stop，
     * 不再等满固定秒数/固定深度。是「去掉思考档位」的核心入口。
     */
    fun searchSmart(fen: String, maxDepth: Int = SmartSearch.MAX_DEPTH, watchdogMs: Long = SmartSearch.WATCHDOG_MS): Info? {
        if (!alive.get()) return null
        logger?.invoke("smart 发送 position fen $fen")
        send("stop")
        send("isready")
        waitFor("readyok", 1500)
        lines.clear()
        // 预判的 MultiPV 2 和算分的 MultiPV 3/4 都复用这个长驻进程。若不恢复成 1，
        // 同一深度会依次吐出第 1、2、…名；Judge 看到第 1 名就下令 stop，
        // 但 buckets 最后留下的可能是第 2 名。正式出招绝不能继承预判的多主变状态。
        if (lastMultiPv != 1) {
            send("setoption name MultiPV value 1")
            lastMultiPv = 1
            send("isready")
            if (!waitFor("readyok", 1500)) {
                logger?.invoke("smart 恢复 MultiPV=1 超时，本次不出招")
                return null
            }
            lines.clear()
        }
        send("position fen $fen")
        val t0 = System.currentTimeMillis()
        lastDepth = 0
        send("go infinite")
        val deadline = t0 + watchdogMs
        val judge = SmartSearch.Judge(maxDepth = maxDepth)
        val buckets = HashMap<Int, String>()   // depth → 该层第一名且带 pv 的最近一条 info
        var stopRequested = false
        var stopAt = 0L
        var best: String? = null
        val stopGraceMs = 1500L

        fun requestStop(reason: String, watchdog: Boolean) {
            if (stopRequested) return
            stopRequested = true
            stopAt = System.currentTimeMillis()
            if (watchdog) judge.markWatchdog()
            logger?.invoke("smart 请求停止 $reason ${judge.stopReason}")
            send("stop")
        }

        // 每次 poll 都会到点检查看门狗：引擎沉默、只发 currmove 或卡在两层之间时，
        // 也必须按截止时间发 stop。发 stop 后最多再等 stopGraceMs 收 bestmove。
        while (best == null) {
            val now = System.currentTimeMillis()
            if (!stopRequested && now >= deadline) requestStop("看门狗到点", true)
            if (stopRequested && now - stopAt >= stopGraceMs) break
            val waitMs = if (stopRequested) 25L else maxOf(1L, minOf(50L, deadline - now))
            val l = lines.poll(waitMs, TimeUnit.MILLISECONDS) ?: continue
            if (l.startsWith("bestmove")) {
                best = l
                break
            }
            if (!l.startsWith("info ") || !l.contains(" pv ")) continue
            if (l.contains(" lowerbound ") || l.contains(" upperbound ")) continue
            if (multipvOf(l) != 1) continue
            val (cp, mate, d) = parseScore(l)
            if (d <= 0) continue
            val pv = l.substringAfter(" pv ", "").trim().split(" ").filter { it.length >= 4 }
            val mv = pv.firstOrNull() ?: continue
            if (mv.length < 4 || mv == "none" || mv == "0000") continue
            buckets[d] = l
            if (d > lastDepth) lastDepth = d
            if (stopRequested) continue
            // poll 期间到点：这层即使看起来稳定也不能越过已经到期的质量预算。
            if (System.currentTimeMillis() >= deadline) {
                requestStop("看门狗到点", true)
                continue
            }
            if (judge.onDepth(d, cp, mate, mv, pv)) {
                logger?.invoke("smart 收敛 ${judge.stopReason} d=$d cp=$cp mate=$mate mv=$mv")
                requestStop("质量收敛", false)
            }
        }

        val elapsed = System.currentTimeMillis() - t0
        val bm = best?.split(" ")?.getOrNull(1)
        if (bm == null || bm.length < 4 || bm == "none" || bm == "0000") return null
        // 权威着法只认引擎自己的 bestmove。UCI 在收到 stop 后可能已经算到半层并改首选，
        // 此时不能把旧层 PV 第一名连同 settled=true 一起返回。
        val judgeAgrees = judge.settled && judge.bestMove == bm
        val reason = when {
            judgeAgrees -> judge.stopReason
            judge.settled -> "bestmoveChanged:${judge.bestMove}->$bm"
            else -> judge.stopReason
        }
        val line = buckets[judge.lastDepth]?.takeIf {
            it.substringAfter(" pv ", "").trim().split(" ").firstOrNull() == bm
        } ?: buckets.values.filter {
            it.substringAfter(" pv ", "").trim().split(" ").firstOrNull() == bm
        }.maxByOrNull { parseScore(it).third }
        if (line == null) {
            // bestmove 是引擎最终判断，但没有任何与它匹配的评分/PV：着法可用，质量未确认。
            return Info(bm, null, null, judge.lastDepth, listOf(bm), elapsed, false, reason)
        }
        val (cp, mate, d) = parseScore(line)
        val pv = line.substringAfter(" pv ", "").trim().split(" ").filter { it.length >= 4 }
        val info = Info(bm, cp, mate, if (d > 0) d else judge.lastDepth, pv, elapsed, judgeAgrees, reason)
        if (!judgeAgrees && judge.lastDepth > 0) {
            if (judge.settled) {
                logger?.invoke("smart 最终 bestmove=$bm 与收敛判断 ${judge.bestMove}@d${judge.lastDepth} 不一致，按未收敛返回")
            } else {
                logger?.invoke("smart 未收敛(${judge.stopReason})，取引擎最终 bestmove=$bm；最后分析着法=${judge.bestMove}@d${judge.lastDepth}，不写可信缓存")
            }
        }
        return info
    }

    /** info 行里的 multipv 序号；没写就是 1 */
    private fun multipvOf(info: String): Int {
        val t = info.split(" ")
        for (i in t.indices) if (t[i] == "multipv") return t.getOrNull(i + 1)?.toIntOrNull() ?: 1
        return 1
    }

    /** 让正在跑的搜索立刻收尾：发 stop，引擎会马上吐 bestmove */
    fun abort() {
        if (!alive.get()) return
        runCatching { send("stop") }
    }

    fun stop() {
        if (!alive.get()) return
        runCatching { send("stop") }
        val end = System.currentTimeMillis() + 2000
        while (System.currentTimeMillis() < end) {
            val l = lines.poll(50, TimeUnit.MILLISECONDS) ?: continue
            if (l.startsWith("bestmove")) break
        }
    }

    fun quit() {
        if (alive.get()) runCatching { send("quit") }
        alive.set(false)
        runCatching { proc?.waitFor(1500, TimeUnit.MILLISECONDS) }
        runCatching { proc?.destroy() }
        proc = null
        stdin = null
    }

    private fun send(s: String) {
        val w = stdin ?: return
        runCatching {
            w.write(s + "\n"); w.flush()
        }
    }

    private fun waitFor(token: String, ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            val l = lines.poll(50, TimeUnit.MILLISECONDS) ?: continue
            if (l.contains(token)) return true
        }
        return false
    }

    /** 从 info 行里取 score / depth */
    private fun parseScore(info: String?): Triple<Int?, Int?, Int> {
        if (info == null) return Triple(null, null, 0)
        val t = info.split(" ")
        var cp: Int? = null
        var mate: Int? = null
        var depth = 0
        for (i in t.indices) {
            when (t[i]) {
                "depth" -> depth = t.getOrNull(i + 1)?.toIntOrNull() ?: depth
                "score" -> when (t.getOrNull(i + 1)) {
                    "cp" -> cp = t.getOrNull(i + 2)?.toIntOrNull()
                    "mate" -> mate = t.getOrNull(i + 2)?.toIntOrNull()
                }
            }
        }
        return Triple(cp, mate, depth)
    }

    companion object {
        /** 把 ucci 坐标转成通俗说法，例如 d2d9 -> d2→d9 */
        fun pretty(ucci: String): String =
            if (ucci.length >= 4) "${ucci.substring(0, 2)}→${ucci.substring(2, 4)}" else ucci
    }
}
