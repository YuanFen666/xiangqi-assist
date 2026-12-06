const fs = require('fs');
const f = 'E:/system/Desktop/xq2/app/src/main/java/com/xq/assist/AutoDriver.kt';
let s = fs.readFileSync(f, 'utf8');
const orig = s;
let ok = 0, bad = 0;

function rep(name, a, b) {
  const i = s.indexOf(a);
  if (i < 0) { console.log('MISS ' + name); bad++; return; }
  if (s.indexOf(a, i + 1) >= 0) { console.log('DUP  ' + name); bad++; return; }
  s = s.slice(0, i) + b + s.slice(i + a.length);
  console.log('OK   ' + name);
  ok++;
}

// P1 新字段
rep('P1 sawOppMove + transitRetry',
`    /** 上一帧→这一帧的差分结论（0=判不出），只用于日志 */
    private var lastFenMover = -1`,
`    /** 上一帧→这一帧的差分结论（0=判不出），只用于日志 */
    private var lastFenMover = -1
    /** 这一局里有没有真见过对手落子。执黑时必须为 true 才允许我们动手（中途启动的兜底见 step 里那段） */
    private var sawOppMove = false
    /** verify 里连续几次判定「我方那步还在动画里」，最多 3 次 */
    private var transitRetry = 0`);

// P2 start() 重置
rep('P2 start() 重置',
`        lastFen = ""
        retry = 0
        applied = 0`,
`        lastFen = ""
        retry = 0
        applied = 0
        sawOppMove = false
        transitRetry = 0`);

// P3 去掉每帧清零 lastFenMover
rep('P3 去掉 lastFenMover 每帧清零',
`                lastFenMover = -1
                // lastFen 为空 = 我们刚启动/刚接手，对手可能已经走完好几步了。
                // 这时拿开局盘面当基准试一次：红方走的第一步一定能被解释。
                // （实测：应用在对局中途启动，lastFen 一直是空，永远进不了差分，
                //   于是执黑时卡在「等红方先走」直到天荒地老 —— 红方明明早就走完了。）
                val baseFen = if (lastFen.isNotEmpty()) lastFen else OPENING_FEN
                if (!pureOpening && shot.fen.substringBefore(' ') != baseFen) {`,
`                // lastFen 为空 = 我们刚启动/刚接手，对手可能已经走完好几步了。
                // 以前拿开局盘面当基准试一次，结果中途启动时连续 5 帧「无法解释」白等 5 秒
                // （17:11 实测），而且毫无意义 —— 红方那几步早走完了，开局盘面永远对不上。
                // 直接以这一帧为基准，轮次交给下面的「将军关系」和「等红方先走」兜底。
                if (lastFen.isEmpty() && !pureOpening) {
                    LogFile.w(TAG, "无基准，直接以当前盘面为基准：\${shot.fen}")
                    lastFen = shot.fen
                    turnFor = -1
                    unexplained = 0
                    waitSince = 0L
                }
                val baseFen = lastFen
                if (!pureOpening && shot.fen.substringBefore(' ') != baseFen) {`);

// P5 差分块里记 sawOppMove
rep('P5 差分块记 sawOppMove',
`                    unexplained = 0
                    turnFor = 1 - mv
                    lastFenMover = mv
                    waitSince = 0L`,
`                    unexplained = 0
                    turnFor = 1 - mv
                    lastFenMover = mv
                    if (mv != mine) sawOppMove = true
                    waitSince = 0L`);

// P6 守卫改用 sawOppMove
rep('P6 守卫改用 sawOppMove',
`                // 执黑新局：必须先真看到红方走了一步才允许我们动手，否则下一帧读歪就白送一子
                if (mine == Pc.BLACK && applied == 0 && lastFenMover != Pc.RED) {`,
`                // 执黑新局：必须先真看到红方走了一步才允许我们动手，否则下一帧读歪就白送一子。
                // 以前这里写 lastFenMover != Pc.RED，但它每帧都被清成 -1，等于永远成立；
                // 加上 verify 的「对手已应招」分支漏了 applied++，于是我们自己走完一步后
                // 又被这条守卫拦住干等 12 秒，超时后连走第二步（17:11 实测：车4进5 → 车4平7）。
                if (mine == Pc.BLACK && applied == 0 && !sawOppMove) {`);

// P7 接手后别再掉回等待循环
rep('P7 接手后置 sawOppMove',
`                    LogFile.w(TAG, "等红方先走超时 12 秒，按当前盘面接手：\${shot.fen}")
                    redWaitSince = 0L
                    lastFen = shot.fen
                    turnFor = mine`,
`                    LogFile.w(TAG, "等红方先走超时 12 秒，按当前盘面接手：\${shot.fen}")
                    redWaitSince = 0L
                    lastFen = shot.fen
                    turnFor = mine
                    sawOppMove = true   // 已经决定接手，别再掉回 12 秒等待的循环`);

// P8 verify 的 else 分支：动画中间帧 + 补 applied++
rep('P8 verify else 分支',
`                    else -> {
                        // 对手已经应招了：基准留在 expected，下一轮读到新盘面自然会接着走
                        lastFen = expected
                        retry = 0
                        status("对手已应招")
                        startPonder(afterMyMove, knownReply)
                        later(200L) { step() }
                    }`,
`                    else -> {
                        // 我方那步还在动画里（起点已空、落点还没出现）：这既不是 expected 也不是 before。
                        // 以前直接当成「对手已应招」，于是 applied 不加、轮到谁也不对，
                        // 接着 step 里的「等红方先走」守卫拦 12 秒，超时后连走第二步。
                        if (transitRetry < 3 && lastMine >= 0 && inTransit(before, fen, lastMine)) {
                            transitRetry++
                            LogFile.w(TAG, "我方那步还在动画里（第 \$transitRetry 次），重读确认：\$fen")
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
                    }`);

// P9 fen == expected 分支重置 transitRetry
rep('P9 expected 分支重置 transitRetry',
`                    fen == expected -> {
                        applied++
                        lastFen = expected`,
`                    fen == expected -> {
                        applied++
                        transitRetry = 0
                        lastFen = expected`);

// P10 新增 inTransit
rep('P10 inTransit',
`    private fun quickAcceptable(prevFen: String, curFen: String): Boolean {`,
`    /**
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

    private fun quickAcceptable(prevFen: String, curFen: String): Boolean {`);

if (s === orig) { console.log('NOTHING CHANGED'); process.exit(1); }
fs.writeFileSync(f, s);
console.log('\n替换成功 ' + ok + ' 处，失败 ' + bad + ' 处；文件 ' + s.length + ' 字符');
