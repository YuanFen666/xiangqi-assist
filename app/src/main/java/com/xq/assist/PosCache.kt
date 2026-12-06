package com.xq.assist

import android.content.Context
import java.io.File

/**
 * 局面缓存：盘面 + 轮到谁 → 引擎结论（着法 / 深度 / 评分 / 主变）。
 *
 * 深度够就直接用，不再开搜索。象棋里同一个开局变例会反复遇到，中局局面几乎不会重复，
 * 所以它救的是开局那十几步；中局命中率接近 0，这是它明确的天花板。
 *
 * 只用「深度 ≥ 当前档位目标深度」的条目，所以质量不会比现搜差：
 * 缓存里的结论本来就是同深度搜索的结果（预判那条路还会更深）。
 */
object PosCache {
    data class Entry(val ucci: String, val depth: Int, val cp: Int?, val mate: Int?, val pv: List<String>)

    private const val MAX = 20000
    private const val MAX_BYTES = 2_000_000L
    private val map = LinkedHashMap<String, Entry>(512, 0.75f, false)
    @Volatile private var file: File? = null

    /** 缓存键 = 盘面 + 轮到谁。走子方必须算进去，同一盘面红走黑走结论不同。 */
    fun key(fen: String): String {
        val p = fen.trim().split(Regex("\\s+"))
        val side = if (p.size > 1 && p[1].startsWith("b")) "b" else "w"
        return p[0] + " " + side
    }

    /**
     * 落在应用外部私有目录（和 xq.log 同一个目录），不是内部 filesDir。
     * 原因：外部私有目录能用 `adb push` 直接塞文件，开局库（棋谱离线生成的那份）
     * 才能不重新打包就换；内部 filesDir 在非 root 机器上 adb 写不进去。
     */
    fun load(ctx: Context) {
        val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        val f = File(dir, "poscache.txt")
        file = f
        // 先读 APK 里自带的那份（离线预热好的开局库），再读外部文件；外部文件优先，
        // 这样不重新打包就能用 adb push 换更大的库。
        var builtin = 0
        runCatching {
            ctx.assets.open("poscache.txt").bufferedReader().forEachLine { if (putLine(it)) builtin++ }
        }.onFailure { LogFile.w("PosCache", "APK 里没有自带局面缓存（可忽略）：${it.message}") }
        var external = 0
        if (f.exists()) {
            runCatching { f.forEachLine { if (putLine(it)) external++ } }
        }
        LogFile.w("PosCache", "载入局面缓存：APK 自带 $builtin 条 + 外部文件 $external 条")
    }

    private fun putLine(line: String): Boolean {
        val t = line.split('|')
        if (t.size < 6) return false
        val e = Entry(
            t[1],
            t[2].toIntOrNull() ?: 0,
            t[3].toIntOrNull(),
            t[4].toIntOrNull(),
            t[5].split(' ').filter { it.length >= 4 }
        )
        synchronized(map) { map[t[0]] = e }
        return true
    }

    fun get(fen: String, minDepth: Int): Entry? {
        val k = key(fen)
        return synchronized(map) { map[k]?.takeIf { it.depth >= minDepth } }
    }

    fun put(fen: String, e: Entry) {
        if (e.ucci.length < 4 || e.depth <= 0) return
        val k = key(fen)
        synchronized(map) {
            val old = map[k]
            if (old != null && old.depth >= e.depth) return   // 不拿浅的覆盖深的
            if (map.size >= MAX && !map.containsKey(k)) {
                // 满了就丢掉最早的一半，别让文件无限长
                val it = map.entries.iterator()
                var n = 0
                while (it.hasNext() && n < MAX / 2) {
                    it.next(); it.remove(); n++
                }
            }
            map[k] = e
        }
        val f = file ?: return
        runCatching {
            if (f.length() > MAX_BYTES) {
                rewrite()
            } else {
                f.appendText("$k|${e.ucci}|${e.depth}|${e.cp ?: "-"}|${e.mate ?: "-"}|${e.pv.joinToString(" ")}\n")
            }
        }
    }

    fun size(): Int = synchronized(map) { map.size }

    private fun rewrite() {
        val f = file ?: return
        runCatching {
            val sb = StringBuilder()
            synchronized(map) {
                for ((k, e) in map) {
                    sb.append(k).append('|').append(e.ucci).append('|').append(e.depth).append('|')
                        .append(e.cp ?: "-").append('|').append(e.mate ?: "-").append('|')
                        .append(e.pv.joinToString(" ")).append('\n')
                }
            }
            f.writeText(sb.toString())
        }
    }
}
