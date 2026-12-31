package com.xq.assist

import java.util.Locale

/**
 * 局面评分总线。
 *
 * 自动下棋每一步的引擎结果、以及「算分」按钮的结果都往这里写，浮窗上常驻一行评分，
 * 用户不用切回应用就能看到当前局面谁占优。
 *
 * 分数统一换算成**红方视角**（正 = 红方好），入总线时统一夹到 ±9999；
 * 杀棋固定为胜方 ±9999，同时显示几步杀（如「黑优9999分·1步杀」）。
 *
 * 写这里而不是各自显示的原因：自动下棋时引擎本来就算了评分（预判命中、局面缓存、真搜都有），
 * 直接拿来显示是**零额外开销**；要是另外再跑一次「算分」，每步要多等一整个档位的时间。
 */
object EvalBus {

    /**
     * 胜率 / 定性词 / 分数换算全部走 [xq.EvalText] —— 全工程只此一处实现。
     * 以前这里和 MainActivity 各抄了一份 winRate，改口径要改两处。
     */
    fun winRate(redCp: Int): Double = xq.EvalText.winRate(redCp)

    @Volatile
    var redCp: Int = 0
        private set
    @Volatile
    var mateRed: Int? = null
        private set
    @Volatile
    var depth: Int = 0
        private set
    @Volatile
    var src: String = ""
        private set
    /** 有没有真实数据（刚启动时是空的） */
    @Volatile
    var has: Boolean = false
        private set

    /** 给浮窗显示的一行字 */
    @Volatile
    var text: String = "评分：—"
        private set

    /**
     * 浮窗注册监听；注册时立刻回放一次当前值，这样浮窗一建出来就能显示上一步的评分。
     */
    @Volatile
    var listener: ((String, Int, Int?) -> Unit)? = null
        set(v) {
            field = v
            v?.invoke(text, redCp, mateRed)
        }

    fun put(redCp: Int, mateRed: Int?, depth: Int, src: String) {
        // 统一在这里归一化：无论来自自动、算分、帮我下还是自研兜底，界面拿到的都只有 ±9999。
        val norm = xq.EvalText.normalizeScore(redCp, mateRed)
        this.redCp = norm
        this.mateRed = mateRed
        this.depth = depth
        this.src = src
        this.has = true
        // depth/src 已经写进字段了，body() 里的 panelLine 自己会取，不再在外面拼一遍。
        this.text = body(norm, mateRed)
        listener?.invoke(text, norm, mateRed)
    }

    /**
     * 把引擎（走子方视角）的 score/mate 写进总线，sgn = 走子方是不是红方（红 +1 / 黑 -1）。
     *
     * 0.3.83：mate 只有在 `depth >= 2|N|-1` 时才算被证明（见 xq.MateSteps）。未证明的杀棋
     * 只按「胜势分」显示（红优/黑优473分），**不显示步数**——否则浅层置换表取回的 mate N
     * 会让浮窗与时间线来回跳（0.3.82 真机：15→16→9→8→…→4→12→10→7）。证明过的杀照旧
     * 显示「黑优9999分·N步杀」。这是显示层唯一入口，调用方不要自己再拼 mate 文案。
     */
    fun putEngine(scoreCp: Int?, mateIn: Int?, depth: Int, sgn: Int, src: String) {
        // 文案与判据统一在 xq.EvalText.enginePanelLine（可在 JVM 上单测）；这里只负责写状态。
        if (xq.EvalText.enginePanelLine(scoreCp, mateIn, depth, sgn, src) == null) {
            putUnknown(src)
            return
        }
        val provenMate = mateIn?.takeIf { xq.MateSteps.proven(it, depth) }
        when {
            provenMate != null -> put(0, provenMate * sgn, depth, src)
            scoreCp != null -> put(scoreCp * sgn, null, depth, src)
            else -> put(9999 * sgn * (if (mateIn!! > 0) 1 else -1), null, depth, src)
        }
    }

    /** 引擎只给了着法、没给分数（比如棋谱开局库里的老条目）：不能假装是均势 */
    fun putUnknown(src: String) {
        this.redCp = 0
        this.mateRed = null
        this.depth = 0
        this.src = src
        this.has = true
        this.text = "评分：—（" + src + " 无评分）"
        listener?.invoke(text, 0, null)
    }

    fun clear() {
        this.redCp = 0
        this.mateRed = null
        this.depth = 0
        this.src = ""
        this.has = false
        this.text = "评分：—"
        listener?.invoke(text, 0, null)
    }

    private fun body(redCp: Int, mateRed: Int?): String {
        // 普通局面显示「红优/黑优多少分」，杀棋显示「红优/黑优9999分·N步杀」，
        // 后面跟深度+来源。写法收在 EvalText.panelLine 里，免得浮窗和别处各拼各的。
        return xq.EvalText.panelLine(redCp, mateRed, depth, src)
    }
}
