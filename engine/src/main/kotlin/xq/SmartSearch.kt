package xq

/**
 * 按「搜索质量收敛」决定何时停下，替代固定秒数/固定深度档位。
 * 连续 stableLayers 层首选不变、评分没有离开稳定窗口即收敛；正杀立即停。
 * 最低深度取旧默认档的目标 18，避免用比原默认更浅的搜索冒充「已经算完」。
 * 纯整数状态，不依赖 Android，可在 JVM 上直接单测。
 */
object SmartSearch {
    const val MIN_DEPTH = 18
    const val STABLE_LAYERS = 3
    const val CP_EPS = 10
    const val MAX_DEPTH = 32
    const val WATCHDOG_MS = 9000L

    class Judge(
        private val minDepth: Int = MIN_DEPTH,
        private val stableLayers: Int = STABLE_LAYERS,
        private val cpEps: Int = CP_EPS,
        private val maxDepth: Int = MAX_DEPTH
    ) {
        var bestMove: String = ""
            private set
        var settled: Boolean = false
            private set
        var stopReason: String = ""
            private set
        var lastDepth: Int = 0
            private set
        var lastCp: Int? = null
            private set
        var lastMate: Int? = null
            private set
        var lastPv: List<String> = emptyList()
            private set

        private var stableCount = 0
        // 用稳定窗口的锚点比较，而不是只比相邻两层：100,90,80,...,-50 这种
        // 每层恰好变化 10 的缓慢漂移，不能一路算作「评分没变」。
        private var anchorCp: Int? = null
        private var anchorMate: Int? = null

        /** 喂进一层的结果，返回 true 表示这一层之后该 stop 了 */
        fun onDepth(depth: Int, cp: Int?, mate: Int?, move: String, pv: List<String>): Boolean {
            // 引擎可能在同一深度多次输出（改 PV、重搜等）。同一层不能重复投票，
            // 否则一次 d16 输出三条相同的 info 就会被误判成「连续三层稳定」。
            if (depth <= lastDepth) return false
            lastDepth = depth
            lastCp = cp
            lastMate = mate
            lastPv = pv

            val moveChanged = move != bestMove
            if (moveChanged) {
                bestMove = move
                stableCount = 0
                anchorCp = null
                anchorMate = null
            }

            // 正杀是已经证明的终点，和评分类型/深度无关，可以立即停。
            if (mate != null && mate > 0) {
                stableCount++
                stopReason = "mate$mate"
                settled = true
                return true
            }

            // cp、负杀、无评分是三种不同的结论。任何一种类型切换都从这一层重新建立
            // 锚点；特别是 cp → 被绝杀 → cp 不能因为中间 cp 为 null 就漏掉跳变。
            var scoreChanged = false
            if (cp != null) {
                val a = anchorCp
                if (a == null || anchorMate != null || kotlin.math.abs(cp - a) > cpEps) {
                    scoreChanged = true
                    anchorCp = cp
                    anchorMate = null
                }
            } else if (mate != null && mate < 0) {
                val a = anchorMate
                if (a == null || anchorCp != null || mate != a) {
                    scoreChanged = true
                    anchorMate = mate
                    anchorCp = null
                }
            } else {
                scoreChanged = true
                anchorCp = null
                anchorMate = null
            }
            if (scoreChanged && !moveChanged) {
                stableCount = 0
            }
            if (cp == null && mate == null) {
                // 没有评分就没有「稳定」可言；只有达到深度保险丝才能结束。
                stableCount = 0
                if (depth >= maxDepth) {
                    stopReason = "maxDepth"
                    settled = true
                    return true
                }
                return false
            }

            stableCount++
            if (depth >= maxDepth) {
                stopReason = "maxDepth"
                settled = true
                return true
            }
            if (depth >= minDepth && stableCount >= stableLayers) {
                stopReason = "stable@d$depth"
                settled = true
                return true
            }
            return false
        }

        fun markWatchdog() {
            if (!settled) stopReason = "watchdog@d$lastDepth"
        }
    }
}
