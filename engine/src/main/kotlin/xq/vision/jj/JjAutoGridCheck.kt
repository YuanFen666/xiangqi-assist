package xq.vision.jj

import java.io.File
import kotlin.math.abs
import kotlin.system.exitProcess

/**
 * 自动网格定位 JVM 校验：
 *  1) 对 tools/tmp/emu 下 7 张真机截图跑 JjAutoGrid.detect，与 gt7.json 手工网格比对（偏差 ≤4px）；
 *  2) 用自动角点走一遍完整 JjEngine：setCorners → learnBoard → process，逐格颜色对照 gt7.json 的 truth（630 格）。
 * 用法：xq.vision.jj.JjAutoGridCheckKt [emu 目录]（默认 tools/tmp/emu，工作目录 xq2）
 */
fun main(args: Array<String>) {
    val emu = File(if (args.isNotEmpty()) args[0] else "tools/tmp/emu")
    val gtFile = File(emu, "gt7.json")
    if (!gtFile.exists()) { println("缺 gt7.json: ${gtFile.absolutePath}"); exitProcess(2) }
    val text = gtFile.readText()
    val keys = Regex("\"(phone[^\"]+)\"\\s*:\\s*\\{").findAll(text).map { it.range.first }.toList()
    val ranges = keys.mapIndexed { i, st -> st to (if (i + 1 < keys.size) keys[i + 1] else text.length) }
    val re = Regex("\"(phone[^\"]+)\"\\s*:\\s*\\{(.*)", RegexOption.DOT_MATCHES_ALL)
    class Gt(val name: String, val grid: DoubleArray, val truth: String)
    val gts = ArrayList<Gt>()
    for ((st, en) in ranges) {
        val m = re.matchEntire(text.substring(st, en).removeSuffix(",").trim()) ?: continue
        val body = m.groupValues[2]
        val gm = Regex("\"grid\"\\s*:\\s*\\[\\s*([-0-9.]+)\\s*,\\s*([-0-9.]+)\\s*,\\s*([-0-9.]+)\\s*,\\s*([-0-9.]+)\\s*\\]").find(body) ?: continue
        val tm = Regex("\"truth\"\\s*:\\s*\"([^\"]*)\"").find(body) ?: continue
        gts.add(Gt(m.groupValues[1], doubleArrayOf(gm.groupValues[1].toDouble(), gm.groupValues[2].toDouble(), gm.groupValues[3].toDouble(), gm.groupValues[4].toDouble()), tm.groupValues[1]))
    }
    if (gts.isEmpty()) { println("gt7.json 里没解析出网格"); exitProcess(2) }
    var passGrid = 0
    var cellsOk = 0
    var cellsTotal = 0
    val t0 = System.currentTimeMillis()
    for (g in gts) {
        val rawFile = File(emu, "${g.name}.rgba")
        if (!rawFile.exists()) { println("== ${g.name} 缺 ${rawFile.name}"); continue }
        val raw = rawFile.readBytes()
        val w = 1145
        val h = raw.size / 4 / w
        val px = IntArray(w * h)
        var j = 0
        for (i in 0 until w * h) {
            val r = raw[j].toInt() and 0xFF
            val gg = raw[j + 1].toInt() and 0xFF
            val b = raw[j + 2].toInt() and 0xFF
            px[i] = (0xFF shl 24) or (r shl 16) or (gg shl 8) or b
            j += 4
        }
        val t1 = System.currentTimeMillis()
        val r = JjAutoGrid.detect(px, w, h)
        val ms = System.currentTimeMillis() - t1
        if (!r.ok) { println("== ${g.name} 定位 FAIL: ${r.reason} ($ms ms)"); continue }
        val gridOk = abs(r.x0 - g.grid[0]) <= 4 && abs(r.dx - g.grid[1]) <= 4 && abs(r.y0 - g.grid[2]) <= 4 && abs(r.dy - g.grid[3]) <= 4
        if (gridOk) passGrid++
        // 完整引擎链路
        var engMsg = ""
        var ok = 0
        val truthFlat = g.truth.replace(" ", "")
        try {
            val eng = JjEngine()
            eng.setCorners(r.corners())
            val lr = eng.learnBoard(px, w, h)
            val pr = eng.process(px, w, h, true, 0L)
            val lt = lr
            val bad = ArrayList<String>()
            for (i in 0 until 90) {
                val v = if (i < pr.grid.size) pr.grid[i] else 0
                val vv = if (lt.flipped) pr.grid[89 - i] else v
                val got = when (vv) { 1 -> 'R'; 2 -> 'B'; else -> '.' }
                val want = if (i < truthFlat.length) truthFlat[i] else '?'
                if (got == want) ok++ else bad.add("r${i / 9}c${i % 9}:$got≠$want")
            }
            engMsg = "learned=${lr.learned} ok=${lr.ok} diff=${lr.verifyDiff} flipped=${lr.flipped} recognized=${pr.recognized} " +
                "格 $ok/90" + (if (bad.isNotEmpty()) " 错: " + bad.take(12).joinToString(" ") else "")
        } catch (t: Throwable) {
            engMsg = "异常 ${t.message}"
        }
        cellsOk += ok
        cellsTotal += 90
        println(String.format(
            "== %s 定位%s x0=%.2f dx=%.2f y0=%.2f dy=%.2f (col %d row %d, %dms) | %s",
            g.name, if (gridOk) "OK" else "BAD", r.x0, r.dx, r.y0, r.dy, r.colHits, r.rowHits, ms, engMsg
        ))
    }
    println("合计自动定位: $passGrid/${gts.size}  自动角点端到端颜色: $cellsOk/$cellsTotal  总耗时 ${System.currentTimeMillis() - t0}ms")
    if (passGrid != gts.size || cellsOk != cellsTotal) exitProcess(1)
}

