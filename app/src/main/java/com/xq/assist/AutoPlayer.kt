package com.xq.assist

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.PointF
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import xq.vision.BoardVision
import kotlin.random.Random

/**
 * 无障碍点击服务。
 *
 * 普通 App 想把触摸注入到别的 App（JJ 象棋）里需要 INJECT_EVENTS，那是系统权限，拿不到；
 * 无障碍服务的 dispatchGesture 是唯一一条不需要 root 的官方正路。
 *
 * 注意：dispatchGesture 用的是**屏幕坐标**（物理像素），和 MediaProjection 抓到的图像
 * 坐标只有在「抓图分辨率 = 屏幕分辨率」时才一一对应。所以抓图必须用全分辨率。
 */
class AutoTapService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        AutoPlayer.attach(this)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        AutoPlayer.attach(null)
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    /** 在 (x,y) 点一下，按住 holdMs 毫秒，回调无论成功失败都会触发 */
    fun tap(x: Float, y: Float, holdMs: Long, then: () -> Unit) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, holdMs))
            .build()
        val ok = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?): Unit = then()
                override fun onCancelled(d: GestureDescription?): Unit = then()
            },
            Handler(Looper.getMainLooper())
        )
        if (!ok) then()
    }
}

/**
 * 自动落子控制器。只有 [enabled] 为 true 且无障碍服务已连接时才会真的动手。
 * 默认关闭——它是「让它下给我看」的演示开关，不是默认行为。
 */
object AutoPlayer {

    @Volatile
    var enabled: Boolean = false
        private set

    @Volatile
    private var svc: AutoTapService? = null

    fun attach(s: AutoTapService?) {
        svc = s
    }

    val available: Boolean get() = svc != null

    fun toggle(on: Boolean) {
        enabled = on
    }

    /** 两次点击之间的等待：JJ 有落子动画，点太快第二次点击会打在动画上。真机实测后再收窄 */
    var tapGapMs: LongRange = 520L..760L

    /** 单次按住的时长，太短（<40ms）部分机型会判成滑动而不是点击 */
    var holdMs: Long = 55L

    /** 走完一步后，留多久再抓帧复查（等动画彻底停） */
    var settleMs: Long = 900L

    /** 屏幕坐标下的两个落点：起点、终点。±8px 随机抖动，避免每次都点同一个像素 */
    fun points(grid: BoardVision.Grid, from: Int, to: Int): Pair<PointF, PointF> {
        fun jitter(v: Int): Float = v + Random.nextFloat() * 16f - 8f
        val p1 = PointF(jitter(grid.xs[from % 9]), jitter(grid.ys[from / 9]))
        val p2 = PointF(jitter(grid.xs[to % 9]), jitter(grid.ys[to / 9]))
        return p1 to p2
    }

    /**
     * 走一步：点起点 → 随机隔 130~260ms → 点终点。
     * 回调 true 表示两次点击都发出去了（不代表棋真的走成了，调用方要复查盘面）。
     */
    fun playMove(grid: BoardVision.Grid, from: Int, to: Int, onDone: (Boolean) -> Unit) {
        val s = svc
        if (!enabled || s == null) {
            onDone(false)
            return
        }
        val (p1, p2) = points(grid, from, to)
        val main = Handler(Looper.getMainLooper())
        s.tap(p1.x, p1.y, holdMs) {
            main.postDelayed({
                s.tap(p2.x, p2.y, holdMs) { onDone(true) }
            }, Random.nextLong(tapGapMs.first, tapGapMs.last + 1))
        }
    }
}
