package com.xq.assist

import android.content.Context
import xq.Pc
import xq.Position

/**
 * 「支招」：用户自己下棋时，一次点击完成 读盘 → 装局面 → 引擎算一手 → 推到浮窗正文。
 *
 * 和「自动」的区别：这里**绝不点棋盘**，只给建议，用户自己决定走不走。
 * 和主界面「求招」的区别：主界面求招算的是应用内那盘棋；这里算的是手机屏幕上真实的对局，
 * 所以要先无障碍截一帧、识别成 FEN。
 */
object Adviser {
    private const val TAG = "Adviser"

    @Volatile
    private var busy = false

    @Volatile
    private var busyAt = 0L

    /** 玩家永远在下方（JJ 的固定布局），帅/将位置更靠下的那一方就是我方 */
    fun mySide(pos: Position): Int {
        var redK = -1
        var blackK = -1
        for (sq in 0 until 90) {
            val p = pos.b[sq]
            if (p == 0 || Pc.type(p) != Pc.K) continue
            if (Pc.side(p) == Pc.RED) redK = sq else blackK = sq
        }
        val rk = if (redK >= 0) redK / 9 else -1
        val bk = if (blackK >= 0) blackK / 9 else 10
        return if (rk > bk) Pc.RED else Pc.BLACK
    }

    fun ask(ctx: Context?) {
        val now = System.currentTimeMillis()
        if (busy && now - busyAt < 12000L) {
            HintBus.plain("上一手还在算，稍等一下")
            return
        }
        if (AutoDriver.running) {
            HintBus.plain("自动下棋进行中，先关掉「自动」再求招")
            return
        }
        if (AutoTapService.current() == null) {
            HintBus.plain("无障碍没开，读不到棋盘")
            return
        }
        val c = ctx ?: AppCore.gc.appCtx
        if (c == null) {
            HintBus.plain("还没初始化，先打开一次象棋助手")
            return
        }
        val gc = AppCore.gc
        gc.appCtx = c
        busy = true
        busyAt = now
        HintBus.plain("正在读盘…")
        AutoReader.readOnce(TemplateStore.load(c)) { shot, detail ->
            if (shot == null) {
                busy = false
                LogFile.w(TAG, "读盘失败：$detail")
                HintBus.plain("读盘失败：$detail（对准棋盘再点一次）")
                return@readOnce
            }
            LogFile.w(TAG, "读到盘面 ${shot.fen} 低置信=${shot.low}")
            if (!AutoDriver.plausibleFen(shot.fen)) {
                busy = false
                LogFile.w(TAG, "盘面不合理：${shot.fen}")
                HintBus.plain("盘面没读准，再点一次「求招」")
                return@readOnce
            }
            val pos = Position(shot.fen)
            pos.side = AutoDriver.sideOf(shot.grid)
            gc.loadFen(shot.fen, shot.low)
            gc.pos.side = pos.side
            // 粘性网格：这次读对了，自动下棋接下来可以直接复用，省一次定位
            AutoReader.stickyGrid = shot.grid.xs + shot.grid.ys
            busy = false
            LogFile.w(TAG, "开始算招，我方=${if (pos.side == Pc.RED) "红" else "黑"}")
            gc.compute(AppCore.scope)
        }
    }
}
