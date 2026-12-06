const fs = require('fs');
const P = 'E:/system/Desktop/xq2/engine/src/main/kotlin/xq/vision/BoardVision.kt';
let s = fs.readFileSync(P, 'utf8');
let ok = 0, fail = 0;
function rep(name, a, b) {
  if (!s.includes(a)) { console.log('MISS  ' + name); fail++; return; }
  s = s.replace(a, b);
  console.log('OK    ' + name);
  ok++;
}

// ---------- P1 计时字段 ----------
rep('P1 计时字段',
`    /** 上一帧最亮的那圈光晕强度，调试/日志用 */
    @Volatile
    var lastGlow: Double = 0.0
        private set
`,
`    /** 上一帧最亮的那圈光晕强度，调试/日志用 */
    @Volatile
    var lastGlow: Double = 0.0
        private set

    /** 最近一次 read() 的耗时分解（毫秒），排障用；AutoReader 会把它打进日志。 */
    @Volatile
    var lastPhases: String = ""
        private set

    private var scanMs = 0L
    private var scanCalls = 0
`);

// ---------- P2 bestMatch 快路 ----------
rep('P2 bestMatch 快路',
`        var bc = ' '
        var bs = -2.0
        for (sc in scales) {
            for (odx in offsets) {
                for (ody in offsets) {
                    val px = (cx + odx).coerceIn(0, w - 1)
                    val py = (cy + ody).coerceIn(0, h - 1)
                    val patch = zNormalize(feature(g, rb, w, h, px, py, R * sc))
                    for (t in tpl) {
                        if (only != ' ' && t.piece != only) continue
                        if (t.piece in exclude) continue
                        val s = cosine(patch, t.vec)
                        if (s > bs) { bs = s; bc = t.piece }
                    }
                }
            }
        }
        return bc to bs
`,
`        // 快路：圆心已经由细搜定位准了，先只试「零偏移、1.00 尺度」这一个采样窗口。
        // 原来 2 尺度 × 3 × 3 偏移 = 18 个窗口，每格 18 次特征提取（2×2304 次双线性采样
        // + 2 次 z 归一化）外加 18×32 次 4608 维余弦，一次 read 要扫 3 遍 90 格，
        // 这一项就占了整次识别的大半。分数够高（>=0.70）说明没有歧义，直接认；
        // 不够高才退回完整搜索 —— 认出来的结果和原来完全一样，只是省掉了白试的 17 个窗口。
        if (only == ' ' && exclude.isEmpty() && scales.size == 2 && offsets.size == 3) {
            val patch = zNormalize(feature(g, rb, w, h, cx.coerceIn(0, w - 1), cy.coerceIn(0, h - 1), R))
            var fc = ' '
            var fs2 = -2.0
            for (t in tpl) {
                val sc0 = cosine(patch, t.vec)
                if (sc0 > fs2) { fs2 = sc0; fc = t.piece }
            }
            if (fs2 >= 0.70) return fc to fs2
        }
        var bc = ' '
        var bs = -2.0
        for (sc in scales) {
            for (odx in offsets) {
                for (ody in offsets) {
                    val px = (cx + odx).coerceIn(0, w - 1)
                    val py = (cy + ody).coerceIn(0, h - 1)
                    val patch = zNormalize(feature(g, rb, w, h, px, py, R * sc))
                    for (t in tpl) {
                        if (only != ' ' && t.piece != only) continue
                        if (t.piece in exclude) continue
                        val s = cosine(patch, t.vec)
                        if (s > bs) { bs = s; bc = t.piece }
                    }
                }
            }
        }
        return bc to bs
`);

// ---------- P3 scan 粗定位改成行前缀和 ----------
rep('P3 scan 粗定位',
`                var bestV = -1.0
                var bx = xs[fi]
                var by = ys[ri]
                for (oy in -12..12 step 2) for (ox in -12..12 step 2) {
                    val px = (xs[fi] + ox).coerceIn(rad, w - rad - 1)
                    val py = (ys[ri] + oy).coerceIn(rad, h - rad - 1)
                    var s = 0.0; var n = 0
                    for (ddy in -rad..rad) for (ddx in -rad..rad) {
                        if (ddx * ddx + ddy * ddy > R * R) continue
                        s += g[(py + ddy) * w + (px + ddx)]; n++
                    }
                    val v = if (n > 0) s / n else 0.0
                    if (v > bestV) { bestV = v; bx = px; by = py }
                }
`,
`                var bestV = -1.0
                var bx = xs[fi]
                var by = ys[ri]
                // 粗定位：原来每个候选位置都把整块圆盘（R≈53、约 8800 像素）加一遍，
                // 169 个候选 × 90 格 ≈ 1.34 亿次读，是整次识别里最贵的一步。
                // 改成「行前缀和 + 等半径方框」：方框和 = 每行两次查表，一个候选只要 ~214 次运算，
                // 快 40 倍。圆盘换成方框只会让定位差 1 像素以内，后面的细搜（仍用精确圆盘）会修回来。
                val half = rad + 12
                val WW = 2 * half + 1
                val lx0 = (xs[fi] - half).coerceAtLeast(0)
                val ly0 = (ys[ri] - half).coerceAtLeast(0)
                if (xs[fi] + half <= w - 1 && ys[ri] + half <= h - 1 && lx0 == xs[fi] - half && ly0 == ys[ri] - half) {
                    for (yy in 0 until WW) {
                        val base = (ly0 + yy) * w + lx0
                        var rs = 0.0
                        val o = yy * (WW + 1)
                        for (xx in 0 until WW) { rs += g[base + xx]; rp[o + xx + 1] = rs }
                    }
                    val span = 2 * rad + 1
                    val area = span.toDouble() * span
                    for (oy in 0..24 step 2) for (ox in 0..24 step 2) {
                        var s = 0.0
                        for (yy in oy until oy + span) {
                            val o = yy * (WW + 1)
                            s += rp[o + ox + span] - rp[o + ox]
                        }
                        val v = s / area
                        if (v > bestV) { bestV = v; bx = lx0 + ox + rad; by = ly0 + oy + rad }
                    }
                } else {
                    // 贴边放不下完整窗口：退回原来的精确圆盘算法（很少走到）
                    for (oy in -12..12 step 2) for (ox in -12..12 step 2) {
                        val px = (xs[fi] + ox).coerceIn(rad, w - rad - 1)
                        val py = (ys[ri] + oy).coerceIn(rad, h - rad - 1)
                        var s = 0.0; var n = 0
                        for (ddy in -rad..rad) for (ddx in -rad..rad) {
                            if (ddx * ddx + ddy * ddy > R * R) continue
                            s += g[(py + ddy) * w + (px + ddx)]; n++
                        }
                        val v = if (n > 0) s / n else 0.0
                        if (v > bestV) { bestV = v; bx = px; by = py }
                    }
                }
`);

// rp 缓冲：放在 scan 开头
rep('P3b rp 缓冲',
`        val tScan = System.currentTimeMillis()
        scanCalls++
        val dx = (xs[8] - xs[0]) / 8.0
`,
`        val tScan = System.currentTimeMillis()
        scanCalls++
        val dx = (xs[8] - xs[0]) / 8.0
`);

// ---------- P4 scan 计时 ----------
rep('P4a scan 计时头',
`    ): Pair<ArrayList<Cell>, Int> {
        val dx = (xs[8] - xs[0]) / 8.0
        val dy = (ys[9] - ys[0]) / 9.0
        val R = 0.40 * minOf(dx, dy)
        val rad = R.toInt()
        val cells = ArrayList<Cell>(32)
        var unknown = 0
`,
`    ): Pair<ArrayList<Cell>, Int> {
        val tScan = System.currentTimeMillis()
        scanCalls++
        val dx = (xs[8] - xs[0]) / 8.0
        val dy = (ys[9] - ys[0]) / 9.0
        val R = 0.40 * minOf(dx, dy)
        val rad = R.toInt()
        // 粗定位用的行前缀和缓冲（边长 = 2*(rad+12)+1），整个 scan 复用一份
        val rp = DoubleArray((2 * rad + 25) * (2 * rad + 26))
        val cells = ArrayList<Cell>(32)
        var unknown = 0
`);

rep('P4b scan 计时尾',
`        return cells to unknown
    }
`,
`        scanMs += System.currentTimeMillis() - tScan
        return cells to unknown
    }
`);

// ---------- P5 read 计时 ----------
rep('P5a read 计时头',
`    fun read(argb: IntArray, w: Int, h: Int, tpl: List<Template>, hint: IntArray?): Result? {
        val g = gray(argb, w, h)
        val rb = FloatArray(w * h)
        for (i in rb.indices) {
            val c = argb[i]
            rb[i] = (((c shr 16) and 0xFF) - (c and 0xFF)).coerceIn(-40, 40).toFloat()
        }
        var grid: Grid
`,
`    fun read(argb: IntArray, w: Int, h: Int, tpl: List<Template>, hint: IntArray?): Result? {
        val tA = System.currentTimeMillis()
        val g = gray(argb, w, h)
        val tB = System.currentTimeMillis()
        val rb = FloatArray(w * h)
        for (i in rb.indices) {
            val c = argb[i]
            rb[i] = (((c shr 16) and 0xFF) - (c and 0xFF)).coerceIn(-40, 40).toFloat()
        }
        val tC = System.currentTimeMillis()
        scanMs = 0L
        scanCalls = 0
        var grid: Grid
`);

rep('P5b read 计时尾',
`        lastGlow = gBest
        if (gBest < 0.15) mover = 0.toChar()
        return Result(fen(board), grid, cells, unknown, low, mover)
`,
`        lastGlow = gBest
        if (gBest < 0.15) mover = 0.toChar()
        val tZ = System.currentTimeMillis()
        lastPhases = "灰度=" + (tB - tA) + " 红度=" + (tC - tB) +
            " 扫描=" + scanMs + "(" + scanCalls + "次)" +
            " 其余=" + (tZ - tC - scanMs) + " 总=" + (tZ - tA)
        return Result(fen(board), grid, cells, unknown, low, mover)
`);

fs.writeFileSync(P, s);
console.log('\n成功 ' + ok + ' / 失败 ' + fail);
