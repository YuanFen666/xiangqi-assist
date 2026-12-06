package com.xq.assist

import java.util.Locale

/**
 * 局面评分总线。
 *
 * 自动下棋每一步的引擎结果、以及「算分」按钮的结果都往这里写，浮窗上常驻一行评分，
 * 用户不用切回应用就能看到当前局面谁占优。
 *
 * 分数统一换算成**红方视角**（正 = 红方好）；杀棋用「红方 N 步杀 / 黑方 N 步杀」。
 *
 * 写这里而不是各自显示的原因：自动下棋时引擎本来就算了评分（预判命中、局面缓存、真搜都有），
 * 直接拿来显示是**零额外开销**；要是另外再跑一次「算分」，每步要多等一整个档位的时间。
 */
object EvalBus {

    /** 胜率：把分数（厘兵）映射成 0~100 的红方胜率估计，±2000 以外按必胜/必败处理 */
    fun winRate(redCp: Int): Int {
        val cp = redCp.coerceIn(-2000, 2000)
        return Math.round(100.0 / (1.0 + Math.exp(-0.00368208 * cp))).toInt()
    }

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
        this.redCp = redCp
        this.mateRed = mateRed
        this.depth = depth
        this.src = src
        this.has = true
        this.text = body(redCp, mateRed) + "  d" + depth + " " + src
        listener?.invoke(text, redCp, mateRed)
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
        if (mateRed != null && mateRed != 0) {
            return if (mateRed > 0) "红方 " + mateRed + " 步杀" else "黑方 " + (-mateRed) + " 步杀"
        }
        val v = redCp / 100.0
        val s = (if (redCp >= 0) "+" else "") + String.format(Locale.US, "%.2f", v)
        return "红方 " + s + "  胜率 " + winRate(redCp) + "%"
    }
}
