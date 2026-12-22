package com.xq.assist

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 实时盘面预览：自动下棋 / 帮我下 每次确认后的盘面发布到这里，主界面棋盘跟着刷新。
 *
 * 用户可在主界面进入「盘面纠错」逐格切换棋子；纠错后的盘面只用于主界面显示与
 * 手动求招/算分（gc.pos），不会反向改写自动驱动的识别结果——自动仍走自己的复核与兜底。
 */
object BoardPreview {
    /** 最近一次确认的完整 FEN（含走子方） */
    var fen by mutableStateOf("")
        private set

    /** 来源：「自动」或「帮我下」 */
    var source by mutableStateOf("")
        private set

    /** 用户是否已在本局面上手动改过棋子（下一条新盘面到达时清除） */
    var corrected by mutableStateOf(false)
        private set

    /** 每次发布/纠错自增，用来触发界面刷新与同步 */
    var revision by mutableStateOf(0)
        private set

    var updatedAt: Long = 0L
        private set

    fun publish(fen: String, src: String) {
        val board = fen.substringBefore(' ').trim()
        if (board.isEmpty()) return
        this.fen = fen
        source = src
        corrected = false
        updatedAt = System.currentTimeMillis()
        revision++
    }

    /** 用户在界面上逐格改过棋子后，把改好的盘面登记为当前预览（保留走子方）。 */
    fun markCorrected(newFen: String) {
        val board = newFen.substringBefore(' ').trim()
        if (board.isEmpty()) return
        val side = fen.substringAfter(' ', "w").substringBefore(' ').ifEmpty { "w" }
        fen = "$board $side - - 0 1"
        corrected = true
        updatedAt = System.currentTimeMillis()
        revision++
    }

    fun clear() {
        fen = ""
        source = ""
        corrected = false
        revision++
    }
}
