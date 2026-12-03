package xq.vision

/**
 * 停稳门槛：连续 N 帧识别结果一致，才认为盘面真的稳定了。
 *
 * 起因：JJ 落子有动画，动画中间那一帧可能被识别成"子已经在半路上"或者"棋盘少一颗子"。
 * 如果拿这种帧去算棋、去点击，就会下崩。固定延时（比如等 600ms）只能靠猜，
 * 而这个门槛是按"看到的事实"判断：盘面连续两次读出来一样，才出手。
 *
 * 思路借鉴自 chess-dike 的"停稳门槛"，实现是自己写的。
 */
class FrameGate(
    private val need: Int = 2,
    /** 两次相同读数之间允许的最大间隔；超时说明中间隔了太久，不算连续 */
    private val maxAgeMs: Long = 2000L
) {
    private var lastFen: String? = null
    private var count = 0
    private var lastAt = 0L

    /**
     * 喂一帧识别结果。
     * @param fen 这一帧读出来的局面；读失败传 null
     * @param tMs 这一帧的时间戳（毫秒，单调递增即可）
     * @return 已经稳定则返回该 FEN，还没稳定返回 null
     */
    fun feed(fen: String?, tMs: Long): String? {
        if (fen == null) {
            reset()
            return null
        }
        if (fen == lastFen && tMs - lastAt <= maxAgeMs && tMs >= lastAt) {
            count++
        } else {
            lastFen = fen
            count = 1
        }
        lastAt = tMs
        return if (count >= need) fen else null
    }

    fun reset() {
        lastFen = null
        count = 0
        lastAt = 0L
    }

    /** 当前连续命中次数，调参/诊断用 */
    val stableCount: Int get() = count
}
