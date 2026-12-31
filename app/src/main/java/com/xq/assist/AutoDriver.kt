package com.xq.assist

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import xq.Engine
import xq.Notation
import xq.Pc
import xq.Position
import xq.vision.BoardGrid

/**
 * 自动下棋循环。
 *
 * 一轮 = 抓屏识别 → 判断「我方是哪一边」→ 引擎算一步 → 用识别出的网格点两下（起点、落点）
 *      → 等落子动画 → 再抓一次，确认盘面真的变了 → 等对手。
 *
 * 判断我方的办法：JJ 永远把玩家放在棋盘下方，所以看帅/将谁在下面，谁就是我方。
 * 这条规则不需要额外配置，换边、换局都自洽。
 *
 * 判断「该我走」不靠棋谱轮次，只靠盘面变化：只要盘面变了就认为轮到我了；走完之后先把
 * lastFen 更新成「走后读到的盘面」，这样不会把自己刚走的那一步当成对手走棋而连走两次。
 *
 * 三重自愈（都是踩过坑才加的）：
 *  1. `gen` 代号：stop/start 只递增代号，旧的回调一律作废，不用 removeCallbacksAndMessages(null)
 *     （那会把别的模块挂在主线程的回调一起清掉，浮窗恢复就可能被误删）。
 *  2. 前台守卫：只在 `cn.jj.chess` 在前台时才动。否则切回助手主界面时会去读「我们自己的棋盘」，
 *     越读越乱（实测踩过：面板显示「出招 c6i6」，其实是在给自家界面走棋）。
 *  3. 心跳 + 思考看门狗：每 3 秒打一条「心跳」日志；「思考中」超过 8 秒没结果就跳过本轮，
 *     保证任何一步卡住都不会让整局停摆。
 */
object AutoDriver {

    private const val TAG = "AutoDriver"
    private const val JJ_PKG = "cn.jj.chess"

    /** 标准开局（红在下）。执黑时第一手是红方走，我们不能抢着动 */
    internal val OPENING_FEN = xq.vision.OPENING_FEN

    /** 结算界面「再来一局」按钮中心（1240x2772 实测：预览 (413,1560) × 1.505） */
    private const val BTN_REMATCH_X = 621f
    private const val BTN_REMATCH_Y = 2435f
    private const val BTN_START_X = 617f
    private const val BTN_START_Y = 1869f

    @Volatile
    var running: Boolean = false
        private set

    private val main = Handler(Looper.getMainLooper())

    /** 代号：每次 start/stop 自增，所有延时回调都带着发起时的代号，代号不符就直接返回 */
    @Volatile
    private var gen = 0

    private var lastFen = ""
        set(v) {
            field = v
            // 基准丢了（换局 / 重读 / 认不出）就意味着局面历史对不上了，清空重来，
            // 否则上一局残留的键会让这一局误判成「长将」。
            if (v.isEmpty()) { fenHist.clear(); ownCheckRun = 0 }
        }

    /**
     * 主界面逐格手动纠错的回注（「回注自动驱动基准」）。
     * manualFen：用户点「完成纠错」时校正好的盘面（含我方执子方后缀），下次 start 直接拿它当基准；
     * manualOverrides：被改的格子 → 人工认定的棋子字符。之后每帧原样识别在这些格子读出同色错字时，
     * 用人工答案覆盖（子走开后基准里该格已不是这颗子，覆盖自动失效，不会把旧子贴回去）。
     */
    @Volatile
    private var manualFen = ""
    private var manualMine = -1
    private val manualOverrides = HashMap<Int, Char>()
    /** 纠正层命中日志上限：每回注一次最多打 8 行，避免每帧刷屏。 */
    private var overlayHitLogs = 0

    private fun sameFenColor(a: Char, b: Char): Boolean =
        a.isUpperCase() == b.isUpperCase() && a != '0' && b != '0' && a != ' ' && b != ' '

    /** 90 格字符盘（空=' '）→ 压缩 FEN 的盘面段。和 [fenBoard] 互逆，空位写数字。 */
    private fun boardToFen(b: CharArray): String {
        val sb = StringBuilder(90)
        for (rank in 0 until 10) {
            var empty = 0
            for (file in 0 until 9) {
                val ch = b[rank * 9 + file]
                if (ch == ' ' || ch == '0') { empty++; continue }
                if (empty > 0) { sb.append(empty); empty = 0 }
                sb.append(ch)
            }
            if (empty > 0) sb.append(empty)
            if (rank < 9) sb.append('/')
        }
        return sb.toString()
    }

    /** 给一帧识别结果套上「人工纠错格」。 [lastFen] 是当前确认的基准（人工纠错后是校正盘面）。 */
private fun applyManualOverlay(shot: AutoReader.Shot): AutoReader.Shot {
    if (manualOverrides.isEmpty()) return shot
    val raw = shot.fen
    val board = fenBoard(raw)
    if (board.size != 90) return shot
    // 基准暂时为空（看门狗复位/刚启动）时，仅按同色错字原位纠正；
    // 有基准时还要求「基准里那颗子还在原位」，子被吃/走开后不再把旧子贴回来。
    val hasBase = fenBoard(lastFen).let { it.size == 90 && it.any { c -> c != ' ' } }
    val actual = if (hasBase) fenBoard(lastFen) else board
        var changed = 0
        for ((sq, want) in manualOverrides) {
            if (sq !in board.indices || want == ' ' || want == '0') continue
            // 基准里那颗子还在原位才覆盖；子被吃/走开后不再把旧子贴回来。
            if (actual[sq] != want) continue
            val got = board[sq]
            if (got == want) continue
            // 只纠「同色认成另一种子」；读到空/对色可能真被吃，让正常合法着法流程处理。
            if (!sameFenColor(got, want)) continue
            board[sq] = want
            changed++
        }
        // 我方刚把一颗被纠错的子走出去：确认基准还没翻（lastFen 里它仍在起点），
        // 复查帧在落点仍可能把同色错读（黑车→黑卒）。只要落点读到的是「同色非空错字」就按人工答案补上；
        // 读到空说明点击没生效/还在动画里，绝不补（否则会把空落点补成子，误判走成）。
        val ownFrom = lastOwnFrom
        val ownTo = lastOwnTo
        val movedWant = if (ownFrom in 0..89) manualOverrides[ownFrom] else null
        if (movedWant != null && ownTo in 0..89 && ownTo != ownFrom &&
            actual[ownFrom] == movedWant && movedWant != ' ' && movedWant != '0'
        ) {
            val got = board[ownTo]
            if (got != movedWant && sameFenColor(got, movedWant)) {
                board[ownTo] = movedWant
                changed++
            }
        }
        if (changed == 0) return shot
        val rawHead = raw.substringBefore(' ')
        if (overlayHitLogs < 8) {
            overlayHitLogs++
            LogFile.w(TAG, "人工纠正层生效：按纠错基准覆盖 $changed 格 raw=$rawHead → ${boardToFen(board)}")
        }
        return shot.copy(fen = boardToFen(board) + raw.removePrefix(rawHead))
    }

    /** 我方走成了 from→to：被纠错的棋子走到新格，纠正层跟着搬过去。 */
    private fun moveManualOverlay(from: Int, to: Int) {
        val moved = manualOverrides[from] ?: return
        manualOverrides.remove(from)
        manualOverrides[to] = moved
    }

private fun clearManualState() {
    manualFen = ""
    manualMine = -1
    manualOverrides.clear()
    overlayHitLogs = 0
}

/** 人工纠错基准跟着已确认盘面/落子期望走：停止后再启动（含中途停再开）仍从最新校正盘面续上。 */
private fun syncManualBase(fen: String) {
    if (manualFen.isNotEmpty()) manualFen = fen
}

    /**
     * 主界面点「完成纠错」调用：校验并把修正后的盘面回注为自动驱动的基准。
     * @param fen 校正后的完整 FEN（走子方后缀沿用预览的我方执子方）
     * @param rawBoard 纠错前的原样识别盘面（算哪几个格子被改过）
     * @return null=成功；非空=失败原因（此时旧基准不动）
     */
    fun adoptManualBoard(fen: String, rawBoard: String = ""): String? {
        // fen / rawBoard 都是压缩 FEN 盘面（如 "cnbakabnr/..."），先展开成 90 格逐格比较。
        val pieces = fenBoard(fen)
        if (pieces.size != 90) return "盘面展开后不是 90 格（当前 ${pieces.size} 格）"
        val piecesFen = boardToFen(pieces)
        val side = if (fen.contains(" b ")) Pc.BLACK else Pc.RED
        val norm = "$piecesFen ${if (side == Pc.RED) "w" else "b"} - - 0 1"
        val pos = try { Position(norm) } catch (t: Throwable) { return "盘面解析失败：${t.message}" }
        if (!hasBothKings(pos)) return "缺帅或将，先补齐再回注"
        if (running) {
            LogFile.w(TAG, "手动纠错回注时自动正在运行，先停下再换基准")
            stop()
        }
        // 没有原样识别盘面（如启动后就在看默认开局图直接手改）时以改后盘面自己为底；
        // 此时算不出「哪几格被改」，只建立基准，不套纠正层。
        val raw = if (rawBoard.trim().isEmpty()) pieces else fenBoard(rawBoard)
        manualOverrides.clear()
        overlayHitLogs = 0
        if (raw.size == 90 && rawBoard.trim().isNotEmpty()) {
            for (sq in 0 until 90) {
                // 只记录「改成另一颗子」的格；改成空位不能当纠正层（会把对手真走进该格的子抹掉）。
                if (raw[sq] != pieces[sq] && pieces[sq] != ' ') manualOverrides[sq] = pieces[sq]
            }
        }
        manualFen = norm
        manualMine = side
        val edits = if (manualOverrides.isEmpty()) "无（与原样识别一致）"
        else manualOverrides.entries.sortedBy { it.key }.joinToString(" ") { (sq, ch) ->
            val rawCh = if (sq in raw.indices && raw[sq] != ' ') raw[sq] else '.'
            "(${sq / 9},${sq % 9})${rawCh}→${ch}"
        }
        LogFile.w(
            TAG,
            "手动纠错已回注自动基准：覆盖 ${if (manualOverrides.isEmpty()) 0 else manualOverrides.size} 格 我方=${sideName(side)} 基准=$norm 修改=$edits"
        )
        return null
    }

    /**
     * 已确认过的局面键（FEN 的盘面部分），按时间顺序。
     *
     * 长将判负是中国象棋规则：一方连续将军让局面反复出现，判**将军方**负。
     * 引擎自己的重复检测要么当和棋（Pikafish 之外的自研引擎原来就是 `return 0`）、
     * 要么在残局里深度不够看不见，所以这里在 app 层自己判一次，落子前就把长将那步换掉。
     * 「已确认」= 通过了 [plausible] / 合法着法解释 / 非法盘面体检的那些帧。
     */
    private val fenHist = ArrayList<String>(512)
    /** 我方连续主动将军的已确认手数。第三将起对任何来源的首选都做复审。 */
    private var ownCheckRun = 0
    /** 最近一次实际点下并确认走成的我方着法是否将军。 */
    private var lastOwnGaveCheck = false

    /** 把一个已确认的局面记进历史（连续重复的同一局面只记一条）。 */
    private fun notePosition(fen: String) = xq.Repetition.note(fenHist, fen)

    /**
     * 这步走完会不会让我方构成「长将」（中国象棋规则：长将判负）。
     * 判据和循环奇偶推导见 [xq.Repetition.wouldPerpetualCheck]。
     */
    private fun wouldPerpetualCheck(pos: Position, move: Int, mine: Int): Boolean =
        xq.Repetition.wouldPerpetualCheck(pos, move, mine, fenHist)

    /**
     * 长将时换一招：让引擎给前三名，挑第一个不构成重复将军的。
     * 前三名全都在长将就返回 0（照原招走，宁可犯规也不走更臭的棋）。
     */
    private fun pickNonPerpetual(
        ctx: Context?, fen: String, thinkMs: Long, wantDepth: Int,
        pos: Position, mine: Int, avoid: Int
    ): Int {
        if (ctx == null) return 0
        val list = try { PikafishHost.analyzeMulti(ctx, fen, thinkMs, wantDepth, 3) } catch (t: Throwable) { emptyList() }
        for (info in list) {
            if (info.bestMove.length < 4) continue
            val m = try { Notation.parseUcci(pos, info.bestMove) } catch (t: Throwable) { 0 }
            if (m == 0 || m == avoid) continue
            if (wouldPerpetualCheck(pos, m, mine)) continue
            if (xq.Repetition.wouldPerpetualChase(pos, m, mine, fenHist)) continue
            return m
        }
        return 0
    }

    /** 走完 [move] 后的局面是否已经在历史里出现过（重复局面；三次重复即和棋）。 */
    private fun wouldRepeatPosition(pos: Position, move: Int): Boolean {
        if (fenHist.isEmpty()) return false
        return try {
            val p2 = pos.clone()
            p2.doMove(move)
            fenHist.contains(p2.toFen().substringBefore(' '))
        } catch (_: Throwable) { false }
    }

    /**
     * 0.3.86 求胜：首选会走回历史局面（重复=和棋）时，让引擎多给 5 个候选，
     * 挑第一个「不重复、不构成长将长捉、通过安全审查、评分不比第一名差超过 40 厘兵」的备选。
     * 返回 0 表示没有合格备选（照原招走）。
     */
    private fun pickNonRepeating(
        ctx: Context?, fen: String, searchMs: Long, wantDepth: Int,
        pos: Position, mine: Int, avoid: Int
    ): Int {
        if (ctx == null) return 0
        val ranked = try { PikafishHost.analyzeMulti(ctx, fen, searchMs, wantDepth, 5) } catch (_: Throwable) { emptyList() }
        val top = ranked.firstOrNull() ?: return 0
        for (ai in ranked) {
            val am = try { Notation.parseUcci(pos, ai.bestMove) } catch (_: Throwable) { 0 }
            if (am == 0 || am == avoid) continue
            if (wouldRepeatPosition(pos, am)) continue
            if (wouldPerpetualCheck(pos, am, mine)) continue
            if (xq.Repetition.wouldPerpetualChase(pos, am, mine, fenHist)) continue
            if (!xq.CheckCadence.allowsAlternative(top.scoreCp, top.mateIn, ai.scoreCp, ai.mateIn)) continue
            val verdict = try { xq.MoveSafety.review(fen, am, mine) } catch (_: Throwable) { null }
            if (verdict?.ok != true) continue
            LogFile.w(TAG, "求胜避重复：${Notation.ucci(avoid)} 会走回历史局面，改走 ${Notation.ucci(am)}（首选评${top.scoreCp ?: "?"}/杀${top.mateIn ?: "?"}，备选评${ai.scoreCp ?: "?"}/杀${ai.mateIn ?: "?"}）")
            return am
        }
        return 0
    }

    /** 走这步后是否将军、是否直接将死（不修改调用方局面）。 */
    private fun checkAndMate(pos: Position, move: Int, mine: Int): Pair<Boolean, Boolean> {
        return try {
            val p = pos.clone()
            p.side = mine
            p.doMove(move)
            val gives = p.inCheck(1 - mine)
            Pair(gives, gives && !p.hasLegalMove())
        } catch (_: Throwable) { Pair(false, false) }
    }

    /**
     * 预判/局面缓存/真搜给的首选都只代表「单次搜索的第一名」，没有当前对局完整历史。
     * 我方已经连续将军两手时，第三手若仍只是将军而非绝杀，先用当前局面多候选复审：
     * 只接受不继续将军、通过完整安全审查且不构成重复长将/长捉、评分接近首选的最高排名备选。
     */
    private fun auditReusedChoice(
        ctx: Context?, fen: String, searchMs: Long, wantDepth: Int,
        pos: Position, mine: Int, chosen: Int, source: String
    ): Int {
        if (ctx == null || chosen == 0) return chosen
        val (gives, mate) = checkAndMate(pos, chosen, mine)
        if (!xq.CheckCadence.needsAlternative(ownCheckRun, gives, mate)) return chosen
        // 2026-12-23 真机：限制只查预判/缓存的旧条件让真搜反复炮8进1/退1 连将 6 手，
        // 每次都是 Pikafish 真搜首选，所以复审根本没跑。单次搜索同样没有连续将军历史，必须一视同仁。
        LogFile.w(TAG, "连续将军复审：$source 的 ${Notation.ucci(chosen)} 将是我方连续第 ${ownCheckRun + 1} 手将军（非绝杀），查当前局面多候选")
        val ranked = try {
            PikafishHost.analyzeMulti(ctx, fen, searchMs, wantDepth, 4)
        } catch (_: Throwable) { emptyList() }
        val top = ranked.firstOrNull()
        if (ranked.isEmpty() || top == null) {
            LogFile.w(TAG, "连续将军复审：拿不到多候选，保留 ${Notation.ucci(chosen)}")
            return chosen
        }
        for (ai in ranked) {
            val am = try { Notation.parseUcci(pos, ai.bestMove) } catch (_: Throwable) { 0 }
            if (am == 0 || am == chosen) continue
            val (aCheck, aMate) = checkAndMate(pos, am, mine)
            if (aCheck && !aMate) continue
            if (wouldPerpetualCheck(pos, am, mine)) continue
            if (xq.Repetition.wouldPerpetualChase(pos, am, mine, fenHist)) continue
            if (!xq.CheckCadence.allowsAlternative(top.scoreCp, top.mateIn, ai.scoreCp, ai.mateIn)) continue
            val verdict = try { xq.MoveSafety.review(fen, am, mine) } catch (_: Throwable) { null }
            if (verdict?.ok != true) continue
            LogFile.w(TAG, "连续将军复审换招：${Notation.ucci(chosen)} → ${Notation.ucci(am)}（首选评${top.scoreCp ?: "?"}/杀${top.mateIn ?: "?"}，备选评${ai.scoreCp ?: "?"}/杀${ai.mateIn ?: "?"}，非连续将军且安全）")
            return am
        }
        LogFile.w(TAG, "连续将军复审：没有评分接近且安全的非将备选，保留 ${Notation.ucci(chosen)}")
        return chosen
    }
    /** 现在轮到谁：0=不知道，Pc.RED / Pc.BLACK。只在盘面真的变了时才重算 */
    private var applied = 0
    private var turnFor = -1
    /** 上一帧→这一帧的差分结论（0=判不出），只用于日志 */
    private var lastFenMover = -1
    /** 这一局里有没有真见过对手落子。执黑时必须为 true 才允许我们动手（中途启动的兜底见 step 里那段） */
    private var sawOppMove = false
    /**
     * 硬闸门：走成一步之后置 true，必须先真看到对手走了一步才允许再走。
     *
     * 这是防「对方没走我却继续下」的最后一道独立防线。轮次判定（差分 / 将军关系 / 上一手光圈 /
     * 计时器）每一条都会因为动画、漏拍、误读而骗我们，只有「我们自己刚走完、对手还没回」这个
     * 状态是记账记出来的，不依赖任何识别。
     *
     * 放行只有两条路：① 差分证明对手走了一步（step 里的 moverByLegalMove 分支）；
     * ② 计时器连续 3 帧都判我方计时器在走（对手的时钟停了），说明对手早就走完了、只是我们没认出来。
     */
    private var needOppMove = false
    /** needOppMove 从什么时候开始（0 = 没在等），只用于日志和「等太久」的提示 */
    private var needOppSince = 0L
    /**
     * 硬闸门等不到「对手走了一步」的证据时，最多等这么久就放行试一手。
     *
     * 旧 3.1 计时器/光圈判定已整条移除，对手走子只看盘面变化（JjEngine.moveDetected），
     * 等不到证据时到这里放行试一手（21:12 用户截图：已等 17s，盘面明明是对手刚走完）。
     * 放行是安全的：真轮到对手时 JJ 会拒收这步点击，复查发现盘面没变就重试。
     */
    private val NEED_OPP_TIMEOUT_MS = 9000L
    /**
     * 0.3.84：思考耗时不超过这个值（预判命中 / 局面缓存 / 开局库 / 秒杀）时，跳过「出招前复查」的
     * 再次抓屏比对。盘面刚被确认为稳定（上一帧就是思考用的那一帧），几十毫秒内不可能又变一次；
     * 0.3.83 整局实测这一步中位约 194ms（抓屏 ~150ms + 取像素比对 ~40ms）。真搜仍照常复查。
     */
    private val RECHECK_SKIP_MS = 150L
    /**
     * 0.3.86 求胜：走完会回到历史局面（重复局面=和棋）时，若当前评分不低于这个值（走子方视角，厘兵）
     * 就不接受和棋，改从多候选里找不重复的备选。已经明显劣势（≤-25）时能守和就守和，不折腾。
     * 备选与首选的评分差上限复用 CheckCadence.NEAR_BEST_CP=40。
     */
    private val REPEAT_PLAYON_MIN_CP = -25
    /**
     * 0.3.87：预判命中时，如果预判实例已经搜到第 17 层以上，就不再「打断 + 丢弃 + 从 d1 重搜」，
     * 而是让它接着迭代到质量收敛（同一套 SmartSearch 闸门，深度不打折），最多再等这么多毫秒。
     * 0.3.86 整局实测：对手走了候选 40 次，其中 13 次预判已收敛（秒回）、26 次未收敛被丢弃后重搜；
     * 未收敛时预判多在第 18 层，距 d20 收敛只差 0.5~1.5 秒，而 0 号实例重搜一次中位 2.6 秒。
     * 0.3.92：3000 → 2000ms。0.3.91 整局 25 次命中里 9 次等满 3s 仍不收敛，再重搜叠看门狗要 12–13s；
     * 等 2s 不收敛就早点重搜。
     */
    private val PONDER_HIT_WAIT_MS = 2000L
    /** 预判命中时预判实例至少要到这一层，接着搜才划算（低于它接着搜也赶不上重搜） */
    private val PONDER_CONTINUE_MIN_DEPTH = 17
    /** 出招后 verify 连续读不到盘面的上限（约 12×1.2 秒）：到点交回主循环重新读盘，不再静默干等 */
    private val VERIFY_NULL_MAX = 12
    /** 最近一次启动预判时的「我方落子后」完整 FEN（轮到对手走），用来给对手的实际应招归档 */
    private var ponderFen = ""
    /** 已经为哪个「我方落子后局面」启动过预判（点完子立刻启动，走成确认时不重复启动） */
    private var ponderLaunchedFor = ""
    /** verify 里连续几次判定「我方那步还在动画里」，最多 3 次 */
    private var transitRetry = 0
    /** 出招后 verify 连续几次没拿到盘面（shot==null）：写日志/状态，到上限交回主循环，不再静默干等 */
    private var verifyNull = 0
    /** 出招后 verify 连续几次读到的盘面既不是「走成」也不是「原样」也不像对手合法应招（识别乱帧） */
    private var verifyShaky = 0
    /** 连续多少次「盘面变了但没有一步合法着法能解释」 */
    private var unexplained = 0
    /** 上一帧读到的盘面 + 连续读到同一盘面的次数：动画中间帧不算数 */
    private var stableFen = ""
    private var stableCount = 0
    /** 我方执哪一方，落子时记一次 */
    private var lastMine = -1
    /**
     * 我方最近一手从哪格走到哪格（90 格下标，-1 = 没有）。
     * 真机 20:31:02：黑车 e9→d9 已走成，下一帧却读到「d9 空、e9 是个黑卒」——
     * 己方走子动画的旧位残影（落点还没画/被认成卒，起点又出现一颗被认成卒的车）。
     * repairNoisyMove 把它当成「黑方又走了一步 d9→e9」，把基准改回旧位，随后对手走帅时整帧对不上，
     * 5 帧后弃基准，黑车在模型里变成卒，评分 +858 → -574。这里记住这一手，专门认这种残影。
     */
    private var lastOwnFrom = -1
    private var lastOwnTo = -1
    private var ghostSkip = 0
    private var ghostSkipAt = 0L
    /** 动效/暂定帧等待的日志限频；它们只是「还没看清」，绝不增加 unexplained。 */
    private var visualWaitLogAt = 0L
    /**
     * 上一次读到「已确认盘面」的时间（0 = 还没读到过）。
     * 2026-12-31 20:53 / 21:07 两次实测：对局结束后结算页（或「单机练习」弹窗）盖住棋盘，
     * 读屏要么被门控判成「吃子动效中」、要么是「判读不稳定」，两个分支原来都只是无限等待、
     * 不计数也不停 —— 自动就这么卡死（20:53 那次卡了 4 分多钟）。正常对局里两帧确认盘面之间
     * 最多隔几秒（吃子动效实测最长约 3.2 秒），所以超过 NO_BOARD_MAX_MS 没读到确认盘面就停自动。
     */
    private var lastGoodAt = 0L
    private val NO_BOARD_MAX_MS = 15000L
    /** 「点了没反应」时翻转轮次的次数，翻两次还不行才认输结束 */
    private var noEffectFlip = 0
    /** r27：上一次「点了没生效」翻转发生在什么时候（0 = 没翻转过） */
    private var noEffectAt = 0L
    /** r27：翻转那一刻的基准盘面，用来判断「对手是不是真的在走」 */
    private var noEffectFen = ""
    /** 「点了没生效」复读确认计数：第一次读到 before 先复读一次，仍不变才翻轮次 */
    private var noEffectPending = 0
    /** r27：翻转后等对手这么久盘面还没变，就认定是点击落空而不是轮次判错，翻回来重走 */
    private val NOEFFECT_FLIPBACK_MS = 12000L
    /** 从什么时候开始在等对手走（0 = 没在等），用于「等太久」才去查结算页 */
    private var waitSince = 0L
    private var retry = 0
    /** 连续多少帧读到的盘面几乎没变（结算页最典型的症状：棋盘还在，但一直不动） */
    private var stillCount = 0
    private var lastSeenFen = ""
    private var deadCount = 0
    private var badCount = 0
    /** 棋盘上子还在动/落子高亮时读出的盘面暂时不合法：从什么时候开始连续出现（0=没有） */
    private var invalidSince = 0L
    /** 连续不合法期间上一次写诊断日志的时间：日志仍每 0.5 秒留一条，但不拖慢重读 */
    private var invalidLogAt = 0L
    private var oppCheckCount = 0
    private var oppCheckFen = ""
    private var rematchTry = 0
    private var shotFail = 0

    /** 出招前复查抓屏失败已经重试了几次 */
    private var recheckRetry = 0

    private var ctxRef: Context? = null

    @Volatile
    private var thinkingAt = 0L
    @Volatile
    private var lastBeat = 0L
    @Volatile
    private var beatNote = "空闲"
    // 自动下棋不再有固定秒数/固定深度档位：由 xq.SmartSearch 按主变是否收敛决定何时停。
    /** 盘面没变时的轮询间隔 */
    var pollMs: Long = 150L
    /** 走完一步后等多久再抓屏（JJ 落子动画 + 高亮） */
    var settleMs: Long = 600L

    /** 状态回调，给浮窗显示用（主线程） */
    @Volatile
    var onStatus: ((String) -> Unit)? = null

    private fun later(delay: Long, block: () -> Unit) {
        val g = gen
        main.postDelayed({
            if (g == gen && running) block()
        }, delay)
    }

    /** 等对手时按已等时长逐步降频抓屏：前 4 秒仍 150ms 跟手，之后 300→600→1000ms，省电又不拖慢我方应招。 */
    private fun idleDelay(waited: Long): Long = when {
        waited < 4000L -> pollMs
        waited < 12000L -> maxOf(pollMs, 300L)
        waited < 30000L -> maxOf(pollMs, 600L)
        else -> maxOf(pollMs, 1000L)
    }

    fun start(ctx: Context) {
        if (running) return
        // 无障碍没连着就别起循环了：截屏全靠它，起了也只会读屏失败。
        // 以前这里不检查，读屏会挂起等 60 秒，用户看到的就是「点自动卡住、浮窗点了没反应」。
        if (AutoTapService.current() == null) {
            val msg = "无障碍服务未连接：请到系统设置 → 无障碍 → 已安装的服务 → 象棋助手 重新开启，再点「自动」"
            LogFile.w(TAG, "start() 中止：$msg")
            status(msg)
            HintBus.plain(msg)
            Toast.makeText(ctx.applicationContext, msg, Toast.LENGTH_LONG).show()
            return
        }
        ctxRef = ctx.applicationContext
        // 启动前读一次最新电池状态，别沿用上一轮最多 5 秒前的缓存。
        PowerGuard.load(ctx.applicationContext)
        PowerGuard.invalidate()
        PowerGuard.blockReason(ctx.applicationContext)?.let { why ->
            status("省电保护：$why")
            HintBus.plain(why)
            return
        }
        AutoReader.resetCache()
        AutoReader.loadSkin(ctx)
        ThinkTuning.load(ctx)
        PosCache.load(ctx)
        ReplyBook.load(ctx)
        Timeline.onAutoStart()
        // 预判专用的 1 号引擎实例提前在后台拉起来（首次要加载 50MB NNUE，1~3 秒），
        // 不然第一手预判会白等这段时间。
        Thread {
            try { PikafishHost.engine(ctx.applicationContext, 1) } catch (_: Throwable) { }
        }.apply { isDaemon = true; name = "engine1-warm" }.start()
        Ponder.abort()
        ponderLaunchedFor = ""
        lastFen = ""
        ownCheckRun = 0
        lastOwnGaveCheck = false
        retry = 0
        applied = 0
        noEffectPending = 0
        sawOppMove = false
        transitRetry = 0
            turnFor = -1
            lastMine = -1
        stillCount = 0
        lastSeenFen = ""
        deadCount = 0
        shotFail = 0
        recheckRetry = 0
        verifyNull = 0
        invalidSince = 0L
        invalidLogAt = 0L
        lastGoodAt = System.currentTimeMillis()
        needOppMove = false
        needOppSince = 0L
        thinkingAt = 0L
    // 主界面「完成纠错」回注的盘面优先于识别结果：本次启动直接拿它当基准，
    // 轮次按我方先走（Jj 会校验），后续每帧套人工纠正层。
    // 不在这里清 manualFen：它滚动保存「最新校正盘面」，启动后没走出任何一步就停/再开仍能用；
    // 走出被确认的变化由 syncManualBase 更新，换局/终局由 clearManualState 清除。
    val manualNow = manualFen
    if (manualNow.isNotEmpty()) {
        lastFen = manualNow
            stableFen = ""
            turnFor = manualMine
            lastMine = manualMine
            sawOppMove = true
            needOppMove = false
            LogFile.w(
                TAG,
                "按手动纠错基准启动：基准=$manualNow 覆盖格=${manualOverrides.size} 按我方先走（点击不生效会自行翻轮次）"
            )
        }
        gen++
        running = true
        AutoPlayer.toggle(true)
        // 前台服务：不加这个，ColorOS 在 JJ 前台时会把我们整进程冻结（实测过两次卡死）
        KeepAliveService.start(ctx)
        status("自动已开：正在读盘…")
        heartbeat()
        later(300L) { step() }
    }

    fun stop() {
        EvalBus.clear()
        running = false
        // 追踪器记的是「这一局的身份盘面」，停了就得扔：下一局（或用户手动读屏）看到的
        // 是另一个局面，旧的会一直拿一步合法着法去套，套不上才重新锚定，白白多跑一次
        // 字形识别。
        AutoReader.resetTracker()
        ponderLaunchedFor = ""
        Ponder.abort()
        gen++
        thinkingAt = 0L
        invalidSince = 0L
        invalidLogAt = 0L
        lastGoodAt = 0L
        // 记下是谁停的：之前出现过「日志停在走成了等对手、循环却静默消失」，
        // 查了半天才发现是浮窗被自己的点击误触关掉了
        LogFile.w(
            TAG,
            "stop() 调用栈：" + Throwable().stackTrace.take(5).joinToString(" <- ") { it.methodName }
        )
        AutoPlayer.toggle(false)
        ctxRef?.let { KeepAliveService.stop(it) }
        status("自动已关")
    }

    fun toggle(ctx: Context): Boolean {
        if (running) stop() else start(ctx)
        return running
    }

    private fun status(s: String) {
        beatNote = s
        lastBeat = System.currentTimeMillis()
        LogFile.w(TAG, s)
        onStatus?.invoke(s)
    }

    /**
     * 心跳 + 看门狗，跑在主线程上：
     *  - 每 3 秒一条日志：能证明「主线程还活着」，日志一停就是主线程被卡住/进程被冻结；
     *  - 30 秒没有任何进展（没有出招、没有读屏回调）就强制把循环重新拉起来，避免某一步静默卡死。
     */
    private fun heartbeat() {
        val g = gen
        if (!running || g != gen) return
        val now = System.currentTimeMillis()
        val idle = now - lastBeat
        val t0 = thinkingAt
        val thinking = t0 > 0L && now - t0 > 25000L
        LogFile.w(
            TAG,
            "心跳 状态=$beatNote 空闲=${idle}ms lastFen=${lastFen.take(24)} 思考超时=$thinking 无障碍=${AutoTapService.current() != null}"
        )
        // 读屏卡住超过 12 秒：浮窗会一直隐藏着，这里强制把它放回来，别让界面看起来像死了
        if (AutoReader.stuckMs() > 12000L) {
            LogFile.w(TAG, "读屏卡了 ${AutoReader.stuckMs()}ms，强制释放并恢复浮窗")
            AutoReader.forceRelease()
        }
        // 注意：这里不能每跳都把 lastBeat 刷成 now —— 那样子上面的 idle 永远≈3000ms，
        // 「30 秒没进展就重新拉起循环」的看门狗从来没机会触发（22:52:39 出招后干等 34 秒就是这么静默卡死的）。
        // lastBeat 只由真正有进展的地方更新：status()、verify() 拿到盘面、以及下面两个看门狗分支。
        if (thinking) {
            thinkingAt = 0L
            status("思考超时，跳过本轮")
            lastBeat = now
            lastFen = ""
            turnFor = -1
            lastMine = -1
            verifyNull = 0
            later(400L) { step() }
        } else if (idle > 30000L) {
            // 不是对手在长考（单机 AI 一两秒就应招），而是循环断了
            LogFile.w(TAG, "30 秒没进展（空闲 ${idle}ms，状态=$beatNote，读屏中=${AutoReader.isBusy()}），重新拉起循环")
            lastBeat = now
            lastFen = ""
            turnFor = -1
            lastMine = -1
            verifyNull = 0
            later(200L) { step() }
        }
        main.postDelayed({
            if (g == gen && running) heartbeat()
        }, 3000L)
    }

    private fun step() {
        if (!running) return
        val ctxNow = ctxRef ?: return
        // 省电/温控闸门：低电且未充电、或电池过烫时主动停手，别把手机跑关机。
        PowerGuard.blockReason(ctxNow)?.let { why ->
            LogFile.w(TAG, "省电保护：$why")
            HintBus.plain(why)
            stop()
            return
        }
        // 前台守卫：只挡「我们自己的界面」（主界面里也画了棋盘，会被当成对局）。
        // 其它包名一律放行——JJ 对局时顶层窗口可能是 com.oplus.games（游戏助手浮层），
        // 按「必须是 JJ」判会把正常对局也挡掉（实测卡了整整一局）。
        val pkg = AutoTapService.current()?.fgPackage() ?: ""
        if (pkg.isEmpty()) {
            AutoTapService.current()?.refreshFgPackage()
        } else if (pkg == ctxRef?.packageName) {
            status("在我们自己的界面，等待")
            later(2000L) { step() }
            return
        }
        // 只在明确等对手落子时复用最近一次完整识别作语义基准；我方思考/出招落点附近不启用，
        // 避免把点击前后的光效或半帧动画跳过。命中仍需占位与字面双闸，疑点一律完整重读。
        val waitBase0 = AutoReader.reusableShot()
        val waitFast = if (waitBase0 != null && turnFor != -1 && turnFor != sideOf(waitBase0.grid)) waitBase0 else null
        AutoReader.readOnce(ctxNow, allowProvisional = true, fastBase = waitFast) { shot0, detail ->
            main.post {
                if (!running) return@post
                lastBeat = System.currentTimeMillis()
                if (shot0 == null) {
                    // 「正在读」不是失败：上一帧的识别还没跑完。实测一帧识别要 400~900ms，
                    // 而轮询间隔只有 300ms，所以每两三次轮询必有一次撞上（12:36 那次实跑里
                    // 27 次「读屏失败」全是这个）。原来它被算进 shotFail、还当成「没找到棋盘」
                    // 去藏浮窗，于是 8 次轮询（约 2.4 秒）就把自动模式停了 —— 棋还没开始下就被
                    // 判成「连续读屏失败」。这里单独处理：不计数、不藏浮窗、稍等再问。
                    if (detail == "正在读") {
                        later(120L) { step() }
                        return@post
                    }
                    // 2026-12-09 r24：「ok-槽满丢弃」也不是失败 —— 冷启动第一帧实测要 14.3 秒
                    // （定位=圆盘(32/45) 走了圆盘晶格），这期间轮询进来的帧全撞同一个识别槽，
                    // 一次丢 3 帧。原来算进 shotFail，8 次就 stop()，于是刚开局就被判死。
                    if (detail == "ok-槽满丢弃") {
                        later(900L) { step() }
                        return@post
                    }
                    // 吃子特效挡住棋盘时，任何“看起来合法”的盘面都可能是被发光染色后的假象。
                    // 这不是识别失败、更不是用户或棋盘异常：等特效自然结束再读，不计失败。
                    if (detail == "吃子动效中") {
                        shotFail = 0
                        stillCount = 0
                        val fxNow = System.currentTimeMillis()
                        if (fxNow - lastGoodAt > NO_BOARD_MAX_MS) {
                            LogFile.w(TAG, "已 ${fxNow - lastGoodAt}ms 没读到确认盘面（多半是结算页/弹窗），自动先停")
                            stop()
                            status("很久没读到稳定盘面（多半是结算页/弹窗），自动已停")
                            return@post
                        }
                        if (fxNow - visualWaitLogAt >= 1500L) {
                            visualWaitLogAt = fxNow
                            LogFile.w(TAG, "画面正在播放吃子动效，暂不判盘、不计数，等动效结束")
                        }
                        status("吃子动效中，等画面稳定…")
                        later(160L) { step() }
                        return@post
                    }
                    shotFail++
                    // 三类失败，处理方式完全不同：
                    //  ① 无障碍服务没开 —— 重试没意义，直接停。
                    //  ② 抓屏通道（抓屏超时 / 抓屏失败）—— ColorOS 会把 takeScreenshot 永久阻塞，
                    //     shotPending 只增不减，堆到 2 之后每帧都直接返回 null。复位计数再试。
                    //  ③ 没找到棋盘 —— 识别侧的问题，多半是浮窗压着棋盘 / 弹窗 / 结算页。
                    //     下一帧无条件把浮窗藏起来再试，重试间隔也放短。
                    if (detail.startsWith("无障碍")) {
                        val msg = "读屏失败：$detail（重试没用，先停下）。请到系统设置 → 无障碍 → 已安装的服务 → 象棋助手 重新开启"
                        LogFile.w(TAG, msg)
                        HintBus.plain(msg)
                        stop()
                        status(msg)
                        return@post
                    }
                    if (detail.startsWith("未标定")) {
                        status("读屏失败：$detail（先停下）")
                        stop()
                        return@post
                    }
                    if (detail.startsWith("抓屏")) {
                        if (shotFail >= 2) AutoTapService.current()?.resetShotChannel()
                        if (shotFail >= 6) {
                            status("抓屏通道连续失败 $shotFail 次（$detail），复位后仍不行，先停下")
                            stop()
                            return@post
                        }
                        status("读屏失败：$detail")
                        later(1500L) { step() }
                        return@post
                    }
                    // 不再 hideNextShot()：FloatHost.pause() 已经改成「只避让、不隐藏」，
                    // 浮窗常驻在棋盘下面。用户 14:05 明确要求过。
                    // 「判读不稳定」= 识别出了棋盘但 FEN 还没落稳（高亮/动画），不是真找不到棋盘：
                    // 给它更长的耐心（25 次 ≈ 25 秒），其余失败仍 8 次停。
                    val failLimit = if (detail == "判读不稳定") 25 else 8
                    if (shotFail >= failLimit) {
                        status("连续 $shotFail 次没找到棋盘（$detail），先停下")
                        stop()
                        return@post
                    }
                    status("读屏失败：$detail")
                    later(700L) { step() }
                    return@post
                }
                shotFail = 0
                // 暂定盘面只适合旧版「已验证一步合法着法」的加速通道，不能直接进入
                // 合法化修补/无法解释计数：吃子旋涡会让引擎表面凑出 recognized=false 的
                // 候选，再经 legalize 变成“合法但错误”的盘面，连续五帧就误停自动。
                // 未稳定的帧一律不作为事实；等引擎自己确认稳定后再读。
                if (!shot0.recognized) {
                    stillCount = 0
                    val pvNow = System.currentTimeMillis()
                    if (pvNow - lastGoodAt > NO_BOARD_MAX_MS) {
                        LogFile.w(TAG, "已 ${pvNow - lastGoodAt}ms 没读到确认盘面（多半是结算页/弹窗），自动先停")
                        stop()
                        status("很久没读到稳定盘面（多半是结算页/弹窗），自动已停")
                        return@post
                    }
                    if (pvNow - visualWaitLogAt >= 1500L) {
                        visualWaitLogAt = pvNow
                        LogFile.w(TAG, "识别暂未稳定（未确认盘面不当事实），继续等待：${shot0.fen}")
                    }
                    status("画面还没稳定，继续等待…")
                    later(180L) { step() }
                    return@post
                }
                lastGoodAt = System.currentTimeMillis()
                var shot = applyManualOverlay(shot0)
                // 己方刚走完的旧位残影：落点空/是同色另一子，起点反而出现我方棋子，其余格全同。
                // 这不是对手的着法，按噪声略过（不记 unexplained、不动基准）。
                if (lastFen.isNotEmpty() && ghostOfLastOwnMove(lastFen, shot.fen)) {
                    ghostSkip++
                    val gnow = System.currentTimeMillis()
                    if (ghostSkip == 1 || gnow - ghostSkipAt >= 1500L) {
                        ghostSkipAt = gnow
                        LogFile.w(TAG, "读到己方上一手的旧位残影（第 $ghostSkip 次），按识别噪声略过：${shot.fen} 基准=${lastFen}")
                    }
                    stillCount = 0
                    lastSeenFen = lastFen
                    later(180L) { step() }
                    return@post
                }
                // 走子后的那颗子在落点被认成同色另一种子时，raw 仍是「合法盘面」，
                // 后面的非法修复/精确合法着法都救不了（12-18 11:21 黑车吃兵落 g5 被认成黑卒）。
                // 先用「真实合法着法走一遍、只允许落点一格同色认错」还原，再交给下面的正规流程。
                if (lastFen.isNotEmpty() && shot.fen.substringBefore(' ') != lastFen.substringBefore(' ')) {
                    // 不能只信 turnFor：15:57 真机点击生效但画面停在旧帧约 4 秒，verify 把轮到的一方误翻成
                    // 我方（实际是黑走车 g5→g2 吃炮）。若这里只按被翻错的轮次（红）去找修补着法，
                    // 找不到就把「黑车落点被认成黑卒」的合法错盘当基准，整局少一车、还按卒去走车。
                    // 走法是否合法由规则引擎枚举判定，红黑两边都试，唯一命中才采用；轮次随后由真实着法重算。
                    val trySides = intArrayOf(Pc.RED, Pc.BLACK)
                    var hit: String? = null
                    var hitSide = -1
                    var hits = 0
                    for (s in trySides) {
                        val fx = try { repairNoisyMove(lastFen, shot.fen, s) } catch (_: Throwable) { null }
                        if (fx != null) { hit = fx; hitSide = s; hits++ }
                    }
                    if (hits == 1 && hit != null) {
                        LogFile.w(TAG, "盘面变化有落点认错兵种，按合法着法还原（${sideName(hitSide)}方走）：raw=${shot.fen} → 修正=$hit")
                        shot = shot.copy(fen = hit)
                    }
                }
                // 同色换子必须先于「非法盘面修复」处理。13:33 真机：黑车在 d1 被认成黑卒 r→p，
                // 同时红仕在 f0 被认成红兵 A→P。原顺序先调 legalize，repaintPawn 把 f0 的红兵
                // 翻成黑卒，得到一个「合法但错误」的盘面；后面 repairTypeSwap 已经认不出 f0，
                // 最后 5 帧无法解释→放弃基准，把污染盘当基准，引擎评分从 +618 跌到 -471。
                // 同一格同色换兵种不可能是真着法，先按旧基准还原，再谈合法性。
                if (lastFen.isNotEmpty() && cellDiff(lastFen, shot.fen) in 1..6) {
                    val pre = repairTypeSwap(lastFen, shot.fen)
                    val preBoard = pre?.substringBefore(' ')
                    val rawBoardNow = shot.fen.substringBefore(' ')
                    if (pre != null && preBoard != null && preBoard != rawBoardNow) {
                        val okPre = preBoard == lastFen.substringBefore(' ') ||
                            moverByLegalMove(lastFen, pre, sideOf(shot.grid)) >= 0
                        if (okPre) {
                            LogFile.w(TAG, "同色换子识别错（先于非法修复），按旧值还原：差异=${diffCells(lastFen, shot.fen)} → $pre")
                            shot = shot.copy(fen = pre)
                        }
                    }
                }
                // 识别出来的盘面必须合法才收。多一个车/马/炮，Pikafish 的 NNUE 校验会直接杀进程
                // （12:36 那局实测：读出 3 个黑马 → 进程退出 → 静默退回自研 d6）；
                // 更麻烦的是后面「同色换子还原」「restoreToBase」都拿它当基准，
                // 一个非法基准会把整条差分链带歪。先试着修（兵换色 / 超编子换类型），修不好就重读。
                val bad0 = strictIllegalFen(shot.fen)
                if (bad0 != null) {
                    val fixed0 = legalize(shot.fen, lastFen, sideOf(shot.grid))
                    if (fixed0 == null) {
                        // 走子/吃子动画的中间帧常有重影：旧位置和新位置各有一个子，或高亮把深位车认成卒。
                        // 这种帧只是「还没画完」。旧逻辑每帧固定睡 600ms、连睡 10 帧才去查结算页，
                        // 实测对手落子后会被残影拖住约 1 秒甚至更久。现在 120ms 快速重读；
                        // 诊断日志仍每 0.5 秒留一条，连续约 8 秒都修不好才去查结算/停机，避免误停。
                        val nowBad = System.currentTimeMillis()
                        val firstBad = invalidSince == 0L
                        if (firstBad) invalidSince = nowBad
                        if (firstBad || nowBad - invalidLogAt >= 500L) {
                            invalidLogAt = nowBad
                            LogFile.w(TAG, "读到的盘面不合法（$bad0），修不好，重读：${shot.fen}")
                            if (firstBad) AutoReader.dumpLastFrame("盘面不合法-$bad0")
                            val waitingOppBad = turnFor != -1 && turnFor != sideOf(shot.grid)
                            status(
                                if (waitingOppBad) "等对手走（棋盘画面在动，自动重读）"
                                else "棋盘画面在刷新，自动重读…"
                            )
                        }
                        if (nowBad - invalidSince >= 8000L) {
                            invalidSince = 0L
                            invalidLogAt = 0L
                            badCount = 0
                            checkSettlementOrStop()
                            return@post
                        }
                        later(120L) { step() }
                        return@post
                    }
                    LogFile.w(TAG, "读到的盘面不合法（$bad0），已修：${shot.fen} → $fixed0")
                    shot = shot.copy(fen = fixed0)
                }
                invalidSince = 0L
                invalidLogAt = 0L
                // 动画中间帧不算数：JJ 走子有位移动画，抓到一半时子既不在起点也不在落点，
                // 拿这种帧去判轮次/出招必错。要求连续两帧读到一模一样的盘面才继续。
                if (shot.fen != stableFen) {
                    stableFen = shot.fen
                    stableCount = 1
                    // 盘面变了：先问一句「这一步能不能用上一步的合法着法解释」。
                    // 能解释就说明这不是动画中间帧（动画帧会缺子，解释不了），直接认，
                    // 省掉一次 260ms + 一整次读屏（实测一次读屏 ~600ms）——对手秒下时
                    // 原来要白等 1.7 秒一轮的轮询。
                    // 例外：吃子。吃子动画会出现「对方子已到位、我方被吃的子还在」的中间帧，
                    // 这种帧恰好也能用一步合法着法解释，所以吃子时仍然要求两帧一致。
                    val baseNow = if (lastFen.isNotEmpty()) lastFen else OPENING_FEN
                    val sameAsBase = shot.fen.substringBefore(' ') == baseNow.substringBefore(' ')
                    if (!sameAsBase) {
                        // 只能放过「一步合法着法就能解释、且中途不会有合法落点」的帧：
                        // 马/相/仕/帅走固定格子，动画中间帧落不进任何合法格，单帧就能定；
                        // 车/炮/兵走直线，中途每一格都是合法落点，单帧分不清是动画还是真走，
                        // 必须两帧一致。吃子（同格换子）同样要两帧。
                        val quick = moverByLegalMove(baseNow, shot.fen, sideOf(shot.grid))
                        if (quick < 0 || quick > 1 || !quickAcceptable(baseNow, shot.fen)) {
                            later(200L) { step() }
                            return@post
                        }
                    }
                }
                stableCount++
                // 结算页的棋盘还在画，只是永远不动；识别噪声又会让 FEN 每帧差一两个字符。
                // 所以按「字符差」判断有没有真进展：连续 8 帧都几乎一样，就去看是不是结算页。
                val d = fenDiff(lastSeenFen, shot.fen)
                if (lastSeenFen.isEmpty() || d >= 4) stillCount = 0 else stillCount++
                lastSeenFen = shot.fen
                if (stillCount >= 8) {
                    stillCount = 0
                    // 有待走的一手还没生效（retry>0）时，盘面不动是**应该的** —— 那是我们点了没反应，
                    // 不是结算页。13:44 那局就是这样：同一手点了 3 次没生效，看门狗抢先判了结算页
                    // （还从底部找出一颗绿按钮误命中），而「点击无效 → 翻转轮次」那段（retry>=5）
                    // 根本没跑到。先让重试逻辑走完。
                    if (retry > 0) {
                        LogFile.w(TAG, "盘面连续 8 帧没变，但还有一手没生效（retry=$retry），不看结算页，交给重试逻辑")
                        later(pollMs) { step() }
                        return@post
                    }
                    checkSettlementOrStop()
                    return@post
                }
                if (shot.fen == lastFen && turnFor != -1 && turnFor != sideOf(shot.grid)) {
                    // 盘面没变、且确定不是我的回合：等对手。
                    // 真人对战时对手想 30 秒很正常，所以这里**不能**记「没进展」
                    // （以前会攒到 8 帧就去看结算页、查不到绿按钮就直接 stop，把自动停掉）。
                    stillCount = 0
                    lastSeenFen = shot.fen
                    val now = System.currentTimeMillis()
                    if (waitSince == 0L) waitSince = now
                    if (now - waitSince > 45000L) {
                        waitSince = 0L
                        checkSettlementOrStop(hardStop = false)   // 等太久了：只查结算页，不轻易停
                        return@post
                    }
                    later(idleDelay(now - waitSince)) { step() }
                    return@post
                }
                var pos = Position(shot.fen)
                // 局面历史：长将判负要用（见 wouldPerpetualCheck）。记在这一层是因为走到这里的帧
                // 已经过了「稳定帧」和「能解释成一步合法着法」两道闸。
                notePosition(shot.fen)
                if (!plausible(shot.fen)) {
                    badCount++
                    if (badCount >= 6) {
                        badCount = 0
                        // 结算页的棋盘会画得又小又花，子力数量经常读不对，
                        // 所以这里也要先看有没有「再来一局」，而不是直接停。
                        checkSettlementOrStop(hardStop = false)
                        return@post
                    }
                    status("盘面不合理（子力数量不对），重读：" + shot.fen)
                    later(900L) { step() }
                    return@post
                }
                if (!hasBothKings(pos)) {
                    badCount++
                    if (badCount >= 4) {
                        // 连续读不到完整棋盘：JJ 结算界面把棋盘压小/盖住了，本局结束
                        badCount = 0
                        finishGame()
                        return@post
                    }
                    status("盘面不可信（缺帅或将），先不动")
                    later(1500L) { step() }
                    return@post
                }
                badCount = 0
                val mine = sideOf(shot.grid)
                // 合法局面里「不该走的那方」不可能被将军：对方被将军 ⇒ 现在是对手的回合（他必须应招）。
                // 以前这种情况会被 plausible() 判成「盘面不合理」并一路重读到停，真机上就是这么卡死的。
                // 「将军」是最硬的轮次证据：非走子方不可能被将军，所以哪一方被将军，
                // 就一定是那一方要走（他必须应招）。差分可能因为识别噪声出错，这条基本不会。
                // 以前这里写成「对方被将军就等着」，一读错就白等 30 秒再停，改成用来自证轮次。
                var chkMine = try { pos.inCheck(mine) } catch (t: Throwable) { false }
                var chkOpp = try { pos.inCheck(1 - mine) } catch (t: Throwable) { false }
                // 轮到谁：**只在盘面真的变了的时候重算**，其余时候沿用上一次的结论。
                // 以前每帧都拿 lastFen 重算，而 lastFen 只在「我方落子后」才更新，于是开局第一帧
                // 跟一个还没画全的旧帧比，差出一个红子就永远认成「红方刚走」，执红时一步不动。
                // 新开一局：JJ 把棋盘清回开局，上一局留下的 lastFen 跟它差一大片，
                // 差分必然算不出来，于是「翻转轮次」兜底会把黑方误判成该走的人，
                // 结果红方还没动我们就抢着点（22:51 实测白点一手 c6c5）。开局永远红先。
    val pureOpening = shot.fen.substringBefore(' ') == OPENING_FEN
    if (pureOpening) {
        // 2026-12-28 真机：一局守和刚结束，复盘页把棋盘摆回开局，识别器读出标准开局盘面，
        // 这里当成「新开一局」点了一手炮二平五；随后复盘页的绿色分析箭头被当成吃子动效，
        // 自动一直卡在「吃子动效中」。同一轮自动循环里，正常对局不可能从非开局走回开局，
        // 所以先停下，绝不往可能是复盘页的画面上落子；用户确认真在新局后再点自动即可。
        if (lastFen.isNotEmpty() && lastFen.substringBefore(' ') != OPENING_FEN) {
            LogFile.w(TAG, "棋盘从非开局突然回到开局摆法（上一帧=${lastFen.take(80)}），疑似复盘页或识别异常，停自动不落子")
            finishGame()
            status("棋盘突然回到开局摆法，可能已进入复盘页；已停自动，请确认新对局后再开")
            return@post
        }
        if (manualFen.isNotEmpty() && manualFen.substringBefore(' ') != OPENING_FEN) {
            LogFile.w(TAG, "识别到新开局，清除上一局人工纠错基准（原 $manualFen）")
            clearManualState()
        }
        Timeline.onOpening()
                    if (turnFor != Pc.RED) {
                        LogFile.w(TAG, "识别到开局盘面，轮次归红方先走")
                        turnFor = Pc.RED
                    }
                    lastFen = shot.fen
                    waitSince = 0L
                }
                // lastFen 为空 = 我们刚启动/刚接手，对手可能已经走完好几步了。
                // 以前拿开局盘面当基准试一次，结果中途启动时连续 5 帧「无法解释」白等 5 秒
                // （17:11 实测），而且毫无意义 —— 红方那几步早走完了，开局盘面永远对不上。
                // 随时介入：直接以这一帧为基准，并且**先按「轮到我方」走一手**。
                // 真正轮到谁由 JJ 自己校验：真没轮到，点击不生效，verify 立刻翻成「等对手」
                // （用户实测不变量：只要真轮到我们走，点击从来不会没生效）。
                // 以前这里把轮次扔给「等红方先走」的 12 秒守卫兜底，执黑中途点自动必干等 12 秒
                // —— 人机对战里红方（AI）落子极快，用户刚点自动就已经是黑方回合（17:38 实测）。
    if (lastFen.isEmpty() && !pureOpening) {
        LogFile.w(TAG, "无基准，直接以当前盘面为基准并接手（先按轮到我方试一手）：${shot.fen}")
        lastFen = shot.fen
        syncManualBase(shot.fen)
                    turnFor = mine
                    sawOppMove = true   // 认定「中途介入」，不再等对手先走
                    needOppMove = false
                    needOppSince = 0L
                    unexplained = 0
                    waitSince = 0L
                }
                val baseFen = lastFen
                // 两边都只取盘面部分比：lastFen 可能是 expected（带走子方后缀），
                // 而 shot.fen 是 BoardVision.fen() 输出的纯 10 行 —— 只比一半会永远判「变了」，
                // 接着 moverByLegalMove 因 prev==cur 返回 -1，白白记一次「无法解释」。
                if (!pureOpening && shot.fen.substringBefore(' ') != baseFen.substringBefore(' ')) {
                    // 先用规则引擎问：上一帧走一步合法着法，能不能得到这一帧？
                    // 能 → 走子方确定，轮次可靠；不能 → 这一帧读错了，重读。
                    // 绝不再「解释不了就翻转轮次」：那条兜底是「马都跳走了他还以为没走」的根因。
                    val raw = moverByLegalMove(baseFen, shot.fen, mine)
                    val twoStep = raw >= 10
                    val mv = if (twoStep) raw - 10 else raw
                    if (mv == -1) {
                        // 解释不了。先别急着判「读错了」——实测 415 次事件里 16/17 组是识别错，
                        // 而最高频的一种是**同色换子**（炮读成车之类）：红炮 C 被读成红车 R，
                        // 单看这一帧就是「凭空多一个车、少一个炮」，一步合法着法永远解释不了。
                        // 同色 = 同一方的子，而同一方的子不会被对方吃掉、也不会两个叠在一格，
                        // 所以这种差异只可能来自识别，按旧值还原是安全的（repairTypeSwap 的注释）。
                        // 还原后必须再过一遍 moverByLegalMove：只有「还原后正好是一步合法着法」才认，
                        // 否则宁可不修，交给下面 5 帧重读。
                        val nd = cellDiff(baseFen, shot.fen)
                        val fx = if (nd in 1..6) repairTypeSwap(baseFen, shot.fen) else null
                        // 还原后跟基准一模一样 = 对手根本没走，只是这一帧把某个子认错了。
                        // 实测 415 次「无法解释」里有 4 组（48 次事件）正是这种：差异只有 1 格，
                        // 红炮被读成红车（(6,4):C→R / (6,3):C→R / (6,7):C→R）。
                        // 这种帧以前要白重读 5 次再把基准丢掉重新对齐 —— 而基准本来就是对的。
                        // 这里直接判「盘面没变，继续等对手」，什么都不改。
                        //
                        // 另外两处放宽（restoreToBase）：差异只有 1 格时不要求「同色」——
                        // 凭空多一个子 / 凭空少一个子同样是单格误读（实测 (6,1):P→p ×9 次、
                        // (7,7):r→C ×20 次就是这种）；多格时只要**每一格都是同色非空**就算。
                        // 判据是「还原后正好等于基准」，不是「还原后能解释」，所以不会误放行。
                        val rb = if (nd in 1..6) restoreToBase(baseFen, shot.fen) else null
                        var adoptNoise = false
                        if (rb != null) {
                            // 还原后的盘面是规则合成的，不是这一帧的真实识别结果，绝不能登记成语义快路基准。
                            // 13:43 卡死根因：这里登记 raw 像素 + 合成 rb，快路一直回放带幻影的旧盘面。
                            LogFile.w(
                                TAG,
                                "识别错还原后与基准一致（对手没走）：读到=${shot.fen} " +
                                    "差异=${diffCells(baseFen, shot.fen)} 还原=$rb"
                            )
                            // 轮到我方时，raw 只是基准盘面上某颗我方子被认错兵种（黑车读成黑卒，
                            // 其他格全对）：还原后的盘面就是基准本身，直接按它继续思考。
                            // 旧代码在这里一律「当对手没走，等下一帧」，于是每帧还原成功→等→再读→再还原，
                            // 永远走不到出招（20:24 那局黑车 g6 被读成卒后整局卡死的另一半原因）。
                            if (turnFor == mine && rb.substringBefore(' ') == baseFen.substringBefore(' ')) {
                                shot = shot.copy(fen = rb)
                                pos = try { Position(shot.fen) } catch (_: Throwable) { pos }
                                chkMine = try { pos.inCheck(mine) } catch (_: Throwable) { false }
                                chkOpp = try { pos.inCheck(1 - mine) } catch (_: Throwable) { false }
                                adoptNoise = true
                                unexplained = 0
                                LogFile.w(TAG, "轮到我方且只是我方棋子被认错，按还原后的基准盘面继续：${shot.fen}")
                            } else {
                                unexplained = 0
                                stillCount = 0
                                lastSeenFen = shot.fen
                                // 等对手期间的噪声帧也走同一套降频：以前这里直接 pollMs(150ms) 返回，
                                // 噪声一直不消失就永远升级不到 idleDelay，长考时每 ~350ms 抓一次屏抢 CPU。
                                // 显式「刚走完还没见到对手应招」用 needOppSince 计时；已确定对手回合用 waitSince。
                                val nowW = System.currentTimeMillis()
                                val waitTurn = turnFor != -1 && turnFor != mine
                                if (needOppMove && needOppSince == 0L) needOppSince = nowW
                                if (waitTurn && waitSince == 0L) waitSince = nowW
                                val waitDelay = if (needOppMove) idleDelay(nowW - needOppSince)
                                    else if (waitTurn) idleDelay(nowW - waitSince) else pollMs
                                later(waitDelay) { step() }
                                return@post
                            }
                        }
                        if (!adoptNoise) {
                            val raw2 = if (fx != null) moverByLegalMove(baseFen, fx, mine) else -1
                            if (fx != null && raw2 >= 0) {
                                val ts2 = raw2 >= 10
                                val mv2 = if (ts2) raw2 - 10 else raw2
                                LogFile.w(
                                    TAG,
                                    "同色换子识别错，按旧值还原后解释成功：读到=${shot.fen} 还原成=$fx " +
                                        "差异=${diffCells(baseFen, shot.fen)} mover=${sideName(mv2)}"
                                )
                                unexplained = 0
                                turnFor = 1 - mv2
                                lastFenMover = mv2
                                if (mv2 != mine || ts2) {
                                    sawOppMove = true
                                    needOppMove = false
                                    needOppSince = 0L
                                }
        lastFen = fx
        syncManualBase(fx)
                                stillCount = 0
                                lastSeenFen = fx
                                later(pollMs) { step() }
                                return@post
                            }
                            // 21:25 真机：我方车 f4→f8 落点被认成黑卒 p，同时对手秒回 R e5→e4，
                            // 一帧里并了两步且带落点兵种噪声。逐格精确的两步匹配和单步同色还原都失败，
                            // 5 帧后弃基准把黑车当卒，评分 +11 → -454。这里用规则引擎枚举
                            // 「我方一步 + 对手应招」所有真实着法，允许结果盘面与 raw 差 1~2 格同色兵种误认，
                            // 唯一命中才还原成真实盘面并接着思考。
                            if (raw2 < 0) {
                                val tp = try { repairNoisyTwoPly(baseFen, shot.fen, mine) } catch (_: Throwable) { null }
                                if (tp != null) {
                                    LogFile.w(TAG, "我方一步+对手应招且落点认错兵种，按规则引擎还原：raw=${shot.fen} → 修正=$tp")
                                    shot = shot.copy(fen = tp)
                                    pos = try { Position(shot.fen) } catch (_: Throwable) { pos }
                                    chkMine = try { pos.inCheck(mine) } catch (_: Throwable) { false }
                                    chkOpp = try { pos.inCheck(1 - mine) } catch (_: Throwable) { false }
                                    unexplained = 0
                                    stillCount = 0
                                    lastSeenFen = shot.fen
                                    lastFenMover = 1 - mine
                                    sawOppMove = true
                                    needOppMove = false
                                    needOppSince = 0L
                                    waitSince = 0L
                                    turnFor = mine
                                    ghostSkip = 0
                                    lastOwnFrom = -1
                                    lastOwnTo = -1
            lastFen = shot.fen
            syncManualBase(shot.fen)
                                    later(pollMs) { step() }
                                    return@post
                                }
                            }
                            unexplained++
                            LogFile.w(
                                TAG,
                                "盘面变化无法用一步合法着法解释（第 $unexplained 次），重读：${shot.fen} 差异=${diffCells(baseFen, shot.fen)} ${FloatHost.overlapInfo()}"
                            )
                            // 第 1 次和第 5 次各存一张失败帧：前者是「刚开始不对」，后者是「彻底放弃」，
                            // 两张对照就能看出是动画残影、换界面、结算页还是网格定位飘了。
                            if (unexplained == 1 || unexplained >= 5) AutoReader.dumpLastFrame("无法解释$unexplained 读到=${shot.fen}")
                            if (unexplained >= 5) {
                                // 连续 5 帧都解释不了，说明识别/画面已经不可信。以前这里直接把 raw 当新基准
                                // 「重新对齐」：2026-12-23 真机一帧高亮动画把识别状态污染后，连续多帧同一垃圾盘
                                // 被当成真的，旧基准被丢掉，自动接着按错盘乱走送子。多帧一致并不能证明垃圾盘正确
                                // （状态污染恰好让每帧都吐同一个错值），所以这里必须停机，不能吞下并继续。
                                // 用户重新点自动时 start() 会清空旧基准，再以当帧真实盘面开始。
                                AutoReader.dumpLastFrame("无法解释${unexplained} 停自动 读到=${shot.fen} 基准=${baseFen}")
                                status("连续 $unexplained 帧盘面无法解释，为避免按错盘乱走已停自动")
                                LogFile.w(TAG, "连续 $unexplained 帧无法解释，停止自动，不把疑似错盘当新基准")
                                stop()
                                return@post
                            }
                            stillCount = 0
                            lastSeenFen = shot.fen
                            // 动画帧/残影通常几百毫秒就过去，700ms 太宽；220ms 足够让动画走完
                            later(220L) { step() }
                            return@post
                        }
                    }
                    if (mv != -1) {
                    unexplained = 0
                    turnFor = 1 - mv
                    lastFenMover = mv
                    if (mv != mine) sawOppMove = true
                    // 对手真的走了一步（或连走两步）：硬闸门放行
                    if (mv != mine || twoStep) {
                        needOppMove = false
                        needOppSince = 0L
                    }
                    if (mv == 1 - mine && !twoStep && ponderFen.isNotEmpty()) {
                        // 对手真的走了一步：把「我方落子后的局面 → 他这步」记进统计库，
                        // 下次再走到同一个局面，预判就优先猜这步（引擎最优 ≠ 对手会走）。
                        // twoStep（对手连走两步）推不出唯一的一步，不记。
                        val from = sideFen(baseFen, mv)
                        if (PosCache.key(from) == PosCache.key(ponderFen)) {
                            val u = singleMoveUcci(baseFen, shot.fen, mv)
                            if (u.length >= 4) {
                                val c = ReplyBook.record(ponderFen, u)
                                LogFile.w(TAG, "对手应招 $u 记入统计（该局面第 $c 次见到这步）")
                            }
                        }
                    }
                    waitSince = 0L
                    lastGoodAt = System.currentTimeMillis()
        LogFile.w(TAG, "盘面变化（${if (twoStep) "对手连走两步" else "一步合法着法"}验证通过） mover=${sideName(mv)} 轮到=${sideName(turnFor)}")
        lastFen = shot.fen
        syncManualBase(shot.fen)
                    // moverByLegalMove 返回的是走子方（0/1），不是着法编码；对手这一步的真实
                    // UCCI/中文记谱要从基准局面逐个合法着法比对新盘面找出来。两步并一帧时不猜单步。
                    if (mv != mine && !twoStep) {
                        val found = findOpponentMove(baseFen, shot.fen, mv)
                        if (found != null) {
                            Timeline.record(mv, found.first, found.second, "", "对手", shot.fen.substringBefore(' '))
                        }
                    }
                    }
                }
                if (chkMine != chkOpp) {
                    val byCheck = if (chkMine) mine else 1 - mine
                    if (turnFor != byCheck) {
                        LogFile.w(TAG, "按将军关系纠正轮次：轮到${sideName(byCheck)}方（差分给的是${sideName(turnFor)}）")
                    }
        turnFor = byCheck
        lastFen = shot.fen
        syncManualBase(shot.fen)
        waitSince = 0L
                }
                if (turnFor == -1 && shot.fen.substringBefore(' ') == OPENING_FEN) turnFor = Pc.RED  // 开局归红方走
                // 只有到这里才有资格作等待期像素基准：不仅过了合理性/双王检查，而且这一帧
                // 已经由「纯开局 / 与基准一致 / 一步合法着法验证通过」确认过。12-25 两次真机自停
                // 的根因就是把刚识别出的错盘提前 rememberReusable，随后语义快路每帧回放同一错盘。
                // 放在确认之后，坏帧永远进不了缓存；等待分支也能复用已经确认的新盘面。
                AutoReader.rememberReusable(shot)
                // 旧「执黑新局必须先等红方走一步（12 秒）」守卫已删除：
                // 开局盘面由上面 turnFor = Pc.RED 兜住（执黑时自然会走「等对手走」分支，不会被抢走）；
                // 中途介入则已被「无基准」分支直接设成轮到我方，真没轮到由 verify 翻轮次收口。
                // （旧守卫在执黑中途启动时 applied==0、sawOppMove==false 恒成立，必干等 12 秒；
                //  17:11 还出现过超时后连走两步：车4进5 → 车4平7。）
                // 硬闸门：走成一步之后还没见到对手的应招，绝不再走（防「对方没走我却继续下」）。
                // 这条不依赖任何识别 —— 轮次判定每一条都会被动画/漏拍/误读骗过去，
                // 只有「我们自己刚走完」这个状态是记账记出来的。
                if (needOppMove) {
                    val nowN = System.currentTimeMillis()
                    if (needOppSince == 0L) needOppSince = nowN
                    val waitedN = nowN - needOppSince
                    if (waitedN > NEED_OPP_TIMEOUT_MS) {
                        // 放行口二：等不到对手走子证据时不能无限期干等（21:12 用户截图：已等 17s，
                        // 盘面明明是对手刚走完）。旧计时器判定已移除，证据只来自盘面变化。
                        //
                        // 放行是安全的：真轮到对手时 JJ 会拒收这步点击，复查发现盘面没变就重试，
                        // 不会把子走错位置（和「等红方先走超时 12 秒」同一套兜底）。
                        LogFile.w(TAG, "已等对手应招 ${waitedN}ms 仍无变化，超时放行试一手")
                        needOppMove = false
                        needOppSince = 0L
                    } else {
                        stillCount = 0
                        lastSeenFen = shot.fen
                        status("等对手应招（已等 ${waitedN / 1000}s）")
                        if (waitedN > 8000L && waitedN % 8000L < pollMs) {
                            // 每 8 秒把全部判定依据打一遍：下次遇到「对方走了我还在等」就能一眼看出
                            // 是差分、光圈、将军关系还是计时器哪一条把轮次判错了。
                            LogFile.w(
                                TAG,
                                "等对手应招已 ${waitedN}ms 仍无变化：turnFor=${sideName(turnFor)} 我方=${sideName(mine)} " +
                                    "我方被将=$chkMine 对手被将=$chkOpp 盘面=${shot.fen} " +
                                    "${FloatHost.overlapInfo()}"
                            )
                        }
                        later(idleDelay(waitedN)) { step() }
                        return@post
                    }
                }
                if (turnFor != -1 && turnFor != mine) {
                    val nowT = System.currentTimeMillis()
                    if (waitSince == 0L) waitSince = nowT
                    val waitedT = nowT - waitSince
                    // r27：翻回来口。上一手「点了没生效」被翻成等对手，可要是等满
                    // NOEFFECT_FLIPBACK_MS 盘面还是翻转那一刻的基准，说明对手根本没在走 ——
                    // 那就不是轮次判错，而是点击真的落空了（识别陈旧 / 幻子导致点错格）。
                    // 这个分支原本没有任何超时，stillCount=0 又让看门狗不会停它，翻错就是永久干等。
                    if (noEffectAt > 0L && lastMine >= 0 &&
                        nowT - noEffectAt > NOEFFECT_FLIPBACK_MS &&
                        (noEffectFen.isEmpty() || shot.fen == noEffectFen)
                    ) {
                        LogFile.w(
                            TAG,
                            "翻转后等对手 ${nowT - noEffectAt}ms 盘面仍=基准 $noEffectFen，" +
                                "对手没在走 → 认定是点击落空而非轮次判错，翻回我方重走这一手"
                        )
                        status("点击落空不是轮次问题，翻回我方重走")
                        turnFor = lastMine
                        noEffectFlip = 0
                        noEffectAt = 0L
                        noEffectFen = ""
                        waitSince = 0L
                        stillCount = 0
                        lastSeenFen = shot.fen
                        // 不 return，掉到下面重新出招
                    } else {
                    // 还没轮到我们：别抢着动，也别让它被「没进展」的看门狗停掉
                    stillCount = 0
                    lastSeenFen = shot.fen
                    status("等对手走（轮到" + sideName(turnFor) + "方）")
                    if (waitedT > 8000L && waitedT % 8000L < pollMs) {
                        // 每 8 秒把全部判定依据打一遍：下次遇到「对方走了我还在等」就能一眼看出
                        // 是差分、光圈、将军关系还是计时器哪一条把轮次判错了。
                        LogFile.w(
                            TAG,
                            "等对手走已 ${waitedT}ms：turnFor=${sideName(turnFor)} 我方=${sideName(mine)} " +
                                "我方被将=$chkMine 对手被将=$chkOpp 基准=$baseFen 盘面=${shot.fen} " +
                                "${FloatHost.overlapInfo()}"
                        )
                    }
                    later(idleDelay(waitedT)) { step() }
                    return@post
                    }
                }
                pos.side = mine
                LogFile.w(TAG, "盘面 ${shot.fen} 我方=${if (mine == Pc.RED) "红" else "黑"}")
                BoardPreview.publish(shot.fen, "自动")
                val legal = IntArray(192)
                val n = pos.generateLegal(legal)
                if (n <= 0) {
                    // 连读两次都没有合法着法才认定结束，避免一次误读就把循环停了
                    deadCount++
                    if (deadCount >= 2) {
                        val mated = try { pos.inCheck(mine) } catch (t: Throwable) { true }
                        deadCount = 0
        shotFail = 0
                        status(if (mated) "本局结束：我方被将死" else "本局结束：我方无子可动")
                        finishGame()
                        return@post
                    }
                    status("我方无合法着法，等待对手")
                    later(pollMs) { step() }
                    return@post
                }
                deadCount = 0
        shotFail = 0
                rematchTry = 0
                // 合法性体检：轮到我了，对方却一步都走不出来 —— 真实对局里这只能是「将死」（会有结算界面），
                // 其余情况一律按「这一帧识别错了」处理，重读，绝不拿错盘面出招。
                // 实测踩过：红炮坐在黑方底线被读成红车、黑车被判成红车，盘面非法，引擎以为已绝杀，
                // 结果连着十几步在 b8/a8 之间推车。
                val foe = 1 - mine
                val keepSide = pos.side
                pos.side = foe
                val foeLegal = pos.generateLegal(IntArray(192))
                pos.side = keepSide
                if (foeLegal <= 0) {
                    badCount++
                    if (badCount >= 5) {
                        badCount = 0
                        checkSettlementOrStop()
                        return@post
                    }
                    status("对方一步都走不了，疑似识别错，重读")
                    later(700L) { step() }
                    return@post
                }
                // 更深一层：轮到我走时，对方将/帅不可能正被将军（那意味着上一步是非法着法）。
                // 这条能把「认错一个子但双方都还能走」的盘面拦下来 —— Pikafish 收到这种 FEN
                // 会直接退出（实测 12:37:27 连着三次 bestmove 后进程静默消失）。
                val foeInCheck = try { pos.inCheck(foe) } catch (t: Throwable) { false }
                if (foeInCheck) {
                    badCount++
                    if (badCount >= 5) {
                        badCount = 0
                        checkSettlementOrStop()
                        return@post
                    }
                    status("对方正处于被将状态，盘面不可信，重读")
                    later(700L) { step() }
                    return@post
                }
                // Pikafish 遇到「不可能出现的盘面」不是返回错误，而是**直接杀进程**
                // （position.cpp 里拿 NNUE 的 ValidBB 校验兵/士/象/将的位置，不合法就 exit），
                // 日志里只留下「Pikafish 进程退出」，然后我们退回自研 d7 —— 真机上「走的都是臭棋」
                // 就是这么来的。所以这里按同一套规则先自己体检：非法先试着修（兵/卒换色），修不好就重读。
                var boardFen = shot.fen
                val illeg = strictIllegalFen(shot.fen)
                if (illeg != null) {
                    // 先按上一步推断（位置非法的子实际是什么），再退到兵换色 / 超编子换类型
                    val fixed = legalize(shot.fen, lastFen, mine)
                    val how = "按上一步推断/换色/超编换型"
                    if (fixed != null && strictIllegalFen(fixed) == null) {
                        boardFen = fixed
                        LogFile.w(TAG, "盘面违规（$illeg），$how 后合法：$fixed")
                    } else {
                        badCount++
                        if (badCount >= 5) {
                            badCount = 0
                            checkSettlementOrStop()
                            return@post
                        }
                        LogFile.w(TAG, "盘面违规（$illeg），这种 FEN 会把引擎进程直接搞死，重读：${shot.fen}")
                        status("盘面违规（$illeg），重读")
                        later(700L) { step() }
                        return@post
                    }
                }
                status("思考中…")
                thinkingAt = System.currentTimeMillis()
                val g = gen
                val ctx = ctxRef
                // 识别出来的 FEN 只有盘面，没有「轮到谁走」等字段。Pikafish 的 FEN 解析器
                // 对残缺 FEN 会直接 abort（实测：uciok/readyok 都正常，一收到 position 就退出），
                // 所以喂给外部引擎时必须补齐完整字段。
                val fen = boardFen.trim().substringBefore(' ') + " " + (if (mine == Pc.RED) "w" else "b") + " - - 0 1"
                LogFile.w(TAG, "思考开始 策略=质量收敛(主变稳定即停) 盘面=" + boardFen.trim())
                Thread {
                    val thinkT0 = System.currentTimeMillis()
                    var mv = 0
                    var src = ""
                    var pvForPonder: List<String> = emptyList()
                    // 只有未经改选的原始引擎首选才带这份证据；安全审查凭它判断
                    // 静态账面弃子是否值得保留。复审/避长将/自研/开局库一律不带。
                    var evidence: xq.UciEngine.Info? = null
                    val wantDepth = xq.SmartSearch.MAX_DEPTH
                    val watchdogMs = xq.SmartSearch.WATCHDOG_MS
                    // 安全复审/长将备用多候选只在不合格时触发，用独立的短预算，不跟随主搜索深度。
                    val reviewMs = 2500L
                    // 开局库：库招是合法列表里现成的一步，点出前仍走后面的复查/安全审查，不绕过任何兜底。
                    val bookHit = if (ThinkTuning.openingBook) xq.OpeningBook.lookupFen(fen) else null
                    if (bookHit != null) {
                        if ((0 until n).any { legal[it] == bookHit.move }) {
                            mv = bookHit.move
                            src = "开局库·${bookHit.line}"
                            EvalBus.putUnknown("开局库")
                        } else {
                            LogFile.w(TAG, "开局库招 ${bookHit.ucci} 不在本帧合法列表（盘面与库不符），改走引擎")
                        }
                    }
                    // 先用 Pikafish（NNUE，专业级）；拿不到再退回自研引擎。
                    // 之前一直只用自研引擎，残局里搜索 1 层就收手，棋力差距非常明显。
                    if (mv == 0 && ctx != null) {
                        // 三级取招：① 预判命中（对手走的就是我们猜的那步，引擎早搜完了）
                        //          ② 局面缓存（同一局面以前搜过，深度够就直接用）
                        //          ③ 真搜
                        var info: xq.UciEngine.Info? = null
                        var tag = ""
                        val guessed = Ponder.candidates()
                        if (Ponder.matches(fen)) {
                            // 0.3.87：命中后不再一律「打断 + 丢弃 + 从 d1 重搜」。
                            // 预判实例已经搜到 d17 以上 → 不打断它，让它接着迭代到质量收敛
                            // （同一套 SmartSearch 闸门 settled=true，深度不打折），最多再等 PONDER_HIT_WAIT_MS；
                            // 层数还浅（接着搜也赶不上重搜）或等不到收敛 → 再打断走老路真搜。
                            val pd = Ponder.progress(fen)
                            if (pd >= PONDER_CONTINUE_MIN_DEPTH) {
                                Ponder.hitContinue(fen)
                                LogFile.w(TAG, "预判命中：预判已到 d$pd，接着搜到收敛（最多再等 ${PONDER_HIT_WAIT_MS}ms）")
                                val p = Ponder.await(fen, PONDER_HIT_WAIT_MS)
                                Ponder.abort()
                                // 唯一的质量契约：预判也必须由 SmartSearch 判定 settled，
                                // 不能再用「深度到了 18/20」给看门狗、外部 abort 或旧 MultiPV 结果放行。
                                if (p != null && p.settled) {
                                    info = p
                                    tag = "预判命中"
                                } else if (p != null) {
                                    LogFile.w(TAG, "预判命中但未收敛（d${p.depth} ${p.stopReason}），丢弃并照常真搜")
                                } else {
                                    LogFile.w(TAG, "预判命中但 ${PONDER_HIT_WAIT_MS}ms 内没收敛，放弃等待，照常真搜")
                                }
                            } else {
                                if (Ponder.hit(fen)) LogFile.w(TAG, "预判命中（预判只到 d$pd，接着搜不如重搜）：停止对应候选，仅已收敛结果可用")
                                val p = Ponder.await(fen, watchdogMs + 2000L)
                                Ponder.abort()
                                if (p != null && p.settled) {
                                    info = p
                                    tag = "预判命中"
                                } else if (p != null) {
                                    LogFile.w(TAG, "预判命中但未收敛（d${p.depth} ${p.stopReason}），丢弃并照常真搜")
                                }
                            }
                        } else if (guessed.isNotEmpty()) {
                            LogFile.w(TAG, "预判未命中：猜的是 ${guessed.joinToString(" ")}，对手走了别的，照常真搜")
                        }
                        if (info == null) {
                            val e = PosCache.get(fen, xq.SmartSearch.MIN_DEPTH)
                            if (e != null) {
                                info = xq.UciEngine.Info(e.ucci, e.cp, e.mate, e.depth, e.pv, 0L, settled = true, stopReason = "cache-hit")
                                tag = "局面缓存"
                            }
                        }
                        if (info == null) {
                            Ponder.abort()
                            info = try { PikafishHost.analyzeSmart(ctx, fen, wantDepth, watchdogMs) } catch (t: Throwable) { null }
                            if (info != null && info.bestMove.length >= 4) {
                                // 看门狗兜底或最终 bestmove 与收敛判断不一致，只可应急出招，不能污染以后。
                                if (info.settled) {
                                    PosCache.put(
                                        fen,
                                        PosCache.Entry(info.bestMove, info.depth, info.scoreCp, info.mateIn, info.pv, verified = true)
                                    )
                                }
                                tag = "Pikafish"
                            }
                        }
                        if (info != null && info.bestMove.length >= 4) {
                            mv = try { Notation.parseUcci(pos, info.bestMove) } catch (t: Throwable) { 0 }
                            if (mv == 0) {
                                // 引擎给了着法但我们解析不出来：几乎一定是识别出的盘面有问题
                                // （引擎眼里的局面和我们手里的不一样，比如某格多子/少子）。
                                LogFile.w(
                                    TAG,
                                    "引擎着法解析失败 bestMove=${info.bestMove} tag=$tag fen=$fen " +
                                        "—— 盘面多半读歪了，下面会退回自研引擎"
                                )
                            }
                            if (mv != 0) {
                                src = tag
                                pvForPonder = info.pv
                                evidence = info
                                // 评分/主变必须落盘：只看「走了什么」没法判断这手是引擎自己选的、
                                // 还是识别把盘面读歪了（引擎以为领先结果被吃子，就是盘面错）。
                                // UCI mate N 是走子方 N 步杀 = 2N-1 ply；只有搜到 2N-1 层才算证明。
                                // 0.3.82 真机「杀15 d1 用时8ms」是置换表取回的浅层估计，日志里必须标出来，
                                // 免得以后又把未证明的杀棋当成已算完。
                                val mateOk = xq.MateSteps.proven(info.mateIn, info.depth)
                                val sc = when {
                                    info.mateIn != null && mateOk -> "杀${info.mateIn}@d${info.depth}"
                                    info.mateIn != null -> "杀未证明${info.mateIn}@d${info.depth}"
                                    info.scoreCp != null -> "评${info.scoreCp}"
                                    else -> "评?"
                                }
                                val pvCn = try { xq.Explain.pvChinese(fen, info.pv, 4).joinToString(" → ") } catch (t: Throwable) { "" }
                                LogFile.w(
                                    TAG,
                                    "引擎意见 $sc d${info.depth} 用时${info.elapsedMs}ms 收敛=${info.settled} ${info.stopReason} 主变${if (pvCn.isEmpty()) info.pv.take(4).joinToString(" ") else pvCn}"
                                )
                                // 评分写进总线，浮窗上常驻显示。fen 的走子方就是我方，
                                // 所以 info 里的分数/杀棋要乘上「我方是不是红方」换成红方视角。
                                // 这一步零额外开销：分数是引擎本来就算出来的。
                                val sgn = if (mine == Pc.RED) 1 else -1
                                // 未证明的浅层 mate 不进 EvalBus.mateRed（浮窗/时间线不显示步数），
                                // 只按胜势分显示；证明过的杀才写「9999分·N步杀」。统一走 putEngine。
                                EvalBus.putEngine(info.scoreCp, info.mateIn, info.depth, sgn, tag)
                                val audited = auditReusedChoice(ctx, fen, reviewMs, wantDepth, pos, mine, mv, tag)
                                if (audited != mv) {
                                    mv = audited
                                    src = "$tag·连续将军复审"
                                    pvForPonder = emptyList()
                                    evidence = null
                                }
                            }
                        }
                    }
                    if (mv == 0) {
                        // 走到这里 = Pikafish 这一轮没给出可用着法。原因已经由上面的日志逐条记下
                        // （引擎抛异常 / 进程已退出 / 没给着法 / 着法解析失败），这里再汇总一次，
                        // 免得以后又出现「不知道为什么变回自研引擎了」。
                        LogFile.w(TAG, "Pikafish 无可用着法，本次退回自研引擎 fen=$fen")
                        val r = try {
                            Engine(pos.clone(), ttBits = 16).think(wantDepth, watchdogMs)
                        } catch (t: Throwable) {
                            null
                        }
                        if (r != null && r.move != 0) {
                            mv = r.move
                            src = "自研 d${r.depth}"
                            // 自研引擎的 score 也是走子方视角；mateInMoves 恒为正，方向要看 score 的符号
                            val sgn = (if (r.score > 0) 1 else -1) * (if (mine == Pc.RED) 1 else -1)
                            EvalBus.put(
                                r.redScore(mine),
                                if (r.isMate) r.mateInMoves * sgn else null,
                                r.depth,
                                "自研"
                            )
                        }
                    }
                    // 长将 / 长捉规避：引擎自己的重复检测要么当和棋、要么残局深度不够看不见，
                    // 所以这里再判一次 —— 我方连续将军、或连续追捉对方同一个子把局面走回老地方，都改用次优着法。
                    val perpChk = mv != 0 && wouldPerpetualCheck(pos, mv, mine)
                    val perpChase = mv != 0 && !perpChk && xq.Repetition.wouldPerpetualChase(pos, mv, mine, fenHist)
                    if (perpChk || perpChase) {
                        LogFile.w(
                            TAG,
                            (if (perpChase) "长捉规避：${Notation.ucci(mv)} 会让我方追捉对方棋子并把局面走回出现过的局面，换一招"
                            else "长将规避：${Notation.ucci(mv)} 会让我方连续将军回到出现过的局面，换一招")
                        )
                        val alt = pickNonPerpetual(ctx, fen, reviewMs, wantDepth, pos, mine, mv)
                        if (alt != 0) {
                            mv = alt
                            src = "$src+" + (if (perpChase) "避长捉" else "避长将")
                            evidence = null
                            LogFile.w(TAG, (if (perpChase) "长捉规避：改走 " else "长将规避：改走 ") + Notation.ucci(alt))
                        } else {
                            LogFile.w(TAG, (if (perpChase) "长捉规避：前三名都会重复，照原招走" else "长将规避：前三名都在长将，照原招走（会犯规）"))
                        }
                    }
                    // ===== 每手安全审查（落子前的最后一道闸） =====
                    // 引擎/预判/开局库给的只是「候选」：识别错一格或缓存/预判过期，车马炮都可能被白送。
                    // 这一步不依赖引擎的分数，只用象棋规则和子力账逐条核：非法、走完仍被将、漏杀、
                    // 漏防对方一步杀、不将军却把大子白送到对方嘴里。不合格时先从现成的杀着或
                    // Pikafish 多候选里换一手安全的；安全替代不存在也绝不点非法/送子招。
                    if (mv != 0) {
                        val verdict = try {
                            xq.MoveSafety.review(fen, mv, mine)
                        } catch (t: Throwable) {
                            xq.MoveSafety.Verdict(true, "SKIP", "安全审查异常，不拦原着法", t.toString())
                        }
                        val engineSacrifice = xq.MoveSafety.trustsEngineSacrifice(src, verdict.code, evidence)
                        if (verdict.ok) {
                            LogFile.w(TAG, "安全审查通过 ${Notation.ucci(mv)} ${verdict.code} ${verdict.detail}")
                        } else if (engineSacrifice) {
                            LogFile.w(
                                TAG,
                                "安全审查不拦引擎战术着法 ${Notation.ucci(mv)}（来源=$src）${verdict.code}：${verdict.reason}" +
                                    "；已收敛的专业深搜给出${if (evidence != null && xq.MateSteps.proven(evidence.mateIn, evidence.depth)) "正杀证明" else "明显优势评分"}，保留首选"
                            )
                        } else {
                            LogFile.w(
                                TAG,
                                "安全审查拦下 ${Notation.ucci(mv)}（来源=$src）${verdict.code}：${verdict.reason}" +
                                    (if (verdict.detail.isEmpty()) "" else "；${verdict.detail}")
                            )
                            var chosen = 0
                            var chosenSrc = ""
                            var chosenPv = pvForPonder
                            var escapeMove = 0
                            // ① 现成的补救：漏杀时 suggestion 就是那步将死；只要复核通过就直接用。
                            if (verdict.suggestion != 0) {
                                val sv = try {
                                    xq.MoveSafety.review(fen, verdict.suggestion, mine)
                                } catch (_: Throwable) {
                                    null
                                }
                                if (sv != null && sv.ok) {
                                    chosen = verdict.suggestion
                                    chosenSrc = src + "·安全审查替代"
                                    chosenPv = emptyList()
                                    if (verdict.code == "MISSED_MATE") {
                                        val sgn = if (mine == Pc.RED) 1 else -1
                                        EvalBus.put(9999 * sgn, sgn, 1, "安全审查·一步杀")
                                    }
                                } else if (verdict.code == "ALLOW_MATE_IN_ONE") {
                                    // 避杀应急着法：哪怕要弃子也先留着保命。它不是完整 PASS，不抢在引擎
                                    // 安全候选前面；引擎给不出通过完整审查的着法时才用它，绝不坐以待毙。
                                    escapeMove = verdict.suggestion
                                }
                            }
                            // ② 送子/漏防：同一局面让 Pikafish 多给 5 个候选（最多再等 1.5 秒），
                            //    取第一个也通过安全审查的。只在原本不合格时才多花这 1.5 秒，正常手零开销。
                            if (chosen == 0 && ctx != null &&
                                (verdict.code == "HANGING" || verdict.code == "ALLOW_MATE_IN_ONE")
                            ) {
                                val altMs = maxOf(500L, minOf(reviewMs, 1500L))
                                val alts = try {
                                    PikafishHost.analyzeMulti(ctx, fen, altMs, wantDepth, 5)
                                } catch (_: Throwable) {
                                    emptyList()
                                }
                                for (ai in alts) {
                                    val am = try { Notation.parseUcci(pos, ai.bestMove) } catch (_: Throwable) { 0 }
                                    if (am == 0 || am == mv) continue
                                    val av = try { xq.MoveSafety.review(fen, am, mine) } catch (_: Throwable) { null }
                                    if (av != null && av.ok) {
                                        chosen = am
                                        chosenSrc = src + "·安全审查改选"
                                        chosenPv = ai.pv
                                        val sgn = if (mine == Pc.RED) 1 else -1
                                        EvalBus.putEngine(ai.scoreCp, ai.mateIn, ai.depth, sgn, "安全审查改选")
                                        break
                                    }
                                }
                            }
                            if (chosen == 0 && escapeMove != 0) {
                                chosen = escapeMove
                                chosenSrc = src + "·避杀应急"
                                chosenPv = emptyList()
                                LogFile.w(TAG, "安全审查避杀应急 ${Notation.ucci(chosen)}（原 ${Notation.ucci(mv)} 会让对方一步杀）")
                            }
                            if (chosen != 0) {
                                LogFile.w(TAG, "安全审查改走 ${Notation.ucci(chosen)}（原 ${Notation.ucci(mv)} 来源=$src，${verdict.code}）")
                                mv = chosen
                                src = chosenSrc
                                pvForPonder = chosenPv
                            } else if (verdict.code == "ILLEGAL" || verdict.code == "SELF_CHECK" || verdict.code == "MISSED_MATE") {
                                // 非法/仍被将/有杀不走这些是硬错误，宁可这手不点、重读一帧。
                                LogFile.w(TAG, "安全审查拒绝出招 ${Notation.ucci(mv)}（${verdict.code}），放弃这手重读")
                                mv = 0
                            } else if (verdict.code == "HANGING") {
                                // 证据不足的弃子不能因为多候选也没找到好招，就默默走回原首选。
                                // 宁可这一手不点、重读盘面，也不把车马炮白送出去。
                                LogFile.w(TAG, "安全审查拒绝证据不足的弃子 ${Notation.ucci(mv)}（来源=$src，${verdict.reason}）；前5候选均无安全替代，放弃这手重读")
                                mv = 0
                            } else {
                                // 漏防一步杀且所有候选都挡不住：已是必败局面，保留当前最佳防守。
                                LogFile.w(TAG, "安全审查无更安全的替代（所有合法着法都挡不住对方一步杀），保留原着法 ${Notation.ucci(mv)}（${verdict.code}）")
                            }
                        }
                    }
                    // ===== 0.3.86 求胜：均势/占优时不接受重复局面（和棋） =====
                    // 引擎只看当前盘面、不知道对局历史，在和棋残局里会一直走回出现过的局面。
                    // 用户反馈「对面下正招就和棋」：这里在落子前判一次，能换到评分接近的
                    // 非重复安全着法就换，明显劣势时照旧求和。
                    if (mv != 0 && wouldRepeatPosition(pos, mv)) {
                        val cpNow = evidence?.scoreCp
                        val mateNow = evidence?.mateIn
                        val clearlyWorse = (mateNow != null && mateNow < 0) ||
                            (mateNow == null && cpNow != null && cpNow <= REPEAT_PLAYON_MIN_CP)
                        if (clearlyWorse) {
                            LogFile.w(TAG, "求胜避重复：评${cpNow ?: "?"}/杀${mateNow ?: "?"} 明显劣势，接受重复局面求和")
                        } else {
                            LogFile.w(TAG, "求胜避重复：${Notation.ucci(mv)}（来源=$src）会走回历史局面，当前评${cpNow ?: "?"}/杀${mateNow ?: "?"} 不求和，找非重复备选")
                            val alt = pickNonRepeating(ctx, fen, reviewMs, wantDepth, pos, mine, mv)
                            if (alt != 0) {
                                mv = alt
                                src = "$src·求胜避重复"
                                evidence = null
                                pvForPonder = emptyList()
                            } else {
                                LogFile.w(TAG, "求胜避重复：没有评分接近且安全的非重复备选，照原招走（接受重复）")
                            }
                        }
                    }
                    val move = mv
                    val from = src
                    val pvOut = pvForPonder
                    val thinkCost = System.currentTimeMillis() - thinkT0
                    main.post {
                        if (!running || g != gen) return@post
                        thinkingAt = 0L
                        if (move == 0) {
                            status("引擎没算出着法")
                            later(pollMs) { step() }
                        } else if ((0 until n).none { legal[it] == move }) {
                            // 引擎给的着法不在「这一帧盘面的合法着法」里：要么盘面读错，
                            // 要么引擎拿到的 FEN 跟这里不是同一个。两种都不能点。
                            LogFile.w(TAG, "引擎着法 ${Notation.ucci(move)} 不在合法列表里，放弃这手重读")
                            status("着法非法，重读")
                            later(600L) { step() }
                        } else {
                            // 出招前再读一次屏：思考这几秒里棋盘可能已经变了
                            // （识别读到的是动画帧/残影，对手其实已经走完）。宁可多花 0.3 秒重读，
                            // 也不能照着过期盘面落子 —— 「马都跳走了他还照着老盘面下」就是这么来的。
                            val ctxNow2 = ctxRef
                            if (ctxNow2 == null) {
                                later(pollMs) { step() }
                            } else if (thinkCost <= RECHECK_SKIP_MS) {
                                // 0.3.84：预判命中 / 局面缓存 / 开局库这类「秒回」的局面，从确认盘面到出招
                                // 只过了几十毫秒，棋盘不可能在这点时间里又变一次（刚读的帧就是最新的）。
                                // 复查一次要再抓屏 + 比对（0.3.83 整局实测中位约 194ms），这里直接跳过；
                                // 真搜（数百毫秒以上）仍然照常复查，质量闸门一个不动。
                                LogFile.w(TAG, "出招前复查：思考仅 ${thinkCost}ms，盘面刚确认过，跳过复查")
                                play(shot, move, from, pvOut)
                            } else {
                                fun again() {
                                    val recheckAt = System.currentTimeMillis()
                                    AutoReader.readOnce(ctxNow2, allowProvisional = true, fastBase = shot) { shot2Raw, detail ->
                                        main.post {
                                            if (!running || g != gen) return@post
                                            if (detail == "屏面未变") {
                                                recheckRetry = 0
                                                LogFile.w(TAG, "出招前复查：棋盘棋子占位/字形未变，复用已确认盘面（语义快路 ${System.currentTimeMillis() - recheckAt}ms）")
                                                lastGoodAt = System.currentTimeMillis()
                                                play(shot, move, from, pvOut)
                                                return@post
                                            }
                                            LogFile.w(TAG, "出招前复查：走了完整识别（${System.currentTimeMillis() - recheckAt}ms，结果=$detail）")
                                            val shot2 = shot2Raw?.let { applyManualOverlay(it) }
                                            val f2 = shot2?.fen?.substringBefore(' ')
                                            if (f2 == null) {
                                                // 抓屏失败不等于盘面变了。ColorOS 在引擎占满 CPU 时
                                                // 会回 onFailure(code=3)，以前这里直接当「盘面已变」
                                                // 放弃这手，等于白搜一遍（17:48 一局出现 4 次，每次 2.5 秒）。
                                                if (recheckRetry < 2) {
                                                    recheckRetry++
                                                    LogFile.w(TAG, "出招前复查抓屏失败，重试（第 $recheckRetry 次）")
                                                    later(250L) { again() }
                                                    return@post
                                                }
                                                recheckRetry = 0
                                                LogFile.w(TAG, "出招前复查抓屏连续失败，放弃这手重读")
                                                status("复查抓屏失败，重读")
                                                later(300L) { step() }
                                                return@post
                                            }
                                            recheckRetry = 0
                                            val f1 = shot.fen.substringBefore(' ')
                                            if (f2 != f1) {
                                                // 盘面只会因一步合法着法而变，而一步着法至少动两格
                                                // （起点腾空 + 终点落子）。所以「只差一格」或「差的全是
                                                // 同色非空换子」一定是识别噪声，不是对手走了。
                                                // 实测 17:30：光圈格（刚落子那格）在 N/R 之间来回抖，
                                                // 两种读法都满足兵种上限，于是无限「盘面变了，重读」。
                                                val noise = restoreToBase(f1, f2)
                                                if (noise != null) {
                                                    LogFile.w(TAG, "出招前复查：差异是识别噪声（${diffCells(f1, f2)}），沿用原盘面照走")
                                                    play(shot, move, from, pvOut)
                                                    return@post
                                                }
                                                LogFile.w(TAG, "出招前复查：盘面已变（读到 $f2，原 $f1），放弃这手重读")
                                                status("盘面变了，重读")
                                                later(300L) { step() }
                                                return@post
                                            }
                                            play(shot, move, from, pvOut)
                                        }
                                    }
                                }
                                again()
                            }
                        }
                    }
                }.apply { isDaemon = true }.start()
            }
        }
    }

    /**
     * 结算界面 → 点「再来一局」接着下。
     * 按钮位置会随结算面板高度浮动（实测两次相差 87px），所以先截图按颜色找那块绿色胶囊，
     * 找不到才退回写死坐标；点两次、每次按住 150ms（瞬时点在这块 UI 上不生效）。
     * 连点 3 次都没回到棋盘就停下报错，绝不无限空点。
     */
    /**
     * 一局就是一个完整周期：本局结束就停自动，下一局由用户自己开（2026-12-05 需求）。
     * 不自动点「再来一局」，避免用户想换难度/换局时被抢操作。
     */
    private fun finishGame() {
        LogFile.w(TAG, "本局结束，停止自动（下一局由用户自己开）")
        Timeline.finish("对局结束")
        // 人工纠正层只属于这一局：下一局重开，不把旧局改过的格子带过去。
        clearManualState()
        // 浮窗**不挪也不藏**：用户 16:20 明确要求位置由他自己摆。这里已经不自动点
        // 「再来一局」了，面板压着那个按钮没有功能影响，挪走反而会把用户摆好的位置顶掉。
        stop()
        status("本局结束，已停自动。自己开下一局后再点「自动」")
        HintBus.plain("本局结束，已停自动")
        ctxRef?.let { LogExport.archiveGameAsync(it) }
    }

    private fun rematch() {
        if (rematchTry >= 6) {
            stop()
            status("对局结束：连点「再来一局」也没回到棋盘，先停")
            return
        }
        rematchTry++
        val svc = AutoTapService.current()
        if (svc == null) {
            stop()
            status("无障碍服务断了，自动停止")
            return
        }
        status("本局结束，找「再来一局」（第 $rematchTry 次）")
        // 实测（12:40）：结算页的「再来一局」对注入点击完全无反应（tap/swipe 各试两次都不动），
        // 而系统返回键一定能把结算页关掉、回到「单机练习」选择框，那里「开始对弈」是吃点击的。
        // 所以第 2 次以后直接走 返回键 + 开始对弈(617,1869) 这条路。
        if (rematchTry >= 2) {
            status("用返回键退出结算，再开一局")
            svc.back {
                later(1200L) {
                    if (!running) return@later
                    // 先抓一帧确认「单机练习」对话框真的在（找那块黄底「开始对弈」），
                    // 找不到就再等 1.5 秒抓一次；两次都没有才按默认坐标硬点。
                    fun tryTap(retry: Int) {
                        AutoReader.grabBitmap { bmp ->
                            val pt = bmp?.let { findStartButton(it) }
                            try { bmp?.recycle() } catch (t: Throwable) {}
                            main.post {
                                if (!running) return@post
                                if (pt == null && retry > 0) {
                                    LogFile.w(TAG, "没看到「开始对弈」，再等一会")
                                    later(1500L) { tryTap(retry - 1) }
                                    return@post
                                }
                                val x = pt?.first ?: BTN_START_X
                                val y = pt?.second ?: BTN_START_Y
                                LogFile.w(TAG, "开始对弈落点 ($x, $y) 颜色定位=" + (pt != null))
                                svc.tap(x, y, 150L) {
                                    later(6000L) {
                                        lastFen = ""
                                        turnFor = -1
                                        lastMine = -1
                                        step()
                                    }
                                }
                            }
                        }
                    }
                    tryTap(1)
                }
            }
            return
        }
        AutoReader.grabBitmap { bmp ->
            val pt = bmp?.let { findGreenButton(it) }
            try { bmp?.recycle() } catch (t: Throwable) {}
            val x = pt?.first ?: BTN_REMATCH_X
            val y = pt?.second ?: BTN_REMATCH_Y
            LogFile.w(TAG, "再来一局落点 ($x, $y) 颜色定位=${pt != null}")
            main.post {
                if (!running) return@post
                svc.tap(x, y, 150L) {
                    later(900L) {
                        svc.tap(x, y, 150L) {
                            later(6000L) {
                                lastFen = ""
                                turnFor = -1
                                lastMine = -1
                                step()
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 在屏幕下部找「再来一局」那块亮绿色胶囊，返回质心。
     * 绿：G 明显高于 R 和 B（JJ 的按钮是 #B8E24A 一类的黄绿）。
     */
    /** 找「单机练习」对话框里那块黄底「开始对弈」，返回质心；找不到说明对话框不在 */
    private fun findStartButton(bmp: android.graphics.Bitmap): Pair<Float, Float>? {
        val w = bmp.width
        val h = bmp.height
        var sx = 0L
        var sy = 0L
        var n = 0
        var y = (h * 0.62f).toInt()
        while (y < (h * 0.74f).toInt() && y < h) {
            var x = (w * 0.24f).toInt()
            while (x < (w * 0.76f).toInt() && x < w) {
                val c = bmp.getPixel(x, y)
                val r = (c shr 16) and 255
                val g = (c shr 8) and 255
                val b = c and 255
                if (r > 190 && g > 140 && b < 130 && r - b > 70) {
                    sx += x; sy += y; n++
                }
                x += 4
            }
            y += 4
        }
        if (n < 900) return null
        return Pair(sx.toFloat() / n, sy.toFloat() / n)
    }

    private fun findGreenButton(bmp: android.graphics.Bitmap): Pair<Float, Float>? {
        val w = bmp.width
        val h = bmp.height
        var sx = 0L
        var sy = 0L
        var n = 0
        var minX = w
        var maxX = 0
        var minY = h
        var maxY = 0
        val step = 3
        var y = h * 60 / 100
        while (y < h) {
            var x = 0
            while (x < w) {
                val c = bmp.getPixel(x, y)
                val r = (c shr 16) and 255
                val g = (c shr 8) and 255
                val b = c and 255
                // 只认「再来一局」那块亮黄绿胶囊（约 #B8E24A：G 很亮、远高于 B，且略高于 R）。
                // 以前阈值太松（g>130 且 g-b>60），棋盘下方那片草地（实测约 147,175,107）也会命中，
                // 「连续没进展」时被当成结算按钮，自动就自己停了。
                if (g >= 180 && g - r >= 25 && g - b >= 100) {
                    sx += x
                    sy += y
                    n++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
                x += step
            }
            y += step
        }
        // 至少 80 个采样点、横向跨度 150px 以上，才算「一块按钮」而不是零散高亮
        LogFile.w(TAG, "绿采样 n=" + n + " 跨度=" + (maxX - minX) + " 尺寸=" + w + "x" + h)
        if (n < 80 || maxX - minX < 150) return null
        // 还要看「成块」：外接框里的命中密度（草地是零星绿点，密度极低）
        val boxHits = ((maxX - minX) / step + 1).toLong() * ((maxY - minY) / step + 1).toLong()
        val dens = if (boxHits > 0) n.toDouble() / boxHits.toDouble() else 0.0
        LogFile.w(TAG, "绿采样密度=" + String.format("%.2f", dens))
        if (dens < 0.15) return null
        return (sx.toFloat() / n) to (sy.toFloat() / n)
    }

    /**
     * 连续好几步都没进展时调用：先看一眼是不是停在结算页。
     * 结算页还画着完整棋盘（双方将帅都在），所以「缺帅」那条拦不住它；
     * 唯一稳的特征是底部那颗绿色「再来一局」。
     */
    private fun checkSettlementOrStop(hardStop: Boolean = true) {
        status("连续几次没进展，看看是不是结算页")
        // 浮窗常常正压在「再来一局」上（实测被遮住后绿采样只剩 90px 跨度），先藏起来再截
        FloatHost.forceHide()
        // 兜底：grabBitmap 的回调可能永远不来（ColorOS 上 takeScreenshot 会永久阻塞），
        // 那 forceShow() 就永远跑不到，浮窗从此消失 —— 13:56 实测过一回。
        // 所以不管回调来不来，1.5 秒后无条件放回。
        main.postDelayed({ FloatHost.forceShow() }, 1500L)
        // 藏起来要等一帧真正合成完，立刻截还是会拍到浮窗（实测）
        main.postDelayed({ AutoReader.grabBitmap { bmp ->
            main.post {
                FloatHost.forceShow()
                if (!running) return@post
                LogFile.w(TAG, "结算检查：截图 " + (if (bmp == null) "null" else bmp.width.toString() + "x" + bmp.height))
                val pt = if (bmp == null) null else findGreenButton(bmp)
                LogFile.w(TAG, "结算检查：绿按钮 " + (if (pt == null) "没找到" else pt.first.toString() + "," + pt.second))
                if (pt != null) {
                    LogFile.w(TAG, "连续没进展 → 命中结算页，本局结束")
                    finishGame()
                } else if (hardStop) {
                    LogFile.w(TAG, "连续没进展且没找到结算按钮，停一停")
                    status("连续几次没进展，先停一停")
                    stop()
                } else {
                    LogFile.w(TAG, "没找到结算按钮，接着读")
                    status("盘面还没读对，接着读")
                    later(1200L) { step() }
                }
            }
        } }, 250L)
    }

    /**
     * 子力数量体检。识别偶尔会把一个子看成两个（实测把黑士读成 3 个，
     * FEN 片段 `3a2aa1`），这种盘面喂给 Pikafish 会让它直接退出。
     */
    /** 盘面体检：子力数量 + 合法性。支招那边也复用 */
    fun plausibleFen(fen: String): Boolean = plausible(fen) && strictIllegalFen(fen) == null

    /** 求招修复结果：fen 是盘面段（不带走子方后缀）；how 为空表示原始读数本来就合法，没改过 */
    data class AdviceFix(val fen: String, val how: String)

    /**
     * 求招用：把单帧读数修成可用的合法盘面，不改变自动下棋的任何状态。
     *
     * 求招只抓一帧、没有自动循环的跨帧上下文，所以这里复用自动下棋的三道修复：
     *  ① 落点被认成同色别的子 → 从最近一次已确认盘面出发枚举合法着法，唯一命中才还原；
     *  ② 同色换子误读 → 按上一手盘面还原，并要求还原后的盘面确实由上一手一步合法到达；
     *  ③ 位置/数量非法 → legalize（结合上一手合法着法、兵换色、超编子换型）。
     * 最近一次已确认盘面为空（没开过自动）时只做无上下文的合法性修复；修不出合法盘面返回 null，交给求招继续重读。
     */
    fun fixForAdvice(fen: String, mine: Int): AdviceFix? {
        val raw = fen.substringBefore(' ').trim()
        if (boardCells(raw) == null) return null
        val prev = lastFen.substringBefore(' ').trim()
        val hasPrev = prev.isNotEmpty() && prev != raw && boardCells(prev) != null
        if (hasPrev && cellDiff(prev, raw) in 1..6) {
            for (side in intArrayOf(Pc.RED, Pc.BLACK)) {
                val fx = try { repairNoisyMove(prev, raw, side) } catch (_: Throwable) { null } ?: continue
                val b = fx.substringBefore(' ')
                if (b != raw && plausible(b) && strictIllegalFen(b) == null) {
                    return AdviceFix(b, "落点被认成同色别的子，按上一手合法着法还原")
                }
            }
            val pre = try { repairTypeSwap(prev, raw) } catch (_: Throwable) { null }
            if (pre != null) {
                val pb = pre.substringBefore(' ')
                val same = pb == prev
                val reach = same || (try { moverByLegalMove(prev, pb, mine) >= 0 } catch (_: Throwable) { false })
                if (pb != raw && reach && plausible(pb) && strictIllegalFen(pb) == null) {
                    return AdviceFix(pb, "同色换子误读，按上一手还原")
                }
            }
        }
        val illegal = strictIllegalFen(raw)
        if (illegal == null && plausible(raw)) return AdviceFix(raw, "")
        val fixed = try { legalize(raw, prev, mine) } catch (_: Throwable) { null }
        if (fixed != null) {
            val b = fixed.substringBefore(' ')
            if (b != raw && plausible(b) && strictIllegalFen(b) == null) {
                return AdviceFix(b, "盘面${illegal ?: "不合理"}，按上一手合法着法修正")
            }
        }
        return null
    }

    /** 把 FEN 盘面拆成 10 行 × 9 列，null = 空位；拆不出来返回 null */
    private fun boardCells(fen: String): Array<Array<Char?>>? {
        val rows = fen.substringBefore(' ').split('/')
        if (rows.size != 10) return null
        val out = Array(10) { arrayOfNulls<Char>(9) }
        for (r in 0 until 10) {
            var f = 0
            for (ch in rows[r]) {
                if (ch.isDigit()) f += ch - '0' else {
                    if (f > 8) return null
                    out[r][f] = ch
                    f++
                }
            }
            if (f != 9) return null
        }
        return out
    }

    /** boardCells 的逆运算：把 10x9 的格子数组写回 FEN 盘面段 */
    private fun cellsToFen(b: Array<Array<Char?>>): String? {
        val sb = StringBuilder()
        for (r in 0 until 10) {
            if (r > 0) sb.append('/')
            var empty = 0
            for (f in 0 until 9) {
                val c = b[r][f]
                if (c == null) {
                    empty++
                } else {
                    if (empty > 0) {
                        sb.append(empty)
                        empty = 0
                    }
                    sb.append(c)
                }
            }
            if (empty > 0) sb.append(empty)
        }
        return sb.toString()
    }

    private fun inPalace(r: Int, f: Int, red: Boolean): Boolean =
        f in 3..5 && (if (red) r in 7..9 else r in 0..2)

    /** 士/仕只可能在九宫 5 个点上 */
    private fun onAdvisorPoint(r: Int, f: Int, red: Boolean): Boolean {
        if (!inPalace(r, f, red)) return false
        return if (f == 4) r == (if (red) 8 else 1) else r == (if (red) 7 else 2) || r == (if (red) 9 else 0)
    }

    /** 相/象只可能在 7 个田字点上 */
    private fun onElephantPoint(r: Int, f: Int, red: Boolean): Boolean = when (f) {
        0, 8, 4 -> r == (if (red) 7 else 2)
        2, 6 -> r == (if (red) 9 else 0) || r == (if (red) 5 else 4)
        else -> false
    }

    /**
     * 兵/卒只可能在半盘上能走到的格子：
     * 红兵起点在第 6 行，过河前不会离开 A/C/E/G/I 这五条线；
     * 黑卒起点在第 3 行，同理。这一条正是 Pikafish 用来杀掉进程的规则。
     */
    private fun onPawnPoint(r: Int, f: Int, red: Boolean): Boolean {
        val origFile = f % 2 == 0
        return if (red) when (r) {
            5, 6 -> origFile
            in 0..4 -> true
            else -> false
        } else when (r) {
            3, 4 -> origFile
            in 5..9 -> true
            else -> false
        }
    }

    /**
     * 跟 Pikafish position.cpp 的 ValidBB 校验一致：不合法它会让引擎进程直接退出，
     * 日志里只是「进程静默消失」，非常难查。返回 null 表示合法。
     */
    fun strictIllegalFen(fen: String): String? {
        val b = boardCells(fen) ?: return "棋盘编码不对"
        var kR = 0
        var kB = 0
        // 子力计数：[0]=红 [1]=黑，下标 0车 1马 2象 3士 4炮 5兵。
        // 位置检查抓不到「多了一个马」这一类，而 Pikafish 的 NNUE ValidBB 会因为它直接杀进程
        // —— 12:36 那局实测：读出 3 个黑马，position 一发过去进程就退，日志里只留下一句
        // 「Pikafish 进程退出」，然后静默退回自研 d6。必须数个数。
        val cnt = Array(2) { IntArray(6) }
        for (r in 0 until 10) for (f in 0 until 9) {
            val c = b[r][f] ?: continue
            val red = c.isUpperCase()
            val s = if (red) 0 else 1
            when (c.uppercaseChar()) {
                'K' -> {
                    if (red) kR++ else kB++
                    if (!inPalace(r, f, red)) return "帅/将在九宫外"
                }
                'A' -> {
                    if (!onAdvisorPoint(r, f, red)) return "士/仕不在九宫角"
                    cnt[s][3]++
                }
                'B' -> {
                    if (!onElephantPoint(r, f, red)) return "相/象不在田字"
                    cnt[s][2]++
                }
                'P' -> {
                    if (!onPawnPoint(r, f, red)) return "兵/卒位置非法"
                    cnt[s][5]++
                }
                'R' -> cnt[s][0]++
                'N' -> cnt[s][1]++
                'C' -> cnt[s][4]++
                else -> {}
            }
        }
        if (kR != 1 || kB != 1) return "帅/将数量不对"
        val cap = intArrayOf(2, 2, 2, 2, 2, 5)
        val nm = arrayOf("车", "马", "象", "士", "炮", "兵")
        for (s in 0..1) for (i in 0..5) {
            if (cnt[s][i] > cap[i]) {
                return (if (s == 0) "红" else "黑") + nm[i] + "数=" + cnt[s][i] + " 超上限"
            }
        }
        return null
    }

    /**
     * 把一个不合法的盘面修成合法的：先试兵/卒换色，再试超编子换类型。
     * 都修不好返回 null（上层重读）。
     */
    private fun legalize(fen: String, prevFen: String = "", mine: Int = Pc.RED): String? {
        // 1) 优先用「上一步盘面 + 合法着法」推：位置不合法的那个子是什么，唯一确定。
        //    10-18 10:01 真机：黑车二进三落到 b4 被认成黑卒（卒不可能在 b4 列），
        //    旧逻辑只试过「兵换色 / 超编换型」都修不了，5 帧后把自动关了。
        val p = repairIllegalPieceByPrev(fen, prevFen, mine)
        if (p != null && strictIllegalFen(p) == null) return p
        val a = repaintPawn(fen)
        if (a != null && strictIllegalFen(a) == null) return a
        val b = repairOverCount(fen)
        if (b != null && strictIllegalFen(b) == null) return b
        return null
    }

    /** 棋子 c 放在 (r,f) 是否可能出现在一局合法象棋里（将/士/象/兵的走位限制） */
    private fun pieceFits(r: Int, f: Int, c: Char): Boolean = when (c.uppercaseChar()) {
        'K' -> inPalace(r, f, c.isUpperCase())
        'A' -> onAdvisorPoint(r, f, c.isUpperCase())
        'B' -> onElephantPoint(r, f, c.isUpperCase())
        'P' -> onPawnPoint(r, f, c.isUpperCase())
        else -> true
    }

    /**
     * 位置型非法（兵/卒站在不可能的列、象不在田字、士不在九宫角…）的推断修复：
     * 对每个位置不合法的子，试同色的其它兵种，要求整盘严格合法，并且
     * 「和上一步盘面一模一样」或「上一步走一步（或两帧并一帧的两步）就能到达」。
     * 两条都满足才算，避免把真走子改错。
     */
    private fun repairIllegalPieceByPrev(fen: String, prevFen: String, mine: Int): String? {
        if (prevFen.isEmpty()) return null
        val b = boardCells(fen) ?: return null
        val prevBoard = prevFen.substringBefore(' ')
        val tail = fen.substringAfter(' ', "")
        for (r in 0 until 10) for (f in 0 until 9) {
            val c = b[r][f] ?: continue
            if (pieceFits(r, f, c)) continue
            val red = c.isUpperCase()
            for (alt in "KABNRCP") {
                if (alt == c.uppercaseChar()) continue
                val nc = if (red) alt else alt.lowercaseChar()
                if (!pieceFits(r, f, nc)) continue
                val nb = Array(10) { row -> b[row].copyOf() }
                nb[r][f] = nc
                val board = cellsToFen(nb) ?: continue
                val cand = if (tail.isEmpty()) board else "$board $tail"
                if (strictIllegalFen(cand) != null) continue
                val same = board == prevBoard
                val reach = if (same) true else try { moverByLegalMove(prevFen, cand, mine) >= 0 } catch (_: Throwable) { false }
                if (reach) return cand
            }
        }
        return null
    }

    /**
     * 修「某一方某个子多了一个」：多出来的那个子一定是把别的子读错了。
     * 把那种子逐个换成同色的其它类型试一遍，挑第一个让整盘合法的。
     * 换不出合法的就返回 null，交给上层重读。
     */
    private fun repairOverCount(fen: String): String? {
        val b = boardCells(fen) ?: return null
        val order = "RNBACP"
        val cap = intArrayOf(2, 2, 2, 2, 2, 5)
        // 先数出超编的是哪一方的哪种子
        val cnt = Array(2) { IntArray(6) }
        for (r in 0 until 10) for (f in 0 until 9) {
            val c = b[r][f] ?: continue
            val s = if (c.isUpperCase()) 0 else 1
            val i = order.indexOf(c.uppercaseChar())
            if (i >= 0) cnt[s][i]++
        }
        for (s in 0..1) for (i in 0..5) {
            if (cnt[s][i] <= cap[i]) continue
            val over = order[i]
            for (r in 0 until 10) for (f in 0 until 9) {
                val c = b[r][f] ?: continue
                if ((c.isUpperCase()) != (s == 0)) continue
                if (c.uppercaseChar() != over) continue
                for (alt in order) {
                    if (alt == over) continue
                    val nb = Array(10) { row -> b[row].copyOf() }
                    nb[r][f] = if (s == 0) alt else alt.lowercaseChar()
                    val cand = cellsToFen(nb) ?: continue
                    if (strictIllegalFen(cand) == null) return cand
                }
            }
        }
        return null
    }

    /**
     * 只修「兵/卒」这一类违规：把位置非法的兵换成对方的兵再试一次。
     * 两边兵的模板最像，颜色判错是实测最常见的误读；换色后合法就当作读成了对面那个兵。
     */
    private fun repaintPawn(fen: String): String? {
        val b = boardCells(fen) ?: return null
        var changed = false
        for (r in 0 until 10) for (f in 0 until 9) {
            val c = b[r][f] ?: continue
            if (c != 'P' && c != 'p') continue
            if (onPawnPoint(r, f, c == 'P')) continue
            if (!onPawnPoint(r, f, c != 'P')) continue
            b[r][f] = if (c == 'P') 'p' else 'P'
            changed = true
        }
        if (!changed) return null
        val sb = StringBuilder()
        for (r in 0 until 10) {
            var empty = 0
            for (f in 0 until 9) {
                val c = b[r][f]
                if (c == null) empty++ else {
                    if (empty > 0) {
                        sb.append(empty)
                        empty = 0
                    }
                    sb.append(c)
                }
            }
            if (empty > 0) sb.append(empty)
            if (r < 9) sb.append('/')
        }
        val tail = fen.substringAfter(' ', "")
        return if (tail.isEmpty()) sb.toString() else sb.toString() + " " + tail
    }

    private fun plausible(fen: String): Boolean {
        val board = fen.substringBefore(" ")
        // 按**每一方**分别数子。引擎就是按方校验的：混着数会把「黑 3 个車 + 红 1 个車」
        // 当成合法的 4 个車放过去，Pikafish 收到直接 exit（真机日志：BLACK has more than 2 rooks）
        val cnt = HashMap<Char, Int>()
        var kingsR = 0
        var kingsB = 0
        for (ch in board) {
            when (ch) {
                'K' -> kingsR++
                'k' -> kingsB++
                'A', 'a', 'B', 'b', 'R', 'r', 'C', 'c', 'P', 'p' -> cnt[ch] = (cnt[ch] ?: 0) + 1
            }
        }
        if (kingsR != 1 || kingsB != 1) return false
        val cap = mapOf('A' to 2, 'B' to 2, 'R' to 2, 'C' to 2, 'P' to 5)
        for ((k, v) in cap) {
            if ((cnt[k] ?: 0) > v) return false
            if ((cnt[Character.toLowerCase(k)] ?: 0) > v) return false
        }
        // 「对方被将军」不在这里判：合法局面里绝不可能轮到红走而黑被将，那是**轮次**判错了，
        // 不是盘面读错。放在这里会把好盘面当坏盘面反复重读、最后把自动停掉（真机上就卡死过）。
        return try {
            Position(fen)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun play(shot: AutoReader.Shot, mv: Int, src: String = "", pv: List<String> = emptyList()) {
        val from = mv shr 8
        val to = mv and 255
        val before = shot.fen
        ponderLaunchedFor = ""
        // 自己先把这步走一遍，得到「走完应该长什么样」的盘面。
        // 不能等复查时读到的盘面当基准 —— 对手回得太快（单机 AI 常常 1 秒内就应招），
        // 会把对手走完的盘面当成基准，之后永远等不到变化，直接卡死（踩过一次）。
        // 走完这步应该长什么样（只取盘面），以及「我方落子后」的完整 FEN（预判用，轮到对手走）
        val afterMyMove = try {
            val p = Position(before)
            p.side = sideOf(shot.grid)
            p.doMove(mv)
            p.toFen()
        } catch (t: Throwable) {
            ""
        }
        val expected = afterMyMove.substringBefore(' ')
        lastOwnGaveCheck = checkAndMate(Position(before), mv, sideOf(shot.grid)).first
        lastMine = sideOf(shot.grid)
        lastOwnFrom = from
        lastOwnTo = to
        ghostSkip = 0
        noEffectPending = 0
        verifyNull = 0
        verifyShaky = 0
        // 预判用：对手最可能的应招 = 这次搜索主变的第二步（引擎自己给的最优应法）。
        // Ponder 还会用 MultiPV 再猜一个（低档位），这里只把已知的那步传过去。
        val knownReply = pv.getOrNull(1)?.takeIf { it.length >= 4 } ?: ""
        // 人看的是中文记谱（炮二平五 / 馬8进7）；原始坐标只进日志，方便对账。
        val cn = try { Notation.move(Position(before), mv) } catch (t: Throwable) { "" }
        val shown = if (cn.isEmpty() || cn == "??") Notation.ucci(mv) else cn
        status("出招 $shown${if (src.isEmpty()) "" else "（$src）"}")
        LogFile.w(TAG, "出招 ${Notation.ucci(mv)} = $shown${if (src.isEmpty()) "" else "（$src）"}")
        AutoPlayer.playMove(shot.grid, from, to) { ok ->
            main.post {
                if (!running) return@post
                if (!ok) {
                    status("点击没发出去")
                    later(pollMs) { step() }
                    return@post
                }
                // 0.3.62 试过在 playMove 前提前起预判：热引擎本就在对手落子前算完，未换来更深或更早，
                // 反而与点击手势重叠；0.3.63 回退到手势回调后再启动，不在稳定性底线上换不确定收益。
                startPonder(afterMyMove, knownReply)
                later(settleMs) { verify(before, expected, afterMyMove, knownReply, shot) }
            }
        }
    }

    /** 走完之后复查：盘面变成 expected 就算走成；没变说明没点中，重试 */
    /**
     * 我方落子确认后启动预判：让引擎趁对手思考的时间先搜「对手最可能应招之后」的局面。
     * 对手真走了那步（ponderFen 命中）→ 结果直接用，省一整次思考；没走 → 丢掉，只浪费电。
     * 预判和主搜索用同一套「质量收敛即停」，不再按固定档位加减时间；对手思考越久，预判越可能收敛得更深。
     */
    private fun startPonder(afterMyMove: String, knownReply: String) {
        if (afterMyMove.isEmpty()) return
        val ctx = ctxRef ?: return
        if (afterMyMove == ponderLaunchedFor) {
            LogFile.w(TAG, "预判已为这个局面启动过，不重复启动")
            return
        }
        val ms = xq.SmartSearch.WATCHDOG_MS
        val d = xq.SmartSearch.MAX_DEPTH
        // 每个候选各自按收敛停，互不抢固定秒数；双候选始终开启，扩大命中率。
        val two = true
        ponderFen = afterMyMove
        // 候选应招的优先级：历史统计里对手真走过的在前，引擎主变第二步在后。
        // 单猜主变第二步实测命中率只有 27%，加 MultiPV 2 到 41.4%，两个候选全都来自引擎；
        // 「这个人上次就这么走」是引擎给不出来的信息。
        val hist = ReplyBook.top(afterMyMove, 2)
        val cands = ArrayList<String>()
        for (r in hist) if (r.length >= 4 && r !in cands) cands.add(r)
        if (knownReply.length >= 4 && knownReply !in cands) cands.add(knownReply)
        try {
            Ponder.start(ctx, afterMyMove, cands, ms, d, two)
            ponderLaunchedFor = afterMyMove
            LogFile.w(TAG, "预判启动 fen=$afterMyMove 历史应招=${hist.joinToString(" ")} 引擎应招=$knownReply 双候选=$two 策略=质量收敛 看门狗${ms}ms 深度保险丝$d 并行实例=${if (two) 2 else 1}")
        } catch (t: Throwable) {
            LogFile.w(TAG, "预判启动失败：${t.message}")
        }
    }

    private fun verify(
        before: String, expected: String, afterMyMove: String = "", knownReply: String = "",
        baseShot: AutoReader.Shot? = null
    ) {
        if (!running) return
        val ctxV = ctxRef ?: return
        val verifyAt = System.currentTimeMillis()
        AutoReader.readOnce(ctxV, allowProvisional = true, fastBase = baseShot) { shotRaw, detail ->
            // 「屏面未变」返回的正是已经套过人工纠正层的 baseShot，不能再重复套一遍。
            val shot = if (detail == "屏面未变") shotRaw else shotRaw?.let { applyManualOverlay(it) }
            main.post {
                if (!running) return@post
                if (detail == "屏面未变") {
                    LogFile.w(TAG, "出招后复查：棋盘棋子占位/字形未变，复用已确认盘面（语义快路 ${System.currentTimeMillis() - verifyAt}ms）")
                }
                // 读屏给的 fen 是完整 FEN（盘面 + 走子方后缀），而 expected/before 里混用盘面部分。
                // 18 日实测：以前直接拿完整 FEN 和纯盘面的 expected 比，永远不相等 → 每次都掉进
                // 「对手已应招」分支：不等对手、不设硬闸门、轮次也没翻，结果 4 秒思考一完就抢着点，
                // 对局拒绝后才露馅（10:19 那局）。这里统一只比盘面部分。
                val rawBoard0 = shot?.fen?.substringBefore(' ')
                val beforeBoard = before.substringBefore(' ')
                val oppSide0 = if (lastMine == Pc.RED || lastMine == Pc.BLACK) 1 - lastMine else -1
                fun recordOwnOnce() {
                    if (lastMine != Pc.RED && lastMine != Pc.BLACK) return
                    if (lastOwnFrom !in 0..89 || lastOwnTo !in 0..89) return
                    // 已确认我方那步落稳：被纠错的子若从起点走到落点，纠正层跟着搬过去。
                    moveManualOverlay(lastOwnFrom, lastOwnTo)
                    val mvOwn = (lastOwnFrom shl 8) or lastOwnTo
                    val uOwn = Notation.ucci(mvOwn)
                    val cnOwn = runCatching { Notation.move(Position(beforeBoard), mvOwn) }.getOrNull()
                    val scoreOwn = if (EvalBus.has) xq.EvalText.scoreLabel(EvalBus.redCp, EvalBus.mateRed) else ""
                    if (lastOwnGaveCheck) ownCheckRun++ else ownCheckRun = 0
                    LogFile.w(TAG, "连续将军计数：我方已连续 $ownCheckRun 手将军（本手=${if (lastOwnGaveCheck) "将军" else "非将军"}）")
                    Timeline.record(
                        lastMine, if (cnOwn.isNullOrEmpty() || cnOwn == "??") uOwn else cnOwn, uOwn,
                        scoreOwn, "自动", expected.substringBefore(' ')
                    )
                }
                // 对手落点上的子被认成同色另一种子（实际黑车吃兵落 g5 被认成黑卒）：先从 expected
                // 出发把对手每个合法着法走一遍，唯一一格同色认错的结果才是真实盘面。
                val noisyOpp = if (rawBoard0 != null && expected.isNotEmpty() && oppSide0 >= 0)
                    try { repairNoisyMove(expected, rawBoard0, oppSide0) } catch (_: Throwable) { null } else null
                // 同色换子先按 expected 还原，再走非法修复。否则 legalize 里的 repaintPawn 会把
                // 被认成己方兵的红仕直接翻成对面卒，raw 变成「合法但错误」的盘面。
                val rawSwap0 = if (rawBoard0 != null && expected.isNotEmpty() && cellDiff(expected, rawBoard0) in 1..6)
                    (repairTypeSwap(expected, rawBoard0) ?: rawBoard0).substringBefore(' ') else rawBoard0
                if (rawSwap0 != null && rawBoard0 != null && rawSwap0 != rawBoard0.substringBefore(' ')) {
                    LogFile.w(TAG, "出招后确认：同色换子识别错，先按期望盘面还原：raw=${rawBoard0.substringBefore(' ')} → $rawSwap0")
                }
                // 出招后引擎常因「某子被读错 → 数量超编」把整帧判成不合法（10:48 真机：i2 黑车
                // 读成黑卒，卒 6 个超编，连续 12 秒判读不稳定直到关自动）。这类候选盘面先按
                // 「我们走完后的期望盘面」推断修复（把 i2 的卒还原成车），再看是不是走成了 / 对手应招。
                val rawBoard = if (rawSwap0 != null && strictIllegalFen(rawSwap0) != null &&
                    expected.isNotEmpty() && (lastMine == Pc.RED || lastMine == Pc.BLACK))
                    legalize(rawSwap0, expected, lastMine)?.substringBefore(' ') ?: rawSwap0
                else rawSwap0
                // 同色换子（把炮读成车之类）100% 是识别错：按 expected 还原再比，
                // 否则会白判成「对手已应招」或「没走成」，多花一轮。
                var fen = if (rawBoard != null && expected.isNotEmpty() && cellDiff(expected, rawBoard) in 1..6)
                    (repairTypeSwap(expected, rawBoard) ?: rawBoard).substringBefore(' ') else rawBoard
                if (fen != null && noisyOpp != null && fen != expected && fen != beforeBoard) {
                    val nb = noisyOpp.substringBefore(' ')
                    if (nb != fen) LogFile.w(TAG, "出招后确认：对手落点认错兵种，按合法着法还原：raw=$fen → 修正=$nb")
                    fen = nb
                }
                // 既不是走成也不是对手任何一步的 raw，如果只比 expected 差一两格（残影多一个子、
                // 棋子换色等），按识别噪声处理：我方那步已经落稳。真对手应招至少动两格，且会先被
                // 上面的精确/容错合法着法识别，不会落到这里。
                val exactOpp = fen != null && oppSide0 >= 0 && expected.isNotEmpty() && moverByLegalMove(expected, fen, oppSide0) >= 0
                // 12-25 真机：点击其实没生效，raw 里我方马还在原位被读成 p、目标格还是红炮，
                // 只因与 expected 差 2 格就被旧 noiseClose 当成「识别噪声、已经走成」，于是错误确认并
                // 反复重读同一未落子盘面直到自停。近似盘面只有在落点确实出现我方那颗子时才算走成：
                // 落点必须从走前的非己方/空位变成 expected 的己方棋子，raw 在落点也认出同一兵种。
                val expCells = if (expected.isNotEmpty()) fenBoard(expected) else CharArray(0)
                val fenCells = if (fen != null) fenBoard(fen) else CharArray(0)
                val landingProven = lastOwnTo in 0..89 && expCells.size == 90 && fenCells.size == 90 &&
                    expCells[lastOwnTo].isLetter() && fenCells[lastOwnTo] == expCells[lastOwnTo]
                val noiseClose = fen != null && fen != expected && fen != beforeBoard && !exactOpp && expected.isNotEmpty() &&
                    cellDiff(expected, fen) in 1..2 && landingProven
                if (fen != null && fen != expected && fen != beforeBoard && !exactOpp && expected.isNotEmpty() &&
                    cellDiff(expected, fen) in 1..2 && !landingProven) {
                    LogFile.w(TAG, "出招后确认：盘面虽近似期望，但落点没有我方棋子，不能算走成：raw=$fen 期望=$expected 落点=$lastOwnTo")
                }
                if (noiseClose) LogFile.w(TAG, "出招后确认：读到近似期望盘面（差 ${cellDiff(expected, fen)} 格，非对手着法，落点棋子已对上），按识别噪声处理：raw=$fen 期望=$expected")
                when {
                    fen == null -> {
                        // 以前这里静默 later(900){ verify } 无限重试、detail 直接丢掉：
                        // 真机 22:52:39 出招后连续 32 次没读到盘面，状态永远停在「出招 X」，
                        // 用户看到的就是「对面走完我方干等、时间快没了都不动」。
                        verifyNull++
                        verifyShaky++
                        val n = verifyNull
                        if (n <= 2 || n % 4 == 0) {
                            LogFile.w(TAG, "出招后确认：读屏失败（连续第 $n 次）detail=$detail 期望=$expected 基准=$before")
                        }
                        if (n >= VERIFY_NULL_MAX || verifyShaky >= 12) {
                            verifyNull = 0
                            verifyShaky = 0
                            LogFile.w(TAG, "出招后连续 $n 次读不到盘面（$detail），不再干等：交回主循环重新读盘（基准保留）")
                            AutoReader.dumpLastFrame("verify-null:$detail")
                            status("出招后一直读不到盘面（$detail），重新读盘")
                            lastBeat = System.currentTimeMillis()
                            later(300L) { step() }
                        } else {
                            status("出招后确认中…读屏失败：$detail（第 $n 次）")
                            // 「判读不稳定」多半是落子高亮/残影还在的一帧：旧代码读完后还歇 900ms，
                            // 实测两次结果相隔约 1.25 秒，对手走完还要再等好几秒才看见。
                            // 动画期间本来就只有过渡帧，短间隔多读几次；真读不到再用长一点的间隔。
                            later(if (detail == "判读不稳定") 120L else 400L) { verify(before, expected, afterMyMove, knownReply, baseShot) }
                        }
                    }
                    fen == expected || noiseClose -> {
                        recordOwnOnce()
                        applied++
                        noEffectPending = 0
                        verifyNull = 0
                        verifyShaky = 0
                        lastBeat = System.currentTimeMillis()
                        AutoPlayer.resetTapGap()
                        // 走成了：从现在起必须先看到对手的应招才允许再走（防连走两步的硬闸门）
                        needOppMove = true
                        needOppSince = System.currentTimeMillis()
                        transitRetry = 0
    lastFen = expected
    syncManualBase(expected)
    if (lastMine == Pc.RED || lastMine == Pc.BLACK) turnFor = 1 - lastMine
                        retry = 0
                        noEffectFlip = 0
                        noEffectAt = 0L
                        noEffectFen = ""
                        waitSince = 0L
                        status("走成了，等对手")
                        lastGoodAt = System.currentTimeMillis()
                        // 0.3.93：把「我方走完、轮到对手」的盘面也记进历史。
                        // 以前 fenHist 只有主循环 954 行记的「我方回合」盘面（A、B 交替），
                        // 我方走完后的 X、Y 从没进过历史 → wouldPerpetualCheck / wouldRepeatPosition
                        // 里 lastIndexOf(after) 永远 -1，长将检测整局失效（22:08 真机连将 30 多手）。
                        // 补记之后历史是 A,X,B,Y,… 交替，偏移奇偶才对得上。
                        if (expected.isNotEmpty()) notePosition(expected)
                        startPonder(afterMyMove, knownReply)
                        later(pollMs) { step() }
                    }
                    fen == beforeBoard -> {
                        verifyNull = 0
                        verifyShaky = 0
                        lastBeat = System.currentTimeMillis()
                        if (noEffectPending < 1) {
                            noEffectPending++
                            LogFile.w(TAG, "点了没生效？先复读一次确认：$before")
                            later(400L) { verify(before, expected, afterMyMove, knownReply, baseShot) }
                            return@post
                        }
                        noEffectPending = 0
                        // 用户实测的不变量（13:51）：**只要真轮到我们走，点击从来不会没生效。**
                        // 所以「点了没生效」不是「点击被吞」，而是「其实还没轮到我方」的硬证据。
                        // 13:44 那局就是这么死的：同一手重试 3 次（还把 tapGap 一路加到 860~980ms），
                        // 然后被「8 帧没进展」看门狗抢先判成结算页，而真正的翻转逻辑（retry>=5）
                        // 根本没跑到；更糟的是这里原本还有 `lastFen = ""`，把基准清掉了，
                        // 下一帧只能走「无基准 + 光圈/计时器兜底」，而计时器正好在骗人。
                        //
                        // 现在：第一次没生效就翻轮次、不重试、**保留基准**（盘面没变，基准仍正确）。
                        if (lastMine >= 0) {
                            val wasMine = lastMine
                            turnFor = 1 - wasMine
                            retry = 0
                            noEffectFlip++
                            // r27：记下翻转时刻和基准，给「等对手走」分支留翻回来的口。
                            noEffectAt = System.currentTimeMillis()
                            noEffectFen = before
                            waitSince = 0L
                            needOppMove = false
                            needOppSince = 0L
                            LogFile.w(
                                TAG,
                                "这一手点了没生效 —— 按实测规律这就是「还没轮到我方」，" +
                                    "翻转为等${sideName(turnFor)}方（原判${sideName(wasMine)}方，第 $noEffectFlip 次），" +
                                    "基准保留=$before 不重试"
                            )
                            status("点了没生效，应该还没轮到我方，等对手")
                            later(pollMs) { step() }
                            return@post
                        }
                        // 极少数：不知道自己执哪一方（lastMine 未知）时没法翻轮次，才走老路重试。
                        retry++
                        AutoPlayer.widenTapGap()
                        // 兜底：结算页不一定会被判成「将死」（比如对手赢、认输、超时），
                        // 这时点击落在结算页上什么也不会发生，盘面永远不变。
                        // 实测 12:56 就这样空转了一分多钟，反复推同一手 i9g9。
                        if (retry >= 5) {
                            retry = 0
                            status("同一手连续 5 次没生效，多半对局已结束")
                            finishGame()
                            return@post
                        }
                        status("这一手没走成，重试第 $retry 次")
                        // JJ 在走子动画/对方应招的瞬间会吞掉点击：第一次只等一下，
                        // 越往后等得越久（900/1500/2200/2500），别在同一秒里反复点。
                        val wait = when (retry) {
                            1 -> 900L
                            2 -> 1500L
                            3 -> 2200L
                            else -> 2500L
                        }
                        later(wait) { step() }
                    }
                    else -> {
                        noEffectPending = 0
                        // 我方那步还在动画里（起点已空、落点还没出现）：这既不是 expected 也不是 before。
                        // 以前直接当成「对手已应招」，于是 applied 不加、轮到谁也不对，
                        // 接着 step 里的「等红方先走」守卫拦 12 秒，超时后连走第二步。
                        if (transitRetry < 3 && lastMine >= 0 && inTransit(beforeBoard, fen, lastMine)) {
                            transitRetry++
                            LogFile.w(TAG, "我方那步还在动画里（第 $transitRetry 次），重读确认：$fen")
                            later(250L) { verify(before, expected, afterMyMove, knownReply, baseShot) }
                            return@post
                        }
                        transitRetry = 0
                        // 只有「从 expected 出发，对手走了一步合法着法能到达」才算对手已应招。
                        // 识别乱帧（多子/少子/子力位置非法）既不是走成也不是原样，就别急着往下走：
                        // 重读几帧，直到看清为止。
                        val oppSide = if (lastMine == Pc.RED || lastMine == Pc.BLACK) 1 - lastMine else -1
                        val oppMove = if (oppSide >= 0 && expected.isNotEmpty()) moverByLegalMove(expected, fen, oppSide) else -1
                        if (oppMove < 0) {
                            verifyShaky++
                            if (verifyShaky <= 2 || verifyShaky % 4 == 0) {
                                LogFile.w(TAG, "出招后确认：读到的盘面既不像走成也不像对手应招（第 $verifyShaky 次），重读：$fen 期望=$expected")
                            }
                            if (verifyShaky >= 12) {
                                verifyShaky = 0
                                LogFile.w(TAG, "出招后连续 12 次读不准盘面，交回主循环重新读盘（基准保留为期望盘面）")
        lastFen = expected
        syncManualBase(expected)
        needOppMove = true
                                needOppSince = System.currentTimeMillis()
                                verifyNull = 0
                                later(300L) { step() }
                            } else {
                                status("出招后确认中…盘面读不准，重读")
                                later(100L) { verify(before, expected, afterMyMove, knownReply, baseShot) }
                            }
                            return@post
                        }
                        // 对手已经应招了：基准留在 expected，下一轮读到新盘面自然会接着走。
                        // applied 必须加：对手能应招就说明我方那步已经落稳了。
                        recordOwnOnce()
                        applied++
                        verifyNull = 0
                        verifyShaky = 0
                        lastBeat = System.currentTimeMillis()
                        sawOppMove = true
    lastFen = expected
    syncManualBase(expected)
    // 对手应招后轮到我们；硬闸门已由对手这步兑现，清掉。
                        if (oppSide >= 0) turnFor = lastMine
                        needOppMove = false
                        needOppSince = 0L
                        retry = 0
                        status("对手已应招")
                        startPonder(afterMyMove, knownReply)
                        // 这帧已经验证过是对手合法应招后的盘面：直接把同一帧交给 step 思考，
                        // 不再 later(200)+重抓屏（旧日志白等 1.69 秒才从「对手已应招」变成「思考中」）。
                        val verifiedShot = shot
                        if (verifiedShot != null) {
                            AutoReader.injectNext(verifiedShot.copy(fen = fen))
                            LogFile.w(TAG, "对手应招帧已验证，直接交给思考（不重抓屏）")
                            later(0L) { step() }
                        } else {
                            later(100L) { step() }
                        }
                    }
                }
            }
        }
    }

    /**
     * 这一帧能不能单帧就认（不必等第二帧一致）。
     * 判据：① 恰好一格由有子变空、一格由空变子（吃子、同格换子都不放行）；
     *       ② 动的那个子是马/相/仕/帅 —— 它们走固定格子，动画中间帧不会落在合法落点上，
     *          所以单帧就能确定；车/炮/兵走直线，中途每格都合法，单帧会误判成「已经走完了」。
     */
    /**
     * 我方那一步是不是还在动画里：起点已变空、落点还没出现，其余格全一样。
     * moverByLegalMove 要求「恰好一格变空 + 一格变子」，判不出这种中间帧，所以要单独判。
     */
    private fun inTransit(before: String, cur: String, mine: Int): Boolean {
        val a = fenBoard(before)
        val b = fenBoard(cur)
        if (a.isEmpty() || b.isEmpty()) return false
        var emptied = 0
        var other = 0
        for (i in 0 until 90) {
            if (a[i] == b[i]) continue
            val minePiece = a[i] != ' ' && a[i].isUpperCase() == (mine == Pc.RED)
            if (minePiece && b[i] == ' ') emptied++ else other++
        }
        return emptied == 1 && other == 0
    }

    private fun quickAcceptable(prevFen: String, curFen: String): Boolean {
        val x = fenBoard(prevFen)
        val y = fenBoard(curFen)
        if (x.size != 90 || y.size != 90) return false
        var src = -1
        var dst = -1
        for (i in 0 until 90) {
            val pch = if (x[i] == ' ') '.' else x[i]
            val qch = if (y[i] == ' ') '.' else y[i]
            if (pch == qch) continue
            if (pch != '.' && qch == '.') {
                if (src >= 0) return false
                src = i
            } else if (pch == '.' && qch != '.') {
                if (dst >= 0) return false
                dst = i
            } else {
                return false
            }
        }
        if (src < 0 || dst < 0) return false
        val mover = x[src].uppercaseChar()
        return mover == 'N' || mover == 'B' || mover == 'A' || mover == 'K'
    }

    /** 盘面上的子数（吃子时两边不等） */
    private fun pieceCount(fen: String): Int {
        var n = 0
        for (ch in fen.substringBefore(' ')) if (ch.isLetter()) n++
        return n
    }

    /** 两盘面逐格对比，给人看的：例如「-c(0,7) +N(2,4)」。排查「读屏失败重读」用 */
    private fun diffCells(a: String, b: String): String {
        val x = fenBoard(a)
        val y = fenBoard(b)
        if (x.size != 90 || y.size != 90) return "盘面长度不对"
        val sb = StringBuilder()
        for (i in 0 until 90) {
            val p = if (x[i] == ' ') '.' else x[i]
            val q = if (y[i] == ' ') '.' else y[i]
            if (p != q) {
                sb.append(if (q == '.') "-" else if (p == '.') "+" else "~")
                    .append(p).append(q).append('(').append(i / 9).append(',').append(i % 9).append(") ")
            }
        }
        return if (sb.isEmpty()) "无差异" else sb.toString().trim()
    }

    /** 两串 FEN 的字符差；长度不同直接当作「全变了」 */
    /** 两帧差几格（按格子数，不是按字符数；FEN 里空格是数字，字符差会把 9 和 1 算成一样） */
    private fun cellDiff(a: String, b: String): Int {
        val x = fenBoard(a)
        val y = fenBoard(b)
        if (x.size != 90 || y.size != 90) return 99
        var n = 0
        for (i in 0 until 90) if (x[i] != y[i]) n++
        return n
    }

    /**
     * 同色换子修复：把 cur 里「同色但类型变了」的格按 prev 还原，返回修好的 FEN；没有可修的返回 null。
     *
     * 安全性：同色 = 同一方的子，而同一方的子不会被对方吃掉、也不会两个叠在一格，
     * 所以这种差异只可能来自识别。真正危险的只有「prev 本身把空格读成了子」——
     * 那种情况修完会剩下一个「凭空消失」，后面「一步合法着法解释不了就重读」的闸门会挡住。
     */
    private fun repairTypeSwap(prevFen: String, curFen: String): String? {
        val x = fenBoard(prevFen)
        val y = fenBoard(curFen)
        if (x.size != 90 || y.size != 90) return null
        var fixed = 0
        for (i in 0 until 90) {
            if (x[i] == y[i]) continue
            if (x[i] != ' ' && y[i] != ' ' && x[i].isUpperCase() == y[i].isUpperCase()) {
                y[i] = x[i]
                fixed++
            }
        }
        if (fixed == 0) return null
        return boardToFen(y, curFen.substringAfter(' ', ""))
    }

    /**
     * 判「这一帧的差异全部来自识别」：还原后正好等于基准（说明对手根本没走）。
     * 只在两种情况下成立：
     *  - 差异正好 1 格（不管同色不同色、有子没子）—— 单格误读；
     *  - 差异多格，但**每一格**都是「同色、非空」的换子 —— 同一方的子不会凭空多/少/叠。
     * 返回基准盘面（带读到那一侧的走子方后缀），不成立返回 null。
     */
    private fun restoreToBase(prevFen: String, curFen: String): String? {
        val x = fenBoard(prevFen)
        val y = fenBoard(curFen)
        if (x.size != 90 || y.size != 90) return null
        var nd = 0
        var allSameColor = true
        for (i in 0 until 90) {
            if (x[i] == y[i]) continue
            nd++
            if (x[i] == ' ' || y[i] == ' ' || x[i].isUpperCase() != y[i].isUpperCase()) allSameColor = false
        }
        if (nd == 0) return null
        if (nd != 1 && !allSameColor) return null
        return prevFen
    }

    /** 90 格写回 FEN；tail 是「走子方 - - 0 1」那一截，没有就不补（读屏给的 FEN 只有盘面） */
    private fun boardToFen(b: CharArray, tail: String): String {
        val sb = StringBuilder()
        for (r in 0 until 10) {
            if (r > 0) sb.append('/')
            var empty = 0
            for (c in 0 until 9) {
                val ch = b[r * 9 + c]
                if (ch == ' ') {
                    empty++
                } else {
                    if (empty > 0) { sb.append(empty); empty = 0 }
                    sb.append(ch)
                }
            }
            if (empty > 0) sb.append(empty)
        }
        return if (tail.isEmpty()) sb.toString() else sb.append(' ').append(tail).toString()
    }

    private fun fenDiff(a: String, b: String): Int {
        if (a.isEmpty() || b.isEmpty()) return 99
        if (a.length != b.length) return 99
        var n = 0
        for (i in a.indices) if (a[i] != b[i]) n++
        return n
    }

    private fun hasBothKings(pos: Position): Boolean {
        var red = false
        var black = false
        for (sq in 0 until 90) {
            val p = pos.b[sq]
            if (p == 0 || Pc.type(p) != Pc.K) continue
            if (Pc.side(p) == Pc.RED) red = true else black = true
        }
        return red && black
    }

    /**
     * 上一帧 → 这一帧，谁走了一步。返回 Pc.RED / Pc.BLACK，判断不出来返回 0。
     *
     * 判据是「落点」：一步棋只有落点那一格会从空（或敌方子）变成走子方的子。
     * 吃子时起点消失、落点的敌子消失、落点出现自己的子 —— 按「出现」计数仍然是 1:0，
     * 按「涉及的颜色」计数就会变成 2:1 而误判。
     */
    /** 轮次变量推进日志用：-1 是「还不知道」，别再打印成「红」把排查带偏 */
    private fun sideName(s: Int): String = when (s) {
        Pc.RED -> "红"
        Pc.BLACK -> "黑"
        else -> "未知"
    }

    private fun moverOf(prevFen: String, curFen: String): Int {
        val a = fenBoard(prevFen)
        val b = fenBoard(curFen)
        if (a.size != 90 || b.size != 90) return -1
        var appearRed = 0; var appearBlack = 0
        var goneRed = 0; var goneBlack = 0
        var changed = 0
        for (i in 0 until 90) {
            val p = a[i]
            val q = b[i]
            if (p == q) continue
            changed++
            if (q != ' ' && q != p) {
                if (q.isUpperCase()) appearRed++ else appearBlack++
            }
            if (p != ' ' && p != q) {
                if (p.isUpperCase()) goneRed++ else goneBlack++
            }
        }
        // 一步棋：落点新增己方子 1 个、起点消失己方子 1 个，另一色最多在落点少 1 个（吃子）。
        // 变化格超过 4 个说明这一帧读错了，宁可不判也别判反。
        if (changed > 4) return -1
        if (appearRed == 1 && goneRed == 1 && appearBlack == 0 && goneBlack <= 1) return Pc.RED
        if (appearBlack == 1 && goneBlack == 1 && appearRed == 0 && goneRed <= 1) return Pc.BLACK
        return -1
    }

    /**
     * 用规则引擎验证「上一帧盘面走一步合法着法，能不能得到这一帧」。
     *
     * 这是判断轮次最硬的证据：一步棋只动一个子，所以「对手的马已经跳走」这种变化，
     * 必然能被某一步合法着法解释；如果一个都解释不了，说明这一帧读错了
     * （走子动画中间帧、起点残影、新位置被光晕遮住、漏读一个子……）。
     * 以前只做字符计数差分，解释不了就「兜底翻转轮次」，一有噪声就把轮次弄反，
     * 然后照着错盘面出招 —— 用户看到的「马都跳走了他还以为没走」就是这么来的。
     *
     * @return 走子方（Pc.RED / Pc.BLACK）；解释不了返回 -1
     */
    private fun sideFen(board: String, side: Int): String =
        board + (if (side == Pc.RED) " w" else " b") + " - - 0 1"

    /** 盘面数组与 FEN 解析出来的 90 格是否完全一致（不拼字符串，省掉大量 toFen） */
    private fun sameBoard(b: IntArray, target: CharArray): Boolean {
        for (i in 0 until 90) {
            val p = b[i]
            val want = target[i]
            if (want == ' ') {
                if (p != 0) return false
                continue
            }
            val ty = when (want.lowercaseChar()) {
                'k' -> Pc.K; 'a' -> Pc.A; 'b' -> Pc.B; 'n' -> Pc.N
                'r' -> Pc.R; 'c' -> Pc.C; 'p' -> Pc.P; else -> 0
            }
            if (ty == 0) return false
            if (p != Pc.of(if (want.isUpperCase()) Pc.RED else Pc.BLACK, ty)) return false
        }
        return true
    }

    /**
     * 用规则引擎解释「上一帧 → 这一帧」的盘面变化。
     *
     * 先试一步；一步解释不了再试**对手连走两步**（快棋、悔棋、我们漏看一帧都会这样）。
     * 一步都解释不了就是这一帧读错了（动画中间帧、起点残影、新位置被光晕遮住、漏读一个子），
     * 必须重读，绝不能猜 —— 以前靠字符计数差分，解释不了就「兜底翻转轮次」，
     * 一有噪声就把轮次弄反，然后照着错盘面出招，就是用户看到的「马都跳走了他还以为没走」。
     *
     * 参考 XYuki-cloud/xiangqi-assistant 的 PositionHistory：合法走子后才恢复轮次，
     * 跨多步恢复要有范围和预算，歧义不猜。
     *
     * @return 一步能解释时返回走子方（Pc.RED / Pc.BLACK）；两步能解释时返回 10 + 对手方
     *         （调用方按 turnFor = 1 - (返回值-10) = 我方 算下一手）；解释不了返回 -1
     */
    /** 在 prevFen 里找走子方 side 走出的一步合法着法，使其结果恰好等于 curFen；返回（中文记谱, UCCI）。 */
    private fun findOpponentMove(prevFen: String, curFen: String, side: Int): Pair<String, String>? {
        val target = fenBoard(curFen.substringBefore(' '))
        if (target.size != 90) return null
        val fen = sideFen(prevFen.substringBefore(' '), side)
        val probe = try { Position(fen) } catch (_: Throwable) { return null }
        val out = IntArray(192)
        val n = try { probe.generateLegal(out) } catch (_: Throwable) { return null }
        for (i in 0 until n) {
            val m = out[i]
            val pos = try { Position(fen) } catch (_: Throwable) { continue }
            try { pos.doMove(m) } catch (_: Throwable) { continue }
            if (!sameBoard(pos.b, target)) continue
            val u = try { Notation.ucci(m) } catch (_: Throwable) { continue }
            val cn = try { Notation.move(Position(fen), m) } catch (_: Throwable) { "" }
            return Pair(if (cn.isEmpty() || cn == "??") u else cn, u)
        }
        return null
    }

    private fun moverByLegalMove(prevFen: String, curFen: String, mine: Int): Int {
        val prev = prevFen.substringBefore(' ')
        val cur = curFen.substringBefore(' ')
        if (prev == cur) return -1
        val target = fenBoard(cur)
        if (target.size != 90) return -1
        val out1 = IntArray(192)
        val out2 = IntArray(192)
        // 第一遍：只找「一步合法着法」能解释的（两个走子方都试）。一步能解释就绝不往两步凑。
        for (side in intArrayOf(Pc.RED, Pc.BLACK)) {
            val base = try { Position(sideFen(prev, side)) } catch (t: Throwable) { continue }
            val n1 = try { base.generateLegal(out1) } catch (t: Throwable) { 0 }
            if (n1 <= 0) continue
            val moves1 = out1.copyOf(n1)
            for (m1 in moves1) {
                // 每次都从干净局面重建：中途抛异常不会把盘面弄脏
                val pos = try { Position(sideFen(prev, side)) } catch (t: Throwable) { continue }
                try { pos.doMove(m1) } catch (t: Throwable) { continue }
                if (sameBoard(pos.b, target)) return side
            }
        }
        // 第二遍：两步才能解释 —— 两种都认：
        //   ① 对手一步 + 我方一步（常是「我方一步+对手应招」被交换律排成了这个顺序）；
        //   ② 我方一步 + 对手应招（16:03 实测：点击生效了但 verify 早读一帧误判「点了没生效」，
        //      下一帧是「我方一步+对手应招」两帧并一帧读进来）。
        // 两步都是规则引擎生成的真着法。两帧并一帧的实测场景都是「我方一步 + 对手应招」，
        // 两步之后轮到我方；返回值沿用旧编码 10 + 对手方（旧实现只认 side=1-mine 时也正好是 10+side），
        // 调用方算 turnFor = 1 - mv 得到我方 ✓。
        for (side in intArrayOf(Pc.RED, Pc.BLACK)) {
            val base = try { Position(sideFen(prev, side)) } catch (t: Throwable) { continue }
            val n1 = try { base.generateLegal(out1) } catch (t: Throwable) { 0 }
            if (n1 <= 0) continue
            val moves1 = out1.copyOf(n1)
            for (m1 in moves1) {
                val pos = try { Position(sideFen(prev, side)) } catch (t: Throwable) { continue }
                try { pos.doMove(m1) } catch (t: Throwable) { continue }
                val n2 = try { pos.generateLegal(out2) } catch (t: Throwable) { 0 }
                for (j in 0 until n2) {
                    val m2 = out2[j]
                    val c2 = try { pos.doMove(m2) } catch (t: Throwable) { continue }
                    val hit = sameBoard(pos.b, target)
                    try { pos.undoMove(m2, c2) } catch (t: Throwable) { }
                    if (hit) return 10 + (1 - mine)
                }
            }
        }
        return -1
    }

    /**
     * 容忍「走着走着那颗子被认成同色另一种子」的合法着法还原。
     *
     * 真机 12-18 11:21：黑车 c5xg5 吃掉红兵后，落在 g5 的黑车被模板认成黑卒 p。
     * raw 里 c5 已空、g5 是黑卒，整盘仍然合法（黑车少一个、黑卒没超编），
     * 所以既不进「非法盘面修复」，moverByLegalMove 的逐格相等也匹配不上；
     * 5 帧后被当成「无法解释」放弃基准，把错盘当基准，下一手直接把马送到 g5 被吃。
     *
     * 做法：从可信基准出发把 side 的每个真合法着法都走一遍，只允许结果盘面和 raw
     * **恰好一格不同、且两格都是非空同色棋子**（=移动后的那颗子被认错兵种）。
     * 必须有且只有一个不同的结果盘面，否则返回 null，歧义不猜。
     * 返回的是真实走完后的盘面（带 raw 的走子方后缀，不带后缀则只回盘面）。
     */
    private fun repairNoisyMove(prevFen: String, curFen: String, side: Int): String? {
        val prev = prevFen.substringBefore(' ')
        val target = fenBoard(curFen)
        if (prev.isEmpty() || target.size != 90) return null
        val out = IntArray(192)
        val n = try { Position(sideFen(prev, side)).generateLegal(out) } catch (_: Throwable) { return null }
        if (n <= 0) return null
        var found: String? = null
        for (i in 0 until n) {
            val m = out[i]
            val pos = try { Position(sideFen(prev, side)) } catch (_: Throwable) { continue }
            try { pos.doMove(m) } catch (_: Throwable) { continue }
            val actualBoard = try { pos.toFen().substringBefore(' ') } catch (_: Throwable) { continue }
            val actual = fenBoard(actualBoard)
            if (actual.size != 90) continue
            var diff = 0
            var ok = true
            for (sq in 0 until 90) {
                val a = actual[sq]
                val r = target[sq]
                if (a == r) continue
                diff++
                // 只接受：落点被认成同色另一种子（非空、同大小写、不同兵种）
                if (diff > 1 || a == ' ' || r == ' ' || a.isUpperCase() != r.isUpperCase()) {
                    ok = false
                    break
                }
            }
            if (!ok || diff != 1) continue
            if (found == null) found = actualBoard else if (found != actualBoard) return null
        }
        val b = found ?: return null
        val tail = curFen.substringAfter(' ', "")
        return if (tail.isEmpty()) b else "$b $tail"
    }

    /**
     * 「我方一步 + 对手应招」两步并成一帧，且某个落点被认成同色另一种子时的还原。
     *
     * 和 repairNoisyMove 同一判据（只接受非空、同色、不同兵种的一格误认），但枚举两层真合法着法：
     * 先从基准走 mine 方任意一步，再让对手任意应一步，结果盘面与 raw 只差 1~2 格同色兵种误认。
     * 只在所有命中指向同一个真实盘面时才采用，有歧义返回 null。
     * 真机 21:25:55 原始读数：基准 `.../5r2p/4R1P2/.../4A3R/...`（黑 r 在 f4、红 R 在 e5），
     * 我方车 f4→f8、红车 e5→e4 后 raw 的 f8 是黑卒 p（`4Ap3`），其余全对。
     */
    private fun repairNoisyTwoPly(baseFen: String, curFen: String, mine: Int): String? {
        val prev = baseFen.substringBefore(' ')
        val target = fenBoard(curFen)
        if (prev.isEmpty() || target.size != 90) return null
        if (mine != Pc.RED && mine != Pc.BLACK) return null
        val out1 = IntArray(192)
        val out2 = IntArray(192)
        var found: String? = null
        val root = try { Position(sideFen(prev, mine)) } catch (_: Throwable) { return null }
        val n1 = try { root.generateLegal(out1) } catch (_: Throwable) { 0 }
        if (n1 <= 0) return null
        val moves1 = out1.copyOf(n1)
        for (m1 in moves1) {
            val p1 = try { Position(sideFen(prev, mine)) } catch (_: Throwable) { continue }
            try { p1.doMove(m1) } catch (_: Throwable) { continue }
            val n2 = try { p1.generateLegal(out2) } catch (_: Throwable) { 0 }
            if (n2 <= 0) continue
            for (j in 0 until n2) {
                val m2 = out2[j]
                val c2 = try { p1.doMove(m2) } catch (_: Throwable) { continue }
                val actualBoard = try { p1.toFen().substringBefore(' ') } catch (_: Throwable) { "" }
                try { p1.undoMove(m2, c2) } catch (_: Throwable) { }
                if (actualBoard.isEmpty()) continue
                val actual = fenBoard(actualBoard)
                if (actual.size != 90) continue
                var diff = 0
                var ok = true
                for (sq in 0 until 90) {
                    val a = actual[sq]
                    val r = target[sq]
                    if (a == r) continue
                    diff++
                    if (diff > 2 || a == ' ' || r == ' ' || a.isUpperCase() != r.isUpperCase()) {
                        ok = false
                        break
                    }
                }
                if (!ok || diff !in 1..2) continue
                if (found == null) found = actualBoard else if (found != actualBoard) return null
            }
        }
        val b = found ?: return null
        val tail = curFen.substringAfter(' ', "")
        return if (tail.isEmpty()) b else "$b $tail"
    }

    /**
     * 这一帧是不是「我方刚走完那一手」的旧位残影/误读。
     *
     * 条件（全部满足才算）：
     *   ① 基准盘面里我方棋子在落点 lastOwnTo、起点 lastOwnFrom 是空的；
     *   ② 读到的一帧里落点变空、或换成了同色的另一种子（黑车被认成黑卒）；
     *   ③ 起点反而出现一颗我方颜色的棋子（常被认成同色另一兵种）；
     *   ④ 其余 88 格与基准完全一致。
     * 真机 20:31:02 原始读数：基准 `.../c2K5/1cBr1ABN1`（r 在 d9），
     * raw `.../c2K5/1cB1pABN1`（p 在旧位 e9、d9 空），正是这种帧。
     * 它看起来像「黑车 d9→e9 又走回去且落点被认成卒」，但黑方刚走完，不可能是黑方再走；
     * 按噪声略过，等画面稳定到落点即可，绝不能把基准改回旧位。
     */
    private fun ghostOfLastOwnMove(baseFen: String, rawFen: String): Boolean {
        val from = lastOwnFrom
        val to = lastOwnTo
        if (from !in 0 until 90 || to !in 0 until 90 || from == to) return false
        val a = fenBoard(baseFen)
        val b = fenBoard(rawFen)
        if (a.size != 90 || b.size != 90) return false
        val atTo = a[to]
        if (atTo == ' ') return false
        if (a[from] != ' ') return false
        val upper = atTo.isUpperCase()
        val bt = b[to]
        if (bt != ' ' && bt.isUpperCase() != upper) return false
        val bf = b[from]
        if (bf == ' ' || bf.isUpperCase() != upper) return false
        for (sq in 0 until 90) {
            if (sq == from || sq == to) continue
            if (a[sq] != b[sq]) return false
        }
        return true
    }

    /**
     * prev → cur 是不是 side 方走了一步得到的？是就返回那步的 ucci，不是返回空串。
     * 和 moverByLegalMove 用同一套判定（sideFen + generateLegal + sameBoard），只是把着法本身带出来。
     */
    private fun singleMoveUcci(prevFen: String, curFen: String, side: Int): String {
        val prev = prevFen.substringBefore(' ')
        val cur = curFen.substringBefore(' ')
        if (prev == cur) return ""
        val target = fenBoard(cur)
        if (target.size != 90) return ""
        val out = IntArray(192)
        val n = try { Position(sideFen(prev, side)).generateLegal(out) } catch (t: Throwable) { 0 }
        for (i in 0 until n) {
            val m = out[i]
            val pos = try { Position(sideFen(prev, side)) } catch (t: Throwable) { return "" }
            try { pos.doMove(m) } catch (t: Throwable) { continue }
            if (sameBoard(pos.b, target)) return try { Notation.ucci(m) } catch (t: Throwable) { "" }
        }
        return ""
    }

    /** FEN 的棋盘部分 → 90 格字符（第 0 格 = 黑方底线左端） */
    private fun fenBoard(fen: String): CharArray {
        val out = CharArray(90) { ' ' }
        val rows = fen.substringBefore(' ').split('/')
        if (rows.size != 10) return CharArray(0)
        var i = 0
        for (row in rows) {
            for (ch in row) {
                if (i >= 90) break
                if (ch.isDigit()) i += ch - '0' else out[i++] = ch
            }
        }
        return out
    }

    /**
     * 我方 = 屏幕下方那一方。
     *
     * 别再用「帅/将在下面」来判断：`BoardVision.read()` 已经把盘面归一成「红在下」（执黑时整盘
     * 转 180°），归一之后红帅永远在下面，于是永远判成我方执红——执黑时会去走对手的红棋，
     * JJ 拒收，连点 3 次就误判「本局结束」（2026-12-05 实测踩到）。
     * 归一化时记下的 `flipped` 才是唯一可靠的信号：翻转了就是执黑。
     */
    fun sideOf(g: BoardGrid?): Int = if (g != null && g.flipped) Pc.BLACK else Pc.RED

    /**
     * 兜底：没有网格信息时按帅/将位置猜（底部就是我方）。
     * 判据用「帅/将」而不是子数 —— 残局里底线可能已经空了（帅跑到宫顶），
     * 按子数数会把黑方误判成我方（踩过：帅在 rank 8、底线全空，判成黑方后连点 5 次都不成立）。
     */
    private fun mySide(pos: Position): Int {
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
}
