package xq

/**
 * 自适应思考：把用户选的「思 N 秒」当作上限，按开局/中局/残局与局面复杂度分配合适时长与目标深度。
 *
 * 原则：只在局面简单时省时间，绝不在被将/多战术着法时降档；开局库命中直接免搜索。
 * 纯函数、无 Android 依赖，离线断言可直接跑。
 */
object AdaptiveThink {
    data class Profile(
        val phase: String,
        val pieces: Int,
        val bigPieces: Int,
        val legalCount: Int,
        val captures: Int,
        val checks: Int,
        val inCheck: Boolean,
        val complexity: Int
    )

    data class ThinkPlan(
        val searchMs: Long,
        val depth: Int,
        val label: String,
        val reason: String,
        val book: OpeningBook.Hit? = null
    ) {
        val fromBook: Boolean get() = book != null
        val bookName: String get() = book?.line ?: ""
    }

    private fun round100(v: Long): Long = ((v + 50L) / 100L) * 100L

    fun profile(pos: Position): Profile {
        var pieces = 0
        var big = 0
        for (v in pos.b) {
            if (v == 0) continue
            pieces++
            val t = Pc.type(v)
            if (t == Pc.R || t == Pc.N || t == Pc.C) big++
        }
        val my = pos.side
        val legal = IntArray(160)
        val n = pos.generateLegal(legal)
        var caps = 0
        var checks = 0
        for (i in 0 until n) {
            val m = legal[i]
            val captured = pos.b[m and 255]
            if (captured != 0) caps++
            pos.doMove(m)
            if (pos.inCheck(1 - my)) checks++
            pos.undoMove(m, captured)
        }
        val inCheck = pos.inCheck(my)
        val complexity = n + caps * 6 + checks * 8 + if (inCheck) 15 else 0
        val phase = when {
            pieces >= 26 && big >= 10 -> "开局"
            big <= 6 || pieces <= 14 -> "残局"
            else -> "中局"
        }
        return Profile(phase, pieces, big, n, caps, checks, inCheck, complexity)
    }

    /** baseMs=用户设定时长；baseDepth=depthFor(baseMs) 算出的本档目标深度。 */
    fun plan(
        fen: String,
        baseMs: Long,
        baseDepth: Int,
        useBook: Boolean = true,
        adaptive: Boolean = true
    ): ThinkPlan {
        val base = baseMs.coerceIn(600L, 12000L)
        val bd = baseDepth.coerceIn(10, 28)
        val pos = try {
            Position(fen)
        } catch (_: Throwable) {
            return ThinkPlan(base, bd, "按设置", "盘面解析失败，沿用设定用时/深度")
        }
        if (useBook) {
            val h = OpeningBook.lookup(pos)
            if (h != null) {
                return ThinkPlan(
                    searchMs = minOf(base, 1200L),
                    depth = bd,
                    label = "开局库",
                    reason = "开局库「${h.line}」第${h.ply}手 ${h.ucci} → 免搜索直接出招",
                    book = h
                )
            }
        }
        if (!adaptive) {
            return ThinkPlan(base, bd, "按设置", "自适应关闭：用户设定 ${base}ms / 深度$bd")
        }
        val p = profile(pos)
        // 初始局面红炮隔黑炮打黑马这类「合法但亏子」的远距吃法有 2 个，
        // 所以 2 个合法吃子不当作战术；至少 3 个吃法/被将/双重将军才升到满预算。
        val tactical = p.inCheck || p.checks >= 2 || p.captures >= 3
        val quiet = !tactical && p.checks == 0 && p.captures <= 1 && p.legalCount <= 42 && !p.inCheck
        val choice: Triple<Long, Int, String> = when {
            p.phase == "开局" && tactical -> Triple(base, (bd + 1).coerceAtMost(28), "开局战术")
            p.phase == "开局" -> Triple(round100(base * 60L / 100L), (bd - 1).coerceAtLeast(10), "开局探索")
            tactical -> Triple(base, (bd + 1).coerceAtMost(28), "${p.phase}战术")
            p.phase == "残局" && p.bigPieces <= 4 && p.captures == 0 && !p.inCheck ->
                Triple(round100(base * 65L / 100L), bd, "残局简明")
            quiet -> Triple(round100(base * 72L / 100L), bd, "${p.phase}平稳")
            p.phase == "残局" -> Triple(round100(base * 90L / 100L), (bd + 1).coerceAtMost(28), "残局精算")
            else -> Triple(round100(base * 90L / 100L), (bd + 1).coerceAtMost(28), "中局复杂")
        }
        val ms = choice.first
        val d = choice.second
        val label = choice.third
        val finalMs = ms.coerceIn(700L, base)
        val detail = "${p.phase}·${p.pieces}子/${p.bigPieces}大子 合法${p.legalCount} 吃${p.captures} 将${p.checks} " +
            "被将=${p.inCheck} 复杂度${p.complexity} → ${finalMs}ms/${base}ms 深度${d}/基准${bd}"
        return ThinkPlan(finalMs, d, label, detail)
    }
}
