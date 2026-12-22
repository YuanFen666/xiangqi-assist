package com.xq.assist

import android.content.Context
import android.os.Handler
import android.os.Looper
import xq.Pc
import xq.Position
import xq.Reason

/**
 * 「帮我下」：用户自己下棋时，点一下浮窗按钮完成 读盘 → 修盘 → 引擎算一步 → 自动替你落子。
 *
 * 和「自动」的区别：这里只走这一手，走完就停，不会接着循环；想连下用「自动」。
 * 和主界面「求招」的区别：主界面求招算的是应用内那盘棋；这里算的是手机屏幕上真实的对局，
 * 所以要先无障碍截帧、识别成 FEN，算完再通过无障碍点击棋盘上的起点和落点。
 */
object Adviser {
    private const val TAG = "Adviser"
    private const val READ_WINDOW_MS = 5000L
    private const val MAX_READ_TRIES = 40
    private const val VERIFY_TRIES = 6

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var busy = false

    @Volatile
    private var busyAt = 0L

    @Volatile
    private var askGen = 0

    /** 玩家永远在下方（JJ 的固定布局），帅/将位置更靠下的那一方就是我方 */
    fun mySide(pos: Position): Int {
        var redK = -1
        var blackK = -1
        for (sq in 0 until 90) {
            val p = pos.b[sq]
            if (p == 0 || Pc.type(p) != Pc.K) continue
            if (Pc.side(p) == Pc.RED) redK = sq else blackK = sq
        }
        val rk = if (redK >= 0) redK / 9 else -1
        val bk = if (blackK >= 0) blackK / 9 else 10
        return if (rk > bk) Pc.RED else Pc.BLACK
    }

    /**
     * @param place true = 算完自动替你落子一手（「帮我下」）；
     *              false = 纯支招，只把建议走法、评分和来源写进浮窗，绝不点棋盘。
     */
    fun ask(ctx: Context?, place: Boolean = true) {
        val now = System.currentTimeMillis()
        if (busy && now - busyAt < 12000L) {
            HintBus.plain("上一手还在想，稍等一下")
            return
        }
        if (AutoDriver.running) {
            HintBus.plain("自动下棋进行中，先关掉「自动」再让我走一步")
            return
        }
        if (AutoTapService.current() == null) {
            HintBus.plain("无障碍没开，读不到棋盘也点不了棋盘")
            return
        }
        val c = ctx ?: AppCore.gc.appCtx
        if (c == null) {
            HintBus.plain("还没初始化，先打开一次象棋助手")
            return
        }
        val gc = AppCore.gc
        gc.appCtx = c
        busy = true
        busyAt = now
        val gen = ++askGen
        HintBus.plain("正在读盘…")
        readLoop(c, gc, gen, now, 0, "", 0, "", place)
    }

    /**
     * 求招以前只抓一帧、只收引擎已经「稳定」的盘面：引擎要同一组识别码连续三帧一致才算稳定，
     * 求招第一下几乎必被当成「没找到棋盘」；偶尔原始误读（三红炮、同色换子）也没人修。
     * 现在像自动下棋一样循环读：允许收候选帧，先交给 AutoDriver.fixForAdvice 修复，
     * 合法且引擎已稳定的原始读数立刻用；修过的或还没稳定的候选要连续两帧一致才用。
     * 整个读盘窗口最多 5 秒，超时把最后一次失败原因原样告诉用户。
     */
    private fun readLoop(
        c: Context,
        gc: GameController,
        gen: Int,
        startedAt: Long,
        tries: Int,
        lastCandidate: String,
        hits: Int,
        lastNote: String,
        place: Boolean
    ) {
        if (gen != askGen) return
        val elapsed = System.currentTimeMillis() - startedAt
        if (elapsed > READ_WINDOW_MS || tries >= MAX_READ_TRIES) {
            busy = false
            val why = lastNote.ifEmpty { "没找到棋盘" }
            LogFile.w(TAG, "读盘失败：$why（${elapsed}ms 内读了 $tries 帧）")
            HintBus.plain("读盘失败：$why（对准棋盘再点一次）")
            return
        }
        AutoReader.readOnce(c, allowProvisional = true) { shot, detail ->
            if (gen != askGen) return@readOnce
            if (shot == null) {
                val fatal = detail == "未标定角点，请先点标定" || detail == "无障碍服务未开启" ||
                    detail.startsWith("横屏帧") || detail.startsWith("识别异常") || detail == "预算用完"
                if (fatal) {
                    busy = false
                    LogFile.w(TAG, "读盘失败：$detail")
                    HintBus.plain("读盘失败：$detail（对准棋盘再点一次）")
                    return@readOnce
                }
                val delay = when (detail) {
                    "正在读" -> 100L
                    "ok-槽满丢弃" -> 260L
                    else -> 160L
                }
                main.postDelayed({
                    readLoop(c, gc, gen, startedAt, tries + 1, lastCandidate, hits, detail.ifEmpty { "没找到棋盘" }, place)
                }, delay)
                return@readOnce
            }
            val mine = AutoDriver.sideOf(shot.grid)
            val fix = try { AutoDriver.fixForAdvice(shot.fen, mine) } catch (_: Throwable) { null }
            if (fix == null) {
                val why = AutoDriver.strictIllegalFen(shot.fen) ?: "盘面不合理"
                if (tries == 0 || why != lastNote) LogFile.w(TAG, "候选盘面没修好（$why）：${shot.fen}")
                main.postDelayed({
                    readLoop(c, gc, gen, startedAt, tries + 1, "", 0, why, place)
                }, 140L)
                return@readOnce
            }
            val board = fix.fen.substringBefore(' ')
            val stableNow = fix.how.isEmpty() && shot.recognized
            val nextHits = if (board == lastCandidate) hits + 1 else 1
            if (!stableNow && nextHits < 2) {
                val note = if (fix.how.isEmpty()) "盘面还没稳定" else fix.how
                main.postDelayed({
                    readLoop(c, gc, gen, startedAt, tries + 1, board, nextHits, note, place)
                }, 130L)
                return@readOnce
            }
            val finalFen = "$board ${if (mine == Pc.RED) "w" else "b"} - - 0 1"
            if (fix.how.isNotEmpty()) {
                LogFile.w(TAG, "盘面已修正（${fix.how}）：${shot.fen.substringBefore(' ')} → $board")
            }
            LogFile.w(
                TAG,
                "读到盘面 $finalFen 低置信=${shot.low} 读取帧数=${tries + 1}" +
                    if (stableNow) "" else " 连续确认=$nextHits 帧"
            )
            busyAt = System.currentTimeMillis()
            HintBus.plain("已读稳，正在想下一步…")
            val pos = Position(finalFen)
            pos.side = mine
            gc.loadFen(finalFen, shot.low)
            gc.pos.side = pos.side
            BoardPreview.publish(finalFen, "帮我下")
            val grid = shot.grid
            LogFile.w(
                TAG,
                "开始算招，我方=${if (mine == Pc.RED) "红" else "黑"}（${if (place) "算完会替你走这一手" else "只支招，不点棋盘"}）"
            )
            gc.compute(AppCore.scope, playInternally = false) { pick ->
                if (gen == askGen) afterCompute(c, gen, grid, finalFen, pick, place)
            }
        }
    }

    /** 引擎算完：校验着法合法后，用无障碍点棋盘起点和落点，只走这一手 */
    private fun afterCompute(c: Context, gen: Int, grid: xq.vision.BoardGrid, fen: String, pick: EnginePick, place: Boolean) {
        val h = pick.hint
        if (h == null || h.move == 0) {
            busy = false
            LogFile.w(TAG, "没算出着法，不动棋子")
            HintBus.plain("引擎没算出着法，没动棋子")
            return
        }
        val from = h.move shr 8
        val to = h.move and 255
        if (from !in 0..89 || to !in 0..89) {
            busy = false
            LogFile.w(TAG, "引擎着法越界 ${h.ucci}，不动棋子")
            HintBus.plain("算出的着法不对，没动棋子")
            return
        }
        if (AutoTapService.current() == null) {
            busy = false
            LogFile.w(TAG, "无障碍服务断开了，没法落子")
            HintBus.plain("无障碍断开了，没落子")
            return
        }
        val p = Position(fen)
        val legal = IntArray(192)
        val n = p.generateLegal(legal)
        var ok = false
        for (i in 0 until n) if (legal[i] == h.move) { ok = true; break }
        if (!ok) {
            busy = false
            LogFile.w(TAG, "引擎着法 ${h.ucci} 不在合法列表里，没动棋子")
            HintBus.plain("算出的着法不合法，没动棋子")
            return
        }
        val scoreText = xq.EvalText.scoreLabel(pick.redCp, pick.mateRed)
        if (!place) {
            // 纯支招：走到这里只完成了合法着法校验，下面绝不调用 AutoPlayer.playMoveNow。
            busy = false
            LogFile.w(
                TAG,
                "只支招不出手：建议 ${h.chinese} ${h.ucci} 评分=$scoreText 深度=${h.depth} 来源=${pick.source} 红方视角=${pick.redCp} 杀=${pick.mateRed}"
            )
            HintBus.plain("建议走：${h.chinese}（${h.ucci}）　$scoreText　${pick.source} d${pick.depth}（只支招，没动棋子）")
            return
        }
        val after = Position(fen)
        after.doMove(h.move)
        val expected = after.toFen().substringBefore(' ')
        val base = fen.substringBefore(' ')
        busyAt = System.currentTimeMillis()
        LogFile.w(
            TAG,
            "代走一步：${h.chinese} ${h.ucci} 起点=$from 落点=$to 深度=${h.depth} 评分=$scoreText " +
                "来源=${pick.source} 红方视角=${pick.redCp} 杀=${pick.mateRed}"
        )
        HintBus.plain("正在落子：${h.chinese}…")
        AutoPlayer.playMoveNow(grid, from, to) { sent ->
            if (gen != askGen) return@playMoveNow
            if (!sent) {
                busy = false
                LogFile.w(TAG, "落子失败：无障碍服务可能断开了")
                HintBus.plain("落子失败：无障碍服务可能断开了")
            } else {
                LogFile.w(TAG, "已发出落子点击 ${h.ucci}，等待复查盘面")
                verifyMove(c, gen, base, expected, h, 0, pick)
            }
        }
    }

    /** 落子后复查几帧：读到预期盘面 = 走成；一直是原盘面 = 没走成（多半还没轮到我方或点击被吞） */
    private fun verifyMove(c: Context, gen: Int, baseBoard: String, expectedBoard: String, h: Reason.Hint, attempt: Int, pick: EnginePick) {
        if (gen != askGen) return
        busyAt = System.currentTimeMillis()
        if (attempt >= VERIFY_TRIES) {
            busy = false
            LogFile.w(TAG, "落子后复查：盘面一直是 $baseBoard，没变成预期 $expectedBoard")
            HintBus.plain("点了「${h.chinese}」但棋盘没变：可能还没轮到你走，或点击没生效")
            return
        }
        main.postDelayed({
            if (gen != askGen) return@postDelayed
            AutoReader.readOnce(c, allowProvisional = true) { shot, detail ->
                if (gen != askGen) return@readOnce
                val s = shot
                var board = s?.fen?.substringBefore(' ')?.trim() ?: ""
                if (s != null && board.isNotEmpty()) {
                    val fix = try { AutoDriver.fixForAdvice(s.fen, AutoDriver.sideOf(s.grid)) } catch (_: Throwable) { null }
                    if (fix != null) board = fix.fen.substringBefore(' ')
                }
                if (board == expectedBoard) {
                    busy = false
                    // 落子方 = 着法起点上的棋子颜色；用实际走的着法判断，不靠界面朝向猜。
                    val moverSide = runCatching {
                        val p = Position("$baseBoard w - - 0 1")
                        val piece = p.b[h.move shr 8]
                        if (piece != 0) xq.Pc.side(piece) else xq.Pc.RED
                    }.getOrDefault(xq.Pc.RED)
                    Timeline.record(
                        moverSide, h.chinese, h.ucci,
                        xq.EvalText.scoreLabel(pick.redCp, pick.mateRed), "帮我下", expectedBoard
                    )
                    LogFile.w(TAG, "落子成功：${h.chinese} ${h.ucci} 复查盘面=$board（第${attempt + 1}次读到）")
                    HintBus.plain("已帮你走：${h.chinese}（${h.ucci}）")
                    return@readOnce
                }
                if (board.isNotEmpty() && board != baseBoard) {
                    // 对方应得很快（或个别子被误读）：盘面已经离开原局面，不再重重点击，按已落子处理并留日志
                    busy = false
                    val moverSide2 = runCatching {
                        val p = Position("$baseBoard w - - 0 1")
                        val piece = p.b[h.move shr 8]
                        if (piece != 0) xq.Pc.side(piece) else xq.Pc.RED
                    }.getOrDefault(xq.Pc.RED)
                    Timeline.record(
                        moverSide2, h.chinese, h.ucci,
                        xq.EvalText.scoreLabel(pick.redCp, pick.mateRed), "帮我下", expectedBoard
                    )
                    LogFile.w(TAG, "落子后盘面已变化（不是精确的预期盘面）：实际=$board 预期=$expectedBoard 着法=${h.ucci}")
                    HintBus.plain("已帮你走：${h.chinese}（${h.ucci}）")
                    return@readOnce
                }
                if (attempt == 0) LogFile.w(TAG, "落子后复查第1帧：detail=$detail 盘面=${board.ifEmpty { "(空)" }} 期望=$expectedBoard")
                verifyMove(c, gen, baseBoard, expectedBoard, h, attempt + 1, pick)
            }
        }, if (attempt == 0) 650L else 330L)
    }
}
