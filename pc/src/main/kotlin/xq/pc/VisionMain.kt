package xq.pc

import xq.vision.BoardVision
import java.io.File
import javax.imageio.ImageIO

fun main(args: Array<String>) {
    if (args.size < 2) {
        println("用法: VisionMain <截图> <模板.bin>")
        return
    }
    val bi = ImageIO.read(File(args[0])) ?: run { println("读不了图片"); return }
    val w = bi.width
    val h = bi.height
    val argb = IntArray(w * h)
    bi.getRGB(0, 0, w, h, argb, 0, w)

    // dump：只定位不认子，把每颗子的圆心打出来给 MakeTpl 裁模板。
    // 模板位置必须和识别时的定位结果一致 —— 让 MakeTpl 自己再猜一遍位置，两套皮肤都会跑偏。
    if (args.size > 2 && args[2] == "dump") {
        val cs = BoardVision.locateCells(argb, w, h)
        if (cs == null) { println("网格检测失败"); return }
        for (c in cs.sortedWith(compareBy({ it.rank }, { it.file }))) {
            println("  ${c.file} ${c.rank} ${c.cx} ${c.cy} ${"%.2f".format(c.bright)} ${"%.2f".format(c.ring)}")
        }
        val gr = BoardVision.lastLocatedGrid
        println("# ${cs.size} ${gr?.dx ?: 0.0} ${gr?.dy ?: 0.0}")
        return
    }

    val tpl = BoardVision.loadTemplates(File(args[1]))
    if (args.size > 4 && args[2] == "cell") {
        val cx = args[3].toInt(); val cy = args[4].toInt()
        val rr = if (args.size > 5) args[5].toDouble() else 52.0
        for ((pc, sc) in BoardVision.scoresAt(argb, w, h, tpl, cx, cy, rr)) {
            println("  ${pc}  ${"%.3f".format(sc)}")
        }
        return
    }
    val t0 = System.currentTimeMillis()
    val res = BoardVision.read(argb, w, h, tpl)
    val ms = System.currentTimeMillis() - t0

    if (res == null) {
        println("网格检测失败")
        return
    }
    println("图片 ${w}x$h  模板 ${tpl.size} 个  用时 ${ms}ms")
    println("网格 x0=${res.grid.xs[0]} dx=${"%.1f".format(res.grid.dx)}  y0=${res.grid.ys[0]} dy=${"%.1f".format(res.grid.dy)}")
    println("子数=${res.cells.size} 未识别=${res.unknown} 低置信=${res.lowConfidence}")
    if (args.size > 2 && args[2] == "debug") {
        for (c in res.cells.sortedBy { it.score }.take(8)) {
            println("  cell file=${c.file} rank=${c.rank} piece=${c.piece} score=${"%.3f".format(c.score)} bright=${"%.2f".format(c.bright)}")
        }
    }
    println("FEN: ${res.fen} w")
    println("光晕最大=" + "%.3f".format(BoardVision.lastGlow) + " 起点标记=" + "%.3f".format(BoardVision.lastOrigin) + " 上一步=" + (if (res.lastMover == 0.toChar()) "无" else res.lastMover.toString()))
    if (args.size > 2 && args[2] == "glow") {
        val rr0 = 0.40 * minOf(res.grid.dx, res.grid.dy)
        for (c in res.cells.sortedByDescending { BoardVision.glowAt(argb, w, h, res.grid.xOf(it.file), res.grid.yOf(it.rank), rr0) }.take(6)) {
            println("  glow (" + c.file + "," + c.rank + ") " + c.piece + " = " + "%.3f".format(BoardVision.glowAt(argb, w, h, res.grid.xOf(c.file), res.grid.yOf(c.rank), rr0)))
        }
    }
    for (c in res.cells.sortedWith(compareBy({ it.rank }, { it.file }))) {
        println("  (${c.file},${c.rank}) ${c.piece}  cx=${c.cx} cy=${c.cy}  score=${"%.3f".format(c.score)}  bright=${"%.2f".format(c.bright)}")
    }
}
