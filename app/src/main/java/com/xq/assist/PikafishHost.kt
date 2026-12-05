package com.xq.assist

import android.content.Context
import xq.UciEngine
import java.io.File
import java.io.FileOutputStream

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
                // 内存要省着用：JJ 是 Unity 大进程，Pikafish 再吃 64MB 哈希 + 双线程栈，
                // 12:56 那次思考了 13 秒后直接没了（NNUE 50MB + Hash 64MB，被系统回收）。
                // 单线程 + 16MB 哈希，d18 仍然稳，内存峰值降一半。
                if (!e.start(threads = 1, hashMb = 16, readyTimeoutMs = 20_000)) {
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
    fun analyze(ctx: Context, fen: String, ms: Long): UciEngine.Info? {
        return try {
            val e = engine(ctx) ?: return null
            val info = e.analyze(fen, depth = 22, movetimeMs = ms)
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
