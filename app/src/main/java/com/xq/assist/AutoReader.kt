package com.xq.assist

import android.graphics.Bitmap
import xq.vision.BoardVision

/**
 * 免授权的读盘闭环：无障碍抓屏 → 位图转 ARGB 数组 → BoardVision 识别。
 *
 * 之所以不用 MediaProjection：它每次装包都要重新授权，且 ColorOS 会静默拦截；
 * 无障碍截图只需要一次「无障碍服务」授权，长期有效。
 */
object AutoReader {

    data class Shot(val fen: String, val low: Int, val w: Int, val h: Int)

    @Volatile
    private var busy = false

    /** 抓一帧并识别；回调在任意线程，调用方自己切主线程 */
    fun readOnce(tpl: List<BoardVision.Template>, onResult: (Shot?, String) -> Unit) {
        if (busy) { onResult(null, "正在读"); return }
        val svc = AutoTapService.current()
        if (svc == null) { onResult(null, "无障碍服务未开启"); return }
        busy = true
        // 浮窗会盖住棋盘顶部：先藏起来，等一帧再抓
        android.util.Log.i("AutoTap", "读屏开始，隐藏浮窗")
        FloatHost.pause()
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
        svc.shoot { bmp ->
            try {
                if (bmp == null) { onResult(null, "抓屏失败"); return@shoot }
                val w = bmp.width
                val h = bmp.height
                val px = IntArray(w * h)
                bmp.getPixels(px, 0, w, 0, 0, w, h)
                bmp.recycle()
                val res = BoardVision.read(px, w, h, tpl)
                if (res == null) onResult(null, "没找到棋盘")
                else onResult(Shot(res.fen, res.lowConfidence, w, h), "ok")
            } catch (e: Exception) {
                onResult(null, "识别异常：${e.message}")
            } finally {
                busy = false
                android.util.Log.i("AutoTap", "读屏结束，恢复浮窗")
                FloatHost.resume()
            }
        }
        }, 120L)
        // 兜底：万一截图回调没回来，4 秒后也把浮窗放出来
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ FloatHost.resume() }, 4000L)
    }
}
