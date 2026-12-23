package xq.vision.jj

import xq.vision.BoardGrid
import kotlin.system.exitProcess

/**
 * 纯 JVM 回归：语义快路必须
 *  ① 对同一盘面 + 光晕/星点/整体明暗变化放行；
 *  ② 对真走子、吃子、占位不变但字形改变、占位被强光伪装成有子，一律拒绝。
 * 合成的每格：空位是偏绿暗底，棋子是金色圆盘 + 深色「字」；光晕只改棋子边缘/少量像素。
 */
fun main() {
    val w = 800; val h = 1200
    val xs = IntArray(9) { 60 + it * 80 }
    val ys = IntArray(10) { 100 + it * 100 }
    val grid = BoardGrid(xs, ys)
    val pieces = IntArray(90)
    fun put(r: Int, c: Int, code: Int) { pieces[r * 9 + c] = code }
    // 初始：车马炮兵各一，另有一个纯占位（字形一样，用来验证占位/字形分开检查）。
    put(9, 0, 1); put(9, 8, 2); put(7, 1, 3); put(6, 4, 4); put(3, 7, 5)

    fun rgb(r: Int, g: Int, b: Int) = (0xff shl 24) or (r shl 16) or (g shl 8) or b
    fun frame(cells: IntArray, halo: Boolean = false, shift: Int = 0, noise: Boolean = false, ghost: Int = -1): IntArray {
        val px = IntArray(w * h) { rgb(38 + shift, 54 + shift, 48 + shift) }
        for (r in 0..9) for (c in 0..8) {
            val code = cells[r * 9 + c]
            val cx = xs[c]; val cy = ys[r]
            if (code == 0 && r * 9 + c != ghost) continue
            val rad = 30
            for (dy in -rad..rad) for (dx in -rad..rad) {
                if (dx * dx + dy * dy > rad * rad) continue
                val x = cx + dx; val y = cy + dy
                // 金色棋子；ghost 是敌方强光染出的「假占位」，更偏橙黄且没有字。
                px[y * w + x] = if (code == 0) rgb(200 + shift, 120 + shift, 30 + shift) else rgb(188 + shift, 143 + shift, 79 + shift)
            }
            if (code == 0) continue
            // 每类棋子用不同的深色字形；字形区域约 16×16，明显大于动画容差。
            for (gy in -10..10) for (gx in -10..10) {
                val stroke = when (code) {
                    1 -> gy == -6 || gy == 0 || gy == 6 || (gx == -6 && gy < 0) || gx == 5 && gy > 0
                    2 -> gx == gy || gx == -gy || gx == 0 || gy == 0
                    3 -> gy == -8 + gx / 2 || gy == 8 - gx / 2 || gx == 0
                    4 -> gy == -6 || gy == 6 || gx == gy || gx == -gy
                    else -> gx == -5 || gx == 5 || gy == -5 || gy == 5 || gy == 0 && gx in -2..2
                }
                if (stroke) px[(cy + gy) * w + cx + gx] = rgb(48 + shift, 27 + shift, 18 + shift)
            }
            if (halo) {
                // 呼吸光环/粒子只在外缘；每次位置/亮度不同，但不动中心棋子与文字。
                for (a in 0 until 36) {
                    val ang = a * Math.PI / 18
                    val rr = if (a % 2 == 0) 30.2 else 29.4
                    val x = (cx + kotlin.math.cos(ang) * rr).toInt(); val y = (cy + kotlin.math.sin(ang) * rr).toInt()
                    if (x in 0 until w && y in 0 until h) px[y * w + x] = rgb(246, 242, 210)
                }
            }
            if (noise) for (k in 0 until 24) {
                val x = cx + (k * 17 % 19) - 9; val y = cy + (k * 29 % 19) - 9
                px[y * w + x] = rgb(230, 200, 120)
            }
        }
        return px
    }

    val base = frame(pieces)
    var pass = 0; var total = 0
    fun check(name: String, ok: Boolean) { total++; if (ok) pass++ else println("FAIL $name") }
    fun same(a: IntArray, b: IntArray) = BoardRecheck.inspect(a, w, h, b, w, h, grid)
    fun moved(from: Int, to: Int): IntArray { val q = pieces.copyOf(); q[to] = q[from]; q[from] = 0; return q }

    check("相同帧放行", same(base, base.copyOf()).unchanged)
    check("棋子外圈呼吸光晕放行", same(base, frame(pieces, halo = true)).unchanged)
    check("另一相位光晕/星点放行", same(frame(pieces, halo = true), frame(pieces, noise = true)).unchanged)
    check("整体明暗+18 仍放行", same(base, frame(pieces, shift = 18, halo = true)).unchanged)
    val clock = base.copyOf(); clock[5 * w + 5] = rgb(240, 240, 240)
    check("棋盘外时钟变化仍放行", same(base, clock).unchanged)
    val footer = base.copyOf(); footer[(h - 1) * w + w - 1] = 0
    check("棋盘外页脚变化仍放行", same(base, footer).unchanged)

    check("真走子：车九进一（源空/目标有子）必须拒绝", !same(base, frame(moved(81, 54))).unchanged)
    check("真走子：炮三平七必须拒绝", !same(base, frame(moved(34, 27))).unchanged)
    val captured = moved(81, 64) // 吃子：目标仍占位、字形变了，源变空
    check("吃子：占位/字形改变必须拒绝", !same(base, frame(captured)).unchanged)
    val swapGlyph = pieces.copyOf(); swapGlyph[81] = 2 // 占位完全一样，只把车字换成马字
    check("占位不变但字形改变必须拒绝", !same(base, frame(swapGlyph)).unchanged)
    check("空位出现强光假占位必须拒绝", !same(base, frame(pieces, ghost = 50)).unchanged)
    check("有子位置消失必须拒绝", !same(base, frame(moved(81, 54).also { it[54] = 0 })).unchanged)

    check("尺寸不同不可比", !same(base, IntArray(w * h * 2)).unchanged)
    check("像素缓冲不足不可比", !BoardRecheck.inspect(base, w, h, IntArray(10), w, h, grid).unchanged)
    check("坏网格不可比", !BoardRecheck.inspect(base, w, h, base, w, h, BoardGrid(IntArray(9) { 10 }, ys)).unchanged)
    println("BoardRecheckCheck $pass/$total")
    if (pass != total) exitProcess(1)
}
