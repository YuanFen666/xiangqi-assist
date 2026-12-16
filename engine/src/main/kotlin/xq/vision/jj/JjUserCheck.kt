package xq.vision.jj

import java.io.File
import kotlin.system.exitProcess

/**
 * 用户真机三张截图的离线复现检查（1145x2560 JPG 已用 ConvertJpg.java 转成 RGBA）。
 * 走与手机相同的调用顺序：detect -> setCorners -> learnBoard(开局帧) -> process(live=false) 连续喂帧。
 * 用法：xq.vision.jj.JjUserCheckKt [目录=user] [order=auto|short]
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

private fun gridStr(g: IntArray): String {
    val sb = StringBuilder()
    for (r in 0 until 10) {
        for (c in 0 until 9) {
            val v = if (r * 9 + c < g.size) g[r * 9 + c] else 0
            sb.append(if (v == 1) 'R' else if (v == 2) 'B' else '.')
        }
        if (r < 9) sb.append('/')
    }
    return sb.toString()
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
    val dir = File(if (args.isNotEmpty()) args[0] else "tools/tmp/emu/user")
    val w = 1145
    val open = loadRgba(File(dir, "open.rgba"), w)
    val move = loadRgba(File(dir, "move.rgba"), w)
    val reply = loadRgba(File(dir, "reply.rgba"), w)
    val h = open.size / w
    println("frames: open=${open.size} move=${move.size} reply=${reply.size} w=$w h=$h")

    val r = JjAutoGrid.detect(open, w, h)
    println(String.format("detect open: ok=%s x0=%.2f dx=%.2f y0=%.2f dy=%.2f colHits=%d rowHits=%d reason=%s",
        r.ok, r.x0, r.dx, r.y0, r.dy, r.colHits, r.rowHits, r.reason))
    if (!r.ok) exitProcess(1)
    for ((nm, px) in listOf("open" to open, "move" to move, "reply" to reply)) {
        val rr = JjAutoGrid.detect(px, w, h)
        println(String.format("detect %s: ok=%s x0=%.2f dx=%.2f y0=%.2f dy=%.2f reason=%s", nm, rr.ok, rr.x0, rr.dx, rr.y0, rr.dy, rr.reason))
    }

    val eng = JjEngine()
    eng.setCorners(r.corners())
    val lr = eng.learnBoard(open, w, h)
    println("learn: learned=${lr.learned} ok=${lr.ok} flipped=${lr.flipped} mySide=${lr.mySide} verifyDiff=${lr.verifyDiff} warmTh=${lr.warmThreshold} tpl=${lr.templateCount} isOpening=${lr.isOpening}")
    val fld = JjEngine::class.java.getDeclaredField("recognizer")
    fld.isAccessible = true
    val rec = fld.get(eng) as JjRecognizer
    println("bgModel: warmTh=" + rec.bgModel?.warmThreshold + " inkTh=" + rec.bgModel?.inkTh + " hiTh=" + rec.bgModel?.hiTh + " loTh=" + rec.bgModel?.loTh +
        " boardL=" + rec.bgModel?.boardL + " mad=" + rec.bgModel?.mad + " inkThOcc=" + rec.bgModel?.inkThOcc)

    var t = 1000L
    fun feed(nm: String, px: IntArray, times: Int, debug: Boolean) {
        for (k in 1..times) {
            t += 500
            val pr = eng.process(px, w, h, false, t)
            val codesNow = codesStr(if (eng.flipped) JjCodes.flipCodes(stableOrNull(eng, rec, px, w, h)) else stableOrNull(eng, rec, px, w, h))
            println("[$nm#$k] recognized=${pr.recognized} codesValid=${pr.codesValid} codesSettled=${pr.codesSettled} stable=${pr.stable} " +
                "move=${pr.move} flipped=${eng.flipped} mySide=${pr.mySide} engineFen='${pr.engineFen}' fen='${pr.fen}'")
            println("        grid(screen-flip)=${gridStr(pr.grid)}")
            if (debug) {
                println("        codes=${codesNow}")
                val stats = rec.sampleAll(px, w, h, true)
                val cls = rec.classify(stats)
                println("        rawCodes=${codesStr(cls.codes)} conf=${cls.conf.joinToString(",") { String.format("%.2f", it) }}")
                val low = ArrayList<String>()
                for (i in 0 until 90) {
                    if (cls.codes[i] != 0 && cls.conf[i] < 0.55f) low.add("r${i / 9}c${i % 9}:${JjCodes.PC2FEN[cls.codes[i]]}=${String.format("%.2f", cls.conf[i])}")
                }
                if (low.isNotEmpty()) println("        lowconf: " + low.joinToString(" "))
                val statsA = rec.sampleAll(px, w, h, true)
                val altsSb = StringBuilder()
                for (i in 0 until 90) {
                    if (cls.codes[i] == 0) continue
                    if (cls.conf[i] >= 0.60f) continue
                    val m = rec.matchCell(statsA[i])
                    val a = m.alts
                    altsSb.append(" r${i / 9}c${i % 9}:")
                    if (a != null) for (al in a) altsSb.append("${al.key}=${String.format("%.2f", al.score)}/")
                }
                println("        alts:$altsSb")
                for (rc in listOf(7 * 9 + 2, 2 * 9 + 2)) {
                    val mm = rec.matchCell(statsA[rc])
                    println("        cell r${rc / 9}c${rc % 9}: key=${mm.key} score=${String.format("%.3f", mm.score)} codes=${cls.codes[rc]} conf=${String.format("%.3f", cls.conf[rc])}")
                }
                val legalFlipped = JjCodes.codesLegal(if (eng.flipped) JjCodes.flipCodes(cls.codes) else cls.codes)
                val legalRaw = JjCodes.codesLegal(cls.codes)
                println("        legal(flipped)=$legalFlipped legal(raw)=$legalRaw usable=${JjCodes.codesUsable(cls.codes)} occluded=${rec.occludedCount}")
                val limArr = intArrayOf(0, 1, 2, 2, 2, 2, 2, 5)
                val cnt = Array(2) { IntArray(8) }
                for (v in cls.codes) {
                    if (v in 1..7) cnt[0][v]++
                    else if (v in 8..14) cnt[1][v - 7]++
                }
                val over = ArrayList<String>()
                for (s in 0 until 2) for (ty in 1..7) if (cnt[s][ty] > limArr[ty]) over.add("${if (s == 0) "红" else "黑"}${JjCodes.PC2FEN[if (s == 0) ty else ty + 7]}x${cnt[s][ty]}(上限${limArr[ty]})")
                if (over.isNotEmpty()) println("        OVER: " + over.joinToString(" "))
            }
            if (k < times) println("        ...")
        }
    }
    feed("open", open, 3, debug = true)
    feed("move", move, 4, debug = true)
    feed("reply", reply, 4, debug = true)
}

private fun stableOrNull(eng: JjEngine, rec: JjRecognizer, px: IntArray, w: Int, h: Int): IntArray {
    val stats = rec.sampleAll(px, w, h, true)
    return rec.classify(stats).codes
}
