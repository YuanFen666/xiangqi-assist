package xq

/**
 * 按「搜索质量收敛」决定何时停下，替代固定秒数/固定深度档位。
 * 连续 stableLayers 层首选不变、评分没有离开稳定窗口即收敛；
 * 正杀必须被搜索证明（见 [MateSteps]）并连续确认才停。
 * 纯整数状态，不依赖 Android，可在 JVM 上直接单测。
 *
 * ## 0.3.92 参数（用户反馈「思考时间太久了」，回到 0.3.87 的甜点位）
 * 0.3.91 真机整局（47 手）统计：思考开始→出招 中位 1679ms，但 P75 9312ms / P90 11047ms / 最大 13200ms，
 * >9s 共 13 手（8 手是 10s 看门狗直接收，5 手先等预判 3s 未收敛又重搜，12–13s）。
 * 引擎本身没变慢：真机基准 d20 中位 1289ms（36/41 到），2s 左右本来就能到 d20。
 * 变长的是 0.3.88 的 MIN_DEPTH 20→22、WATCHDOG 8000→10000，和 0.3.87 的 PONDER_HIT_WAIT_MS 2000→3000。
 * 0.3.92 改回：MIN_DEPTH 20、WATCHDOG_MS 8000L、PONDER_HIT_WAIT_MS 2000L（0.3.87 真机整局 175 手：
 * 引擎用时中位 1539ms / P90 3301ms / 最大 7720ms，0 次看门狗）。
 * ## 0.3.88 参数（用户允许「多消耗一点思考时间」换胜率）
 * 0.3.86 把门槛提到 d20 后，0.3.87 真机整局（棋圣/黑棋/防守，175 手，929s）出招 178 手：
 * 139 手停 stable@d20、11 手 d21、3 手 d22，引擎用时中位 1539ms / P90 3301ms / 最大 7720ms，
 * 整局我方思考只占 178s（19%）。真机基准（bench_0384.out，41 个局面 d24/movetime 12000）：
 * d22 中位 2164ms（P90 4918ms，34/41 到）、d24 中位 3791ms（P90 6705ms，31/41 到）；
 * d20→d22 有 9.7% 的局面换首选（d15→d20 为 22.6%），换着局面评分差 ≤30cp（中位 2–5cp）。
 * 所以 0.3.88 把 MIN_DEPTH 20 → 22、WATCHDOG_MS 8000 → 10000：多花约 1 秒，换深 2 层；
 * 其余参数沿用 0.3.86：2 层 / ±12 / 稳健 3 层 ±40 / 杀棋确认 2 层 / 最大深度 32。
 * ## 0.3.86 参数（用户反馈「对面下正招就和棋」，允许再多花一点思考时间）
 * 0.3.86 把 MIN_DEPTH 15 → 20、WATCHDOG_MS 6000 → 8000：拿 0.3.83 整局 41 个代表性局面在手机上
 * 做基准（Pikafish 4 线程 / 256MB 哈希 / go depth 24 movetime 12000）逐层看用时与到达率：
 * d15 中位 231ms、d20 中位 1289ms（p90 4664ms，36/41 局面能到）、d22 中位 2164ms（34/41）、
 * d24 中位 3791ms（31/41）。d15→d20 有 22.6% 的局面换了首选，但所有局面评分差 ≤30cp（中位 2–5cp）；
 * d20→d22 只有 9.7% 换着。0.3.85 真机第 4 局（0.3.84）出手耗时中位仅 21ms、p90 144ms ——
 * 原来停得太浅，大多在 1 秒内就收敛；对手中位思考 2.4 秒、p90 4.5 秒，深度 20 + 看门狗 8 秒
 * 仍能在对手落子前出招。均势残局里评分一直在 0 附近，光靠加深几乎不会改变评价 —— 和棋的主因
 * 是接受重复局面，所以同版本另加「求胜避重复」（见 AutoDriver.pickNonRepeating）。
 * 其余参数沿用 0.3.83：2 层 / ±12 / 稳健 3 层 ±40 / 杀棋确认 2 层 / 最大深度 32。
 * ## 0.3.84 参数（真机基准找甜点位）
 * 0.3.84 把 MIN_DEPTH 16 → 15：拿 0.3.83 整局 121 个真实局面在手机上做基准
 * （Pikafish 4 线程 / 256MB 哈希 / go depth 18 movetime 3000），逐层看「该层首选 vs d18 首选」
 * 与到达该层的用时：d14 777ms / 换着 21.5%，d15 921ms / 15.7%，d16 1037ms / 16.5%，
 * d17 1167ms / 8.3%，d18 1438ms / 0%。所有换着的局面评分差都 ≤6cp（等于同分不同着）。
 * d15 与 d16 质量相同却省 ~11% 时间，再降到 d14 只再省 ~16% 时间但换着升到 21.5% —— d15 是拐点。
 * 其余参数沿用 0.3.83：2 层 / ±12 / 稳健 3 层 ±40 / 看门狗 6000ms / 杀棋确认 2 层 / 最大深度 32。
 * ## 0.3.83 参数（用户明确允许「牺牲一点着手质量」换时间）
 * 旧值 18 / 3 层 / ±10 / 稳健 4 层 ±30 / 看门狗 9000ms 是 0.3.77 定的，真机一整局
 * 引擎自报中位 559ms、用户感知常等数秒。0.3.83 改为 16 / 2 层 / ±12 / 稳健 3 层 ±40 / 6000ms：
 * 仍比被用户反馈「棋质受损」的 0.3.75（15 / 2 / ±12 / 3 / ±40 / 5000ms）深一层、看门狗多 1 秒，
 * 且保留了 0.3.75 没有的稳健档、杀棋证明与缓存质量闸门。真机对比数据见 docs/HANDOVER.md §4.45。
 */
object SmartSearch {
    const val MIN_DEPTH = 20
    const val STABLE_LAYERS = 2
    const val CP_EPS = 12
    /**
     * 第二档早停只认「首选本身稳定」，不再要求静态评分每层都锁在 cpEps 内。
     * 2026-12-25 真机复盘：大量已经连续多层首选相同的局面，只因中局评分正常抖动
     * （例如 +43 → +31 → +38）就被打回重计，硬耗到看门狗；其中多手看门狗结果
     * 反而不收敛、无法写入可信缓存。首选连续多层不变、评分锚点漂移不超过 robustCp，
     * 且已到 minDepth，才允许以 robust@dN 收敛。出现无评分、换首选、杀棋类型切换
     * 或超过 robustCp 的跳变时重新计数，不能靠低分噪声蒙混过关。
     */
    const val ROBUST_LAYERS = 3
    const val ROBUST_CP = 40
    const val MAX_DEPTH = 32
    const val WATCHDOG_MS = 8000L

    /**
     * 已证明的杀棋还要连续多少个深度层一致才停。
     * 引擎的 depth 会跳层（d3 → d5），所以按「层」计而不是按 ply 差计。
     */
    const val MATE_CONFIRM_LAYERS = 2

    class Judge(
        private val minDepth: Int = MIN_DEPTH,
        private val stableLayers: Int = STABLE_LAYERS,
        private val cpEps: Int = CP_EPS,
        private val maxDepth: Int = MAX_DEPTH,
        private val mateConfirmLayers: Int = MATE_CONFIRM_LAYERS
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
        /** 最近一层报的 mate 是否已被该层深度证明（见 [MateSteps.proven]） */
        var lastMateProven: Boolean = false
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
        /** 已证明的正杀连续一致层数 */
        private var mateCount = 0

        /** 深度保险丝：到 maxDepth 就停，但不会把未证明的杀棋标成「证明过」 */
        private fun fuse(depth: Int): Boolean {
            if (depth >= maxDepth) {
                stopReason = "maxDepth"
                settled = true
                return true
            }
            return false
        }

        /** 喂进一层的结果，返回 true 表示这一层之后该 stop 了 */
        fun onDepth(depth: Int, cp: Int?, mate: Int?, move: String, pv: List<String>): Boolean {
            // 引擎可能在同一深度多次输出（改 PV、重搜等）。同一层不能重复投票，
            // 否则一次 d16 输出三条相同的 info 就会被误判成「连续三层稳定」。
            if (depth <= lastDepth) return false
            lastDepth = depth
            lastCp = cp
            lastMate = mate
            lastPv = pv
            lastMateProven = MateSteps.proven(mate, depth)

            val moveChanged = move != bestMove
            if (moveChanged) {
                bestMove = move
                stableCount = 0
                anchorCp = null
                anchorMate = null
                robustCount = 0
                robustCp = null
                robustMate = null
                mateCount = 0
            }

            // 正杀：UCI mate N = 走子方 N 步杀 = 2N-1 ply。0.3.82 及以前「任何 mate>0 立即停」
            // 是真机 杀15(d1,8ms) → 杀16(d13) → 杀9 → 杀8 → 杀1 跳变的根因：那些全是
            // 置换表里取回的浅层估计，不是证明。现在只有 depth >= 2N-1 才算证明，
            // 并且要连续 mateConfirmLayers 个深度层一致（首选不变、mate 值不变）才停。
            if (mate != null && mate > 0) {
                val sameMate = anchorMate == mate
                anchorMate = mate
                anchorCp = null
                stableCount = 0
                robustCount = 0
                robustCp = null
                robustMate = null
                if (!lastMateProven) {
                    mateCount = 0
                    return fuse(depth)
                }
                mateCount = if (sameMate) mateCount + 1 else 1
                if (mateCount >= mateConfirmLayers) {
                    stopReason = "mate$mate@d$depth"
                    settled = true
                    return true
                }
                return fuse(depth)
            }

            // 负杀（我方被杀）也按同一套语义：浅层负杀同样只是 TT 估计，不累计、不收敛。
            if (mate != null && mate < 0) {
                val a = anchorMate
                if (a == null || anchorCp != null || mate != a) {
                    anchorMate = mate
                    anchorCp = null
                    if (!moveChanged) stableCount = 0
                }
                if (!lastMateProven) {
                    stableCount = 0
                    robustCount = 0
                    robustCp = null
                    robustMate = null
                    return fuse(depth)
                }
            } else if (cp != null) {
                // cp、负杀、无评分是三种不同的结论。任何一种类型切换都从这一层重新建立
                // 锚点；特别是 cp → 被绝杀 → cp 不能因为中间 cp 为 null 就漏掉跳变。
                val a = anchorCp
                if (a == null || anchorMate != null || kotlin.math.abs(cp - a) > cpEps) {
                    anchorCp = cp
                    anchorMate = null
                    if (!moveChanged) stableCount = 0
                }
            } else {
                // 没有评分就没有「稳定」可言；只有达到深度保险丝才能结束。
                anchorCp = null
                anchorMate = null
                stableCount = 0
                robustCount = 0
                robustCp = null
                robustMate = null
                return fuse(depth)
            }

            stableCount++
            // 第二档：同首选、同评分类型，评分必须停留在「首选首次出现时」的锚点 ±ROBUST_CP。
            // 越界只清零、不挪锚点：否则 +0,-10,-20… 每 30 分换个锚点会重新累计，慢漂移会被
            // 误当成稳定。评分回到窗口内才重新累计。minDepth 前绝不因它提前停。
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
            if (fuse(depth)) return true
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
