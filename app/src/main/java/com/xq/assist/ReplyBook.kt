package com.xq.assist

import android.content.Context
import java.io.File

/**
 * 对手应招统计库：我方走完某一步之后，对手**实际**是怎么应对的。
 *
 * 为什么要它：预判（ponder）命中率实测只有 41.4%（12 命中 / 29 事件，tools/tmp/xq.log）。
 * 猜应招靠的是「我们那次搜索主变的第二步」——引擎眼里的最优应法。但真人对同一个局面
 * 往往有固定的走法（尤其开局和常见变例），引擎最优 ≠ 对手会走。Ponder.kt 的注释里记着
 * 「只猜主变第二步时实测命中率 27%」，加 MultiPV 2 后到 41.4%，提升有限就是因为两个候选
 * 全都来自引擎，没有一个是「这个人上次就这么走过」。
 *
 * 所以这里把每次「我方落子后的局面 → 对手实际应招」记下来；下次再走到同一个局面，
 * 预判候选优先用历史上真出现过的应招，引擎主变退为备选。
 *
 * 存盘放在外部私有目录（和 poscache.txt / xq.log 同一个目录，能用 adb push 直接换），一行一条：
 *   键|ucci|次数        键 = PosCache.key(fen) = 盘面 + 轮到谁
 */
object ReplyBook {
    private const val MAX_KEYS = 4000
    private const val MAX_REPLIES = 6
    private const val MAX_BYTES = 800_000L
    private val map = LinkedHashMap<String, LinkedHashMap<String, Int>>(256, 0.75f, false)
    @Volatile private var file: File? = null

    fun load(ctx: Context) {
        val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        val f = File(dir, "replybook.txt")
        file = f
        var n = 0
        if (f.exists()) {
            runCatching { f.forEachLine { if (putLine(it)) n++ } }
                .onFailure { LogFile.w("ReplyBook", "读对手应招统计失败（可忽略）：${it.message}") }
        }
        val keys = synchronized(map) { map.size }
        val kinds = synchronized(map) { map.values.sumOf { it.size } }
        LogFile.w("ReplyBook", "载入对手应招统计：$n 行 → $keys 个局面 / $kinds 种应招")
    }

    private fun putLine(line: String): Boolean {
        val t = line.split('|')
        if (t.size < 3) return false
        val ucci = t[1]
        val c = t[2].toIntOrNull() ?: return false
        if (ucci.length < 4 || c <= 0) return false
        synchronized(map) {
            val m = map.getOrPut(t[0]) { LinkedHashMap() }
            if (m.size >= MAX_REPLIES && !m.containsKey(ucci)) return false
            val old = m[ucci] ?: 0
            if (c > old) m[ucci] = c
        }
        return true
    }

    /** 记一次「我方走完 afterMyMoveFen 之后，对手走了 replyUcci」。返回这步累计出现次数，0 = 没记上。 */
    fun record(afterMyMoveFen: String, replyUcci: String): Int {
        if (replyUcci.length < 4) return 0
        val k = PosCache.key(afterMyMoveFen)
        val f = file
        var now = 0
        synchronized(map) {
            val m = map.getOrPut(k) { LinkedHashMap() }
            // 每个局面最多留 6 种应招：再多也猜不过来，超出的新走法直接不记
            if (!m.containsKey(replyUcci) && m.size >= MAX_REPLIES) return 0
            now = (m[replyUcci] ?: 0) + 1
            m[replyUcci] = now
            if (map.size > MAX_KEYS) {
                // 满了就丢最老的那个局面，别让文件无限长
                val it = map.entries.iterator()
                if (it.hasNext()) {
                    it.next(); it.remove()
                }
            }
        }
        if (f != null) {
            runCatching {
                if (f.length() > MAX_BYTES) rewrite() else f.appendText("$k|$replyUcci|$now\n")
            }
        }
        return now
    }

    /** 这个局面下对手最常走的前 n 步应招（按出现次数降序），没有就空列表。 */
    fun top(afterMyMoveFen: String, n: Int): List<String> =
        synchronized(map) {
            map[PosCache.key(afterMyMoveFen)]
                ?.entries?.sortedByDescending { it.value }?.take(n)?.map { it.key }
                ?: emptyList()
        }

    fun count(afterMyMoveFen: String, ucci: String): Int =
        synchronized(map) { map[PosCache.key(afterMyMoveFen)]?.get(ucci) ?: 0 }

    fun size(): Int = synchronized(map) { map.size }

    private fun rewrite() {
        val f = file ?: return
        runCatching {
            val sb = StringBuilder()
            synchronized(map) {
                for ((k, m) in map) {
                    for ((u, c) in m) sb.append(k).append('|').append(u).append('|').append(c).append('\n')
                }
            }
            f.writeText(sb.toString())
        }
    }
}
