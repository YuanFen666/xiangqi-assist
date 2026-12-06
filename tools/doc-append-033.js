const fs = require('fs');
const P = 'E:/system/Desktop/xq2/docs/progress-float.md';
let s = fs.readFileSync(P, 'utf8');
const add = `
## 2026-12-06 傍晚：识别提速 + 常驻评分 + 预热开局库（0.3.3）

### 1. 「到我回合后要等 4 秒才开始思考」

用户实测每步白等约 4 秒。拆开看是**读屏太慢**，不是逻辑慢：

| 环节 | 旧耗时 |
| --- | --- |
| 我方落子后 \`settleMs\` | 600ms |
| \`verify()\` 读一次屏确认走成 | ~1200ms |
| \`pollMs\` | 450ms |
| \`step()\` 再读一次屏 | ~1200ms |
| 非马/相/仕/帅的着法要稳定帧闸门再读一帧 | 200ms + ~1200ms |
| 合计 | **≈ 4.85s** |

一次读屏 = 抓屏回调 ~200ms + 识别 ~755ms（中位，181 个样本）。识别慢在
\`engine/src/main/kotlin/xq/vision/BoardVision.kt\`：

- \`scan()\` 粗定位：169 个候选位置 × 整块圆盘（R≈53、约 8800 像素）= **1.34 亿次读**
- 细定位：7×7=49 个候选 × 8800 = **3900 万次**
- \`bestMatch()\`：2 尺度 × 3×3 偏移 = **18 个采样窗口**，每窗口 2×2304 次双线性采样
  + 2 次 z 归一化，再加 32 模板 × 4608 维余弦 ⇒ 每格约 290 万次运算
- \`read()\` 里 \`scan()\` 会被调 1~3 次（初次 + 最多 2 次网格自校正）

三处改动（补丁 \`tools/patch-fast.js\`，原文件备份 \`/tmp/BoardVision.kt.bak\`）：

1. **\`bestMatch\` 快路**：默认参数下先只试「零偏移、1.00 尺度」一个窗口，分数 ≥ 0.70
   就直接返回；不够高才退回原来 18 窗口的完整搜索。结果与原来一致，省掉白试的 17 个窗口。
2. **粗定位改成行前缀和 + 等半径方框**：每格开一个 \`(2*rad+25)×(2*rad+26)\` 的 \`DoubleArray\`
   （整个 scan 复用一份），先算 133×133 局部窗口的行前缀和，再对 169 个候选各做
   \`span=2*rad+1\` 行的两次查表（每候选 ~214 次运算，快约 40 倍）。方框代替圆盘只会让定位
   差 1 像素以内，后面的细搜仍用精确圆盘，会修回来。窗口贴边放不下时退回原算法。
3. **耗时打点**：新增 \`@Volatile var lastPhases\`，\`read()\`/\`scan()\` 首尾打点，
   \`AutoReader\` 的「识别结束」日志会带上 \`灰度=… 红度=… 扫描=…(N次) 其余=… 总=…\`。

另外 \`AutoDriver.pollMs\` 450 → 300（识别变快之后轮询间隔成了主要等待）。
\`tools/patch-poll.js\` 里把声明写成了 \`private var\`（实际是 \`var\`）所以那一处 MISS，
最后用 \`sed -i\` 改的。

> **尚未实测**：JJ 不在对局界面时 \`read()\` 在找棋盘阶段就早退（92~98ms），
> 拿不到真实耗时。**要用户开一局验证**：看日志里 \`识别结束 Xms 灰度=… 扫描=…\` 的数字，
> 以及 \`走成了，等对手\` 到下一次 \`思考档 thinkMs=\` 的间隔。

### 2. 局面评分改成常驻（\`EvalBus\`）

用户要求「把算分改成常驻，这样自动下棋我就能直接看到分数」。

**没有另外再跑一次搜索** —— 自动下棋每一步的引擎结果里本来就带评分
（预判命中 / 局面缓存 / 真搜都有），直接拿来显示是零额外开销；要是每步再跑一次「算分」，
要多等一整个档位的时间。

- 新增 \`app/src/main/java/com/xq/assist/EvalBus.kt\`：
  \`object EvalBus { fun winRate(redCp: Int): Int; fun put(redCp, mateRed, depth, src); fun putUnknown(src); fun clear(); var listener: ((String, Int, Int?) -> Unit)? }\`。
  分数统一换算成**红方视角**；杀棋显示「红方 N 步杀 / 黑方 N 步杀」；
  \`listener\` 的 setter 会立刻回放一次当前值，浮窗一建出来就能显示上一步的评分。
- \`AutoDriver\`：拿到 \`info\` 后 \`EvalBus.put((info.scoreCp ?: 0) * sgn, info.mateIn?.let { it * sgn }, info.depth, tag)\`
  （\`sgn = if (mine == Pc.RED) 1 else -1\`，因为 \`fen\` 的走子方就是我方）；
  自研引擎兜底也写（\`r.redScore(mine)\`，\`mateInMoves\` 恒为正所以方向要乘 \`score\` 的符号）;
  \`stop()\` 里 \`EvalBus.clear()\`，免得下一局开头显示上一局的残局分数。
- \`FloatPanel\`：标题行下面加一行常驻评分（正文收起时也照样看得见），
  红方优势 / 黑方优势 / 均势三种颜色。
- \`MainActivity\`：手动点「算分」的结果也写进 \`EvalBus\`，浮窗跟着刷新。

**踩的坑**：\`EvalBus.put\` 在自动下棋时来自引擎线程、点「算分」时来自 \`Dispatchers.Default\`，
\`TextView\` 只能在主线程改 —— 监听器里一律 \`Handler(Looper.getMainLooper()).post\`。
（\`tools/patch-evalbus.js\` 第一版直接改 TextView，装机后才发现。）

**装机验证**：点「算分」后日志 \`1796547807003 MainActivity 算分 Pikafish d15 红方视角=30 杀=null 候选=3\`，
浮窗显示「红方 +0.30 胜率 53% / d15 Pikafish」（红色）。

### 3. 预热开局库合并进 0.3.3

预热全部跑完：3260 / 3260，跨分片重复 key 0，全部 6 字段，深度 d20×3187 + d24×73。

\`\`\`
node tools/merge-preheat.js E:/system/Desktop/xq2/tools/poscache-book.txt \\
     E:/system/Desktop/xq2/tools/poscache-book-merged.txt \\
     E:/system/Desktop/xq-tools/preheat-s{0,1,2,3}.txt
\`\`\`

结果：书局面数 3260 / 采用预热结果 3260 / 退回书里条目 0，输出 391,557 字节。

**一个值得记的数字**：3260 个局面里有 **1214 个（37%）Pikafish 20 层的着法和棋谱里的着法不同**。
棋谱那条是「≥8 个文件走过、占比 ≥25%」的流行着法，Pikafish 那条是它自己算的最优。
所以预热不只是把深度从 99（假深度）换成真实的 20，还顺手否掉了三成多的流行但非最优着法。

\`tools/finish-033.js\` 校验（3260 条、无重复 key、字段数全 ≥6）后覆盖
\`app/src/main/assets/poscache.txt\`，版本号 5→6 / 0.3.2→0.3.3，README 加 v0.3.3。

### 4. 还没做 / 待验证

- **识别提速未实测**（见第 1 节），GitHub Release v0.3.3 因此**先不发**，等一局对局确认识别没被改坏。
- 预判命中率 33%（双引擎并行后与 34.6% 基本持平）。加候选会摊薄深度掉到闸门以下，
  要明显提高得开第二个引擎实例并行搜更多候选，目前只有 2 个实例。
- 合并后预热开局库的着法质量还没抽查过（上一轮抽查的是棋谱着法）。
`;
s = s.replace(/\s*$/, '\n') + add;
fs.writeFileSync(P, s);
console.log('已追加，现在 ' + s.split('\n').length + ' 行');
