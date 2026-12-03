package com.xq.assist

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.min
import kotlin.math.roundToInt
import xq.Pc
import xq.Position

private val WOOD = Color(0xFFE8C48A)
private val WOOD_DARK = Color(0xFF8B5A2B)
private val LINE = Color(0xFF5A3A1A)
private val RED_PIECE = Color(0xFFC62828)
private val BLACK_PIECE = Color(0xFF1A1A1A)
private val CREAM = Color(0xFFFFF4DC)
private val HINT = Color(0xFF1E88E5)
private val SEL = Color(0xFF43A047)

class Geom(val w: Float, val h: Float) {
    val cell: Float = min(w / 9f, h / 10f)
    val ox: Float = (w - cell * 8f) / 2f
    val oy: Float = (h - cell * 9f) / 2f

    fun x(c: Int) = ox + c * cell
    fun y(r: Int) = oy + r * cell

    fun sqAt(px: Float, py: Float): Int {
        val c = ((px - ox) / cell).roundToInt()
        val r = ((py - oy) / cell).roundToInt()
        if (c < 0 || c > 8 || r < 0 || r > 9) return -1
        val dx = px - x(c)
        val dy = py - y(r)
        if (dx * dx + dy * dy > cell * cell * 0.45f) return -1
        return r * 9 + c
    }
}

@Composable
fun BoardCanvas(
    pos: Position,
    selected: Int,
    targets: Set<Int>,
    lastMove: Int,
    hintMove: Int?,
    onTap: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier.pointerInput(pos.hash, selected, hintMove) {
            detectTapGestures { off: Offset ->
                val g = Geom(size.width.toFloat(), size.height.toFloat())
                val s = g.sqAt(off.x, off.y)
                if (s >= 0) onTap(s)
            }
        }
    ) {
        val g = Geom(size.width, size.height)
        drawRect(WOOD, size = size)
        // 线条
        val stroke = Stroke(width = maxOf(1.5f, g.cell * 0.022f))
        for (r in 0..9) {
            drawLine(LINE, Offset(g.x(0), g.y(r)), Offset(g.x(8), g.y(r)), strokeWidth = stroke.width)
        }
        for (c in 0..8) {
            if (c == 0 || c == 8) {
                drawLine(LINE, Offset(g.x(c), g.y(0)), Offset(g.x(c), g.y(9)), strokeWidth = stroke.width)
            } else {
                drawLine(LINE, Offset(g.x(c), g.y(0)), Offset(g.x(c), g.y(4)), strokeWidth = stroke.width)
                drawLine(LINE, Offset(g.x(c), g.y(5)), Offset(g.x(c), g.y(9)), strokeWidth = stroke.width)
            }
        }
        // 九宫斜线
        drawLine(LINE, Offset(g.x(3), g.y(0)), Offset(g.x(5), g.y(2)), strokeWidth = stroke.width)
        drawLine(LINE, Offset(g.x(5), g.y(0)), Offset(g.x(3), g.y(2)), strokeWidth = stroke.width)
        drawLine(LINE, Offset(g.x(3), g.y(7)), Offset(g.x(5), g.y(9)), strokeWidth = stroke.width)
        drawLine(LINE, Offset(g.x(5), g.y(7)), Offset(g.x(3), g.y(9)), strokeWidth = stroke.width)
        // 外框
        drawRect(
            WOOD_DARK,
            topLeft = Offset(g.x(0) - g.cell * 0.1f, g.y(0) - g.cell * 0.1f),
            size = Size(g.cell * 8.2f, g.cell * 9.2f),
            style = Stroke(width = maxOf(2f, g.cell * 0.03f))
        )

        // 楚河汉界
        val riverPaint = android.graphics.Paint().apply {
            color = LINE.toArgb()
            textSize = g.cell * 0.42f
            isAntiAlias = true
            textAlign = android.graphics.Paint.Align.CENTER
            alpha = 150
        }
        drawContext.canvas.nativeCanvas.drawText("楚 河", g.x(2), g.y(4) + g.cell * 0.62f, riverPaint)
        drawContext.canvas.nativeCanvas.drawText("汉 界", g.x(6), g.y(4) + g.cell * 0.62f, riverPaint)

        // 上一步
        if (lastMove != 0) {
            markSquare(this, g, lastMove shr 8, Color(0x3322AA55))
            markSquare(this, g, lastMove and 255, Color(0x3322AA55))
        }

        // 棋子
        val textPaint = android.graphics.Paint().apply {
            isAntiAlias = true
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.create("serif", android.graphics.Typeface.BOLD)
        }
        for (sq in 0..89) {
            val p = pos.b[sq]
            if (p == 0) continue
            val cx = g.x(sq % 9)
            val cy = g.y(sq / 9)
            val r = g.cell * 0.42f
            drawCircle(CREAM, radius = r, center = Offset(cx, cy))
            val col = if (Pc.side(p) == Pc.RED) RED_PIECE else BLACK_PIECE
            drawCircle(col, radius = r, center = Offset(cx, cy), style = Stroke(width = g.cell * 0.035f))
            textPaint.color = col.toArgb()
            textPaint.textSize = g.cell * 0.52f
            val fm = textPaint.fontMetrics
            val ty = cy - (fm.ascent + fm.descent) / 2f
            drawContext.canvas.nativeCanvas.drawText(Pc.name(p), cx, ty, textPaint)
        }

        // 选中 / 可走点
        if (selected >= 0) {
            drawCircle(
                SEL, radius = g.cell * 0.46f,
                center = Offset(g.x(selected % 9), g.y(selected / 9)),
                style = Stroke(width = g.cell * 0.06f)
            )
        }
        for (t in targets) {
            val occupied = pos.b[t] != 0
            if (occupied) {
                drawCircle(
                    Color(0x88E53935), radius = g.cell * 0.46f,
                    center = Offset(g.x(t % 9), g.y(t / 9)),
                    style = Stroke(width = g.cell * 0.06f)
                )
            } else {
                drawCircle(
                    Color(0xAA43A047), radius = g.cell * 0.11f,
                    center = Offset(g.x(t % 9), g.y(t / 9))
                )
            }
        }

        // 建议着法箭头
        if (hintMove != null && hintMove != 0) {
            arrow(this, g, hintMove shr 8, hintMove and 255, HINT)
        }
    }
}

private fun markSquare(d: DrawScope, g: Geom, sq: Int, color: Color) {
    val r = g.cell * 0.44f
    d.drawRect(
        color,
        topLeft = Offset(g.x(sq % 9) - r, g.y(sq / 9) - r),
        size = Size(r * 2, r * 2)
    )
}

private fun arrow(d: DrawScope, g: Geom, from: Int, to: Int, color: Color) {
    val x1 = g.x(from % 9); val y1 = g.y(from / 9)
    val x2 = g.x(to % 9); val y2 = g.y(to / 9)
    val dx = x2 - x1
    val dy = y2 - y1
    val len = kotlin.math.sqrt(dx * dx + dy * dy)
    if (len < 1f) return
    val ux = dx / len; val uy = dy / len
    val sx = x1 + ux * g.cell * 0.45f
    val sy = y1 + uy * g.cell * 0.45f
    val ex = x2 - ux * g.cell * 0.5f
    val ey = y2 - uy * g.cell * 0.5f
    d.drawLine(color, Offset(sx, sy), Offset(ex, ey), strokeWidth = g.cell * 0.09f)
    val head = g.cell * 0.24f
    val path = Path().apply {
        moveTo(ex, ey)
        lineTo(ex - ux * head - uy * head * 0.55f, ey - uy * head + ux * head * 0.55f)
        lineTo(ex - ux * head + uy * head * 0.55f, ey - uy * head - ux * head * 0.55f)
        close()
    }
    d.drawPath(path, color)
}
