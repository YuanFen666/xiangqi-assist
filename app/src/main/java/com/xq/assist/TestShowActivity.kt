package com.xq.assist

import android.app.Activity
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView

/**
 * 设备端测试台 · 展示端。
 *
 * 把一张手机截图按 1:1 铺满屏幕，让 AutoReader 的无障碍抓屏去读它 ——
 * 这样测的是**真实的抓屏 + 识别 + 遮挡**全链路，而不是把像素直接喂给识别函数。
 *
 * 用法（先 `adb shell wm size 1145x2560` 把模拟器屏设成和截图一样大）：
 *   adb shell am start -n com.xq.assist/.TestShowActivity --es png /sdcard/xqtest/phone1.png
 *   adb shell am start -n com.xq.assist/.TestShowActivity --es png … --ez poke true
 *
 * 为什么用 FIT_XY：屏幕尺寸 == 图片尺寸时，FIT_XY 就是严格的 1:1 映射，不引入缩放误差。
 * 万一两者不等（忘了设 wm size），日志里会打出两个尺寸，测试脚本会判 FAIL。
 *
 * `--ez poke true`（2026-12-08 加）：MuMu 的无障碍抓屏在**屏幕内容完全静止**时会隔三差五
 * 交回一张全黑的图（实测「抓屏亮度 采样=4352 最亮=0 平均=0」，而且是偶发的，
 * phone4/phone5 的最后一帧连拍 24 次全黑）。怀疑是画面没重绘 ⇒ 抓屏拿到的是空/已释放的 buffer。
 * 所以在左上角放一个 4×4 的小点，每 150ms 在两种几乎一样的深色之间来回切，
 * 逼 SurfaceFlinger 持续出新的帧。4×4 落在截图的左上角背景上，碰不到棋盘（x≥74、y≥727）、
 * 两块计时牌（x483..657）和两个环（cx≈570），对识别没有影响。
 */
class TestShowActivity : Activity() {

    private var imgView: ImageView? = null
    private var pokeView: View? = null
    private var pokeOn = false
    private var pokeTick = 0
    private val pokeHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val pokeRun = object : Runnable {
        override fun run() {
            if (!pokeOn) return
            pokeTick++
            pokeView?.setBackgroundColor(
                if (pokeTick % 2 == 0) 0xFF010101.toInt() else 0xFF020202.toInt()
            )
            pokeView?.invalidate()
            pokeHandler.postDelayed(this, 150L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 测试台的数据目录必须由 App 自己建，不能让 `adb shell mkdir` 建。
        // 13:59 之后改成「卸载重装」复位无障碍服务（只有这条路能清掉框架里攒下的
        // 一堆 DEAD ConnectionRecord），而卸载会把 /sdcard/Android/data/<pkg>/files/
        // 整个删掉；重装后 bench 再用 `adb shell mkdir -p xqtest` 建目录，目录就归 shell
        // 所有、mode 2770 group=ext_data_rw —— App 往里写 .started 标记直接 EACCES。
        // 让 App 自己 mkdirs()，目录归 App，adb push 照样能进（shell 在 ext_data_rw 组里）。
        try {
            java.io.File(getExternalFilesDir(null), "xqtest").mkdirs()
        } catch (e: Throwable) {
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // 全屏：状态栏/导航栏会把画面挤下去，1:1 映射就没了
        window.setFlags(
            WindowManager.LayoutParams.FLAG_FULLSCREEN,
            WindowManager.LayoutParams.FLAG_FULLSCREEN
        )
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY

        val iv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setBackgroundColor(0xFF000000.toInt())
        }
        imgView = iv

        val root = FrameLayout(this)
        root.addView(
            iv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        if (intent.getBooleanExtra("poke", false)) {
            val dot = View(this)
            dot.setBackgroundColor(0xFF010101.toInt())
            root.addView(
                dot,
                FrameLayout.LayoutParams(4, 4, Gravity.TOP or Gravity.START)
            )
            pokeView = dot
            pokeOn = true
            pokeHandler.postDelayed(pokeRun, 150L)
            LogFile.w("TestBench", "TestShow poke=on（左上角 4×4 每 150ms 变色，逼屏幕持续重绘）")
        }
        setContentView(root)
        show(intent.getStringExtra("png") ?: "/sdcard/xqtest/phone1.png", iv)
    }

    override fun onDestroy() {
        pokeOn = false
        pokeHandler.removeCallbacks(pokeRun)
        super.onDestroy()
    }

    /**
     * 第二次 `am start` 同一张图时，launchMode=standard + FLAG_ACTIVITY_NEW_TASK 不会新建实例，
     * 只是把已有实例所在的 task 拉到前台 —— 既没有 onCreate 也**没有** onNewIntent 回调
     * （standard 模式本来就不派发 onNewIntent），intent 里的新 png 被静默丢掉。
     * 14:08 实测就是这样：bench 先 `am start TestShowActivity`（无 png）建目录，
     * run_case 再带 `--es png` 启动，屏幕是纯黑 + 浮窗，识别器读出一盘 9/9/9/9/9/9/9/9/9/9。
     * 所以 bench 那边在带 png 启动前会先 `am force-stop`；这里再兜一层，
     * 万一将来 launchMode 改成 singleTop，onNewIntent 也能把新图换上去。
     */
    override fun onNewIntent(newIntent: android.content.Intent) {
        super.onNewIntent(newIntent)
        setIntent(newIntent)
        val v = imgView ?: return
        show(newIntent.getStringExtra("png") ?: "/sdcard/xqtest/phone1.png", v)
    }

    private fun show(path: String, iv: ImageView) {
        val bmp = try { BitmapFactory.decodeFile(path) } catch (e: Throwable) { null }
        val dm = resources.displayMetrics
        LogFile.w(
            "TestBench",
            "TestShow path=$path 图片=${bmp?.width}x${bmp?.height} 屏幕=${dm.widthPixels}x${dm.heightPixels} " +
                "1:1=${bmp != null && bmp.width == dm.widthPixels && bmp.height == dm.heightPixels}"
        )
        iv.setImageBitmap(bmp)
        iv.invalidate()
    }
}
