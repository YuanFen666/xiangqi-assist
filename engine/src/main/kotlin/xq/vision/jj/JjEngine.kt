package xq.vision.jj

import xq.START_FEN
import xq.Position
import xq.Pc

/** learnBoard 的结果（字段命名固定，C/D1 依赖） */
class JjLearnResult(
    val learned: Boolean, val warmThreshold: Float, val templateCount: Int, val verifyDiff: Int,
    val ok: Boolean, val isOpening: Boolean, val flipped: Boolean, val mySide: String,
    val diffNormal: Int, val diffFlipped: Int,
    val bottomRed: Int, val bottomBlack: Int, val topRed: Int, val topBlack: Int
)

/** classifyBoard 的结果（字段命名固定，C/D1 依赖） */
class JjClassifyBoard(
    val codes: IntArray, val fen: String, val redN: Int, val blkN: Int,
    val valid: Boolean, val usable: Boolean, val occupied: Int,
    val conf: FloatArray?, val ranked: Any?
)

/** process 的结果（字段命名固定，C/D1 依赖；不移植搜索，所以没有 suggest/score 等字段） */
class JjProcess {
    var grid: IntArray = IntArray(90)          // 屏幕朝向三分类（0/1/2）
    var fen: String = ""                       // 屏幕原样 FEN（含走子方）
    var engineFen: String = ""                 // 引擎坐标 FEN（红永远在下）
    var moveDetected: Boolean = false
    var mySide: String = "red"
    var bottomRed: Int = 0
    var bottomBlack: Int = 0
    var stable: Boolean = false
    var recognized: Boolean = false
    var codesValid: Boolean = false
    var codesSettled: Boolean = false
    var move: String = ""
    var moveChinese: String = ""
    var conf90: FloatArray? = null
    var pipOverlap: Int = 0
    var hiddenCells: Int = 0
    var sideToMove: String = ""
    /** 非法帧诊断（识别器原始编码/置信度/候选排名），只给日志用，正常帧为空 */
    var dbg: String = ""
    /** 常规帧的卒/车复核诊断（只给日志用，不参与识别结果） */
    var diag: String = ""
}

/**
 * 视觉管线 glue —— 逐行移植自 vendor/jjcheat/tools/bundle.js 的
 * setCorners / reset / learnBoard / classifyBoard / debugSample / process / gridPoints。
 * 不移植搜索（BOOK / ENG / analyzeTop / analyzeFen / forceSetFen / fenToGrid 等）。
 */
class JjEngine {

    var flipped: Boolean = false
    var mySide: String = "red"
    var lastBoardFen: String = ""
    var lastRawFen: String = ""

    private var recognizer: JjRecognizer? = null
    private var tracker: JjTracker? = null
    private var corners: FloatArray? = null        // session.corners

    /** 本机学到的模板持久化文件（JjVision 设置）；识别器建好/重建时自动加载 */
    private var learnedFile: java.io.File? = null

    /** 合法性格子超限时强制重采样的兜底开关（默认开；金标准校验按 Node 原版行为跑，设为 false） */
    var legalityFixEnabled: Boolean = true

    private var lastFen: String = ""
    private var lastGridHash: Int = 0
    private var gridStable: Int = 0
    private var stableCodes: IntArray? = null
    private var lowStreak: IntArray? = null
    private var lowConfCount: Int = 0
    private var lastCodesHash: Int = -1
    private var codesStable: Int = 0
    private var legalStreak: Int = 0
    private var illegalStreak: Int = 0
    private var orientVote: String? = null
    private var orientCount: Int = 0
    private var orientSeen: Boolean = false
    private var lastFenUpdateTime: Long = 0L

    /** 初始化 / 更新四点标定：corners = [x00,y00, x10,y10, x11,y11, x01,y01] */
    fun setCorners(corners: FloatArray): Boolean {
        this.corners = corners.copyOf()
        val rec = recognizer
        if (rec == null) {
            val nr = JjRecognizer(corners, true)
            learnedFile?.let { f -> try { nr.loadLearned(f) } catch (_: Throwable) {} }
            recognizer = nr
        } else {
            rec.corners = corners.copyOf()
        }
        return true
    }

    /**
     * 模板持久化：告诉引擎本机模板文件在哪并立刻尝试加载（识别器还没建就等 setCorners 时再加载）。
     * 返回这次加载到的模板条数（0 = 文件不存在或损坏）。
     */
    fun attachLearnedTemplates(file: java.io.File): Int {
        learnedFile = file
        val rec = recognizer ?: return 0
        return try { rec.loadLearned(file) } catch (_: Throwable) { 0 }
    }

    /** 把本机学到的模板写盘；没学过 / 写失败返回 false。 */
    fun saveLearnedTemplates(file: java.io.File? = null): Boolean {
        val f = file ?: learnedFile ?: return false
        return try { recognizer?.saveLearned(f) ?: false } catch (_: Throwable) { false }
    }

    /** 当前识别器实际在用的模板总数（内置 + 本机学到的）。 */
    val templateCount: Int get() = recognizer?.templateCount ?: 0

    /** 重置到指定局面（默认开局） */
    fun reset(fen: String? = null): String {
        val tr = JjTracker(fen)
        tracker = tr
        lastFen = tr.fen
        lastGridHash = 0
        gridStable = 0
        // 逐格「上一稳定值」也清掉，否则换局后残留上一局的棋子
        stableCodes = null
        lowStreak = null
        lowConfCount = 0
        // 稳定判定和朝向投票也要清，否则换一局后会被上一局的哈希/投票带偏
        lastCodesHash = -1
        codesStable = 0
        legalStreak = 0
        illegalStreak = 0
        orientVote = null
        orientCount = 0
        // 朝向也必须由新的一帧重新判；否则先遇到一张动画误读帧会把 flipped 锁错，
        // 后续清晰帧只得到 1 票又沿用错误朝向（离线 FreshReadCheck 实测过）。
        orientSeen = false
        lastBoardFen = ""
        lastRawFen = ""
        return tr.fen
    }

    /**
     * 独立完整读屏：每次都从无历史状态识别这一帧。
     * process 内部的 stableCodes 合并会把一帧高置信误读永久锁进 prevCodes；
     * 落子动画/巨大高亮棋子只错一帧，后续正确帧也会被旧值拖住（2026-12-23 真机整局污染）。
     * 上层 AutoDriver 已有合法着法、稳定帧和重读校验，不需要这里跨帧背书。
     */
    fun processFresh(
        px: IntArray, w: Int, h: Int,
        live: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        exposeProvisional: Boolean = false
    ): JjProcess {
        reset(null)
        return process(px, w, h, live, nowMs, exposeProvisional)
    }

    /** 在开局局面状态下学习棋盘背景 */
    fun learnBoard(px: IntArray, w: Int, h: Int): JjLearnResult {
        val rec = recognizer ?: throw IllegalStateException("未标定")

        val stats = rec.sampleAll(px, w, h, true)
        rec.learnBackground(stats, IntArray(0))

        val startMap = JjCodes.startCodes()

        // 朝向判定：用「颜色分类」而不是「翻转标签再学一遍」
        var colorCls: JjColorResult? = null
        try {
            colorCls = rec.classifyByColor(stats)
        } catch (_: Exception) {
            colorCls = null
        }

        var bRed = 0
        var bBlk = 0
        var tRed = 0
        var tBlk = 0
        if (colorCls != null) {
            for (c in 0 until 9) {
                val vb = colorCls.grid[9 * 9 + c]
                if (vb == 1) bRed++ else if (vb == 2) bBlk++
                val vt = colorCls.grid[0 * 9 + c]
                if (vt == 1) tRed++ else if (vt == 2) tBlk++
            }
        }

        var flippedNow = false
        if (colorCls != null) {
            if (bBlk > bRed + 2) {
                flippedNow = true                    // 下排明显是黑
            } else if (bRed > bBlk + 2) {
                flippedNow = false                   // 下排明显是红
            } else {
                // 下排看不清，用上排反推
                flippedNow = (tRed > tBlk + 2)
            }
        }
        flipped = flippedNow

        // 验证：用刚学到的模板识别同一帧，和标准开局比（翻转时先翻回标准坐标）
        var clsV = rec.classify(stats)
        if (legalityFixEnabled && !JjCodes.codesLegal(clsV.codes)) {
            val bad = JjCodes.overLimitSquares(clsV.codes)
            if (bad.isNotEmpty() && rec.forceRefineCells(stats, bad, px, w, h) > 0) {
                clsV = rec.classify(stats)
            }
        }
        val got = if (flippedNow) JjCodes.flipCodes(clsV.codes) else clsV.codes
        val verifyDiff = JjCodes.compare(got, startMap)
        val ok = verifyDiff <= 8
        // 开局核对通过后，用这一帧里与开局表一致的棋子学本机模板（适配本机分辨率/主题）
        if (ok) {
            try {
                rec.learnTemplatesFromOpening(stats, startMap, flippedNow, clsV.codes)
            } catch (_: Exception) {
            }
        }

        val learned = rec.bgModel != null
        val warmTh = if (rec.bgModel != null) rec.bgModel!!.warmThreshold else -1f

        return JjLearnResult(
            learned = learned,
            warmThreshold = warmTh,
            templateCount = rec.templateCount,
            verifyDiff = verifyDiff,
            ok = ok,
            isOpening = ok,
            flipped = flippedNow,
            mySide = if (flippedNow) "black" else "red",
            diffNormal = verifyDiff,
            diffFlipped = if (flippedNow) verifyDiff else -1,
            bottomRed = bRed,
            bottomBlack = bBlk,
            topRed = tRed,
            topBlack = tBlk
        )
    }

    /** 调试：直接输出单帧的兵种识别结果（不走稳定性门槛、不写 session） */
    fun classifyBoard(px: IntArray, w: Int, h: Int): JjClassifyBoard? {
        val rec = recognizer ?: return null
        val stats = rec.sampleAll(px, w, h, true)
        val cls = try {
            rec.classify(stats)
        } catch (_: Exception) {
            return null
        }
        val codes = cls.codes.copyOf()
        var redN = 0
        var blkN = 0
        var occupied = 0
        for (i in 0..89) {
            val v = codes[i]
            if (v == 0) continue
            if (v in 1..7) redN++ else blkN++
            occupied++
        }
        return JjClassifyBoard(
            codes = codes,
            fen = JjCodes.codesToBoardFen(codes),
            redN = redN,
            blkN = blkN,
            valid = JjCodes.validateCodes(codes),
            usable = JjCodes.codesUsable(codes),
            occupied = occupied,
            conf = rec.lastConf?.copyOf(),
            ranked = rec.lastRanked
        )
    }

    /** 调试：输出 90 个格子的原始特征 [i, inkR, warmR, redInkR, darkInkR, redR, skipped] */
    fun debugSample(px: IntArray, w: Int, h: Int): Array<Array<Float>> {
        val rec = recognizer ?: return emptyArray()
        val stats = rec.sampleAll(px, w, h, true)
        val out = Array(90) { i ->
            val s = stats[i]
            arrayOf(
                i.toFloat(),
                r3(s.inkR),
                r3(s.warmR),
                r3(s.redInkR),
                r3(s.darkInkR),
                r3(s.redR),
                s.skipped.toFloat()
            )
        }
        return out
    }

    /** JS: Math.round(v * 1000) / 1000 */
    private fun r3(v: Float): Float = (Math.round(v.toDouble() * 1000.0) / 1000.0).toFloat()

    /** 主流程：喂一帧 ARGB 像素，返回识别结果（不移植搜索） */
    fun process(
        px: IntArray, w: Int, h: Int,
        live: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        // 合法但尚未定稳的帧是否也作为 engineFen 候选输出。默认关，保持离线校验的旧约定；
        // 实时下棋的 JjVision.read 打开，让 AutoDriver 能立刻用合法着法校验候选帧。
        exposeProvisional: Boolean = false
    ): JjProcess {
        val rec = recognizer ?: throw IllegalStateException("未标定")
        if (tracker == null) reset()
        val tr = tracker!!

        // 模板匹配需要 patch，所以这里必须采
        val stats = rec.sampleAll(px, w, h, true)
        var cls = rec.classify(stats)
        // 合法性兜底：识别结果违反兵种数量上限时，对超限格子强制偏移/缩放重采样再判一次
        if (legalityFixEnabled) {
            for (pass in 0 until 3) {
                val badSet = LinkedHashSet<Int>()
                if (!JjCodes.codesLegal(cls.codes)) {
                    for (s in JjCodes.overLimitSquares(cls.codes)) badSet.add(s)
                }
                // 数量修复改过编码的格子也可疑：它可能把误判（车→马）静默修成另一个合法棋子（兵），
                // 所以同样强制重采样再判一次（真机卡死帧：r0c1 高亮红俥被修成兵）。
                for (s in cls.repairedSquares) badSet.add(s)
                if (badSet.isEmpty()) break
                val bad = badSet.toIntArray()
                if (rec.forceRefineCells(stats, bad, px, w, h) <= 0) break
                cls = rec.classify(stats)
            }
        }
        var diagText = ""
        try {
            // 诊断：所有最终仍判为黑卒的格子，记录置信度、候选、内圈亮面复核走到了哪一步。
            // 只在开发版/自动模式下由 AutoReader 记日志，用来定位「黑车被认成黑卒」。
            val dsb = StringBuilder()
            val rkD = rec.lastRanked
            val fd = rec.lastDarkDiag
            for (sq in 0 until 90) {
                if (cls.codes[sq] != 14) continue
                val st = stats[sq]
                dsb.append(" [r").append(sq / 9).append("c").append(sq % 9)
                dsb.append(" c=").append(String.format("%.3f", cls.conf[sq]))
                dsb.append(" rk=").append(rkD?.get(sq)?.joinToString("/") ?: "")
                dsb.append(" face=").append(fd?.get(sq) ?: "-")
                dsb.append(" warm=").append(String.format("%.2f", st.warmRD()))
                dsb.append(" dark=").append(String.format("%.2f", st.darkInkRD()))
                dsb.append("]")
            }
            if (dsb.isNotEmpty()) diagText = "recenter=${rec.lastRecentered}$dsb"
        } catch (_: Throwable) {}

        // ★ 逐格置信度 + 保留上一稳定值
        val LOWCONF = 0.55f
        val liveMode = live
        val prevCodes = stableCodes
        val mergedCodes = IntArray(90)
        var lowConfCountNow = 0
        for (sm in 0..89) {
            // ★ 被浮窗盖住的格子：整格作废，保留上一帧的值
            val occ = rec.occluded
            if (occ != null && occ[sm]) {
                mergedCodes[sm] = if (prevCodes != null) prevCodes[sm] else 0
                if (lowStreak == null) lowStreak = IntArray(90)
                lowStreak!![sm] = 0
                continue
            }
            val raw = if (cls.codes.size > sm) cls.codes[sm] else 0
            val conf = if (cls.conf.size > sm) cls.conf[sm] else 1f
            if (liveMode) {
                mergedCodes[sm] = raw
                continue
            }
            val st = stats[sm]
            val warm = st.warmR
            // ★ 与上一稳定值一致就无条件接受：高亮/光晕会让 conf 在 0.55 上下抖，
            //   旧逻辑在「raw 被接受」和「退回 prev」之间逐帧翻转，codesHash 每帧都变，
            //   codesSettled 永远到不了 → 真机连续判读不稳定（12:44 那局卡了 15 秒）。
            val sameAsPrev = prevCodes != null && prevCodes[sm] == raw
            val okCell: Boolean = sameAsPrev || if (raw == 0) {
                // 判空：暖色占比确实很低才可信
                warm < 0.12f
            } else {
                conf >= LOWCONF
            }
            if (!okCell) lowConfCountNow++
            if (okCell || prevCodes == null) {
                mergedCodes[sm] = raw
                if (lowStreak == null) lowStreak = IntArray(90)
                lowStreak!![sm] = 0
                // 高置信值立刻写回「上一稳定值」：低置信帧只会守住它，不会把它拽回更旧的值
                if (prevCodes != null) prevCodes[sm] = raw
            } else {
                if (lowStreak == null) lowStreak = IntArray(90)
                val streak = lowStreak!![sm] + 1
                lowStreak!![sm] = streak
                if (streak >= 3) {
                    // 连续 3 帧都不确定，就接受新值，免得永远卡在旧局面上
                    mergedCodes[sm] = raw
                    lowStreak!![sm] = 0
                    // ★ 同时写回「上一稳定值」，否则下一帧又会退回旧值：合并码在 旧/新 之间来回跳，
                    //   哈希永远不稳定 → codesSettled 到不了 → 真机回复帧永远不落地（只走一步）。
                    prevCodes[sm] = raw
                } else {
                    mergedCodes[sm] = prevCodes[sm]
                }
            }
        }
        cls.codes = mergedCodes
        lowConfCount = lowConfCountNow

        // 画面翻转时（用户执黑）翻回标准坐标，引擎内部一律「红在下」；朝向每帧重判
        detectOrientation(mergedCodes)

        val grid = if (flipped) JjCodes.flipGrid(cls.grid) else cls.grid

        // ★ 我执红还是执黑：由画面朝向决定（黑在下 = 我执黑，红在下 = 我执红）
        val mySideDetected = if (flipped) "black" else "red"
        val bottomRed = if (mySideDetected == "red") 1 else 0
        val bottomBlack = if (mySideDetected == "black") 1 else 0

        // ★ 画面稳定性检测
        var gridHash = 0
        for (gi in 0..89) {
            gridHash = gridHash * 31 + grid[gi]
        }
        if (lastGridHash == gridHash) {
            gridStable = gridStable + 1
        } else {
            gridStable = 0
            lastGridHash = gridHash
        }
        val isStable = gridStable >= 1

        val out = JjProcess()
        out.diag = diagText
        out.grid = grid.copyOf()
        out.fen = tr.fen
        out.moveDetected = false
        out.mySide = mySideDetected
        out.bottomRed = bottomRed
        out.bottomBlack = bottomBlack
        out.stable = isStable
        // 浮窗盖住了几格（浮窗自带洋红边框，引擎按边框算出来的，不是猜颜色）
        out.pipOverlap = rec.occludedCount
        out.hiddenCells = rec.occludedCount

        // ★ 主路径：直接把识别出的兵种组回 FEN
        var directFen: String? = null
        var codesOk = false
        var codesHash = 0
        for (ci in 0..89) {
            codesHash = codesHash * 31 + cls.codes[ci]
        }
        if (lastCodesHash == codesHash) {
            codesStable = codesStable + 1
        } else {
            codesStable = 0
            lastCodesHash = codesHash
        }
        // 要求连续 3 帧识别结果完全一致才认为局面定下来了（live 模式直接算稳定）
        val codesSettled = if (liveMode) true else (codesStable >= 2)

        // 第一帧只要认出来就直接落地
        val firstLatch = lastBoardFen.isEmpty()
        // ★ 合法性闸门
        val legalNow = JjCodes.codesLegal(if (flipped) JjCodes.flipCodes(cls.codes) else cls.codes)
        if (!legalNow) {
            try {
                // 非法帧也把「引擎坐标的原始盘面」交给上层：自动下棋层有「按上一步盘面推断」
                // 的修复（例如黑车被读成黑卒 → 卒数 6 超编），以前这里不输出 engineFen，
                // AutoReader 直接丢帧，上层修复永远看不到这一帧（12-18 10:48 真机：i2 黑车读成卒，
                // 连续 12 秒判读不稳定直到自动关）。
                val pEng = if (flipped) JjCodes.flipCodes(cls.codes) else cls.codes
                if (JjCodes.codesUsable(pEng)) {
                    val pSide = if (mySideDetected == "red") "w" else "b"
                    out.engineFen = "${JjCodes.codesToBoardFen(pEng)} $pSide - - 0 1"
                }
                val over = JjCodes.overLimitSquares(cls.codes)
                val sb = StringBuilder()
                sb.append("非法 raw=").append(JjCodes.codesToBoardFen(cls.codes))
                sb.append(" over=").append(over.size).append(" repaired=").append(cls.repaired)
                val ranked = rec.lastRanked
                for (sq in over) {
                    sb.append(" [r").append(sq / 9).append("c").append(sq % 9).append(" code=").append(cls.codes[sq])
                    sb.append(" conf=").append(String.format("%.3f", cls.conf[sq]))
                    sb.append(" rank=").append(ranked?.get(sq)?.joinToString("/") ?: "")
                    sb.append("]")
                }
                out.dbg = sb.toString()
            } catch (_: Throwable) {
            }
            legalStreak = 0
            illegalStreak = illegalStreak + 1
            // 连续 12 帧都不合法 → 清掉旧局面，让下一帧合法识别重新落地
            if (illegalStreak > 12) {
                lastBoardFen = ""
                lastRawFen = ""
                illegalStreak = 0
            }
        } else {
            illegalStreak = 0
            legalStreak = legalStreak + 1
        }

        if (legalNow && (firstLatch || codesSettled) && JjCodes.codesUsable(cls.codes)) {
            // 两套 FEN：rawFen = 屏幕原样（给浮窗）；boardFen = 引擎内部坐标（红永远在下）
            val rawFen = JjCodes.codesToBoardFen(cls.codes)
            val engCodes = if (flipped) JjCodes.flipCodes(cls.codes) else cls.codes
            val boardFen = JjCodes.codesToBoardFen(engCodes)
            // 局面更新限流：最多每 700ms 换一次。实时模式不限流。
            val canUpdate = liveMode || lastFenUpdateTime == 0L || (nowMs - lastFenUpdateTime > 700)

            lastRawFen = rawFen

            if (boardFen != lastBoardFen && canUpdate) {
                lastBoardFen = boardFen
                lastFenUpdateTime = nowMs
                out.moveDetected = true
                stableCodes = mergedCodes.copyOf()
            } else if (lastBoardFen.isEmpty()) {
                // 第一次进来先落地，不占用限流
                lastBoardFen = boardFen
                lastFenUpdateTime = nowMs
                out.moveDetected = true
                stableCodes = mergedCodes.copyOf()
            }
            // 局面没变也要更新「上一稳定值」，这样高置信度的格子能持续收敛
            if (stableCodes == null) stableCodes = mergedCodes.copyOf()
            codesOk = true

            // FEN 的走子方一律取「我方」
            val sideChar = if (mySideDetected == "red") "w" else "b"
            directFen = "$lastBoardFen $sideChar - - 0 1"
            // 浮窗显示用「屏幕原样」的 FEN；算棋用 directFen（内部坐标，红永远在下）
            out.fen = "${lastRawFen.ifEmpty { lastBoardFen }} $sideChar - - 0 1"
            out.recognized = true
            out.conf90 = rec.lastConf?.copyOf()
            out.engineFen = directFen
            out.sideToMove = mySideDetected
            try {
                tr.setFen(directFen)
            } catch (_: Exception) {
            }
        } else {
            // 合法但还没「连续同码」定稳的帧，也把当下的原始盘面作为候选交出去。
            // 以前只有非法帧会填 engineFen：落子动画/高亮期间每帧的某一格置信度在阈值上下抖，
            // mergedCodes 一时和上一帧完全一样、一时差一格，codesSettled 要到不了；
            // AutoReader 只能给 (null, "判读不稳定")，AutoDriver 手里有 before/expected
            // 这种最强的校验依据却看不到盘面，只能一帧一帧空等（12-18 15:17 马二进三：
            // 出招后两次「判读不稳定」白等，3.5 秒后才认走成）。
            // 候选盘面可能含识别噪声，所以仍然标 recognized=false / 不给 settled 缓存；
            // 是否采信由自动下棋层用合法着法、期望盘面去校验。
            var provisionalOut = false
            if (legalNow && exposeProvisional) {
                try {
                    val pCodes = if (flipped) JjCodes.flipCodes(cls.codes) else cls.codes
                    if (JjCodes.codesUsable(pCodes)) {
                        val pSide = if (mySideDetected == "red") "w" else "b"
                        out.engineFen = "${JjCodes.codesToBoardFen(pCodes)} $pSide - - 0 1"
                        provisionalOut = true
                    }
                } catch (_: Throwable) {
                }
            }
            // 还在等识别稳定，沿用上一次的结论
            out.fen = if (lastRawFen.isNotEmpty()) lastRawFen else lastBoardFen
            out.recognized = out.fen.isNotEmpty() && !provisionalOut
            if (isStable) {
                val mv2 = tr.tryAdvance(grid, 1)
                if (mv2 != null && !mv2.fail) {
                    out.moveDetected = true
                    out.move = mv2.ucci
                    out.moveChinese = mv2.chinese
                }
            }
        }
        out.codesValid = codesOk
        out.codesSettled = codesSettled

        // 搜索部分不移植；只保留 session.lastFen 的维护（不影响识别输出）
        lastFen = directFen ?: tr.fen

        return out
    }

    /** 朝向投票：用「走不出自己半场」的棋子投票（对应 bundle.js process 内的 detectOrientation） */
    private fun detectOrientation(codes: IntArray) {
        var s = 0
        for (i in 0..89) {
            val c = codes[i]
            if (c == 0) continue
            val row = i / 9
            when (c) {
                1 -> s += if (row >= 5) 6 else -6          // 红帅在下方 → 画面正常
                8 -> s += if (row <= 4) 6 else -6          // 黑将在上方 → 画面正常
                2 -> s += if (row >= 5) 2 else -2          // 红仕只能在下方九宫
                9 -> s += if (row <= 4) 2 else -2
                3 -> s += if (row >= 5) 1 else -1          // 红相过不了河
                10 -> s += if (row <= 4) 1 else -1
            }
        }
        var vote: String? = null
        if (s >= 3) vote = "red"            // 红在下 → 我执红
        else if (s <= -3) vote = "black"    // 红在上 → 我执黑
        if (vote == null) {
            // 将帅都没认出来时，退回老办法（底两行颜色），聊胜于无
            var r2 = 0
            var b2 = 0
            for (rr in 8..9) {
                for (cc in 0 until 9) {
                    val code2 = codes[rr * 9 + cc]
                    if (code2 in 1..7) r2++ else if (code2 >= 8) b2++
                }
            }
            if (b2 >= r2 + 3) vote = "black"
            else if (r2 >= b2 + 3) vote = "red"
            if (vote == null) return
        }
        if (vote == orientVote) {
            orientCount = orientCount + 1
        } else {
            orientVote = vote
            orientCount = 1
        }
        if (!orientSeen || orientCount >= 2) {
            orientSeen = true
            flipped = (vote == "black")
        }
    }

    /** 棋盘 → 每个交叉点在该帧中的像素坐标（180 个 float）；未标定时返回 FloatArray(0) */
    fun gridPoints(): FloatArray {
        val rec = recognizer ?: return FloatArray(0)
        return rec.gridPoints().copyOf()
    }

    /** 透传给 recognizer.occluded / occludedCount */
    fun setOccluded(mask: BooleanArray?) {
        val rec = recognizer ?: return
        val m = mask?.copyOf()
        rec.occluded = m
        rec.occludedCount = if (m == null) 0 else m.count { it }
    }
}
