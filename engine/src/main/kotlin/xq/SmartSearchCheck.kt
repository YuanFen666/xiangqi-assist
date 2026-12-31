package xq

/** 离线校验「搜索到质量收敛即停」状态机；用法 JVM 启动 xq.SmartSearchCheckKt。 */
object SmartSearchCheck {
    @JvmStatic
    fun main(args: Array<String>) {
        var n = 0
        var bad = 0
        fun ok(name: String, v: Boolean) {
            n++
            if (!v) { bad++; println("FAIL $name") } else println("PASS $name")
        }
        // 下面这些状态机用例按 d15 门槛写的，显式指定 minDepth=15 与默认值解耦
        fun judge() = SmartSearch.Judge(minDepth = 15)

        // ---- 0.3.92 默认门槛（回到 0.3.87 的甜点位：d20 / 8s）----
        ok(
            "0.3.92 默认门槛：d20 / 稳定2层±12 / 稳健3层±40 / 看门狗8000ms / 杀棋确认2层 / 最大深度32",
            SmartSearch.MIN_DEPTH == 20 && SmartSearch.STABLE_LAYERS == 2 &&
                SmartSearch.CP_EPS == 12 && SmartSearch.ROBUST_LAYERS == 3 &&
                SmartSearch.ROBUST_CP == 40 && SmartSearch.WATCHDOG_MS == 8000L &&
                SmartSearch.MATE_CONFIRM_LAYERS == 2 && SmartSearch.MAX_DEPTH == 32
        )
        var dj = SmartSearch.Judge()
        var dstop = false
        for (d in 1 until 20) dstop = dj.onDepth(d, 20, null, "h2e2", listOf("h2e2")) || dstop
        ok("默认门槛 d20 前不因稳定早停（d19 未停）", !dstop && !dj.settled)
        dstop = dj.onDepth(20, 21, null, "h2e2", listOf("h2e2"))
        ok("默认门槛到 d20 且一直稳定则收敛 stable@d20", dstop && dj.settled && dj.stopReason == "stable@d20")

        var j = SmartSearch.Judge()
        var stop = false
        for (d in 1 until SmartSearch.MIN_DEPTH) stop = j.onDepth(d, 20, null, "h2e2", listOf("h2e2"))
        ok("最小深度前不因稳定早停", !stop && !j.settled)
        stop = j.onDepth(SmartSearch.MIN_DEPTH, 21, null, "h2e2", listOf("h2e2"))
        ok("到最小深度且一直稳定则收敛 stable@d${SmartSearch.MIN_DEPTH}", stop && j.settled && j.stopReason == "stable@d${SmartSearch.MIN_DEPTH}")

        j = judge()
        for (d in 1..14) j.onDepth(d, 0, null, "a0a1", listOf("a0a1"))
        ok("d15 换首选后重新累计", !j.onDepth(15, 0, null, "b0b1", listOf("b0b1")) && !j.settled)
        ok("换后 d16 连续 2 层才收敛 stable@d16", j.onDepth(16, 0, null, "b0b1", listOf("b0b1")) && j.settled && j.stopReason == "stable@d16")

        j = SmartSearch.Judge(minDepth = 16, stableLayers = 3)
        for (d in 1..15) j.onDepth(d, 0, null, "a0a1", listOf("a0a1"))
        ok("显式 stableLayers=3：d16 换首选重置", !j.onDepth(16, 0, null, "b0b1", listOf("b0b1")) && !j.settled)
        ok("stableLayers=3：d17 两层不够", !j.onDepth(17, 0, null, "b0b1", listOf("b0b1")) && !j.settled)
        ok("stableLayers=3：d18 第三层才停", j.onDepth(18, 0, null, "b0b1", listOf("b0b1")) && j.stopReason == "stable@d18")

        // 评分在 ±12 内抖动不算变化
        j = judge()
        for (d in 1..14) j.onDepth(d, 10, null, "c0c1", listOf("c0c1"))
        ok("评分 10→20 在 ±12 内，d15 以 stable 收敛", j.onDepth(15, 20, null, "c0c1", listOf("c0c1")) && j.stopReason == "stable@d15")

        // 评分跳 13：超出稳定窗口，但仍在稳健窗口 ±40 内、首选没变 → d15 以 robust 收敛
        j = judge()
        for (d in 1..14) j.onDepth(d, 0, null, "c0c1", listOf("c0c1"))
        ok("评分跳 13 超稳定窗口，d15 以 robust 收敛", j.onDepth(15, 13, null, "c0c1", listOf("c0c1")) && j.stopReason == "robust@d15")

        // 评分跳 45：超出稳健窗口 ±40 → 重新累计，d16 才 stable
        j = judge()
        for (d in 1..14) j.onDepth(d, 0, null, "d0d1", listOf("d0d1"))
        ok("评分跳 45 超稳健窗口，d15 不停", !j.onDepth(15, 45, null, "d0d1", listOf("d0d1")) && !j.settled)
        ok("跳变后 d16 连续 2 层收敛 stable@d16", j.onDepth(16, 45, null, "d0d1", listOf("d0d1")) && j.settled && j.stopReason == "stable@d16")

        // 首选不变、评分 0/20 交替：每层都超 ±12 稳定窗，但都在稳健锚点 ±40 内 → d15 robust
        j = judge()
        var altStop = false
        for (d in 1..14) altStop = j.onDepth(d, if (d % 2 == 0) 20 else 0, null, "e0e1", listOf("e0e1")) || altStop
        ok("d14 前交替抖动不早停", !altStop && !j.settled)
        ok("d15 首选不变、评分 0/20 交替以 robust 收敛", j.onDepth(15, 0, null, "e0e1", listOf("e0e1")) && j.stopReason == "robust@d15")

        // 逐层各降 15 分的漂移（每层都超过 CP_EPS=12）：锚点每层被重设，稳定计数只到 1；
        // 稳健窗口 40 也很快越界清零 → 不会误收敛，只能由 maxDepth 保险丝停下。
        j = judge()
        var driftStopped = false
        for (d in 1..31) driftStopped = j.onDepth(d, -(d - 1) * 15, null, "f0f1", listOf("f0f1")) || driftStopped
        ok("逐层各降 15 分的累计漂移不会误收敛", !driftStopped && !j.settled)
        ok("漂移到 maxDepth 才由保险丝停下", j.onDepth(32, -31 * 15, null, "f0f1", listOf("f0f1")) && j.stopReason == "maxDepth")

        // 换首选后稳健计数也清零
        j = judge()
        for (d in 1..14) j.onDepth(d, 20, null, "a0a1", listOf("a0a1"))
        ok("d15 换首选，旧首选稳定时长清零", !j.onDepth(15, 20, null, "b0b1", listOf("b0b1")) && !j.settled)
        ok("换后 d16 连续 2 层收敛 stable@d16", j.onDepth(16, 20, null, "b0b1", listOf("b0b1")) && j.settled && j.stopReason == "stable@d16")

        // 同一深度重复 info 不能重复投票
        j = judge()
        j.onDepth(16, 10, null, "a0a1", listOf("a0a1"))
        j.onDepth(16, 10, null, "a0a1", listOf("a0a1"))
        j.onDepth(16, 10, null, "a0a1", listOf("a0a1"))
        ok("同一深度重复 info 不重复计层", !j.settled)
        ok("逐层前进一层收敛 stable@d17", j.onDepth(17, 10, null, "a0a1", listOf("a0a1")) && j.settled && j.stopReason == "stable@d17")
        ok("较浅的迟到 info 不回退深度", !j.onDepth(15, 10, null, "z0z1", listOf("z0z1")) && j.lastDepth == 17)

        // ---- 正杀：必须被深度证明（depth >= 2N-1）并连续确认 ----
        j = judge()
        ok("d1 mate3 未证明不停", !j.onDepth(1, null, 3, "m0m1", listOf("m0m1")) && !j.settled && !j.lastMateProven)
        ok("d2 mate3 未证明不停", !j.onDepth(2, null, 3, "m0m1", listOf("m0m1")) && !j.settled)
        ok("d4 mate3 仍未证明（需 d5）", !j.onDepth(4, null, 3, "m0m1", listOf("m0m1")) && !j.settled && !j.lastMateProven)
        ok("d5 mate3 首次证明，只算确认第 1 层", !j.onDepth(5, null, 3, "m0m1", listOf("m0m1")) && !j.settled && j.lastMateProven)
        ok("d6 mate3 连续第 2 层确认才停 mate3@d6", j.onDepth(6, null, 3, "m0m1", listOf("m0m1")) && j.settled && j.stopReason == "mate3@d6")
        ok("收敛后浅层 mate 不能覆盖已确认结论", !j.onDepth(7, null, 9, "m0m1", listOf("m0m1")) && j.stopReason == "mate3@d6")

        // 0.3.82 真机日志复刻：杀15@d1 → 杀16@d13 → 杀9@d13，全部只是浅层估计，不应停
        j = judge()
        ok("日志复刻 杀15@d1 不停", !j.onDepth(1, null, 15, "f0e0", listOf("f0e0")) && !j.settled && !j.lastMateProven)
        ok("日志复刻 杀16@d13 未证明（需 d31）不停", !j.onDepth(13, null, 16, "e0d0", listOf("e0d0")) && !j.settled && !j.lastMateProven)
        ok("日志复刻 杀9@d13 未证明（需 d17）不停", !j.onDepth(14, null, 9, "e0d0", listOf("e0d0")) && !j.settled)
        ok("杀9 到 d17 首次证明，确认第 1 层", !j.onDepth(17, null, 9, "e0d0", listOf("e0d0")) && !j.settled && j.lastMateProven)
        ok("杀9 到 d18 确认第 2 层才停 mate9@d18", j.onDepth(18, null, 9, "e0d0", listOf("e0d0")) && j.settled && j.stopReason == "mate9@d18")

        // mate 1：proofDepth=1，d1 首次证明，d2 确认
        j = judge()
        ok("mate1@d1 已证明但只第 1 层", !j.onDepth(1, null, 1, "g0g1", listOf("g0g1")) && !j.settled && j.lastMateProven)
        ok("mate1@d2 确认第 2 层停 mate1@d2", j.onDepth(2, null, 1, "g0g1", listOf("g0g1")) && j.settled && j.stopReason == "mate1@d2")

        // 已证明杀棋中途换首选：确认清零
        j = judge()
        j.onDepth(5, null, 3, "a0a1", listOf("a0a1"))
        ok("已证明杀棋换首选后重新确认", !j.onDepth(6, null, 3, "b0b1", listOf("b0b1")) && !j.settled)
        ok("换后 d7 第 2 层才停", j.onDepth(7, null, 3, "b0b1", listOf("b0b1")) && j.stopReason == "mate3@d7")

        // 已证明杀棋后出现不同步数的未证明浅层杀：清零、不收敛
        j = judge()
        j.onDepth(5, null, 3, "a0a1", listOf("a0a1"))
        ok("已证明 mate3 后出现未证明 mate8 清零", !j.onDepth(6, null, 8, "a0a1", listOf("a0a1")) && !j.settled)
        ok("未证明 mate8 在 d7 仍不停（需 d15）", !j.onDepth(7, null, 8, "a0a1", listOf("a0a1")) && !j.settled)

        // 负杀：未证明不收敛，证明后按稳定层数停
        j = judge()
        ok("d1 mate-3 未证明不停", !j.onDepth(1, null, -3, "e0e1", listOf("e0e1")) && !j.settled)
        ok("d4 mate-3 未证明不停", !j.onDepth(4, null, -3, "e0e1", listOf("e0e1")) && !j.settled)
        ok("d5 mate-3 证明，第 1 层", !j.onDepth(5, null, -3, "e0e1", listOf("e0e1")) && !j.settled)
        ok("d14 mate-3 已稳定但仍受最低深度门槛约束", !j.onDepth(14, null, -3, "e0e1", listOf("e0e1")) && !j.settled)
        ok("d15 mate-3 达最低深度后以 stable@d15 收尾", j.onDepth(15, null, -3, "e0e1", listOf("e0e1")) && j.settled && j.stopReason == "stable@d15")

        // 评分 → 负杀 → 评分：类型切换必须重新计时
        j = judge()
        for (d in 1..14) j.onDepth(d, 10, null, "k0k1", listOf("k0k1"))
        ok("d15 负杀出现记为类型切换", !j.onDepth(15, null, -2, "k0k1", listOf("k0k1")) && !j.settled)
        ok("负杀转回评分重新计时", !j.onDepth(16, 50, null, "k0k1", listOf("k0k1")) && !j.settled)
        ok("转回评分连续 2 层才停", j.onDepth(17, 50, null, "k0k1", listOf("k0k1")) && j.settled && j.stopReason == "stable@d17")

        // 负杀步数变化重置窗口（按 d15 门槛写，显式指定与默认值解耦）
        j = SmartSearch.Judge(minDepth = 15)
        ok("d17 mate-10 未证明（需 d19）", !j.onDepth(17, null, -10, "q0q1", listOf("q0q1")) && !j.settled)
        ok("d18 mate-9 已证明但步数变了，只第 1 层", !j.onDepth(18, null, -9, "q0q1", listOf("q0q1")) && !j.settled)
        ok("d19 mate-9 第 2 层停", j.onDepth(19, null, -9, "q0q1", listOf("q0q1")) && j.settled)

        // 没有评分的层不能冒充收敛
        j = judge()
        for (d in 1..18) j.onDepth(d, null, null, "r0r1", listOf("r0r1"))
        ok("没有评分的层不能靠重复第一名冒充收敛", !j.settled)
        j.onDepth(19, 15, null, "r0r1", listOf("r0r1"))
        j.onDepth(20, null, null, "r0r1", listOf("r0r1"))
        ok("评分->缺失->评分清除旧锚点重新累计", !j.onDepth(21, 15, null, "r0r1", listOf("r0r1")) && !j.settled)
        ok("重新累计第 2 层才停", j.onDepth(22, 15, null, "r0r1", listOf("r0r1")) && j.settled && j.stopReason == "stable@d22")

        // 最大深度保险丝
        j = SmartSearch.Judge(maxDepth = 18)
        for (d in 1..17) j.onDepth(d, if (d % 2 == 0) 20 else 0, null, if (d % 2 == 0) "m$d" else "n$d", emptyList())
        ok("达到最大深度强制停 maxDepth", j.onDepth(18, 0, null, "n18", emptyList()) && j.settled && j.stopReason == "maxDepth")

        j = SmartSearch.Judge(maxDepth = 18)
        var noScoreStop = false
        for (d in 1..17) noScoreStop = j.onDepth(d, null, null, "r0r1", listOf("r0r1")) || noScoreStop
        ok("无评分也能由 maxDepth 保险丝收尾", !noScoreStop && j.onDepth(18, null, null, "r0r1", listOf("r0r1")) && j.stopReason == "maxDepth")

        // 看门狗
        j = judge()
        j.onDepth(5, 0, null, "x", listOf("x"))
        j.markWatchdog()
        ok("看门狗标记未收敛原因", !j.settled && j.stopReason == "watchdog@d5")

        println("SmartSearchCheck ${n - bad}/$n")
        if (bad != 0) throw AssertionError("$bad failed")
    }
}
