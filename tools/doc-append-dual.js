// 往 docs/progress-float.md 追加「双引擎并行预判」一节
const fs = require('fs');
const p = 'E:/system/Desktop/xq2/docs/progress-float.md';
let s = fs.readFileSync(p, 'utf8');
if (s.includes('## 2026-12-06 下午（四续）')) {
  console.log('已存在，跳过');
  process.exit(0);
}
const add = `
## 2026-12-06 下午（四续）：预判改成双引擎实例并行

### 为什么命中率卡在 35% 附近

上一版实测（27 手）：预判启动 27、命中并采用 9、未命中 17、深度不够被拒 0，命中率 **34.6%**。未命中日志形如

\`\`\`
预判未命中：猜的是 i0h0 c0e2，对手走了别的，照常真搜
\`\`\`

两候选的天花板就在 35% 左右。再加候选会摊薄单次搜索深度，掉到深度闸门（\`wantDepth - 2\`）以下就白搜了。

真正的瓶颈不是候选数量，而是**串行**：单实例时第二个候选要等第一个搜完才开始，对手走得稍快就只赶得上一个。

### 改法

\`PikafishHost\` 从单实例改成实例池：

- \`const val INSTANCES = 2\`，\`engs = arrayOfNulls<UciEngine>(INSTANCES)\`，\`locks = Array(INSTANCES) { Any() }\`。
- 0 号实例保持 6 线程 / 128MB 哈希（真搜棋力不变）；1 号实例 2 线程 / 32MB 哈希（只服务预判）。
- 1 号启动失败只返回 null、**不置 \`disabled\`**，预判自动退回单实例。
- 新增 \`analyzeOn(ctx, idx, fen, ms, depth, gate)\`：\`gate\` 在 \`synchronized(locks[idx])\` **内部**再问一次，防止「预判已被打断、线程正卡在等锁上、又开一次搜索把主线程堵住」。
- \`abort(ctx, idx)\` / \`abortAll()\` 直接对已有实例发 \`stop\`，不走 \`engine()\`，以免把没起的实例拉起来。
- \`analyze\` / \`analyzeMulti\` 固定用 0 号 + \`locks[0]\`；\`shutdown()\` 遍历 \`engs\` 全部 \`quit()\`。

\`Ponder.start()\` 里候选改成 \`fens.mapIndexed { i, f -> Thread { … } }\`，然后 \`workers.forEach { it.start() }; workers.forEach { it.join() }\`。并行后每个候选都能用满剩下的时间（\`each = ms * 80 / 100\`），而串行时第二个只有 40%。

\`AutoDriver.start()\` 里加了后台线程预热 1 号实例（name \`engine1-warm\`），免得第一手预判被引擎启动时间吃掉。

预判预算、深度、闸门都**没动**（\`thinkMs + 1200\` / \`depthFor(thinkMs) + 4\` / \`wantDepth - 2\`），方便和上一版做 A/B 归因。

### 实测

装机后点「自动」，1 号实例 0.7 秒内就绪：

\`\`\`
1796544099198 Pikafish#1 启动参数：线程=2 哈希=32MB 核心=8
1796544099884 Pikafish#1 引擎已就绪：…/lib/arm64/libpikafish.so
\`\`\`

**对局实测还没做**：点「自动」时 JJ 不在棋盘界面，日志连续 6 次 \`读屏失败：没找到棋盘\` 后自动停下了。

### 手机环境

8 核 / 11.7 GB RAM（可用 3.2 GB）；应用 PSS 60 MB / RSS 200 MB ⇒ 第二个实例（约 100 MB）没有内存压力。

象棋应用包名 \`cn.jj.chess.nearme.gamecenter\`。\`am start -n …/.MainActivity\` 报 \`Error type 3\`（没有这个 Activity），要用 \`adb shell monkey -p cn.jj.chess.nearme.gamecenter -c android.intent.category.LAUNCHER 1\` 拉起。
`;
fs.writeFileSync(p, s.replace(/\s*$/, '') + '\n' + add);
console.log('已追加，现在 ' + fs.readFileSync(p, 'utf8').split('\n').length + ' 行');
