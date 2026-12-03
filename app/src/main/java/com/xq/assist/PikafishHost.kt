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
            val bin = File(dir, BIN)
            val nn = File(dir, NNUE)
            return try {
                if (!bin.exists() || bin.length() < 500_000) extract(ctx, "pik/$BIN", bin)
                if (!nn.exists() || nn.length() < MIN_NNUE) extract(ctx, "pik/$NNUE", nn)
                bin.setExecutable(true, false)
                val e = UciEngine(bin, dir, NNUE)
                if (!e.start(threads = 2, hashMb = 64, readyTimeoutMs = 20_000)) {
                    e.quit()
                    disabled = true
                    null
                } else {
                    eng = e
                    e
                }
            } catch (t: Throwable) {
                disabled = true
                null
            }
        }
    }

    /** 分析一个局面，失败返回 null */
    fun analyze(ctx: Context, fen: String, ms: Long): UciEngine.Info? {
        return try {
            engine(ctx)?.analyze(fen, depth = 22, movetimeMs = ms)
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
