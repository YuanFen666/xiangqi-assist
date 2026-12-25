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
        fun judge() = SmartSearch.Judge()

        var j = judge()
        var stop = false
        for (d in 1 until SmartSearch.MIN_DEPTH) stop = j.onDepth(d, 20, null, "h2e2", listOf("h2e2"))
        ok("最小深度前不因稳定早停", !stop)
        stop = j.onDepth(SmartSearch.MIN_DEPTH, 21, null, "h2e2", listOf("h2e2"))
        ok("到最小深度且一直稳定则收敛", stop && j.settled && j.stopReason.startsWith("stable"))

        j = judge()
        for (d in 1..15) j.onDepth(d, 0, null, "a0a1", listOf("a0a1"))
        ok("d15 首选未变不早停", !j.settled)
        ok("d16 换首选后重新累计", !j.onDepth(16, 0, null, "b0b1", listOf("b0b1")))
        ok("换后第2层还不够", !j.onDepth(17, 0, null, "b0b1", listOf("b0b1")))
        ok("换后连续3层才收敛", j.onDepth(18, 0, null, "b0b1", listOf("b0b1")) && j.bestMove == "b0b1")

        j = judge()
        for (d in 1..16) j.onDepth(d, 10, null, "c0c1", listOf("c0c1"))
        ok("旧默认目标以下 d16 不再提前停", !j.settled)
        ok("d17 仍至少观察三层及新最低深度", !j.onDepth(17, 10, null, "c0c1", listOf("c0c1")) && !j.settled)
        ok("d18 连续稳定才收敛", j.onDepth(18, 10, null, "c0c1", listOf("c0c1")) && j.settled)
        j = SmartSearch.Judge(minDepth = 20)
        for (d in 1..15) j.onDepth(d, 10, null, "c0c1", listOf("c0c1"))
        j.onDepth(16, 10, null, "c0c1", listOf("c0c1"))
        j.onDepth(17, 35, null, "c0c1", listOf("c0c1"))
        ok("评分跳变超10重置累计", !j.settled)
        ok("跳变后第2层未满", !j.onDepth(18, 35, null, "c0c1", listOf("c0c1")))
        ok("跳变后第3层仍差一层门槛", !j.onDepth(19, 35, null, "c0c1", listOf("c0c1")))
        ok("跳变后连续3层以上并达最小深度才停", j.onDepth(20, 35, null, "c0c1", listOf("c0c1")))

        j = SmartSearch.Judge(minDepth = 18)
        for (d in 1..15) j.onDepth(d, 40, null, "d0d1", listOf("d0d1"))
        j.onDepth(16, 40, null, "d0d1", listOf("d0d1"))
        j.onDepth(17, 50, null, "d0d1", listOf("d0d1"))
        ok("评分变化恰为10不算抖", j.onDepth(18, 50, null, "d0d1", listOf("d0d1")))

        j = judge()
        ok("正杀立即停", j.onDepth(3, null, 4, "e0e1", listOf("e0e1")) && j.settled && j.stopReason == "mate4")

        j = judge()
        j.onDepth(1, null, -2, "e0e1", listOf("e0e1"))
        ok("负杀（我方被杀）不立即停", !j.settled)

        j = SmartSearch.Judge(maxDepth = 18)
        for (d in 1..17) j.onDepth(d, if (d % 2 == 0) 20 else 0, null, if (d % 2 == 0) "m$d" else "n$d", emptyList())
        ok("达到最大深度强制停", j.onDepth(18, 0, null, "n18", emptyList()) && j.settled && j.stopReason == "maxDepth")

        j = judge()
        j.onDepth(5, 0, null, "x", listOf("x"))
        j.markWatchdog()
        ok("看门狗标记未收敛原因", !j.settled && j.stopReason.startsWith("watchdog@d5"))

        j = SmartSearch.Judge(minDepth = 16)
        j.onDepth(16, 10, null, "a0a1", listOf("a0a1"))
        j.onDepth(16, 10, null, "a0a1", listOf("a0a1"))
        j.onDepth(16, 10, null, "a0a1", listOf("a0a1"))
        ok("同一深度重复 info 不重复计三层", !j.settled)
        j.onDepth(17, 10, null, "a0a1", listOf("a0a1"))
        ok("逐层前进两层仍不早停", !j.settled)
        ok("实质前进第三层才收敛", j.onDepth(18, 10, null, "a0a1", listOf("a0a1")) && j.settled)
        ok("较浅的迟到 info 不回退深度", !j.onDepth(15, 10, null, "z0z1", listOf("z0z1")) && j.lastDepth == 18)

        // 审查发现的反例：中间层出现「我方被绝杀」不是评分稳定，不能被 null 桥接漏掉。
        j = SmartSearch.Judge(minDepth = 18)
        for (d in 1..16) j.onDepth(d, 10, null, "k0k1", listOf("k0k1"))
        ok("负杀出现记为跳变", !j.onDepth(17, null, -3, "k0k1", listOf("k0k1")) && !j.settled)
        ok("负杀转回评分重新计时", !j.onDepth(18, 50, null, "k0k1", listOf("k0k1")))
        ok("转回评分第2层不早停", !j.onDepth(19, 50, null, "k0k1", listOf("k0k1")))
        ok("转回评分连续3层才停", j.onDepth(20, 50, null, "k0k1", listOf("k0k1")) && j.settled)

        // 第二档早停：首选不动，静态分在正常中局噪声里来回 ±20，不该把已到 minDepth 的
        // 稳定首选打回重计再拖到 9 秒看门狗。仍然只许 d18+ 提前收，且必须最近四层都在锚点 ±30。
        j = SmartSearch.Judge(minDepth = 18)
        for (d in 1..14) j.onDepth(d, 0, null, "p0p1", listOf("p0p1"))
        for ((d, cp) in listOf(15 to 20, 16 to 0, 17 to 20, 18 to 0)) {
            if (d < 18) ok("评分±20抖动 d$d 未到门槛", !j.onDepth(d, cp, null, "p0p1", listOf("p0p1")))
            else ok("首选不变、评分±20抖动 d18 以 robust 收敛", j.onDepth(d, cp, null, "p0p1", listOf("p0p1")) && j.stopReason == "robust@d18")
        }

        j = SmartSearch.Judge(minDepth = 18)
        val lateSwitch = listOf(1 to 0, 2 to 20, 3 to 0, 4 to 20, 5 to 0, 6 to 20, 7 to 0, 8 to 20,
            9 to 0, 10 to 20, 11 to 0, 12 to 20, 13 to 0, 14 to 20, 15 to 0, 16 to 20)
        for ((d, cp) in lateSwitch) j.onDepth(d, cp, null, "a0a1", listOf("a0a1"))
        ok("d17 换首选，旧首选稳定时长清零", !j.onDepth(17, 20, null, "b0b1", listOf("b0b1")))
        ok("换后 robust 第2层不等", !j.onDepth(18, 0, null, "b0b1", listOf("b0b1")))
        ok("换后 robust 第3层不等", !j.onDepth(19, 20, null, "b0b1", listOf("b0b1")))
        ok("换后 robust 连续4层才收敛", j.onDepth(20, 0, null, "b0b1", listOf("b0b1")) && j.stopReason == "robust@d20")

        j = SmartSearch.Judge(minDepth = 18)
        for (d in 1..15) j.onDepth(d, 0, null, "u0u1", listOf("u0u1"))
        ok("评分跳出锚点±30", !j.onDepth(16, 35, null, "u0u1", listOf("u0u1")))
        ok("回到锚点后 robust 从1重计", !j.onDepth(17, 0, null, "u0u1", listOf("u0u1")))
        ok("越界后第2层仍不早停", !j.onDepth(18, 20, null, "u0u1", listOf("u0u1")))
        ok("越界后第3层仍不早停", !j.onDepth(19, 0, null, "u0u1", listOf("u0u1")))
        ok("回锚点最近四层都在带内才 robust", j.onDepth(20, 20, null, "u0u1", listOf("u0u1")) && j.stopReason == "robust@d20")

        j = SmartSearch.Judge(minDepth = 18)
        for ((d, cp) in listOf(1 to 0, 2 to 20, 3 to 0, 4 to 20, 5 to 0, 6 to 20, 7 to 0, 8 to 20,
            9 to 0, 10 to 20, 11 to 0, 12 to 20, 13 to 0, 14 to 20, 15 to 0, 16 to 20, 17 to 0)) {
            j.onDepth(d, cp, null, "v0v1", listOf("v0v1"))
        }
        ok("评分类型切到负杀不沿用评分 robust 计数", !j.onDepth(18, null, -2, "v0v1", listOf("v0v1")))
        ok("负杀第2层不等", !j.onDepth(19, null, -2, "v0v1", listOf("v0v1")))
        ok("负杀重新连续3层按第一档收敛，不借用旧评分层数", j.onDepth(20, null, -2, "v0v1", listOf("v0v1")) && j.stopReason == "stable@d20")

        // 每相邻层只变10，但相对稳定窗口锚点已经漂了180分：不算收敛。
        j = SmartSearch.Judge()
        var driftStopped = false
        for (d in 1..25) driftStopped = j.onDepth(d, -(d - 1) * 10, null, "d0d1", listOf("d0d1")) || driftStopped
        ok("逐层各变10的累计漂移不会误收敛", !driftStopped && !j.settled)

        j = SmartSearch.Judge(minDepth = 18)
        j.onDepth(17, null, -10, "q0q1", listOf("q0q1"))
        j.onDepth(18, null, -9, "q0q1", listOf("q0q1"))
        ok("负杀步数变化重置稳定窗口", !j.onDepth(19, null, -9, "q0q1", listOf("q0q1")) && !j.settled)
        ok("负杀步数稳定3层且达最小深度才停", j.onDepth(20, null, -9, "q0q1", listOf("q0q1")) && j.settled)

        j = SmartSearch.Judge()
        for (d in 1..18) j.onDepth(d, null, null, "r0r1", listOf("r0r1"))
        ok("没有评分的层不能靠重复第一名冒充收敛", !j.settled)
        j.onDepth(19, 15, null, "r0r1", listOf("r0r1"))
        j.onDepth(20, null, null, "r0r1", listOf("r0r1"))
        ok("评分->缺失->评分清除旧锚点重新累计", !j.onDepth(21, 15, null, "r0r1", listOf("r0r1")) && !j.settled)
        ok("重新累计第2层仍不早停", !j.onDepth(22, 15, null, "r0r1", listOf("r0r1")) && !j.settled)
        ok("重新累计满3层才停", j.onDepth(23, 15, null, "r0r1", listOf("r0r1")) && j.settled)

        // 2026-12-25 棋力事故回归锁：0.3.75 把默认最低深度降到 15、0.3.76 又允许 d8 早收，
        // 真机整局 121 次出招中 63 次停在 d8、仅 1 次到 d18，用户明确反馈「一直对面优势」。
        // 收敛默认值必须锁在 0.3.74 获胜版的 d18／连续三稳定／四稳健／九秒保险丝。
        ok(
            "默认门槛锁定获胜基线 d18、稳定3层±10、稳健4层±30、9秒保险丝",
            SmartSearch.MIN_DEPTH == 18 && SmartSearch.STABLE_LAYERS == 3 &&
                SmartSearch.CP_EPS == 10 && SmartSearch.ROBUST_LAYERS == 4 &&
                SmartSearch.ROBUST_CP == 30 && SmartSearch.WATCHDOG_MS == 9000L
        )
        println("SmartSearchCheck ${n - bad}/$n")
        if (bad != 0) throw AssertionError("$bad failed")
    }
}
