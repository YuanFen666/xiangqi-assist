package xq

import kotlin.system.exitProcess

private fun dump(pos: Position) {
    val ch = charArrayOf(' ', 'k', 'a', 'b', 'n', 'r', 'c', 'p')
    println("    a b c d e f g h i")
    for (r in 0 until 10) {
        val sb = StringBuilder()
        for (c in 0 until 9) {
            val p = pos.b[r * 9 + c]
            sb.append(' ')
            if (p == 0) sb.append('.') else {
                var s = ch[Pc.type(p)].toString()
                if (Pc.side(p) == Pc.RED) s = s.uppercase()
                sb.append(s)
            }
        }
        println("${9 - r} $sb")
    }
    println("side=" + if (pos.side == Pc.RED) "红" else "黑")
}

private fun legalMoves(pos: Position): List<String> {
    val buf = IntArray(256)
    val n = pos.generateLegal(buf)
    return (0 until n).map { Notation.ucci(buf[it]) + "/" + Notation.move(pos, buf[it]) }
}

/**
 * 命令行跑引擎：给一个 FEN，输出建议着法和理由。
 * 用法：java -cp engine.jar:kotlin-stdlib.jar xq.CliKt "<FEN>" --ms=2000 [--dump] [--replies=h2e2]
 */
fun main(args: Array<String>) {
    var fen = START_FEN
    var ms = 2000L
    var depth = 64
    var doDump = false
    var repliesOf: String? = null
    var rootsDepth = 0
    var pikPath: String? = null
    var dbg = false
    var diag = false
    var att = false
    var intent = false
    var mateOf: String? = null
    for (a in args) {
        when {
            a.startsWith("--ms=") -> ms = a.substring(5).toLong()
            a.startsWith("--depth=") -> depth = a.substring(8).toInt()
            a == "--dump" -> doDump = true
            a == "--debug" -> dbg = true
            a == "--diag" -> diag = true
            a == "--att" -> att = true
            a == "--intent" -> intent = true
            a.startsWith("--pik=") -> pikPath = a.substringAfter("=")
            a.startsWith("--mate=") -> mateOf = a.substring(7)
            a.startsWith("--replies=") -> repliesOf = a.substring(10)
            a.startsWith("--roots=") -> rootsDepth = a.substring(8).toInt()
            else -> fen = a
        }
    }
    if (pikPath != null) {
        val ue = UciEngine(java.io.File(pikPath))
        if (!ue.start()) println("Pikafish 启动失败: " + pikPath)
        else {
            val info = ue.analyze(fen, 18, 2500)
            println("=== Pikafish 结果 ===")
            if (info == null) println("没有返回着法") else println(Explain.build(fen, info))
            ue.quit()
        }
        return
    }
    val pos = Position(fen)
    if (pos.b.size != 90) { println("FEN 解析失败"); exitProcess(1) }
    if (doDump) dump(pos)
    if (repliesOf != null) {
        val m = Notation.parseUcci(pos, repliesOf)
        val name = Notation.move(pos, m)
        val cap = pos.doMove(m)
        println("走后 $repliesOf ($name)")
        dump(pos)
        val legal = legalMoves(pos)
        println("对方合法应着 ${legal.size}: ${legal.joinToString(" ")}")
        pos.undoMove(m, cap)
        return
    }
    if (rootsDepth > 0) {
    if (intent) {
        val items = Threat.analyze(pos)
        println("对手意图: " + Threat.headline(items))
        for (it in items) println("  [${it.kind}] ${it.chinese} (${it.ucci}) — ${it.detail}")
        println()
    }
    if (mateOf != null) {
        val m0 = Notation.parseUcci(pos, mateOf)
        val nm0 = Notation.move(pos, m0)
        val c0 = pos.doMove(m0)
        val bl = pos.generateLegal(IntArray(192))
        println("红走 $nm0 ($mateOf)，黑方应着 $bl")
        for (isk in 0 until bl) {
            val rb = IntArray(192)
            val nb = pos.generateLegal(rb)
            val rm = rb[isk]
            val cap = pos.doMove(rm)
            val rd = IntArray(192)
            val nd = pos.generateLegal(rd)
            val mates = ArrayList<String>()
            for (j in 0 until nd) {
                val m2 = rd[j]
                val cp2 = pos.doMove(m2)
                val lb = IntArray(192)
                val has = pos.generateLegal(lb) > 0
                val chk = pos.inCheck(pos.side)
                pos.undoMove(m2, cp2)
                if (!has && chk) mates.add(Notation.move(Position(pos.toFen()), m2) + "(" + Notation.ucci(m2) + ")")
            }
            println("  黑应 ${Notation.move(Position(pos.toFen()), rm)}(${Notation.ucci(rm)}) -> 红杀招: " + if (mates.isEmpty()) "无" else mates.joinToString(" "))
            pos.undoMove(rm, cap)
        }
        pos.undoMove(m0, c0)
        return
    }
    if (att) {
        val me = pos.side
        var kSq = -1
        for (i in 0 until 90) {
            val p = pos.b[i]
            if (p != 0 && Pc.type(p) == Pc.K && Pc.side(p) == me) kSq = i
        }
        println("我方王 at $kSq 被对方攻击(整体)=${pos.attacked(kSq, 1 - me)}")
        val sb = StringBuilder()
        for (i in 0 until 90) if (pos.b[i] != 0) sb.append(i).append(':').append(Notation.sqName(i)).append('=').append(Pc.name(pos.b[i])).append(' ')
        println("棋盘: $sb")
        for (i in 0 until 90) {
            val p = pos.b[i]
            if (p == 0 || Pc.side(p) == me) continue
            val p2 = pos.clone()
            for (j in 0 until 90) p2.b[j] = 0
            p2.b[kSq] = Pc.of(me, Pc.K)
            p2.b[i] = p
            val hit = p2.attacked(kSq, 1 - me)
            if (hit) println("  单独测试: ${Pc.name(p)} at $i (${Notation.sqName(i)}) -> 攻击王 = $hit")
        }
        return
    }
    if (diag) {
        val buf = IntArray(192)
        val n = pos.generateMoves(buf)
        println("side=${pos.side} inCheck=${pos.inCheck(pos.side)} 伪合法着法=$n")
        for (i in 0 until n) {
            val m = buf[i]
            val from = m shr 8; val to = m and 255
            val cap = pos.doMove(m)
            val ok = !pos.inCheck(1 - pos.side)
            pos.undoMove(m, cap)
            println("  $from->$to ${Notation.ucci(m)} cap=$cap ok=$ok")
        }
        return
    }
    println("我方合法着法: " + legalMoves(pos).size)
        val rs = Engine(pos.clone()).also { it.debug = dbg }.rootAll(rootsDepth).sortedByDescending { it.second }
        for ((m, s) in rs) println("  ${Notation.ucci(m)}  ${Notation.move(pos, m)}  = $s")
        return
    }
    if (intent) {
        val items = Threat.analyze(pos)
        println("对手意图: " + Threat.headline(items))
        for (it in items) println("  [${it.kind}] ${it.chinese} (${it.ucci}) — ${it.detail}")
        println()
    }
    if (mateOf != null) {
        val m0 = Notation.parseUcci(pos, mateOf)
        val nm0 = Notation.move(pos, m0)
        val c0 = pos.doMove(m0)
        val bl = pos.generateLegal(IntArray(192))
        println("红走 $nm0 ($mateOf)，黑方应着 $bl")
        for (isk in 0 until bl) {
            val rb = IntArray(192)
            val nb = pos.generateLegal(rb)
            val rm = rb[isk]
            val cap = pos.doMove(rm)
            val rd = IntArray(192)
            val nd = pos.generateLegal(rd)
            val mates = ArrayList<String>()
            for (j in 0 until nd) {
                val m2 = rd[j]
                val cp2 = pos.doMove(m2)
                val lb = IntArray(192)
                val has = pos.generateLegal(lb) > 0
                val chk = pos.inCheck(pos.side)
                pos.undoMove(m2, cp2)
                if (!has && chk) mates.add(Notation.move(Position(pos.toFen()), m2) + "(" + Notation.ucci(m2) + ")")
            }
            println("  黑应 ${Notation.move(Position(pos.toFen()), rm)}(${Notation.ucci(rm)}) -> 红杀招: " + if (mates.isEmpty()) "无" else mates.joinToString(" "))
            pos.undoMove(rm, cap)
        }
        pos.undoMove(m0, c0)
        return
    }
    if (att) {
        val me = pos.side
        var kSq = -1
        for (i in 0 until 90) {
            val p = pos.b[i]
            if (p != 0 && Pc.type(p) == Pc.K && Pc.side(p) == me) kSq = i
        }
        println("我方王 at $kSq 被对方攻击(整体)=${pos.attacked(kSq, 1 - me)}")
        val sb = StringBuilder()
        for (i in 0 until 90) if (pos.b[i] != 0) sb.append(i).append(':').append(Notation.sqName(i)).append('=').append(Pc.name(pos.b[i])).append(' ')
        println("棋盘: $sb")
        for (i in 0 until 90) {
            val p = pos.b[i]
            if (p == 0 || Pc.side(p) == me) continue
            val p2 = pos.clone()
            for (j in 0 until 90) p2.b[j] = 0
            p2.b[kSq] = Pc.of(me, Pc.K)
            p2.b[i] = p
            val hit = p2.attacked(kSq, 1 - me)
            if (hit) println("  单独测试: ${Pc.name(p)} at $i (${Notation.sqName(i)}) -> 攻击王 = $hit")
        }
        return
    }
    if (diag) {
        val buf = IntArray(192)
        val n = pos.generateMoves(buf)
        println("side=${pos.side} inCheck=${pos.inCheck(pos.side)} 伪合法着法=$n")
        for (i in 0 until n) {
            val m = buf[i]
            val from = m shr 8; val to = m and 255
            val cap = pos.doMove(m)
            val ok = !pos.inCheck(1 - pos.side)
            pos.undoMove(m, cap)
            println("  $from->$to ${Notation.ucci(m)} cap=$cap ok=$ok")
        }
        return
    }
    println("我方合法着法: " + legalMoves(pos).size)
    val res = Engine(pos.clone()).think(depth, ms)
    val h = Reason.explain(pos, res)
    println("建议: ${h.chinese}   (${h.ucci})")
    println("评分: ${h.scoreText}   深度 ${h.depth}   节点 ${h.nodes}   用时 ${h.timeMs}ms")
    for (r in h.reasons) println("  · $r")
    println("主变: ${h.pvChinese.joinToString(" ")}")
}
