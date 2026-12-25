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
    /**
     * 第二档早停只认「首选本身稳定」，不再要求静态评分每层都锁在 10 分内。
     * 2026-12-25 真机复盘：大量已经连续多层首选相同的局面，只因中局评分正常抖动
     * （例如 +43 → +31 → +38）就被打回重计，硬耗到 9 秒看门狗；其中多手看门狗结果
     * 反而不收敛、无法写入可信缓存。首选连续四层不变、评分锚点漂移不超过 30 分，
     * 且已到旧默认目标 d18，才允许以 robust@dN 收敛。出现无评分、换首选、杀棋类型切换
     * 或超过 30 分的跳变时重新计数，不能靠低分噪声蒙混过关。
     */
    const val ROBUST_LAYERS = 4
    const val ROBUST_CP = 30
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
        private var robustCount = 0
        private var robustCp: Int? = null
        private var robustMate: Int? = null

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
                robustCount = 0
                robustCp = null
                robustMate = null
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
                robustCount = 0
                robustCp = null
                robustMate = null
                if (depth >= maxDepth) {
                    stopReason = "maxDepth"
                    settled = true
                    return true
                }
                return false
            }

            stableCount++
            // 第二档：同首选、同评分类型，评分必须停留在「首选首次出现时」的锚点 ±ROBUST_CP。
            // 越界只清零、不挪锚点：否则 +0,-10,-20… 每 30 分换个锚点会重新累计，慢漂移会被
            // 误当成稳定。评分回到窗口内才重新累计。d18 前绝不因它提前停，不用浅层换速度。
            if (cp != null) {
                val a = robustCp
                if (a == null || robustMate != null) {
                    robustCp = cp
                    robustMate = null
                    robustCount = 1
                } else if (kotlin.math.abs(cp - a) > ROBUST_CP) {
                    robustCount = 0
                } else {
                    robustCount++
                }
            } else {
                val a = robustMate
                if (a == null || robustCp != null) {
                    robustMate = mate
                    robustCp = null
                    robustCount = 1
                } else if (mate != a) {
                    robustCount = 0
                } else {
                    robustCount++
                }
            }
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
            if (depth >= minDepth && robustCount >= ROBUST_LAYERS) {
                stopReason = "robust@d$depth"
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
