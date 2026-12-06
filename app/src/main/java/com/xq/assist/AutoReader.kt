package com.xq.assist

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import xq.vision.BoardVision

/**
 * 免授权的读盘闭环：无障碍抓屏 → 位图转 ARGB 数组 → BoardVision 识别。
 *
 * 之所以不用 MediaProjection：它每次装包都要重新授权，且 ColorOS 会静默拦截；
 * 无障碍截图只需要一次「无障碍服务」授权，长期有效。
 *
 * 截图回调实测会**彻底不回来**（ColorOS 的 takeScreenshot 偶发吞掉回调），
 * 所以这里做了两道超时：4 秒没回结果就当成失败交给调用方重试，并强制恢复浮窗。
 * 没有这道兜底，一次丢帧就能让整局永久停摆（踩过两次）。
 */
object AutoReader {

    /** 识别专用线程（一次只跑一个，避免抢 CPU） */
    private val recExec = java.util.concurrent.Executors.newSingleThreadExecutor()

    data class Shot(val fen: String, val low: Int, val w: Int, val h: Int, val grid: BoardVision.Grid)

    @Volatile
    private var busy = false

    @Volatile
    private var busyAt = 0L

    /**
     * 只要一张原始截图（不做识别）。用来「找按钮」——结算界面的「再来一局」在不同结果下
     * 上下差 80 多像素，写死坐标必然翻车，改成按颜色找那块绿色胶囊。
     */
    fun grabBitmap(onDone: (Bitmap?) -> Unit) {
        val svc = AutoTapService.current() ?: run { onDone(null); return }
        FloatHost.pause()
        val h = Handler(Looper.getMainLooper())
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        fun fin(b: Bitmap?) {
            if (!done.compareAndSet(false, true)) return
            FloatHost.resume()
            onDone(b)
        }
        h.postDelayed({ if (!done.get()) fin(null) }, 9000L)
        h.postDelayed({ svc.shoot { bmp -> fin(bmp) } }, 120L)
    }

    /** 上一帧读对时的网格（xs+ys 拼起来），下一帧优先用它，避免投影定位在残局盘面上跑偏 */
    @Volatile var stickyGrid: IntArray? = null

    /** 已经在读屏的时长（毫秒），没在读返回 0；给看门狗用 */
    fun stuckMs(): Long = if (busy) System.currentTimeMillis() - busyAt else 0L

    /** 强制放行：截图回调彻底不回来时用，避免整局停摆 */
    fun forceRelease() {
        busy = false
        FloatHost.resume()
    }

    /** 抓一帧并识别；回调只会在主线程调用一次（成功、失败、超时三选一） */
    fun readOnce(tpl: List<BoardVision.Template>, onResult: (Shot?, String) -> Unit) {
        // busy 卡死兜底：上一轮卡住超过 6 秒直接放行
        if (busy && System.currentTimeMillis() - busyAt > 11000L) {
            busy = false
            LogFile.w("AutoTap", "读屏卡死 11 秒，强制放行")
        }
        if (busy) { onResult(null, "正在读"); return }
        val svc = AutoTapService.current()
        if (svc == null) { onResult(null, "无障碍服务未开启"); return }

        busy = true
        busyAt = System.currentTimeMillis()
        val h = Handler(Looper.getMainLooper())
        val done = java.util.concurrent.atomic.AtomicBoolean(false)

        fun finish(shot: Shot?, detail: String) {
            if (!done.compareAndSet(false, true)) return
            busy = false
            LogFile.w("AutoTap", "读屏结束（$detail），恢复浮窗")
            // 记下棋盘范围：浮窗只要不压在这块区域上，抓屏时就不用藏，浮窗也就不会闪
            if (shot != null) {
                val g = shot.grid
                try {
                    FloatHost.boardRect = android.graphics.Rect(
                        g.xs[0] - 40, g.ys[0] - 40, g.xs[8] + 40, g.ys[9] + 40
                    )
                } catch (e: Throwable) {
                }
            }
            FloatHost.resume()
            onResult(shot, detail)
        }

        LogFile.w("AutoTap", "读屏开始")
        FloatHost.pause()

        // 超时兜底：4 秒没结果就报失败，让调用方重来
        h.postDelayed({
            if (!done.get()) {
                LogFile.w("AutoTap", "读屏超时 9 秒，放弃本帧")
                finish(null, "抓屏超时")
            }
        }, 9000L)

        h.postDelayed({
            svc.shoot { bmp ->
                if (bmp == null) { finish(null, "抓屏失败"); return@shoot }
                val w = bmp.width
                val hh = bmp.height
                val px = IntArray(w * hh)
                bmp.getPixels(px, 0, w, 0, 0, w, hh)
                bmp.recycle()
                // 识别要 1~1.5 秒，放主线程会把界面和超时计时器一起冻住
                recExec.execute {
                    val t1 = System.currentTimeMillis()
                    LogFile.w("AutoTap", "识别开始 ${w}x$hh")
                    val shot = try {
                        val res = BoardVision.read(px, w, hh, tpl, stickyGrid)
                        if (res == null) null else Shot(res.fen, res.lowConfidence, w, hh, res.grid)
                    } catch (e: Throwable) {
                        LogFile.w("AutoTap", "识别异常：${e.message}")
                        null
                    }
                    LogFile.w("AutoTap", "识别结束 ${System.currentTimeMillis() - t1}ms  ${xq.vision.BoardVision.lastPhases}")
                    h.post { if (shot == null) finish(null, "没找到棋盘") else finish(shot, "ok") }
                }
            }
        }, 120L)
    }
}
