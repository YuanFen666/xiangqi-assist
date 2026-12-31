package xq

/**
 * 杀棋步数语义（UCI mate N = 走子方 N 步杀 = 2N-1 ply）与显示层唯一入口 EvalText.enginePanelLine 的离线校验。
 * 用法 JVM 启动 xq.MateStepsCheck。
 *
 * 真机证据（0.3.82 tools/tmp/xq_0382_final.log）：浮窗/时间线在杀棋阶段依次显示 15→16→9→8→…→4→12→10→7 步杀，
 * 对应的引擎输出全部是浅层/极短用时的 mate：d1 mate15(8ms)、d13 mate16(17ms)、d13 mate9、d10 mate8、d2 mate7、d2 mate6…
 * 根因是旧 Judge 把任何 mate>0 当成已证明并立刻停，显示层又原样报步数。
 */
object MateStepsCheck {
    @JvmStatic
    fun main(args: Array<String>) {
        var n = 0
        var bad = 0
        fun ok(name: String, v: Boolean) {
            n++
            if (!v) { bad++; println("FAIL $name") } else println("PASS $name")
        }

        // ---- 换算 ----
        ok("mate 1 = 1 ply（立刻将死）", MateSteps.plies(1) == 1 && MateSteps.proofDepth(1) == 1)
        ok("mate 2 = 3 ply", MateSteps.plies(2) == 3 && MateSteps.proofDepth(2) == 3)
        ok("mate 3 = 5 ply", MateSteps.plies(3) == 5 && MateSteps.proofDepth(3) == 5)
        ok("mate 15 = 29 ply", MateSteps.plies(15) == 29 && MateSteps.proofDepth(15) == 29)
        ok("负 mate 取绝对值（对方 N 步杀）", MateSteps.plies(-4) == 7 && MateSteps.proofDepth(-4) == 7)

        // ---- 证明判据 ----
        ok("mate3@d4 未证明", !MateSteps.proven(3, 4))
        ok("mate3@d5 证明", MateSteps.proven(3, 5))
        ok("mate15@d1 未证明（0.3.82 真机 8ms 那个）", !MateSteps.proven(15, 1))
        ok("mate15@d28 未证明，d29 证明", !MateSteps.proven(15, 28) && MateSteps.proven(15, 29))
        ok("mate16@d13 未证明", !MateSteps.proven(16, 13))
        ok("mate9@d13 未证明，d17 证明", !MateSteps.proven(9, 13) && MateSteps.proven(9, 17))
        ok("null / 0 一律不算证明", !MateSteps.proven(null, 40) && !MateSteps.proven(0, 40))
        ok("负 mate 同样要证明", !MateSteps.proven(-3, 4) && MateSteps.proven(-3, 5))
        ok("provenMate 未证明返回 null", MateSteps.provenMate(15, 1) == null && MateSteps.provenMate(3, 5) == 3 && MateSteps.provenMate(null, 9) == null)

        // ---- 对局推进：双方各走一着（2 ply）后同一个杀 N → N-1 ----
        ok("15 步杀走完一回合变 14", MateSteps.afterFullMove(15) == 14)
        ok("9 步杀走完一回合变 8", MateSteps.afterFullMove(9) == 8)
        ok("2 步杀走完一回合变 1", MateSteps.afterFullMove(2) == 1)
        var seq = 15
        val chain = ArrayList<Int>()
        chain.add(seq)
        while (seq > 1) { seq = MateSteps.afterFullMove(seq); chain.add(seq) }
        ok("15 步杀随推进严格递减 15→14→…→1", chain == (15 downTo 1).toList())
        // 每走一回合剩余杀棋所需 ply 正好减 2：2N-1 → 2(N-1)-1
        ok("每回合所需 ply 减 2", MateSteps.plies(15) - MateSteps.plies(14) == 2)
        // 同一个杀的证明深度也随之减 2：d29 证明的 15 步杀，5 回合后 d19 证明 10 步杀
        ok("证明深度随步数同步减 2", MateSteps.proofDepth(15) - MateSteps.proofDepth(10) == 10)

        // ---- 显示层：未证明的浅层 mate 不报步数 ----
        val l1 = EvalText.enginePanelLine(null, 15, 1, -1, "Pikafish")
        ok("杀15@d1 不显示步数（显示胜势分）", l1 == "黑优473分　d1Pikafish" && !l1!!.contains("步杀"))
        val l2 = EvalText.enginePanelLine(null, 16, 13, -1, "Pikafish")
        ok("杀16@d13 不显示步数", l2 == "黑优473分　d13Pikafish" && !l2!!.contains("步杀"))
        val l3 = EvalText.enginePanelLine(null, 9, 13, -1, "Pikafish")
        ok("杀9@d13 不显示步数", l3 == "黑优473分　d13Pikafish")
        val l4 = EvalText.enginePanelLine(260, 15, 1, -1, "Pikafish")
        ok("未证明 mate 且带 cp 时按 cp 显示", l4 != null && !l4.contains("步杀") && l4.startsWith("黑优"))
        val p1 = EvalText.enginePanelLine(null, 3, 5, -1, "Pikafish")
        ok("已证明杀3@d5 显示 黑优9999分·3步杀", p1 == "黑优9999分·3步杀　d5Pikafish")
        val p2 = EvalText.enginePanelLine(null, 3, 6, 1, "Pikafish")
        ok("已证明杀3@d6 红方视角显示 红优9999分·3步杀", p2 == "红优9999分·3步杀　d6Pikafish")
        val p3 = EvalText.enginePanelLine(null, 1, 1, -1, "Pikafish")
        ok("已证明 mate1@d1 显示 1步杀", p3 == "黑优9999分·1步杀　d1Pikafish")
        ok("没有分数返回 null（调用方显示无评分）", EvalText.enginePanelLine(null, null, 0, 1, "x") == null)
        ok("mate 为 0 不当杀棋", EvalText.enginePanelLine(40, 0, 18, 1, "x") == "红优20分　d18x")

        // 用 0.3.82 真机日志里的 mate 序列模拟：旧逻辑会显示 15→16→9→8→…→4→12→10→7，
        // 新规则下这些全是未证明的浅层值，一律不报步数；只有证明过的才出现，且步数只减不增。
        val logSeq = listOf(15 to 1, 16 to 13, 9 to 13, 8 to 10, 7 to 2, 6 to 9, 6 to 2, 5 to 2,
            4 to 5, 12 to 15, 10 to 6, 7 to 2)
        val shown = logSeq.filter { (m, d) -> MateSteps.proven(m, d) }
        ok("0.3.82 日志里所有跳变 mate 都未证明、不再显示步数", shown.isEmpty())
        // 证明过的杀随推进单调：d29 mate15 → d27 mate14 → … → d1 mate1
        var monotone = true
        var prev = Int.MAX_VALUE
        for (k in 0..14) {
            val m = 15 - k
            val d = 29 - 2 * k
            if (!MateSteps.proven(m, d)) monotone = false
            if (m >= prev) monotone = false
            prev = m
        }
        ok("证明过的杀随对局推进单调递减 15→1", monotone)

        println("MateStepsCheck ${n - bad}/$n")
        if (bad != 0) throw AssertionError("$bad failed")
    }
}
