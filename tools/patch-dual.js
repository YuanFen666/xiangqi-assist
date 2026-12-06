// 补丁：双引擎实例并行预判。
// 0 号实例保持原配置（真搜/求招/算分，棋力不变），1 号实例只给预判用。
// 预判的两个候选各占一个实例并行搜，不再串行排队。
const fs = require('fs');

function patch(file, pairs) {
  let src = fs.readFileSync(file, 'utf8');
  const crlf = src.indexOf('\r\n') >= 0;
  if (crlf) src = src.replace(/\r\n/g, '\n');
  let ok = 0;
  for (const [oldS, newS] of pairs) {
    const n = src.split(oldS).length - 1;
    if (n !== 1) {
      console.log(`  [失败] ${file} 里出现 ${n} 次（应为 1 次）：\n${oldS.split('\n')[0]}`);
      continue;
    }
    src = src.replace(oldS, newS);
    ok++;
  }
  if (crlf) src = src.replace(/\n/g, '\r\n');
  fs.writeFileSync(file, src, 'utf8');
  console.log(`  ${file}: ${ok}/${pairs.length} 处替换成功`);
  return ok;
}

const root = 'E:/system/Desktop/xq2/app/src/main/java/com/xq/assist/';
let total = 0;

// ---------- PikafishHost.kt ----------
total += patch(root + 'PikafishHost.kt', [
  [
`    @Volatile
    private var eng: UciEngine? = null

    @Volatile
    private var disabled = false

    /** 拿到一个可用引擎；首次调用会解包（约 50MB，几百毫秒） */
    fun engine(ctx: Context): UciEngine? {
        eng?.let { if (it.isRunning) return it }
        if (disabled) return null
        synchronized(this) {
            eng?.let { if (it.isRunning) return it }
            if (disabled) return null`,
`    /** 引擎实例个数：0 号给「真搜 / 求招 / 算分」，1 号只给预判用。
     *  两个实例并行搜两个候选局面，对手走哪个都能立刻拿到结果。
     *  （单实例只能串行：第二个候选要等第一个搜完才开始，对手走得稍快就白等。） */
    const val INSTANCES = 2

    private val engs = arrayOfNulls<UciEngine>(INSTANCES)

    private val locks = Array(INSTANCES) { Any() }

    @Volatile
    private var disabled = false

    /** 拿到第 idx 号可用引擎；首次调用会解包（约 50MB，几百毫秒） */
    fun engine(ctx: Context, idx: Int = 0): UciEngine? {
        val i = idx.coerceIn(0, INSTANCES - 1)
        engs[i]?.let { if (it.isRunning) return it }
        if (disabled) return null
        synchronized(this) {
            engs[i]?.let { if (it.isRunning) return it }
            if (disabled) return null`
  ],
  [
`                val e = UciEngine(bin, dir, NNUE)
                e.logger = { m -> LogFile.w("Pikafish", m) }`,
`                val e = UciEngine(bin, dir, NNUE)
                val tagName = if (i == 0) "Pikafish" else "Pikafish#$i"
                e.logger = { m -> LogFile.w(tagName, m) }`
  ],
  [
`                val cores = Runtime.getRuntime().availableProcessors()
                val threads = when { cores >= 8 -> 6; cores >= 6 -> 4; cores >= 4 -> 2; else -> 1 }
                val hashMb = if (cores >= 8) 128 else if (cores >= 4) 64 else 32
                LogFile.w("Pikafish", "启动参数：线程=\$threads 哈希=\${hashMb}MB 核心=\$cores")`,
`                val cores = Runtime.getRuntime().availableProcessors()
                // 0 号保持原来的甜点配置（8 核 6 线程 / 128MB），真搜棋力一点不变；
                // 1 号只跑预判，给 2 线程 / 32MB，两个加起来 8 线程，塞满但不抢游戏渲染。
                val threads = if (i == 0) {
                    when { cores >= 8 -> 6; cores >= 6 -> 4; cores >= 4 -> 2; else -> 1 }
                } else {
                    when { cores >= 8 -> 2; cores >= 4 -> 1; else -> 1 }
                }
                val hashMb = if (i == 0) { if (cores >= 8) 128 else if (cores >= 4) 64 else 32 } else 32
                LogFile.w(tagName, "启动参数：线程=\$threads 哈希=\${hashMb}MB 核心=\$cores")`
  ],
  [
`                if (!e.start(threads = threads, hashMb = hashMb, readyTimeoutMs = 20_000)) {
                    LogFile.w("Pikafish", "引擎启动失败（uci 握手没回），改用自研引擎")
                    e.quit()
                    disabled = true
                    null
                } else {
                    LogFile.w("Pikafish", "引擎已就绪：\$bin")
                    eng = e
                    e
                }`,
`                if (!e.start(threads = threads, hashMb = hashMb, readyTimeoutMs = 20_000)) {
                    LogFile.w(tagName, "引擎启动失败（uci 握手没回），改用自研引擎")
                    e.quit()
                    // 1 号（预判专用）起不来不算致命：预判退回单实例串行即可
                    if (i == 0) disabled = true
                    null
                } else {
                    LogFile.w(tagName, "引擎已就绪：\$bin")
                    engs[i] = e
                    e
                }`
  ],
  [
`    /** 引擎一次只跑一个搜索：预判线程和主线程都走这里，串行化避免两条命令交错写进 stdin */
    private val ENGINE_LOCK = Any()

    /** 打断正在跑的搜索（预判没命中时用）。电脑桥那头打断不了，靠桥自己超时收尾。 */
    fun abort(ctx: Context) {
        try { engine(ctx)?.abort() } catch (_: Throwable) { }
    }`,
`    // 同一实例一次只跑一个搜索：串行化避免两条命令交错写进 stdin。每个实例一把锁（locks[i]）。

    /** 打断第 idx 号实例正在跑的搜索（预判没命中时用）。电脑桥那头打断不了，靠桥自己超时收尾。 */
    fun abort(ctx: Context, idx: Int = 0) {
        val i = idx.coerceIn(0, INSTANCES - 1)
        // 注意不能走 engine()：那会在没起的时候把它拉起来，纯属浪费
        try { engs[i]?.abort() } catch (_: Throwable) { }
    }

    /** 把所有实例都打断 */
    fun abortAll() {
        for (i in 0 until INSTANCES) {
            try { engs[i]?.abort() } catch (_: Throwable) { }
        }
    }`
  ],
  [
`            val e = engine(ctx) ?: return null
            // depth 是「到这儿就可以停」的目标，movetime 是硬上限，谁先到谁停
            val info = synchronized(ENGINE_LOCK) { e.analyze(fen, depth = depth, movetimeMs = ms) }
            // 引擎中途死了（实测：喂进非法盘面后进程静默退出），下次调用必须重建，
            // 否则 eng 指向一个已死对象，会一直退回自研引擎。
            if (!e.isRunning) {
                LogFile.w("Pikafish", "引擎已退出，下次重新拉起")
                synchronized(this) { if (eng === e) eng = null }
            }
            info`,
`            val e = engine(ctx, 0) ?: return null
            // depth 是「到这儿就可以停」的目标，movetime 是硬上限，谁先到谁停
            val info = synchronized(locks[0]) { e.analyze(fen, depth = depth, movetimeMs = ms) }
            // 引擎中途死了（实测：喂进非法盘面后进程静默退出），下次调用必须重建，
            // 否则 engs 指向一个已死对象，会一直退回自研引擎。
            if (!e.isRunning) {
                LogFile.w("Pikafish", "引擎已退出，下次重新拉起")
                synchronized(this) { if (engs[0] === e) engs[0] = null }
            }
            info`
  ],
  [
`            val e = engine(ctx) ?: return emptyList()
            val r = synchronized(ENGINE_LOCK) { e.search(fen, depth, ms, multiPv) }
            if (!e.isRunning) {
                LogFile.w("Pikafish", "引擎已退出，下次重新拉起")
                synchronized(this) { if (eng === e) eng = null }
            }
            r
        } catch (t: Throwable) {
            emptyList()
        }
    }`,
`            val e = engine(ctx, 0) ?: return emptyList()
            val r = synchronized(locks[0]) { e.search(fen, depth, ms, multiPv) }
            if (!e.isRunning) {
                LogFile.w("Pikafish", "引擎已退出，下次重新拉起")
                synchronized(this) { if (engs[0] === e) engs[0] = null }
            }
            r
        } catch (t: Throwable) {
            emptyList()
        }
    }

    /**
     * 指定用第 idx 号实例搜一个局面（预判的两个候选各占一个实例并行搜）。
     * gate 在拿到锁之后、真正开搜之前再问一次：预判被打断时可能正好卡在等锁上，
     * 这时绝不能再开一次搜索把主线程堵住。
     */
    fun analyzeOn(
        ctx: Context,
        idx: Int,
        fen: String,
        ms: Long,
        depth: Int,
        gate: (() -> Boolean)? = null
    ): UciEngine.Info? {
        val i = idx.coerceIn(0, INSTANCES - 1)
        return try {
            val e = engine(ctx, i) ?: return null
            val info = synchronized(locks[i]) {
                if (gate != null && !gate()) return@synchronized null
                e.analyze(fen, depth = depth, movetimeMs = ms)
            }
            if (!e.isRunning) {
                LogFile.w("Pikafish", "引擎 #\$i 已退出，下次重新拉起")
                synchronized(this) { if (engs[i] === e) engs[i] = null }
            }
            info
        } catch (t: Throwable) {
            null
        }
    }`
  ],
  [
`    fun shutdown() {
        synchronized(this) {
            eng?.quit()
            eng = null
        }
    }`,
`    fun shutdown() {
        synchronized(this) {
            for (i in 0 until INSTANCES) {
                try { engs[i]?.quit() } catch (_: Throwable) { }
                engs[i] = null
            }
        }
    }`
  ]
]);

// ---------- AutoDriver.kt ----------
total += patch(root + 'AutoDriver.kt', [
  [
`        LogFile.w(TAG, "预判启动 fen=$afterMyMove 已知应招=$knownReply 双候选=$two 用时上限\${ms}ms 深度上限$d")`,
`        LogFile.w(TAG, "预判启动 fen=$afterMyMove 已知应招=$knownReply 双候选=$two 用时上限\${ms}ms 深度上限$d 并行实例=\${if (two) 2 else 1}")`
  ]
]);

console.log(`\n合计 ${total} 处替换成功`);
