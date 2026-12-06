const fs = require('fs');
const f = 'E:/system/Desktop/xq2/docs/progress-float.md';
let s = fs.readFileSync(f, 'utf8');

const add = `
## 2026-12-06 傍晚（续）：修「应用连走两步」

### 现象

执黑时应用自己连走两步，对手一步没走：\`车4进5\` 之后紧跟 \`车4平7\`。

### 日志时间线（xq_run5.log，本局起点 1796548236925）

\`\`\`
1796548236932 自动已开
1796548242157 连续 5 帧无法解释，放弃旧基准重新对齐     ← 白等 5.2 秒
1796548243318 等红方先走
1796548246398 盘面变化（一步合法着法验证通过） mover=红 轮到=黑
1796548249104 出招 d7d2 = 车4进5（Pikafish d15）
1796548251863 对手已应招                                ← 误判！其实是我方那步的动画中间帧
... 连续 12 秒「等红方先走」 ...
1796548265488 等红方先走超时 12 秒，按当前盘面接手
1796548267413 出招 d2g2 = 车4平7（Pikafish d16）        ← 第二步
\`\`\`

### 两个独立缺陷

**① \`verify()\` 把「我方那步还在动画里」当成「对手已应招」，而且漏了 \`applied++\`。**

我方落子后 \`settleMs=600\` 才读屏，那一下很可能读到车还在半路的中间帧：
起点已空、落点还没出现。这时 \`fen != expected && fen != before\`，直接落进 \`else\` 分支
（\`AutoDriver.kt\` 的 \`verify\`），而 \`applied++\` 只写在 \`fen == expected\` 分支里。

**② \`lastFenMover = -1\` 每帧无条件执行，把「等红方先走」的守卫变成永远成立。**

守卫原本是 \`mine == Pc.BLACK && applied == 0 && lastFenMover != Pc.RED\`，靠
「见过红方落子」才放行。但 \`step()\` 每帧都把 \`lastFenMover\` 清成 \`-1\`，
所以 \`lastFenMover != Pc.RED\` 恒真；再叠加 ① 的 \`applied\` 一直是 0，
我们自己走完一步后立刻被这条守卫拦住干等 12 秒，超时后「接手」再走第二步。

### 改法（tools/patch-doublemove.js，9 处全成功）

| 位置 | 改动 |
| --- | --- |
| 字段区 | 新增 \`sawOppMove: Boolean\`（这一局有没有真见过对手落子）、\`transitRetry: Int\` |
| \`start()\` | 两个新字段重置 |
| \`step()\` 差分前 | 删掉 \`lastFenMover = -1\`；\`lastFen\` 为空且非开局盘面时**直接以当前帧为基准**，不再拿 \`OPENING_FEN\` 比 5 帧 |
| 差分块 | \`lastFenMover = mv\` 之后 \`if (mv != mine) sawOppMove = true\` |
| 守卫 | \`lastFenMover != Pc.RED\` → \`!sawOppMove\` |
| 12 秒接手 | 接手时 \`sawOppMove = true\`，避免掉回 12 秒等待的循环 |
| \`verify\` 的 \`else\` 分支 | 先判 \`inTransit()\`（动画中间帧）→ 最多 3 次 \`later(250L)\` 重读；真判定对手已应招时补 \`applied++\` 与 \`sawOppMove = true\` |
| \`verify\` 的 \`fen == expected\` 分支 | \`transitRetry = 0\` |
| 新增 \`inTransit(before, cur, mine)\` | 恰好 1 格「\`before\` 有我方子、\`cur\` 变空」，其余 89 格全同 |

\`inTransit\` 必须单写：\`moverByLegalMove\` 要求「恰好一格变空 + 一格变子」，
判不出「起点变空、落点还空」这种中间帧。

### 连带好处

中途启动（\`lastFen\` 为空）不再白等 5 帧 ≈ 5.2 秒，直接以首帧为基准。

### 编译装机

\`BUILD SUCCESSFUL in 55s\`；装机 Success，\`versionName=0.3.3\`。
覆盖安装后无障碍服务会被清掉，要重新 \`settings put secure enabled_accessibility_services
com.xq.assist/com.xq.assist.AutoTapService\` + \`accessibility_enabled 1\`。

**待实测**：让用户再开一局，确认 ① 连走两步消失、② 日志里出现
「我方那步还在动画里（第 N 次），重读确认」、③ 中途启动不再有 5 帧白等。
`;

if (s.indexOf('## 2026-12-06 傍晚（续）：修「应用连走两步」') >= 0) {
  console.log('已经写过，跳过');
} else {
  fs.writeFileSync(f, s.replace(/\s*$/, '') + '\n' + add);
  console.log('已追加，现在 ' + fs.readFileSync(f, 'utf8').split('\n').length + ' 行');
}
