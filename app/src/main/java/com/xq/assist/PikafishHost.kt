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
    @Volatile var enabled: Boolean = true
    @Volatile var lastError: String = ""
    @Volatile var okCount: Int = 0
}

object PikafishHost {

    private const val BIN = "pikafish"
    private const val NNUE = "pikafish.nnue"
    private const val MIN_NNUE = 10_000_000L

    @Volatile
    private var eng: UciEngine? = null

    @Volatile
    private var disabled = false

    /** 拿到一个可用引擎；首次调用会解包（约 50MB，几百毫秒） */
    fun engine(ctx: Context): UciEngine? {
        eng?.let { if (it.isRunning) return it }
        if (disabled) return null
        synchronized(this) {
            eng?.let { if (it.isRunning) return it }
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
                e.logger = { m -> LogFile.w("Pikafish", m) }
                // 强度：8 核机器上用 4 线程（留一半给 JJ 的 Unity 渲染和你自己的操作），
                // 64MB 哈希够开局到中局留下完整置换表。实测 d18 只要 0.8 秒，
                // 开 4 线程 + 3 秒思考能稳定到 d22~d25，棋力比单线程 d18 高一截。
                // 真机实测（i5 之外的这颗 8 核骁龙，5 秒一手）：
                //   4 线程 nps 707k / 6 线程 795k / 8 线程 938k，深度 4 线程 d20、6 线程 d23、8 线程 d21。
                // 8 线程把小核也塞满，深度反而不稳；6 线程是甜点。哈希 128MB 够开中局（hashfull 约 170/1000）。
                val cores = Runtime.getRuntime().availableProcessors()
                val threads = when { cores >= 8 -> 6; cores >= 6 -> 4; cores >= 4 -> 2; else -> 1 }
                val hashMb = if (cores >= 8) 128 else if (cores >= 4) 64 else 32
                LogFile.w("Pikafish", "启动参数：线程=$threads 哈希=${hashMb}MB 核心=$cores")
                if (!e.start(threads = threads, hashMb = hashMb, readyTimeoutMs = 20_000)) {
                    LogFile.w("Pikafish", "引擎启动失败（uci 握手没回），改用自研引擎")
                    e.quit()
                    disabled = true
                    null
                } else {
                    LogFile.w("Pikafish", "引擎已就绪：$bin")
                    eng = e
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
        val t0 = System.currentTimeMillis()
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(RemoteEngine.url).openConnection() as HttpURLConnection)
            conn.requestMethod = "POST"
            conn.connectTimeout = 2000
            conn.readTimeout = (ms + 5000).toInt()
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            val body = "{\"fen\":\"$fen\",\"ms\":$ms,\"depth\":$depth}"
            conn.outputStream.use { it.write(body.toByteArray()) }
            if (conn.responseCode != 200) {
                RemoteEngine.lastError = "http " + conn.responseCode
                return null
            }
            val txt = conn.inputStream.bufferedReader().readText()
            val mv = jstr(txt, "move") ?: return null
            if (mv.length < 4 || mv == "(none)") return null
            val sc = jint(txt, "score")
            val mate = jint(txt, "mate")
            val dp = jint(txt, "depth") ?: depth
            val pvTxt = jstr(txt, "pv").orEmpty()
            RemoteEngine.okCount++
            LogFile.w("RemoteEngine", "电脑算棋 ok 用时" + (System.currentTimeMillis() - t0) + "ms 深度" + dp)
            UciEngine.Info(mv, sc, mate, dp, if (pvTxt.isBlank()) emptyList() else pvTxt.split(" "), System.currentTimeMillis() - t0)
        } catch (t: Throwable) {
            RemoteEngine.lastError = t.toString()
            null
        } finally {
            try { conn?.disconnect() } catch (t: Throwable) { }
        }
    }

    fun analyze(ctx: Context, fen: String, ms: Long, depth: Int = 30): UciEngine.Info? {
        analyzeRemote(fen, ms, depth)?.let { return it }
        return try {
            val e = engine(ctx) ?: return null
            // depth 是「到这儿就可以停」的目标，movetime 是硬上限，谁先到谁停
            val info = e.analyze(fen, depth = depth, movetimeMs = ms)
            // 引擎中途死了（实测：喂进非法盘面后进程静默退出），下次调用必须重建，
            // 否则 eng 指向一个已死对象，会一直退回自研引擎。
            if (!e.isRunning) {
                LogFile.w("Pikafish", "引擎已退出，下次重新拉起")
                synchronized(this) { if (eng === e) eng = null }
            }
            info
        } catch (t: Throwable) {
            null
        }
    }

    /** 是否已经因为环境问题放弃外部引擎 */
    val isDisabled: Boolean get() = disabled

    fun shutdown() {
        synchronized(this) {
            eng?.quit()
            eng = null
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
