// 双计时器判定轮到谁 + 落子前的计时器闸门
// 用法：node tools/patch-clocks.js
const fs = require('fs');

const AR = 'app/src/main/java/com/xq/assist/AutoReader.kt';
const AD = 'app/src/main/java/com/xq/assist/AutoDriver.kt';
const FP = 'app/src/main/java/com/xq/assist/FloatPanel.kt';

let ok = 0, bad = 0;

function patch(file, label, oldS, newS) {
  const src = fs.readFileSync(file, 'utf8');
  const n = src.split(oldS).length - 1;
  if (n !== 1) {
    console.log('MISS ' + label + ' (出现 ' + n + ' 次)');
    bad++;
    return;
  }
  fs.writeFileSync(file, src.replace(oldS, () => newS));
  console.log('OK   ' + label);
  ok++;
}

// ---------- AutoReader.kt ----------
patch(AR, 'R1 resetCache 重置两条计时器', `    fun resetCache() {
        cache = null
        headerFp = null
        headerChangedAt = System.currentTimeMillis()
        headerMoving = true
    }`, `    fun resetCache() {
        cache = null
        val now = System.currentTimeMillis()
        headerFp = null
        footerFp = null
        footerMask = null
        headerChangedAt = now
        footerChangedAt = now
        redClockMoving = true
        blackClockMoving = true
        redClockSeen = false
        blackClockSeen = false
    }`);

const oldHeader = `    /** 棋盘上沿以上那一栏（红方头像/名字/计时器）的上一帧指纹 */
    private var headerFp: ByteArray? = null

    /** 那一栏最近一次发生变化的时间；0 = 还没建立基线 */
    @Volatile
    private var headerChangedAt = 0L

    /**
     * 红方那一栏最近 1.6 秒内有没有变过：变了说明红方计时器在走 = 轮到红方。
     *
     * 这是「上一手光圈」之外的第二条独立信号。17:41 用户指出：光圈不一定有
     * （JJ 可能只亮几秒、也可能压根不亮），没光圈时以前只能干等 12 秒。
     * 计时器不用 OCR —— 比两次截图那一栏的像素就够了，数字一跳就会有一片像素变。
     */
    @Volatile
    var headerMoving: Boolean = true
        private set

    /** 棋盘上沿以上区域按 4 取 1 的亮度指纹（0~255 存成 Byte） */
    private fun headerFinger(px: IntArray, w: Int, h: Int, g: BoardVision.Grid): ByteArray? {
        val top = g.ys[0] - 40
        if (top < 60) return null
        val cols = w / 4
        val rows = top / 4
        if (cols <= 8 || rows <= 8) return null
        val out = ByteArray(cols * rows)
        var k = 0
        for (y in 0 until rows) {
            var p = (y * 4) * w
            for (x in 0 until cols) {
                val c = px[p]
                out[k++] = (((c shr 16 and 255) * 299 + (c shr 8 and 255) * 587 + (c and 255) * 114) / 1000).toByte()
                p += 4
            }
        }
        return out
    }

    private fun updateHeader(px: IntArray, w: Int, h: Int, g: BoardVision.Grid) {
        val hf = headerFinger(px, w, h, g) ?: return
        val old = headerFp
        if (old != null && old.size == hf.size && diffCount(old, hf) > 20) {
            headerChangedAt = System.currentTimeMillis()
        }
        headerFp = hf
        headerMoving = System.currentTimeMillis() - headerChangedAt < 1600L
    }`;

const newHeader = `    /** 棋盘上沿以上那一栏（红方头像/名字/计时器）的上一帧指纹 */
    private var headerFp: ByteArray? = null

    /** 棋盘下沿以下那一栏（黑方头像/名字/计时器）的上一帧指纹 */
    private var footerFp: ByteArray? = null

    /** 上一次算下沿指纹时挖掉浮窗用的范围；浮窗挪了位置就得重建基线 */
    private var footerMask: android.graphics.Rect? = null

    /** 那一栏最近一次发生变化的时间 */
    @Volatile
    private var headerChangedAt = System.currentTimeMillis()

    @Volatile
    private var footerChangedAt = System.currentTimeMillis()

    /** 判定「计时器在走」的时间窗：最近这么多毫秒内那一栏变过就算在走 */
    private const val CLOCK_WINDOW = 1600L

    /** 那一栏里亮度差超过 24 的采样点数超过这个数才算「变了」（挡掉压缩噪声） */
    private const val CLOCK_TOL = 20

    /**
     * 红方 / 黑方那一栏最近 1.6 秒内有没有变过：变了说明那一方的计时器在走 = 轮到那一方。
     *
     * 这是「上一手光圈」之外的第二条独立信号。17:41 用户指出：光圈不一定有
     * （JJ 可能只亮几秒、也可能压根不亮），没光圈时以前只能干等 12 秒。
     * 计时器不用 OCR —— 比两次截图那一栏的像素就够了，数字一跳就会有一片像素变。
     */
    @Volatile
    var redClockMoving: Boolean = true
        private set

    @Volatile
    var blackClockMoving: Boolean = true
        private set

    /**
     * 这一局里有没有真的见过那一方的计时器跳字。
     * 没见过就不能拿「没动」当证据 —— 自由对局可能压根不显示计时器，
     * 那时「一直没动」会被误读成「对手早就走完了」。
     */
    @Volatile
    var redClockSeen: Boolean = false
        private set

    @Volatile
    var blackClockSeen: Boolean = false
        private set

    /**
     * 棋盘上沿以上 / 下沿以下区域按 4 取 1 的亮度指纹（0~255 存成 Byte）。
     * mask 里的采样点一律写 0：浮窗自己会刷字，不挖掉的话它一动就等于「计时器在走」。
     */
    private fun stripFinger(px: IntArray, w: Int, h: Int, y0: Int, y1: Int, mask: android.graphics.Rect?): ByteArray? {
        val top = y0.coerceAtLeast(0)
        val bot = y1.coerceAtMost(h)
        val cols = w / 4
        val rows = (bot - top) / 4
        if (cols <= 8 || rows <= 8) return null
        val out = ByteArray(cols * rows)
        var k = 0
        for (y in 0 until rows) {
            val sy = top + y * 4
            var p = sy * w
            for (x in 0 until cols) {
                val sx = x * 4
                val c = if (mask != null && mask.contains(sx, sy)) 0 else px[p]
                out[k++] = (((c shr 16 and 255) * 299 + (c shr 8 and 255) * 587 + (c and 255) * 114) / 1000).toByte()
                p += 4
            }
        }
        return out
    }

    private fun updateClocks(px: IntArray, w: Int, h: Int, g: BoardVision.Grid) {
        val now = System.currentTimeMillis()
        val hf = stripFinger(px, w, h, 0, g.ys[0] - 40, null)
        if (hf != null) {
            val old = headerFp
            if (old != null && old.size == hf.size && diffCount(old, hf) > CLOCK_TOL) {
                headerChangedAt = now
                redClockSeen = true
            }
            headerFp = hf
        }
        val mask = FloatHost.panelRect()
        if (mask != footerMask) {
            // 浮窗挪过位置：挖掉的采样点换了一批，旧基线不能比，重建一次
            footerMask = mask
            footerFp = null
            footerChangedAt = now
        }
        val ff = stripFinger(px, w, h, g.ys[9] + 40, h, mask)
        if (ff != null) {
            val old = footerFp
            if (old != null && old.size == ff.size && diffCount(old, ff) > CLOCK_TOL) {
                footerChangedAt = now
                blackClockSeen = true
            }
            footerFp = ff
        }
        val rm = now - headerChangedAt < CLOCK_WINDOW
        val bm = now - footerChangedAt < CLOCK_WINDOW
        if (rm != redClockMoving || bm != blackClockMoving) {
            LogFile.w(
                "AutoTap",
                "计时器：红方" + (if (rm) "在走" else "停了") + " 黑方" + (if (bm) "在走" else "停了") +
                    "（见过跳字 红=" + redClockSeen + " 黑=" + blackClockSeen + "）"
            )
        }
        redClockMoving = rm
        blackClockMoving = bm
    }`;

patch(AR, 'R2 header 单条 -> 红黑两条计时器', oldHeader, newHeader);

patch(AR, 'R3 调用点 updateHeader -> updateClocks',
  `                    if (c != null) updateHeader(px, w, hh, c.shot.grid)`,
  `                    if (c != null) updateClocks(px, w, hh, c.shot.grid)`);

// ---------- FloatPanel.kt ----------
patch(FP, 'F1 FloatHost.panelRect()',
  `    /** 用户手动拖动过浮窗 —— 让它重新参与「避让棋盘」的一次性挪动 */`,
  `    /** 浮窗当前在屏幕上的位置；读屏时用来把它从「黑方那一栏」的指纹里挖掉 */
    fun panelRect(): android.graphics.Rect? = p?.rect()

    /** 用户手动拖动过浮窗 —— 让它重新参与「避让棋盘」的一次性挪动 */`);

// ---------- AutoDriver.kt ----------
patch(AD, 'D1 字段 headerStill -> 计时器四件套',
  `    /** 红方那一栏连续几次没动（配合 AutoReader.headerMoving 判定轮到谁） */
    private var headerStill = 0`,
  `    /** 计时器连续几次给出同一个结论（+1 我方 / -1 对手），连续 2 次才算数 */
    private var clockRun = 0
    private var clockLast = 0

    /** 最近一次读屏给出的计时器结论：1=我方回合 -1=对手回合 0=看不出来 */
    private var clockVerdict = 0

    /** 计时器连续几次拦住我们落子；超过 4 次就不再拦（信号可能不可靠，不能把自己锁死） */
    private var clockBlock = 0`);

patch(AD, 'D2 start() 重置',
  `        headerStill = 0`,
  `        clockRun = 0
        clockLast = 0
        clockVerdict = 0
        clockBlock = 0`);

patch(AD, 'D3 等红方先走：headerMoving -> 计时器结论',
  `                if (mine == Pc.BLACK && applied == 0 && !sawOppMove && shot.glowSide < 0) {
                    if (!AutoReader.headerMoving) {
                        headerStill++
                        if (headerStill >= 3) {
                            LogFile.w(TAG, "没看到上一手光圈，红方计时器连续 $headerStill 次没动，判定轮到\${sideName(mine)}方")
                            sawOppMove = true
                            turnFor = mine
                        }
                    } else {
                        headerStill = 0
                    }
                }`,
  `                // 计时器判定：每帧都更新，连续 2 次同结论才算数
                clockVerdict = clockTurn(mine)
                if (clockVerdict >= 0) clockBlock = 0
                // 差分说轮到对手、但计时器说我方计时器在走 —— 计时器更直接，改按计时器。
                // 17:11 实测过执黑连走两步（车4进5 → 车4平7），根因就是差分把
                // 「我方那步还在动画里」当成了「对手已应招」，计时器不会被动画骗。
                if (clockVerdict > 0 && turnFor != -1 && turnFor != mine) {
                    LogFile.w(TAG, "差分说轮到\${sideName(turnFor)}方，但计时器显示我方计时器在走，改按计时器")
                    turnFor = mine
                    lastFen = shot.fen
                    waitSince = 0L
                }
                // 执黑新局：必须先真看到红方走了一步才允许我们动手。
                // 没看到上一手光圈时用计时器补：红方计时器停了 / 黑方计时器在走 = 轮到我们。
                if (mine == Pc.BLACK && applied == 0 && !sawOppMove && shot.glowSide < 0 && clockVerdict > 0) {
                    LogFile.w(TAG, "没看到上一手光圈，按计时器判定轮到\${sideName(mine)}方")
                    sawOppMove = true
                    turnFor = mine
                }`);

patch(AD, 'D4 play() 落子前的计时器闸门',
  `        val from = mv shr 8
        val to = mv and 255
        val before = shot.fen`,
  `        val from = mv shr 8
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
        if (clockVerdict < 0) LogFile.w(TAG, "计时器连续 4 次都判不是我方回合，不再拦（信号可能不可靠）")`);

patch(AD, 'D5 clockTurn()',
  `    private fun play(shot: AutoReader.Shot, mv: Int, src: String = "", pv: List<String> = emptyList()) {`,
  `    /**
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

    private fun play(shot: AutoReader.Shot, mv: Int, src: String = "", pv: List<String> = emptyList()) {`);

console.log('\n成功 ' + ok + ' / 失败 ' + bad);
if (bad > 0) process.exit(1);
