package xq

/** 离线断言：每手安全审查的五类判定（不依赖 GUI/真机）。 */
fun main() {
    var pass = 0
    var fail = 0
    fun check(name: String, cond: Boolean, detail: String) {
        if (cond) pass++ else fail++
        println((if (cond) "PASS " else "FAIL ") + name + " :: " + detail)
    }
    fun mv(fen: String, u: String) = Notation.parseUcci(Position(fen), u)
    fun evidence(
        move: String = "g2h2",
        cp: Int? = 465,
        mate: Int? = null,
        depth: Int = 23,
        settled: Boolean = true
    ) = UciEngine.Info(move, cp, mate, depth, listOf(move), 1000L, settled, if (settled) "stable@d$depth" else "watchdog@d$depth")

    // 1) 普通合法着法、开局不该误报
    val start = START_FEN
    val normal = MoveSafety.review(start, mv(start, "b0c2"), Pc.RED)
    check("正常开局着法通过", normal.ok && normal.code == "PASS", "${normal.code} ${normal.reason} ${normal.detail}")

    // 2) 不在合法列表（车隔着自己的兵跳过去）
    val bad = MoveSafety.review(start, mv(start, "i0i3"), Pc.RED)
    check("非法着法拦下", !bad.ok && bad.code == "ILLEGAL", "${bad.code} ${bad.reason}")

    // 3) 不将军的送车：红车走到黑卒正前方，被白吃且吃不回
    val hangFen = "4k4/9/9/9/9/8p/9/9/9/3K4R w - - 0 1"
    val hang = MoveSafety.review(hangFen, mv(hangFen, "i0i3"), Pc.RED)
    check("送车被识别 HANGING", !hang.ok && hang.code == "HANGING", "${hang.code} ${hang.reason} ${hang.detail}")

    // 4) 同一局面车走到安全格（车后面一格）应通过
    val safe = MoveSafety.review(hangFen, mv(hangFen, "i0i1"), Pc.RED)
    check("安全着法通过", safe.ok && safe.code == "PASS", "${safe.code} ${safe.reason} ${safe.detail}")

    // 5) 漏杀：红方本来一步杀（车沉底 + 兵控将门），却走帅
    //    黑将 9 路（row0 col4）；红车 row1 col0 可到 row0 col0 横将；红兵 row2 col4 控 row1 col4；红帅在 d0。
    val mateFen = "4k4/R8/4P4/9/9/9/9/9/9/3K5 w - - 0 1"
    // 先确认将死招本身被放行
    val goodMate = MoveSafety.review(mateFen, mv(mateFen, "a8a9"), Pc.RED)
    check("一步绝杀本身通过", goodMate.ok && goodMate.code == "PASS", "${goodMate.code} ${goodMate.reason} ${goodMate.detail}")
    val missed = MoveSafety.review(mateFen, mv(mateFen, "d0d1"), Pc.RED)
    check("有杀不杀识别 MISSED_MATE", !missed.ok && missed.code == "MISSED_MATE" && missed.suggestion != 0,
        "${missed.code} ${missed.reason} ${missed.detail} suggestion=${Notation.ucci(missed.suggestion)}")
    if (missed.suggestion != 0) {
        val fix = MoveSafety.review(mateFen, missed.suggestion, Pc.RED)
        check("建议的一步确实绝杀", fix.ok && fix.code == "PASS", "${fix.code} ${fix.reason} ${Notation.ucci(missed.suggestion)}")
    }

    // 6) 对方一步杀没防：红方随手拱兵，黑车沉底一步将死红帅，黑卒控住唯一的退路
    //    黑将 row0 col3；红帅 row9 col4；黑车 row8 col0 可走 row9 col0 横将；黑卒 row7 col4 控 row8 col4；红兵 row6 col0 可拱。
    val allowFen = "3k5/9/9/9/9/9/P8/4p4/r8/4K4 w - - 0 1"
    val allow = MoveSafety.review(allowFen, mv(allowFen, "a3a4"), Pc.RED)
    check("漏防一步杀识别 ALLOW_MATE_IN_ONE", !allow.ok && allow.code == "ALLOW_MATE_IN_ONE",
        "${allow.code} ${allow.reason} ${allow.detail}")
    check("漏防时给出合法避杀应急着法", allow.suggestion != 0 && run {
        val esc = MoveSafety.review(allowFen, allow.suggestion, Pc.RED)
        esc.code != "ALLOW_MATE_IN_ONE" && esc.code != "ILLEGAL" && esc.code != "SELF_CHECK"
    }, "应急=${Notation.ucci(allow.suggestion)} :: " +
        MoveSafety.review(allowFen, allow.suggestion, Pc.RED).let { "${it.code} ${it.detail}" })

    // 7) 等价交换不能被误报成送车：红车吃黑卒（100），黑车吃回红车（900），红兵再吃回黑车（900）。
    //    净得 = 100 + 900 - 900 = +100。旧算法按「吃回子兵的价值 100」算，会误报净亏 700。
    val tradeFen = "4k4/9/9/9/R3p3r/4P4/9/9/9/4K4 w - - 0 1"
    val trade = MoveSafety.review(tradeFen, mv(tradeFen, "a5e5"), Pc.RED)
    check("低值兵吃回高价车不算送车", trade.ok && trade.code == "PASS", "${trade.code} ${trade.reason} ${trade.detail}")

    // 8) 拆保护/让线路：红兵横走一步让开 a 列，黑车立刻能白吃背后的红车（旧算法只看刚走的兵）。
    val exposedFen = "r3k4/9/9/9/P3P4/9/9/R8/9/4K4 w - - 0 1"
    val exposed = MoveSafety.review(exposedFen, mv(exposedFen, "a5b5"), Pc.RED)
    check("让开线路暴露另一枚大子识别 HANGING", !exposed.ok && exposed.code == "HANGING" &&
        exposed.detail.contains("车"), "${exposed.code} ${exposed.reason} ${exposed.detail}")
    // 同一局面红兵直走仍挡在 a 列，不暴露红车，也不送兵
    val covered = MoveSafety.review(exposedFen, mv(exposedFen, "a5a6"), Pc.RED)
    check("背后大子未被暴露时不误报", covered.ok && covered.code == "PASS", "${covered.code} ${covered.reason} ${covered.detail}")

    // 9) 质量回归（真机 2026-12-24 棋局）：已收敛、足够深且明显占优的专业引擎弃子可以保留；
    //    2026-12-25 真机看门狗 d17 +61 的未收敛弃炮、以及二次改选后的另一招不能冒用引擎证据。
    val strong = evidence()
    for (src in listOf("Pikafish", "预判命中", "局面缓存")) {
        check("已收敛深搜的强弃子放行 $src", MoveSafety.trustsEngineSacrifice(src, "HANGING", strong), src)
    }
    for (src in listOf("Pikafish+避长将", "Pikafish·连续将军复审", "Pikafish+避长捉", "开局库·中炮", "自研 d8", "")) {
        check("二次改选/非原始专业首选不放行 $src", !MoveSafety.trustsEngineSacrifice(src, "HANGING", strong), src)
    }
    for (code in listOf("ILLEGAL", "SELF_CHECK", "MISSED_MATE", "ALLOW_MATE_IN_ONE", "PASS")) {
        check("硬规则 $code 不放行", !MoveSafety.trustsEngineSacrifice("Pikafish", code, strong), code)
    }
    check("看门狗未收敛的弃子不放行", !MoveSafety.trustsEngineSacrifice("Pikafish", "HANGING",
        evidence(cp = 811, depth = 17, settled = false)), "watchdog d17")
    check("收敛深度不足20不放行", !MoveSafety.trustsEngineSacrifice("Pikafish", "HANGING",
        evidence(cp = 811, depth = 19)), "d19")
    check("评分低于400不放行", !MoveSafety.trustsEngineSacrifice("Pikafish", "HANGING",
        evidence(cp = 399, depth = 23)), "cp399")
    check("评分恰400且d20收敛放行", MoveSafety.trustsEngineSacrifice("Pikafish", "HANGING",
        evidence(cp = 400, depth = 20)), "cp400 d20")
    check("已收敛负杀不放行弃子", !MoveSafety.trustsEngineSacrifice("Pikafish", "HANGING",
        evidence(cp = null, mate = -3, depth = 23)), "mate-3")
    check("已证明正杀（d5 >= 2*3-1）放行", MoveSafety.trustsEngineSacrifice("Pikafish", "HANGING",
        evidence(cp = null, mate = 3, depth = 5)), "mate+3 d5")
    check("浅层未证明正杀（d3 < 2*3-1）不拿来背书弃子", !MoveSafety.trustsEngineSacrifice("Pikafish", "HANGING",
        evidence(cp = null, mate = 3, depth = 3)), "mate+3 d3 未证明")
    check("浅层未证明正杀但有 d20 收敛大优评分时按评分放行", MoveSafety.trustsEngineSacrifice("Pikafish", "HANGING",
        evidence(cp = 450, mate = 15, depth = 20)), "mate+15 d20 cp450")
    check("浅层未证明正杀且评分不足不放行", !MoveSafety.trustsEngineSacrifice("Pikafish", "HANGING",
        evidence(cp = 100, mate = 15, depth = 20)), "mate+15 d20 cp100")
    check("负杀绝不拿子力去赌（即使大优评分也不背书弃子）", !MoveSafety.trustsEngineSacrifice("Pikafish", "HANGING",
        evidence(cp = 900, mate = -3, depth = 20)), "mate-3 d20 cp900")
    check("没有引擎证据不放行", !MoveSafety.trustsEngineSacrifice("Pikafish", "HANGING", null), "null")
    // 真机原盘：Pikafish 选择弃车，静态账面报 HANGING；但深搜确认仍是黑方大优。
    // 离线裁判同权重 d23：评 +465，首选 g2h2。此时绝不能由子力账改走 g2e2。
    val realSacFen = "2bak4/4a4/4c4/p4P2p/2p6/P8/5N1cP/4B1rCB/4A4/3AKR3 b - - 0 1"
    val realSacMv = mv(realSacFen, "g2h2")
    val realSac = MoveSafety.review(realSacFen, realSacMv, Pc.BLACK)
    check("真机弃车盘面确实是 HANGING", !realSac.ok && realSac.code == "HANGING",
        "${realSac.code} ${realSac.reason} ${realSac.detail}")
    check("真机弃车保留专业引擎首选（d23 +465 已收敛）", MoveSafety.trustsEngineSacrifice("Pikafish", realSac.code,
        evidence("g2h2", 465, null, 23, true)), realSac.code)

    // 10) 将军不是「送子免检」：红车 e1e8 将军，但黑将可以立即吃回且红车无保护。
    //     旧实现 givesCheck=true 就跳过整段送子检查并 PASS，连深搜证据都不要求。
    //     现在必须返回 HANGING，再由 trustsEngineSacrifice 决定是否凭可信证据放行。
    val checkSacFen = "4k4/9/9/9/9/9/9/9/4R4/3K5 w - - 0 1"
    val checkSacMv = mv(checkSacFen, "e1e8")
    val checkSac = MoveSafety.review(checkSacFen, checkSacMv, Pc.RED)
    check("将军但立刻丢车也识别为 HANGING", !checkSac.ok && checkSac.code == "HANGING" &&
        checkSac.reason.contains("净亏 900") && checkSac.detail.contains("即使本手将军"),
        "${checkSac.code} ${checkSac.reason} ${checkSac.detail}")
    check("将军弃车无充分证据不放行", !MoveSafety.trustsEngineSacrifice("Pikafish", checkSac.code,
        evidence("e1e8", 61, null, 17, false)), checkSac.code)
    check("将军弃车有收敛深搜强优证据才放行", MoveSafety.trustsEngineSacrifice("Pikafish", checkSac.code,
        evidence("e1e8", 483, null, 21, true)), checkSac.code)

    println("SUMMARY pass=$pass fail=$fail")
    if (fail > 0) kotlin.system.exitProcess(1)
}
