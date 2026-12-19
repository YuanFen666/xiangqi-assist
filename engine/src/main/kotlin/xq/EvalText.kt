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
     * 简洁的优劣分：和 JJ 分析面板同一口径，直接把引擎红方视角的厘兵分写成
     * 「红优31分 / 黑优31分」。正数红方好，负数黑方好，0 说均势。
     * 杀棋不走这里，仍由调用方显示「红方 N 步杀 / 黑方 N 步杀」。
     */
    fun advantageText(redCp: Int): String = when {
        redCp > 0 -> "红优${redCp}分"
        redCp < 0 -> "黑优${-redCp}分"
        else -> "均势"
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
        val v = redCp / 100.0
        val s = (if (redCp >= 0) "+" else "") + String.format(java.util.Locale.US, "%.2f", v)
        val side = if (redCp >= 0) "红方" else "黑方"
        return when {
            abs(redCp) < 5 -> s + " ≈两方相当"
            // 一方只有 5 个兵，说「多 20 个兵」是胡话。到了一车以上的分数（胜率 >95%），
            // 数字已经没意义了，直接给结论。
            abs(redCp) >= 800 -> s + " ≈" + side + "胜势已定"
            else -> s + " ≈" + side + "多" + String.format(java.util.Locale.US, "%.1f", abs(v)) + "兵"
        }
    }

    /**
     * 浮窗那一行评分：用户 2026-12-19 要求跟 JJ 一样直接说「红优多少分 / 黑优多少分」，
     * 不再把胜率、定性词、约多几兵全塞在标题行里。深度和来源跟在后面，太长时先截尾巴。
     *
     * 例：`红优31分　d18算分` / `黑优120分　d16真搜` / `红方 3 步杀　d20真搜`
     */
    fun panelLine(redCp: Int, mateRed: Int?, depth: Int, src: String): String {
        val head = if (mateRed != null && mateRed != 0) {
            if (mateRed > 0) "红方 " + mateRed + " 步杀" else "黑方 " + (-mateRed) + " 步杀"
        } else {
            advantageText(redCp)
        }
        val meta = (if (depth > 0) "d" + depth else "") + src
        return if (meta.isEmpty()) head else head + "　" + meta
    }
}
