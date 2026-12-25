package com.xq.assist

import android.content.Context
import xq.UciEngine
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Android 侧的 Pikafish 宿主。
 *
 * 安装包里 assets/pik 放着 arm64 的引擎二进制和 NNUE 权重。
 * Android 不允许直接执行 assets 里的文件，所以首次使用时整段拷到
 * filesDir/pik/ 下，chmod 755 之后用 ProcessBuilder 拉起来跑 UCI。
 *
 * 任何一步失败都会把 disabled 置真并返回 null，上层自动退回自研引擎，
 * 不会让界面卡死或崩溃。
 */
/** 电脑侧算棋服务（tools/pcbridge.js）。手机的 nps 只有电脑的十分之一，
 *  同一段时间交给电脑能多搜 5~8 层，这才是「时间不变、棋力变强」的正路。
 *  连不上就静默回退到手机本地引擎，不影响任何功能。 */
private const val Quote = '"'

/** 从 JSON 文本里取字符串字段；没有就 null。只读自家 bridge 的回包，不做通用解析 */
private fun jstr(txt: String, key: String): String? {
    val k = "\"" + key + "\""
    val i = txt.indexOf(k); if (i < 0) return null
    var j = txt.indexOf(':', i); if (j < 0) return null
    j++
    while (j < txt.length && txt[j].isWhitespace()) j++
    if (j >= txt.length || txt[j] != Quote) return null
    val e = txt.indexOf(Quote, j + 1); if (e < 0) return null
    return txt.substring(j + 1, e)
}

/** 取整数字段；null / 缺字段都返回 null */
private fun jint(txt: String, key: String): Int? {
    val k = "\"" + key + "\""
    val i = txt.indexOf(k); if (i < 0) return null
    var j = txt.indexOf(':', i); if (j < 0) return null
    j++
    while (j < txt.length && txt[j].isWhitespace()) j++
    val sb = StringBuilder()
    if (j < txt.length && (txt[j] == '-' || txt[j] == '+')) { sb.append(txt[j]); j++ }
    while (j < txt.length && txt[j].isDigit()) { sb.append(txt[j]); j++ }
    return sb.toString().toIntOrNull()
}

/** 电脑侧算棋服务（tools/pcbridge.js）：手机把盘面丢给电脑算，失败回退本地 */
object RemoteEngine {
    @Volatile var url: String = "http://127.0.0.1:18321/bestmove"
    /** 默认关：不接电脑时每次白等超时。开关在主界面「用电脑算棋」，存在 prefs 的 usePc。 */
    @Volatile var enabled: Boolean = false
    @Volatile var lastError: String = ""
    @Volatile var okCount: Int = 0
    @Volatile var failCount: Int = 0
    /** 熔断到什么时候（毫秒时间戳）；之前不再尝试远程 */
    @Volatile var disabledUntil: Long = 0L
}

object PikafishHost {

    private const val BIN = "pikafish"
    private const val NNUE = "pikafish.nnue"
    private const val MIN_NNUE = 10_000_000L

    /**
     * 0 号专给正式真搜 / 求招 / 算分；1、2 号只做后台预判。
     * 预判候选原先占 0 号：对手突然落子时，正式搜索先要等 0 号停稳、释放锁，还会
     * 和后台共用 6 核线程。独立后正式搜索零锁竞争，两个预判各 2 线程也能并行更久。
     */
    const val INSTANCES = 3

    private val engs = arrayOfNulls<UciEngine>(INSTANCES)

    private val locks = Array(INSTANCES) { Any() }

    @Volatile
    private var disabled = false

    /** 拿到第 idx 号可用引擎；首次调用会解包（约 50MB，几百毫秒） */
    fun engine(ctx: Context, idx: Int = 0): UciEngine? {
        val i = idx.coerceIn(0, INSTANCES - 1)
        engs[i]?.let { if (it.isRunning) return it }
        if (disabled) return null
        synchronized(this) {
            engs[i]?.let { if (it.isRunning) return it }
            if (disabled) return null
            val dir = File(ctx.applicationContext.filesDir, "pik").apply { mkdirs() }
            // Android 10 起禁止执行 app 私有目录里的文件（W^X），从 filesDir 里 exec 必失败。
            // 所以二进制随 jniLibs 打进 APK，安装后落在 nativeLibraryDir，这个目录是可执行的。
            val nativeBin = File(ctx.applicationContext.applicationInfo.nativeLibraryDir, "libpikafish.so")
            val bin = if (nativeBin.exists() && nativeBin.length() > 500_000) {
                LogFile.w("Pikafish", "用 nativeLibraryDir 里的二进制 ${nativeBin.absolutePath}")
                nativeBin
            } else {
                val f = File(dir, BIN)
                LogFile.w("Pikafish", "nativeLibraryDir 没有，退回解包到 ${f.absolutePath}")
                if (!f.exists() || f.length() < 500_000) extract(ctx, "pik/$BIN", f)
                f.setExecutable(true, false)
                f
            }
            val nn = File(dir, NNUE)
            return try {
                if (!nn.exists() || nn.length() < MIN_NNUE) extract(ctx, "pik/$NNUE", nn)
                val e = UciEngine(bin, dir, NNUE)
                val tagName = if (i == 0) "Pikafish" else "Pikafish#$i"
                e.logger = { m -> LogFile.w(tagName, m) }
                // 强度：8 核机器上用 4 线程（留一半给 JJ 的 Unity 渲染和你自己的操作），
                // 64MB 哈希够开局到中局留下完整置换表。实测 d18 只要 0.8 秒，
                // 开 4 线程 + 3 秒思考能稳定到 d22~d25，棋力比单线程 d18 高一截。
                // 真机实测（i5 之外的这颗 8 核骁龙，5 秒一手）：
                //   4 线程 nps 707k / 6 线程 795k / 8 线程 938k，深度 4 线程 d20、6 线程 d23、8 线程 d21。
                // 8 线程把小核也塞满，深度反而不稳；6 线程是甜点。哈希 256MB 够开中局
                // （128MB 时 hashfull 约 170/1000，深度只多 0.2~0.4 层；多出来的内存约 128MB，
                //  换来的是置换表整场不清、能多存同局面的深搜结果 —— 那条「d24 却报 14 步杀」
                //  就是这么来的）。
                val cores = Runtime.getRuntime().availableProcessors()
                // 0 号保持甜点线程数（8 核 6 线程），只把哈希 128MB 提到 256MB：
                // 实测加线程（6→7）只多 17% 算力、深度 +0.2~0.5 层，杀棋上限 ⌊(d+1)/2⌋ 不变，
                // 却会挤掉识别线程和 1 号预判实例（预判并行时 0+1 号已占满 8 核）。
                // 1 号只跑预判，给 2 线程 / 32MB。
                val threads = if (i == 0) {
                    when { cores >= 8 -> 6; cores >= 6 -> 4; cores >= 4 -> 2; else -> 1 }
                } else {
                    when { cores >= 8 -> 2; cores >= 4 -> 1; else -> 1 }
                }
                val hashMb = if (i == 0) { if (cores >= 8) 256 else if (cores >= 4) 64 else 32 } else 32
                LogFile.w(tagName, "启动参数：线程=$threads 哈希=${hashMb}MB 核心=$cores")
                if (!e.start(threads = threads, hashMb = hashMb, readyTimeoutMs = 20_000)) {
                    LogFile.w(tagName, "引擎启动失败（uci 握手没回），改用自研引擎")
                    e.quit()
                    // 1 号（预判专用）起不来不算致命：预判退回单实例串行即可
                    if (i == 0) disabled = true
                    null
                } else {
                    LogFile.w(tagName, "引擎已就绪：$bin")
                    engs[i] = e
                    e
                }
            } catch (t: Throwable) {
                LogFile.w("Pikafish", "引擎初始化异常：${t}")
                disabled = true
                null
            }
        }
    }

    /** 分析一个局面，失败返回 null */

    /** 把盘面丢给电脑算；任何异常都返回 null，让调用方回退本地 */
    fun analyzeRemote(fen: String, ms: Long, depth: Int): UciEngine.Info? {
        if (!RemoteEngine.enabled) return null
        // 电脑比手机快 5~8 倍，手机档位定的目标深度（16~24）电脑几秒就搜满，剩下时间全空转。
        // 远程一律按 30 层当目标，让 ms 成为真正的上限：思考时间不变，棋力变强。
        val depth = if (depth < 30) 30 else depth
        val t0 = System.currentTimeMillis()
        if (t0 < RemoteEngine.disabledUntil) return null
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(RemoteEngine.url).openConnection() as HttpURLConnection)
            conn.requestMethod = "POST"
            conn.connectTimeout = 1500
            conn.readTimeout = (ms + 2000).toInt()
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            val body = "{\"fen\":\"$fen\",\"ms\":$ms,\"depth\":$depth}"
            conn.outputStream.use { it.write(body.toByteArray()) }
            if (conn.responseCode != 200) {
                remoteFail("http " + conn.responseCode, t0)
                return null
            }
            val txt = conn.inputStream.bufferedReader().readText()
            val mv = jstr(txt, "move")
            if (mv == null || mv.length < 4 || mv == "(none)") {
                remoteFail("响应里没有着法: " + txt.take(120), t0)
                return null
            }
            val sc = jint(txt, "score")
            val mate = jint(txt, "mate")
            val dp = jint(txt, "depth") ?: depth
            val pvTxt = jstr(txt, "pv").orEmpty()
            RemoteEngine.okCount++
            RemoteEngine.failCount = 0
            RemoteEngine.disabledUntil = 0L
            LogFile.w("RemoteEngine", "电脑算棋 ok 用时" + (System.currentTimeMillis() - t0) + "ms 深度" + dp)
            UciEngine.Info(mv, sc, mate, dp, if (pvTxt.isBlank()) emptyList() else pvTxt.split(" "), System.currentTimeMillis() - t0)
        } catch (t: Throwable) {
            remoteFail(t.toString(), t0)
            null
        } finally {
            try { conn?.disconnect() } catch (t: Throwable) { }
        }
    }

    /** 远程失败：记日志 + 熔断 30 秒。实测原来这里一声不吭，每一步都白等 9 秒读超时。 */
    private fun remoteFail(why: String, t0: Long) {
        RemoteEngine.lastError = why
        RemoteEngine.failCount++
        RemoteEngine.disabledUntil = System.currentTimeMillis() + 30000L
        LogFile.w(
            "RemoteEngine",
            "电脑算棋失败 用时" + (System.currentTimeMillis() - t0) + "ms 原因=" + why.take(160) + "，30 秒内不再尝试"
        )
    }

    // 同一实例一次只跑一个搜索：串行化避免两条命令交错写进 stdin。每个实例一把锁（locks[i]）。

    /** 打断第 idx 号实例正在跑的搜索（预判没命中时用）。电脑桥那头打断不了，靠桥自己超时收尾。 */
    fun abort(ctx: Context, idx: Int = 0) {
        val i = idx.coerceIn(0, INSTANCES - 1)
        // 注意不能走 engine()：那会在没起的时候把它拉起来，纯属浪费
        try { engs[i]?.abort() } catch (_: Throwable) { }
    }

    /** 把所有实例都打断 */
    fun abortAll() {
        for (i in 0 until INSTANCES) {
            try { engs[i]?.abort() } catch (_: Throwable) { }
        }
    }

    /** 只打断后台预判实例，绝不碰 0 号正式搜索。 */
    fun abortPonder() {
        for (i in 1 until INSTANCES) {
            try { engs[i]?.abort() } catch (_: Throwable) { }
        }
    }

    /** 引擎进程不在了就把槽位清掉，下次调用重新拉起（否则会一直退回自研引擎） */
    private fun dropIfDead(idx: Int, e: xq.UciEngine, why: String) {
        val dead = try { !e.isRunning } catch (_: Throwable) { true }
        if (dead) {
            LogFile.w("Pikafish", "实例 #$idx 已退出（$why），下次重新拉起")
            synchronized(this) { if (engs[idx] === e) engs[idx] = null }
        }
    }

    fun analyze(ctx: Context, fen: String, ms: Long, depth: Int = 30): UciEngine.Info? {
        val bad = illegalForEngine(fen)
        if (bad != null) {
            LogFile.w("Pikafish", "拒绝把不合法盘面发给引擎（$bad） fen=$fen")
            return null
        }
        val wantPc = ctx.getSharedPreferences("float_panel", Context.MODE_PRIVATE).getBoolean("usePc", false)
        if (wantPc != RemoteEngine.enabled) {
            RemoteEngine.enabled = wantPc
            RemoteEngine.disabledUntil = 0L
            LogFile.w("RemoteEngine", "用电脑算棋 = " + wantPc)
        }
        if (wantPc) analyzeRemote(fen, ms, depth)?.let { return it }
        val first = searchOnce(ctx, fen, ms, depth)
        if (first != null && first.bestMove.length >= 4) return first
        // 第一次没拿到着法：如果进程确实死了（非法盘面把它打死了），重建再试一次。
        // 12:36 那局实测：读出 3 个黑马 → position 一发过去进程就退 → 静默退回自研 d6。
        // 只重试一次，避免在同一个坏盘面上死循环。
        if (engs[0] == null) {
            LogFile.w("Pikafish", "实例 #0 死了，重建后重试一次 fen=$fen")
            val again = searchOnce(ctx, fen, ms, depth)
            if (again != null && again.bestMove.length >= 4) return again
        }
        return first
    }

    private fun searchOnce(ctx: Context, fen: String, ms: Long, depth: Int): UciEngine.Info? {
        val e = engine(ctx, 0)
        if (e == null) {
            LogFile.w("Pikafish", "实例 #0 起不来（engine() 返回 null），本次退回自研引擎 fen=$fen")
            return null
        }
        return try {
            // depth 是「到这儿就可以停」的目标，movetime 是硬上限，谁先到谁停
            val info = synchronized(locks[0]) { e.analyze(fen, depth = depth, movetimeMs = ms) }
            // 引擎中途死了（实测：喂进非法盘面后进程静默退出），下次调用必须重建，
            // 否则 engs 指向一个已死对象，会一直退回自研引擎。
            dropIfDead(0, e, "搜索返回但进程已退出")
            if (info == null || info.bestMove.length < 4) {
                LogFile.w("Pikafish", "实例 #0 没给出着法（bestMove=${info?.bestMove}），本次退回自研引擎 fen=$fen")
            }
            info
        } catch (t: Throwable) {
            // 原来这里是 catch { null }：进程被非法盘面打死 / 管道写失败时异常被整个吞掉，
            // 而且 engs[0] 还指着那个已死对象 —— 之后每一次调用都失败，
            // 于是「不知道什么时候就变回自研引擎了」，日志里一个字都没有。
            LogFile.w("Pikafish", "实例 #0 搜索抛异常：$t fen=$fen")
            dropIfDead(0, e, "搜索抛异常")
            null
        }
    }

    /**
     * 质量收敛主搜索：引擎自己迭代加深，SmartSearch 一旦判断主变稳定或已算到正杀
     * 就立刻 stop 并返回最深一层结果；watchdogMs 只是防抖保险丝，不是常规思考时长。
     */
    fun analyzeSmart(
        ctx: Context,
        fen: String,
        maxDepth: Int = xq.SmartSearch.MAX_DEPTH,
        watchdogMs: Long = xq.SmartSearch.WATCHDOG_MS
    ): UciEngine.Info? {
        val bad = illegalForEngine(fen)
        if (bad != null) {
            LogFile.w("Pikafish", "拒绝把不合法盘面发给引擎（$bad） fen=$fen")
            return null
        }
        val wantPc = ctx.getSharedPreferences("float_panel", Context.MODE_PRIVATE).getBoolean("usePc", false)
        if (wantPc != RemoteEngine.enabled) {
            RemoteEngine.enabled = wantPc
            RemoteEngine.disabledUntil = 0L
            LogFile.w("RemoteEngine", "用电脑算棋 = " + wantPc)
        }
        if (wantPc) analyzeRemote(fen, watchdogMs, maxDepth)?.let { return it }
        val first = searchSmartOnce(ctx, fen, maxDepth, watchdogMs)
        if (first != null && first.bestMove.length >= 4) return first
        if (engs[0] == null) {
            LogFile.w("Pikafish", "实例 #0 死了，重建后重试一次 smart fen=$fen")
            val again = searchSmartOnce(ctx, fen, maxDepth, watchdogMs)
            if (again != null && again.bestMove.length >= 4) return again
        }
        return first
    }

    private fun searchSmartOnce(ctx: Context, fen: String, maxDepth: Int, watchdogMs: Long): UciEngine.Info? {
        val e = engine(ctx, 0)
        if (e == null) {
            LogFile.w("Pikafish", "实例 #0 起不来（engine() 返回 null），本次退回自研引擎 fen=$fen")
            return null
        }
        return try {
            val info = synchronized(locks[0]) { e.searchSmart(fen, maxDepth, watchdogMs) }
            dropIfDead(0, e, "smart 搜索返回但进程已退出")
            if (info == null || info.bestMove.length < 4) {
                LogFile.w("Pikafish", "实例 #0 smart 没给出着法（bestMove=${info?.bestMove}）fen=$fen")
            }
            info
        } catch (t: Throwable) {
            LogFile.w("Pikafish", "实例 #0 smart 搜索抛异常：$t fen=$fen")
            dropIfDead(0, e, "smart 搜索抛异常")
            null
        }
    }

    /** 指定实例上的质量收敛搜索（预判并行实例用）。 */
    fun analyzeSmartOn(
        ctx: Context,
        idx: Int,
        fen: String,
        maxDepth: Int = xq.SmartSearch.MAX_DEPTH,
        watchdogMs: Long = xq.SmartSearch.WATCHDOG_MS,
        gate: (() -> Boolean)? = null
    ): UciEngine.Info? {
        val bad = illegalForEngine(fen)
        if (bad != null) {
            LogFile.w("Pikafish", "拒绝把不合法盘面发给引擎（$bad） fen=$fen")
            return null
        }
        val i = idx.coerceIn(0, INSTANCES - 1)
        val e = engine(ctx, i) ?: return null
        return try {
            val info = synchronized(locks[i]) {
                if (gate != null && !gate()) return@synchronized null
                e.searchSmart(fen, maxDepth, watchdogMs)
            }
            dropIfDead(i, e, "smart 搜索返回但进程已退出")
            info
        } catch (t: Throwable) {
            LogFile.w("Pikafish", "实例 #$i smart 搜索抛异常：$t fen=$fen")
            dropIfDead(i, e, "smart 搜索抛异常")
            null
        }
    }

    /** MultiPV 版：一次搜索拿前 multiPv 个候选（预判用它猜对手的应招）。不走电脑桥。 */
    fun analyzeMulti(ctx: Context, fen: String, ms: Long, depth: Int, multiPv: Int): List<UciEngine.Info> =
        analyzeMultiOn(ctx, 0, fen, ms, depth, multiPv)

    /** 指定实例做 MultiPV（预判把探测放在 1 号，0 号始终留给正式搜索）。 */
    fun analyzeMultiOn(ctx: Context, idx: Int, fen: String, ms: Long, depth: Int, multiPv: Int): List<UciEngine.Info> {
        val bad = illegalForEngine(fen)
        if (bad != null) {
            LogFile.w("Pikafish", "拒绝把不合法盘面发给引擎（$bad） fen=$fen")
            return emptyList()
        }
        val i = idx.coerceIn(0, INSTANCES - 1)
        val e = engine(ctx, i) ?: return emptyList()
        return try {
            val r = synchronized(locks[i]) { e.search(fen, depth, ms, multiPv) }
            dropIfDead(i, e, "MultiPV 搜索返回但进程已退出")
            r
        } catch (t: Throwable) {
            LogFile.w("Pikafish", "实例 #$i MultiPV 搜索抛异常：$t fen=$fen")
            dropIfDead(i, e, "MultiPV 搜索抛异常")
            emptyList()
        }
    }

    /**
     * 指定用第 idx 号实例搜一个局面（预判的两个候选各占一个实例并行搜）。
     * gate 在拿到锁之后、真正开搜之前再问一次：预判被打断时可能正好卡在等锁上，
     * 这时绝不能再开一次搜索把主线程堵住。
     */
    fun analyzeOn(
        ctx: Context,
        idx: Int,
        fen: String,
        ms: Long,
        depth: Int,
        gate: (() -> Boolean)? = null
    ): UciEngine.Info? {
        val bad = illegalForEngine(fen)
        if (bad != null) {
            LogFile.w("Pikafish", "拒绝把不合法盘面发给引擎（$bad） fen=$fen")
            return null
        }
        val i = idx.coerceIn(0, INSTANCES - 1)
        val e = engine(ctx, i) ?: return null
        return try {
            val info = synchronized(locks[i]) {
                if (gate != null && !gate()) return@synchronized null
                e.analyze(fen, depth = depth, movetimeMs = ms)
            }
            dropIfDead(i, e, "搜索返回但进程已退出")
            info
        } catch (t: Throwable) {
            LogFile.w("Pikafish", "实例 #$i 搜索抛异常：$t fen=$fen")
            dropIfDead(i, e, "搜索抛异常")
            null
        }
    }

    /** 是否已经因为环境问题放弃外部引擎 */
    val isDisabled: Boolean get() = disabled

    /**
     * Pikafish 对不合法 FEN 不是返回错误而是**当场退出**（NNUE ValidBB 校验直接杀进程）。
     * 所以在任何 position 命令发出去之前统一拦住：返回 null 表示盘面可以送，否则是原因。
     * 2026-12-18 23:08 真机：浮窗「算分」拿到一帧 33 子的残影盘面 → Pikafish 进程退出 →
     * 算分退回自研 d5，紧接着「自动」也被拖成自研引擎。入口拦截后任何调用方都杀不死引擎。
     */
    private fun illegalForEngine(fen: String): String? =
        AutoDriver.strictIllegalFen(fen)
            ?: if (!AutoDriver.plausibleFen(fen)) "盘面解析失败" else null

    fun shutdown() {
        synchronized(this) {
            for (i in 0 until INSTANCES) {
                try { engs[i]?.quit() } catch (_: Throwable) { }
                engs[i] = null
            }
        }
    }

    private fun extract(ctx: Context, asset: String, out: File) {
        out.parentFile?.mkdirs()
        val tmp = File(out.parentFile, out.name + ".tmp")
        ctx.assets.open(asset).use { input ->
            FileOutputStream(tmp).use { os ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    os.write(buf, 0, n)
                }
                os.flush()
            }
        }
        if (out.exists()) out.delete()
        if (!tmp.renameTo(out)) {
            tmp.copyTo(out, overwrite = true)
            tmp.delete()
        }
    }
}
