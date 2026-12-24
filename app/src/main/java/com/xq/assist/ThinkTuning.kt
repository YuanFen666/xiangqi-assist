package com.xq.assist

import android.content.Context
/**
 * 自动下棋的辅助策略开关。固定思考档位与按档位的自适应分配已移除：
 * 搜索用时统一由 xq.SmartSearch 按主变质量收敛决定，这里只保留可关的开局库。
 */
object ThinkTuning {
    private const val PREFS = "think_tuning"
    private const val K_BOOK = "openingBook"

    @Volatile
    var openingBook: Boolean = true
        private set

    fun load(ctx: Context) {
        val p = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        openingBook = p.getBoolean(K_BOOK, true)
    }

    fun setOpeningBook(ctx: Context, on: Boolean) {
        openingBook = on
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(K_BOOK, on).apply()
        LogFile.w("ThinkTuning", "开局库 = $on")
    }

}
