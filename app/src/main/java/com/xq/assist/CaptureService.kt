package com.xq.assist

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import xq.vision.BoardGrid

/**
 * 屏幕抓取服务：用 MediaProjection 取一帧，交给 JjVision（xq.vision.jj.JjEngine）认盘。
 * 结果通过 [Listener] 回传（主线程）。
 */
class CaptureService : Service() {

    interface Listener {
        fun onFen(fen: String?, lowConfidence: Int, detail: String)
    }

    companion object {
        var listener: Listener? = null
        /** 连续读屏：不停 VirtualDisplay，每 1 秒处理一帧，盘面变了才回调 */
        var continuous = false
        /** 最近一次识别出的网格（屏幕列行 + flipped） */
        var lastGrid: BoardGrid? = null
        var lastFen: String? = null
        const val CH_ID = "xq_capture"
        const val NOTI_ID = 41
        private const val LOWCONF = 0.55f

        /** 从授权结果发起一次抓帧 */
        fun grab(ctx: Context, resultCode: Int, data: Intent) {
            val i = Intent(ctx, CaptureService::class.java)
                .putExtra("code", resultCode)
                .putExtra("data", data)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i)
            else ctx.startService(i)
        }
    }

    private var projection: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var lastTs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTI_ID, buildNotification(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTI_ID, buildNotification())
        }
        val code = intent?.getIntExtra("code", 0) ?: 0
        val data = intent?.getParcelableExtra<Intent>("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mpm.getMediaProjection(code, data)
        val dm = resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        val dpi = dm.densityDpi
        reader = ImageReader.newInstance(w, h, android.graphics.PixelFormat.RGBA_8888, 2)
        vd = projection?.createVirtualDisplay("xq", w, h, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, null)
        reader!!.setOnImageAvailableListener({ r -> onFrame(r) }, Handler(Looper.getMainLooper()))
        return START_NOT_STICKY
    }

    private fun onFrame(r: ImageReader) {
        val img: Image? = try { r.acquireLatestImage() } catch (e: Exception) { null }
        if (img == null) return
        val now = System.currentTimeMillis()
        if (now - lastTs < 1000) { img.close(); return }
        lastTs = now
        try {
            val plane = img.planes[0]
            val w = img.width
            val h = img.height
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val buf = plane.buffer
            val argb = IntArray(w * h)
            val row = ByteArray(rowStride)
            for (y in 0 until h) {
                buf.position(y * rowStride)
                buf.get(row, 0, minOf(rowStride, buf.remaining()))
                var x = 0
                var i = 0
                while (x < w) {
                    val b = row[i].toInt() and 0xFF
                    val g = row[i + 1].toInt() and 0xFF
                    val rr = row[i + 2].toInt() and 0xFF
                    argb[y * w + x] = (0xFF shl 24) or (rr shl 16) or (g shl 8) or b
                    x++; i += pixelStride
                }
            }
            val res = JjVision.read(this, argb, w, h, false)
            val ok = res.recognized && res.engineFen.isNotBlank()
            if (ok) {
                val g = JjVision.gridFromCorners(JjVision.flipped())
                lastGrid = g
                val fen = res.engineFen
                val changed = fen != lastFen
                lastFen = fen
                if (changed || !continuous) {
                    val low = res.conf90?.count { it < LOWCONF } ?: 0
                    listener?.onFen(fen, low,
                        "网格 ${g.xs[0]}..${g.xs[8]} / ${g.ys[0]}..${g.ys[9]}")
                }
            } else {
                val hadFen = lastFen != null
                lastGrid = null
                lastFen = null
                if (hadFen || !continuous) {
                    val why = if (!JjVision.hasCorners()) "未标定角点，请先点标定" else "没找到棋盘"
                    listener?.onFen(null, -1, why)
                }
            }
        } catch (e: Exception) {
            listener?.onFen(null, -1, "识别出错: ${e.message}")
        } finally {
            img.close()
            if (!continuous) {
                cleanup()
                stopSelf()
            }
        }
    }

    private fun cleanup() {
        try { vd?.release() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        vd = null; reader = null; projection = null
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CH_ID) == null) {
                nm.createNotificationChannel(NotificationChannel(CH_ID, "读屏", NotificationManager.IMPORTANCE_LOW))
            }
        }
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            Notification.Builder(this, CH_ID) else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setContentTitle("象棋助手正在读屏").setSmallIcon(android.R.drawable.ic_menu_view).build()
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }
}
