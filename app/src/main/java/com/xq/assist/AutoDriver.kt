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

    /** 结算界面「再来一局」按钮中心（1240x2772 实测：预览 (413,1560) × 1.505） */
    private const val BTN_REMATCH_X = 621f
    private const val BTN_REMATCH_Y = 2435f

    @Volatile
    var running: Boolean = false
        private set

    private val main = Handler(Looper.getMainLooper())

    /** 代号：每次 start/stop 自增，所有延时回调都带着发起时的代号，代号不符就直接返回 */
    @Volatile
    private var gen = 0

    private var lastFen = ""
    private var retry = 0
    private var deadCount = 0
    private var badCount = 0
    private var rematchTry = 0
    private var shotFail = 0
    private var tpl: List<BoardVision.Template>? = null
    private var ctxRef: Context? = null

    @Volatile
    private var thinkingAt = 0L
    @Volatile
    private var lastBeat = 0L
    @Volatile
    private var beatNote = "空闲"

    /** 引擎思考时间（毫秒）。真实对局 0.6–1.2 秒足够强，太快反而不像人 */
    var thinkMs: Long = 800L
    /** 盘面没变时的轮询间隔 */
    var pollMs: Long = 1100L
    /** 走完一步后等多久再抓屏（JJ 落子动画 + 高亮） */
    var settleMs: Long = 1700L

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
        lastFen = ""
        retry = 0
        deadCount = 0
        shotFail = 0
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
        running = false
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
            later(400L) { step() }
        } else if (idle > 30000L) {
            // 12 秒没有任何进展：不是对手在长考（单机 AI 一两秒就应招），而是循环断了
            LogFile.w(TAG, "30 秒没进展，重新拉起循环")
            lastBeat = now
            lastFen = ""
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
        AutoReader.readOnce(t) { shot, detail ->
            main.post {
                if (!running) return@post
                lastBeat = System.currentTimeMillis()
                if (shot == null) {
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
                if (shot.fen == lastFen) {
                    // 盘面没变：不是我的回合，或者上一手没走成
                    later(pollMs) { step() }
                    return@post
                }
                val pos = Position(shot.fen)
                if (!hasBothKings(pos)) {
                    badCount++
                    if (badCount >= 4) {
                        // 连续读不到完整棋盘：JJ 结算界面把棋盘压小/盖住了，本局结束
                        badCount = 0
                        rematch()
                        return@post
                    }
                    status("盘面不可信（缺帅或将），先不动")
                    later(1500L) { step() }
                    return@post
                }
                badCount = 0
                val mine = mySide(pos)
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
                        rematch()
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
                        status("盘面连续不可信，先停一停")
                        stop()
                        return@post
                    }
                    status("对方一步都走不了，疑似识别错，重读")
                    later(700L) { step() }
                    return@post
                }
                status("思考中…")
                thinkingAt = System.currentTimeMillis()
                val g = gen
                val ctx = ctxRef
                // 识别出来的 FEN 只有盘面，没有「轮到谁走」等字段。Pikafish 的 FEN 解析器
                // 对残缺 FEN 会直接 abort（实测：uciok/readyok 都正常，一收到 position 就退出），
                // 所以喂给外部引擎时必须补齐完整字段。
                val fen = shot.fen.trim() + " " + (if (mine == Pc.RED) "w" else "b") + " - - 0 1"
                Thread {
                    var mv = 0
                    var src = ""
                    // 先用 Pikafish（NNUE，专业级）；拿不到再退回自研引擎。
                    // 之前一直只用自研引擎，残局里搜索 1 层就收手，棋力差距非常明显。
                    if (ctx != null) {
                        val info = try { PikafishHost.analyze(ctx, fen, thinkMs) } catch (t: Throwable) { null }
                        if (info != null && info.bestMove.length >= 4) {
                            mv = try { Notation.parseUcci(pos, info.bestMove) } catch (t: Throwable) { 0 }
                            if (mv != 0) src = "Pikafish d${info.depth}"
                        }
                    }
                    if (mv == 0) {
                        val r = try {
                            Engine(pos.clone(), ttBits = 16).think(64, thinkMs)
                        } catch (t: Throwable) {
                            null
                        }
                        if (r != null && r.move != 0) {
                            mv = r.move
                            src = "自研 d${r.depth}"
                        }
                    }
                    val move = mv
                    val from = src
                    main.post {
                        if (!running || g != gen) return@post
                        thinkingAt = 0L
                        if (move == 0) {
                            status("引擎没算出着法")
                            later(pollMs) { step() }
                        } else {
                            play(shot, move, from)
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
    private fun rematch() {
        if (rematchTry >= 3) {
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
        if (n < 300 || maxX - minX < 150) return null
        return (sx.toFloat() / n) to (sy.toFloat() / n)
    }

    private fun play(shot: AutoReader.Shot, mv: Int, src: String = "") {
        val from = mv shr 8
        val to = mv and 255
        val before = shot.fen
        // 自己先把这步走一遍，得到「走完应该长什么样」的盘面。
        // 不能等复查时读到的盘面当基准 —— 对手回得太快（单机 AI 常常 1 秒内就应招），
        // 会把对手走完的盘面当成基准，之后永远等不到变化，直接卡死（踩过一次）。
        val expected = try {
            val p = Position(before)
            p.side = mySide(p)
            p.doMove(mv)
            p.toFen().substringBefore(' ')
        } catch (t: Throwable) {
            ""
        }
        status("出招 ${Notation.ucci(mv)}${if (src.isEmpty()) "" else "（$src）"}")
        AutoPlayer.playMove(shot.grid, from, to) { ok ->
            main.post {
                if (!running) return@post
                if (!ok) {
                    status("点击没发出去")
                    later(pollMs) { step() }
                    return@post
                }
                later(settleMs) { verify(before, expected) }
            }
        }
    }

    /** 走完之后复查：盘面变成 expected 就算走成；没变说明没点中，重试 */
    private fun verify(before: String, expected: String) {
        if (!running) return
        val t = tpl ?: return
        AutoReader.readOnce(t) { shot, _ ->
            main.post {
                if (!running) return@post
                lastBeat = System.currentTimeMillis()
                val fen = shot?.fen
                when {
                    fen == null -> later(900L) { verify(before, expected) }
                    fen == expected -> {
                        lastFen = expected
                        retry = 0
                        status("走成了，等对手")
                        later(pollMs) { step() }
                    }
                    fen == before -> {
                        retry++
                        lastFen = ""
                        status(if (retry <= 3) "这一手没走成，重试第 $retry 次" else "连续没走成，放慢节奏")
                        later(if (retry <= 3) 300L else 2500L) { step() }
                    }
                    else -> {
                        // 对手已经应招了：基准留在 expected，下一轮读到新盘面自然会接着走
                        lastFen = expected
                        retry = 0
                        status("对手已应招")
                        later(200L) { step() }
                    }
                }
            }
        }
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
     * 底部就是我方：JJ 永远把玩家放在棋盘下方。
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
