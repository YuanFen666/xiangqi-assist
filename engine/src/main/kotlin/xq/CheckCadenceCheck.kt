package xq

/** 离线校验命中复审判据；用法 JVM 启动 xq.CheckCadenceCheckKt。 */
object CheckCadenceCheck {
    @JvmStatic
    fun main(args: Array<String>) {
        var n = 0
        var bad = 0
        fun ok(name: String, v: Boolean) {
            n++
            if (!v) { bad++; println("FAIL $name") } else println("PASS $name")
        }
        ok("未连续将军不复审", !CheckCadence.needsAlternative(1, true, false))
        ok("连续两将后第三将复审", CheckCadence.needsAlternative(2, true, false))
        ok("绝杀不必复审", !CheckCadence.needsAlternative(3, true, true))
        ok("非将军不触发", !CheckCadence.needsAlternative(3, false, false))
        ok("接近首选可换", CheckCadence.allowsAlternative(120, null, 80, null))
        ok("明显更差保留首选", !CheckCadence.allowsAlternative(120, null, 79, null))
        ok("备选成杀优先", CheckCadence.allowsAlternative(900, null, null, 3))
        ok("首选必胜杀不换", !CheckCadence.allowsAlternative(0, 2, 9999, null))
        ok("首选被杀允许保命", CheckCadence.allowsAlternative(0, -2, -350, null))
        ok("无评分不盲换", !CheckCadence.allowsAlternative(null, null, 30, null))
        println("CheckCadenceCheck ${n - bad}/$n")
        if (bad != 0) throw AssertionError("$bad failed")
    }
}
