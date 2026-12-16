# 新对话提示词（B 路线，提示词 + 引用文件清单合并版）

> 下面整段代码块复制到新对话第一条消息即可。内容 = `B-ROUTE-PROMPT.md` 的正文 + 引用文件清单。
> **2026-12-09 21:40 更正**：已把「必须用 oxmaner、不要用 jjcheat」纠正为
> 「**用 upstream `vendor/jjcheat/`，先改一行 `redTh: 0.012` → `0.20`**；fork 降级为补丁来源」。

```
」整段复制到新对话的第一条消息。

---

===== 提示词正文 =====

**总纲：一切测试和结论以手机真机是否可行为准，模拟器结果不能当结论。**（2026-12-10 主人拍板；活例子：Pikafish 在模拟器「进程秒退」被误判不可用，真机实测 uciok/readyok/37 条 bestmove，完全可用。）

接着干 `E:\system\Desktop\xq2`（JJ象棋手机助手，Kotlin + Android）。

**先读这两份，再动手：**
1. `E:\system\Desktop\xq2\docs\B-ROUTE-PREP.md` —— 我上一轮做的 B 路线可行性取证与交接，**每条结论都有实测数字和复现命令**
2. `E:\system\Desktop\xq2\docs\HANDOVER.md` —— 项目总交接（历史包袱、工具链、已修好的东西）

**主人拍板的方向**（原话）：
> "B，不行再继续尝试C，我只想要在手机上运行，你可以做一些准备工作，先不直接开工，准备好后给出交接文档和提示词，我开新对话执行工作"
> "手机已经连接，现在主要目的是先让软件能够使用，后续再修复不影响使用的问题"

- **B 路线** = 借 jjcheat 的识别架构（⭐ **`vendor/jjcheat/` 上游版，改一行 `redTh`**）重做棋盘识别
- **C 路线** = 修 xq2 现有模板匹配（`engine/src/main/kotlin/xq/vision/BoardVision.kt`），只在 B 走不通时才碰
- **优先级：先让软件在手机上真能用**，识别准确率/落子点击/无障碍提示窗都排后面

---

## 已经证到的结论（别重新论证，直接用）

**B 路线可行，且已证到端到端 90/90 全对**：`tools/tmp/emu/phone1_dc.png`（1145x2560，31 子中局）上
走 `setCorners → learnBoard → process`，
**FEN `rnbakab2/9/1c2c1n2/p1p1p1p1p/9/6P2/P1r1P3P/1CN2CN2/9/R1BAKABR1 w - - 0 1` 十行全对 / 90 格全对。**

### ⭐ 第一件事：改 `vendor/jjcheat/dist/engine.js:3717` 的 `redTh: 0.012` → `0.20`

**不改这个，16 个黑子会全被判成红子。** 实测 phone1 有子格的 `redR`：

| | `redR` 范围 |
| --- | --- |
| 黑子（16 个） | 0.0171 ~ **0.0599** |
| 红子（15 个） | **0.4292** ~ 0.5890 |

黑子最小值 0.0171 **大于** 门槛 0.012 ⇒ 16 个黑子全判成红。**不是「判反」，是门槛低了一个数量级。**
阈值扫描（`vendor/probe-redth.js`）：`0.012`→72/90 颜色错 16；**`0.08`~`0.40` 整段都是 88/90 颜色错 0**。
**取 0.20。** 7 图稳健性（`vendor/probe-redr-gap.js`）：分界下界一律 ≤ 0.087、上界一律 ≥ 0.43，**最小余量 2.3 倍**。

### ⭐ 第二件事：用 upstream `vendor/jjcheat/`，不是 fork `vendor/oxmaner/`

| | upstream `jjcheat` | fork `oxmaner` |
| --- | --- | --- |
| 单帧 `classifyByColor` | 88/90（`redTh=0.20`） | 88/90 |
| **`process` 端到端** | **90/90，FEN 全对** | **84/90，`fen=""` 拒输出** |
| 中局帧冷启动 | **可用** | **不可用**（`skipReason=illegal`） |
| 搜索引擎 | **JS 自带**（663ms / depth 9 / 147 万节点） | 无（iOS `libpikafish.a`） |
| 硬化（河带/`devL`/`face`/`alignGridToOpening`） | 无 | **有（581 行）** |
| `dist/engine.js` | 247,885 字节 / 9 模块 / **23 导出** | 320,991 字节 / 7 模块 / 16 导出 |

**Oxmaner 拒输出的根因**：它的 `process` 要靠**开局锚盘追合法走法**（字段 `legalNow / illegalStreak /
enumAccepted / chainLen / anchorFen`），**冷喂一张中局帧会被判 `skipReason=illegal` 直接拒输出 FEN**，
`currentFen()` 回退到开局。它是「从开局跟到底」的外挂，不是「读任意局面」的识别器 —— xq2 要的是后者。

**Oxmaner 降级为补丁来源**（唯一保留它的理由）：那 581 行硬化
（`isRiverSq` 河带特殊处理 `RIVER_RED_OCC=0.06`/`RIVER_DARK_OCC=0.15`；`devL` 背景亮度偏差模型；
`face` 白面检测 `L>=186 && rb>20`；`alignGridToOpening`；`inkCoreR/redInkCoreR/darkInkCoreR`）
在这张图上没吃亏，**等真机出现具体误判再针对性移植**。

**核心算法**：不认字，只分「空/红/黑」三分类 → 从上一局面枚举全部合法走法 → 每个候选压成三分类图
→ 跟屏幕逐格比，差异 ≤3 的那一步就是真实走法。**兵种身份全靠规则反推。**

**⭐ 最省事的一点：`vendor/jjcheat/dist/engine.js` 是自包含单文件 bundle（248KB，9 模块，
自带 `__require` shim，目标环境 iOS JavaScriptCore / Node / 浏览器），暴露 23 个生产级 API。
QuickJS 只需嵌这一个文件**，不用拼 CommonJS 模块、不用自己接 `recognizer` + `tracker`：

```js
const E = require('./vendor/jjcheat/dist/engine.js');
// 23 导出：version, C, setCorners, reset, learnBoard, skipLearning,
//   autoDetectBoard, autoDetectDebug, autoDetectBoardChecked, autoCalibrate,
//   classifyBoard, debugCell, isLegalMove, moveInfo, setScoreMode, debugSample,
//   process, analyzeTop, analyzeFen, currentFen, forceSetFen, fenToGrid, gridPoints

E.setCorners(corners);                 // 人工四点标定 [左上,右上,右下,左下]
E.learnBoard(px, w, h);                // 开局帧上学习（背景+模板+朝向）
const r = E.process(px, w, h, { live: true });
// r 直接带搜索结果：suggest / suggestChinese / from / to / score / scoreText /
//                   winrate / depth / pv / nodes / elapsed / mate
// 另有：grid, fen, moveDetected, mySide, bottomRed, bottomBlack, stable, pipOverlap,
//       pipRect, hiddenCells, recognized, conf90, tops90, engineFen, sideToMove,
//       codesValid, codesSettled
E.analyzeTop(fen, n);                  // 更深的搜索：{bestmove, score, depth, nodes, ms, rows:[...]}
E.gridPoints();                        // 90 个交叉点的像素坐标 ← 落子点击用这个
E.currentFen();                        // 当前局面
```

**⚠ Oxmaner 的 `process` 契约不同**（`oxmaner/dist/engine.js:5246-5251` 注释原文）：
> 2.1.0 起只识别、不搜索。轮到我方且盘面可信时输出 `needSearch=1` + `searchFen`（引擎坐标 FEN，红在下 + w/b 走子方），
> 由 ObjC 侧 JJPikafish 拿去问独立进程 Pikafish；局面没变就输出 `needSearch=0`，上层沿用上一次的引擎结论。

**upstream 不一样：它 `process` 直接带搜索结果，而且自带 `src/cst/eval.js`(247行) + `src/cst/search.js`(561行)。**
**⇒ 走 upstream 可以一个 JS 文件搞定识别 + 搜索（upstream `process` 直接带搜索结果）。**
**但这不等于删 Pikafish —— 真机实测 Pikafish 完全可用（37 手），默认保留；
upstream 的 JS 搜索只当可选补充/兜底，见 `B-ROUTE-PREP.md` §10.0。**

**⚠ r51–r55 在 iOS Objective-C 层，不在 JS 里**（`grep turnChar|myTurnChar src/app/board.js` 无命中）。
改动落在 `ios/tweak/Game/JJGameController.m`（91,953 字节，**未下载**），只在 `HANDOFF.md` 里有文字记录。

**fork 自带测试全绿**（我实跑过）：`test-enum.js` 7/7、`test-enum2.js` 13/13、`test-catchup.js` 追赶 3/3。
其中 `test-enum.js` 用例 4 输出 `{"move":1152,"sig":0,"noise":0,"candidates":1,"diff":2}` ——
**`diff:2` 直接证明「2 个常驻 artifact」在容差内。**

**必须知道的五件事**：

1. **JJ象棋有 3D 模式，3D 画面下 2D 网格识别必然全错。**
   `tools/tmp/emu/fail_r33.png` 抓到的是 3D 透视棋盘（棋子是悬浮的青金色鼓形石块、中央有头像立牌），
   之前所有「定位器读错网格」的调试都是在 3D 画面上做的，方向错了。
   **第一件事就是确认并锁定 JJ象棋的 2D 模式。**

2. **⭐ 用 `vendor/jjcheat/`（上游），不要用 `vendor/oxmaner/`（fork）—— 但必须先改一行 `redTh`。**
   上游的「红黑判反」bug **就是 `dist/engine.js:3717` 的 `redTh: 0.012`**，改成 `0.20` 后端到端 **90/90**。
   fork 在同一张图上只有 84/90 **且 `fen=""` 拒输出**（`skipReason=illegal`，它要求从开局锚盘追合法走法，
   冷喂中局帧就被判非法）。**fork 降级为补丁来源**，只借它那 581 行硬化。

3. **走子方永远写我方，不要再接计时牌/头像环判轮次。**
   Oxmaner `HANDOFF.md` 的 r51 记着：改成「按真实轮次」要维护 `movePly / lastMoverSide / waitingOpponent`
   三套状态，**真机上全部失步**。xq2 现在的 3.1（读计时牌 + 判头像环）就是这条路，前人已证伪。

4. **直接用 `process`，别自己接 `tracker` / `classifyByColor`。**
   孤立测 `learnTemplates` + `classifyByTemplate` 只有 70/90、**20 个假阴**（它按红/黑两类学模板，
   但每方有 7 种兵种）；孤立测 `classify()` 也是 70/90。
   **但 `process` 内部走的就是 `classify()`，它额外有「逐格置信度 + 保留上一稳定值」逻辑，
   实测把档 2 的 2 个假阳都吃掉了 → 端到端 90/90。⇒ 别凭孤立测试去砍 `classify()`。**

5. **别裸调 `refineGrid` / `refineByPieces`。**
   `refineGrid(px,W,H,corners,3)` 会把矩形四角**拧成歪四边形**；`refineByPieces` 内部重跑检测，
   **把人工标的真四角覆盖成 autoDetectBoard 的错解**。
   **upstream 没有 `learnAndRefine`**，要用 refine 就自己照抄 Oxmaner 的兜底逻辑
   （`oxmaner/dist/engine.js:5106-5210`：refine 后对比 `dRef` vs `dBase`，更差就 `setCorners(base)` 退回）。

**参数**：`new BoardRecognizer({ corners, enableLowConfRefine: false, cellRadiusRatio: 0.30 })`
（默认 0.34 会多一个 `r0c8` 假阳；0.30 实测最优；0.22 反而变差）。
⚠ `dist/engine.js` 内部创建 recognizer 时可能写死 0.34，要在真机上确认实际生效值，
必要时改 `src/vision/recognizer.js` 后 `node tools/bundle.js` 重新打包。

**落子点击用 `E.gridPoints()`**（90 个交叉点的像素坐标），**别自己算 `x0 + c*dx`**
—— 那正是 `autoDetectBoard` 有 4.6% y 偏差的地方（实测 x 只差 2px，y 上下各差 25px，
因为它找的是棋盘外框而非棋子中心网格，外框上下多出坐标数字带）。

**仓库**：上游 `https://github.com/lichengyang51/jjcheat`（分支 `main`），
fork `https://github.com/Oxmaner/jjcheat.git`（分支 `main`）。`git clone` 都会失败（`fatal: early EOF`），
用 `curl raw.githubusercontent.com` 逐文件下。**两个 vendor 我都补齐了，`node require` 全部可加载。**

**⭐ 台架（都在 `vendor/`，可直接复跑）**：
`cmp-vendors.js`（两版四档对比）、`probe-upstream-stats.js`（redR 可分性）、
`probe-redth.js`（阈值扫描）、`probe-upstream-e2e.js`（打补丁端到端 + analyzeTop）、
`probe-oxmaner-fair.js`（Oxmaner 五种尝试）、`probe-redr-gap.js`（7 图 gap）。
调用格式：`node vendor/cmp-vendors.js tools/tmp/emu/phone1_dc.rgba 1145 2560 78 123.5 735 118.3 "<真值10行，每行9字符，空格分隔>" --ratio=0.30`
7 张 `.rgba` 已全部生成在 `tools/tmp/emu/`。


---

## ⭐ 开工第一件事：先派 6 路智能体并行验证（默认，2026-12-10 定稿）

**主人 2026-12-09 22:01 拍板：「创建多个智能体，各自验证几个大方向有几个路线是可以走下去的」**；
2026-12-10 12:53 给过两批方案，主人 13:01 明确「**不需要省 token，改成六路全派**」—— 默认六路全派。
模型分工（2026-12-16 主人拍板）：**前端（界面层）用 `cn:minimax-m4`（x0.35）、后端（识别/引擎/驱动层）用 `cn:deepseek-v4.1-flash`（x0.11）**（见下方）。

**完整派单手册在 `B-ROUTE-PREP.md` 第 10 节**（§10.0 Pikafish 真机可用、JS 引擎只当补充 / §10.2 公共上下文 /
§10.3 六路 prompt 原文 / §10.4 抽验规则 / §10.6 手机依赖矩阵）。§10.7 两批方案是可选，默认不用。

**六路速览**（互不依赖、都不需要手机、写作用域互不重叠）：

| 路 | 方向 | 要回答 | 产出 |
| --- | --- | --- | --- |
| `qjs` | QuickJS 落地 | `dist/engine.js` 能不能整段 evaluate 进 Android？13.7MB 像素怎么传？耗时量级？ | `docs/B-ROUTE-QJS.md` |
| `gt7` | 7 图准确率基线 | 另 6 张真值是多少？phone4/5/7 网格在哪？upstream 7 张各多少分？ | `docs/B-ROUTE-GT7.md` + `tools/tmp/emu/gt7.json` |
| `engine` | 搜索引擎 | 自带 `analyzeTop` 有没有增量价值（中文记谱/winrate/兜底）？Pikafish 真机已可用，不替 | `docs/B-ROUTE-ENGINE.md` |

**派单姿势**（一条消息 6 个 `subagent` 并发，别一个个派）：

```js
subagent({ name: "qjs", description: "QuickJS 落地可行性",
           provider: "wb2api", model: "cn:deepseek-v4.1-flash",
           prompt: "<B-ROUTE-PREP.md 10.2 公共上下文> + <10.3 路1 正文>" })
// 另外 5 路同理，每路 prompt = 公共上下文 + 该路正文
// 六路：qjs / gt7 / engine / harden / xq2diff / mode2d
```

**模型分工（2026-12-16 主人拍板）**：前端（界面层：`FloatPanel.kt` / `MainActivity.kt` / `BoardCanvas.kt` / `TestBench.kt` / `TestShowActivity.kt` 及浮窗几何、点击坐标）用 `provider: "wb2api", model: "cn:minimax-m4"`；后端（识别/引擎/驱动层：`AutoReader.kt` / `AutoDriver.kt` / `engine/**` / `vendor/**` / QuickJS 桥）用 `provider: "wb2api", model: "cn:deepseek-v4.1-flash"`。六路离线验证全属后端 ⇒ 统一 `cn:deepseek-v4.1-flash`。

**⚠ 传参规矩**：`provider` 和 `model` **一起传**；`reasoning_effort` 可省不传，**别只传 `reasoning_effort`**（`dsh-tool-subagent/lib/index.js:67` 直接抛错）。白名单在 `cordis.patch.yml` 的 `subagent-model-selection-settings`（2026-12-16 已解注释 + 补 `minimax-m4` 两条，`global:` / `cn:` 两套都在），**只对 2026-12-16 12:37 之后新开的顶层会话生效**；老会话显式指定会报 `child LLM route "..." is not allowed for this Session`。已实测 `cn:minimax-m4` / `cn:deepseek-v4.1-flash` HTTP 200，新会话两次带 model 的 subagent 调用全部成功（`work/verify-m4-20261216.md`）。

**父智能体的三条硬规矩**：
1. **子代理结论是不可信输入** —— 它说「跑通了」必须自己抽验（读它产出的文件、重跑它的验收命令）。
2. **六路跑完后自己再跑一遍总闸门**：
   `node vendor/probe-upstream-e2e.js tools/tmp/emu/phone1_dc.rgba 1145 2560 78 123.5 735 118.3 "<真值>"`
   必须还是 90/90；确认 `vendor/jjcheat/dist/engine.js:3717` 的 `redTh` 还是 `0.20`（子代理可能改坏）；
   `node vendor/probe-redr-gap.js` 的 7 图分界仍要下界 ≤ 0.087 / 上界 ≥ 0.43。
3. **`git status` 核对写作用域** —— 各路各写各的文件，越界的要查。

**六路全部离线，都不需要连接手机**（7 张截图 + .rgba 已落盘；`engine` 路已改成判断 JS 引擎增量价值、
不替换 Pikafish，纯 Node 跑 `analyzeTop` 就够，无对拍需求）。详见 `B-ROUTE-PREP.md` 10.6。
**但按总纲，六路结论只是「路线可行性」——任何「能做」的判断要算数，最后必须连手机真机验收**
（端到端真局 / 落子精度 / 浮窗几何 / ColorOS 提示窗 / 2D-3D / Pikafish 实战，见 10.6 末）。

### Pikafish 真机可用，不替换（`engine` 那一路的核心前提，§10.0 有全文）

**⚠ 2026-12-10 13:06 主人实测纠正**：真机日志 `tools/tmp/emu/live_r23_base.log:636-670` 证明
Pikafish 在真机完全可用 —— uciok / readyok / **37 条 bestmove / 0 次退回自研引擎**，配置线程=6 哈希=256MB。
模拟器上那次「进程秒退、UCI 无响应」（`emu_test_report.md:226-233`）是模拟器特有，不能推广到真机。
**默认结论：保留 Pikafish，不写「删掉」。**

`engine` 路要回答的是**增量价值**：upstream `analyzeTop`（`eval.js` 247 行 + `search.js` 561 行，
663ms/depth9，带中文记谱 `chinese` / `winrate` / 多候选 `rows`）有没有 Pikafish 对接层没有的字段？
能不能当「Pikafish 起不来时的兜底」？值不值得多带 247+561 行 JS？
**结论只能是「保留 Pikafish，JS 只当可选补充」或「有真机硬证据表明 JS 更强」—— 这一轮不连手机，做不到后者。**

**⚠ `qjs` 那一路已经跑出 4 条实测（不用重跑，见 `B-ROUTE-PREP.md` 10.3 路 1 的「已经跑出来的」）**：
① `dist/engine.js` 在 `require/module/exports/process/Buffer/setTimeout/TextDecoder` 全 `undefined` 的
裸上下文里 **LOAD OK 10.67ms、23 个导出全在**，`analyzeFen(START,300)` 中文记谱正常 ⇒ bundle 零宿主依赖；
② 像素入参是扁平 RGBA（`i=(y*w+x)*4`，只读 `[i]/[i+1]/[i+2]`）⇒ 给 `Uint8Array`/`Uint8ClampedArray` 即可；
③ **性能假设要纠正**：`process` 不是「只采 90 格 × 24×24」—— `sampleAll()` 还有 `estimateGain()`（2,250 点）
和 `findPipRect()` 的**整帧扫描**（`for y+=2,x+=2`，1240×2772 约 859,320 点），`autoDetectBoard` 更重
还有 `buildDiskIntegral()` / `findPipRectBeige()`（全帧逐像素无步长）⇒ 13.7MB 会被扫一遍；
④ 未做：QuickJS-Android maven 坐标/so/包体、`ArrayBuffer` 零拷贝 API、QuickJS 上实跑计时。

---

## 现成的验证台架（我写的，直接能用）


**⭐ 新台架（`vendor/`，配 upstream，4.7 的证据来源）**：

```bash
# 两版四档并排对比（upstream vs Oxmaner，逐格列假阳/假阴/颜色错）
node vendor/cmp-vendors.js <截图.rgba> <W> <H> <x0> <dx> <y0> <dy> "<真值10行>" --ratio=0.30

# redTh / warmTh 阈值扫描 + 打印最佳盘面
node vendor/probe-redth.js <截图.rgba> <W> <H> <x0> <dx> <y0> <dy> "<真值10行>"

# 打补丁（redTh→0.20）后端到端 setCorners→learnBoard→process，再跑 analyzeTop
node vendor/probe-upstream-e2e.js <截图.rgba> <W> <H> <x0> <dx> <y0> <dy> "<真值10行>"

# Oxmaner 的 5 种尝试（learnBoard / learnAndRefine / skipLearning / autoDetect / 连续 process）
node vendor/probe-oxmaner-fair.js <截图.rgba> <W> <H> <x0> <dx> <y0> <dy> "<真值10行>"

# 7 张图上量 redR 双峰间隔，判 redTh 单值能否通吃
node vendor/probe-redr-gap.js

# 逐格量 upstream 的 redR / redInkR / darkInkR，看可分性
node vendor/probe-upstream-stats.js <截图.rgba> <W> <H> <x0> <dx> <y0> <dy> "<真值10行>"
```

**旧台架（`vendor/oxmaner/tools/`，配 Oxmaner）**：

```bash
# 跑 autoDetectBoard + 分类 + 与标准开局对比（不给网格参数就自动定位）
node vendor/oxmaner/tools/xq-try.js <截图.rgba> <W> <H> [x0 dx y0 dy] [--refine] [--align]

# 给真值，统计逐格对错，对比四档（不学背景/学背景/学模板/classify()）
node vendor/oxmaner/tools/xq-verify.js <截图.rgba> <W> <H> <x0> <dx> <y0> <dy> \
  "<真值10行，每行9字符 . R B，空格分隔>" [--ratio=0.30]
```

**真值格式**：10 行、每行 9 字符（`.`=空 `R`=红 `B`=黑）、空格分隔。
phone1_dc 的真值：
`"BBBBBBB.. ......... .B..B.B.. B.B.B.B.B ......... ......R.. R.B.R...R .RR..RR.. ......... R.RRRRRR."`
**7 张 `.rgba` 已全部生成**在 `tools/tmp/emu/`（`phone{1_dc,2_e2,3_db,4_ce,5_fb,6_e9,7_94}.rgba`，各 11,724,800 字节）。

RGBA 转换：
```bash
"C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/python/python.exe" -c "
from PIL import Image
im=Image.open('X.png').convert('RGBA'); open('X.rgba','wb').write(im.tobytes())"
```

Node：`C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/node/bin/node.exe`
Python（跑 bench/补丁，无 PIL）：`C:/Users/11977/AppData/Local/Programs/Python/Python312-32/python.exe`
Python（图像分析，Pillow+numpy，**无 scipy**）：`C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/python/python.exe`

---

## 建议的开工顺序

### 第 1 步：锁定 2D 模式 + 真机复现 90/90（必做，10 分钟）
确认 JJ象棋在 2D 模式，截一帧真机当前分辨率（原生 1240x2772）的图，
用 `vendor/probe-upstream-e2e.js` 跑一遍，确认端到端 90/90 在**原生分辨率**上也成立。
（现在的 90/90 是在 1145x2560 的旧截图上量的。）
**顺手把另 6 张的真值也读出来**（现在只有 phone1 有真值），
并给 phone4/5/7 各自量网格（用 phone1 的 `78/123.5/735/118.3` 时它们 90 格全被判有子）。


### 第 2 步：把识别器落到 Android
**QuickJS 嵌 `vendor/jjcheat/dist/engine.js` 这一个文件（248KB，自包含，9 模块 23 导出）。**
不用拼 CommonJS 模块，不用自己接 `recognizer` + `tracker` —— 它的 `process()` 已经串好了
（`sampleAll` → `classify` → 逐格置信度 → 保留上一稳定值 → tracker → 输出）。

**⚠ 嵌之前必须改一行**：`vendor/jjcheat/dist/engine.js:3717` 的 **`redTh: 0.012` → `redTh: 0.20`**。
不改的话 16 个黑子全被判成红子（见上「第一件事」）。0.08~0.40 任意值都可用，取 0.20 余量最大。

13.7MB 像素数组（1240×2772×4）用 `ArrayBuffer` 零拷贝传进去。
性能后面再优化（`sampleAll` 只采 90 格 × 24×24 patch，其实很快）。

**为什么不先译 Kotlin**：2046 + 229 + 808（eval 247 + search 561）行人工翻译，
引入的 bug 会毁掉「已实测端到端 90/90」这个最大优势。

**必做的小改动**：
1. **`redTh: 0.012` → `0.20`**（`dist/engine.js:3717`，**唯一必须改的一行**）
2. `cellRadiusRatio` 传 **0.30**（见上）—— 注意 `dist/engine.js` 内部可能写死 0.34，
   要确认实际生效值，必要时改 `src/vision/recognizer.js` 后 `node tools/bundle.js` 重新打包
3. **不要裸调 `refineGrid` / `refineByPieces`**。upstream 没有 `learnAndRefine`，
   要用 refine 就自己照抄 Oxmaner 的兜底逻辑（`oxmaner/dist/engine.js:5106-5210`）
4. **直接用 `process`**，别自己接 tracker —— 4.7 实测 `process` 端到端 90/90（孤立测 `classify()` 只有 70/90）

**可选增强（优先级不高）**：`learnBackground` 之后存一份**逐格基线墨迹量**（90 个 float，标定时用开局采一次），
分类时用「本格墨迹 − 基线」而不是全局 `inkThOcc` 阈值。`r1c4`/`r8c4` 的对角线交点墨迹恒定偏高。
（`process` 已经把假阳吃掉了，tracker `tol=3` 也还有余量。）

**Oxmaner 那 581 行硬化先不移植**（河带 / `devL` / `face` / `alignGridToOpening`）：
这张图上没吃亏，**等真机出现具体误判再针对性移植**。

### 第 3 步：接 `process`（不是裸 tracker）
`process(pixels, w, h, {live})` 是主入口。**upstream 直接带搜索结果**：
`suggest` / `suggestChinese` / `from` / `to` / `score` / `scoreText` / `winrate` / `depth` / `pv` / `nodes` / `elapsed` / `mate`。
要更深的搜索自己调 `analyzeTop(fen, n)`（实测 663ms / depth 9 / 147 万节点 / 带中文记谱和胜率）。
**⇒ 走 upstream 可以不依赖 Pikafish（更正：真机实测 Pikafish 完全可用、保留，JS 搜索只当可选补充/兜底，见 §10.0）。**
**走子方按 r51 永远写我方，不要再接计时牌/头像环。**

**xq2 要保留的**：无障碍抓屏（`AutoReader`）、浮窗（`FloatPanel`，A 方案：棋盘下方横条）。
**Pikafish 保留**（真机实测完全可用，37 条 bestmove / 0 次退回自研引擎）；
**B 路线下不再需要** 3.1 的计时牌/头像环判轮次（走子方永远写我方）。

### 第 4 步：标定 UI + 落子点击
**标定**：jjcheat 用「长按悬浮球标 4 个角」。xq2 的浮窗已是横条，加个「标定」按钮：
依次点棋盘 4 个角（左上→右上→右下→左下），调 `E.setCorners(corners)`，存 SharedPreferences。
标定完在开局帧上调一次 `learnBoard`。
⚠ **upstream 没有 `exportTemplates` / `importTemplates`**（那是 Oxmaner 的），
模板持久化要自己存 `learnBoard` 之后的 recognizer 状态，或者每次开局重新学一次。

**落子点击**：`process` 给出 `from` / `to`（ucci 如 `c3c4`）→ 用 `E.gridPoints()` 取 90 个交叉点的像素坐标 → 点对应格。
**别自己算 `x0 + c*dx`。这个换算从没在真机验证过，是第 4 步的重点。**


---

## 已知问题（按优先级）

0. ⭐ **`vendor/jjcheat/dist/engine.js:3717` 的 `redTh: 0.012`** —— **嵌进手机前必须改成 `0.20`**，
   否则 16 个黑子全判成红子。0.08~0.40 整段可用，7 图稳健性最小余量 2.3 倍
1. **JJ 3D 模式** —— 必须先切 2D，否则全盘皆输
2. xq2 `BoardVision` 在真 2D 棋盘上只读出 11/31 子 —— B 路线整体替换
3. r33 `AutoReader.gridPlausible` 的 `dy` 下界 `h/22` 太紧 —— 放宽到 `h/30`（原生 2772 下真 `dy≈114 < 126`）
4. **落子点击坐标换算从未真机验证**
5. 2 个九宫交点假阳 —— `process` 端到端已吃掉（90/90）；tracker `tol=3` 也有余量。逐格基线是可选增强
6. ColorOS 无障碍提示窗反复弹出（`bench.py:211`/`:252` 每个用例 `accessibility_enabled 0→1` 都触发）
7. 将军之后 `skipReason='king'` 箭头消失 —— Oxmaner 已决定保持现状
8. `autoDetectBoard` 的 y 方向系统性偏差（+4.6%）—— 人工标定或加垂直内缩
9. **90/90 只有 phone1_dc 一张图有真值** —— 另 6 张真值还没人读过；phone4/5/7 连网格都对不上
10. **upstream 缺 Oxmaner 的 581 行硬化**（河带 / `devL` / `face` / `alignGridToOpening`）——
    这张图上没吃亏，**等真机出现具体误判再针对性移植**
11. **upstream 没有 `learnAndRefine` / `exportTemplates` / `importTemplates`** ——
    refine 兜底要自己照抄 `oxmaner/dist/engine.js:5106-5210`；模板持久化要自己存 recognizer 状态
12. `dist/engine.js` 内部可能写死 `cellRadiusRatio: 0.34` —— 要确认实际生效值，
    必要时改 `src/vision/recognizer.js` 后 `node tools/bundle.js` 重新打包


---

## 环境

```bash
export JAVA_HOME="C:/Program Files/Microsoft/jdk-21.0.13.21-hotspot"
export GRADLE_USER_HOME="E:/system/Desktop/xq-tools/gradle-home"
/e/system/Desktop/xq-tools/gradle-8.9/bin/gradle --no-daemon :app:assembleDebug

D:/Tools/platform-tools/adb.exe -s YHS8QOVCZH9LRWIF install -r app/build/outputs/apk/debug/app-debug.apk
python tools/tmp/emu/grant_overlay.py     # 开悬浮窗权限（uninstall 会抹）

python tools/tmp/emu/bench.py --panel on --no-install --no-push \
  --serial YHS8QOVCZH9LRWIF --adb D:/Tools/platform-tools/adb.exe
```

**设备**：真机 PHP110，序列号 `YHS8QOVCZH9LRWIF`，ColorOS，物理 1240x2772@560dpi。
模拟器 MuMu `emulator-5554`，1145x2560@480。
**⚠ 手机可能已断开，先 `adb devices` 确认；断了要请主人插线。**

**7 张带真值的 2D 棋盘截图**（都 1145x2560）：
`tools/tmp/emu/phone{1_dc,2_e2,3_db,4_ce,5_fb,6_e9,7_94}.png`
只有 phone1 的棋盘真值我读过（`BBBBBBB.. ......... .B..B.B.. B.B.B.B.B ......... ......R.. R.B.R...R .RR..RR.. ......... R.RRRRRR.`，
真网格 `x0=78 dx=123.5 y0=735 dy=118.3`）。**剩下 6 张的棋盘真值还没人逐格读过**，
可以把它们也读一遍，在 `xq-verify.js` 上全量验一遍，把准确率基线打扎实。

---

## 工作方式要求

- **全程中文白话汇报**，每完成两三步主动说一句「现在到哪一步、还剩什么、卡在哪」
- **结论必须有验证**：说「做好了」之前先给出实际跑过的检查结果
- **互不依赖的检查用 `&&` / `;` 串进同一条 `ops_bash`**（本机单次工具往返约 12 秒）
- **大回包先收窄**：列目录用 `ls | head`、看日志用 `grep -n` / `tail -50`
- **长任务分段落盘**（写进文件或 `todo_write`），上游超时会挂回合，没落盘的就丢了
- **ops_bash 里的 adb 命令尾部会挂住**（adb server 不退出），命令会被转成后台 job，记得 `job_kill`

===== 提示词正文结束 =====

---

## 引用文件清单（全部绝对路径，先照这个摸清环境）

**⭐ 首选 vendor（upstream）**
- E:\system\Desktop\xq2\vendor\jjcheat\dist\engine.js —— 247,885 字节 / 9 模块 / 23 导出，**QuickJS 就嵌这一个文件**。
  **⚠ 嵌之前必须把 `:3717` 的 `redTh: 0.012` 改成 `redTh: 0.20`**
- E:\system\Desktop\xq2\vendor\jjcheat\src\vision\recognizer.js —— 2046 行，识别器核心
- E:\system\Desktop\xq2\vendor\jjcheat\src\vision\tracker.js —— 229 行，走子追踪（三分类 diff，tol=3）
- E:\system\Desktop\xq2\vendor\jjcheat\src\vision\templates.js —— 128 行，65KB 内嵌模板
- E:\system\Desktop\xq2\vendor\jjcheat\src\cst\position.js —— 484 行，局面 + 走法生成 + Zobrist
- E:\system\Desktop\xq2\vendor\jjcheat\src\cst\eval.js —— 247 行，**局面评估（fork 删了）**
- E:\system\Desktop\xq2\vendor\jjcheat\src\cst\search.js —— 561 行，**搜索引擎（fork 删了）**
- E:\system\Desktop\xq2\vendor\jjcheat\src\cst\constants.js / notation.js —— 153 / 74 行
- E:\system\Desktop\xq2\vendor\jjcheat\tools\bundle.js —— 重新打包 dist/engine.js 用
- E:\system\Desktop\xq2\vendor\jjcheat\tools\test-bundle.js —— 自带测试

**补丁来源 vendor（fork）**
- E:\system\Desktop\xq2\vendor\oxmaner\HANDOFF.md —— 5919 字节，**先读这个**（r51–r55 在这）
- E:\system\Desktop\xq2\vendor\oxmaner\src\vision\recognizer.js —— 2627 行，**多 581 行硬化**
  （`isRiverSq` 河带 / `devL` / `face` / `alignGridToOpening` / `inkCoreR`）
- E:\system\Desktop\xq2\vendor\oxmaner\dist\engine.js —— 320,991 字节 / 7 模块 / 16 导出，
  `learnAndRefine` 的 refine 兜底逻辑在 `:5106-5210`（upstream 没有，要用就照抄这段）
- E:\system\Desktop\xq2\vendor\oxmaner\src\app\board.js —— 590 行，盘面状态 / FEN 互转
- E:\system\Desktop\xq2\vendor\oxmaner\tools\xq-verify.js —— 旧台架（配 Oxmaner）；**判对错优先用上面 `vendor\probe-*.js`**
- E:\system\Desktop\xq2\vendor\oxmaner\tools\test-enum.js —— 7/7 已验
- E:\system\Desktop\xq2\vendor\oxmaner\tools\test-enum2.js —— 13/13 已验
- E:\system\Desktop\xq2\vendor\oxmaner\tools\test-catchup.js —— 追赶 3/3 已验

**⭐ 台架（我写的，都在 vendor\ 根目录，可直接复跑）**
- E:\system\Desktop\xq2\vendor\cmp-vendors.js —— 两版四档并排对比
- E:\system\Desktop\xq2\vendor\probe-upstream-stats.js —— 逐格量 redR / redInkR / darkInkR
- E:\system\Desktop\xq2\vendor\probe-redth.js —— redTh / warmTh 阈值扫描
- E:\system\Desktop\xq2\vendor\probe-upstream-e2e.js —— **打补丁后端到端 90/90 + analyzeTop**
- E:\system\Desktop\xq2\vendor\probe-oxmaner-fair.js —— Oxmaner 的 5 种尝试（全部 illegal）
- E:\system\Desktop\xq2\vendor\probe-redr-gap.js —— 7 图 redR 双峰间隔

**测试素材**
- E:\system\Desktop\xq2\tools\tmp\emu\phone1_dc.png —— **90/90 的取证图**；真网格 x0=78 dx=123.5 y0=735 dy=118.3
- E:\system\Desktop\xq2\tools\tmp\emu\phone{1_dc,2_e2,3_db,4_ce,5_fb,6_e9,7_94}.rgba —— 7 张 RGBA 已全部生成（各 11,724,800 字节）
- E:\system\Desktop\xq2\tools\tmp\emu\phone2_e2.png / phone3_db.png / phone4_ce.png / phone5_fb.png / phone6_e9.png / phone7_94.png
  —— 另 6 张，**棋盘真值还没人逐格读过**；phone4/5/7 用 phone1 的网格时 90 格全被判有子，得各自量网格
- E:\system\Desktop\xq2\tools\tmp\emu\fail_r33.png —— 3D 透视棋盘的反面教材（看它认 3D 长什么样）

**xq2 现有代码**
- E:\system\Desktop\xq2\tools\tmp\emu\bench.py —— 7 用例回归台
- E:\system\Desktop\xq2\tools\tmp\emu\grant_overlay.py —— 开悬浮窗权限（uninstall 会抹）
- E:\system\Desktop\xq2\engine\src\main\kotlin\xq\vision\BoardVision.kt —— C 路线要修的（B 走不通才碰）
- E:\system\Desktop\xq2\app\src\main\kotlin\xq\ui\FloatPanel.kt —— 浮窗（A 方案：棋盘下方横条），要加「标定」按钮
- E:\system\Desktop\xq2\app\src\main\kotlin\xq\auto\AutoReader.kt —— 无障碍抓屏，保留

**Pikafish 保留**（真机实测完全可用，37 条 bestmove / 0 次退回自研引擎）；**B 路线下不再需要** 3.1 的计时牌/头像环判轮次（走子方永远写我方）
```
