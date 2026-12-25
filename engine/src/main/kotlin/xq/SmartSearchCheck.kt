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
        // 旧边界用例继续显式用 0.3.74 的宽门槛，验证底层状态机不因调参丢能力；
        // 默认常量及新档位另有专门的回归。
        fun legacy(minDepth: Int = 18, maxDepth: Int = SmartSearch.MAX_DEPTH) =
            SmartSearch.Judge(minDepth = minDepth, stableLayers = 3, cpEps = 10, maxDepth = maxDepth, robustLayers = 4, robustMargin = 30,
                earlyDepth = Int.MAX_VALUE)

        var j = SmartSearch.Judge()
        var stop = false
        for (d in 1 until SmartSearch.EARLY_DEPTH) stop = j.onDepth(d, 20, null, "h2e2", listOf("h2e2"))
        ok("早收门槛前即使一路稳定也不抢跑", !stop && !j.settled)
        stop = j.onDepth(SmartSearch.EARLY_DEPTH, 21, null, "h2e2", listOf("h2e2"))
        ok("首选连续8层不换且评分稳定则自适应早收", stop && j.settled && j.stopReason == "early@d8")

        // 早收必须由「首选一直没换」驱动：d8 才换的新首选即便评分平稳，也不能马上早收。
        j = SmartSearch.Judge()
        for (d in 1 until 8) j.onDepth(d, 20, null, "a0a1", listOf("a0a1"))
        ok("d8换首选清零连续时长", !j.onDepth(8, 20, null, "b0b1", listOf("b0b1")) && !j.settled)
        var earlyAfterSwitch = false
        for (d in 9..14) earlyAfterSwitch = j.onDepth(d, 20, null, "b0b1", listOf("b0b1")) || earlyAfterSwitch
        ok("换后未满8层不早收", !earlyAfterSwitch && !j.settled)
        ok("新首选连续8层后才早收", j.onDepth(15, 20, null, "b0b1", listOf("b0b1")) && j.stopReason == "early@d15")

        // 首选没换但评分抖动超过稳定窗，同样不能靠时间凑够8层就放行。
        j = SmartSearch.Judge()
        var jitterStop = false
        for (d in 1..12) jitterStop = j.onDepth(d, if (d % 2 == 0) 20 else 0, null, "c0c1", listOf("c0c1")) || jitterStop
        ok("评分来回抖动不触发早收", !jitterStop && !j.settled)

        j = SmartSearch.Judge()
        for (d in 1..7) j.onDepth(d, 20, null, "d0d1", listOf("d0d1"))
        j.onDepth(8, null, null, "d0d1", emptyList())
        ok("有首选但评分缺失时不早收", !j.settled)

        j = legacy()
        for (d in 1..15) j.onDepth(d, 0, null, "a0a1", listOf("a0a1"))
        ok("d15 首选未变不早停", !j.settled)
        ok("d16 换首选后重新累计", !j.onDepth(16, 0, null, "b0b1", listOf("b0b1")))
        ok("换后第2层还不够", !j.onDepth(17, 0, null, "b0b1", listOf("b0b1")))
        ok("换后连续3层才收敛", j.onDepth(18, 0, null, "b0b1", listOf("b0b1")) && j.bestMove == "b0b1")

        j = legacy()
        for (d in 1..16) j.onDepth(d, 10, null, "c0c1", listOf("c0c1"))
        ok("旧默认目标以下 d16 不再提前停", !j.settled)
        ok("d17 仍至少观察三层及新最低深度", !j.onDepth(17, 10, null, "c0c1", listOf("c0c1")) && !j.settled)
        ok("d18 连续稳定才收敛", j.onDepth(18, 10, null, "c0c1", listOf("c0c1")) && j.settled)
        j = legacy(minDepth = 20)
        for (d in 1..15) j.onDepth(d, 10, null, "c0c1", listOf("c0c1"))
        j.onDepth(16, 10, null, "c0c1", listOf("c0c1"))
        j.onDepth(17, 35, null, "c0c1", listOf("c0c1"))
        ok("评分跳变超10重置累计", !j.settled)
        ok("跳变后第2层未满", !j.onDepth(18, 35, null, "c0c1", listOf("c0c1")))
        ok("跳变后第3层仍差一层门槛", !j.onDepth(19, 35, null, "c0c1", listOf("c0c1")))
        ok("跳变后连续3层以上并达最小深度才停", j.onDepth(20, 35, null, "c0c1", listOf("c0c1")))

        j = legacy()
        for (d in 1..15) j.onDepth(d, 40, null, "d0d1", listOf("d0d1"))
        j.onDepth(16, 40, null, "d0d1", listOf("d0d1"))
        j.onDepth(17, 50, null, "d0d1", listOf("d0d1"))
        ok("评分变化恰为10不算抖", j.onDepth(18, 50, null, "d0d1", listOf("d0d1")))

        j = legacy()
        ok("正杀立即停", j.onDepth(3, null, 4, "e0e1", listOf("e0e1")) && j.settled && j.stopReason == "mate4")

        j = legacy()
        j.onDepth(1, null, -2, "e0e1", listOf("e0e1"))
        ok("负杀（我方被杀）不立即停", !j.settled)

        j = legacy(maxDepth = 18)
        for (d in 1..17) j.onDepth(d, if (d % 2 == 0) 20 else 0, null, if (d % 2 == 0) "m$d" else "n$d", emptyList())
        ok("达到最大深度强制停", j.onDepth(18, 0, null, "n18", emptyList()) && j.settled && j.stopReason == "maxDepth")

        j = legacy()
        j.onDepth(5, 0, null, "x", listOf("x"))
        j.markWatchdog()
        ok("看门狗标记未收敛原因", !j.settled && j.stopReason.startsWith("watchdog@d5"))

        j = legacy(minDepth = 16)
        j.onDepth(16, 10, null, "a0a1", listOf("a0a1"))
        j.onDepth(16, 10, null, "a0a1", listOf("a0a1"))
        j.onDepth(16, 10, null, "a0a1", listOf("a0a1"))
        ok("同一深度重复 info 不重复计三层", !j.settled)
        j.onDepth(17, 10, null, "a0a1", listOf("a0a1"))
        ok("逐层前进两层仍不早停", !j.settled)
        ok("实质前进第三层才收敛", j.onDepth(18, 10, null, "a0a1", listOf("a0a1")) && j.settled)
        ok("较浅的迟到 info 不回退深度", !j.onDepth(15, 10, null, "z0z1", listOf("z0z1")) && j.lastDepth == 18)

        // 审查发现的反例：中间层出现「我方被绝杀」不是评分稳定，不能被 null 桥接漏掉。
        j = legacy()
        for (d in 1..16) j.onDepth(d, 10, null, "k0k1", listOf("k0k1"))
        ok("负杀出现记为跳变", !j.onDepth(17, null, -3, "k0k1", listOf("k0k1")) && !j.settled)
        ok("负杀转回评分重新计时", !j.onDepth(18, 50, null, "k0k1", listOf("k0k1")))
        ok("转回评分第2层不早停", !j.onDepth(19, 50, null, "k0k1", listOf("k0k1")))
        ok("转回评分连续3层才停", j.onDepth(20, 50, null, "k0k1", listOf("k0k1")) && j.settled)

        // 第二档早停：首选不动，静态分在正常中局噪声里来回 ±20，不该把已到 minDepth 的
        // 稳定首选打回重计再拖到 9 秒看门狗。仍然只许 d18+ 提前收，且必须最近四层都在锚点 ±30。
        j = legacy()
        for (d in 1..14) j.onDepth(d, 0, null, "p0p1", listOf("p0p1"))
        for ((d, cp) in listOf(15 to 20, 16 to 0, 17 to 20, 18 to 0)) {
            if (d < 18) ok("评分±20抖动 d$d 未到门槛", !j.onDepth(d, cp, null, "p0p1", listOf("p0p1")))
            else ok("首选不变、评分±20抖动 d18 以 robust 收敛", j.onDepth(d, cp, null, "p0p1", listOf("p0p1")) && j.stopReason == "robust@d18")
        }

        j = legacy()
        val lateSwitch = listOf(1 to 0, 2 to 20, 3 to 0, 4 to 20, 5 to 0, 6 to 20, 7 to 0, 8 to 20,
            9 to 0, 10 to 20, 11 to 0, 12 to 20, 13 to 0, 14 to 20, 15 to 0, 16 to 20)
        for ((d, cp) in lateSwitch) j.onDepth(d, cp, null, "a0a1", listOf("a0a1"))
        ok("d17 换首选，旧首选稳定时长清零", !j.onDepth(17, 20, null, "b0b1", listOf("b0b1")))
        ok("换后 robust 第2层不等", !j.onDepth(18, 0, null, "b0b1", listOf("b0b1")))
        ok("换后 robust 第3层不等", !j.onDepth(19, 20, null, "b0b1", listOf("b0b1")))
        ok("换后 robust 连续4层才收敛", j.onDepth(20, 0, null, "b0b1", listOf("b0b1")) && j.stopReason == "robust@d20")

        j = legacy()
        for (d in 1..15) j.onDepth(d, 0, null, "u0u1", listOf("u0u1"))
        ok("评分跳出锚点±30", !j.onDepth(16, 35, null, "u0u1", listOf("u0u1")))
        ok("回到锚点后 robust 从1重计", !j.onDepth(17, 0, null, "u0u1", listOf("u0u1")))
        ok("越界后第2层仍不早停", !j.onDepth(18, 20, null, "u0u1", listOf("u0u1")))
        ok("越界后第3层仍不早停", !j.onDepth(19, 0, null, "u0u1", listOf("u0u1")))
        ok("回锚点最近四层都在带内才 robust", j.onDepth(20, 20, null, "u0u1", listOf("u0u1")) && j.stopReason == "robust@d20")

        j = legacy()
        for ((d, cp) in listOf(1 to 0, 2 to 20, 3 to 0, 4 to 20, 5 to 0, 6 to 20, 7 to 0, 8 to 20,
            9 to 0, 10 to 20, 11 to 0, 12 to 20, 13 to 0, 14 to 20, 15 to 0, 16 to 20, 17 to 0)) {
            j.onDepth(d, cp, null, "v0v1", listOf("v0v1"))
        }
        ok("评分类型切到负杀不沿用评分 robust 计数", !j.onDepth(18, null, -2, "v0v1", listOf("v0v1")))
        ok("负杀第2层不等", !j.onDepth(19, null, -2, "v0v1", listOf("v0v1")))
        ok("负杀重新连续3层按第一档收敛，不借用旧评分层数", j.onDepth(20, null, -2, "v0v1", listOf("v0v1")) && j.stopReason == "stable@d20")

        // 每相邻层只变10，但相对稳定窗口锚点已经漂了180分：不算收敛。
        j = legacy()
        var driftStopped = false
        for (d in 1..25) driftStopped = j.onDepth(d, -(d - 1) * 10, null, "d0d1", listOf("d0d1")) || driftStopped
        ok("逐层各变10的累计漂移不会误收敛", !driftStopped && !j.settled)

        j = legacy()
        j.onDepth(17, null, -10, "q0q1", listOf("q0q1"))
        j.onDepth(18, null, -9, "q0q1", listOf("q0q1"))
        ok("负杀步数变化重置稳定窗口", !j.onDepth(19, null, -9, "q0q1", listOf("q0q1")) && !j.settled)
        ok("负杀步数稳定3层且达最小深度才停", j.onDepth(20, null, -9, "q0q1", listOf("q0q1")) && j.settled)

        j = legacy()
        for (d in 1..18) j.onDepth(d, null, null, "r0r1", listOf("r0r1"))
        ok("没有评分的层不能靠重复第一名冒充收敛", !j.settled)
        j.onDepth(19, 15, null, "r0r1", listOf("r0r1"))
        j.onDepth(20, null, null, "r0r1", listOf("r0r1"))
        ok("评分->缺失->评分清除旧锚点重新累计", !j.onDepth(21, 15, null, "r0r1", listOf("r0r1")) && !j.settled)
        ok("重新累计第2层仍不早停", !j.onDepth(22, 15, null, "r0r1", listOf("r0r1")) && !j.settled)
        ok("重新累计满3层才停", j.onDepth(23, 15, null, "r0r1", listOf("r0r1")) && j.settled)

        // 2026-12-25 真机 84 个局面逐层回放选出的默认档：固定 d15 仍保留给不稳定局面，
        // 但持续无分歧的局面从 d8 起即可自适应收手；首选/评分任一不稳都退回原门槛。
        ok(
            "默认档为d15回退门槛+早收8层/2层稳定/2层稳健/连续8层/5秒",
            SmartSearch.MIN_DEPTH == 15 && SmartSearch.STABLE_LAYERS == 2 && SmartSearch.CP_EPS == 12 &&
                SmartSearch.ROBUST_LAYERS == 3 && SmartSearch.ROBUST_CP == 40 && SmartSearch.WATCHDOG_MS == 5000L &&
                SmartSearch.EARLY_DEPTH == 8 && SmartSearch.EARLY_STABLE_LAYERS == 2 &&
                SmartSearch.EARLY_ROBUST_LAYERS == 2 && SmartSearch.EARLY_HELD_LAYERS == 8
        )
        j = SmartSearch.Judge()
        for (d in 1..14) j.onDepth(d, 20, null, "a0a1", listOf("a0a1"))
        ok("新首选出现的第一层绝不抢跑", !j.onDepth(15, 20, null, "b0b1", listOf("b0b1")))
        ok("换首选后连续第二层才收敛", j.onDepth(16, 20, null, "b0b1", listOf("b0b1")) && j.stopReason == "stable@d16")

        j = SmartSearch.Judge()
        for (d in 1..14) {
            ok("稳健档 d$d 未到最低深度绝不早停", !j.onDepth(d, if (d % 2 == 0) 20 else 0, null, "s0s1", listOf("s0s1")))
        }
        ok("首选未变、评分往返±20时按稳健档三层收敛", j.onDepth(15, 0, null, "s0s1", listOf("s0s1")) && j.stopReason == "robust@d15")

        j = SmartSearch.Judge(minDepth = 18)
        for (d in 1..15) j.onDepth(d, if (d % 2 == 0) 20 else 0, null, "t0t1", listOf("t0t1"))
        ok("稳健档超过40分仍必须清零", !j.onDepth(16, 65, null, "t0t1", listOf("t0t1")) && !j.settled)
        ok("回到原锚点±40内才从第1层重计", !j.onDepth(17, 20, null, "t0t1", listOf("t0t1")))
        // 评分继续在锚点 0 的 ±12 之外往返，稳定档不累计；只看稳健档何时满三层。
        ok("回锚点后第2层仍不够稳健三层", !j.onDepth(18, 0, null, "t0t1", listOf("t0t1")))
        ok("回锚点连续第3层才稳妥收敛", j.onDepth(19, 20, null, "t0t1", listOf("t0t1")) && j.stopReason == "robust@d19")

        println("SmartSearchCheck ${n - bad}/$n")
        if (bad != 0) throw AssertionError("$bad failed")
    }
}
