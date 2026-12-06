package com.xq.assist

import android.content.Context
import android.os.Handler
import android.os.Looper
import xq.Engine
import xq.Notation
import xq.Pc
import xq.Position
import xq.vision.BoardVision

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
    private const val OPENING_FEN = "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR"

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
    /** 现在轮到谁：0=不知道，Pc.RED / Pc.BLACK。只在盘面真的变了时才重算 */
    private var applied = 0
    private var turnFor = -1
    /** 上一帧→这一帧的差分结论（0=判不出），只用于日志 */
    private var lastFenMover = -1
    /** 这一局里有没有真见过对手落子。执黑时必须为 true 才允许我们动手（中途启动的兜底见 step 里那段） */
    private var sawOppMove = false
    /** 最近一次启动预判时的「我方落子后」完整 FEN（轮到对手走），用来给对手的实际应招归档 */
    private var ponderFen = ""
    /** verify 里连续几次判定「我方那步还在动画里」，最多 3 次 */
    private var transitRetry = 0
    /** 连续多少次「盘面变了但没有一步合法着法能解释」 */
    private var unexplained = 0
    /** 从什么时候开始等红方先走（0 = 没在等） */
    private var redWaitSince = 0L
    /** 上一帧读到的盘面 + 连续读到同一盘面的次数：动画中间帧不算数 */
    private var stableFen = ""
    private var stableCount = 0
    /** 我方执哪一方，落子时记一次 */
    private var lastMine = -1
    /** 「点了没反应」时翻转轮次的次数，翻两次还不行才认输结束 */
    private var noEffectFlip = 0
    /** 从什么时候开始在等对手走（0 = 没在等），用于「等太久」才去查结算页 */
    private var waitSince = 0L
    private var retry = 0
    /** 连续多少帧读到的盘面几乎没变（结算页最典型的症状：棋盘还在，但一直不动） */
    private var stillCount = 0
    private var lastSeenFen = ""
    private var deadCount = 0
    private var badCount = 0
    private var oppCheckCount = 0
    private var oppCheckFen = ""
    private var rematchTry = 0
    private var shotFail = 0

    /** 出招前复查抓屏失败已经重试了几次 */
    private var recheckRetry = 0

    /** 计时器连续几次给出同一个结论（+1 我方 / -1 对手），连续 2 次才算数 */
    private var clockRun = 0
    private var clockLast = 0

    /** 最近一次读屏给出的计时器结论：1=我方回合 -1=对手回合 0=看不出来 */
    private var clockVerdict = 0

    /** 计时器连续几次拦住我们落子；超过 4 次就不再拦（信号可能不可靠，不能把自己锁死） */
    private var clockBlock = 0
    private var tpl: List<BoardVision.Template>? = null
    private var ctxRef: Context? = null

    @Volatile
    private var thinkingAt = 0L
    @Volatile
    private var lastBeat = 0L
    @Volatile
    private var beatNote = "空闲"

    /** 引擎思考时间（毫秒）。真实对局 0.6–1.2 秒足够强，太快反而不像人 */
    /** 每手思考时长。实测同一局面：0.8s/1线程 = d17，5s/6线程 = d23（nps 从 197k 提到 795k） */
    var thinkMs: Long = 4000L
    /** 思考时长档位（毫秒），浮窗「思 Ns」按钮就在这几档里转。 */
    val THINK_LEVELS = longArrayOf(2000L, 3000L, 4000L, 6000L, 9000L)
    // 每一档配一个「目标深度」：`go depth D movetime T` 谁先到就停。
    // 好处是简单的局面早早到 D 就收手（省表），难的局面上限还是 T（不会变弱）。
    val LEVEL_DEPTHS = intArrayOf(16, 18, 20, 22, 24)

    /** 按当前时间上限取同一档的目标深度 */
    fun depthFor(ms: Long): Int {
        var idx = 0
        var best = Long.MAX_VALUE
        for (i in THINK_LEVELS.indices) {
            val d = Math.abs(THINK_LEVELS[i] - ms)
            if (d < best) { best = d; idx = i }
        }
        return LEVEL_DEPTHS[idx]
    }

    /** 把任意毫秒值吸附到最接近的档位（老版本存进来的、滑杆拖出来的都归到档位上） */
    fun snapToLevel(ms: Long): Long {
        var best = THINK_LEVELS[0]
        var d = Math.abs(THINK_LEVELS[0] - ms)
        for (v in THINK_LEVELS) {
            val e = Math.abs(v - ms)
            if (e < d) { d = e; best = v }
        }
        return best
    }
    /** 盘面没变时的轮询间隔 */
    var pollMs: Long = 300L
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

    fun start(ctx: Context) {
        if (running) return
        ctxRef = ctx.applicationContext
        tpl = TemplateStore.load(ctx)
        AutoReader.resetCache()
        PosCache.load(ctx)
        ReplyBook.load(ctx)
        // 预判专用的 1 号引擎实例提前在后台拉起来（首次要加载 50MB NNUE，1~3 秒），
        // 不然第一手预判会白等这段时间。
        Thread {
            try { PikafishHost.engine(ctx.applicationContext, 1) } catch (_: Throwable) { }
        }.apply { isDaemon = true; name = "engine1-warm" }.start()
        Ponder.abort()
        lastFen = ""
        retry = 0
        applied = 0
        sawOppMove = false
        transitRetry = 0
            turnFor = -1
            lastMine = -1
        stillCount = 0
        lastSeenFen = ""
        deadCount = 0
        shotFail = 0
        recheckRetry = 0
        clockRun = 0
        clockLast = 0
        clockVerdict = 0
        clockBlock = 0
        thinkingAt = 0L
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
        Ponder.abort()
        gen++
        thinkingAt = 0L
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
            "心跳 状态=$beatNote 空闲=${idle}ms lastFen=${lastFen.take(24)} 思考超时=$thinking"
        )
        // 读屏卡住超过 12 秒：浮窗会一直隐藏着，这里强制把它放回来，别让界面看起来像死了
        if (AutoReader.stuckMs() > 12000L) {
            LogFile.w(TAG, "读屏卡了 ${AutoReader.stuckMs()}ms，强制释放并恢复浮窗")
            AutoReader.forceRelease()
        }
        lastBeat = now
        if (thinking) {
            thinkingAt = 0L
            status("思考超时，跳过本轮")
            lastFen = ""
            turnFor = -1
            lastMine = -1
            later(400L) { step() }
        } else if (idle > 30000L) {
            // 12 秒没有任何进展：不是对手在长考（单机 AI 一两秒就应招），而是循环断了
            LogFile.w(TAG, "30 秒没进展，重新拉起循环")
            lastBeat = now
            lastFen = ""
            turnFor = -1
            lastMine = -1
            later(200L) { step() }
        }
        main.postDelayed({
            if (g == gen && running) heartbeat()
        }, 3000L)
    }

    private fun step() {
        if (!running) return
        val t = tpl ?: return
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
        AutoReader.readOnce(t) { shot0, detail ->
            main.post {
                if (!running) return@post
                lastBeat = System.currentTimeMillis()
                if (shot0 == null) {
                    shotFail++
                    // 抓屏连续失败说明系统的截图通道卡住了（ColorOS 实测会把回调拖到 5 秒以上），
                    // 与其每 1.5 秒空转，不如停下来提示一次
                    if (shotFail >= 6) {
                        status("抓屏连续失败 $shotFail 次（$detail），先停下")
                        stop()
                        return@post
                    }
                    status("读屏失败：$detail")
                    later(1500L) { step() }
                    return@post
                }
                shotFail = 0
                var shot = shot0
                // 同色换子修复：象棋里棋子不会变类型，同一方也不可能两个子叠在一格，
                // 所以「同一格、同色、但类型变了」100% 是识别错（实测对手走子动画时，紧挨着的
                // 那一格常被读成红车，差异形如 ~CR）。按旧值还原就能直接认，省一次重读（约 0.8 秒）。
                // 只在两帧只差几格时才修：差一大片说明根本不是同一盘棋（换局/整片漏读），修了反而错。
                if (lastFen.isNotEmpty() && cellDiff(lastFen, shot.fen) in 1..6) {
                    val fx = repairTypeSwap(lastFen, shot.fen)
                    if (fx != null) {
                        LogFile.w(TAG, "同色换子识别错，按旧值还原：差异=${diffCells(lastFen, shot.fen)} → $fx")
                        shot = shot.copy(fen = fx)
                    }
                }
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
                    later(pollMs) { step() }
                    return@post
                }
                val pos = Position(shot.fen)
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
                AutoReader.stickyGrid = shot.grid.xs + shot.grid.ys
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
                val chkMine = try { pos.inCheck(mine) } catch (t: Throwable) { false }
                val chkOpp = try { pos.inCheck(1 - mine) } catch (t: Throwable) { false }
                // 轮到谁：**只在盘面真的变了的时候重算**，其余时候沿用上一次的结论。
                // 以前每帧都拿 lastFen 重算，而 lastFen 只在「我方落子后」才更新，于是开局第一帧
                // 跟一个还没画全的旧帧比，差出一个红子就永远认成「红方刚走」，执红时一步不动。
                // 新开一局：JJ 把棋盘清回开局，上一局留下的 lastFen 跟它差一大片，
                // 差分必然算不出来，于是「翻转轮次」兜底会把黑方误判成该走的人，
                // 结果红方还没动我们就抢着点（22:51 实测白点一手 c6c5）。开局永远红先。
                val pureOpening = shot.fen.substringBefore(' ') == OPENING_FEN
                if (pureOpening) {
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
                // 直接以这一帧为基准，轮次交给下面的「将军关系」和「等红方先走」兜底。
                if (lastFen.isEmpty() && !pureOpening) {
                    LogFile.w(TAG, "无基准，直接以当前盘面为基准：${shot.fen}")
                    lastFen = shot.fen
                    turnFor = -1
                    unexplained = 0
                    waitSince = 0L
                }
                val baseFen = lastFen
                if (!pureOpening && shot.fen.substringBefore(' ') != baseFen) {
                    // 先用规则引擎问：上一帧走一步合法着法，能不能得到这一帧？
                    // 能 → 走子方确定，轮次可靠；不能 → 这一帧读错了，重读。
                    // 绝不再「解释不了就翻转轮次」：那条兜底是「马都跳走了他还以为没走」的根因。
                    val raw = moverByLegalMove(baseFen, shot.fen, mine)
                    val twoStep = raw >= 10
                    val mv = if (twoStep) raw - 10 else raw
                    if (mv == -1) {
                        unexplained++
                        LogFile.w(
                            TAG,
                            "盘面变化无法用一步合法着法解释（第 $unexplained 次），重读：${shot.fen} 差异=${diffCells(baseFen, shot.fen)} ${FloatHost.overlapInfo()}"
                        )
                        if (unexplained >= 5) {
                            // 连着 5 帧都解释不了：不是单帧噪声，多半是我们漏看了对手连走（快棋/悔棋），
                            // 或者旧基准本身是错的。丢掉旧基准重新对齐，轮次改由「将军关系」和下面的兜底判。
                            LogFile.w(TAG, "连续 $unexplained 帧无法解释，放弃旧基准重新对齐")
                            lastFen = shot.fen
                            unexplained = 0
                            turnFor = -1
                        }
                        stillCount = 0
                        lastSeenFen = shot.fen
                        // 动画帧/残影通常几百毫秒就过去，700ms 太宽；220ms 足够让动画走完
                        later(220L) { step() }
                        return@post
                    }
                    unexplained = 0
                    turnFor = 1 - mv
                    lastFenMover = mv
                    if (mv != mine) sawOppMove = true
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
                    LogFile.w(TAG, "盘面变化（${if (twoStep) "对手连走两步" else "一步合法着法"}验证通过） mover=${sideName(mv)} 轮到=${sideName(turnFor)}")
                    lastFen = shot.fen
                }
                if (chkMine != chkOpp) {
                    val byCheck = if (chkMine) mine else 1 - mine
                    if (turnFor != byCheck) {
                        LogFile.w(TAG, "按将军关系纠正轮次：轮到${sideName(byCheck)}方（差分给的是${sideName(turnFor)}）")
                    }
                    turnFor = byCheck
                    lastFen = shot.fen
                    waitSince = 0L
                }
                if (turnFor == -1 && shot.fen.substringBefore(' ') == OPENING_FEN) turnFor = Pc.RED  // 开局归红方走
                // JJ 把「上一手」那子外面套一圈亮绿环（17:43 截图实测：半径 60~80px，全棋盘只此一处）。
                // 差分给不出轮次的时候（中途启动 lastFen 为空、连续 5 帧解释不了而重新对齐），
                // 靠它直接读出上一手是谁走的，省掉执黑时白等的 12 秒「等红方先走」（17:41 用户反馈）。
                // 轮次已知时不覆盖差分结论 —— 差分比光圈可靠，光圈只当兜底。
                if (shot.glowSide >= 0) {
                    if (turnFor == -1) {
                        turnFor = 1 - shot.glowSide
                        LogFile.w(TAG, "轮次未知，按上一手光圈判定：${sideName(shot.glowSide)}方刚走，轮到${sideName(turnFor)}方")
                    }
                    if (shot.glowSide != mine) sawOppMove = true
                }
                // 执黑新局：必须先真看到红方走了一步才允许我们动手，否则下一帧读歪就白送一子。
                // 以前这里写 lastFenMover != Pc.RED，但它每帧都被清成 -1，等于永远成立；
                // 加上 verify 的「对手已应招」分支漏了 applied++，于是我们自己走完一步后
                // 又被这条守卫拦住干等 12 秒，超时后连走第二步（17:11 实测：车4进5 → 车4平7）。
                // 第二条信号：计时器。JJ 给双方各显示一个计时器，谁在思考谁的就在跳字，
                // 比两次截图那一栏的像素就能判出来（不用 OCR）。红方那一栏在棋盘上方、
                // 永远看得见；黑方那一栏在棋盘下方、会被我们自己的浮窗盖住一部分
                // （指纹里已经把浮窗挖掉），看得见就用、看不见就自动退回只信红方那条。
                // 两条都看不出来时仍然退回下面那个 12 秒上限 —— 宁可慢，不能抢走对手的回合。
                // 计时器判定：每帧都更新，连续 2 次同结论才算数
                clockVerdict = clockTurn(mine)
                if (clockVerdict >= 0) clockBlock = 0
                // 差分说轮到对手、但计时器说我方计时器在走 —— 计时器更直接，改按计时器。
                // 17:11 实测过执黑连走两步（车4进5 → 车4平7），根因就是差分把
                // 「我方那步还在动画里」当成了「对手已应招」，计时器不会被动画骗。
                if (clockVerdict > 0 && turnFor != -1 && turnFor != mine) {
                    LogFile.w(TAG, "差分说轮到${sideName(turnFor)}方，但计时器显示我方计时器在走，改按计时器")
                    turnFor = mine
                    lastFen = shot.fen
                    waitSince = 0L
                }
                // 执黑新局：必须先真看到红方走了一步才允许我们动手。
                // 没看到上一手光圈时用计时器补：红方计时器停了 / 黑方计时器在走 = 轮到我们。
                if (mine == Pc.BLACK && applied == 0 && !sawOppMove && shot.glowSide < 0 && clockVerdict > 0) {
                    LogFile.w(TAG, "没看到上一手光圈，按计时器判定轮到${sideName(mine)}方")
                    sawOppMove = true
                    turnFor = mine
                }
                if (mine == Pc.BLACK && applied == 0 && !sawOppMove) {
                    stillCount = 0
                    lastSeenFen = shot.fen
                    val nowW = System.currentTimeMillis()
                    if (redWaitSince == 0L) redWaitSince = nowW
                    if (nowW - redWaitSince < 12000L) {
                        status("等红方先走")
                        later(pollMs) { step() }
                        return@post
                    }
                    // 干等 12 秒还没见到红方落子：说明我们启动得晚，红方早就走完了，
                    // 而旧基准解释不了当前盘面。此时按当前盘面接手（认定轮到我方）。
                    // 风险是万一真轮到红方，JJ 会拒收这步点击，复查会发现盘面没变并重试，
                    // 不会把子走错位置。
                    LogFile.w(TAG, "等红方先走超时 12 秒，按当前盘面接手：${shot.fen}")
                    redWaitSince = 0L
                    lastFen = shot.fen
                    turnFor = mine
                    sawOppMove = true   // 已经决定接手，别再掉回 12 秒等待的循环
                }
                redWaitSince = 0L
                if (turnFor != -1 && turnFor != mine) {
                    // 还没轮到我们：别抢着动，也别让它被「没进展」的看门狗停掉
                    stillCount = 0
                    lastSeenFen = shot.fen
                    status("等对手走（轮到" + sideName(turnFor) + "方）")
                    later(pollMs) { step() }
                    return@post
                }
                pos.side = mine
                LogFile.w(TAG, "盘面 ${shot.fen} 我方=${if (mine == Pc.RED) "红" else "黑"}")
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
                    val fixed = repaintPawn(shot.fen)
                    if (fixed != null && strictIllegalFen(fixed) == null) {
                        boardFen = fixed
                        LogFile.w(TAG, "盘面违规（$illeg），兵/卒换色后合法：$fixed")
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
                val fen = boardFen.trim() + " " + (if (mine == Pc.RED) "w" else "b") + " - - 0 1"
                LogFile.w(TAG, "思考档 thinkMs=$thinkMs 盘面=" + boardFen.trim())
                Thread {
                    var mv = 0
                    var src = ""
                    var pvForPonder: List<String> = emptyList()
                    val wantDepth = depthFor(thinkMs)
                    // 先用 Pikafish（NNUE，专业级）；拿不到再退回自研引擎。
                    // 之前一直只用自研引擎，残局里搜索 1 层就收手，棋力差距非常明显。
                    if (ctx != null) {
                        // 三级取招：① 预判命中（对手走的就是我们猜的那步，引擎早搜完了）
                        //          ② 局面缓存（同一局面以前搜过，深度够就直接用）
                        //          ③ 真搜
                        var info: xq.UciEngine.Info? = null
                        var tag = ""
                        val guessed = Ponder.candidates()
                        if (Ponder.matches(fen)) {
                            val p = Ponder.await(fen, thinkMs + 1200L)
                            Ponder.abort()
                            // 闸门放宽到「本档目标深度 - 2」：真搜在本档时间内实测也只到 d15~d16，
                            // 原来要求 ≥ 目标深度比真搜本身还严，白白扔掉三成命中。
                            val gate = wantDepth - 2
                            if (p != null && p.depth >= gate) {
                                info = p
                                tag = "预判命中 d${p.depth}"
                            } else if (p != null) {
                                LogFile.w(TAG, "预判命中但深度 ${p.depth} 不够闸门 $gate（本档目标 $wantDepth），照常真搜")
                            }
                        } else if (guessed.isNotEmpty()) {
                            LogFile.w(TAG, "预判未命中：猜的是 ${guessed.joinToString(" ")}，对手走了别的，照常真搜")
                        }
                        if (info == null) {
                            val e = PosCache.get(fen, wantDepth)
                            if (e != null) {
                                info = xq.UciEngine.Info(e.ucci, e.cp, e.mate, e.depth, e.pv, 0L)
                                tag = "局面缓存 d${e.depth}"
                            }
                        }
                        if (info == null) {
                            Ponder.abort()
                            info = try { PikafishHost.analyze(ctx, fen, thinkMs, wantDepth) } catch (t: Throwable) { null }
                            if (info != null && info.bestMove.length >= 4) {
                                PosCache.put(fen, PosCache.Entry(info.bestMove, info.depth, info.scoreCp, info.mateIn, info.pv))
                                tag = "Pikafish d${info.depth}"
                            }
                        }
                        if (info != null && info.bestMove.length >= 4) {
                            mv = try { Notation.parseUcci(pos, info.bestMove) } catch (t: Throwable) { 0 }
                            if (mv != 0) {
                                src = tag
                                pvForPonder = info.pv
                                // 评分/主变必须落盘：只看「走了什么」没法判断这手是引擎自己选的、
                                // 还是识别把盘面读歪了（引擎以为领先结果被吃子，就是盘面错）。
                                val sc = when {
                                    info.mateIn != null -> "杀${info.mateIn}"
                                    info.scoreCp != null -> "评${info.scoreCp}"
                                    else -> "评?"
                                }
                                val pvCn = try { xq.Explain.pvChinese(fen, info.pv, 4).joinToString(" → ") } catch (t: Throwable) { "" }
                                LogFile.w(
                                    TAG,
                                    "引擎意见 $sc d${info.depth} 用时${info.elapsedMs}ms 主变${if (pvCn.isEmpty()) info.pv.take(4).joinToString(" ") else pvCn}"
                                )
                                // 评分写进总线，浮窗上常驻显示。fen 的走子方就是我方，
                                // 所以 info 里的分数/杀棋要乘上「我方是不是红方」换成红方视角。
                                // 这一步零额外开销：分数是引擎本来就算出来的。
                                val sgn = if (mine == Pc.RED) 1 else -1
                                if (info.scoreCp == null && info.mateIn == null) {
                                    EvalBus.putUnknown(tag)
                                } else {
                                    EvalBus.put((info.scoreCp ?: 0) * sgn, info.mateIn?.let { it * sgn }, info.depth, tag)
                                }
                            }
                        }
                    }
                    if (mv == 0) {
                        val r = try {
                            Engine(pos.clone(), ttBits = 16).think(depthFor(thinkMs) * 4, thinkMs)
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
                    val move = mv
                    val from = src
                    val pvOut = pvForPonder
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
                            val tplNow = tpl
                            if (tplNow == null) {
                                later(pollMs) { step() }
                            } else {
                                fun again() {
                                    AutoReader.readOnce(tplNow) { shot2, _ ->
                                        main.post {
                                            if (!running || g != gen) return@post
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
                                            if (f2 != shot.fen.substringBefore(' ')) {
                                                LogFile.w(TAG, "出招前复查：盘面已变（读到 $f2，原 ${shot.fen}），放弃这手重读")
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
        // 结算页的「再来一局」就在屏幕中下部，浮窗停在那儿会压住它，挪到上方去
        FloatHost.moveToTop()
        stop()
        status("本局结束，已停自动。自己开下一局后再点「自动」")
        HintBus.plain("本局结束，已停自动")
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
        val step = 3
        var y = h * 68 / 100
        while (y < h) {
            var x = 0
            while (x < w) {
                val c = bmp.getPixel(x, y)
                val r = (c shr 16) and 255
                val g = (c shr 8) and 255
                val b = c and 255
                if (g > 130 && g - r > 25 && g - b > 60) {
                    sx += x
                    sy += y
                    n++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                }
                x += step
            }
            y += step
        }
        // 至少 300 个采样点、横向跨度 150px 以上，才算「一块按钮」而不是零散高亮
        LogFile.w(TAG, "绿采样 n=" + n + " 跨度=" + (maxX - minX) + " 尺寸=" + w + "x" + h)
        // 浮窗偶尔还是会压住按钮一角，只剩 90px 宽的一条：放宽到 n>=150、跨度>=60 仍然算命中
        if (n < 150 || maxX - minX < 60) return null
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
        for (r in 0 until 10) for (f in 0 until 9) {
            val c = b[r][f] ?: continue
            val red = c.isUpperCase()
            when (c.uppercaseChar()) {
                'K' -> {
                    if (red) kR++ else kB++
                    if (!inPalace(r, f, red)) return "帅/将在九宫外"
                }
                'A' -> if (!onAdvisorPoint(r, f, red)) return "士/仕不在九宫角"
                'B' -> if (!onElephantPoint(r, f, red)) return "相/象不在田字"
                'P' -> if (!onPawnPoint(r, f, red)) return "兵/卒位置非法"
                else -> {}
            }
        }
        if (kR != 1 || kB != 1) return "帅/将数量不对"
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

    /**
     * 按计时器判定轮到谁：1=我方回合，-1=对手回合，0=看不出来。
     *
     * 我方计时器在走 → 一定是我方回合；我方计时器停着 → 一定不是。
     * 两条都看不出来（这一局还没见过计时器跳字 / 那一栏被挡住）就返回 0，交给老逻辑。
     * 连续 2 次读屏给出同样结论才算数：计时器一秒跳一次，读屏间隔 0.3~1.3 秒，
     * 单次采样可能正好落在两次跳字之间。
     */
    private fun clockTurn(mine: Int): Int {
        val myMoving = if (mine == Pc.RED) AutoReader.redClockMoving else AutoReader.blackClockMoving
        val mySeen = if (mine == Pc.RED) AutoReader.redClockSeen else AutoReader.blackClockSeen
        val oppMoving = if (mine == Pc.RED) AutoReader.blackClockMoving else AutoReader.redClockMoving
        val oppSeen = if (mine == Pc.RED) AutoReader.blackClockSeen else AutoReader.redClockSeen
        val v = when {
            mySeen && myMoving -> 1
            mySeen && !myMoving -> -1
            oppSeen && oppMoving -> -1
            oppSeen && !oppMoving -> 1
            else -> 0
        }
        if (v == 0) {
            clockRun = 0
            clockLast = 0
            return 0
        }
        if (v == clockLast) clockRun++ else {
            clockLast = v
            clockRun = 1
        }
        return if (clockRun >= 2) v else 0
    }

    private fun play(shot: AutoReader.Shot, mv: Int, src: String = "", pv: List<String> = emptyList()) {
        val from = mv shr 8
        val to = mv and 255
        val before = shot.fen
        // 计时器闸门：不是我方回合一律不许落子。这是防「连走两步」的最后一道独立防线 ——
        // 差分和光圈都可能因为动画/漏拍骗我们，计时器不会。
        // 连着拦 4 次就放行：万一这个模式压根不显示计时器，不能把自己锁死。
        if (clockVerdict < 0 && clockBlock < 4) {
            clockBlock++
            LogFile.w(TAG, "计时器判定不是我方回合（第 $clockBlock 次），放弃这手继续等")
            status("等对手走（计时器）")
            try { Ponder.abort() } catch (t: Throwable) {}
            later(pollMs) { step() }
            return
        }
        if (clockVerdict < 0) LogFile.w(TAG, "计时器连续 4 次都判不是我方回合，不再拦（信号可能不可靠）")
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
        lastMine = sideOf(shot.grid)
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
                later(settleMs) { verify(before, expected, afterMyMove, knownReply) }
            }
        }
    }

    /** 走完之后复查：盘面变成 expected 就算走成；没变说明没点中，重试 */
    /**
     * 我方落子确认后启动预判：让引擎趁对手思考的时间先搜「对手最可能应招之后」的局面。
     * 对手真走了那步（ponderFen 命中）→ 结果直接用，省一整次思考；没走 → 丢掉，只浪费电。
     * 预判时间给得比本步多 1.2 秒、深度多 4 层：对手思考时间通常比我们长，搜得更深不亏质量。
     */
    private fun startPonder(afterMyMove: String, knownReply: String) {
        if (afterMyMove.isEmpty()) return
        val ctx = ctxRef ?: return
        val ms = thinkMs + 1200L
        val d = depthFor(thinkMs) + 4
        // 低档位（≤4 秒）才用 MultiPV 2 猜两种应招：分摊后每次搜索变浅，
        // 高档位的目标深度（22/24）会掉到目标以下，那就不如不预判。
        val two = thinkMs <= 4000L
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
            LogFile.w(TAG, "预判启动 fen=$afterMyMove 历史应招=${hist.joinToString(" ")} 引擎应招=$knownReply 双候选=$two 用时上限${ms}ms 深度上限$d 并行实例=${if (two) 2 else 1}")
        } catch (t: Throwable) {
            LogFile.w(TAG, "预判启动失败：${t.message}")
        }
    }

    private fun verify(before: String, expected: String, afterMyMove: String = "", knownReply: String = "") {
        if (!running) return
        val t = tpl ?: return
        AutoReader.readOnce(t) { shot, _ ->
            main.post {
                if (!running) return@post
                lastBeat = System.currentTimeMillis()
                val rawFen = shot?.fen
                // 同色换子（把炮读成车之类）100% 是识别错：按 expected 还原再比，
                // 否则会白判成「对手已应招」或「没走成」，多花一轮。
                val fen = if (rawFen != null && expected.isNotEmpty() && cellDiff(expected, rawFen) in 1..6)
                    repairTypeSwap(expected, rawFen) ?: rawFen else rawFen
                when {
                    fen == null -> later(900L) { verify(before, expected, afterMyMove, knownReply) }
                    fen == expected -> {
                        applied++
                        transitRetry = 0
                        lastFen = expected
                        if (lastMine == Pc.RED || lastMine == Pc.BLACK) turnFor = 1 - lastMine
                        retry = 0
                        noEffectFlip = 0
                        waitSince = 0L
                        status("走成了，等对手")
                        startPonder(afterMyMove, knownReply)
                        later(pollMs) { step() }
                    }
                    fen == before -> {
                        retry++
                        lastFen = ""
                        // 兜底：结算页不一定会被判成「将死」（比如对手赢、认输、超时），
                        // 这时点击落在结算页上什么也不会发生，盘面永远不变。
                        // 实测 12:56 就这样空转了一分多钟，反复推同一手 i9g9。
                        if (retry >= 5) {
                            retry = 0
                            // 点了三次都没反应，先怀疑「其实还没轮到我方」，翻一次轮次再等；
                            // 翻过两次还是不动，才认定是结算页/对局结束。
                            if (noEffectFlip < 2 && lastMine >= 0) {
                                noEffectFlip++
                                turnFor = 1 - lastMine
                                LogFile.w(TAG, "点击无效，翻转轮次为${sideName(turnFor)}方（第 $noEffectFlip 次）")
                                status("这一手点了没反应，可能还没轮到我方，先等一轮")
                                later(pollMs) { step() }
                                return@post
                            }
                            status("同一手连续 3 次没生效，多半对局已结束")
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
                        // 我方那步还在动画里（起点已空、落点还没出现）：这既不是 expected 也不是 before。
                        // 以前直接当成「对手已应招」，于是 applied 不加、轮到谁也不对，
                        // 接着 step 里的「等红方先走」守卫拦 12 秒，超时后连走第二步。
                        if (transitRetry < 3 && lastMine >= 0 && inTransit(before, fen, lastMine)) {
                            transitRetry++
                            LogFile.w(TAG, "我方那步还在动画里（第 $transitRetry 次），重读确认：$fen")
                            later(250L) { verify(before, expected, afterMyMove, knownReply) }
                            return@post
                        }
                        transitRetry = 0
                        // 对手已经应招了：基准留在 expected，下一轮读到新盘面自然会接着走。
                        // applied 必须加：对手能应招就说明我方那步已经落稳了。
                        applied++
                        sawOppMove = true
                        lastFen = expected
                        retry = 0
                        status("对手已应招")
                        startPonder(afterMyMove, knownReply)
                        later(200L) { step() }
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
     * @return 走子方（Pc.RED / Pc.BLACK）；对手连走两步返回 10 + 走子方；解释不了返回 -1
     */
    private fun moverByLegalMove(prevFen: String, curFen: String, mine: Int): Int {
        val prev = prevFen.substringBefore(' ')
        val cur = curFen.substringBefore(' ')
        if (prev == cur) return -1
        val target = fenBoard(cur)
        if (target.size != 90) return -1
        val out1 = IntArray(192)
        val out2 = IntArray(192)
        for (side in intArrayOf(Pc.RED, Pc.BLACK)) {
            val base = try { Position(sideFen(prev, side)) } catch (t: Throwable) { continue }
            val n1 = try { base.generateLegal(out1) } catch (t: Throwable) { 0 }
            if (n1 <= 0) continue
            val moves1 = out1.copyOf(n1)
            for (m1 in moves1) {
                // 每次都从干净局面重建：中途抛异常不会把盘面弄脏
                val pos = try { Position(sideFen(prev, side)) } catch (t: Throwable) { continue }
                val c1 = try { pos.doMove(m1) } catch (t: Throwable) { continue }
                if (sameBoard(pos.b, target)) return side
                // 只有「对手连走两步」才允许两步恢复；我方参与的两步一律不认
                // 否则会把「该谁走」判反。
                if (side != 1 - mine) continue
                val n2 = try { pos.generateLegal(out2) } catch (t: Throwable) { 0 }
                for (j in 0 until n2) {
                    val m2 = out2[j]
                    val c2 = try { pos.doMove(m2) } catch (t: Throwable) { continue }
                    val hit = sameBoard(pos.b, target)
                    try { pos.undoMove(m2, c2) } catch (t: Throwable) { }
                    if (hit) return 10 + side
                }
            }
        }
        return -1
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
    fun sideOf(g: BoardVision.Grid?): Int = if (g != null && g.flipped) Pc.BLACK else Pc.RED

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
