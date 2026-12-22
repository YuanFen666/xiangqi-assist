package com.xq.assist

import android.content.Context
import xq.AdaptiveThink

/**
 * 自动下棋的思考策略开关（默认全开）：
 *  - adaptive：按开局/中局/残局与复杂度在用户档位内自动分配用时/深度；
 *  - openingBook：开局库命中免搜索直接出招（仍需通过 AutoDriver 的合法性/复查/安全审查）。
 * 两项都落 SharedPreferences("think_tuning")，重启/重装（保留数据）仍生效，可随时关回纯手动档位。
 */
object ThinkTuning {
    private const val PREFS = "think_tuning"
    private const val K_ADAPTIVE = "adaptive"
    private const val K_BOOK = "openingBook"

    @Volatile
    var adaptive: Boolean = true
        private set
    @Volatile
    var openingBook: Boolean = true
        private set

    fun load(ctx: Context) {
        val p = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        adaptive = p.getBoolean(K_ADAPTIVE, true)
        openingBook = p.getBoolean(K_BOOK, true)
    }

    fun setAdaptive(ctx: Context, on: Boolean) {
        adaptive = on
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(K_ADAPTIVE, on).apply()
        LogFile.w("ThinkTuning", "自适应思考 = $on")
    }

    fun setOpeningBook(ctx: Context, on: Boolean) {
        openingBook = on
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(K_BOOK, on).apply()
        LogFile.w("ThinkTuning", "开局库 = $on")
    }

    /** 生成计划：库命中且开关开启时计划里带 book；否则纯自适应/按设定。 */
    fun plan(fen: String, baseMs: Long, baseDepth: Int): AdaptiveThink.ThinkPlan =
        AdaptiveThink.plan(fen, baseMs, baseDepth, useBook = openingBook, adaptive = adaptive)
}
