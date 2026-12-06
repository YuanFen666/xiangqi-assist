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
        val mateIn: Int?,      // 正数=我方能几步杀，负数=对方能几步杀
        val depth: Int,
        val pv: List<String>,  // ucci 着法串
        val elapsedMs: Long
    )

    private var proc: Process? = null
    private var stdin: BufferedWriter? = null
    private val lines = LinkedBlockingQueue<String>()
    private val alive = AtomicBoolean(false)
    private var lastMultiPv = 1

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
