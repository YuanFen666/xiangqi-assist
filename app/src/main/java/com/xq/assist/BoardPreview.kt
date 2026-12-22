package com.xq.assist

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 实时盘面预览：自动下棋 / 帮我下 每次确认后的盘面发布到这里，主界面棋盘跟着刷新。
 *
 * 用户可在主界面进入「盘面纠错」逐格切换棋子；点「完成纠错」会把修正后的盘面回注
 * AutoDriver 作为基准，并把改过的格子作为固定纠正层套在后续识别帧上（直到子再动）。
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

    /**
     * 最近一次「原样识别」的盘面（不含用户逐格纠错）。
     * markCorrected 会改 fen，但保留 rawBoard 不动，供 AutoDriver 算「哪几个格子被改过」，
     * 之后每帧识别到这些格子的同色错字时用人工答案覆盖。
     */
    var rawBoard by mutableStateOf("")
        private set

    var updatedAt: Long = 0L
        private set

    fun publish(fen: String, src: String) {
        val board = fen.substringBefore(' ').trim()
        if (board.isEmpty()) return
        this.fen = fen
        this.rawBoard = board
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
        rawBoard = ""
        source = ""
        corrected = false
        revision++
    }
}
