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
    data class Entry(
        val ucci: String,
        val depth: Int,
        val cp: Int?,
        val mate: Int?,
        val pv: List<String>,
        /** 只有已确认收敛、或历史/内置的可信条目才能被 AutoDriver 使用。 */
        val verified: Boolean = false
    ) {
        /**
         * 棋谱开局库条目：BookTool 产出的那些，depth 固定填 99（为了永远过深度闸门），
         * 而且**没有评分、没有主变**。
         *
         * 实测（tools/BookVerify.java，2026-12-06）：手机外部文件里 3260 条 depth=99 的键
         * 和 APK 自带引擎库的 3260 条**完全重合**，其中 1214 条（37.2%）着法还不一样。
         * 原来 load() 是无条件 `map[key] = e`，外部文件后读 → 棋谱条目把引擎条目全盖掉，
         * 后果是：1214 个局面走棋谱着法而不是引擎 depth-20/24 的着法；3260 个局面没有 cp
         * （浮窗评分恒为「—」）；3260 个局面没有 PV（Ponder 拿不到 knownReply，预判命中率上不去）；
         * 而且 put() 里 `old.depth(99) >= e.depth` 恒成立，实战搜索结果永远写不进开局。
         *
         * 所以这类条目只能当「引擎库没覆盖到时的兜底」，绝不能盖掉带评分和主变的引擎条目。
         */
        val fromBook: Boolean get() = depth >= BOOK_DEPTH && cp == null && mate == null && pv.isEmpty()
    }

    private const val MAX = 20000
    private const val MAX_BYTES = 2_000_000L
    /** BookTool 写死的「棋谱库」深度标记，见 Entry.fromBook */
    private const val BOOK_DEPTH = 99
    private val map = LinkedHashMap<String, Entry>(512, 0.75f, false)
    @Volatile private var file: File? = null

    /** a 是否比 b 好。棋谱条目永远输给带评分/主变的引擎条目；同类里深的赢。 */
    private fun better(a: Entry, b: Entry): Boolean {
        if (a.fromBook != b.fromBook) return !a.fromBook
        if (a.verified != b.verified) return a.verified
        return a.depth > b.depth
    }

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
            ctx.assets.open("poscache.txt").bufferedReader().forEachLine { if (putLine(it, builtin = true)) builtin++ }
        }.onFailure { LogFile.w("PosCache", "APK 里没有自带局面缓存（可忽略）：${it.message}") }
        var external = 0
        if (f.exists()) {
            runCatching { f.forEachLine { if (putLine(it, builtin = false)) external++ } }
        }
        val nBook = synchronized(map) { map.values.count { it.fromBook } }
        val nScore = synchronized(map) { map.values.count { it.cp != null || it.mate != null } }
        LogFile.w(
            "PosCache",
            "载入局面缓存：APK 自带 $builtin 条 + 外部文件 $external 条 → 合并后 ${size()} 条" +
                "（其中棋谱兜底 $nBook 条、有评分 $nScore 条；被更好条目顶掉的 ${builtin + external - size()} 条）"
        )
    }

    private fun putLine(line: String, builtin: Boolean): Boolean {
        val t = line.split('|')
        if (t.size < 6) return false
        // 旧外部缓存无法证明来自已收敛搜索，尤其旧版曾把看门狗/中止结果写进来。
        // 内置库是离线校验过的；以后运行时落盘必须带 q1 质量标记。
        if (!builtin && t.getOrNull(6) != "q1") return false
        val e = Entry(
            t[1],
            t[2].toIntOrNull() ?: 0,
            t[3].toIntOrNull(),
            t[4].toIntOrNull(),
            t[5].split(' ').filter { it.length >= 4 },
            verified = true
        )
        // 0.3.82 及以前会把浅层 mate（置换表取回的估计，如 d5 mate15）当收敛结果落盘。
        // 0.3.83 起读盘时就丢掉这种条目：mate 必须被 depth >= 2|N|-1 证明（见 xq.MateSteps）。
        if (e.mate != null && !xq.MateSteps.proven(e.mate, e.depth)) return false
        // 不用无条件覆盖：外部文件后读，里面混着 3260 条没有评分/主变的棋谱条目，
        // 盖掉引擎库同键的条目会让评分恒为「—」、预判拿不到 knownReply。详见 Entry.fromBook。
        synchronized(map) {
            val old = map[t[0]]
            if (old == null || better(e, old)) map[t[0]] = e
        }
        return true
    }

    fun get(fen: String, minDepth: Int): Entry? {
        val k = key(fen)
        return synchronized(map) {
            map[k]?.takeIf {
                it.verified && it.depth >= minDepth && !it.fromBook &&
                    (it.mate == null || xq.MateSteps.proven(it.mate, it.depth))
            }
        }
    }

    fun put(fen: String, e: Entry) {
        if (e.ucci.length < 4 || e.depth <= 0 || !e.verified) return
        // 未证明的浅层 mate 不写缓存：否则下一手从缓存拿回来又显示一个跳变的步数。
        if (e.mate != null && !xq.MateSteps.proven(e.mate, e.depth)) return
        val k = key(fen)
        synchronized(map) {
            val old = map[k]
            // 原来这里是 `old.depth >= e.depth` 就退回：棋谱条目 depth=99 恒成立，
            // 实战搜索结果永远写不进开局，等于开局库把引擎锁死了。改成按 better() 比。
            if (old != null && !better(e, old)) return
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
                f.appendText("$k|${e.ucci}|${e.depth}|${e.cp ?: "-"}|${e.mate ?: "-"}|${e.pv.joinToString(" ")}|q1\n")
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
                        .append(e.pv.joinToString(" ")).append("|q1\n")
                }
            }
            f.writeText(sb.toString())
        }
    }
}
