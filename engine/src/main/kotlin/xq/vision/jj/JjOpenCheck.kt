package xq.vision.jj

import java.io.File
import kotlin.system.exitProcess

/**
 * 单张真机截图离线检查（自动定位网格 → 学开局 → 打印逐格识别与开局表差异）。
 * 用法：xq.vision.jj.JjOpenCheckKt <rgba 文件> <宽>
 */
private fun loadRgba(f: File, w: Int): IntArray {
    val raw = f.readBytes()
    val n = raw.size / 4
    val px = IntArray(n)
    var j = 0
    for (i in 0 until n) {
        val r = raw[j].toInt() and 0xFF
        val g = raw[j + 1].toInt() and 0xFF
        val b = raw[j + 2].toInt() and 0xFF
        px[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        j += 4
    }
    return px
}

private fun codesStr(codes: IntArray): String {
    val sb = StringBuilder()
    for (r in 0 until 10) {
        for (c in 0 until 9) {
            val v = if (r * 9 + c < codes.size) codes[r * 9 + c] else 0
            sb.append(if (v == 0) '.' else JjCodes.PC2FEN[v])
        }
        if (r < 9) sb.append('/')
    }
    return sb.toString()
}

fun main(args: Array<String>) {
    val f = File(args[0])
    val w = args[1].toInt()
    val px = loadRgba(f, w)
    val h = px.size / w
    val r0 = JjAutoGrid.detect(px, w, h)
    val r = if (args.size >= 10) {
        val q = FloatArray(8) { args[2 + it].toFloat() }
        JjAutoGridResult(true, 0.0, 0.0, 0.0, 0.0, 9, 9, "manual-quad", q)
    } else if (args.size >= 6) {
        val x0 = args[2].toDouble(); val dx = args[3].toDouble()
        val y0 = args[4].toDouble(); val dy = args[5].toDouble()
        JjAutoGridResult(true, x0, dx, y0, dy, 9, 9, "manual")
    } else r0
    println(String.format("detect: ok=%s x0=%.2f dx=%.2f y0=%.2f dy=%.2f colHits=%d rowHits=%d reason=%s", r.ok, r.x0, r.dx, r.y0, r.dy, r.colHits, r.rowHits, r.reason))
    println("corners=" + r.corners().joinToString(",") { String.format("%.1f", it) })
    if (!r.ok) exitProcess(1)
    val eng = JjEngine()
    eng.setCorners(r.corners())
    val lr = eng.learnBoard(px, w, h)
    println("learn: learned=${lr.learned} ok=${lr.ok} flipped=${lr.flipped} mySide=${lr.mySide} verifyDiff=${lr.verifyDiff} warmTh=${lr.warmThreshold} tpl=${lr.templateCount} bottomRed=${lr.bottomRed} bottomBlack=${lr.bottomBlack} topRed=${lr.topRed} topBlack=${lr.topBlack}")
    val fld = JjEngine::class.java.getDeclaredField("recognizer")
    fld.isAccessible = true
    val rec = fld.get(eng) as JjRecognizer
    println("bgModel: warmTh=" + rec.bgModel?.warmThreshold + " inkTh=" + rec.bgModel?.inkTh + " inkThOccD=" + rec.bgModel?.inkThOccD + " inkSet=" + rec.bgModel?.inkThOccSet + " hiTh=" + rec.bgModel?.hiTh + " loTh=" + rec.bgModel?.loTh + " boardL=" + rec.bgModel?.boardL + " mad=" + rec.bgModel?.mad)
    val stats = rec.sampleAll(px, w, h, true)
    println("sampled: lastRefined=${rec.lastRefined} lastCell=${rec.lastCell} lastRadius=${rec.lastRadius} lastGain=${rec.lastGain}")
    val pts = rec.gridPoints()
    for (sq in intArrayOf(81, 89)) println(String.format("  grid r%dc%d = (%.2f, %.2f)", sq / 9, sq % 9, pts[sq * 2], pts[sq * 2 + 1]))
    for (sq in 0 until 90) {
        val s = stats[sq]
        if (s.warmRD() < 0.01 && s.inkRD() < 0.01) continue
        println(String.format("  sq=r%dc%d meanL=%.1f warmR=%.2f inkR=%.2f redInkR=%.2f darkInkR=%.2f n=%d", sq / 9, sq % 9, s.meanLD(), s.warmRD(), s.inkRD(), s.redInkRD(), s.darkInkRD(), s.n))
    }
    val cls = rec.classify(stats)
    println("rawCodes=${codesStr(cls.codes)}")
    println("cls row0 codes=" + (0..8).joinToString(",") { cls.codes[it].toString() } + " keys=" + (0..8).joinToString(",") { rec.matchCell(stats[it]).key + "@" + "%.3f".format(rec.matchCell(stats[it]).score) })
    val pr = eng.process(px, w, h, true, 0L)
    println("process: recognized=${pr.recognized} codesLegal=${pr.codesValid} fen=${pr.fen} engineFen=${pr.engineFen}")
    val t0 = System.nanoTime()
    val statsRaw = rec.sampleAll(px, w, h, false)
    val t1 = System.nanoTime()
    println("  DIAG sampleAll(wantPatch=false) ms=${(t1 - t0) / 1_000_000}")
    val t2 = System.nanoTime()
    val statsFresh = rec.sampleAll(px, w, h, true)
    val t3 = System.nanoTime()
    println("  DIAG sampleAll(wantPatch=true) ms=${(t3 - t2) / 1_000_000}")
    for (sq in 0 until 90) {
        val s = stats[sq]
        val m = rec.matchCell(s)
        val margin = if (m.alts != null && m.alts.size > 1) m.alts!![0].score - m.alts!![1].score else 9.0
        if (s.warmRD() >= 0.28 || s.inkRD() >= 0.13) {
            val sRaw = rec.sampleCellD(px, w, h, pts[sq * 2].toDouble(), pts[sq * 2 + 1].toDouble(), rec.lastRadius.toDouble(), true, rec.lastGain.toDouble())
            val mRaw = rec.matchCell(sRaw)
            val mr = if (mRaw.alts != null && mRaw.alts.size > 1) mRaw.alts!![0].score - mRaw.alts!![1].score else 9.0
            val refined = !(java.util.Arrays.equals(s.patchI, sRaw.patchI))
            println("  DIAG r%dc%d rawKey=%s rawScore=%.3f rawMargin=%.3f | finKey=%s finScore=%.3f changed=%s".format(sq / 9, sq % 9, mRaw.key, mRaw.score, mr, m.key, m.score, refined))
        }
    }
    for (sq in intArrayOf(81, 89)) {
        val cx = pts[sq * 2].toDouble()
        val cy = pts[sq * 2 + 1].toDouble()
        val cellD = rec.cellSizeD(pts)
        val radiusD = maxOf(3.0, Math.round(cellD * 0.34).toDouble())
        val gainD = rec.estimateGainD(px, w, h, pts)
        val off = cellD * 0.055
        println("  OFFSET-SCAN r${sq / 9}c${sq % 9} cell=$cellD off=$off:")
        for (dy in -2..2) for (dx in -2..2) {
            val ns = rec.sampleCellD(px, w, h, cx + dx * off, cy + dy * off, radiusD, true, gainD)
            val nm = rec.matchCell(ns)
            println("    d=($dx,$dy) key=${nm.key} score=${String.format("%.3f", nm.score)} alts=" + nm.alts?.take(3)?.joinToString(" ") { a -> a.key + "=" + String.format("%.3f", a.score) })
        }
    }
    for (sq in intArrayOf(81, 89)) {
        val s2 = stats[sq]
        val m2 = rec.matchCell(s2)
        println("  STATS r${sq / 9}c${sq % 9}: key=${m2.key} score=${String.format("%.3f", m2.score)} alts=" + m2.alts?.joinToString(" ") { a -> a.key + "=" + String.format("%.3f", a.score) })
        val ps = s2.patchI
        if (ps != null) {
            println("  STATS inkmap r${sq / 9}c${sq % 9}:")
            for (y in 0 until 24) {
                val sb = StringBuilder()
                for (x in 0 until 24) sb.append(if (ps[y * 24 + x] > 0f) '#' else '.')
                println("    $sb")
            }
        }
    }
    val tplF = JjRecognizer::class.java.getDeclaredField("templates")
    tplF.isAccessible = true
    @Suppress("UNCHECKED_CAST")
    val tplMap = tplF.get(rec) as Map<String, List<JjTpl>>
    for (key in arrayOf("4", "5")) {
        val arr = tplMap[key] ?: continue
        val ti = arr[arr.size - 1].i
        if (ti != null) {
            println("  TPL key=$key (last of ${arr.size}) inkmap:")
            for (y in 0 until 24) {
                val sb = StringBuilder()
                for (x in 0 until 24) sb.append(if (ti[y * 24 + x] > 0f) '#' else '.')
                println("    $sb")
            }
        }
    }
    for (sq in intArrayOf(81, 89)) {
        val cx = pts[sq * 2].toDouble()
        val cy = pts[sq * 2 + 1].toDouble()
        val cellD = rec.cellSizeD(pts)
        val radiusD = maxOf(3.0, Math.round(cellD * 0.34).toDouble())
        val gainD = rec.estimateGainD(px, w, h, pts)
        val raw = rec.sampleCellD(px, w, h, cx, cy, radiusD, true, gainD)
        val m = rec.matchCell(raw)
        println("  RAW r${sq / 9}c${sq % 9} at (%.1f,%.1f) radius=%.1f gain=%.3f: key=${m.key} score=${String.format("%.3f", m.score)} alts=".format(cx, cy, radiusD, gainD) + m.alts?.joinToString(" ") { a -> a.key + "=" + String.format("%.3f", a.score) })
        val pi = raw.patchI
        if (pi != null) {
            println("  RAW inkmap r${sq / 9}c${sq % 9}:")
            for (y in 0 until 24) {
                val sb = StringBuilder()
                for (x in 0 until 24) sb.append(if (pi[y * 24 + x] > 0f) '#' else '.')
                println("    $sb")
            }
        }
    }
    val got = if (lr.flipped) JjCodes.flipCodes(cls.codes) else cls.codes
    val start = JjCodes.startCodes()
    val dif = ArrayList<String>()
    for (i in 0 until 90) if (got[i] != start[i]) dif.add("r${i / 9}c${i % 9}: got=${if (got[i] == 0) "." else JjCodes.PC2FEN[got[i]].toString()} want=${if (start[i] == 0) "." else JjCodes.PC2FEN[start[i]].toString()} conf=${String.format("%.2f", cls.conf[i])}")
    println("diff=${dif.size}")
    for (d in dif) println("  $d")
    val low = ArrayList<String>()
    for (i in 0 until 90) if (cls.codes[i] != 0 && cls.conf[i] < 0.6f) low.add("r${i / 9}c${i % 9}:${JjCodes.PC2FEN[cls.codes[i]]}=${String.format("%.2f", cls.conf[i])}")
    println("lowconf: " + low.joinToString(" "))
}
