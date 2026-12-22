package com.xq.assist

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 本局时间线：记录自动下棋 / 「帮我下」已经确认落下的每一手。
 *
 * 只在盘面被验证之后记录（或点击已发出且复查确认），不把引擎想一想就当成走过。
 * 同一盘面重复上报会按 boardAfter 去重，防止 verify 与主循环各记一次。
 * 数据只放内存，不写盘；新开一局、或距上一手超过 20 分钟会重新开始。
 */
object Timeline {
    data class Move(
        val n: Int,
        val side: Int,
        val cn: String,
        val ucci: String,
        val score: String,
        val source: String,
        val at: Long,
        val boardAfter: String
    )

    var moves by mutableStateOf<List<Move>>(emptyList())
        private set

    /** 结束原因，例如「对局结束」；空串表示进行中 */
    var result by mutableStateOf("")
        private set

    var startedAt: Long = 0L
        private set

    private const val STALE_MS = 20 * 60 * 1000L

    /** 新开自动：上一局已结束、距开始超过 20 分钟或还没有记录时，清空重来。 */
    fun onAutoStart() {
        val now = System.currentTimeMillis()
        if (moves.isEmpty() || result.isNotEmpty() || now - startedAt > STALE_MS) {
            moves = emptyList()
            result = ""
            startedAt = now
        }
    }

    /** 读到标准开局盘面：视为新的一局。 */
    fun onOpening() {
        if (moves.isNotEmpty() || result.isNotEmpty()) {
            moves = emptyList()
            result = ""
            startedAt = System.currentTimeMillis()
        } else if (startedAt == 0L) {
            startedAt = System.currentTimeMillis()
        }
    }

    fun finish(why: String = "对局结束") {
        result = why
    }

    fun record(side: Int, cn: String, ucci: String, score: String, source: String, boardAfter: String) {
        val key = boardAfter.substringBefore(' ')
        if (moves.isNotEmpty() && moves.last().boardAfter == key) return
        if (startedAt == 0L) startedAt = System.currentTimeMillis()
        val now = System.currentTimeMillis()
        val m = Move(
            n = moves.size + 1,
            side = side,
            cn = cn.ifEmpty { ucci },
            ucci = ucci,
            score = score,
            source = source,
            at = now,
            boardAfter = key
        )
        moves = moves + m
        LogFile.w("Timeline", "第${m.n}手 ${if (side == xq.Pc.RED) "红" else "黑"} ${m.cn}（$ucci）${if (score.isEmpty()) "" else " $score"} [$source]")
    }

    /** 给日志/测试用的紧凑文本 */
    fun text(): String = moves.joinToString(" ") { m ->
        "${m.n}.${if (m.side == xq.Pc.RED) "红" else "黑"}${m.cn}"
    }
}
