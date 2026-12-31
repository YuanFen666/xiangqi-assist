package com.xq.assist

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
 *
 * 两个候选各占一个后台引擎实例并行搜（1 号 / 2 号），对手走哪个都能立刻拿到结果。
 * 0 号永远只给正式搜索：对手突然落子时不需要先等预判停稳、释放 0 号锁。
 * 两个后台实例互不等待；正式搜索独占另一个实例，不被预判的锁和取消拖住。
 *
 * 只对手机本地引擎做「打断」；走电脑桥时打断不了（桥那头是另一个进程）。
 */
object Ponder {
    private val lock = Any()
    @Volatile private var running = false
    @Volatile private var aborted = false
    /**
     * 代数：每次 start() / abort() 都 +1。
     * 光靠 aborted 不够：start() 会先把 aborted 置回 false，这时上一代还卡在等实例锁上的 worker
     * 会看到「没被打断」，于是又开一次搜索把主线程的真搜堵在锁外面。代一比对就堵住了。
     */
    @Volatile private var gen = 0
    @Volatile private var ctxRef: Context? = null
    private var cands: List<String> = emptyList()
    private var candMoves: List<String> = emptyList()
    private val results = HashMap<String, UciEngine.Info>()
    /**
     * 这一代里已经搜完（无论收敛与否）的候选局面键。
     * 0.3.83：对手走了候选、hit() 打断了那个实例，但如果它当时还没收敛，worker 不会发布结果，
     * 旧代码的 await() 就会一直等到 thinkMs+1200 超时（白等 1~3 秒）才回去正式搜。
     * 有了这个集合，await 一看「这个候选已经结束且没有可发布结果」就立刻返回 null 让正式搜索接手。
     */
    private val done = HashSet<String>()

    val isRunning: Boolean get() = running

    /**
     * @param afterMyMove 我方落子后的完整 FEN（轮到对手走）
     * @param knownReplies 候选应招（ucci），按优先级排好：历史统计里对手真走过的在前，
     *        我们那次搜索主变里的第二步在后。空列表表示一个都不知道。
     * @param watchdogMs 候选搜索的看门狗上限（不是固定思考时长：质量收敛就会提前停）
     * @param maxDepth 候选搜索的深度保险丝
     * @param twoCandidates true = 再用 MultiPV 2 多猜一个应招，两个候选各占一个引擎实例并行搜
     */
    fun start(
        ctx: Context,
        afterMyMove: String,
        knownReplies: List<String>,
        watchdogMs: Long,
        maxDepth: Int,
        twoCandidates: Boolean
    ) {
        abort()
        val myGen = gen
        val app = ctx.applicationContext
        ctxRef = app
        synchronized(lock) { results.clear(); cands = emptyList(); candMoves = emptyList(); done.clear() }
        aborted = false
        running = true
        Thread {
            try {
                val replies = ArrayList<String>()
                for (r in knownReplies) if (r.length >= 4 && r !in replies) replies.add(r)
                // 历史应招+本次主变已经给出两个不同候选时，MultiPV 探测不可能改善名单，
                // 只会白占一个后台实例和 1.8 秒；只有不足两个才需要探测。
                if (twoCandidates && replies.size < 2) {
                    // 这一步只是「猜对手第二可能怎么走」，不需要深搜：20% 时间、深度封顶 12 就够。
                    // （原来给 30% 且用满深度，白吃掉候选搜索的时间，实测让每次预判浅了 1~2 层。）
                    val step1 = watchdogMs * 20 / 100
                    val more = try {
                        PikafishHost.analyzeMultiOn(app, 1, afterMyMove, step1, minOf(maxDepth, 12), 2)
                            .mapNotNull { it.pv.firstOrNull() }
                    } catch (t: Throwable) {
                        emptyList()
                    }
                    for (r in more) if (r.length >= 4 && r !in replies) replies.add(r)
                }
                // 旧一代的协调线程可能刚从 MultiPV 返回；代数不对就什么都不能发布。
                if (aborted || gen != myGen) return@Thread
                val use = replies.take(if (twoCandidates) 2 else 1)
                if (use.isEmpty()) return@Thread
                val fens = use.mapNotNull { afterMove(afterMyMove, it) }
                if (fens.isEmpty()) return@Thread
                synchronized(lock) {
                    if (aborted || gen != myGen) return@Thread
                    cands = fens.map { PosCache.key(it) }
                    candMoves = use
                }
                LogFile.w(
                    "Ponder",
                    "预判候选应招 ${use.joinToString(" ")}（${fens.size} 个局面，${fens.size} 个引擎实例并行）"
                )
                // 1、2 号是后台预判专用实例，0 号正式搜索不被占锁或打断。
                val workers = fens.mapIndexed { i, f ->
                    Thread {
                        try {
                            // gate 在拿到实例锁之后再问一次：被打断时绝不能再开一次搜索把主线程堵住
                            val info = PikafishHost.analyzeSmartOn(
                                app, i + 1, f,
                                maxDepth = maxDepth,
                                watchdogMs = watchdogMs
                            ) { !aborted && gen == myGen }
                            // 引擎没给出可用着法（被中止且没等到 bestmove 等）：也要标记这个候选已结束，
                            // 否则 await 会一直等到超时。
                            if (info == null || info.bestMove.length < 4) {
                                synchronized(lock) { if (gen == myGen) done.add(PosCache.key(f)) }
                                return@Thread
                            }
                            var publish = false
                            synchronized(lock) {
                                // 被对手真实走子打断、或代数已换的预判只是残局，不能冒充已收敛；
                                // 只有同代、未被中止且确实 settled 的结果才同时给主流程和持久缓存。
                                if (gen == myGen) {
                                    done.add(PosCache.key(f))
                                    if (!aborted && info.settled) {
                                        results[PosCache.key(f)] = info
                                        PosCache.put(
                                            f,
                                            PosCache.Entry(info.bestMove, info.depth, info.scoreCp, info.mateIn, info.pv, verified = true)
                                        )
                                        publish = true
                                    }
                                }
                            }
                            LogFile.w(
                                "Ponder",
                                "预判${if (publish) "完成" else "未采纳"} #${i + 1} d${info.depth} 用时${info.elapsedMs}ms settled=${info.settled} ${info.stopReason}"
                            )
                        } catch (t: Throwable) {
                            LogFile.w("Ponder", "预判候选 #${i + 1} 异常：${t.message}")
                        }
                    }.apply { isDaemon = true; name = "ponder-$i" }
                }
                workers.forEach { it.start() }
                workers.forEach { it.join() }
            } finally {
                synchronized(lock) { if (gen == myGen) running = false }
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

    /**
     * 对手真走了预判候选：立刻给对应实例发 stop，让它马上吐 bestmove。
     * 不打断的话，即使对手早就走完，也要等满 movetime（实测 4.16 秒）才有结果。
     */
    fun hit(fen: String): Boolean {
        val k = PosCache.key(fen)
        val idx = synchronized(lock) { if (running) cands.indexOf(k) else -1 }
        if (idx < 0) return false
        val c = ctxRef ?: return false
        try { PikafishHost.abort(c, idx + 1) } catch (_: Throwable) { }
        return true
    }

    /** 上一轮预判猜的是哪几步应招（诊断用） */
    fun candidates(): List<String> = synchronized(lock) { candMoves }

    /**
     * 0.3.87：命中后「接着搜」而不是打断重来。
     * 旧流程 hit() 立刻 stop → 没收敛的预判被丢弃 → 0 号实例从 d1 重搜（真机实测中位 2.6 秒）。
     * 新流程只打断「另一个」候选实例（省核），命中的实例继续迭代到质量收敛（同一套 SmartSearch 闸门）。
     * 返回命中的实例号（1/2），没命中返回 -1。
     */
    fun hitContinue(fen: String): Int {
        val k = PosCache.key(fen)
        val idx = synchronized(lock) { if (running) cands.indexOf(k) else -1 }
        if (idx < 0) return -1
        val c = ctxRef ?: return -1
        for (i in 1 until PikafishHost.INSTANCES) {
            if (i != idx + 1) try { PikafishHost.abort(c, i) } catch (_: Throwable) { }
        }
        return idx + 1
    }

    /** 这个候选当前搜到第几层（0 = 还没开始出 info）；命中时用它判断「接着搜划不划算」 */
    fun progress(fen: String): Int {
        val k = PosCache.key(fen)
        val idx = synchronized(lock) { if (running) cands.indexOf(k) else -1 }
        return if (idx < 0) 0 else PikafishHost.depthOf(idx + 1)
    }

    /** 命中才给结果；没命中返回 null，调用方自己搜 */
    fun take(fen: String): UciEngine.Info? = synchronized(lock) { results[PosCache.key(fen)] }

    /** 等这个局面的结果，最多 ms 毫秒。有结果就立刻返回，不等别的候选搜完。 */
    fun await(fen: String, ms: Long): UciEngine.Info? {
        val k = PosCache.key(fen)
        val end = System.currentTimeMillis() + ms
        while (true) {
            synchronized(lock) {
                results[k]?.let { return it }
                // 这个候选已经搜完但没发布（被打断/未收敛）→ 没有可等的了，立刻交还正式搜索
                if (k in done) return null
            }
            if (!running || System.currentTimeMillis() >= end) break
            try { Thread.sleep(30) } catch (_: Exception) { }
        }
        return synchronized(lock) { results[k] }
    }

    fun abort() {
        val was = running
        gen++
        aborted = true
        synchronized(lock) { results.clear(); cands = emptyList(); done.clear() }
        running = false
        if (was) {
            try { PikafishHost.abortPonder() } catch (_: Throwable) { }
            LogFile.w("Ponder", "预判被打断")
        }
    }
}
