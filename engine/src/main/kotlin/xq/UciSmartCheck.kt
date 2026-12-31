package xq

import java.io.File

/**
 * 用假 UCI 引擎验证 searchSmart 的跨层协议；不是只测 Judge 状态机。
 * 用法：JVM 启动 xq.UciSmartCheckKt <UciFakeEngine.exe>。
 */
object UciSmartCheck {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.isEmpty()) throw IllegalArgumentException("需要假引擎可执行文件路径")
        val exe = File(args[0])
        val e = UciEngine(exe)
        var n = 0
        var bad = 0
        fun ok(name: String, v: Boolean) {
            n++
            if (v) println("PASS $name") else { bad++; println("FAIL $name") }
        }
        if (!e.start(threads = 1, hashMb = 16, readyTimeoutMs = 5000)) throw AssertionError("假引擎没起来")
        try {
            // 预置成 MultiPV=2；searchSmart 必须恢复 MultiPV=1，过滤第二名，
            // 并且只返回引擎最后的 bestmove。
            val preset = e.search("PRESET", depth = 1, movetimeMs = 1000, multiPv = 2)
            ok("预置 MultiPV2 成功", preset.size == 2)
            val normal = e.searchSmart("NORMAL", maxDepth = 32, watchdogMs = 3000)
            ok("正式搜索不受 MultiPV2 残留污染（返回第一名）", normal?.bestMove == "a0a1")
            ok("正常稳定收敛", normal?.settled == true && normal?.depth == 22 && normal?.stopReason == "stable@d22")
            ok("返回值与 Judge 首选一致", normal?.pv?.firstOrNull() == "a0a1" && normal.scoreCp == 20)

            // stop 后半层改了首选：必须尊重 UciEngine 输出的 bestmove，并撤销 settled。
            val sw = e.searchSmart("SWITCH", maxDepth = 32, watchdogMs = 3000)
            ok("收敛后 bestmove 改变时以最终 bestmove 为准", sw?.bestMove == "b0b1" && sw?.pv?.firstOrNull() == "b0b1")
            ok("bestmove 改变不得继承 settled=true", sw?.settled == false && sw?.stopReason?.startsWith("bestmoveChanged") == true)
            ok("bestmove 改变且无匹配评分时不冒用旧评分", sw?.scoreCp == null && sw?.mateIn == null)

            // 到截止时间时引擎不再吐 info：也必须按时 stop 并收尾。
            val t0 = System.currentTimeMillis()
            val silent = e.searchSmart("SILENT", maxDepth = 32, watchdogMs = 450)
            val took = System.currentTimeMillis() - t0
            println("SILENT elapsed=${took}ms info=${silent?.bestMove} ${silent?.stopReason}")
            ok("看门狗在安静引擎上按时触发", took in 350..2500)
            ok("看门狗结果未收敛且不丢最终 bestmove", silent?.bestMove == "a0a1" && silent?.settled == false && silent?.stopReason?.startsWith("watchdog@") == true)

            // 正杀：d3/d4 的 mate3 未证明（需 2*3-1=5 层）不能停；d5 首次证明、d6 连续第 2 层确认才停。
            val tMate = System.currentTimeMillis()
            val mate = e.searchSmart("MATE", maxDepth = 32, watchdogMs = 3000)
            ok("未证明的 mate3@d3/d4 不停，d6 确认后收敛 mate3@d6",
                mate?.settled == true && mate?.stopReason == "mate3@d6" && mate?.depth == 6 && mate?.mateIn == 3 &&
                    System.currentTimeMillis() - tMate < 1500)
            ok("杀棋返回引擎实际 bestmove", mate?.bestMove == "d0d1")

            // 0.3.82 真机根因：d1 就报 mate15（8ms 那种浅层估计）绝不能当收敛，只能等看门狗收尾且不标 settled。
            val tShallow = System.currentTimeMillis()
            val shallow = e.searchSmart("SHALLOWMATE", maxDepth = 32, watchdogMs = 450)
            val shallowMs = System.currentTimeMillis() - tShallow
            println("SHALLOWMATE elapsed=${shallowMs}ms info=${shallow?.bestMove} ${shallow?.stopReason} mate=${shallow?.mateIn} d=${shallow?.depth}")
            ok("浅层 mate15@d1 不当证明、不收敛", shallow?.settled == false && shallow?.stopReason?.startsWith("watchdog@") == true)
            ok("浅层杀结果保留引擎原始 mate/depth 供上层过滤", shallow?.mateIn == 15 && shallow?.depth == 1)
            ok("浅层杀由看门狗按时收尾", shallowMs in 350..2500)
        } finally {
            e.quit()
        }
        println("UciSmartCheck ${n - bad}/$n")
        if (bad != 0) throw AssertionError("$bad failed")
    }
}
