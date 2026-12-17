package com.xq.assist

import android.content.Context

/**
 * 落盘日志。
 *
 * 为什么不用 logcat：ColorOS 的系统日志刷得极快（传感器 / 相机 / wifi 每秒几十条），
 * `adb logcat -t 400` 只覆盖 3 秒，我们的行几十秒就被冲掉，排查时看到的是「日志突然没了」的假象。
 * 这里直接写应用外部私有目录，`adb pull /sdcard/Android/data/com.xq.assist/files/xq.log` 就能整段取回。
 */
object LogFile {

    @Volatile
    private var dir: java.io.File? = null

    private val queue = java.util.concurrent.LinkedBlockingQueue<String>(8192)
    private val started = java.util.concurrent.atomic.AtomicBoolean(false)

    fun init(ctx: Context) {
        try {
            dir = ctx.applicationContext.getExternalFilesDir(null)
        } catch (t: Throwable) {
            dir = null
        }
        startWriter()
    }

    /**
     * 日志写盘一律走后台单线程。原先在调用线程里 appendText（主线程每 3 秒一次 Watchdog + 各种状态行），
     * 手机存储吃紧时外部存储 FUSE 的写/删会卡几十秒，主线程跟着卡死。
     */
    @Suppress("UNUSED_PARAMETER")
    private fun startWriter() {
        if (!started.compareAndSet(false, true)) return
        Thread({
            var out: java.io.FileOutputStream? = null
            var outFile: java.io.File? = null
            val sb = StringBuilder()
            while (true) {
                try {
                    val first = queue.take()
                    sb.setLength(0)
                    sb.append(first)
                    var n = 0
                    while (n < 256) {
                        val more = queue.poll() ?: break
                        sb.append(more)
                        n++
                    }
                    val d = dir ?: continue
                    if (!d.exists()) d.mkdirs()
                    val f = java.io.File(d, "xq.log")
                    if (f.length() > 1_500_000L) {
                        try { out?.close() } catch (_: Throwable) {}
                        out = null
                        outFile = null
                        val old = java.io.File(d, "xq.log.1")
                        old.delete()
                        f.renameTo(old)
                    }
                    if (out == null || outFile?.absolutePath != f.absolutePath) {
                        try { out?.close() } catch (_: Throwable) {}
                        out = java.io.FileOutputStream(f, true)
                        outFile = f
                    }
                    out.write(sb.toString().toByteArray(Charsets.UTF_8))
                    out.flush()
                } catch (t: Throwable) {
                    try { out?.close() } catch (_: Throwable) {}
                    out = null
                    outFile = null
                    try { Thread.sleep(300L) } catch (_: Throwable) { return@Thread }
                }
            }
        }, "xq-log-writer").apply { isDaemon = true }.start()
    }

    fun w(tag: String, msg: String) {
        android.util.Log.i(tag, msg)
        try {
            if (dir == null) return
            queue.offer("${System.currentTimeMillis()} $tag $msg\n")
        } catch (t: Throwable) {
        }
    }
}

/**
 * 主线程看门狗。
 *
 * 起因：09:25 那次日志断在「读屏开始，隐藏浮窗」，之后 5 分钟零输出、浮窗一直不可见，
 * 而进程活着、没有 ANR、CPU 全 0。事后定位是主线程卡在 `rootInActiveWindow` 的
 * 同步 binder 调用上（JJ 是 Unity 大进程）。当时没有栈可看，只能靠猜。
 * 这个看门狗每 3 秒往主线程投一个空任务，8 秒没执行就说明主线程被堵，
 * 直接把主线程栈打出来——下次再卡，日志里就有证据。
 */
object Watchdog {

    private var started = false

    fun start() {
        if (started) return
        started = true
        val main = android.os.Looper.getMainLooper()
        val mh = android.os.Handler(main)
        Thread({
            var beat = System.currentTimeMillis()
            while (true) {
                try {
                    mh.post { beat = System.currentTimeMillis() }
                    Thread.sleep(3000L)
                    val idle = System.currentTimeMillis() - beat
                    if (idle > 8000L) {
                        val st = main.thread.stackTrace.joinToString("\n    at ") { it.toString() }
                        LogFile.w("Watchdog", "主线程卡住 ${idle}ms，栈：\n    at $st")
                    } else {
                        // 每轮都留一行状态：卡住时能看出到底是主线程停了、还是读屏线程停了
                        LogFile.w(
                            "Watchdog",
                            "存活 主线程空闲=${idle}ms 读屏=${AutoReader.stuckMs()}ms 抓屏未回=${AutoTapService.current()?.pendingShots() ?: -1}"
                        )
                    }
                } catch (t: Throwable) {
                    return@Thread
                }
            }
        }, "xq-watchdog").apply { isDaemon = true }.start()
    }
}
