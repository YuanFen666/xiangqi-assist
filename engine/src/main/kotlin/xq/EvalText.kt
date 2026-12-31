package xq

import kotlin.math.abs

/**
 * 引擎评分 → 人话。**全工程只有这一处算胜率和定性词**。
 *
 * 以前 `EvalBus`（浮窗那一行）和 `MainActivity`（应用内评分面板）各自抄了一份 `winRate`，
 * 口径要改就得改两处，漏一处就出现「浮窗说 51%、应用里说 52%」。现在统一走这里。
 *
 * 分数一律是**红方视角**（正 = 红方好），单位是「厘兵」，100 = 一个兵。
 */
object EvalText {

    /** Stockfish 那套 logistic 近似的斜率。cp 截到 ±2000，±2000 以外按必胜/必败。 */
    const val WDL_K = 0.00368208

    /** 评分封顶：普通评分夹在 ±9999 分，杀棋固定为胜方 +9999 / 负方 -9999（绝杀最高）。 */
    const val MAX_SCORE = 9999

    /**
     * 把红方视角评分归一化到 [-9999, 9999]。
     *
     * - 有杀（mateRed 非 0）：不看引擎原始 cp / 自研的 MATE-ply，直接给杀方 ±9999；
     * - 普通评分：超过 ±9999 的夹到边界，避免界面出现「黑优30000分」「红优10005分」。
     *
     * 只用于**展示/评分总线**；引擎搜索、置换表、缓存里仍保留原始分，别拿归一化后的分去判杀。
     */
    fun normalizeScore(redCp: Int, mateRed: Int?): Int {
        if (mateRed != null && mateRed != 0) return if (mateRed > 0) MAX_SCORE else -MAX_SCORE
        return redCp.coerceIn(-MAX_SCORE, MAX_SCORE)
    }

    /**
     * 把 Pikafish 的「厘兵」原始分换算成接近 JJ 官方局势分的口径（红方视角，正=红优）。
     *
     * 2026-12-22 逐帧对照用户提供的官方软件录屏（官方上方评分栏 vs 旧版浮窗的 Pikafish 分）：
     *   9→9、49→29、89→31、200→76、218→87、235→101、236→92、249→107、268→117、299→124、577→194。
     * 官方不是线性等于引擎厘兵：中盘同样局面引擎给两三百，官方只给七十到一百多。
     * 用单调饱和曲线 520·|cp|/(1000+|cp|) 最小二乘拟合，上述样本均方根误差约 6.5 分，
     * 最大偏差约 11 分（官方自身还含子力位置修正，无法从引擎分精确反推）。
     * 普通分先按 ±9999 封顶再换算，换算后同样夹到 ±9999；杀棋不经过这里，
     * 由 [normalizeScore]/[scoreLabel] 固定给胜方 9999（绝杀最高）。
     */
    fun officialScore(redCp: Int): Int {
        val raw = redCp.coerceIn(-MAX_SCORE, MAX_SCORE)
        if (raw == 0) return 0
        val a = abs(raw).toDouble()
        val mag = Math.round(520.0 * a / (1000.0 + a)).toInt().coerceIn(0, MAX_SCORE)
        return if (raw > 0) mag else -mag
    }

    /**
     * 红方胜率 0~100，**带小数**。
     *
     * 以前返回整数百分比，均势附近完全看不出差别：+0.20 和 +0.60 都显示 51%，
     * 实际差 3 个百分点 —— 用户 15:37 原话「胜率我看得懂（感觉胜率不够精细）」。
     */
    fun winRate(redCp: Int): Double {
        val cp = redCp.coerceIn(-2000, 2000)
        return 100.0 / (1.0 + Math.exp(-WDL_K * cp))
    }

    /** 「51.8%」这种带一位小数的写法 */
    fun winRateText(redCp: Int): String =
        String.format(java.util.Locale.US, "%.1f%%", winRate(redCp))

    /**
     * 定性词。阈值对应的胜率：30→52.8%  100→59.2%  250→71.5%  600→90.1%。
     * 30 这一档是特意加的 —— 整数胜率下 +0.20 看着和 0 一样，但 52.8% 已经是先手方实打实的便宜。
     */
    fun verdict(redCp: Int): String {
        val a = abs(redCp)
        val side = if (redCp >= 0) "红方" else "黑方"
        return when {
            a < 30 -> "均势"
            a < 100 -> side + "稍优"
            a < 250 -> side + "占优"
            a < 600 -> side + "大优"
            else -> side + "胜势"
        }
    }

    /**
     * 简洁的优劣分：输入是引擎红方视角的原始厘兵分，先经 [officialScore] 换算成
     * 接近 JJ 官方口径的「红优31分 / 黑优31分」。正数红方好，负数黑方好，0 说均势。
     * 杀棋的 9999 分由 [scoreLabel] 按 mateRed 固定给出，不要用本函数显示杀棋。
     */
    fun advantageText(redCp: Int): String {
        val v = officialScore(redCp)
        return when {
            v > 0 -> "红优${v}分"
            v < 0 -> "黑优${-v}分"
            else -> "均势"
        }
    }

    /**
     * 评分 + 杀棋步数，给所有「红优/黑优」位置统一用：
     * - 普通局面：`红优31分` / `黑优120分` / `均势`
     * - 杀棋：`红优9999分·3步杀` / `黑优9999分·1步杀`（绝杀固定最高分 9999，同时保留几步杀）
     */
    fun scoreLabel(redCp: Int, mateRed: Int?): String {
        if (mateRed != null && mateRed != 0) {
            val side = if (mateRed > 0) "红优" else "黑优"
            return "${side}${MAX_SCORE}分·${abs(mateRed)}步杀"
        }
        return advantageText(redCp)
    }

    /**
     * 「加减分」翻译成人话。
     *
     * 引擎分数单位是厘兵（100 = 一个兵），用户 15:37 原话「算出来加减分我看不懂」——
     * 所以换算成「红方多 0.2 兵」这种看得懂的说法。
     *
     * ⚠ 这是**评估值**不是实际子力差：开局 +0.20 是位置好，不是真的多兵。所以带「≈」。
     * 接近 0 时直接说「两方相当」，避免出现「红方多 0.0 兵」这种废话。
     */
    fun scoreText(redCp: Int): String {
        val cp = redCp.coerceIn(-MAX_SCORE, MAX_SCORE)
        val v = cp / 100.0
        val s = (if (cp >= 0) "+" else "") + String.format(java.util.Locale.US, "%.2f", v)
        val side = if (cp >= 0) "红方" else "黑方"
        return when {
            abs(cp) < 5 -> s + " ≈两方相当"
            // 一方只有 5 个兵，说「多 20 个兵」是胡话。到了一车以上的分数（胜率 >95%），
            // 数字已经没意义了，直接给结论。
            abs(cp) >= 800 -> s + " ≈" + side + "胜势已定"
            else -> s + " ≈" + side + "多" + String.format(java.util.Locale.US, "%.1f", abs(v)) + "兵"
        }
    }

    /**
     * 引擎原始结论（**走子方视角**的 scoreCp / mateIn，见 [MateSteps]）→ 浮窗/时间线那一行文案。
     * sgn：走子方是红方 +1，黑方 -1。返回 null 表示引擎没给任何分数（调用方显示「无评分」）。
     *
     * 0.3.83 杀棋步数显示的唯一规则：**只有 depth >= 2|N|-1 的 mate 才显示「N步杀」**。
     * 浅层 mate N 多是置换表里取回的旧结论（0.3.82 真机：杀15@d1、杀9@d13、杀8@d10、杀4@d9…，
     * 随 TT 命中来回跳），一律不报步数，只按胜势分显示「红优473分/黑优473分」；
     * 证明过的杀照旧「黑优9999分·N步杀」。UCI mate N 是走子方 N 步杀 = 2N-1 ply，
     * 双方向各走一着后同一个杀显示 N-1（见 [MateSteps.afterFullMove]）。
     */
    fun enginePanelLine(scoreCp: Int?, mateIn: Int?, depth: Int, sgn: Int, src: String): String? {
        val provenMate = mateIn?.takeIf { MateSteps.proven(it, depth) }
        return when {
            provenMate != null -> panelLine(0, provenMate * sgn, depth, src)
            scoreCp != null -> panelLine(scoreCp * sgn, null, depth, src)
            mateIn != null -> panelLine(9999 * sgn * (if (mateIn > 0) 1 else -1), null, depth, src)
            else -> null
        }
    }

    /**
     * 浮窗那一行评分：用户 2026-12-19 要求跟 JJ 一样直接说「红优多少分 / 黑优多少分」，
     * 不再把胜率、定性词、约多几兵全塞在标题行里。深度和来源跟在后面，太长时先截尾巴。
     *
     * 例：`红优31分　d18算分` / `黑优120分　d16真搜` / `红优9999分·3步杀　d20算分`
     */
    fun panelLine(redCp: Int, mateRed: Int?, depth: Int, src: String): String {
        val head = scoreLabel(redCp, mateRed)
        val meta = (if (depth > 0) "d" + depth else "") + src
        return if (meta.isEmpty()) head else head + "　" + meta
    }
}
