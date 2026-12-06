package com.xq.assist

import android.content.Context
import xq.UciEngine

/**
 * 预判（ponder）：我方落子后，趁对手思考，先让引擎搜「对手最可能应招之后」的局面。
 *
 * 对手真走了那步 → 结果直接能用，省掉一整次思考；没走 → 丢掉重搜，只浪费电。
 * 应招取自我们自己那次搜索的主变第二步（引擎自己给的最优应法），不用另外猜。
 *
 * 只对手机本地引擎做「打断」；走电脑桥时打断不了（桥那头是另一个进程），
 * 桥会在超时后自己收尾，所以那种情况下预判只当「命中就白赚」。
 */
object Ponder {
    @Volatile private var token = ""
    @Volatile private var result: UciEngine.Info? = null
    @Volatile private var running = false
    @Volatile private var ctxRef: Context? = null

    val isRunning: Boolean get() = running

    fun start(ctx: Context, fen: String, ms: Long, depth: Int) {
        abort()
        val tk = PosCache.key(fen)
        ctxRef = ctx.applicationContext
        token = tk
        result = null
        running = true
        Thread {
            val info = try { PikafishHost.analyze(ctx, fen, ms, depth) } catch (t: Throwable) { null }
            if (tk == token) {
                result = info
                running = false
                if (info != null && info.bestMove.length >= 4) {
                    PosCache.put(fen, PosCache.Entry(info.bestMove, info.depth, info.scoreCp, info.mateIn, info.pv))
                }
                LogFile.w("Ponder", "预判结束 d${info?.depth ?: 0} 用时${info?.elapsedMs ?: 0}ms")
            }
        }.apply { isDaemon = true; name = "ponder" }.start()
    }

    /** 预判的就是这个局面吗 */
    fun matches(fen: String): Boolean = PosCache.key(fen) == token

    /** 命中才给结果；没命中返回 null，调用方自己搜 */
    fun take(fen: String): UciEngine.Info? = if (matches(fen)) result else null

    /** 还在算就等它，最多 ms 毫秒；等到就返回结果 */
    fun await(fen: String, ms: Long): UciEngine.Info? {
        if (!matches(fen)) return null
        val end = System.currentTimeMillis() + ms
        while (running && System.currentTimeMillis() < end) {
            try { Thread.sleep(40) } catch (_: Exception) { }
        }
        return if (matches(fen)) result else null
    }

    fun abort() {
        val was = running
        token = ""
        running = false
        result = null
        if (was) {
            val c = ctxRef
            if (c != null) {
                try { PikafishHost.abort(c) } catch (_: Throwable) { }
            }
            LogFile.w("Ponder", "预判被打断")
        }
    }
}
