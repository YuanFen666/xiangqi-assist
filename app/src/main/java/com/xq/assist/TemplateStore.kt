package com.xq.assist

import android.content.Context
import xq.vision.BoardVision
import xq.vision.BoardVision.Template

/** 从 assets/tpl/pieces.bin 读棋子模板（XQT1 二进制，48×48 双通道） */
object TemplateStore {
    private var cache: List<Template>? = null

    fun load(ctx: Context): List<Template> {
        cache?.let { return it }
        val bytes = ctx.assets.open("tpl/pieces.bin").use { it.readBytes() }
        val t = BoardVision.loadTemplates(bytes)
        cache = t
        return t
    }
}
