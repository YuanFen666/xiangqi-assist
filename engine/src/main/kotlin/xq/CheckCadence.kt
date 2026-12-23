package xq

/**
 * 命中预判/局面缓存时的「连续将军复审」规则。
 *
 * 引擎搜索没有完整对局历史，单次搜索可能把连续将军估得偏高；连续将两三手既浪费
 * 对手时间，也容易滑向长将判负。已经连续将军两手后，第三手如果仍只是将军而不是
 * 绝杀，就要求调用方对当前局面做一次多候选复审：只在评分与首选接近、且通过规则
 * 与安全审查的非将军候选中择优；明显更差或本身就是杀棋时，不拿棋力换省时间。
 */
object CheckCadence {
    /** 已经连续将军几手后开始复审下一手。 */
    const val REVIEW_AFTER_CHECKS = 2
    /** 备选允许比首选低多少 centipawn；超过就保留首选，不为了避开将军而送分。 */
    const val NEAR_BEST_CP = 40

    /** 这一手是否值得为「别再连续将军」多查几个候选。 */
    fun needsAlternative(previousChecks: Int, givesCheck: Boolean, givesMate: Boolean): Boolean =
        previousChecks >= REVIEW_AFTER_CHECKS && givesCheck && !givesMate

    /**
     * 多候选里某个备选是否够格换掉首选。
     * mateIn 以我方（走子方）视角为正，负值表示我方被杀。
     */
    fun allowsAlternative(
        topCp: Int?, topMateIn: Int?,
        altCp: Int?, altMateIn: Int?
    ): Boolean {
        // 备选自己能杀：无条件优于任何非杀首选。
        if (altMateIn != null && altMateIn > 0) return true
        // 首选已经是必胜杀棋：不换。
        if (topMateIn != null && topMateIn > 0) return false
        // 首选显示我方被杀：任何有评分的保命备选都值得看（调用方还会做安全审查）。
        if (topMateIn != null && topMateIn < 0) return altCp != null || (altMateIn != null && altMateIn >= 0)
        if (topCp == null || altCp == null) return false
        return topCp - altCp <= NEAR_BEST_CP
    }
}
