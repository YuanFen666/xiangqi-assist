package com.xq.assist

import android.content.Context
import xq.Pc
import xq.Position

/**
 * 「算分」：只算当前局面谁占优，不出招、不点屏幕。
 *
 * 和「求招」的区别：
 *   - 求招（Adviser）要的是「该走哪步」，结果进浮窗正文，**不写评分**；
 *   - 算分要的是「谁占优」，结果进浮窗顶上那行常驻评分 + 正文里最好的三步各自的分数。
 *
 * 为什么要单独做一个按钮：自动下棋时评分是顺带出来的（零额外开销），
 * 但用户只想想看局面、不想让它动子时，原来只能开「自动」再马上关掉，
 * 或者切回应用里点算分 —— 浮窗上根本没有入口。
 *
 * 分数一律换算成红方视角（正 = 红方好），和 EvalBus 一致。
 */
object Scorer {

    private const val TAG = "Scorer"

    @Volatile
    var running: Boolean = false
        private set

    /**
     * 盘面 FEN → 完整 FEN（补上走子方和计数）。
     *
     * 必须补：BoardVision 读出来的 fen 只有 10 行盘面，没有走子方。直接喂给 Pikafish 会被判
     * 「Invalid FEN. Unexpected end of stream.」，**而且 Pikafish 进程会当场退出**，下次要重新
     * 加载 50MB NNUE（1~3 秒）。2026-12-06 实测踩过。
     *
     * @param fen 盘面（带或不带走子方都行）
     * @param redToMove 走子方是不是红方；不知道就传 true（开局归红走）
     */
    fun fullFen(fen: String, redToMove: Boolean): String {
        val b = fen.trim()
        if (b.contains(' ')) return b
        return b + " " + (if (redToMove) "w" else "b") + " - - 0 1"
    }

    /**
     * @param fen 已经读好的盘面（带或不带走子方都行，不带会按 redToMove 补全）
     * @param redToMove fen 里没有走子方时用它
     * @param onDone 主线程回调，参数是给用户看的一段文字（失败时是原因）
     */
    fun score(ctx: Context, fenIn: String, redToMove: Boolean = true, onDone: (String) -> Unit) {
        if (running) { onDone("正在算分…"); return }
        running = true
        HintBus.plain("正在算分…")
        val fen = fullFen(fenIn, redToMove)
        Thread {
            var msg = ""
            try {
                val pos = Position(fen)
                // 算分原来直接把刚抓到的一帧喂给 Pikafish：残影/弹层/刚标定完的中间帧可能是
                // 33 个子的非法盘面，Pikafish 会当场退出（日志：Invalid FEN. More than 32 pieces），
                // 紧接着「自动」的第一次真搜只能拿到死进程，界面变成自研引擎。先校验，非法帧不送引擎。
                val bad = AutoDriver.strictIllegalFen(fen)
                    ?: if (!AutoDriver.plausibleFen(fen)) "盘面解析失败" else null
                if (bad != null) {
                    msg = "算分跳过：盘面还没认稳（$bad），等画面稳定再点"
                    LogFile.w(TAG, "算分跳过：盘面不合法（$bad） fen=$fen")
                } else {
                    val sign = if (pos.side == Pc.RED) 1 else -1
                    val ms = AutoDriver.thinkMs
                    val want = AutoDriver.depthFor(ms)
                    val list = runCatching {
                        PikafishHost.analyzeMulti(ctx, fen, ms, want, 3)
                    }.getOrNull()
                    if (list.isNullOrEmpty()) {
                        // 不再悄悄退回自研 d5：那个残局搜索深度很浅，分数和「自研引擎」字样还会盖掉
                        // 自动下棋的 Pikafish 评分，用户看到的就是「点算分再点自动变成自研引擎」。
                        msg = "算分失败：Pikafish 没有返回结果，请再点一次"
                        LogFile.w(TAG, "算分失败：Pikafish 未返回结果 fen=$fen")
                    } else {
                        val lines = ArrayList<String>()
                        var bestRed = 0
                        var bestMate: Int? = null
                        var bestDepth = 0
                        list.forEachIndexed { i, inf ->
                            val m = runCatching { xq.Notation.parseUcci(pos, inf.bestMove) }.getOrNull() ?: 0
                            if (m == 0) return@forEachIndexed
                            val mateRed = inf.mateIn?.let { it * sign }
                            val red = when {
                                mateRed != null -> (if (mateRed > 0) 1 else -1) * (xq.Engine.MATE - kotlin.math.abs(mateRed))
                                else -> (inf.scoreCp ?: 0) * sign
                            }
                            if (i == 0) { bestRed = red; bestMate = mateRed; bestDepth = inf.depth }
                            val cn = runCatching { xq.Notation.move(pos, m) }.getOrDefault(inf.bestMove)
                            val sc = when {
                                mateRed != null && mateRed > 0 -> "红方 ${mateRed} 步杀"
                                mateRed != null && mateRed < 0 -> "黑方 ${-mateRed} 步杀"
                                // 用户 2026-12-19 要求照 JJ 分析面板的写法：只报「红优多少分 / 黑优多少分」。
                                else -> xq.EvalText.advantageText(red)
                            }
                            lines.add("${i + 1}. $cn　$sc　d${inf.depth}")
                        }
                        if (bestDepth > 0) EvalBus.put(bestRed, bestMate, bestDepth, "算分")
                        msg = (if (lines.isEmpty()) "没拿到候选着法" else lines.joinToString("\n")) +
                            "\n用时 ${list[0].elapsedMs}ms"
                        LogFile.w(
                            TAG,
                            "算分 fen=$fen 红方视角=$bestRed 杀=$bestMate d=$bestDepth 候选=${lines.size} 用时=${list[0].elapsedMs}ms"
                        )
                    }
                }
            } catch (t: Throwable) {
                msg = "算分失败：${t.message}"
                LogFile.w(TAG, "算分异常 $msg")
            } finally {
                running = false
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post { onDone(msg) }
        }.start()
    }
}
