package xq.vision.jj

import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.system.exitProcess

/**
 * 金标准校验（C）。
 *
 * 用法：xq.vision.jj.JjVerifyKt [golden 文件或 emu 目录]
 *   默认读相对路径 tools/tmp/emu/jj_golden.txt（工作目录 E:\system\Desktop\xq2），
 *   <name>.rgba 与金标准同目录。
 *
 * 每图严格按 Node 生成脚本 gen-jj-golden.js 的调用顺序：
 *   JjEngine() → setCorners(corners) → learnBoard(px,W,H) → classifyBoard(px,W,H)
 *   → process(px,W,H,live=true,nowMs=0L) → gridPoints() → debugSample(px,W,H)
 *   → process(live=true, nowMs=0L) ×2（SEQ k=2,3）
 *   → 新 JjEngine()：setCorners → learnBoard → process(live=false, nowMs=0L) ×3（PHOTO k=1..3）
 *
 * 时钟说明：Node 版连续调用耗时 < 700ms，所以 PHOTO（live=false）的 k=2/k=3 会命中
 * `nowMs - lastFenUpdateTime > 700` 的限流分支（不更新）。本程序把 nowMs 当作可注入时钟，
 * 所有 process 调用固定传 0L：PHOTO k=1 第一次落地时 lastFenUpdateTime 被写成 0，
 * 之后 0 - 0 = 0 不大于 700，与 Node 的「连续快速调用」结果一致。
 */
private const val VERIFY_NOW_MS = 0L

private const val LEARN_FIELDS = 14
private const val CLASS_FIELDS = 7
private const val PROC_FIELDS = 9
private const val SEQ_FIELDS = 9
private const val SAMPLE_COLS = 7

private val SAMPLE_COL_NAMES = arrayOf("i", "inkR", "warmR", "redInkR", "darkInkR", "redR", "skipped")

private class GoldenImage(val name: String) {
    var w = 0
    var h = 0
    var truth = ""
    var corners = FloatArray(0)
    var learn = LinkedHashMap<String, String>()
    var cls = LinkedHashMap<String, String>()
    var conf = ArrayList<Double>()
    var proc = LinkedHashMap<String, String>()
    var conf90 = ArrayList<Double>()
    var points = ArrayList<Double>()
    val seq = ArrayList<LinkedHashMap<String, String>>()
    val photo = ArrayList<LinkedHashMap<String, String>>()
    val sample = ArrayList<DoubleArray>()
}

private fun splitFields(s: String): LinkedHashMap<String, String> {
    val m = LinkedHashMap<String, String>()
    val t = s.trim()
    if (t.isEmpty()) return m
    for (tok in t.split(' ')) {
        if (tok.isEmpty()) continue
        val i = tok.indexOf('=')
        if (i < 0) continue
        m[tok.substring(0, i)] = tok.substring(i + 1)
    }
    return m
}

private fun parseDoubles(s: String): ArrayList<Double> {
    val out = ArrayList<Double>()
    val t = s.trim()
    if (t.isEmpty()) return out
    for (p in t.split(',')) {
        val q = p.trim()
        if (q.isNotEmpty()) out.add(q.toDouble())
    }
    return out
}

private fun parseGolden(file: File): ArrayList<GoldenImage> {
    val out = ArrayList<GoldenImage>()
    var cur: GoldenImage? = null
    var inSample = false
    for (raw in file.readLines(Charsets.UTF_8)) {
        val line = raw.trimEnd()
        if (line.trim().isEmpty()) continue
        if (inSample) {
            val c = cur!!
            if (line.trim() == "END") {
                inSample = false
                out.add(c)
                cur = null
            } else if (line.trim().startsWith("S ")) {
                val toks = line.trim().split(' ')
                c.sample.add(DoubleArray(toks.size - 1) { toks[it + 1].toDouble() })
            }
            continue
        }
        val sp = line.indexOf(' ')
        val tag = if (sp < 0) line else line.substring(0, sp)
        val rest = if (sp < 0) "" else line.substring(sp + 1).trim()
        when (tag) {
            "IMAGE" -> cur = GoldenImage(rest)
            "SIZE" -> {
                val a = rest.split(' ')
                cur!!.w = a[0].toInt()
                cur!!.h = a[1].toInt()
            }
            "TRUTH" -> cur!!.truth = rest
            "CORNERS" -> {
                val a = rest.split(' ')
                cur!!.corners = FloatArray(8) { a[it].toFloat() }
            }
            "LEARN" -> cur!!.learn = splitFields(rest)
            "CLASS" -> cur!!.cls = splitFields(rest)
            "CONF" -> cur!!.conf = parseDoubles(rest)
            "CONF90" -> cur!!.conf90 = parseDoubles(rest)
            "PROC" -> cur!!.proc = splitFields(rest)
            "POINTS" -> cur!!.points = parseDoubles(rest)
            "SEQ" -> cur!!.seq.add(splitFields(rest))
            "PHOTO" -> cur!!.photo.add(splitFields(rest))
            "SAMPLE" -> inSample = true
            "END" -> {
                if (cur != null) {
                    out.add(cur!!)
                    cur = null
                }
            }
        }
    }
    if (cur != null) out.add(cur!!)
    return out
}

private fun pow10(digits: Int): Double {
    var p = 1.0
    repeat(digits) { p *= 10.0 }
    return p
}

/** JS `Math.round(v*10^d)/10^d` 的整数值。用 Math.round（Long），不用 kotlin.math.round。 */
private fun q(v: Double, digits: Int): Long = Math.round(v * pow10(digits))

private fun qText(v: Double, digits: Int): String =
    String.format(Locale.ROOT, "%.${digits}f", q(v, digits).toDouble() / pow10(digits))

private class ItemCheck(val item: String) {
    var fail: String? = null
    var checks = 0

    private fun noteFail(msg: String) {
        if (fail == null) fail = msg
    }

    fun bad(msg: String) {
        checks++
        noteFail(msg)
    }

    fun int(field: String, expected: Int, actual: Int) {
        checks++
        if (expected != actual) noteFail("字段=$field 期望=$expected 实际=$actual")
    }

    fun str(field: String, expected: String, actual: String?) {
        checks++
        val a = actual ?: "<null>"
        if (expected != a) noteFail("字段=$field 期望=[$expected] 实际=[$a]")
    }

    fun bool(field: String, expected: Int, actual: Boolean) {
        int(field, expected, if (actual) 1 else 0)
    }

    fun dec(field: String, expected: Double, actual: Double, digits: Int) {
        checks++
        if (q(expected, digits) != q(actual, digits)) {
            noteFail("字段=$field 期望=${qText(expected, digits)} 实际=${qText(actual, digits)}（原值=$actual）")
        }
    }

    fun ints(field: String, expectedCsv: String, actual: IntArray?) {
        checks++
        val exp = expectedCsv.split(',').filter { it.isNotEmpty() }.map { it.toInt() }
        if (actual == null) {
            noteFail("字段=$field 期望=${exp.size} 个 实际=null")
            return
        }
        if (exp.size != actual.size) {
            noteFail("字段=$field 长度 期望=${exp.size} 实际=${actual.size}")
            return
        }
        for (i in exp.indices) {
            if (exp[i] != actual[i]) {
                noteFail("字段=$field[$i] 期望=${exp[i]} 实际=${actual[i]}")
                return
            }
        }
    }

    fun decArray(field: String, expected: List<Double>, actual: FloatArray?, digits: Int) {
        checks++
        if (actual == null) {
            noteFail("字段=$field 实际=<null> 期望=${expected.size} 个值")
            return
        }
        if (expected.size != actual.size) {
            noteFail("字段=$field 长度 期望=${expected.size} 实际=${actual.size}")
            return
        }
        for (i in expected.indices) {
            val a = actual[i].toDouble()
            if (q(expected[i], digits) != q(a, digits)) {
                noteFail("字段=$field[$i] 期望=${qText(expected[i], digits)} 实际=${qText(a, digits)}（原值=$a）")
                return
            }
        }
    }

    fun pointsTol(field: String, expected: List<Double>, actual: FloatArray?, tol: Double) {
        checks++
        if (actual == null) {
            noteFail("字段=$field 实际=<null> 期望=${expected.size} 个值")
            return
        }
        if (expected.size != actual.size) {
            noteFail("字段=$field 长度 期望=${expected.size} 实际=${actual.size}")
            return
        }
        for (i in expected.indices) {
            val a = actual[i].toDouble()
            val d = abs(a - expected[i])
            if (d > tol + 1e-9) {
                noteFail("字段=$field[$i] 期望=${expected[i]} 实际=$a 差=${qText(d, 4)} 容差=$tol")
                return
            }
        }
    }
}

private fun checkLearn(c: ItemCheck, g: GoldenImage, lb: JjLearnResult, cornersOk: Boolean) {
    if (!cornersOk) c.bad("setCorners 返回 false")
    c.int("字段数", LEARN_FIELDS, g.learn.size)
    for ((k, v) in g.learn) {
        when (k) {
            "learned" -> c.bool(k, v.toInt(), lb.learned)
            "warmThreshold" -> c.dec(k, v.toDouble(), lb.warmThreshold.toDouble(), 4)
            "templateCount" -> c.int(k, v.toInt(), lb.templateCount)
            "verifyDiff" -> c.int(k, v.toInt(), lb.verifyDiff)
            "ok" -> c.bool(k, v.toInt(), lb.ok)
            "isOpening" -> c.bool(k, v.toInt(), lb.isOpening)
            "flipped" -> c.bool(k, v.toInt(), lb.flipped)
            "mySide" -> c.str(k, v, lb.mySide)
            "diffNormal" -> c.int(k, v.toInt(), lb.diffNormal)
            "diffFlipped" -> c.int(k, v.toInt(), lb.diffFlipped)
            "bottomRed" -> c.int(k, v.toInt(), lb.bottomRed)
            "bottomBlack" -> c.int(k, v.toInt(), lb.bottomBlack)
            "topRed" -> c.int(k, v.toInt(), lb.topRed)
            "topBlack" -> c.int(k, v.toInt(), lb.topBlack)
            else -> c.bad("LEARN 金标准字段未映射: $k")
        }
    }
}

private fun checkClass(c: ItemCheck, g: GoldenImage, cl: JjClassifyBoard?) {
    c.int("CLASS字段数", CLASS_FIELDS, g.cls.size)
    if (cl == null) {
        c.bad("classifyBoard 返回 null")
        return
    }
    for ((k, v) in g.cls) {
        when (k) {
            "codes" -> c.ints(k, v, cl.codes)
            "fen" -> c.str(k, v, cl.fen.replace(' ', '_'))
            "redN" -> c.int(k, v.toInt(), cl.redN)
            "blkN" -> c.int(k, v.toInt(), cl.blkN)
            "valid" -> c.bool(k, v.toInt(), cl.valid)
            "usable" -> c.bool(k, v.toInt(), cl.usable)
            "occupied" -> c.int(k, v.toInt(), cl.occupied)
            else -> c.bad("CLASS 金标准字段未映射: $k")
        }
    }
}

private fun checkProc(c: ItemCheck, g: GoldenImage, p: JjProcess) {
    c.int("PROC字段数", PROC_FIELDS, g.proc.size)
    for ((k, v) in g.proc) {
        when (k) {
            "grid" -> c.ints(k, v, p.grid)
            "fen" -> c.str(k, v, p.fen.replace(' ', '_'))
            "recognized" -> c.bool(k, v.toInt(), p.recognized)
            "codesValid" -> c.bool(k, v.toInt(), p.codesValid)
            "codesSettled" -> c.bool(k, v.toInt(), p.codesSettled)
            "moveDetected" -> c.bool(k, v.toInt(), p.moveDetected)
            "mySide" -> c.str(k, v, p.mySide)
            "stable" -> c.bool(k, v.toInt(), p.stable)
            "engineFen" -> c.str(k, v, p.engineFen.replace(' ', '_'))
            else -> c.bad("PROC 金标准字段未映射: $k")
        }
    }
}

private fun checkConf90(c: ItemCheck, g: GoldenImage, p: JjProcess) {
    val e = g.conf90
    val a = p.conf90
    if (e.isEmpty()) {
        // JS 里 conf90 只在落地成功分支赋值（recognizer.lastConf || null），
        // 未识别时是 undefined → 金标准行为空。Kotlin 对应 null（空数组也算空）。
        if (a != null && a.isNotEmpty()) {
            c.bad("字段=CONF90 期望=空 实际=${a.size} 个值（首值=${a[0]}）")
        } else {
            c.checks++
        }
    } else {
        c.int("CONF90 字段数", 90, e.size)
        c.decArray("CONF90", e, a, 4)
    }
}

private fun checkRow(c: ItemCheck, exp: LinkedHashMap<String, String>, p: JjProcess, expectK: Int, isPhoto: Boolean) {
    c.int("字段数", SEQ_FIELDS, exp.size)
    val label = if (isPhoto) "PHOTO" else "SEQ"
    if (exp["k"] != expectK.toString()) c.bad("$label 金标准 k 次序异常: 期望 k=$expectK 实际=${exp["k"]}")
    for ((k, v) in exp) {
        when (k) {
            "k" -> {}
            "recognized" -> c.bool(k, v.toInt(), p.recognized)
            "moveDetected" -> c.bool(k, v.toInt(), p.moveDetected)
            "move" -> c.str(k, v, p.move)
            "codesSettled" -> c.bool(k, v.toInt(), p.codesSettled)
            "codesValid" -> c.bool(k, v.toInt(), p.codesValid)
            "stable" -> c.bool(k, v.toInt(), p.stable)
            "fen" -> c.str(k, v, p.fen.replace(' ', '_'))
            "engineFen" -> c.str(k, v, p.engineFen.replace(' ', '_'))
            else -> c.bad("$label 金标准字段未映射: $k")
        }
    }
}

private fun checkSample(c: ItemCheck, g: GoldenImage, rows: Array<Array<Float>>?) {
    if (rows == null) {
        c.bad("debugSample 返回 null")
        return
    }
    if (rows.size != 90) {
        c.bad("debugSample 行数 期望=90 实际=${rows.size}")
        return
    }
    if (g.sample.size != 90) {
        c.bad("金标准 SAMPLE 行数 期望=90 实际=${g.sample.size}")
        return
    }
    for (i in 0 until 90) {
        val e = g.sample[i]
        val a = rows[i]
        if (e.size != SAMPLE_COLS) {
            c.bad("金标准 SAMPLE[$i] 列数 期望=$SAMPLE_COLS 实际=${e.size}")
            return
        }
        if (a.size < SAMPLE_COLS) {
            c.bad("SAMPLE[$i] 实际列数不足: ${a.size}")
            return
        }
        for (j in 0 until SAMPLE_COLS) {
            val av = a[j].toDouble()
            if (j == 0) {
                if (q(e[j], 0) != q(av, 0)) {
                    c.bad("字段=SAMPLE[$i].i 期望=${e[j].toLong()} 实际=${Math.round(av)}")
                    return
                }
            } else {
                if (q(e[j], 3) != q(av, 3)) {
                    c.bad(
                        "字段=SAMPLE[$i].${SAMPLE_COL_NAMES[j]} 期望=${qText(e[j], 3)} 实际=${qText(av, 3)}（原值=$av）"
                    )
                    return
                }
            }
        }
        c.checks++
    }
}

private fun rgbaToArgb(file: File, w: Int, h: Int): IntArray {
    val bytes = file.readBytes()
    val need = w * h * 4
    require(bytes.size == need) { "RGBA 文件大小不符: ${file.path} 期望=$need 实际=${bytes.size}" }
    val px = IntArray(w * h)
    for (i in 0 until w * h) {
        val o = i * 4
        val r = bytes[o].toInt() and 0xFF
        val g = bytes[o + 1].toInt() and 0xFF
        val b = bytes[o + 2].toInt() and 0xFF
        val a = bytes[o + 3].toInt() and 0xFF
        px[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
    }
    return px
}

private class ImageReport(val name: String) {
    val lines = ArrayList<String>()
    var items = 0
    var failed = 0

    fun report(item: String, c: ItemCheck?, err: String? = null) {
        items++
        val f = err ?: c?.fail
        if (f != null || c == null) {
            failed++
            lines.add("  $item FAIL 第一处差异: ${f ?: "未知错误"}")
        } else {
            lines.add("  $item PASS (${c.checks} 项)")
        }
    }
}

private fun verifyImage(g: GoldenImage, dir: File): ImageReport {
    val rep = ImageReport(g.name)
    if (g.w <= 0 || g.h <= 0) {
        rep.report("PARSE", null, "SIZE 缺失或非法 w=${g.w} h=${g.h}")
        return rep
    }
    if (g.corners.size != 8) {
        rep.report("PARSE", null, "CORNERS 数量=${g.corners.size}")
        return rep
    }
    val px = try {
        rgbaToArgb(File(dir, "${g.name}.rgba"), g.w, g.h)
    } catch (e: Exception) {
        rep.report("PARSE", null, "读 ${g.name}.rgba 失败: ${e.message}")
        return rep
    }
    val w = g.w
    val h = g.h
    val corners = g.corners

    // ---- 与 gen-jj-golden.js 完全同序 ----
    // 金标准是 Node 原版 dist/engine.js 的输出，用于校验移植一致性；
    // 合法性兜底重采样（legalityFixEnabled）是后续真机适配新增的行为，不在金标准覆盖范围内，这里关掉保持原版对齐。
    val eng = JjEngine()
    eng.legalityFixEnabled = false
    val cornersOk = eng.setCorners(corners)
    val lb = eng.learnBoard(px, w, h)
    val cl = eng.classifyBoard(px, w, h)
    val proc = eng.process(px, w, h, true, VERIFY_NOW_MS, false)
    val pts = eng.gridPoints()
    val sample = eng.debugSample(px, w, h)
    val seqProcs = arrayOf(
        eng.process(px, w, h, true, VERIFY_NOW_MS, false),
        eng.process(px, w, h, true, VERIFY_NOW_MS, false)
    )
    val eng2 = JjEngine()
    eng2.legalityFixEnabled = false
    val corners2Ok = eng2.setCorners(corners)
    eng2.learnBoard(px, w, h)
    val photoProcs = arrayOf(
        eng2.process(px, w, h, false, VERIFY_NOW_MS, false),
        eng2.process(px, w, h, false, VERIFY_NOW_MS, false),
        eng2.process(px, w, h, false, VERIFY_NOW_MS, false)
    )

    // LEARN 全字段
    run {
        val c = ItemCheck("LEARN")
        checkLearn(c, g, lb, cornersOk)
        rep.report("LEARN", c)
    }
    // CLASS 全字段
    run {
        val c = ItemCheck("CLASS")
        checkClass(c, g, cl)
        rep.report("CLASS", c)
    }
    // CONF（classifyBoard 的 conf，4 位小数）
    run {
        val c = ItemCheck("CONF")
        c.int("CONF 字段数", 90, g.conf.size)
        c.decArray("CONF", g.conf, cl?.conf, 4)
        rep.report("CONF", c)
    }
    // PROC 全字段
    run {
        val c = ItemCheck("PROC")
        checkProc(c, g, proc)
        rep.report("PROC", c)
    }
    // CONF90（process 的 conf90，4 位小数；未识别时金标准为空）
    run {
        val c = ItemCheck("CONF90")
        checkConf90(c, g, proc)
        rep.report("CONF90", c)
    }
    // POINTS（2 位小数，容差 ±0.02）
    run {
        val c = ItemCheck("POINTS")
        c.int("POINTS 字段数", 180, g.points.size)
        c.pointsTol("POINTS", g.points, pts, 0.02)
        rep.report("POINTS", c)
    }
    // SAMPLE 90 行（3 位小数）
    run {
        val c = ItemCheck("SAMPLE")
        checkSample(c, g, sample)
        rep.report("SAMPLE", c)
    }
    // SEQ k=2,3
    for (i in 0 until 2) {
        val k = 2 + i
        val c = ItemCheck("SEQ k=$k")
        if (i >= g.seq.size) {
            c.bad("金标准缺少 SEQ k=$k 行")
        } else {
            checkRow(c, g.seq[i], seqProcs[i], k, false)
        }
        rep.report("SEQ k=$k", c)
    }
    // PHOTO k=1..3（独立引擎，live=false，nowMs 固定 0L）
    for (i in 0 until 3) {
        val k = 1 + i
        val c = ItemCheck("PHOTO k=$k")
        if (i == 0 && !corners2Ok) c.bad("setCorners 返回 false")
        if (i >= g.photo.size) {
            c.bad("金标准缺少 PHOTO k=$k 行")
        } else {
            checkRow(c, g.photo[i], photoProcs[i], k, true)
        }
        rep.report("PHOTO k=$k", c)
    }
    return rep
}

fun main(args: Array<String>) {
    val arg = if (args.isNotEmpty()) args[0] else System.getProperty("jj.golden", "")
    val goldenFile = when {
        arg.isEmpty() -> File("tools/tmp/emu/jj_golden.txt")
        File(arg).isDirectory -> File(arg, "jj_golden.txt")
        else -> File(arg)
    }
    if (!goldenFile.isFile) {
        println("找不到金标准文件: ${goldenFile.absolutePath}")
        exitProcess(1)
    }
    val dir = goldenFile.absoluteFile.parentFile
    val images = parseGolden(goldenFile)
    if (images.isEmpty()) {
        println("金标准文件里没有 IMAGE 段: ${goldenFile.absolutePath}")
        exitProcess(1)
    }
    var okImages = 0
    val reports = ArrayList<ImageReport>()
    for (g in images) {
        val topoBefore = System.currentTimeMillis()
        val rep = try {
            verifyImage(g, dir)
        } catch (e: Throwable) {
            val r = ImageReport(g.name)
            r.report("EXCEPTION", null, "${e.javaClass.simpleName}: ${e.message}")
            r
        }
        val ms = System.currentTimeMillis() - topoBefore
        reports.add(rep)
        println("IMAGE ${rep.name} (${g.w}x${g.h}) ${if (rep.failed == 0) "PASS" else "FAIL"} ${rep.items - rep.failed}/${rep.items} · ${ms}ms")
        for (ln in rep.lines) println(ln)
        if (rep.failed == 0) okImages++
    }
    val totalItems = reports.sumOf { it.items }
    val failedItems = reports.sumOf { it.failed }
    if (okImages == 7 && images.size == 7 && failedItems == 0) {
        println("VERIFY OK 7/7（共 $totalItems 项全过）")
        exitProcess(0)
    } else {
        println("VERIFY FAIL ${okImages}/${images.size} 图通过，${failedItems}/${totalItems} 项失败")
        exitProcess(1)
    }
}
