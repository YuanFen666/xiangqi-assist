package com.xq.assist

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 设备端测试台 · 驱动端。
 *
 *   adb shell am broadcast -n com.xq.assist/.TestBench \
 *       --es out /sdcard/xqtest/out.json --es panel on --ei rounds 6 --ei gap 450
 *
 * 做三件事：
 *   ① 按需把浮窗显示/隐藏（测 3.2 的遮挡关系）；
 *   ② 连读 rounds 帧、间隔 gap 毫秒，每帧都走**真实的**无障碍抓屏 + 完整识别；
 *   ③ 把每帧的 FEN / 网格 / 标定状态 / 浮窗矩形写成 JSON 落盘。
 *
 * 3.1 的计时牌 / 头像环时序判定已整体删除；现在每帧只记 JjVision 读出的盘面。
 * 标定入口：`--es calib clear` 会清掉已存的棋盘四角（并落盘 calibStatus）。
 *
 * 结果文件先写 `.started` 再写 `.json`：驱动脚本靠前者判断「广播有没有被收到」，
 * 靠后者判断「跑完了没有」，两者分开才能区分「没启动」和「跑挂了」。
 */
class TestBench : BroadcastReceiver() {

    companion object {
        /** 空盘面：识别器没找到棋盘 / 抓到的图是全黑时读出来就是它 */
        private const val EMPTY_FEN = "9/9/9/9/9/9/9/9/9/9"
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        val app = ctx.applicationContext
        val out = intent.getStringExtra("out") ?: "/sdcard/xqtest/out.json"
        val panel = (intent.getStringExtra("panel") ?: "on") == "on"
        val rounds = intent.getIntExtra("rounds", 6).coerceIn(1, 40)
        val gap = intent.getIntExtra("gap", 450).coerceIn(200, 5000)
        val warm = intent.getIntExtra("warm", 12).coerceIn(0, 30)
        val tag = intent.getStringExtra("tag") ?: "run"
        // 标定入口：calib=clear 清掉已存四角；其它值只读取状态落盘
        val calib = intent.getStringExtra("calib") ?: ""

        // 立刻落一个 started 标记：onReceive 返回后进程可能被杀，
        // 没有这个标记驱动脚本分不清「广播没到」和「跑到一半没了」。
        try { File("$out.started").writeText("$tag rounds=$rounds gap=$gap panel=$panel") } catch (e: Throwable) { }

        // 不用 goAsync()：它有 10 秒上限，6 帧 × (识别 ~1.2s + gap 0.45s) 就超了。
        // 进程由无障碍服务撑着（服务被系统绑着），裸线程能活过 onReceive。
        Thread {
            try {
                run(app, out, panel, rounds, gap, warm, tag, calib)
            } catch (t: Throwable) {
                val sw = java.io.StringWriter()
                t.printStackTrace(java.io.PrintWriter(sw))
                LogFile.w("TestBench", "测试台异常：$sw")
                try {
                    JSONObject()
                        .put("ok", false)
                        .put("error", t.toString())
                        .put("stack", sw.toString())
                        .writeTo(out)
                } catch (e: Throwable) { }
            }
        }.apply { isDaemon = false; name = "xq-testbench" }.start()
    }

    private fun run(ctx: Context, out: String, panel: Boolean, rounds: Int, gap: Int, warm: Int, tag: String, calibAction: String) {
        val ui = android.os.Handler(android.os.Looper.getMainLooper())
        val root = JSONObject()
        root.put("tag", tag)
        root.put("panelRequested", panel)
        root.put("rounds", rounds)
        root.put("gapMs", gap)

        // 标定：先 attach（幂等）再按需清除；状态写进结果
        JjVision.attach(ctx)
        if (calibAction == "clear") {
            val done = CountDownLatch(1)
            ui.post { try { Calib.clear(ctx) } finally { done.countDown() } }
            done.await(5, TimeUnit.SECONDS)
        }

        // ① 浮窗
        ui.post {
            try {
                FloatHost.setUserVisible(ctx, panel)
                if (panel) FloatHost.ensure(ctx)
            } catch (e: Throwable) {
                LogFile.w("TestBench", "浮窗开关失败：${e.message}")
            }
        }
        Thread.sleep(600)
        root.put("canDrawOverlays", android.provider.Settings.canDrawOverlays(ctx))
        root.put("a11yService", AutoTapService.current() != null)
        // 标定状态（B 路线 JjVision）：未标定 / 已标定 / 已标定（待学开局）
        try {
            root.put("calibrated", JjVision.hasCorners())
            root.put("calibPending", Calib.isPending(ctx))
            root.put("calibStatus", Calib.status(ctx))
        } catch (t: Throwable) {
            root.put("calibError", t.toString())
        }

        // ② 复位识别状态：B 路线 JjEngine 自带稳定/history，这里 reset 是空实现（保留调用以防将来有状态）
        AutoReader.resetCache()
        AutoReader.resetTracker()
        // 旧 stickyGrid 滑窗 tracker 已随 B 路线整条删除，不再有跨帧网格 hint 要清。

        val frames = JSONArray()
        // 必须补这一句：AutoReader.loadSkin 才是给 appCtx、skinPath、dumpDir 赋值的地方，
        // 而它平时只在 AutoDriver.start() 里被调。测试台绕开 AutoDriver 直接调 readOnce，
        // 不调就会 appCtx=null（JjVision 也 attach 不上）。
        AutoReader.loadSkin(ctx)

        // ②.5 预热：无障碍抓屏要空转几帧才不再返回全黑（MuMu 上实测过）。
        //     预热帧**不计入结果**，读到真盘面就停，然后 resetCache/resetTracker 把
        //     预热期攒下的追踪器历史清干净，再开始正式计数。
        var warmUsed = 0
        var warmOk = false
        for (k in 0 until warm) {
            warmUsed = k + 1
            val ref = AtomicReference<AutoReader.Shot?>(null)
            val latch = CountDownLatch(1)
            ui.post {
                AutoReader.readOnce { s, _ ->
                    ref.set(s)
                    latch.countDown()
                }
            }
            // 预热帧同样可能撞上「识别比预算慢」：AutoReader 的预算上限已提到 60 秒
            // （2026-12-08 为 phone5_fb 改的），回调丢失时还要重拍 3 次，最坏 3×60 秒。
            // 60 秒的 latch 会在识别还没跑完时就把这一帧判死，报成测试台的假失败。
            latch.await(240000, TimeUnit.MILLISECONDS)
            val s = ref.get()
            if (s != null && s.fen != EMPTY_FEN) {
                warmOk = true
                break
            }
            Thread.sleep(400)
        }
        LogFile.w("TestBench", "预热 $warmUsed 次，读到真盘面=$warmOk")
        root.put("warmup", warmUsed)
        root.put("warmupOk", warmOk)
        AutoReader.resetCache()
        AutoReader.resetTracker()

        for (i in 0 until rounds) {
            val t0 = System.currentTimeMillis()
            val shotRef = AtomicReference<AutoReader.Shot?>(null)
            val detailRef = AtomicReference<String>("")
            val latch = CountDownLatch(1)
            ui.post {
                AutoReader.readOnce { shot, detail ->
                    shotRef.set(shot)
                    detailRef.set(detail)
                    latch.countDown()
                }
            }
            // 正式帧的等待上限必须覆盖 AutoReader 的黑帧重拍：24 次重试 × 300ms + 每次抓屏开销，
            // 实测最慢的一帧（phone7）超过 15 秒，latch 到点直接「没收到回调」——
            // 那是测试台的假失败，不是识别器的问题。给到 240 秒：AutoReader 的识别预算上限
            // 已提到 60 秒（2026-12-08 为 phone5_fb 改的），回调丢失时还要重拍 3 次。
            val got = latch.await(240000, TimeUnit.MILLISECONDS)
            val shot = shotRef.get()
            val f = JSONObject()
            f.put("round", i)
            f.put("gotCallback", got)
            f.put("detail", detailRef.get())
            f.put("ms", System.currentTimeMillis() - t0)
            if (shot != null) {
                f.put("fen", shot.fen)
                f.put("low", shot.low)
                f.put("w", shot.w)
                f.put("h", shot.h)
                f.put("mySide", shot.mySide)
                f.put("recognized", shot.recognized)
                f.put("stable", shot.stable)
                val g = shot.grid
                f.put("grid", JSONObject().apply {
                    put("x0", g.xs[0]); put("x8", g.xs[8])
                    put("y0", g.ys[0]); put("y9", g.ys[9])
                    put("dx", g.dx); put("dy", g.dy)
                    put("flipped", g.flipped)
                })
            }
            f.put("panelRect", FloatHost.panelRect()?.toShortString() ?: "null")
            f.put("boardRect", FloatHost.boardRect?.toShortString() ?: "null")
            f.put("overlapping", FloatHost.stillOverlapping())
            f.put("hiddenForShot", FloatHost.wasHiddenForShot())
            frames.put(f)
            LogFile.w("TestBench", "帧 $i detail=${detailRef.get()} fen=${shot?.fen}")
            if (i < rounds - 1) Thread.sleep(gap.toLong())
        }
        root.put("frames", frames)
        root.put("ok", true)
        root.writeTo(out)
        LogFile.w("TestBench", "测试台跑完 → $out")
    }

    private fun JSONObject.writeTo(path: String) {
        val f = File(path)
        f.parentFile?.mkdirs()
        f.writeText(this.toString(2))
    }
}
