package xq.vision.jj

import java.io.File

/**
 * 识别器金标准自检：tools/tmp/emu/jj_golden.txt 对比
 * 每图：CORNERS → sampleAll(true) → learnBackground → classifyByColor → classify
 * 比 LEARN(warmThreshold 4位/templateCount)、CLASS(codes/fen/valid/usable)、CONF(4位)、SAMPLE 90 行(3位)
 */
object JjRecogCheck {

    private fun jsNum(v: Double): String {
        if (v.isNaN()) return "NaN"
        if (v.isInfinite()) return if (v > 0) "Infinity" else "-Infinity"
        if (v == Math.floor(v)) return v.toLong().toString()
        return v.toString()
    }

    private fun r4(v: Double): String = jsNum(Math.round(v * 10000.0) / 10000.0)
    private fun r3(v: Double): String = jsNum(Math.round(v * 1000.0) / 1000.0)

    private class Block {
        var name = ""
        var w = 0
        var h = 0
        var corners = FloatArray(8)
        var learn = LinkedHashMap<String, String>()
        var clazz = LinkedHashMap<String, String>()
        var conf = ArrayList<String>()
        var sample = ArrayList<String>()
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val goldenPath = if (args.isNotEmpty()) args[0] else "tools/tmp/emu/jj_golden.txt"
        val goldenFile = File(goldenPath)
        val emuDir = goldenFile.parentFile
        val blocks = ArrayList<Block>()
        var cur: Block? = null
        var inSample = false
        for (rawLine in goldenFile.readLines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("IMAGE ")) {
                val b = Block()
                b.name = line.substring(6).trim()
                blocks.add(b)
                cur = b
                inSample = false
                continue
            }
            val b = cur ?: continue
            if (line == "SAMPLE") {
                inSample = true
                continue
            }
            if (line == "END") {
                inSample = false
                continue
            }
            if (inSample) {
                b.sample.add(line)
                continue
            }
            if (line.startsWith("SIZE ")) {
                val p = line.split(" ")
                b.w = p[1].toInt(); b.h = p[2].toInt()
            } else if (line.startsWith("CORNERS ")) {
                val p = line.split(" ")
                for (i in 0 until 8) b.corners[i] = p[i + 1].toFloat()
            } else if (line.startsWith("LEARN ")) {
                parseKv(line.substring(6), b.learn)
            } else if (line.startsWith("CLASS ")) {
                parseKv(line.substring(6), b.clazz)
            } else if (line.startsWith("CONF ")) {
                for (t in line.substring(5).trim().split(",")) b.conf.add(t.trim())
            }
        }

        var passImages = 0
        val failedImages = ArrayList<String>()
        for (b in blocks) {
            val fails = ArrayList<String>()
            val W = b.w
            val H = b.h
            val raw = File(emuDir, b.name + ".rgba").readBytes()
            if (raw.size != W * H * 4) {
                fails.add("rgba 大小 ${raw.size} != ${W * H * 4}")
            } else {
                val px = IntArray(W * H)
                for (i in 0 until W * H) {
                    val j = i * 4
                    val r = raw[j].toInt() and 0xFF
                    val g = raw[j + 1].toInt() and 0xFF
                    val bl = raw[j + 2].toInt() and 0xFF
                    val a = raw[j + 3].toInt() and 0xFF
                    px[i] = (a shl 24) or (r shl 16) or (g shl 8) or bl
                }

                val rec = JjRecognizer(b.corners, true)
                // learnBoard: 同一份 stats 做 learnBackground → classifyByColor → classify
                val stats = rec.sampleAll(px, W, H, true)
                rec.learnBackground(stats, IntArray(0))
                rec.classifyByColor(stats)
                val clsLearn = rec.classify(stats)
                // classifyBoard: 重新采样（此时已有 bgModel）再 classify，金标准的 CLASS/CONF 取这里
                val statsCls = rec.sampleAll(px, W, H, true)
                val cls = rec.classify(statsCls)

                val bg = rec.bgModel
                val warmS = if (bg != null) r4(bg.warmThresholdD) else "null"
                val expWarm = b.learn["warmThreshold"] ?: "?"
                if (warmS != expWarm) fails.add("LEARN.warmThreshold 期望=$expWarm 实际=$warmS")
                val tcS = rec.templateCount.toString()
                val expTc = b.learn["templateCount"] ?: "?"
                if (tcS != expTc) fails.add("LEARN.templateCount 期望=$expTc 实际=$tcS")
                // verifyDiff：learnBoard 里 classify(stats) 后按 flipped 翻回标准坐标，和开局表比
                run {
                    val flipped = (b.learn["flipped"] ?: "0") == "1"
                    val got = if (flipped) JjCodes.flipCodes(clsLearn.codes) else clsLearn.codes
                    val vd = JjCodes.compare(got, JjCodes.startCodes()).toString()
                    val exp = b.learn["verifyDiff"] ?: "?"
                    if (vd != exp) fails.add("LEARN.verifyDiff 期望=$exp 实际=$vd")
                }

                val codesS = cls.codes.joinToString(",")
                val expCodes = b.clazz["codes"] ?: "?"
                if (codesS != expCodes) {
                    var firstDiff = -1
                    val expArr = expCodes.split(",")
                    for (i in 0 until minOf(90, expArr.size)) {
                        if (expArr[i] != cls.codes[i].toString()) { firstDiff = i; break }
                    }
                    fails.add("CLASS.codes 不一致 第一处格=$firstDiff 期望=${if (firstDiff >= 0) expArr[firstDiff] else "?"} 实际=${if (firstDiff >= 0) cls.codes[firstDiff] else "?"}（共 ${if (expArr.size == 90) JjCodes.compare(expArr.map { it.toInt() }.toIntArray(), cls.codes) else -1} 格不同）")
                }
                val fenS = JjCodes.codesToBoardFen(cls.codes)
                val expFen = b.clazz["fen"] ?: "?"
                if (fenS != expFen) fails.add("CLASS.fen 期望=$expFen 实际=$fenS")
                val validS = if (JjCodes.validateCodes(cls.codes)) "1" else "0"
                if (validS != b.clazz["valid"]) fails.add("CLASS.valid 期望=${b.clazz["valid"]} 实际=$validS")
                val usableS = if (JjCodes.codesUsable(cls.codes)) "1" else "0"
                if (usableS != b.clazz["usable"]) fails.add("CLASS.usable 期望=${b.clazz["usable"]} 实际=$usableS")

                // grid 与 codes 自洽：0→0，红 1..7→1，黑 8..14→2
                var gridBad = -1
                for (i in 0 until 90) {
                    val c = cls.codes[i]
                    val want = if (c == 0) 0 else if (c <= 7) 1 else 2
                    if (cls.grid[i] != want) { gridBad = i; break }
                }
                if (gridBad >= 0) fails.add("CLASS.grid 与 codes 不自洽 格=$gridBad grid=${cls.grid[gridBad]} code=${cls.codes[gridBad]}")

                for (i in 0 until minOf(90, b.conf.size)) {
                    val s = r4(cls.conf[i].toDouble())
                    if (s != b.conf[i]) {
                        fails.add("CONF[$i] 期望=${b.conf[i]} 实际=$s")
                        break
                    }
                }

                // debugSample 口径：learn 之后的同一份状态再 sampleAll(true)
                val st2 = rec.sampleAll(px, W, H, true)
                for (i in 0 until 90) {
                    val s = st2[i]
                    val line = "S $i ${r3(s.inkRD())} ${r3(s.warmRD())} ${r3(s.redInkRD())} ${r3(s.darkInkRD())} ${r3(s.redRD())} ${s.skipped}"
                    val exp = if (i < b.sample.size) b.sample[i] else "?"
                    if (line != exp) {
                        fails.add("SAMPLE[$i] 期望='$exp' 实际='$line'")
                        break
                    }
                }
                if (b.sample.size != 90) fails.add("SAMPLE 行数 期望=90 实际=${b.sample.size}")
            }

            if (fails.isEmpty()) {
                passImages++
                println("${b.name}: PASS  LEARN(warm=${b.learn["warmThreshold"]},tpl=${b.learn["templateCount"]}) CLASS(valid,usable) CONF90 SAMPLE90")
            } else {
                failedImages.add(b.name)
                println("${b.name}: FAIL")
                for (f in fails) println("    - $f")
            }
        }
        if (passImages == blocks.size && blocks.isNotEmpty()) {
            println("RECOG OK $passImages/${blocks.size}")
        } else {
            println("RECOG FAIL $passImages/${blocks.size}  失败图: ${failedImages.joinToString(",")}")
        }
    }

    private fun parseKv(s: String, out: MutableMap<String, String>) {
        for (tok in s.trim().split(" ")) {
            val idx = tok.indexOf('=')
            if (idx > 0) out[tok.substring(0, idx)] = tok.substring(idx + 1)
        }
    }
}
