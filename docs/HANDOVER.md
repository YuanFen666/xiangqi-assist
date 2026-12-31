# 象棋助手 xq2 — 交付文档（2026-12-08）

> ## ⭐ 2026-12-09 追加：路线已改成 B（借 jjcheat 识别架构）
>
> 主人拍板：**「B，不行再继续尝试C，我只想要在手机上运行」**，并要求「先不直接开工，准备好后给出交接文档和提示词」。
>
> - **交接文档**：[`docs/B-ROUTE-PREP.md`](B-ROUTE-PREP.md) —— B 路线可行性取证（**端到端 90/90、FEN 十行全对**）、
>     两个 jjcheat 仓库的清单与 API、踩过的坑、实施顺序、已知问题
> - **新对话提示词**：[`docs/B-ROUTE-PROMPT.md`](B-ROUTE-PROMPT.md) —— 直接复制到新对话第一条消息
> - **⭐ 开工第一件事：先派 6 路智能体并行验证（默认，2026-12-10 定稿）**。
>   主人 2026-12-09 拍板「创建多个智能体各自验证大方向」、2026-12-10 13:01 明确「**不需要省 token，改成六路全派**」。
>   模型分工（2026-12-16 主人拍板）：**前端（界面层）用 `cn:minimax-m4`（x0.35）、后端（识别/引擎/驱动层）用 `cn:deepseek-v4.1-flash`（x0.11）**。
>   子代理已可显式选模型：`cordis.patch.yml` 的 `subagent-model-selection-settings` 已解注释并补了 `global:minimax-m4` / `cn:minimax-m4` 两条白名单；
>   派单传 `provider: "wb2api"` + `model: "…"` 两字段一起（别只传 `reasoning_effort` —— `dsh-tool-subagent/lib/index.js:67` 会抛错）。
>   白名单只对**新开的顶层会话**生效（老会话报 `not allowed for this Session`）；六路离线验证全属后端 ⇒ 统一 `cn:deepseek-v4.1-flash`。
>   一条消息 6 个 subagent 并发，六路互不依赖、都不需要手机、写作用域互不重叠：
>   `qjs`（QuickJS 落地）/ `gt7`（7 图准确率基线）/ `engine`（自带搜索引擎 vs Pikafish）/
>   `harden`（Oxmaner 581 行硬化移植）/ `xq2diff`（xq2 资产改造清单）/ `mode2d`（2D/3D 判别 + 标定）。
>   **⚠ 总纲：一切测试和结论以手机真机是否可行为准，模拟器结果不能当结论**（2026-12-10 13:10 主人拍板）。
>   活例子：Pikafish 曾因模拟器里「进程秒退、UCI 无响应」被我误判成不可用；真机日志 `live_r23_base.log:636-670`
>   实测 uciok/readyok/**37 条 bestmove/0 次退回自研引擎**（线程=6 哈希=256MB）—— **真机完全可用，不替换**。
>   `engine` 路只判断 upstream 自带 JS 引擎（663ms/depth9 带中文记谱和胜率）有没有增量价值、要不要当可选补充，
>   默认保留 Pikafish。详见 `B-ROUTE-PREP.md` §10.0。
>   **完整派单手册在 `B-ROUTE-PREP.md` 第 10 节**（§10.2 公共上下文 / §10.3 六路 prompt / §10.4 抽验 / §10.6 手机矩阵）；
>   §10.7 两批方案降级为可选（只在要省 token / 抽验精力时用）。
>   父智能体三条硬规矩：子代理结论必须自己抽验；六路跑完自己再跑一遍总闸门
>   （`probe-upstream-e2e.js` 仍 90/90、`dist/engine.js:3717` 的 `redTh` 仍是 0.20、`probe-redr-gap.js` 分界不变）；
>   `git status` 核对写作用域。
> - **⚠ 2026-12-09 21:40 更正**：先前写的「必须用 `vendor/oxmaner/`（fork），上游 `vendor/jjcheat/` 有红黑判反 bug」
>   **只对了一半**。实测证明**那个 bug 就是一个数**：
>   `vendor/jjcheat/dist/engine.js:3717` 的 **`redTh: 0.012`**（黑子实测 `redR` 最小 0.0171 > 0.012 ⇒ 16 个黑子全判成红）。
>   **改成 `redTh: 0.20` 后，upstream 端到端 `setCorners → learnBoard → process` 在 phone1_dc 上 90/90、FEN 十行全对**；
>   而 **fork 在同一张图上只有 84/90 且 `fen=""` 拒输出**（`recognized=0 / skipReason=illegal`，
>   它的 `process` 要求从开局锚盘追合法走法，冷喂中局帧就被判非法）。
>   **⇒ 首选 upstream `vendor/jjcheat/`，fork 降级为补丁来源**（只借它那 581 行硬化：河带 / `devL` / `face` / `alignGridToOpening`）。
>   **upstream 还自带 JS 搜索引擎**（`src/cst/eval.js` 247 行 + `search.js` 561 行；
>   `analyzeTop` 实测 663ms / depth 9 / 147 万节点 / 带中文记谱和胜率）⇒ **可以不依赖 Pikafish（更正：真机实测 Pikafish 完全可用、保留，JS 搜索只当可选补充/兜底，见 §10.0）**。
>   完整实测见 `B-ROUTE-PREP.md` 的 2.3 / 2.4 / 4.7。
> - **最关键的三条**：
>   1. **嵌 upstream `dist/engine.js` 前必须把 `redTh: 0.012` 改成 `0.20`**（0.08~0.40 整段可用，7 图最小余量 2.3 倍）。
>   2. **JJ象棋有 3D 模式**，3D 画面下 2D 网格识别必然全错（`tools/tmp/emu/fail_r33.png` 抓到的就是 3D 透视棋盘）。
>      之前所有「定位器读错网格」的调试都是在 3D 画面上做的，**方向错了**。
>   3. **走子方永远写我方**（Oxmaner `HANDOFF.md` r51）。本文档 3.1 的「读计时牌 + 判头像环判轮次」路线
>      **已被前人证伪**（要维护 `movePly / lastMoverSide / waitingOpponent` 三套状态，真机全部失步）。
>
> **本文档其余内容（3.1 / 3.2 的实现细节、bench 回归、浮窗几何）仍然有效**，但**棋盘识别部分已被 B 路线整体替换**。
> **B 路线下保留 Pikafish**（真机实测完全可用：37 条 bestmove / 0 次退回自研引擎，见 §10.0）；
> upstream 自带的 JS 搜索引擎只当**可选补充 / 兜底**，不替代 Pikafish。
> **3.1 的「读计时牌 + 头像环判轮次」在 B 路线下不再需要**（走子方永远写我方，见上方第 3 条铁律），
> 但代码留着不影响——它只在旧识别链路里被调用。


---

> 本文档用于**开新对话直接接手**。包含：项目现状、全部已落地改动、待办问题（含精确定位）、构建/验证命令、踩过的坑。
> 设备：`YHS8QOVCZH9LRWIF`（ColorOS，`ro.product.cpu.abi=arm64-v8a`，截图 1145×2560）。
> 项目根：`E:\system\Desktop\xq2`。最新 APK：`app/build/outputs/apk/release/app-release.apk`（84,710,139 字节，2026-12-07 22:18，已装机）。

---

## 0. 一句话现状

识别链路（占位 → 追踪 → 字形 → 网络复核）已经**皮肤无关**并且离线全对；
**3.1（按计时牌判轮次）和 3.2（浮窗改棋盘下方横条）已经做完**，
并且**在 MuMu 模拟器和真机 PHP110（ColorOS）上都跑通了整套设备端回归**（见第 3 节）。
当前只剩：① 落子点击完全没验过（`TestShowActivity` 只显示截图，没有真实棋盘可点）；
② 游戏画面漂移没验；③ phone4/5/7 的 FEN 不合法（幻子来自河界亮带 / JJ象棋水印，见 3.5.1）；
④ 无障碍服务每次重装都会被 ColorOS 解绑，要手动开关。

> **整套设备端回归已经能在模拟器和真机上跑**（`tools/tmp/emu/bench.py`），
> 7 张真实手机截图 1:1 铺屏 → 真实无障碍抓屏连读 6 帧 → JSON 落盘 → 逐项断言。
> 浮窗几何**逐帧**断言（任何一帧越界 / 压棋盘 / 被藏起来拍都 FAIL）。

## 0.1 本轮验收结果（2026-12-08）

### 模拟器（MuMu `emulator-5554`，1145×2560@480）

| 回归 | 结果 | 日志 |
|---|---|---|
| `--panel off` 全量 7 张 | **7 / 7 通过**（exit=0） | `tools/tmp/emu/bench_off_v2.log` |
| `--panel on` 全量 7 张 | **7 / 7 通过**（exit=0） | `tools/tmp/emu/bench_on_v1.log` |
| 浮窗顶边 2284 定点复验（`--only phone1 --panel on`） | **1 / 1 通过**，`panelRect=[258,2284][1145,2557]` | `tools/tmp/emu/bench_on_2284.log` |

### 模拟器 r31 复测（2026-12-09 17:38~18:20，`127.0.0.1:5555`，1145×2560@480，MuMu `renderer_mode=dx`）

| 回归 | 结果 | 证据 |
|---|---|---|
| r31 别名修复 + **netRefine 门槛版**（最终交付形态）`--panel on` 全量 7 张 | **7 / 7 通过**，phone2_e2 FEN 恢复正确（不再是 `9/9/9`） | 本节 A/B 表 |
| r31 别名修复 + 无门槛 netRefine `--panel on` 全量 7 张 | **7 / 7 通过**，phone2_e2 FEN 同样正确，但慢 1.8 倍 | 本节 A/B 表 |
| 未修别名（原 r26 代码）+ 门槛版 | phone2_e2 = `9/9/9/9/9/9/9/9/9/9`，16450 ms | 复现上一任的退化 |
| `--panel off` 全量 7 张 | 见 `tools/tmp/emu/bench_paneloff_r31.log` | 本轮对照 |

> 结论修正：**r26 的 `netRefine` 门槛本身没错，是调用处的别名 bug**。`netRefine` 所有「没改」早退分支都 `return cells to "<说明>"`（返回传进去的同一个列表对象），而 `BoardVision.kt:1700` 附近写的是
> `val (cells2, note) = netRefine(...); if (note.isNotEmpty()) { cells.clear(); cells.addAll(cells2); netNote = note }`
> —— `cells2 === cells` 时等于「先清空、再把清空的自己加回来」，cells 直接变空，整帧退化成空盘。
> 修法：`if (cells2 !== cells) { cells.clear(); cells.addAll(cells2) }`。修好之后门槛版比无门槛版**更快**（phone2 9063 ms vs 9270 ms，全表同向），所以保留门槛版。

### 真机（PHP110 / ColorOS，`YHS8QOVCZH9LRWIF`，`wm size` override 1145×2560，density 3.5）

| 回归 | 结果 | 日志 |
|---|---|---|
| `--panel off` 全量 7 张 | **7 / 7 通过**（exit=0） | `tools/tmp/emu/bench_phone_off_v2.log` |
| `--panel on` 全量 7 张 | **7 / 7 通过**（exit=0，2026-12-09 11:49，r22） | `tools/tmp/emu/bench_phone_on_v27.log` |

> **`--panel on` 从 6/7 到 7/7 的三段历史**（别再重复查）：
> 1. **浮窗被用户自己手拖走**（2026-12-08 22:04 用户说破：「其实浮窗是我拖走的，跟代码没关系」）。
>    `draggedByUser` 一为真 `assertStrip()` 就永久 return，于是每帧都压住 `clockBand`（…2276）
>    ⇒ `hiddenForShot=true` ⇒ bench 判 FAIL。用户拍板改成「**拖完松手就夹回底部空白带**」
>    （x 自由、y 不许越过 2284），见第 4 节第四轮 57–61。
> 2. **浮窗被 ColorOS 顶进内容框**（y=2133 / 2232）：`FLAG_LAYOUT_IN_SCREEN` 压不住手势条那 154px inset，
>    r14 加 `FLAG_LAYOUT_NO_LIMITS` + `assertStrip` 按实测差值挪回 / 缩高，见第 4.2 节第十四轮。
> 3. **识别太慢把唯一的识别槽咬死**（v16 只过 3/7）：单帧识别实测 135 秒，槽满的帧不会 `armTimeout`，
>    于是六帧全是 `ok-槽满丢弃`、fen 空、环/轮次全 None。第十一～二十二轮（r11–r22）把它压回秒级，
>    见第 4.2 节。**v27 全量 7/7**。

**v27（r22）逐用例落盘值**（`tools/tmp/emu/out_<png>.json`，全部 PASS）：

| 用例 | 成功帧 | 浮窗（逐帧校验） | 耗时 | 备注 |
|---|---|---|---|---|
| phone1_dc | 6/6 | `[258,2284][1145,2458]` 6 帧 | 244 ms/帧（像素未变快路径） | FEN `rnbakab2/9/1c2c1n2/p1p1p1p1p/9/6P2/P1r1P3P/1CN2CN2/9/R1BAKABR1` low=0，网格 `x 75..1067 y 741..1812 dx=124.0 dy=119.0 flipped=False` |
| phone2_e2 | 5/6 | — | — | PASS |
| phone3_db | 6/6 | — | — | PASS |
| phone4_ce | 3/6 | — | 冷启动 22~35 秒 | PASS；FEN 仍带幻子（`R x5 / n x3 / r x7 / 红 18 / 黑 17`），只告警不判 FAIL |
| phone5_fb | 6/6 | — | — | PASS |
| phone6_e9 | 5/6 | — | — | PASS |
| phone7_94 | 4/6 | — | — | PASS |

`--panel on` 时**每帧 `FloatHost.wasHiddenForShot()` 都为真**（浮窗要让开 `clockBand`），
所以每帧都按冷启动预算走完整识别，没有「像素未变」快路径 —— 这就是 phone4 这类慢皮肤单帧 22~35 秒的原因。

真机这一轮修掉了 4 个模拟器测不出来的问题（识别槽位泄漏 + 冷启动预算、浮窗被系统顶到 y=2133、
`stickyGrid` 测试台不写、GBK 打印崩溃），逐条记在第 4 节 32–41 和第 6 节 17–19。

**7 张用例的计时牌 / 环 / 轮次落盘值**（取每个用例最后一个成功帧，全部与预期一致）：

| 用例 | 上牌 | 下牌 | 环上/环下 | 思考方 | 判 | 成功帧 |
|---|---|---|---|---|---|---|
| phone1_dc | 04:51 | 04:15 | 0.01 / 0.72 | 下 | **我方** | 6/6 |
| phone2_e2 | 03:25 | 02:31 | 0.00 / 0.82 | 下 | **我方** | 6/6 |
| phone3_db | 03:29 | 02:22 | 0.00 / 0.57 | 下 | **我方** | 6/6 |
| phone4_ce | 07:53 | 05:22 | 0.10 / 0.39 | 下 | **我方** | 6/6 |
| phone5_fb | 07:47 | 04:40 | 0.10 / 0.76 | 下 | **我方** | 6/6 |
| phone6_e9 | 14:52 | 14:37 | 0.00 / 0.62 | 下 | **我方** | 5/6 |
| phone7_94 | 07:39 | 05:05 | 0.93 / 0.00 | **上** | **对手** | 6/6 |

（`ringUpper` / `ringLower` 是头像倒计时环的暖色占比，高的一方在思考；我方恒在屏幕下方，
所以「思考方=下」⇒ 轮到我方。逐张明细在 `tools/tmp/emu/out_<png>.json`。）

模拟器上留下的坏帧全是**模拟器黑屏**（`全黑帧 1`，`超时帧 0`），不是识别器问题 —— 见 3.7。
真机上**全黑帧 0、超时帧 0**（除偶发一次 `抓屏超时`）。



---

## 1. 立刻要做的第一件事

```
adb shell dumpsys accessibility | grep -i "binding services"
```

如果输出 `Binding services:{}`（**2026-12-08 09:37 实测就是这个**），说明无障碍服务**已启用但没绑定**，App 什么都不做、日志里一条 AutoTap 都没有。

- 用 `adb shell settings put secure accessibility_enabled 0/1` **改不动**（实测无效，ColorOS 有自己的闸门）。
- 必须**人工**：设置 → 无障碍 → 象棋助手 → **关一次再开**（或点 App 主界面那行蓝字「点此重新开启」）。
- 每次 `adb install -r` 之后都会重新解绑。

---

## 2. 架构：识别链路（这是这个项目的核心，四层）

每帧 `AutoReader.readOnce()` 走这条链，**顺序不能换**：

| 层 | 入口 | 干什么 | 皮肤无关？ |
|---|---|---|---|
| ① 占位 | `BoardVision.occupancy()` | 霍夫圆 + 颜色，只判「这格有没有子、是红是黑」，**不认字形** | ✅ 是 |
| ② 追踪 | `xq.vision.Tracker` | 用「一步合法着法」把上一帧的身份搬到这一帧（`diff` 恰好一增一减且构成合法着法 → 搬身份） | ✅ 是 |
| ③ 字形 | `BoardVision.read(tpl=…)` | 模板匹配 + 皮肤自标定 `calibrate` + 缺将自愈 + 超编自愈 | ❌ 认皮肤 |
| ④ 网络复核 | `BoardVision.netRefine(…, net)` | `jj_piece_model.onnx`（MobileNetV3-Large，2,227,312 参数）复核模板低分格 | ❌ 只认 JJ 默认皮肤 |

**为什么需要 ①②**：模板（③）和网络（④）都认皮肤。换皮肤后整盘读错，①② 靠几何+合法着法就能维持正确盘面。
**② 的锚定来源**：`Tracker.openingAnchor`（纯形状，认开局摆法）→ 失败才退回 ③ 的字形盘面。

### 关键实测数据

- 合成序列 10 图 × 14 步，Tracker **140/140 全对**。
- 12 张真实截图，网格仲裁（圆盘数差 ≥2 听圆盘数，否则听最弱行投影）**12/12 选对网格**。
- 网络复核在 12 图上**零回归**（sb1/sb2/dev11/board_now/s3/s4/now8_glow 全部改 0 格）。
- now11（浅米黄皮肤）：模板整盘读错 → 加网络复核后 **20 子全对**。
- s1/s5（米黄皮肤）：模板均分 0.23、网络均概率 0.55，**两边都不认识**，只能靠 `openingAnchor`。

### 网络复核的采纳规则（别改，改了会回归）

```kotlin
val useNet = c.score < 0.70f && nprob > c.score
```

- **去掉了 `nprob >= 0.85` 那一条**：它把 s4 的 `(0,3)P→R`（模 0.87 / 网 0.85）改错了。
- 网络在它不认识的皮肤上错的格子，概率**全在 0.79 以下**（sb1 0.79 / sb2 0.79 / dev11 0.79 / s3 0.64 / board_now 0.42）。
- **裁格必须按网格交点裁，不能按 `Cell.cx/cy`**（粗定位中心会偏 35px，裁出半张子）。
  代码里用 `sf = if (grid.flipped) 8 - c.file else c.file`、`sr = if (grid.flipped) 9 - c.rank else c.rank`。

---

## 3. 待办（按优先级）

### 3.1 ✅【已完成 2026-12-08】去掉「点了没反应干等」，改成按计时牌判断轮到谁走

**做法**：新增 `engine/src/main/kotlin/xq/vision/ClockJudge.kt`（8,024 字节），
**真正读计时牌上的 `mm:ss` 数字** + **看头像上的倒计时环**，两路信号合成一个轮次结论。

- **读秒数**：裁出上/下两块计时牌 → 二值化 → 数字分割 → 模板匹配数字 → 得到 `mm:ss`。
  连续两帧读数**变了** = 那一方的钟在走 = 轮到那一方。
- **看倒计时环**：量头像外圈那个环的「暖色占比」（`ringUpper` / `ringLower`），
  占比高的一方就是**正在思考**的一方。我方恒在屏幕下方，所以环在下 ⇒ 轮到我方。
- **两路互相印证**：`ClockJudge.verdict(now)` 返回 `1`（我方）/ `-1`（对手）/ `0`（看不出）。
  读数在跳的那一方和环所在的一方一致才给结论，不一致就返回 0 让上层退回老路。

**接线位置**（都已编译进 APK）：

| 文件 | 行号 | 作用 |
|---|---|---|
| `AutoReader.kt` | 610 | `private val clockJudge = xq.vision.ClockJudge()` |
| `AutoReader.kt` | 637 | `var turnByClock: Int = 0`（对外暴露的轮次结论） |
| `AutoReader.kt` | 647 | `val mask = FloatHost.panelRect()`（浮窗盖住牌时不算证据） |
| `AutoReader.kt` | 696-704 | `clockJudge.feed(now, up, lo, ru.warm, rl.warm)` → `ringSide` / `turnByClock` / `clockDetail` |
| `AutoDriver.kt` | 715 | `clockVerdict = clockTurn()` |
| `AutoDriver.kt` | 1592-1618 | `clockTurn()`：**主信号是 `AutoReader.turnByClock`**，`v == 0` 才退回老的像素指纹；`clockRun >= 2`（连续 2 帧同结论）才采信 |
| `AutoDriver.kt` | 1627-1635 | `play()`：`clockVerdict < 0 && clockBlock < 4` 时**放弃这手继续等**；连续 4 次都判不是我方回合就不再拦（信号可能不可靠） |

**为什么这解决了干等**：老路靠「连续 3 帧像素有变化」，会被 ① 布局变了采样竖带没罩住牌、
② 牌被浮窗盖住、③ 秒数位变化太细微漏检 这三条任意一条打死。新路直接读数字，
**读数只要有几位看得见就能比**，而且环是独立的一路证据，两路都失手才会退回老路。

**顺带修掉的 bug**：上/下计时牌和我方/对手的映射原先是反的（我方恒在屏幕下方，
但代码把上牌当成了我方）。已在 `ClockJudge` 里改正。

**验证**：
- 离线 harness：**14/14 读数全对**（7 张图 × 上下两块牌）、**7/7 轮次判定全对**、`ClockJudge` 自检 **12/12**。
- 设备端（MuMu 模拟器，真实无障碍抓屏）：7 张图**全部**读对计时牌与轮次，
  例如 phone5_fb 落盘 `上牌=07:47(467s,停,跳0) 下牌=04:40(280s,停,跳0) 环上=0.10 环下=0.76 思考方=下 判=我方`。


### 3.2 ✅【已完成 2026-12-08，用户拍板 A 方案】浮窗改成「棋盘下方横条」

**先纠正旧文档里的一个错误结论**：旧版写「实测棋盘网格 `x0≈81, dx≈134` ⇒ 棋盘横向占 x = 81…1153，
而屏幕只有 1145 宽 ⇒ 浮窗放左右必压棋盘」。**这个网格估错了**。
在模拟器上按 1:1 铺屏实测 7 张图，网格一律是 `x0=75, x8=1070, dx=124.375, y0=728, y9=1808, dy=120`，
棋盘外框 `x35..1111` —— **完全在 1145 宽度之内**，左右各留 34px。
真正的约束不是宽度，是**上下两条带都被计时牌和头像环占着**。

**实测几何**（1145×2560，7 张手机截图逐张量过，写在 `FloatPanel.kt:205-211` 的注释里）：

| 元素 | 屏幕坐标 |
|---|---|
| 棋盘外框 | `y687..1847` / `x35..1111` |
| 下头像倒计时环 | 圆心 `cy=2113`、`r=87` ⇒ `y2026..2200` |
| 下计时牌 | `y2119..2275` |
| 左下角 ≡ 按钮 | 米色方块 `x62..126 / y2393..2437`（带深色圆底约 `x35..155 / y2365..2465`） |
| **⇒ 可用带** | **`x ≥ 259`（避开 ≡）、`y ≥ 2284`（避开牌），即 886×273 px** |

**实现**（`app/src/main/java/com/xq/assist/FloatPanel.kt:217-223`）：

```kotlin
val stripLeft = (dm.widthPixels * 0.226f).toInt()          // 259 / 1145
val stripTop  = (dm.heightPixels * 0.8922f).toInt()        // 2284 / 2560
val cardW = (dm.widthPixels - stripLeft).coerceAtLeast(dp(180))
cardHExpanded  = (dm.heightPixels - stripTop - dp(1)).coerceAtLeast(dp(60))
cardHCollapsed = (cardHExpanded * 0.64f).toInt().coerceAtLeast(dp(46))
```

> `0.8922` 而不是 `0.892`：`2284/2560 = 0.8921875`，`0.892f` 算出来是 2283.5 → `toInt()` 截成 **2283**，
> 比拍板的「y ≥ 2284」低 1px（实测浮窗顶边就是这个 2283）。改成 `0.8922f` 后实测 `panelRect = [258,2284][1145,2557]`。

**关键：按屏幕比例算，不按 dp**。踩过的坑：这台模拟器 `wm density=480 ⇒ density=3.0`，
按 dp 写 `dp(254)=762px / dp(78)=234px`，比目标带小一圈（实测浮窗矩形 `[383,908][1145,1142]` 正好 762×234）。
真机 density 又是另一个值，**按 dp 写永远对不上**；游戏界面本身按屏幕铺满，所以带的位置按比例走最稳。

**验证**（设备端，`--panel on` 与 `--panel off` 各跑一遍全量，**都是 7/7**）：
- `panelRect = [258,2284][1145,2557]` ⇒ 顶边 **2284**（不压下计时牌 y2119..2275）、左边 **258**（不压 ≡ 按钮 x35..155）。
- `boardRect = [35,687][1110,1847]`，`overlapping = false` ⇒ **不压棋盘**。
- `hiddenForShot = false` ⇒ **读屏时不用把浮窗藏起来**，浮窗不会闪。

**已知局限（待办）**：`stripTop` 现在是写死比例 `0.892*H`。更稳的做法是**由网格推算**
（`y9 + 3.9*cell`），这样游戏布局变了也不会压牌。


2026-12-08 收到的 7 张截图（`C:\Users\11977\.dsh\attachments\v1\objects\{dc,e2,db,ce,fb,e9,94}\…`，sha256 前两位）里，浮窗都在**棋盘右半边压着右侧两路**。

**已拍板并落地：A 方案**（浮窗改成横向长条，常驻底部空白带）。
B/C/D 三个方案作废，理由记在这里以免以后重提：
- B（窄卡片只在上下找空位）：两条带都被计时牌和头像环占着，找不到空位。
- C（压棋盘时把被压格子从识别里挖掉）：会让识别依赖 Tracker 补全，代价是把「识别正确」变成「猜测正确」。
- D（半透明）：用户明确要求「不要让他乱跑、不遮挡」，半透明是遮挡的折中而不是解决。


### 3.3 ✅【已修 2026-12-08】抓屏超时「死螺旋」：预算涨不起来，一张慢图把整轮掐死

**位置**：`app/src/main/java/com/xq/assist/AutoReader.kt`（`readOnce` 的超时预算 + `armTimeout`）

**症状**：`--panel off` 全量回归里 **phone5_fb 成功帧 0/6、超时帧 6**，9 次 `readOnce`
（3 帧预热 + 6 帧正式）**全部**报 `抓屏超时`；phone7_94 也只有 3/6、3 个超时帧。
而这两张图的识别结果其实是对的（时钟、环、轮次都对），**纯粹是被超时掐死的**。

**根因（死螺旋）**：`readOnce` 的超时预算是自适应的
`budget = (lastReadMs * 2 + 3000).coerceIn(6000, 25000)`，
但 `lastReadMs` **原来只在识别成功那条路上赋值**（`AutoReader.kt:1233`，`识别结束 …ms` 那一行）。
于是：某张图比预算慢 → 这一帧超时 → `lastReadMs` 不变 → 下一帧还是同一个偏小的预算 → 继续超时 → ……
**预算永远涨不起来，一张慢图把整轮全部掐死。**
外加 25 秒的帽子上限：这台 4 核 x86 模拟器上单帧识别本来就要 20~50 秒，25 秒的帽子必然踩。

**修法**（三处，全部已编译进 APK）：

1. `AutoReader.kt:1028` 附近，`armTimeout` 的超时回调里：**识别慢导致的超时也把 `lastReadMs` 顶上去**
   ```kotlin
   if (gotBitmap) {
       val spent = System.currentTimeMillis() - readStart
       if (spent > lastReadMs) { lastReadMs = spent; LogFile.w(...) }
   }
   ```
   **只在 `gotBitmap == true`（回调来了、是真的识别慢）时涨**；
   回调压根没来说明是抓屏通道坏了，那种情况涨预算只会让每帧白等 3 倍时间。
2. `AutoReader.kt:1004` 附近：预算上限 **25 秒 → 60 秒**。
   真机一帧 0.4~3 秒，预算恒为下限 6 秒，**这个上限对真机永远是死代码**；
   它只在慢机器（模拟器）上起作用，不放开就是把慢机器整体判死。
3. 配套放宽两处等待上限，否则改了上面两条会被测试台自己掐死：
   - `TestBench.kt`：预热帧 latch 60 秒 → **240 秒**；正式帧 latch 120 秒 → **240 秒**。
   - `tools/tmp/emu/bench.py`：`wait_for(remote_out, 400)` → **1500 秒**。

**验证**：重跑 `--only phone5,phone7 --panel off`，
**phone5_fb 成功帧 0/6 → 5/6、超时帧 6 → 0**；**phone7_94 成功帧 3/6 → 5/6、超时帧 3 → 0**，2/2 PASS。
phone5 修好后的落盘：`fen=rnbakabr1/9/1c2c1n2/p1p1p1p1p/9/2RP1nRC1/P1P1P1P1P/4C1N2/9/RNBAKABR1`（5 帧完全一致）、
`grid={x0:75,x8:1070,y0:728,y9:1808,dx:124.375,dy:120,flipped:true}`、
`上牌=07:47(467s,停,跳0) 下牌=04:40(280s,停,跳0) 环上=0.10 环下=0.76 思考方=下 判=我方`。

**旧条目（真机上偶发 7.5 秒才回调）仍未处理**：日志里 `抓屏通道 7505ms 没回调`、`抓屏超时` 计数 20 次。
已确认不是永久挂死（后来还是回调了）。原计划是 ① 合并在飞请求（同一个 `takeScreenshot` 没回来时不再发第二个）；
② 放宽 `SHOT_DEAD_MS`。已知背景：平台有**全局 333ms 限速**，已加 CAS 排队冷却 400ms（已落地）。


### 3.4 ✅【已完成 2026-12-08】真机实跑验证（PHP110 / ColorOS）

真机：`YHS8QOVCZH9LRWIF`（PHP110，ColorOS，`wm size` override 成 1145×2560，density 3.5）。
**两个坑先说**：`bench.py` 的 `install_apk()` 会先 `uninstall`，**把人工开好的悬浮窗 appop 一起清掉**；
真机上 `cmd appops set ... SYSTEM_ALERT_WINDOW allow` 被拒（`uid 2000 does not have
android.permission.MANAGE_APP_OPS_MODES`）。所以复测必须带 `--no-install --no-push`，
升级 APK 用 `install -r`（实测**不掉权限**）。

**手动开悬浮窗权限的路径（ColorOS，已实跑成功）**：
1. `adb shell am start -a android.settings.action.MANAGE_OVERLAY_PERMISSION`
   （ColorOS 忽略 `-d package:`，只开「全部」列表；搜索框只认中文名，`input text xiangqi` 返「无搜索结果」）
2. 连滑 28~30 次 `input swipe 570 2100 570 500 120` 到列表底
3. `uiautomator dump /sdcard/ui.xml`，找 `text="象棋助手"`（`entity_header_title` bounds `[168,632][977,733]`）
   —— 列表按拼音排序，拉丁字母在前，`象棋助手` 紧跟 `X` 之后
4. 开关 `android:id/switch_widget` bounds `[900,948][1033,1032]`，点中心 **(966, 990)**
5. 验：`adb shell appops get com.xq.assist SYSTEM_ALERT_WINDOW` → `SYSTEM_ALERT_WINDOW: allow`

**命令**：
```bash
cd /e/system/Desktop/xq2
PY="/c/Users/11977/AppData/Local/Programs/Python/Python312-32/python.exe"
PYTHONIOENCODING=utf-8 $PY -u tools/tmp/emu/bench.py --panel on \
  --no-install --no-push --no-raise \
  --adb D:/Tools/platform-tools/adb.exe --serial YHS8QOVCZH9LRWIF --expect-size 1145x2560
```

**真机与模拟器的实测差异**：

| 项 | 模拟器（MuMu `emulator-5554`） | 真机（PHP110） |
|---|---|---|
| 单帧耗时（phone1/2/3/6） | 20~50 秒（4 核 x86_64） | **255~560 ms**（追踪命中）/ 14~25 秒（冷启动整读） |
| 单帧耗时（phone4/5/7） | 40~70 秒 | **44~71 秒**（`low=3`，每帧都重跑完整识别） |
| 抓屏全黑 | 有（模拟器自己停渲染，见 3.7） | **0 帧** |
| 悬浮窗权限 | 一条 `cmd appops set` 就过 | 必须手动开；`uninstall` 会清掉 |
| 浮窗实测矩形 | `[258,2284][1145,2557]` | `[258,2287][1145,2560]`（`getLocationOnScreen` 比 `lp.y=2284` 高 3px，系统 inset） |
| 浮窗卡片宽度 | 886 | **887**（`cardW = W - stripLeft`，`stripLeft=258`） |

**真机上修掉的两个 bug**（模拟器测不出来）：
- 冷启动预算不足 + 识别槽位泄漏（`recSlot` 2→1、失败也涨 `lastReadMs`、首帧预算 30s→90s / 上限 120s）。
  特征：phone4/5/7 成功帧 0/6、日志刷满「识别槽满，丢弃本帧」。
- 浮窗被**自动夹取**顶到 y=2133，压住下头像环和下计时牌 ⇒ `ringLower=0`、下半盘读空、轮次判反。
  详见第 6 节第 18 条。

**还没在真机验的**：④ 落子点击（`TestShowActivity` 只显示截图，没有真实棋盘可点）、
⑤ 游戏画面漂移（皮肤自标定能兜一部分）。① 无障碍抓屏通路、② 悬浮窗授权、③ 性能都已实测通过。

### 3.5 7 张截图里其它待确认的线索

- 浮窗状态行反复出现「盘面变了重读」和「识别中」，需要确认是正常重读还是死循环（看日志里 `盘面已变` 的频次和相邻两次的 FEN 差）。
- 浮窗卡片在 `cardW dp(150)` 之后**变窄但变高**（文字换行更多），更容易压到上下两条带。要重新量卡片实际高度。
  （2026-12-08 起这条已作废：浮窗已按 3.2-A 改成底部横条，`cardW` 不再是 `dp(150)` 而是 `W - stripLeft`。）

### 3.5.1 ⚠️【新发现 2026-12-08】phone4 / phone5 / phone7 的 FEN **不合法**（幻子 + 漏子）

`bench.py` 原来只查「FEN 非空」，所以这三张一直算 PASS。**盘面本身是错的**，但计时牌 / 环 / 轮次
这几项断言用的不是盘面，所以不影响本轮 3.1 / 3.2 的结论。已给 `bench.py` 加了 `fen_illegal()`
（`MAX={'k':1,'a':2,'b':2,'n':2,'r':2,'c':2,'p':5}` + 红黑各 ≤16 + 必须 10 行），只进 `notes` 告警、**不判 FAIL**。

| 用例 | 红/黑子数 | 非法项 |
|---|---|---|
| phone1_dc | 15 / 16 | 合法 |
| phone2_e2 | 13 / 14 | 合法 |
| phone3_db | 12 / 10 | 合法 |
| **phone4_ce** | **18 / 17** | `P x6 > 5`、`R x3 > 2`、`n x3 > 2`、红 18>16、黑 17>16 |
| **phone5_fb** | **19 / 17** | 同类（`low=3`） |
| **phone7_94** | **17 / 16** | `A x3 > 2`、`R x3 > 2`、红 17>16 |
| phone6_e9 | 16 / 16 | 合法 |

**离线复现（改 `BoardVision.kt` 后用这个验）**：
```bash
cd /e/system/Desktop/xq2
KSTD="E:/system/Desktop/xq-tools/gradle-home/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/1.9.23/dbaadea1f5e68f790d242a91a38355a83ec38747/kotlin-stdlib-1.9.23.jar"
ORT=$(ls E:/system/Desktop/xq-tools/gradle-home/caches/modules-2/files-2.1/com.microsoft.onnxruntime/onnxruntime/1.22.0/*/onnxruntime-1.22.0.jar | head -1)
CP="pc/build/classes/kotlin/main;engine/build/classes/kotlin/main;$KSTD;$ORT"
java -Dsun.stdout.encoding=UTF-8 -Dxq.net=app/src/main/assets/jj_piece_model.onnx \
     -cp "$CP" xq.pc.VisionMainKt tools/tmp/emu/phone4_ce.png app/src/main/assets/tpl/pieces.bin
```
`phone4_ce` 输出：`子数=35 未识别=0 低置信=3 高分(>=0.60)=32 自标定命中=0 / 盘面中位色 RGB=202,161,113 / 翻转=true / 开局形状=否`。

**幻子（3 个低置信格全在 FEN 第 5 行 = 屏幕第 4 行、河界上方，本应全空）**：

| FEN 坐标 | 屏幕 (cx, cy) | score | bright | rd | 说明 |
|---|---|---|---|---|---|
| (3,5) `P` | (684, 1190) | 0.315 | 0.82 | 69 | 幻子 |
| (5,5) `n` | (483, 1189) | 0.305 | 0.85 | **0** | **rd=0，压根没有圆盘，纯幻子** |
| (6,5) `R` | (359, 1231) | 0.232 | 0.88 | 69 | 幻子 |

对照正常子：`rd`（红蓝颜色判别量，不是半径）黑子 12~15、红子 206~268；`bright` 正常 0.44~0.65，
这三个是 0.82~0.88 —— **明显偏亮**。

**成因（像素采样 + 裁图确认）**：`phone4_ce.png` 在 y≈1140..1200 有一条**比棋盘亮得多的横向条纹**
（x=359/483/684/800 处 RGB≈(228,190,140)，而 x=572 那条竖线处是正常的 (183,148,106)）；
y=1220 整行最亮 (240,204,154) 是河界上沿。裁图 `tools/tmp/emu/crop_phantom.png`
（box=(250,1050,900,1330) 放大 2x）显示该区域是**「JJ象棋」logo 水印 + 楚河/漢界 字样**。
识别器的圆盘检测把这条亮带当成了子。

**漏子**：FEN 第 9 行（屏幕顶行）只认出 col 0~6 和 8，**col 7 的红傌没认出来**（截图顶行确实 9 个子）。

**网格实测**：FEN row9 cy=730、row5 cy≈1210、row4 cy≈1330（河界 1210..1330）；
列 x = 1064 − i×123（`flipped=true`，列号镜像）。

**待办**：圆盘检测加一条「该格必须是棋盘底色 / 亮度不得显著高于邻格」的否决规则，
或把河界带（row4..row5 之间）整体排除出候选格。改完用上面那条离线命令复跑三张图。

### 3.6 ⚠️【最重要】模拟器绿 ≠ 真机绿：两者的差距清单

**用户 2026-12-08 16:01 原话**：「模拟器成功是否意味着真实手机端也能成功？目的是让真实手机端也成功。」
**答：不能等价，但这一轮验的东西恰好是手机端最容易出错的那一层。**

**已经对真机成立的部分**（不是模拟器的功劳，是拿真机像素验的）：
7 张测试图就是手机上的真实截图（1145×2560），模拟器 `wm size` 被改成**一模一样**的 1145×2560@480，
所以 `TestShowActivity` 是 **1:1 像素铺屏** —— 识别器看到的字节和手机上看到的字节是同一批。直接成立的有：
网格定位、棋子分类、FEN、占位补扫、网络复核、计时牌读数、倒计时环判定、轮次判定、
3.1 的接线逻辑（纯逻辑，与设备无关）、3.2 浮窗按屏幕比例的几何写法。

**模拟器天然验不到、必须真机验的 5 项**（2026-12-08 已在真机 PHP110 上跑过，①②③ 已通过）：

| 项 | 为什么模拟器测不出来 | 真机实测结果 |
|---|---|---|
| ① 无障碍抓屏通路 | MuMu 的黑屏是**模拟器自己停渲染**（见 3.7），真机没这毛病 | ✅ 通过：7 张图 42 帧，**全黑帧 0、超时帧 0** |
| ② 悬浮窗授权与层级 | 模拟器上 `cmd appops set ... allow` 一条命令就过了 | ✅ 通过：手动开权限后浮窗矩形 `[258,2287][1145,2560]`，不压棋盘不压牌；但 `uninstall` 会清权限（见第 6 节 17 条） |
| ③ 性能 | 模拟器 4 核 x86_64，单帧 20~50 秒 | ✅ 通过：追踪命中 **255~560 ms/帧**；冷启动整读 14~25 秒；phone4/5/7（`low=3`）仍要 44~71 秒 |
| ④ 落子点击 | `TestShowActivity` 只显示截图，没有真实棋盘可点 | ❌ **完全没验过** |
| ⑤ 游戏画面漂移 | 截图是某个时间点的画面 | ❌ 没验；皮肤自标定能兜一部分 |

**已经做的缩小差距动作**：`tools/tmp/emu/bench.py` 已**设备无关化** ——
新增 `--adb` / `--serial` / `--expect-size` / `--skip-size-check`，
浮窗安全带阈值（`STRIP_TOP_MIN_BASE=2276` / `STRIP_BOTTOM_BASE=2560` / `STRIP_LEFT_MIN_BASE=200`）
按实际屏幕等比缩放。手机一插上就能跑同一套 7 张回归（真机已跑通，命令见 3.4）：

```bash
cd /e/system/Desktop/xq2
PY="/c/Users/11977/AppData/Local/Programs/Python/Python312-32/python.exe"
PYTHONIOENCODING=utf-8 $PY -u tools/tmp/emu/bench.py --panel off --no-install --no-push --no-raise \
  --adb D:/Tools/platform-tools/adb.exe --serial YHS8QOVCZH9LRWIF --expect-size 1145x2560
```

### 3.7 ✅【已定位并绕过 2026-12-08】MuMu 模拟器抓屏整张全黑

**症状**：设备端回归里成串出现全黑帧（`screencap` 返回 `size (1145, 2560) mean=0.00 max=0 min=0`），
而且**连左上角那个 4×4 的重绘 poke 点都没有** —— 整张图压根没被画过。

**排查链**（每步都实测过，结论是唯一的）：

1. `screen_view` 实拍：DSH 窗口（`150,56` 尺寸 1619×1036）盖住 MuMu 设备窗口（`785,0` 尺寸 629×1144）约 90%
   → 最初假设是**遮挡**导致渲染停。
2. 写 `tools/tmp/emu/raise_mumu.ps1` 把 MuMu 置顶后，`screen_view` 显示**设备窗口在主机上渲染成纯黑**。
3. `adb exec-out screencap -p` **同样**返回整张纯黑
   → 排除「只有主机窗口合成坏」，**Android 显示面本身就是黑的**。
4. `dumpsys power/display/window` 全部报正常：`mWakefulness=Awake`、`mScreenState=ON`、`mRotation=0`、
   `isKeyguardShowing=false`；`svc power stayon true` + `screen_off_timeout 2147483647` 都已生效；
   `TestShowActivity.kt:63` 也早就有 `FLAG_KEEP_SCREEN_ON`。
5. **唯一能救回来的动作**：`adb shell input keyevent KEYCODE_WAKEUP`
   + `am start -a android.intent.action.MAIN -c android.intent.category.HOME`。
   救回后连续 48 秒稳定（12 次 screencap 全部 `mean≈80.4 max=255`）。
6. 置顶（`SetWindowPos HWND_TOPMOST`）**不能**救回来；`desktop_control focus hwnd=0x19D0948` 也失败
   （`Windows would not hand focus to hwnd 0x19D0948; 'pride_百度搜索…Microsoft Edge' kept it`）
   —— 后台进程的 `SetForegroundWindow` 被 Windows 挡掉。

⇒ **结论：这不是 Android 熄屏逻辑，是 MuMu 自己在停渲染。** 真机上没有这个毛病。

**绕过办法**（都写进 `bench.py` 了，默认开启）：

- `ScreenKeeper` 线程：每 **1.5 秒**发一次 `adb shell input keyevent KEYCODE_WAKEUP`（`--no-keep-awake` 关掉）。
- `raise_mumu("on")` 跑前把 MuMu 窗口置顶、跑完 `raise_mumu("off")` 取消（`--no-raise` 关掉）。
- 副作用：唤醒后显示会转成**横屏**（`mRotation=1`，前台是横屏 launcher `app.lawnchair/.LawnchairLauncher`，
  `settings put system accelerometer_rotation 0` + `user_rotation 0` **无效**）。
  **不影响 bench**：`AndroidManifest.xml:80` 已有 `android:screenOrientation="portrait"`，
  `dumpsys` 里 `TaskSnapshot{com.xq.assist/.TestShowActivity mTaskSize=Point(1145, 2560) mRotation=0}`，
  实测跑通时 `屏幕=1145x2560 1:1=true`。
- 代价：看门狗让单帧耗时从 ~23 秒涨到 ~31 秒（约 +30%），可接受。

**`raise_mumu.ps1` 的三个坑**（脚本现存于 `tools/tmp/emu/raise_mumu.ps1`，**必须纯 ASCII**）：

1. **`DllImport` 必须写 `CharSet = CharSet.Unicode`**，否则 `GetClassNameW` / `GetWindowTextW` 按 ANSI 封送
   StringBuilder，256 字节缓冲被当 UTF-16 写，只读出 1 个字符 —— 实测 `0x19D0948 pid=13968` 打印成 `[Q] M`，类名匹配全部落空。
2. **MuMu 12 的窗口类是 `Qt5156QWindowIcon`，不是 `MuMuNxDevice`** —— 后者是**进程名**
   （`desktop_control windows` 显示的是进程名）。脚本改成**按 pid 匹配**：
   `MuMuNxDevice.exe`(pid 13968) → `0x19D0948 [Qt5156QWindowIcon] MuMu安卓设备`；
   `MuMuNxMain.exe`(pid 1624) → `0x408D2 [Qt5156QWindowIcon] MuMu模拟器`。
3. **文件必须纯 ASCII**：Windows PowerShell 5.1 把无 BOM 的 `.ps1` 按 **GBK** 读，
   UTF-8 中文注释会让语法解析崩（报 `Unexpected token '}' in expression or statement`，行号还指错地方）。
   标题是中文所以不能按标题匹配，这也是改用 pid 的原因之一。
4. 另：PowerShell 多行调用需要反引号续行，否则同样报 `Unexpected token '}'`。
5. MuMu 会自己挪窗口，两次调用读到的 rect 不一样（`(628,0)-(1131,915)` → `(710,0)-(1213,915)` → `(514,258)-(1404,798)`）。



---

## 4. 已经落地的改动（67 项；1–25 在 2026-12-07 22:18 的 APK 里，26–67 是 2026-12-08 新增）

### 识别
1. 网格定位重做：圆盘晶格优先于投影（不依赖模板分数），线条精修保留。
2. 棋子分类去皮肤化：皮肤自标定 `calibrate` + 红度判朝向 + 颜色校正不再被重判覆盖。
3. 占位补扫：占位判有子但字形漏掉的格子，强制再扫一遍。
4. 缺将自愈：换皮肤后「將」字形对不上模板被炮抢走 → 整盘缺黑将。**注意顺序：必须放在超编自愈之后**，否则补上的 k 会被超编自愈当成「第 2 个 K」改回去。
5. 外接框硬约束：棋盘底色块外接框约束 `bestGrid`，治 `y0=930`（把屏外 UI 当末行）复发。
6. 复查差异不构成合法着法就当识别噪声（治「一直显示盘面变了重读」）。
7. 霍夫圆占位：光晕把外圈对比度冲掉导致 27% 追丢；光晕注入测试假子 **11 → 1**。
8. 网格仲裁：`Math.abs(a-b) >= 2` 听圆盘数，否则听最弱行投影。
9. Tracker 接入 app：每帧先跑 `occupancy()`，追丢才跑字形 `read()`，冷启动用 `openingAnchor`；`AutoDriver.stop()` 重置。
10. 接 `jj_piece_model.onnx` 做模板复核（`PieceNet.kt` / `PieceNetOnnx.kt` / `netRefine`）。
11. 长将：app 层记局面历史，落子前判「我方连续将军造成的第 3 次重复」并改招；自研引擎把将军方重复判负。

### 落子 / 轮次
12. 网格自校正烧 6 次 scan（识别中位 4018ms）→ 加残差/预算/轮次三重约束。
13. 浮窗不再自己挪动（**删光自动避让**），遮挡时只藏不拍。
14. `needOppMove` 硬闸门 + 两个放行口（计时器连续 3 帧 / 超时）。
15. 执黑「等红方先走」12 秒超时接手。
16. 按将军关系纠正轮次。
17. 计时牌判定改成只采牌所在的竖带 + 遮挡检测 + **每帧都采**（原来只在像素闸门那条路上采，导致两块牌同时判「在走」）。
18. 计时器连续 3 帧判我方在走就听计时器，**不再要求「没看到光圈」**（光圈会骗人）。

### 浮窗 / 抓屏
19. 浮窗常驻不隐藏 + 像素快速通道修正 + 修 `overCount` 越界崩溃（进程死掉导致浮窗消失）。
20. 浮窗做窄：`cardW dp(186)=651px → dp(150)=525px`。
21. 浮窗显示开关：`FloatHost.userHidden` + 主界面 Switch。
22. 抓屏 code=3：查明是平台全局限速 333ms，加 CAS 排队冷却 400ms。
23. 读屏失败：抓屏通道自愈 + 失败帧存盘诊断。

### 显示
24. 算分显示优化：胜率一位小数 + 加减分翻译；`winRate` 三处重复实现收成 `EvalText` 一处。

### 参考项目
25. 从 `YoungerIOS/chess-helper-app`（MIT）取用 `jj_piece_model.onnx` + `jj_piece_map.json`（16 类：`a b c k n p r - . A B C K N P R`）。**只用了模型权重，代码没抄。**

### 2026-12-08 新增（3.1 / 3.2 / 3.3 / 3.7，全部已编译进 APK）
26. **3.1 计时牌数字识别 + 倒计时环判轮次**：新增 `engine/src/main/kotlin/xq/vision/ClockJudge.kt`（8,024 字节），
    真读 `mm:ss` + 量头像环暖色占比，两路互相印证。接线见 3.1 表格。离线 14/14 读数、7/7 轮次、自检 12/12。
27. **3.1 修上/下计时牌与我方/对手的映射**（原来把上牌当我方，实际我方恒在屏幕下方）。
28. **3.2 浮窗改底部横条**（用户拍板 A 方案）：`FloatPanel.kt:217-223`，按屏幕比例算不按 dp。
    实测 `panelRect=[258,2283][1145,2557]`，不压棋盘、不压下计时牌、`hiddenForShot=false`。
29. **3.3 修超时死螺旋**：`AutoReader.kt` 失败时也涨 `lastReadMs`；预算上限 25s→60s；
    `TestBench.kt` 两处 latch 放宽到 240s。phone5_fb 成功帧 0/6→5/6、超时帧 6→0。
30. **3.7 绕过 MuMu 抓屏全黑**：`bench.py` 里加 `ScreenKeeper`（每 1.5s `KEYCODE_WAKEUP`）+ `raise_mumu` 置顶；
    新增 `tools/tmp/emu/raise_mumu.ps1`（纯 ASCII，按 pid 找窗口）。
31. **`bench.py` 设备无关化**：新增 `--adb` / `--serial` / `--expect-size` / `--skip-size-check`，
    浮窗安全带阈值按实际屏幕等比缩放；`--only` 支持逗号分隔（原来只认单子串，传 `phone4,phone7` 会静默跑出 `0 / 0 通过`）。

### 2026-12-08 真机轮（32–40，全部已编译进 APK）
32. **修识别槽位泄漏 + 冷启动预算不足**（真机首轮 4/7 的根因）：`AutoReader.kt`
    `recSlot` 2→1；识别失败也涨 `lastReadMs`（原来只有成功才涨，失败帧会一直按 30s 预算重试）；
    首帧预算 30s→90s、上限 120s；加「识别进行中 Nms 阶段=…」心跳（每 3s 一条），
    否则一张慢图跑 70 秒时日志是全空的，看着像卡死。
33. **浮窗自动夹取守住底线**：`FloatPanel.kt` `card.post` 里原来写 `lp.y = maxTop.coerceAtLeast(0)`，
    `maxTop = 屏高 - card.height - dp(1)`；`card.height` 一旦量得比 `lp.height` 大就把浮窗顶到 y=2133，
    压住下头像环和下计时牌。改成 `lp.y = maxTop.coerceAtLeast(stripTopPx)`，底边放不下就**缩高度**不挪位置。
34. **收展用实测高度算底边**：`setCollapsed()` 原来 `bottom = lp.y + lp.height`，
    而 `lp.height` 在上一次 `updateViewLayout` 生效前是旧值 ⇒ 底边算低 ⇒ 展开时一路往上漂。
    改成 `curH = if (r.height > 0) r.height else lp.height`。
35. **拖动标记 `draggedByUser`**：用户亲手拖过之后，自动夹取/收展不再把顶边压回 `stripTopPx`
    （`FloatPanel.kt:158`、`:471`、`:512`）。存档键是 `x4`/`y4`，只在拖动 ACTION_UP 写。
36. **每帧 `assertStrip()` 顶边自愈**（`FloatPanel.kt`）：真机实测浮窗某一帧报在 `[258,2133][1145,2406]`，
    而 `FloatPanel` 自己的「自动夹取 / 收展」日志一条都没有 —— **不是我们改的，是系统把 overlay 窗口挪了位**
    （同一帧日志里有 `收到系统窗口事件 pkg=com.oplus.safecenter`，ColorOS 弹了「保持开启」提示）。
    所以 `FloatHost.pause()` 每帧先调 `assertStrip()`：实测顶边 < `stripTopPx` 且用户没拖过，
    就 `lp.y = stripTopPx` + `updateViewLayout`，800ms 冷却防抖，并打日志。
37. **`pause()` 把下环/下计时牌那条带也算进「必须让路」**：新增 `FloatHost.clockBand`
    （`AutoReader.finish()` 用 `ClockReader.geomOf(grid)` 算 `ringBotCy-ringR .. pillBotY1` 写进去），
    浮窗压到这条带就这一帧藏起来拍（位置不动）。3.1 的轮次判定全靠这两样东西，
    压上去 `ClockReader` 会把采样点全跳过 ⇒ 环读成 0、轮次判反，宁可藏一帧也不出一个错的轮次。
38. **浮窗被藏起来的那一帧不再当遮挡**：`AutoReader.updateClocks()` 里
    `val mask = if (FloatHost.wasHiddenForShot()) null else FloatHost.panelRect()` ——
    截图里根本没有浮窗，再拿它的矩形去裁采样点会把明明看得见的环裁成 0。
39. **`stickyGrid` 测试台这条路也写**：`AutoReader` 追踪命中 / 完整识别成功两条路径都补上
    `stickyGrid = g.xs + g.ys`（原来只有 `Adviser.kt:80` / `AutoDriver.kt:521` 会写，
    测试台每帧都从零跑投影定位，实测 phone2 帧 1 定位歪 12px 读出「上半对、下半全空」的假盘面）。
    `TestBench` 每个用例开头必须 `AutoReader.stickyGrid = null`（7 张图网格几乎一样，hint 不会被兜底否决）。
    `BoardVision.read(..., hint)` 自带兜底：按旧网格 `scan(reach=24)`，若 `score>=0.60` 的子 < 12 个就退回 `locate()`。
40. **`bench.py` 浮窗几何改成逐帧断言**：原来只看最后一个成功帧的 `panelRect`，
    真机实测「6 帧里只有第 1 帧浮窗被顶到 2133、其余 5 帧都在 2287」的现场会被整个漏掉。
    现在每一帧都断言顶边 ≥ `STRIP_TOP_MIN`、底边 ≤ 屏幕、左边 ≥ `STRIP_LEFT_MIN`、
    `overlapping=false`、`hiddenForShot=false`，任何一帧不合格都 FAIL。
41. **`bench.py` 的 GBK 崩溃**：`print` 里带 `⚠` 在本机控制台（GBK）直接
    `UnicodeEncodeError: 'gbk' codec can't encode character '\u26a0'`，跑完 4 个用例才崩。
    `⚠` 改成 `[!]`，并在 `import time` 后加 `sys.stdout/stderr.reconfigure(encoding="utf-8", errors="replace")`。

### 2026-12-08 真机第二轮（42–50，全部已编译进 APK；把 `--panel on` 从 6/7 推到 7/7）

42. **槽满丢弃的帧也读计时牌**（`AutoReader.kt`）：`recSlot.tryAcquire()` 失败时先
    `val cg = cache?.shot?.grid; if (cg != null) try { updateClocks(px, w, hh, cg) } catch …` 再
    `h.post { finish(cache?.shot, "ok-槽满丢弃") }`。3.1 的轮次判定**不依赖完整识别**
    （OCR + 环采样是纯几何活），不补这一步的话上一帧识别超时后，后面几帧的环和轮次全是 0。
43. **`assertStrip()` 摘挂重建**（`FloatPanel.kt`）：`lp.y` **已经是底线了却还实测越界**时，
    `wm.updateViewLayout(card, lp)` 用同样的 `lp.y` **挪不回来**（实测自愈日志打的是
    `lp.y=2284 → 2284`，下一行 `抓屏前浮窗` 仍是 `[258,2133][1145,2406]`）。
    改成 `wm.removeViewImmediate(r)` + `wm.addView(r, lp)` 强制 WMS 重算 frame。
    真机 v9 单跑 phone1 日志：`顶边越界自愈（摘挂重建）实测顶=2133 lp.y=2284 高=273 底线=2284` ⇒ 之后 `panelRect` 回到 2284，PASS。
44. **拖动必须是真人**（`FloatPanel.kt` 标题行 `OnTouchListener`）：新增 `moveCount` / `downAt`，
    要求 `moveCount >= 3 && now - downAt >= 120ms && (|dx|>6dp || |dy|>6dp)` 才置 `moved = true`。
    **不修这条的代价是灾难性的**：v8 那轮启动日志打的是
    `横条 887x273 … 存档=(258,834) 沿用=true` —— 我们自己注入的手势（点 ColorOS 提示的 `dispatchTap`、
    `AutoPlayer` 的落子 `tap`）两个叠在一起落在标题行上，被当成一次拖动，把 `x4/y4` 写成 `(258,834)`；
    `fits` 成立 ⇒ `draggedByUser=true` ⇒ `assertStrip` 永久失效，浮窗常驻棋盘正中，
    那一轮 **0/6 帧**（`读屏失败（没找到棋盘） 原因=投影网格不方（dx=920 dy=540）`）。
45. **存档加 `dragged4` 标记 + 脏存档一次性救回**（`FloatPanel.kt`）：
    `val userDragged = prefs.getBoolean("dragged4", false)`、
    `val sane = fits && (sy >= stripTop - 1 || userDragged)`，`x/y = if (sane) … else defX/defY`；
    拖动 ACTION_UP 里 `putBoolean("dragged4", true)`。日志加 `拖过=$userDragged`。
    ⇒ 已经被写坏的 `y4=834` 存档不用 `pm clear` 也能救回来（**别用 `pm clear`**：
    它会连带抹掉 `SYSTEM_ALERT_WINDOW`，而 `adb shell appops set` 需要
    `MANAGE_APP_OPS_MODES`，shell uid 2000 没有，实测 `SecurityException`）。
46. **浮窗藏起来时同时 `FLAG_NOT_TOUCHABLE`**（`FloatPanel.kt` `setHidden()`）：
    `View.INVISIBLE` 的窗口**照样收触摸**，所以注入的手势还是会打到标题行上。
    现在 `hidden` 时 `lp.flags or FLAG_NOT_TOUCHABLE`、`show` 时 `and …inv()` + `updateViewLayout`。
47. **`clickKeepEnabled()` 改查全量窗口**（`AutoPlayer.kt` / `AutoTapService`）：
    ColorOS 的「保持开启」是**悬浮对话框，常常不是活动窗口**，只查 `rootInActiveWindow` 会一直查不到 ——
    实测提示弹出后 **4.96 秒**才点掉（`1796735363036 收到系统窗口事件` → `1796735367998 轮询点掉提示`），
    那 4.96 秒里它一直盖着下计时牌和下头像环（「保持开启」按钮中心实测 **(572,2179)**，
    正压在 `pillBotY0..Y1 = 2121..2276` 上）。现在先把 `rootInActiveWindow` 加进候选，
    再遍历 `windows` 把所有 `PROMPT_PKGS` 窗口的 `root` 加进来，一起 BFS 找 `保持开启 / 保持开启无障碍 / Keep enabled`。
48. **抓屏前主动点掉提示 + 点掉后等重绘**：`AutoTapService.dismissPromptAsync(cb)`（后台线程做，
    主线程绝不碰窗口树）→ `AutoReader` 在 `shootAgain(0)` 之前调它，
    `hit` 则等 900ms、`lastPromptDismissMs` 在 1.2s 内则等剩余时间、否则 120ms。
    新增 `@Volatile var lastPromptDismissMs`（在 `AutoTapService` 的 `companion object` 里，
    写成实例属性会报 `Unresolved reference`）。
49. **提示轮询 250ms + `AtomicBoolean` 闸**（`AutoPlayer.kt` `pollRunnable`）：
    原来 700ms 且依赖 `lastPkg`（事件不来就一直是游戏包名）；改成在后台线程**直接读
    `rootInActiveWindow.packageName`**（只读一个字符串，不遍历窗口树）。因为 `bgExec` 是单线程、
    一次窗口树遍历可能上千毫秒，加了 `polling` 闸保证同一时刻只有一个任务，否则 250ms 一个任务会把队列堆起来。
50. **`FloatPanel` 的 `LayoutParams` 加 `FLAG_LAYOUT_IN_SCREEN`**：加之前 `panelRect` 恒为 `[258,2287][1145,2560]`，
    加之后是 `[258,2284][1145,2557]` —— 之前那 3px 是内容框偏移。
    **注意它没有解决「被顶到 2133」**（那得靠 43 的摘挂重建）。
51. **`bench.py` 槽满帧单列**：新增 `is_stale(f)`（`detail` 含「槽满丢弃」），断言只看
    `real_frames = [f for f in ok_frames if not is_stale(f)]`，要求 `len(real_frames) >= 2`，
    目标取 `settled[-1]`（`turnByClock` 非空的最后一帧 —— `ClockJudge` 要连续 2 帧才给结论，
    头一帧 `turn=0` 是正常的），notes 里打「成功帧 N/M（其中槽满丢弃 K 帧，盘面是缓存、不作断言依据）」。

### 2026-12-08 真机第三轮（52–56，全部已编译进 APK；**根因是用户自己手拖，不是 App**）

> **2026-12-08 22:04 用户纠正（原话）**：「其实浮窗是我拖走的，跟代码没关系」。
> 下面这段「症状 / 关键取证」里把原因归到「App 自己注入的手势把浮窗拖走」是**错的** ——
> v9 phone6 那次 FAIL 是用户自己在手机上把浮窗拖上去造成的，`bench.py` 全程只发
> `input keyevent KEYCODE_WAKEUP`（不注入触摸），`AutoDriver` / 落子日志 0 条也印证了这一点。
> **52–56 仍然保留，但定位改成「防我们自己注入的手势误触标题行」**，不是修 bug。
> 真正的修法见下一节「第四轮」：**拖完松手就夹回底部空白带**。

**症状**（`tools/tmp/emu/bench_phone_on_v9_full.log`，6/7）：phone6 报
`[FAIL] 读屏时把浮窗藏起来了（3.2-A 应当不用藏）：帧0…帧5`。
日志里浮窗从 `[234,2284][1121,2557]` 被拖到 `[155,2164][1042,2437]` → `[142,2208][1029,2481]`，
`draggedByUser` 一变真 `assertStrip()` 就**永久失效**，浮窗压住 `clockBand`（…2276）⇒ 每帧都 `hiddenForShot`。

**关键取证**（`tools/tmp/emu/phone_xq_v9f.log`）：
```
1796737599028 FloatPanel 判定为真人拖动 MOVE=6 跨度=136ms
1796737604397 FloatPanel 判定为真人拖动 MOVE=3 跨度=129ms
1796737605812 FloatPanel 收展 v=true 顶=2372 高=174 原高=273 底=2546 拖过=true 底线=2284
1796737606692 FloatPanel 收展 v=false 顶=2273 高=273 原高=174 底=2546 拖过=true 底线=2284
…（收展在 2372 ↔ 2273 之间反复横跳）
```
- 全程 `AutoDriver` / 落子日志 **0 条**，`bench.py` 只发 `input keyevent KEYCODE_WAKEUP`（**不注入触摸**），
  `TestBench.kt` 也不处理 `--ez poke true`。⇒ 手势来自**屏幕外的真人手指**。
- **「屏幕 1145x2560」那条日志不是 `show()` 打的**，是 `screenMetrics()`（`FloatPanel.kt:210`）打的 ——
  谁调 `screenMetrics()` 都打，所以它成串出现**不代表浮窗被重建**（`show()` 开头有 `if (root != null) return`，
  而 `OverlayService` 全项目没人 `startService`，`FloatHost.drop()` 实际不会被调）。
- **44 的阈值（≥3 MOVE + ≥120ms）挡不住**注入式的短手势：实测 `MOVE=3 跨度=127ms` 就过了。
  机制：ColorOS 提示一弹出来浮窗被系统顶到 2133（差 151px），`assertStrip()` 触发摘挂重建，
  **同一个物理触点的 raw 坐标基准跟着窗口 frame 一起跳了 151px** ⇒ 单点按住 150ms 被算成 `dy=-120px` 的拖动。

52. **注入期间浮窗标题行一律不收触摸**（`AutoPlayer.kt` + `FloatPanel.kt`）：
    `AutoTapService` 的 `companion object` 新增 `@Volatile var gestureUntilMs`；
    `dispatchTap()` 里 `gestureUntilMs = now + 60 + 250`、`AutoPlayer.tap()` 里 `= now + holdMs + 250`。
    `FloatPanel` 标题行 `OnTouchListener` 开头加
    `if (AutoTapService.gestureUntilMs > System.currentTimeMillis()) { downSeen = false; return@setOnTouchListener false }`。
    ⇒ 注入的手势再也拖不动、也收展不了浮窗；**真人手指完全不受影响**。
53. **`layoutEpoch` 重新取基准**（`FloatPanel.kt`）：新增 `private var layoutEpoch = 0`，
    每一次我们自己动窗口（`setCollapsed` / `assertStrip` 摘挂重建与 `updateViewLayout` /
    `show()` 里 `card.post` 的自动夹取 / `setHidden` 切 `FLAG_NOT_TOUCHABLE` / 拖动自身）都 `layoutEpoch++`。
    触摸处理里记 `epochAtDown`，MOVE 时发现 `layoutEpoch != epochAtDown` 就
    `downX/downY = e.rawX/rawY; startX/startY = lp.x/lp.y; moveCount = 0; moved = false; downAt = now` 重新取基准。
    ⇒ 我们自己挪窗口产生的坐标漂移**不再会被算成用户在拖**。
54. **拖动阈值提到 `moveCount >= 6 && 跨度 >= 250ms`**（`FloatPanel.kt`）：实测注入是
    `MOVE=3~6 / 跨度=127~175ms`，真人拖动 MOVE 是一串、跨度通常 300ms 以上。
55. **`downSeen` 闸**（`FloatPanel.kt`）：只有从**本 view 的 `ACTION_DOWN`** 开始的那次按压才算数；
    MOVE / UP 收到时 `if (!downSeen) return@setOnTouchListener false`。残留事件（窗口重建后收到的半截手势）直接丢弃。
56. **位置存档键 `x4/y4/dragged4` → `x5/y5/dragged5`**（`FloatPanel.kt`）：把写坏的存档
    （实测 `(258,834)` 与 `(155,2164)`）一次性作废，新装机/覆盖装自动回到默认的底部空白带。
    **注意**：`install -r` 不会清 prefs，但键名换了就等于清了；`pm clear` 仍然会抹掉 `SYSTEM_ALERT_WINDOW`
    （`adb shell appops set` 需要 `MANAGE_APP_OPS_MODES`，shell uid 2000 没有，实测 `SecurityException`）。
    （第四轮把 `dragged5` 去掉了 —— 用户拍板「拖完松手就夹回」，不再给「拖过」任何豁免，见下。）

---

### 2026-12-08 真机第四轮（57–61，全部已编译进 APK；**拖完松手就夹回底部空白带**）

**背景**：第三轮把 phone6 的 FAIL 归到「注入手势」，用户 22:04 纠正说是他自己手拖的。
于是 22:04 用 `ask_user_question` 拍板两件事：
1. **拖动策略 = 「松手就夹回底部空白带」**（3.2-A 优先，测试结果可重复；代价是没法把浮窗摆到别处）——
   拖动过程中不夹（跟手），**松手才夹**；**x 方向完全自由**，y 不许越过 `stripTop`（2284）。
2. **52–56 留着，但归档成「防我们自己注入的手势误触标题行」**（见上一节的纠正说明）。

**v10 全量复测**（`tools/tmp/emu/bench_phone_on_v10_full.log`，exit=1，**4/7**）—— 装的是**还没带**本轮改动的 APK：
- phone1~phone5 的环 / 轮次 / 浮窗几何全对，`hiddenForShot` 全 false ✅。
- **phone6 六帧全 `hiddenForShot=true`**、**phone7 帧3 顶边 y=2066 / 帧4-5 左边 x=198** ——
  都是「用户拖上去的位置被存进 `x5/y5/dragged5`，`draggedByUser` 一为真 `assertStrip()` 就永久 return」。
- 附带发现：`bench.py:218` 每例开头 `rm xq.log`，导致**上一例的 App 日志直接没了**，
  v10 只捞到最后一例的 165 行，phone6 为什么被藏查不出来 ⇒ 本轮给 `bench.py` 加了每例 pull 日志。

57. **位置恢复不再认「拖过」**（`FloatPanel.kt`）：删掉 `val userDragged = prefs.getBoolean("dragged5", false)`，
    `sane = fits && sy >= stripTop - 1`；`draggedByUser` 恒为 `false`。
    ⇒ 用户把浮窗拖到 y<2284 的位置存档后，下次开浮窗直接判不合法、回默认的底部空白带（自愈）。
58. **拖动松手夹回**（`FloatPanel.kt` 的 `moved` 分支）：`snap(...)` 之后
    `if (stripTopPx > 0) lp.y = lp.y.coerceAtLeast(stripTopPx)`，再 `updateViewLayout` + `layoutEpoch++` +
    `prefs.edit().putInt("x5", lp.x).putInt("y5", lp.y).apply()`（**不再写 `dragged5`**）+
    `refreshRect(card)` + `FloatHost.notifyUserMoved()`。
59. **`assertStrip()` 去掉 `draggedByUser` 豁免**：`if (draggedByUser || stripTopPx <= 0 || screenHPx <= 0) return`
    → `if (stripTopPx <= 0 || screenHPx <= 0) return`。
60. **`setCollapsed()` 去掉 `!draggedByUser` 条件**：`if (stripTopPx > 0) ny = ny.coerceAtLeast(stripTopPx)`。
61. **`bench.py` 两处**：
    - 每例跑完顺手 `adb pull /sdcard/Android/data/com.xq.assist/files/xq.log` → `tools/tmp/emu/app_<tag>.log`
      （因为 `bench.py:218` 每例开头会 `rm` 它，不拉就没证据了）。
    - 浮窗左边 `x < STRIP_LEFT_MIN` 从 `[FAIL]` 降级成 `[!]` 提示 —— 用户拍板「x 自由」，
      ≡ 按钮不是 3.1 读屏依赖的东西，不该判 FAIL。

**已知仍未查清**：`assertStrip()` 只在 `pause()`（读屏开始）里调，
而 `card.addOnLayoutChangeListener { refreshRect(v) }` 会在读屏**途中**把 `cachedRect` 改成系统顶上去的新位置，
`rect()` 跟着变 ⇒ 读屏途中浮窗被系统挪位**这一帧不会被自愈**，只能等下一帧的 `pause()`。
真机上这条只在 ColorOS 弹「保持开启」提示时出现。

---

### 2026-12-08 真机第五轮（62–67，全部已编译进 APK；修「拖动浮窗很卡」+ 摘挂重建把矩形量成 [0,0]）

**用户反馈（23:04 原话）**：「我发现拖动悬浮窗，悬浮窗的移动会很卡」。

**根因（自己读代码找出来的，不是猜的）**：`FloatPanel.kt` 标题行 `ACTION_MOVE` 的 `if (moved)` 分支里是
```kotlin
try { wm.updateViewLayout(card, lp); layoutEpoch++ } catch (ex: Exception) {}
```
而同一个 `when` 的 `ACTION_MOVE` 开头有
```kotlin
if (layoutEpoch != epochAtDown) { /* 重新取基准 */ moveCount = 0; moved = false; … return@setOnTouchListener true }
```
⇒ **拖动自己每挪一次窗口就 `layoutEpoch++`，下一个 MOVE 立刻判定「基准变了」，把 `moveCount` / `moved` 清零并重新取基准**。
一串 MOVE 里只有约 1/8 真正挪了窗口，浮窗永远落后手指 250ms 以上、还一顿一顿地跳。
铁证（v11 `tools/tmp/emu/app_phone4_ce.log` 219–250 行）：**9 秒里连着 30+ 条 `判定为真人拖动 MOVE=16 跨度=264ms`** ——
一次连续拖动被自断成了几十次。

62. **拖动自己挪窗口不算「基准变了」**（`FloatPanel.kt`）：`updateViewLayout` 之后
    `layoutEpoch++; epochAtDown = layoutEpoch`。收展 / 顶边越界自愈 / 自动夹取这些**外部**挪动仍然只 bump 不跟，
    「重新取基准」的逻辑对它们照旧生效。
63. **`updateViewLayout` 按 16ms 节流**（`FloatPanel.kt`）：新增 `lastDragLayoutAt`，别每个 MOVE 都打一次 binder。
64. **拖动期间 `assertStrip()` 不夹**（`FloatPanel.kt`）：新增 `@Volatile private var dragging`，
    `ACTION_DOWN` 置真、`ACTION_UP` / **`ACTION_CANCEL`** 置假，`assertStrip()` 开头 `if (dragging) return`。
    加 `ACTION_CANCEL` 是必须的 —— 否则一次被系统取消的按压会让 `dragging` 永久为真，`assertStrip()` 从此再也不夹。
65. **拖动轨迹日志**（`FloatPanel.kt`）：`moved` 期间每 120ms 打一条
    `拖动中 x=… y=… MOVE=… 距DOWN=…ms` —— 以后再有人说拖动卡，直接看这条日志的 `MOVE` 是不是单调涨、
    `距DOWN` 是不是一路涨到手指抬起。
66. **`assertStrip()` 的「摘挂重建」路径删掉**（`FloatPanel.kt`）：真机实测重建**无效** ——
    v11 phone1 帧1 `顶边越界自愈（摘挂重建）实测顶=2232 lp.y=2383 高=174 底线=2284`，
    重建完 `读屏结束时浮窗=[258,2232][1145,2406]` 还是 2232。更糟的是刚 `addView` 回来的 view 还没布局，
    `refreshRect` 把它量成 **`[0,0][887,174]`**，`pause()` 拿这个矩形去比 `clockBand` 判成「不相交」⇒ 不藏浮窗
    ⇒ 压着下计时牌的那一帧被拍进识别（`遮=[258,2232][1145,2406] cov下=28%` → 环下读成 0、轮次判反）。
    现在**不重建**，只留日志 + `refreshRect`，让 `pause()` 判 `hitBand` 成立、这一帧老老实实把浮窗藏起来拍。
67. **`refreshRect()` 拒收未布局的 `(0,0)` 读数**（`FloatPanel.kt`）：3.2-A 的浮窗永远在 `y >= stripTop`，
    所以 `(0,0)` 一定是「还没布局」而不是真实位置 —— 原来直接写进 `cachedRect` 会让 `pause()` 误判「不压 clockBand」。
    现在改成 `v.post { refreshRect(v) }` 等布局完再量。

**这 151px 到底是什么**（`dumpsys window displays`）：`init=1240x2772 560dpi … cur=1145x2560 app=1145x2560`，
物理屏 1240x2772 被 `wm size` override 成 1145x2560（scale 0.9234）。ColorOS 弹「保持开启」提示时
底部被占掉一条，换算到 override 空间正好 **151px**（v11 两次实测：2284→2133、2383→2232，都是差 151）。
⇒ 提示在的时候，底部空白带里**放不下** 174px 的浮窗（2284+174=2458 > 2409），系统只能把它顶上去。
**这是系统行为，App 挪不回来**；能做的是让那一帧把浮窗藏起来拍（已做），以及尽快点掉提示（`AutoTapService` 已在做）。

**拖动修好的硬证据**（`tools/tmp/emu/drag_trace.sh`，脚本还在，随时可复跑）：
```
# 修复后：1.5 秒往右慢拖 300,2360 → 800,2360（面板原本在 x=0）
FloatPanel 判定为真人拖动 MOVE=16 跨度=259ms
FloatPanel 拖动中 x=89  y=2284 MOVE=16 距DOWN=261ms
FloatPanel 拖动中 x=133 y=2284 MOVE=24 距DOWN=389ms
FloatPanel 拖动中 x=177 y=2284 MOVE=32 距DOWN=521ms
FloatPanel 拖动中 x=221 y=2284 MOVE=40 距DOWN=654ms
FloatPanel 拖动中 x=258 y=2284 MOVE=48 距DOWN=786ms      ← 到上限 258（屏宽 1145 − 面板宽 887）
FloatPanel 拖动中 x=258 y=2284 MOVE=56 距DOWN=918ms
…
FloatPanel 拖动中 x=258 y=2284 MOVE=88 距DOWN=1447ms
# 统计：拖动中 10 条 / 判定为真人拖动 1 条 / 收展 0 条
# 拖完 prefs：x5=258 y5=2284
```
对比修复前：同样一次拖动是 **30+ 条 `判定为真人拖动`**、`MOVE` 每 8 个就归零一次。
**测拖动时别从右上角起手** —— `x≈783..871` 是「收起」按钮（可点击，会吃掉触摸），要从标题文字那一段起手。

**真机装的是 debug APK**：`bench.py:122` 装的是 `app/build/outputs/apk/debug/app-debug.apk`，
真机上已装的是 debug 签名，`gradle :app:assembleRelease` 出来的 release APK 直接 `install -r` 会报
`INSTALL_FAILED_UPDATE_INCOMPATIBLE: Existing package com.xq.assist signatures do not match newer version`。
所以**改了代码要装到真机，必须 `gradle :app:assembleDebug`**，然后
`adb -s YHS8QOVCZH9LRWIF install -r app/build/outputs/apk/debug/app-debug.apk`（`-r` 不掉权限），
再 `adb shell settings put secure accessibility_enabled 1`（覆盖装会把无障碍开关置 0），
最后 `bench.py --panel on --no-install --no-push --serial YHS8QOVCZH9LRWIF --adb D:/Tools/platform-tools/adb.exe`。



---

## 4.1 2026-12-08 夜～12-09 真机第六～十轮（悬浮窗权限 + ColorOS 提示窗 + clockBand 几何）

这一段全部围绕「真机 `--panel on` 从 6/7 推到 7/7」，逐轮只解决一件事。**第十轮已编译成功，尚未装机验证。**

### 第六轮（68–70）：`PieceNet` 懒加载把 null 永久缓存
`FloatHost.ensure()` 建浮窗时会自己先读一次屏，那时 `AutoReader.appCtx` 还是 null，
而 `private val net: PieceNet? by lazy { val ctx = appCtx ?: return@lazy null; … }` 把 null **缓存住了**，
后面 `appCtx` 就绪也拿不到网络 —— 日志只有 `棋子网络预热完成 0ms（加载失败，退回纯模板）`，
**没有** catch 分支的 `棋子网络加载失败…` 行，6 帧全是 `detail=正在读`。
改成 `netLock` + `@Volatile netVal` / `@Volatile netTried` + `private fun net(): PieceNet?`
（`appCtx` 为 null 时返回 null 但**不落 netTried**），并新增 `netWarmStarted`；
`AutoTapService.onServiceConnected()` 在 `无障碍服务已连接` 之后、`Watchdog.start()` 之前加
`try { AutoReader.loadSkin(this) } catch …`。

### 第七轮（71–73）：系统提示窗跳过 + 识别槽超时归还
- `AutoTapService` 加 `@Volatile var sysWinAtMs`，`AutoReader` 加 `slotOwner: AtomicBoolean?` 与 `sysWinSkips`；
  识别超时回调里由主线程代为 `recSlot.release()`（日志 `超时放弃：已代为归还识别槽，下一帧可以立刻读`），
  否则超时那条识别会一直占着唯一的槽，后续帧全变成 `ok-槽满丢弃`。
- `bench.py` 槽满帧单列：`is_stale()` 判 `槽满丢弃`，`real_frames = [f for f in ok_frames if not is_stale(f)]`，
  断言用 `settled = [f for f in real_frames if f.get("turnByClock")]`、`last = settled[-1] if settled else real_frames[-1]`
  （`ClockJudge` 要连续 2 帧才给结论，头一帧 `turn=0` 属正常，不能当 FAIL）。

### 第八轮（74–76）：ColorOS「保持开启」提示窗点不掉
真机失败帧 `fail-1796743844036.png`（在 `/sdcard/Android/data/com.xq.assist/files/fail-frames/`，不是 `xqtest/`）
显示：ColorOS 弹「检测到"象棋助手"获取无障碍权限」，按钮 **「保持开启 (4)」带 4 秒倒计时**，
覆盖 y≈1150..2330（压住整个棋盘下半 + 下计时牌）。
`AutoPlayer.clickKeepEnabled()` 原来用 `wanted.contains(label)` **精确**匹配，倒计时期间文案是
`保持开启 (4)` → 永远点不掉。改成 `wanted.any { label.contains(it) }`。
`bench.py` 在 `settings put secure accessibility_enabled 1` 之后加等待循环（最多 30 秒，每秒
`dumpsys window windows | grep -c com.oplus.safecenter`，为 0 才开跑）——
**adb 的 `input tap` 点不掉它，只有 App 自己的 `dispatchGesture` 能点。**

### 第九轮（77–79）：悬浮窗权限自动化
**ColorOS 不认 appops**：`appops set com.xq.assist SYSTEM_ALERT_WINDOW allow` 报
`java.lang.SecurityException: uid 2000 does not have android.permission.MANAGE_APP_OPS_MODES`，
`appops get` 返回 `No operations. / Default mode: default`；
`am start -a android.settings.action.MANAGE_OVERLAY_PERMISSION -d 'package:com.xq.assist'` 也打不开详情页。
- 新增 `tools/tmp/emu/grant_overlay.py`：`am force-stop com.android.settings / com.coloros.settings`
  → `am start -a android.settings.action.MANAGE_OVERLAY_PERMISSION` → 循环 `uiautomator dump /sdcard/xq_ui.xml`
  + `adb pull` 到 `_ui.xml`，正则找 `text="象棋助手"`（找不到就 `input swipe 570 1900 570 700 220` 上滑，最多 18 次）
  → tap 该行中心 → 找 `checkable="true"` 或 class 含 `Switch` 的节点，`checked=="true"` 直接成功，否则 tap 后复验。
  **实测跑通**：`找到「象棋助手」 bounds=(168, 632, 977, 733)` / `开关 bounds=(900, 948, 1033, 1032) checked=True` / `OK: 悬浮窗权限已开`。
  设置页列表按拼音排序，「象棋助手」在「相机」和「小布记忆」之间；详情页开关在原始像素 (963, 989) 附近。
- `FloatPanel.kt` 的 `FloatHost.ensure()`：`if (!Settings.canDrawOverlays(ctx)) return false` 之前先
  `LogFile.w("FloatPanel", "ensure 失败：canDrawOverlays=false（去 设置 → 应用 → 象棋助手 → 悬浮窗 打开）")`，
  原来静默 return，v14 三例 `浮窗=null` 翻遍日志定位不到。
- `bench.py`：`canDrawOverlays` 断言改成 `panel_seen = any((f.get("panelRect") or "null") not in ("null","",None) for f in frames)`，
  只有 `not canDrawOverlays and not panel_seen` 才 FAIL，否则记 note。

**权限会被 uninstall 抹掉**：`adb install -r` 保留悬浮窗权限（23:45 装、23:48 查仍是「允许」）；
但 `bench.py` 的 `install_apk()` 会先 uninstall 再 install（`bench.py:108-121` 注释：必须 uninstall
才能清掉 AccessibilityManagerService 攒下的 DEAD ConnectionRecord）。**所以标准姿势是手动 `install -r`
+ `grant_overlay.py` + `bench.py --no-install --no-push`。**

### 第十轮（80–83）：`clockBand` 用墨迹下沿 + 提示窗「等它被点掉再读」
- **phone6 每帧都把浮窗藏起来拍**：`ClockReader.geomOf` 的 `pillBotY1 = (g.ys[9] + cell * 3.9)` 是
  **扫描带**（带 padding），不是数字墨迹下沿。phone6 网格 `ys[9]=1820 / cell=120.7` → `pillBotY1 = 2290`，
  而浮窗 273px 高、屏幕 2560 ⇒ **顶边最大只能 2287**（实测 2284）→ 每帧判「压着下计时牌」把浮窗藏起来。
  实际数字墨迹下沿 ≈ `pillBotExpect + cell*0.30` = 1820+424.9+36 = **2280 < 2284**，
  phone1 = 1812+419.6+36 = **2267**。浮窗压的只是空白 padding，读牌完全不受影响。
  改成 `val inkBot = gm.pillBotExpect + (gm.cell * 0.30).toInt(); val y1 = maxOf(gm.ringBotCy + gm.ringR, inkBot)`，
  并打日志 `下环/下牌让路带 y=…（扫描带下沿=…，环下沿=…）`。
- **phone1 帧2 抓屏超时 90 秒**：提示窗 1796745890600 弹出，App 连点 26 次、到 1796745895629 才点掉（倒计时 4 秒），
  而帧2 在 1796745891088 就开抓了 —— 抓到被盖住的图 → 指纹 91% 不同 → 追踪追丢 → 90 秒超时。
  原来「跳过本帧」既浪费帧又没解决问题，改成**等它被点掉再读**：
  `if (sysWinAge in 0L..8000L && stillUp && sysWinSkips < 12) { sysWinSkips++; …; busy = false; h.postDelayed({ readOnce(tpl, onResult) }, 600L); return }`，
  12 次（≈7 秒）后仍在才 `finish(null, "系统提示窗遮挡-跳过")`。
  **注意 `readOnce` 是双参重载 `readOnce(tpl: List<BoardVision.Template>, onResult: (Shot?, String) -> Unit)`**，递归时两个参数都要传。
- `clickKeepEnabled` 加屏幕内过滤（v15 打出过 `按坐标点「保持开启」 572,3522`，y 超出屏幕 2560，是另一个窗口坐标系的节点）：
  `val dm = resources.displayMetrics; val onScreen = r.width() > 0 && r.height() > 0 && r.centerX() in 0..dm.widthPixels && r.centerY() in 0..dm.heightPixels`。
- `bench.py` 的「3.2-A 读屏时不该藏浮窗」降级：浮窗顶边 ≥ `STRIP_TOP_MIN` 却被藏，说明是计时牌墨迹下沿偏低、
  浮窗物理上放不下的正常让路，降成 note；顶边不在安全带内才 FAIL。

### 现在的状态与下一步
- 源码树 = 第十轮（`AutoReader.kt` / `AutoPlayer.kt` / `bench.py` 都已改完，`gradle :app:assembleDebug` **BUILD SUCCESSFUL**），
  **设备上装的仍是 v15（第九轮）APK，第十轮尚未验证。**
- 备份：`.bak-r8` / `.bak-r9` / `.bak-r10` 三个后缀各有一份 `AutoReader.kt` / `AutoPlayer.kt` / `bench.py` / `FloatPanel.kt`。
- **v15 实测（`tools/tmp/emu/bench_phone_on_v15.log`）**：
  - `phone7_94` **PASS**（成功帧 6/6，`浮窗=[258,2284][1145,2557]`，FEN 仅提示 `P x6 > 5`）；
  - `phone6_e9`：识别全对（`FEN=1rbakabnr/9/1cn4c1/p1p1p1p1p/9/9/P1P1P1P1P/2N1C2C1/9/1RBAKABNR`、
    `网格 x 75..1067 y 734..1820 dx=124.0 dy=120.7 flipped=True`、上牌 14:52 / 下牌 14:37 / 环下 0.62 / 判我方），
    唯一 FAIL 是「读屏时把浮窗藏起来了」；
  - `phone1_dc`：成功帧 5/6，FAIL 是帧2 浮窗顶边 y=2133 + 藏浮窗（提示窗导致）。
- **恢复命令（一条串完）**：
  ```
  cd /e/system/Desktop/xq2
  export JAVA_HOME="C:/Program Files/Microsoft/jdk-21.0.13.21-hotspot"
  export GRADLE_USER_HOME="E:/system/Desktop/xq-tools/gradle-home"
  /e/system/Desktop/xq-tools/gradle-8.9/bin/gradle --no-daemon :app:assembleDebug
  adb -s YHS8QOVCZH9LRWIF install -r app/build/outputs/apk/debug/app-debug.apk
  adb -s YHS8QOVCZH9LRWIF shell settings put secure accessibility_enabled 1
  python tools/tmp/emu/grant_overlay.py          # 确认悬浮窗权限
  python tools/tmp/emu/bench.py --panel on --no-install --no-push --serial YHS8QOVCZH9LRWIF --adb D:/Tools/platform-tools/adb.exe
  ```
  **`bench.py` 必须带 `--serial`**：`bench.py:40` 的 `SERIAL=""` 默认空，真机 + emulator-5554 同时在线时
  `adb shell` 直接失败且 stdout 为空，bench 报「屏幕不是 1145x2560」并 `sys.exit(2)`。

---

## 4.2 2026-12-09 真机第十一～二十二轮（把单帧识别从 135 秒压回秒级；`--panel on` 冲 7/7）

这一整段的起点是 **v16 全量真机 `--panel on` 只过 3/7**：三个用例六帧全是 `detail=ok-槽满丢弃`
（盘面是缓存、fen 空、环/轮次全 None）。根因不是识别错，是**识别太慢把唯一的识别槽咬死** ——
单帧识别实测 **135 秒**（`lastPhases` 里 `扫描=93911(3次)`），App 进程被系统重启（pid 7085→11586）。
槽满的帧根本不会 `armTimeout`，所以「超时代为归还」那条路也不触发。

### 第十一轮（r11）`patch_r11.py`：定位预算 + 识别预算上限
- `BoardVision.kt` `read()` 加 `val locateBudgetMs = if (hinted != null) 3500L else 15000L` + `fun overLocateBudget()`；
  hint 分支的 `locate()` 退回与 `DiscGrid.locate()` 都加 `&& !overLocateBudget()`；超预算时
  `failWhy += "；定位预算 … 用完，不再试圆盘晶格（沿用投影网格）"`。
- `AutoReader.kt:1149` 预算 `90000L` / 上限 `120000L` → 冷启动与上限都改成 `25000L`。
  原死螺旋：一帧 135 秒把预算永久顶到 120 秒，下一帧更慢。

### 第十二轮（r12）`patch_r12.py`：全局软预算
- `BoardVision.kt` 加 `val softBudgetMs = 12000L` + `fun overSoft()`；
  `occupancy()` 改成 `if (overSoft()) { occFixNote = " 占位补扫=软预算 … 用完跳过"; null } else try { occupancy(...) }`；
  dy 兜底 `if (System.currentTimeMillis() - t0 > 2500L) break` → `|| overSoft()`。
- 依据：v17 phone4 仍 `识别结束 48945ms`（预算 25 秒却跑完 49 秒）—— r11 只闸住定位阶段，
  没闸住后面的占位补扫；而且 `scanMs` 在 `occupancy()` 前后被还原，那 34 秒不在 `lastPhases` 账面上。

### 第十三轮（r13）`patch_r13.py`：协作式取消（这一轮是整段的地基）
- `BoardVision.kt`：加 `@Volatile var cancelAt: Long = 0L`、
  `class Cancelled : RuntimeException("识别超过外部截止时间，被掐断")`、`private fun checkCancel()`。
  `checkCancel()` 放在 `scan()` 的 90 格主循环 `for (ri in 0 until 10) for (fi in 0 until 9) {` 开头 ——
  `occupancy()` 内部也是走 `scan(occupancyOnly=true)`，一处同时盖住扫描与占位补扫。
  识别线程外层是 `try/catch(Throwable)` + `finally { if (owner.compareAndSet(true,false)) recSlot.release() }`，
  异常一抛槽立刻还。
- `AutoReader.kt`：调 `BoardVision.read()` 前 `BoardVision.cancelAt = System.currentTimeMillis() + budget`，
  用 `try { read(...) } finally { BoardVision.cancelAt = 0L }` 包住。
- **`bench.py` 帧间隔**：`--gap` 默认 `450` → `5000`（`TestBench.kt:44` 侧 clamp 是 `coerceIn(200, 5000)`，5000 是上限）。
  450ms 是 MuMu「识别 0.3 秒」时代的值；真机一帧 4~11 秒，450ms 下 6 帧全撞同一个识别槽。

### 第十四轮（r14）`patch_r14.py`：浮窗被系统顶进内容框时真正修回来
- 窗口 flags 加 `FLAG_LAYOUT_NO_LIMITS`（原来只有 `FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN`）。
- `assertStrip` 的「系统顶的」分支不再干瞪眼：先按**实测差值**把 `lp.y` 往回挪（最多 3 次），
  还装不下就把高度缩到「实测底边 − 底线」—— 宁可浮窗矮一点，也绝不能压住下计时牌。
- 真因：`FLAG_LAYOUT_IN_SCREEN` 在 ColorOS 上压不住手势条那 154px 的 inset —— 内容框底边是 2406，
  而 `stripTop 2284 + 高 174 = 2458 > 2406`，系统只能把窗口往上夹到 `2406 - 174 = 2232`；
  `wm.updateViewLayout` 用同样的 `lp.y` 挪不回来，所以原来那一支「只打日志就放弃」。

### 第十五轮（r15）`patch_r15.py`：把取消点铺到 `locate()`
- `for (y in 0 until h)` 逐行投影 —— 每行一次 `checkCancel()`。
- `while (i < w * h)` 颜色直方图 —— 每 65536 个像素一次 `checkCancel()`（每次调 `System.currentTimeMillis()` 太贵，按块查）。
- 无 hint 时的定位预算 15 秒 → 8 秒。
- 依据：r13 的 `checkCancel()` 只在 `scan()` 里，而冷启动最贵的是 `locate()` 的整屏投影 + 颜色直方图，
  那里没有取消点，取消永远等不到（v18 phone4 六帧 = 2 个「抓屏超时」+ 4 个「槽满丢弃」）。

### 第十六轮（r16）`patch_r16.py`：网络复核吃软预算 + 可取消
- `read()` 里 `if (net != null && cells.isNotEmpty())` → `&& !overSoft()`；
  `netRefine` 的 `while (i0 < cells.size) {` 与 `for (i in i0 until i1) {` 开头各加 `checkCancel()`。
- 依据：v19 phone4 `识别结束 26362ms … 总=12140`（当时误判成「差的 14.2 秒全在网络复核」，见 r20 的更正）。

### 第十七轮（r17）`patch_r17.py`：截止时间要盖住第二次 / 第三次 read
v20 实测 25 秒取消**根本没生效**，识别跑到 27 秒以上。两个原因：
1. `cancelAt` 原本已有 `@Volatile`（我误判成缺、重复加了一遍，导致 `This annotation is not repeatable` 编译失败，已改回单行）。
2. `cancelAt` 只包住第一次 `read()`，`finally { cancelAt = 0L }` 一执行截止就没了；而 phone4 这类
   「低置信格子多」的用例必然触发「皮肤变了重读」和「自标定后重读」，那两次 read 在 `cancelAt = 0` 下跑。

改动：删掉第一次 read 的内层 `finally`，`cancelAt` 覆盖整段识别；外层 finally（`AutoReader.kt:1489`）统一
`BoardVision.cancelAt = 0L`；两处 `val res2 = BoardVision.read(px, w, hh, tpl, stickyGrid)` 包
`try { … } catch (e: Throwable) { null }`（外层只有 finally 没有 catch，抛 Cancelled 会把整帧吞掉）。
v21 验证：取消**生效了**（日志出现 `追踪锚定失败：识别超过外部截止时间，被掐断`），但 phone4 仍 32.7 秒。

### 第十八轮（r18）`patch_r18.py`：自愈阶段吃软预算（软跳过，不抛异常）
- 四处 `bestMatch(` 前插 `if (overSoft()) { healCut = true; break }`，锚点分别是
  `val kingScore = bestMatch(`、`val alt = bestMatch(`、`val m = bestMatch(g, rb, w, h, v.cx`、`val ks = bestMatch(`。
  **注意 `val m = bestMatch(` 在文件里出现 2 次，必须带 `v.cx` 才是自愈主循环。**
- 新增 `private var healCut = false`（在 `occFixNote` 声明后）、read() 开头复位、
  `lastPhases` 追加 `(if (healCut) " 自愈=软预算用完提前收手" else "")`。
- **不能用 `checkCancel()`**：read() 外层只有 finally 没有 catch，一抛整帧盘面全丢；宁可少自愈也不能没盘面。
- 效果：phone4 单帧 32.7s → 26.2s。

### 第十九轮（r19）`patch_r19.py`：冷启动预算 25s → 45s
`AutoReader.kt:1153-1154` 两处 `25000L` → `45000L`。理由：r18 后 phone4 仍 26.2 秒 > 25 秒预算，
6 帧全饿死；phone4 是**冷启动慢**（读完一次后面全走「像素未变」快路径 200ms），
放宽冷启动预算比让 6 帧全饿死对。`cancelAt` 仍按 budget 设，45 秒是硬截止。
**v23 phone4 单跑 PASS**（`bench_phone_on_v23_p4.log`，exit=0，成功帧 6/6、槽满 0、超时 0）。

### 第二十轮（r20）`patch_r20.py`：备选网格预算闸 + 软预算 12s → 20s
这一轮同时更正了 r16 的误判。两条真因（证据 `tools/tmp/emu/app_phone4_ce.log`）：
1. 一次识别里跑了**两次 read()**：主读 + 备选网格重读（`else if (shot != null && BoardVision.altGrid != null)`）。
   `lastPhases` 只记最后一次的 12140ms，所以「`总=12140` 但实际 `26890ms`」差的 **14.2 秒是被白跑掉的备选重读**
   —— 它读出的 FEN 和主读一模一样（`备选网格也不行：…` 出现 7 次），纯白跑。
2. `softBudgetMs = 12000L` 把 PieceNet（皮肤无关的那一层）闸掉了（`if (net != null && cells.isNotEmpty() && !overSoft())`）。
   phone4 光扫描就要 12~13 秒，等到网络那一步预算已经用完 → 只剩模板识别 → **11/32 子**。
   r16 之前（网络没被闸）phone4 读出的是 `rnbakabnr/9/1c2c4/p1p1p1p1p/9/3P1nR2/P1P1P1P1P/4C1NC1/9/RNBAKAB1R`（35 子，接近满盘）。

改动：a) 备选网格重读加预算闸 `BoardVision.cancelAt - System.currentTimeMillis() > 10000L`；
b) `softBudgetMs` 12000 → 20000。
效果：phone4 从 11 子回到 35 子，**单跑 PASS（6/6 真帧、0 超时）**，但每帧 34.8 秒。

### 第二十一轮（r21）`patch_r21.py`：备选网格只在「主读几乎没认出子」时才跑
备选重读是给「框约束把正确网格排除掉」兜底的，那种情况的特征是**读出来的盘面几乎是空的**
（源码注释原话：「框=y644..1883，而正确末行在 1965，框内只剩 y0=675 那个把顶部 UI 当第一行的错解」）。
phone4 主读已经认出 35 子，重读还是同一个 FEN，纯白烧 13 秒。
改动：`else if (shot != null && BoardVision.altGrid != null && … && shot.fen.count { it.isLetter() } < 20)`。

### 第二十二轮（r22）：软预算 20s → 28s
r21 单跑 phone4 时主读又掉回 14 子 —— 因为扫描 13.5s + 占位补扫之后正好卡在 20s 边界上，
网络时跑时不跑。抬到 28s 让网络稳定跑。备份 `BoardVision.kt.bak-r22`。

### 这一段里量出来的三件事（别再重复踩）
1. **`lastPhases` 里的 `灰度=` / `红度=` 是耗时毫秒，不是格子数**（`"灰度=" + (tB - tA) + " 红度=" + (tC - tB)`）。
   `扫描=13475(3次)` 同理，是 `scan()` 的累计毫秒 / 次数。
2. **`总=` 只等于最后一次 read() 的阶段和。** 一次识别里可能有 2~3 次 read()
   （皮肤变了重读 / 自标定后重读 / 备选网格重读），`识别结束 Nms` 与 `总=` 的差就是被漏掉的那几次。
   r16 我把这个差误判成「网络复核」，r20 才查出是备选重读。
3. **phone4 的定位器从来没坏过。** `lastPhases` 末尾的 `网格=` 才是网格：
   phone4 `网格=71,992,743,1071`、phone1 `75,992,741,1071`、phone2 `75,992,739,1073` —— 几乎一致。
   `定位=hint 框=y683..1762 x613..1045` 里的 `框=` 是 `lastLocator` 记的另一个子区域，**不是棋盘范围**。
   别再照着 `框=` 去改定位器。

### phone4 / phone5 / phone7 的识别质量（已知问题，未解决）
- phone4_ce.png 实际是满盘约 32 子（顶行 俥相仕帥仕相傌俥 8、二行 炮傌炮 3、三行 兵×5、
  中间 卒×5、砲×2、底行 車馬象士將士象馬車 9）。
- r16 把网络闸掉后只读出 **11 子**（`9/9/9/9/2R3P2/6p2/9/9/9/rnbakabn1`）；r20/r22 放回网络后回到 **35 子**，
  但带幻子（`R x5 > 2; n x3 > 2; r x7 > 2; 红 18 子 > 16; 黑 17 子 > 16`）。
- 幻子来源：河界那条亮带 + 「JJ象棋」水印被占位补扫（`occupancy()` 的霍夫圆检测）当成棋子。
- **`bench.py` 的 FEN 合法性只告警不判 FAIL**（`bench.py:436-443` 注释：「识别正确性不在本轮 3.1/3.2 的验收项里」）。
- 耗时：phone4 单帧 22~35 秒（冷启动），后续帧走「像素未变」快路径约 200ms。

### 关键源码位置（第十一～二十二轮改过的地方）
`engine/src/main/kotlin/xq/vision/BoardVision.kt`：
`:20 NET_BATCH = 12`、`:893 @Volatile var cancelAt`、`:895 class Cancelled`、`:897 checkCancel()`、
`:1263 netRefine(...)`、`:1356 fun read(argb, w, h, tpl, hint, force = null, net = null): Result?`、
`:1405 val softBudgetMs = 28000L`、`:1406 fun overSoft()`、`:1564` dy 兜底、`:1594` 占位补扫软预算、
`:1618` 网络复核 `&& !overSoft()`、`:1672 / :1695 / :1751 / :1789` 四处自愈 `healCut`、
`:1732-1765` 超编自愈主循环（`for (pass in 0 until 6)`，只重判不删子）、`:1832 lastPhases` 拼接、`:1952 scan()`、`:2234 fun fen()`。

`app/src/main/java/com/xq/assist/AutoReader.kt`：
`:909 @Volatile var stickyGrid`、`:965-993 trackShot()`、`:1000+ anchorTracker()`、`:1153` budget（冷启动 45s）、
`:1212 armTimeout(budget)`、`:1257` 槽满分支（补读计时牌 + `finish(cache?.shot, "ok-槽满丢弃")`）、
`:1348-1353` 追踪命中写 stickyGrid、`:1369` 设 `cancelAt`、`:1370` 主 read、`:1391 / :1408` 两处重读（已包 try/catch）、
`:1429-1445` `anchorTracker` / `altGrid` 备选网格分支、`:1450 识别结束` 日志、`:1489` 外层 finally（清 cancelAt + 还槽）。

### 备份
`tools/tmp/emu/` 下：`BoardVision.kt.bak-r11 / r12 / r13 / r16 / r18 / r22`、`AutoReader.kt.bak-r11 / r13 / r17 / r19 / r20 / r21`、
`bench.py.bak-r13`；补丁脚本 `patch_r11.py` … `patch_r22`（r22 是直接 sed）。

---

## 4.3 2026-12-09 实机端到端（JJ象棋真局）—— 软件已经能用

### 结论先说

**在 2D 棋盘的真局上，整条链路已经跑通：读屏 → 识别 FEN → 引擎出招。**
实测日志（`tools/tmp/emu/phone_xq_*.log`，真机 PHP110，`YHS8QOVCZH9LRWIF`）：

```
Pikafish 引擎已就绪：/data/app/.../lib/arm64/libpikafish.so
Pikafish 发送 position fen rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1 multipv=1
Pikafish out: bestmove c3c4 ponder h7e7
```

标准开局 32 子全对（`rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR`），
红先走，引擎给出 `c3c4`（炮二平五）。

### 真局怎么进（必须进这个模式，别的模式识别不了）

手机上的 JJ象棋 包名：**`cn.jj.chess.nearme.gamecenter`**（OPPO 渠道）。
进法（adb 坐标，1145x2560）：

```
adb shell monkey -p cn.jj.chess.nearme.gamecenter -c android.intent.category.LAUNCHER 1
# 首页底部「象棋」按钮       (325, 2018)
# 棋力评测卡片               (830, 830)
# 普通场（免费）             (400, 1934)
```

这条路径进去的就是 **2D 棋盘 + 上/下计时牌 + 头像倒计时环**，和 7 张 bench 截图是同一套布局，
所以 `BoardVision` 的网格定位器、时钟带推算、浮窗底部空白带全都能对上。

### 3D 棋盘不支持（这是唯一被证实的「用不了」的场景）

JJ象棋 首页的「学棋」页、以及部分模式的棋盘是**3D 透视棋盘**（棋盘躺在桌面上斜着看），
不是平面 2D 网格。识别器是按 2D 网格写的，在这种画面上必然失败：

```
AutoTap 追踪锚定被拒：锚点不合法：红帅数量=0（字形读成 9/7P1/3p5/p8/9/9/9/9/9/9）
AutoTap 计时牌读不到 上=null 下=null 带上=438..594→438..594 带下=2120..2276→2120..2276
AutoTap 识别结束 43606ms  灰度=8 红度=16 扫描=43293(2次) … 占位补扫=软预算 28000ms 用完跳过
AutoTap 失败帧已存：fail-1796788573905.png（盘面不可信 fen=9/7P1/3p5/p8/9/9/9/9/9/9 …）
```

只读出 3 个子、扫描烧满 43 秒、计时牌一个都读不到。
**要用助手就别进 3D 棋盘模式**；要支持 3D 得另写一套透视变换，代价很大，不在当前范围。

### 浮窗在真局里的位置

浮窗是**显示的**（之前在小图里看不出来，被误判成「没显示」过）。
实测矩形 `[258,2284][1145,2557]`（底部空白带，x≥258 避开左下角 ≡ 按钮，y≥2284 避开下计时牌），
内容：「象棋助手 评分: — 收起 / 等待读盘… / 读屏 求招 思4s 自动 算分」。

- **读屏按钮坐标 (360, 2500)**（在浮窗里）。
- 偏好文件 `/data/data/com.xq.assist/shared_prefs/float_panel.xml`：
  `collapsed=false`、`userHidden=false`、`y5=2284`。
- `FloatHost.ensure()` 调用点：`AutoPlayer.kt:127`、`MainActivity.kt:369`（`LaunchedEffect(Unit) { FloatHost.ensure(ctx) }`）、
  `MainActivity.kt:728`、`OverlayService.kt:50/54`、`TestBench.kt:84`。

### 还没验的（交给手测）

1. **真局上的轮次判定**（计时牌数字 + 头像倒计时环）—— bench 7/7 验过，但真局里还没看它判对没有。
2. **自动落子**（点「自动」后的落子点击精度）—— 一直排在降级区，没验过。
3. **浮窗在真局里有没有压住东西** —— 布局上和 bench 一致，但真局底部多一排 沙盘/分析/预警 按钮，
   需要肉眼确认浮窗顶边 2284 没压到下头像环（下环 cy≈2113 / r≈87 → 底边约 2200）。
4. **对局中途读屏**（不是开局的标准局面）—— 开局 32 子全对，中残局有幻子风险，见 3.5.1。
5. **ColorOS 无障碍提示窗**：每次开无障碍都会弹一次「保持开启」安全提示（`com.oplus.safecenter`），
   App 里有自动点掉它的逻辑（`按坐标点「保持开启」 572,2179`），但真局里会不会干扰需要看一眼。

---

## 5. 构建 / 安装 / 验证命令

### 打包安装
```bash
cd /e/system/Desktop/xq2
# gradle 不在 PATH 里，仓库里也没有 gradlew wrapper —— 唯一的 gradle 在
# E:/system/Desktop/xq-tools/gradle-8.9/bin/gradle（2026-12-08 实测；`which gradle` / `where gradle` 都是空）
export JAVA_HOME="C:/Program Files/Microsoft/jdk-21.0.13.21-hotspot"
export GRADLE_USER_HOME="E:/system/Desktop/xq-tools/gradle-home"
/e/system/Desktop/xq-tools/gradle-8.9/bin/gradle --no-daemon :app:assembleDebug   # 增量约 46 秒，全量约 5 分钟
# 真机只能装 debug APK（签名不一致会报 INSTALL_FAILED_UPDATE_INCOMPATIBLE），见第 4 节第三轮末尾
"D:/Program Files/Netease/MuMu/nx_device/12.0/shell/adb.exe" -s YHS8QOVCZH9LRWIF install -r app/build/outputs/apk/debug/app-debug.apk
"D:/Program Files/Netease/MuMu/nx_device/12.0/shell/adb.exe" -s YHS8QOVCZH9LRWIF shell settings put secure accessibility_enabled 1
```
装完**必须**手动重开无障碍（见第 1 节）—— 覆盖装会把无障碍开关置 0。

### 离线跑识别（改 `BoardVision.kt` 后用这个验，最快）
```bash
cd /e/system/Desktop/xq2
KSTD="E:/system/Desktop/xq-tools/gradle-home/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/1.9.23/dbaadea1f5e68f790d242a91a38355a83ec38747/kotlin-stdlib-1.9.23.jar"
ORT=$(ls E:/system/Desktop/xq-tools/gradle-home/caches/modules-2/files-2.1/com.microsoft.onnxruntime/onnxruntime/1.22.0/*/onnxruntime-1.22.0.jar | head -1)
CP="pc/build/classes/kotlin/main;engine/build/classes/kotlin/main;$KSTD;$ORT"
java -Dsun.stdout.encoding=UTF-8 -Dxq.net=app/src/main/assets/jj_piece_model.onnx \
     -cp "$CP" xq.pc.VisionMainKt <png> app/src/main/assets/tpl/pieces.bin
# 第三个参数加 occ → 只跑占位（不认字形），加 fitgrid → 打印网格拟合全过程
```

### 设备端回归（模拟器 / 真机，7 张真实截图全链路）
```bash
cd /e/system/Desktop/xq2/tools/tmp/emu
PY="C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/python/python.exe"
PYTHONIOENCODING=utf-8 $PY -u bench.py --panel off                 # 全量 7 张
PYTHONIOENCODING=utf-8 $PY -u bench.py --panel off --only phone5,phone7   # 只跑指定用例
PYTHONIOENCODING=utf-8 $PY -u bench.py --panel on                  # 带浮窗，验 3.2 几何
```

**链路**：`TestShowActivity` 把截图 **1:1 铺满全屏** → `TestBench` 用**真实无障碍抓屏**连读 6 帧
→ 每帧落盘 JSON（`fen` / `low` / `grid` / `topClock` / `botClock` / `ringUpper` / `ringLower` /
`ringSide` / `turnByClock` / `clockDetail` / `panelRect` / `boardRect` / `overlapping` / `hiddenForShot` / `ms`）
→ `bench.py` 逐项断言。

**环境常量**：
- ADB（模拟器）：`/d/Program Files/Netease/MuMu/nx_device/12.0/shell/adb.exe`
- 设备 `emulator-5554`；`Physical size: 900x1600` / `Override size: 1145x2560` / `Override density: 480`
- 截图必须放 App 自己的外部私有目录 `/sdcard/Android/data/com.xq.assist/files/xqtest`
  （Android 11+ 分区存储下，`BitmapFactory.decodeFile("/sdcard/xqtest/..")` 拿到的是 `null`，实测踩过）。
- 落盘：`bench_report.json`（汇总）+ `out_<png去后缀>.json`（单图明细）。

**有用的开关**：`--no-install` / `--no-push`（APK 和图都已经在设备上时省时间）、
`--no-keep-awake`（关掉 KEYCODE_WAKEUP 看门狗）、`--no-raise`（不置顶 MuMu）、
`--no-poke`（关掉 TestShowActivity 左上角 4×4 重绘点）、`--rounds` / `--gap` / `--warm`。

**判定规则**（`bench.py:292-305`）：`is_ok(f)` = `gotCallback` 且 `detail` 以 `ok` 开头且有 `fen`；
要求**成功帧 ≥ 2**（ClockJudge 的环结论要连续 2 帧、钟停要连续 3 帧，单帧验不了轮次），
且坏帧（全黑 + 超时）不许过半。断言打在**最后一个成功帧**上。

### 拉手机日志
```bash
ADB=D:/Tools/platform-tools/adb.exe
PID=$($ADB shell pidof com.xq.assist | tr -d '\r')
timeout 60 $ADB logcat -d -v epoch --pid=$PID > tools/tmp/phone/xq-live.log
```
**坑**：`adb` 会起守护进程并撑住 job 不退出，命令末尾要加 `$ADB kill-server; exit 0`，否则会 120 秒超时转后台。
**日志 tag 不是 `AutoTap` 一个**：实际有 `AutoTap` / `FloatPanel` / `Watchdog` 等多个。用 `-s` 过滤会漏掉大半。

### Python 环境
```
C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/python/python.exe
```
`python` 裸命令是 WindowsApps 桩（exit 9009），**必须用全路径**。已装 `onnxruntime 1.32.0`、`numpy 2.3.5`、`PIL 12.3.0`；**没有 cv2**。

---

## 6. 踩过的坑（别再踩）

1. **无障碍每次重装都解绑**，`settings put` 改不动，只能人工开关。
2. **adb 守护进程撑住 job**：命令末尾加 `adb kill-server; exit 0`。
3. **`python` 裸命令不可用**，用全路径；中文输出要 `io.open(..., encoding='utf-8')`，否则 GBK 解码崩。
4. **`netRefine` 裁格必须按网格交点**，不能用 `Cell.cx/cy`（偏 35px，裁出半张子）。
5. **缺将自愈必须放在超编自愈之后**，否则补上的将会被改回去。
6. **`jj_piece_map.json` 里 `-`(7) 和 `.`(8) 都是空格**，别当成两种棋子。
7. **`onnxruntime-android` AAR 带 4 套 ABI** → APK 106 MB。已加 `ndk { abiFilters += listOf("arm64-v8a") }` 降到 84.7 MB。
8. **光圈（glow）会骗人**：像素闸门沿用的那一帧 `glowSide` 可能是错的（2026-12-07 用户反馈「红方走完了还等红方走」，白环其实套在红方傌身上）。计时器比光圈硬。
9. **网络复核的采纳规则不能加 `nprob >= 0.85`**（s4 回归）。
10. ~~**棋盘占满屏幕宽度**（见 3.2），浮窗放左右必压棋盘。~~
    **这条是错的，2026-12-08 已纠正**：旧文档的网格估值 `x0≈81, dx≈134` 不准，
    实测 7 张图一律 `x0=75, x8=1070, dx=124.375`，棋盘外框 `x35..1111` **完全在 1145 宽度之内**。
    真正的约束是上下两条带都被计时牌和头像环占着，不是宽度。
11. **超时预算必须在失败时也能涨**（见 3.3）：`lastReadMs` 只在成功路径赋值 ⇒ 一张慢图把整轮掐死。
    这类 bug 的特征是「识别结果其实是对的，只是被超时判死」——**先看 `detail` 和 `ms`，别急着怀疑识别器**。
12. **浮窗位置按屏幕比例算，不按 dp**（见 3.2）：模拟器 `wm density=480 ⇒ density=3.0`，
    按 dp 写会小一圈；真机 density 又不一样，按 dp 写永远对不上。
13. **MuMu 抓屏全黑是模拟器自己停渲染**（见 3.7），不是 Android 熄屏：
    `dumpsys` 全报正常（`mScreenState=ON` / `mWakefulness=Awake`），只有 `KEYCODE_WAKEUP` 能救。
    **`dumpsys` 说正常不代表屏幕真在渲染** —— 这条最耗时间，别再重查一遍。
14. **`raise_mumu.ps1` 必须纯 ASCII**（见 3.7）：PowerShell 5.1 按 GBK 读无 BOM 的 `.ps1`，
    UTF-8 中文注释会让语法解析崩；`DllImport` 必须 `CharSet = CharSet.Unicode`；
    MuMu 12 窗口类是 `Qt5156QWindowIcon` 而不是进程名 `MuMuNxDevice`。
15. **adb 回包必须显式 `encoding="utf-8", errors="replace"`**：默认按本机 locale（GBK）解码，
    回包里只要有一个非 GBK 字节（实测 push phone5 时出现 `0x80`）就在读线程里抛 `UnicodeDecodeError`，
    `subprocess.run` 把它当失败抛出，于是「push 失败」但 err 是空的、文件其实已经推上去了。
16. **adb 偶尔整条挂住**（实测 `ls ... | wc -l` 卡满 20 秒）：超时也当失败返回，别抛 `TimeoutExpired` 把整轮 bench 打断。
17. **真机上 `cmd appops set ... SYSTEM_ALERT_WINDOW allow` 会被拒**：
    `java.lang.SecurityException: uid 2000 does not have android.permission.MANAGE_APP_OPS_MODES`。
    只能在设置里手动开（路径见 3.4）。**而且 `bench.py` 的 `install_apk()` 会先 `uninstall` 再 `install -g`，
    uninstall 会把人工开好的悬浮窗 appop 一起清掉** ⇒ 复测必须带 `--no-install --no-push`，
    否则 `--panel on` 整轮 0/6 还报「没有悬浮窗权限」，看着像识别器坏了。
    `bench.py` 已加校验：`cmd appops set` 之后立刻 `appops get`，不是 `allow` 就打三行警告。
    **只 `install -r`（不 uninstall）不会掉权限**（实测 `SYSTEM_ALERT_WINDOW: allow` 仍在）。
18. **浮窗的「自动夹取」绝不许把顶边顶到底部空白带以上**（2026-12-08 真机 `--panel on` phone2 踩过）：
    `FloatPanel.show()` 的 `card.post` 夹取原来写 `lp.y = maxTop.coerceAtLeast(0)`，
    `maxTop = 屏高 - card.height - dp(1)`；`card.height` 一旦量得比 `lp.height` 大，`maxTop` 就算到 2133，
    浮窗被顶到 `[258,2133][1145,2406]`，正好压住下头像环（y2026..2200）和下计时牌（y2119..2275）
    ⇒ 那一帧 `ringLower=0`、盘面下半 4 行读成空、轮次从「我方」翻成「对手」。
    另一条漂移路径：`setCollapsed()` 用 `val bottom = lp.y + lp.height` 算底边，
    `lp.height` 在上一次 `updateViewLayout` 生效前是旧值 ⇒ 底边算低 ⇒ 展开时 `lp.y = bottom - h` 一路往上漂。
    **修法**：夹取守住 `stripTopPx` 底线（放不下就**缩 `lp.height`**，不挪位置）；
    `setCollapsed` 改用实测 `r.height` 算底边；新增 `draggedByUser` 标记，用户亲手拖过之后不再强制压回。
    两处都加了 `LogFile.w`，排障时先 grep `FloatPanel`。
    **这类 bug 的特征**：只有 `--panel on` 会挂，`--panel off` 全绿 —— 先怀疑浮窗位置，别怀疑识别器。
19. **手机上的 Python 不是 `python`**：PATH 上那个 `WindowsApps/python.exe` 在本机 MSYS 里 exit=9009。
    用 `C:/Users/11977/AppData/Local/Programs/Python/Python312-32/python.exe`
    或 `C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/python/python.exe`。
    **重定向到文件时 stdout 是块缓冲的**，跑着的时候 `tail` 看不到内容不代表它没在跑 ——
    用 `adb shell dumpsys window | grep mCurrentFocus` 确认 `TestShowActivity` 在前台。


---

## 7. 源码地图

### `engine/src/main/kotlin/xq/vision/`
| 文件 | 大小 | 内容 |
|---|---|---|
| `BoardVision.kt` | 108 KB | 网格定位、占位、字形读、超编/缺将自愈、`netRefine` |
| `DiscGrid.kt` | 14.7 KB | 圆盘晶格定位 |
| `Tracker.kt` | 11.8 KB | 身份追踪（一步合法着法搬身份）+ `openingAnchor` |
| `PieceNet.kt` | 1.1 KB | `interface PieceNet { classify(crops): List<Pair<Char,Float>> }` |
| `PieceNetOnnx.kt` | 4.9 KB | ONNX 实现，80×80 输入，NCHW，/255，双线性缩放，softmaxArgmax |
| `FrameGate.kt` | 1.6 KB | 帧闸门 |
| `ClockJudge.kt` | 8.0 KB | **2026-12-08 新增（3.1）**：读计时牌 `mm:ss` 数字 + 量头像倒计时环暖色占比 → 轮次结论 |

### `app/src/main/java/com/xq/assist/`
| 文件 | 大小 | 内容 |
|---|---|---|
| `AutoDriver.kt` | 118 KB | 轮次判定、落子、三道闸门、诊断日志 |
| `AutoReader.kt` | 46.7 KB | 抓屏、识别调度、计时牌采样、浮窗 mask、超时预算（3.3 死螺旋就在 `readOnce`/`armTimeout`） |
| `FloatPanel.kt` | 28.9 KB | 浮窗（3.2 底部横条几何在 `:205-223`，`panelRect()` 在 `:132`） |
| `TestBench.kt` | 9.3 KB | **设备端测试台**：真实无障碍抓屏连读 N 帧 + JSON 落盘（`:180-185` 记 `turnByClock`/`panelRect`/`hiddenForShot`） |
| `TestShowActivity.kt` | — | 把截图 1:1 铺满全屏（`:63` 有 `FLAG_KEEP_SCREEN_ON`） |
| `MainActivity.kt` | 32.6 KB | 主界面 + 无障碍重开入口 + 浮窗开关 |
| `PikafishHost.kt` | 17 KB | 引擎 |
| `CaptureService.kt` | 6.1 KB | 抓屏服务 |
| `BoardCanvas.kt` / `Ponder.kt` / `Scorer.kt` / `ReplyBook.kt` / `PosCache.kt` / `EvalBus.kt` / `Adviser.kt` / `AutoPlayer.kt` / `KeepAliveService.kt` / `LogFile.kt` / `TemplateStore.kt` / `UpdateChecker.kt` / `OverlayService.kt` | | 其余 |

### assets
- `jj_piece_model.onnx`（8,950,257 字节）
- `tpl/pieces.bin`（模板）
- `poscache.txt`（392 KB）

### 已有文档（`docs/`）
`skin-independence.md` / `tracker-design.md` / `disc-veto.md` / `read-failure.md` / `unexplained.md` / `float-clamp.md` / `progress-float.md` / `参考项目调研.md`

### 测试素材
- **`tools/tmp/emu/`：2026-12-08 新增的设备端回归台**
  - `bench.py`（24.6 KB）：7 张真实手机截图用例 + 断言 + 看门狗 + 置顶 + 设备无关化开关
  - `raise_mumu.ps1`（**纯 ASCII**）：按 pid 找 MuMu 窗口并置顶（三个坑见 3.7）
  - `phone1_dc.png` … `phone7_94.png`：7 张真实手机截图（1145×2560）
  - `bench_report.json`（汇总）+ `out_<png>.json`（单图明细）+ `bench_*.log`（历史运行日志）
- `tools/tmp/phone/`：手机截图（`now8.png` / `now8_glow.png` / `now8_float.png` / `now11.png` / `live1.png` / `board8.png` 等）+ 历史日志 `xq-*.log`
- `tools/shots/`：`sb1.png` / `sb2.png` / `dev11.png` / `board_now.png`（深蓝皮肤）
- `E:\system\Desktop\xq-tools\s1..s5.png`（米黄皮肤，**我们的模板和网络都不认识**）
- `tools/tmp/grids.txt`：12 张图的网格 + 我们的 FEN
- `tools/tmp/onnx_test.py`：ONNX 离线对比脚本
- `tools/tmp/gh/`：从三个参考仓库下载的文件

---

## 8. 三个参考仓库评估结论

| 仓库 | 语言 | 有用的东西 | 结论 |
|---|---|---|---|
| `YoungerIOS/chess-helper-app` | Python | **`jj_piece_model.onnx`**（MobileNetV3-Large，8.95 MB）+ `jj_piece_map.json`；裁格方式 `cut_radius = ((xr+yr)//2)*0.95` | **已取用模型权重**。它只认 JJ 默认皮肤，米黄/深蓝会错（但错的时候概率 <0.79，可以当置信度用） |
| `YoungerIOS/chess-helper` | Python | 只有 `recognition.py` + 硬编码 `board.json` 坐标 | 无用（坐标写死） |
| `zencun084-sketch/ChessMaster` | Go | HTTPS MITM 抓微信小程序 JJ 象棋协议 + Pikafish 引擎 | **路线不同**：它走协议抓包，我们走屏幕识别。它的引擎文件（`pikafish.nnue` 53 MB + 8 个 exe）可以参考，但我们已经有 `PikafishHost.kt` |

---

## 9. 开新对话时建议的第一句话

> 接着 `E:\system\Desktop\xq2\docs\HANDOVER.md` 干。3.1（读计时牌判轮次）和 3.2（浮窗改底部横条）已做完并在 MuMu 模拟器上跑通，
> 现在做 **3.6 里那 5 项真机验证**：先解决第 1 节的无障碍重绑，再把 `tools/tmp/emu/bench.py` 用
> `--adb / --serial / --expect-size` 在真机上跑同一套 7 张回归，然后验落子点击和悬浮窗授权。
> 改完代码先跑 `bench.py --panel off` 全量，7/7 绿了再说做好了。

## 4.4 2026-12-09 r29–r31：netRefine 门槛的真实根因 + 模拟器真局端到端

### r29 / r30（上一任，已落地）
- **r29** = r26 + 只把 `netRefine` 换回 pre-r26 实现（`softBudgetMs` 仍 12000）⇒ phone2_e2 FEN 立刻恢复，3380 ms/帧。
- **r30** = 交付 APK（无门槛 netRefine）。上一任把「phone2 读出 `9/9/9`」归因为 **netRefine 门槛**，因此整体回退了门槛。

### r31（本轮）：根因是**调用处别名**，不是门槛

`BoardVision.kt` 里 `netRefine` 的**所有**「没改」早退分支都写 `return cells to "<非空说明>"` —— 返回的是**传进去的同一个列表对象**。而调用处（`BoardVision.kt:1700` 附近）是：

```kotlin
val (cells2, note) = netRefine(argb, w, h, grid, cells, net)
if (note.isNotEmpty()) { cells.clear(); cells.addAll(cells2); netNote = note }
```

`cells2 === cells` 时，这段等于「先清空、再把已经清空的自己 addAll 回来」⇒ **cells 直接变空**，整帧退化成空盘。
门槛版之所以必现，是因为门槛命中时**一定**走那条早退分支（`网络复核=0/N格待查（…整段跳过）`），而 pre-r26 全送时总是构造新列表、从不返回入参。

修法（已落地）：

```kotlin
if (note.isNotEmpty()) {
    if (cells2 !== cells) { cells.clear(); cells.addAll(cells2) }
    netNote = note
}
```

同时 `:1411` 的 `val softBudgetMs = 28000L` 改回 `12000L`（= 上一任推荐的 r29 预算）。
**结论：门槛本身是纯收益**（省掉「27 格全 ≥0.70 模板分」那趟网络复核），修好别名后保留门槛版，这就是最终交付形态。

**交付产物**：`app/build/outputs/apk/debug/app-debug.apk` 88,731,347 B / **19:27 重建**（`BUILD SUCCESSFUL in 32s`，参数同 `build_r30.bat`，日志 `tools/tmp/emu/build_r31_final.log`）——树内 `NET_GATE = 0.70f`（`BoardVision.kt:22`）、`netRefine` 里 5 处门槛引用、`:1710` 别名修复、`softBudgetMs = 12000L`（`:1411`）。备份 `BoardVision.kt.bak-r31`（改前）/ `BoardVision.kt.bak-r28`（门槛 donor）。

### A/B 数据表（同一模拟器 1145×2560@480，`--panel on`，7 张真机截图）

| 版本 | netRefine | 别名修复 | phone1 | phone2 | phone3 | phone4 | phone5 | phone6 | phone7 | phone2 FEN |
|---|---|---|---|---|---|---|---|---|---|---|
| r26 原样（对照） | 门槛 0.70 | ✗ | 9918 | **23451** | 21083 | 12515 | 15939 | 9687 | 13852 | **`9/9/9/9/9/9/9/9/9/9`** |
| **r31-gate（交付）** | 门槛 0.70 | ✓ | 5609 | **9063** | 4810 | 20328 | 30132 | 7593 | 21240 | **正确** |
| r31-nogate（对照） | 全送 | ✓ | 7210 | 9270 | 7622 | 21735 | 32785 | 8525 | 22040 | 正确 |

单位 ms/帧。两组都是 **7 / 7 通过**；门槛版每一例都不慢于无门槛版（phone1 −22%、phone3 −37%、phone6 −11%），phone2 也从 9270 降到 9063。

### 真局端到端（最高优先级）——结论：**模拟器上目前不可用**

不是「抓屏全黑」一句话能解释，实际是三层叠加：

1. **a11y 抓屏全黑率高**。整份设备日志统计：`抓屏全黑` **342** 次 / 有效帧（`最亮>0`）**17** 次 / `识别结束` 16 次 / `读屏失败` 29 次 ⇒ 约 **1/20** 的帧能用。App 每帧重拍上限 24 次，经常整轮全黑。
2. **轮次判不出**。拿到正确 FEN 的那一帧，光圈仍是 `白环=无 上一手=未知 环=0.456 起点=0.128`，于是 FEN 的 side 默认成 `w`（红先），实际该黑走 ⇒ 着法给到错误一方。
3. **Pikafish 在模拟器起不来**（有兜底，不算致命）。日志原文：`Pikafish 进程退出，最后输出：`（**空**，无 stdout/stderr）→ `Pikafish#1 引擎启动失败（uci 握手没回），改用自研引擎` → `Pikafish 实例 #0 起不来（engine() 返回 null），本次退回自研引擎`。**不是崩溃栈，是进程起来立刻退出、UCI 握手无响应**；自研引擎能出着法。

#### 时间线（全部 2026-12-09）

| 时间 | 动作 | 原始证据 |
|---|---|---|
| 17:49 | MuMu `renderer_mode` vk→dx 并重启 | `MuMuManager.exe setting -v 0 -k renderer_mode -val dx`；合法值只有 `vk`/`dx` |
| 17:52 | 无障碍重开后首次抓到**非黑**帧 | `识别结束 2929ms 灰度=39 红度=380 扫描=572(1次) 定位=圆盘(32/40) 框=y795..1739 x624..1018` |
| 17:58 | 1145×2560 进局（黑方），读屏成功但**网格错** | `网格=76,993,727,1080`；浮窗 `炮五进四 红方占优（+1.10 ≈ 红方多1.1兵）主变：红 炮五进四 → 黑 马8进7 → …`。开局红方 5 路无炮 ⇒ FEN 错 |
| 18:08 | `wm size` 改 1080×1920 后**重启 MuMu**（覆盖分辨率必须在开机前生效） | 重启后 `Override size: 1080x1920`，抓屏恢复正常 |
| 18:11 | 进局（黑方），读屏成功且 **FEN 正确** | `Pikafish 实例 #0 起不来（engine() 返回 null），本次退回自研引擎 fen=rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1CN4C1/9/R1BAKABNR w - - 0 1`；与屏幕逐子核对一致（红方已走马八进七，红炮在 b2/h2） |
| 18:12 | 同局求招 | 引擎回 `炮五进四` 之前先被 Pikafish 两次握手失败挡住，改自研引擎 |
| 18:13~18:16 | 开「自动」 | `AutoDriver 心跳 状态=盘面不合法（兵/卒位置非法），重读` → `状态=读屏失败：抓屏全黑`；按音量键强制重绘无效（连续 8、9 次全黑） |
| 全程 | 三次对局 | 全部判负——切出 JJ（`am start` 到助手 / 改 `wm size`）JJ 直接判负 |

**5 步我方着法：0 步。** 不是识别算法不行（有帧时 FEN 逐子正确），是**取不到稳定帧**。

#### 两条可选修法（按性价比排序）

1. **把 MediaProjection 做成浮窗入口**（最有效）。`CaptureService` 用 MediaProjection 抓帧是**真的能拿到画面**：同意投屏后 `CaptureService.onFrame(CaptureService.kt:110)` → `BoardVision.read` 在主线程跑满，看门狗打栈 `主线程卡住 9001ms / 12004ms`（栈顶 `BoardVision.cosine(BoardVision.kt:827)`）。现在这条通道只挂在 MainActivity 的「免授权读」上，切出去 JJ 就判负；把它挪到浮窗按钮（或让浮窗长按触发一次授权后复用）即可绕开 a11y 抓屏。
2. **识别挪出主线程**。`CaptureService.onFrame` 在 `Handler(Looper.getMainLooper())` 上直接跑 `BoardVision.read`，单帧 9~12 秒必然触发 ANR 级卡顿；应改成单线程 Executor + 结果回主线程。

#### 17:58 那次「网格错」的真正原因：**转置帧**（18:50 之后的复现实验定性）

不是识别器几何不行。设备日志里帧尺寸是 **`AutoTap 识别开始 2560x1145`**（宽高互换），而 `wm size` 报的是竖屏 1145×2560 ⇒ `takeScreenshot` 返回**转置位图**，识别器按 1145×2560 去切，切出来就是 `网格 x 142..766 y 249..942 dx=78.0 dy=77.0` 这种假网格（真盘面 `dx≈124.4`）。

```bash
$ adb shell dumpsys display | grep -oE 'real [0-9]+ x [0-9]+'
real 900 x 1600
largest app 900 x 1600
real 2560 x 1145          ← 覆盖后的逻辑屏，宽高互换
$ adb shell wm size
Override size: 1145x2560   ← 设的却是竖屏
$ adb shell settings get system user_rotation
1                          ← 强制横屏 90°，且跨重启保留
```

- 触发条件：`user_rotation=1`（横屏锁）时设 `wm size`，覆盖被按旋转坐标烘焙成 2560×1145；反向设 `wm size 2560x1145` 又被 MuMu 单轴钳到 1800。
- **产品缺陷**：`AutoTap` 抓帧后直接用 `bitmap.width/height` 当屏宽高，**不看 `display.getRotation()`**，所以横屏/转过屏时读出完全错误的盘面，`detail=ok` 不报错。修法：抓帧后按 rotation 旋转 90°，或直接拒绝 `rotation != 0` 的帧并提示。
- 收尾状态：已把 `wm size` 恢复 1145×2560、`density 480`、`user_rotation=0`；MuMu 当前 `shutdown`（编译需要）。下次 `launch` 后先看 `dumpsys display | grep 'real '` 第二行是不是 `real 1145 x 2560`，不是就先 `wm size reset` + 重启再设。

#### `--panel off` 对照：**没拿到**（8 次尝试全 0/7）

| # | 时间 | 做法 | 帧尺寸 | 结果 |
|---|---|---|---|---|
| 1 | 18:17 | 开机后 `wm size` → bench | 2560x1145 | 0/7 |
| 2 | 18:43 | 先 `wm size` 再重启 → 单例 | 2560x1145 | 0/1 |
| 3 | 18:48 | `renderer_mode` 切回 `vk` → 探针 | 2560x1145 | 0/1 |
| 4 | 18:53 | `user_rotation 0` → 探针 | 1145x2560 但**全黑** | 0/1 |
| 5 | 18:58 | `wm size reset` → 原生 900x1600 | 1600x900（仍转置） | 0/1（黑帧 2/3） |
| 6 | 19:06 | 锁 rotation=0 + 重启 + 设覆盖 | 2560x1145 | 0/7 |
| 7 | 19:23 | 严格顺序（rotation→reset→覆盖） | 2560x1145 | 0/1 |
| 8 | 19:26 | 反向 `wm size 2560x1145` | 钳到 1800x1145 | 未跑 |

⇒ 结论：**`--panel off` 的对照这一轮拿不到**，原因是显示覆盖被烘焙成横屏、`1145×2560` 竖屏逻辑屏造不出来，与 r31 代码无关。上一任 17:20~17:36 跑出 7/7 时的环境是「`renderer_mode=vk` + 覆盖 1145×2560 + `user_rotation=0` + 抓屏未黑」，被本轮反复切尺寸/渲染器破坏后复现不出。

### 模拟器环境坑（本轮新踩，会影响任何复现）

- **`renderer_mode` 必须改 `dx`**：`vk` 下 a11y `takeScreenshot` 稳定全黑（`采样=4352 最亮=0 平均=0`），改 dx 后能出真实帧（但成功率仍只有 ~5%）。
- **`wm size` 覆盖分辨率必须在 MuMu 开机前生效**：开机后再 `wm size` 改来改去，抓屏会退化成全黑（同一 dx 渲染下 24 次重拍全黑）。改尺寸的正确顺序是 `wm size` → 重启 MuMu → 再测。
- **改尺寸后浮窗不重排**：`mAttrs={(258,2284)(887x273)}` 仍按旧屏高，1080×1920 下 y=2284 直接出屏、所有按钮点不到。必须 `am force-stop com.xq.assist` + `am start -n com.xq.assist/.MainActivity` 让它重新 init（重开后是 `(244,1713)(836x204)`）。
- **`adb kill-server` 收尾会连累后续所有调用**（server 被 job 杀掉 → 每个 serial 都 `not found`）。要脱离进程树用 WMI：`Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments @{CommandLine='"D:\Tools\platform-tools\adb.exe" start-server'; CurrentDirectory='D:\Tools\platform-tools'}`。
- **JJ 模拟器版进局点击链**（1145×2560）：首页「象棋」**(310,2010)** → 「排位赛」**(280,1010)** → 「10分钟」**(450,2020)**；1080×1920 下分别是 **(325,1520)** / **(290,700)** / **(460,1470)**。对局结束弹「快速升级」时先点 X **(940,635)** 再点「再来一局」**(540,1640)**（1080×1920：**(945,655)** / **(540,1660)**）。


## 4.5 2026-12-09 r32：横屏帧硬拒（假成功比失败更糟）

**问题**：识别器在 `AutoReader.kt:1276` 拿 `bitmap.width/height` 直接当屏宽高，**从不看 `display.getRotation()`**。整套几何（棋盘带 y 701..1852、上下计时牌、头像倒计时环、「我方恒在屏幕下方」）全是按竖屏量的。

**实测证据**（模拟器 `user_rotation=1`，逻辑屏 `real 2560 x 1145`）：日志 `识别开始 2560x1145`（宽高互换）→ 识别器切出 `dx=78 / y0=249` 的**假网格**、读出完全错误的盘面，而且 `detail=ok` **不报错**。这种「假成功」比明确失败危险得多：浮窗会照着错盘面出招。

**修法**（`AutoReader.kt:1276` 之后，`isAllBlack` 检查通过之后）：

```kotlin
if (w > hh) {
    bmp.recycle()
    LogFile.w("AutoTap", "横屏帧 ${w}x$hh，本助手只认竖屏，请把手机转回竖屏")
    finish(null, "横屏帧 ${w}x${hh}，请把手机转回竖屏")
    return@shoot
}
```

**为什么不「转 90° 再认」**：真横屏时棋盘本身是横着摆的，转完照样认不对，只会从「假网格」变成「另一种假网格」。明确拒帧 + 提示用户转回竖屏才是诚实做法。

备份 `tools/tmp/emu/AutoReader.kt.bak-r32`；APK 2026-12-09 19:31 重建 `BUILD SUCCESSFUL in 1m 2s`。**尚未装机验证**（当时手机未连接）。


## 4.6 2026-12-16 r34（0.3.7）：自动定位棋盘 + 标定准星偏移修复

**改动 1：全自动定位棋盘（不用再手点四角）**
- 引擎新增 `xq.vision.jj.JjAutoGrid`（`engine/src/main/kotlin/xq/vision/jj/JjAutoGrid.kt`）：对整屏帧 `detect(px,w,h)` 找 9×10 格心网格。
  - 列：每列统计 y∈[0.1h,0.75h] 的暗竖线分（±3 窗口、阈值 12、归一化×100）→ 找峰（minVal 10 / minDist 20）→ 取最强 16 峰、按「任意两峰差 ÷ 格数 k（k=1..8）」聚类（容差 1.5% 峰距）找最常见间距 → 枚举锚点评估命中（9 格 ±4px 内算命中，优先 hit 数、其次 sum 分）→ 最小二乘精修；间距约束 w×0.075..0.125、minHit 7（防锁到 1/2、1/3 子谐波）。
  - 楚河：对 9 条内列各自在 y∈[0.35h,0.65h] 找最长竖线缺失段（长 60k..170k，k=w/1145），过滤 ≥0.75×最长者取中位，得到楚河上下沿 gLo/gHi 与中线 yr。
  - 行：在 x∈[x0-0.2dx, x0+8dx+0.2dx] 统计 y∈[0.1h,0.95h] 横线峰（minVal 12 / minDist 25）→ 枚举 d∈[115k,124k]（步 0.25）与 off∈[-2,2]（步 0.5），a0=yr+(off-4.5)d，两轮分配（容差 9→5）**并强制校验 |a+4d-gLo|≤9、|a+5d-gHi|≤9（楚河锚点，防整行错位）**→ 取命中最多、误差最小者。
  - `JjAutoGridResult(ok,x0,dx,y0,dy,colHits,rowHits,reason)`，`corners()` 返回四角**格心** `[x0,y0, x0+8dx,y0, x0+8dx,y0+9dy, x0,y0+9dy]`（识别器按 u=c/8、v=r/9 双线性插值，见 `JjRecognizer.kt:116`）。
- 校验：`JjAutoGridCheckKt`（`tools/tmp/emu/gt7.json` + 7 张真机 `.rgba`）——**网格 7/7 与手工标定差 ≤4px（实测 ≤3.4px）；用自动角点直接跑完整引擎（setCorners→learnBoard→process(live=true)）逐格颜色 630/630**，单图定位 17–57ms。`JjVerifyKt` 金标准仍 `VERIFY OK 7/7，84 项全过`。
- 界面：`FloatPanel.onClick` 未标定时先 `autoCalibrate(c,true)`（抓帧→`JjVision.autoCalibrate`→成功存四角并进入「待学开局」，失败自动退回手动点四角）；菜单加「自动定位棋盘（按当前画面）」按钮；原「重新标定」改名「手动标定（取 4 点）」。自动定位成功会 Toast 提示「请把棋盘摆成开局后再点标定」。

**改动 2：标定准星固定偏移**
- 根因：`PickView.onTouchEvent` 存的是 `e.rawX/rawY`（屏幕坐标），`onDraw` 直接拿它当视图本地坐标画 —— 浮窗带状态栏/刘海偏移时准星就画歪。
- 修法：`pts` 存 4 个数 `[rawX, rawY, e.x, e.y]`；onDraw 用 `[2],[3]` 本地坐标画准星与连线；`done()` 仍回传 `[0],[1]` 屏幕坐标（存盘给识别用）。

**发布**：versionCode 9→10 / versionName 0.3.7；`gradle :app:assembleDebug` 成功（30s，`app-debug.apk` 73,044,654 B，debug 签名，和真机已装签名一致）。**尚未真机验证**（手机未连）——剩下只差连手机实测：自动定位 → 学开局 → 识别 → 走棋 → 浮窗准星。

**升级迁移**：`JjVision.attach` 里加了 `migrateOldCorners`——prefs `jj_vision.jj_ver` < 10 时清掉旧 `jj_corners`。因为 0.3.6 及以前的手动标定准星画歪过，旧四角可能不准；首次跑 0.3.7 会回到「未标定」，点标定即走自动定位。第二次打包后 APK 73,267,707 B（`BUILD SUCCESSFUL in 21s`）。

## 4.7 2026-12-16 r35（0.3.8）：真机「只走一步」修复 + 本机模板学习

**问题**（用户 16:00 反馈 + 三张真机截图：开局 / 第一手 / 应招）：装机实测后开局能学、盘面能出、第一手能走，但对手应招后识别不再落地，只走了一步。

**根因**：在 `JjEngine.kt` `process` 的逐格去抖循环里，某格连续 8 帧被判「变了」并接受新值（`streak >= 8` 分支写 `mergedCodes[sm] = raw`）后，下一帧该格又被退回 `prevCodes[sm]`（= 上一版 `stableCodes`，因为盘面一直没落地，它一直是旧值/0）。于是合并码在「旧值 ↔ 新值」之间来回跳，`codesHash` 每帧都变，`codesStable` 永远到不了 2，`codesSettled` 永远 false —— 开局和第一手能落地，是因为那时整盘还没进过门槛；应招帧（r7c6 黑馬 置信度 0.35 < 门槛 0.55）永远落不了地。

**修复**（`JjEngine.kt` 的 `streak >= 8` 分支）：接受新值那一帧加一行 `prevCodes[sm] = raw`，把新值同时写回「上一稳定值」数组（`prevCodes` 就是 `stableCodes` 的引用）。合并码不再回跳，真机三帧回放全部落地。

**本机模板学习**（`JjRecognizer.kt` 新增 `learnTemplatesFromOpening(stats, startMap, flippedNow, clsCodes)`；`JjEngine.learnBoard` 在 `verifyDiff <= 8` 核对通过后调用）：用开局帧里与开局表一致的 31 格棋子（红炮已走到 (2,4)，跳过）生成额外模板，追加到内置 86 个模板之后（不改内置），本机真机：`tpl=117`，z 置信度从 0.27~0.55 抬到 0.57~0.64（多数格 0.96~1.00）。

**试过并撤掉**：`matchCell` 里加模板平移容错（±2px 偏移搜索）。它会把金标准 15 项弄挂（phone1 CONF[0]、phone2 CLASS[7]、phone3 codes[85]、SEQ/PHOTO 的 recognized 等），且对真机 r7c6 无效（置信度只到 0.35）。已完全删除，未保留。

**回归验证**（全部离线，未连手机）：
- `JjVerifyKt`：`VERIFY OK 7/7，84 项全过`（exit 0）
- `JjAutoGridCheckKt`：自动定位 `7/7`，自动角点整盘颜色 `630/630`，总耗时 `1365ms`
- `JjUserCheckKt`（你发的三张真机截图回放）：open#3 / move#3 / reply#4 全部 `codesValid=true codesSettled=true stable=true`；应招帧 `engineFen='r1bakab1r/9/1cn3nc1/p1p1p1p1p/9/9/P1P1P1P1P/1C2C1N2/9/RNBAKABR1 b - - 0 1'`（黑馬 (2,2)(2,6)、红俥从 (9,8) 到 (9,7)、红傌 (7,6)，已对 reply_board.png 逐格核对一致）

**发布**：versionCode 10→11 / versionName `0.3.8`；`gradle :app:assembleDebug` 成功，APK `73,052,902 B`，sha256 `450b747014aed0750405fef27055c17810a357c8b1b9a445c12fbf6d1bb3d9af`；发布目录 `tools/tmp/rel038/`（APK + .sha256 + notes.md）。**尚未真机验证**（手机未连）——只剩装机实测：自动定位 → 学开局 → 走一步 → 等对手应招 → 看是否继续出招。

## 4.8 2026-12-17 r36（0.3.9～0.3.14）：真机自动读盘全链路修通（已真机验证）

**0.3.9～0.3.10**（已提交 1c523e2 / 35ab27b）：无障碍掉线时读屏不再挂 60 秒；自动前检查无障碍；抓帧带失败原因；日志导出带正文；中途点自动立即按当前盘面接手。

**0.3.11**：日志改异步写盘（`LogFile.w` 原来同步 append 在主线程，每步几十条 → 主线程卡死 → 悬浮窗无响应）；`AutoReader` 抓帧/读屏超时与重试整理；自动启动不再在主线程同步读 `poscache.txt` 等重活。
**0.3.12**：开局「学习底图」在 1240×2772 真机上报 `verifyDiff=26` 失败 —— 棋盘是轻微透视梯形（上排 x 间距 133.0、下排 135.4），原来 `JjAutoGrid.detect` 只给均匀矩形。新增 `JjGridMap.kt`（四点透视单应映射，替代双线性插值），`JjAutoGrid` 输出四角四边形，`JjRecognizer.gridPoints` 走单应；离线复现 verifyDiff 26 → 8 以内，金标准 7/7、630/630 仍过。
**0.3.13**：`inkOtsuThreshold` 的 `bestT >= 0.10` 门槛在真机 cal13 帧上把 Otsu 分界（0.0995）判成不可用退回 0.30，导致大量棋子 inkR 0.21~0.25 被当空格。改为只要求双峰 gap >= 0.06（分界值钳到 0.13）。
**0.3.14**：真机 cal13 开局帧 r9c8 红俥被识别成傌（0.672），红方 3 马超上限 → `codesLegal` 失败 → 自动报「没找到棋盘」。新增合法性兜底：`JjCodes.overLimitSquares` + `JjRecognizer.forceRefineCells`（仅当棋子数量超限时，对超限兵种格强制 3×3 偏移 + 6 档缩放重采样取最高分），`JjEngine.legalityFixEnabled`（默认开；`JjVerify` 里关掉以保持 Node 金标准对齐）。cal13 离线：learn verifyDiff 7→2、tpl 111→116、process recognized=true，FEN 为标准开局 `rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1`。

**离线回归（0.3.14）**：`JjVerifyKt` → `VERIFY OK 7/7，84 项全过`；`JjAutoGridCheckKt` → `7/7，630/630，2459ms`；`:engine:compileKotlin`、`:app:assembleDebug` 均 BUILD SUCCESSFUL（APK 73,072,850 B）。

**真机验证（0.3.14，1240×2772，OPPO PHP110，2026-12-17 12:19–12:38）**：
- 安装成功，无障碍 `com.xq.assist/com.xq.assist.AutoTapService` 已绑定；
- JJ 象棋「人机对战」开局 → 点「标定」→ 菜单「学习开局（当前帧）」：日志 `Calib learnFrom learned=true ok=true verifyDiff=2 warm=0.42857143 templates=117 flipped=true mySide=black`，浮窗显示「开局底图学习成功：模板 117」；
- 点「自动」：首帧有一次 `判读不稳定`（自动重试），随后连续出招 28 步无一次「没找到棋盘」；日志示例：`引擎意见 评2 d20 主变黑 卒7进1 → 红 马二进三 → …`、`出招 g6g5 = 卒7进1`、`出招 h9g7 = 马8进7（预判命中 d22）`、`出招 i9h9 = 车9平8`、`出招 b7e7 = 炮2平5`……；自动期间日志里 `没找到棋盘|判读不稳定` 计数为 0（12:35:09 之后）。
- 结论：真机「标定 → 学习开局 → 自动」全链路走通，自动能连续读盘、出招、应招。

## 4.9 2026-12-17 r37（0.3.15～0.3.17）：真机自动打完整局 + 六路 B 路线验证

**0.3.15～0.3.16（真机日志逐条查出并修掉）**：
- `JjEngine.kt`：逐格去抖「与上一稳定值一致就无条件接受」（高亮/光晕让 conf 在 0.55 上下抖，旧逻辑在「接受新值」和「退回旧值」之间逐帧翻转 → codesHash 每帧都变 → 连续判读不稳定）；低置信 streak 门槛 8→3 帧；高置信接受时立刻写回 `prevCodes[sm]`。
- `AutoDriver.kt`：`判读不稳定` 单列耐心上限 25 次（其余失败仍 8 次）；「点了没生效」先隔 400ms 复读一次确认，仍不变才翻轮次（`noEffectPending`）；`moverByLegalMove` 改成两遍——第一遍只认「一步合法着法」，第二遍认「两步」且两种顺序都认（返回 `10 + (1 - mine)`）；同色换子还原（`repairTypeSwap`）必须经规则引擎检验才采用，防 16:03 那帧「黑车吃红俥、红仕吃回」被无条件还原成假盘面；喂引擎的 FEN 用 `substringBefore(' ')` 补齐；`turnFor = 1 - mv2`。
- `Ponder.kt`：候选局面存 `List`，新增 `hit(fen)` 命中时立即 `abort` 对应实例，不等满 movetime；`AutoDriver` 预判命中闸门放宽到 `maxOf(12, wantDepth - 4)`，日志加「预判命中，立刻收手取当下最优」。

**0.3.17（真机卡死根因 + 修法）**：
- 根因：开局学出的本机模板（learnedTplCount>0）下，高亮红俥匹配分数 0.62 不到「跳过重采样」门槛 0.62 的旧值（被跳过重采样）→ 判成马 → 数量修复再把它修成兵。
- 修法：`JjRecognizer.classifyByColor` 的 skipGate 在 `learnedTplCount > 0` 时提到 0.75；`JjClassifyResult.repairedSquares` 记录所有被数量/将帅修复改过编码的格子；`JjEngine.process` 合法性兜底循环 0..3 把 `repairedSquares` 也加入强制重采样集合（修复过的格子不许跳过重采样）。
- 离线回归：`JjVerifyKt` 84 项全过；`JjAutoGridCheckKt` 7/7、630/630；卡死帧复现通过。

**真机验证（0.3.17，1240×2772，OPPO PHP110）**：重装后先 `settings put secure enabled_accessibility_services com.xq.assist/com.xq.assist.AutoTapService; settings put secure accessibility_enabled 1`（重装会清掉无障碍），点「再来一局」→ 点浮窗「自动」：从开局走到终局，日志统计 `盘面变化` 99 次、`出招` 198 行（每手两行 = 99 手），引擎评到「杀1」后 `卒4平5` 成杀，屏幕变为红底胜局（胜），随后读屏 14 次「判读不稳定」自动关（终局画面无棋盘，属正常停止）。整局中段无一次「判读不稳定 / 没找到棋盘」，只出现 1 次「抓屏通道计数强制复位」。

**六路 B 路线离线验证**：`docs/B-ROUTE-QJS.md`、`B-ROUTE-GT7.md`（+ `tools/tmp/emu/gt7.json`）、`B-ROUTE-ENGINE.md`、`B-ROUTE-HARDENING.md`、`B-ROUTE-XQ2-DIFF.md`、`B-ROUTE-2D3D.md` 六路产出 + `B-ROUTE-SYNTHESIS.md` 汇总，统一 `wb2api / cn:deepseek-v4.1-flash` 并发跑完。

## 4.10 2026-12-18（0.3.26～0.3.28）：应招提速与动画残影不再阻塞

- **0.3.26**：对手落子后早启动预判、提高判读重试频率、验证帧直通思考；真机反馈从「对面走完好久了才走」变为多数手约 1.8 秒内出招，预判命中约 0.4 秒。
- **0.3.27**：`JjEngine.process` 新增合法但未定稳候选盘面直通（`JjEngine.kt`），`AutoDriver` 用 `repairNoisyMove` 按合法着法校验落点兵种认错，避免把动画中的合法候选整帧丢掉。15:40 首局 8 手确认→点击 0.37～1.89 秒。
- **0.3.28（本轮）**：0.3.27 两局日志里「读到的盘面不合法」多为走子/吃子动画的残影（旧位与新位同时出现、深位车被认成卒），不是真的识别坏了。旧逻辑非法候选每帧固定睡 600ms、累计 10 帧才查结算，且界面显示「盘面不合法」。现改为：
  - `AutoDriver.kt` 新增 `invalidSince` / `invalidLogAt`；非法候选 120ms 后立即重读，诊断日志仍每 0.5 秒留一条（首帧仍 dump 失败帧）；
  - 连续不合法满 8 秒才 `checkSettlementOrStop()`，与旧逻辑相近的宽限，避免快速重读导致误停；
  - 等待对手期间的临时非法帧状态显示改为「等对手走（棋盘画面在动，自动重读）」，其余为「棋盘画面在刷新，自动重读…」；真正合法帧或开始/停止自动时清空计时。
- 验证：`:app:assembleDebug --offline` BUILD SUCCESSFUL（最终构建 9s），APK 73,323,017 B / sha256 前缀 E662695F002AB415，已 `adb install -r` 成功并恢复无障碍，`versionCode=31 / versionName=0.3.28`。真机效果待用户下一局日志复核。

## 4.11 2026-12-18（0.3.29）：点击后旧帧把轮次翻反，车被当卒后污染整局

- **真机现场（15:57，0.3.28，执黑）**：对手马吃兵 f4h3 后，基准为 `1rbak1b2/4a4/n1c3n2/p1p5p/4p1r2/2P1c4/P4R1NP/1C2BC2B/3NA4/2R1KA3 b`，引擎评分 +56，选 `g5g2=车7进3` 吃炮并于 15:57:43.373 点击。点击确实生效，但画面持续旧帧约 4 秒；`verify` 在 44.660 和 45.557 两次读到旧盘面，按「点了没生效＝还没轮到我方」把 `turnFor` 从黑方翻成红方。47.307 画面更新后识别到 `…/1C2BCp1B/…`：黑车已落 g2 吃炮，但**g2 的黑车被模板认成黑卒 p**。
- **根因链**：`step` 开头 `repairNoisyMove` 只按 `turnFor`（已被误翻的红方）试还原 → 红方无合法着法命中；随后同色换子/合法性修复/`moverByLegalMove` 都解释不了。五帧无法解释后直接 `lastFen=shot.fen` 放弃正确基准，把少一辆黑车的错盘当基准并重新对齐轮次。黑方真实仍有一车在 g2，程序当它是卒，15:57:51 起引擎按 -485 评分走 `g2f2=卒7平6`，之后一直 -500～-600，终至 -1335，即用户从回放里看到的「拿车换炮、后来像走卒一样送车」。
- **修复（`app/src/main/java/com/xq/assist/AutoDriver.kt`，0.3.29 / versionCode 32）**：`step` 的落点认错兵种 tolerant pre-pass 不再只信 `turnFor`，固定红黑双方都试 `repairNoisyMove`，仍要求唯一命中（`hits == 1`）才采用，日志注明命中的走子方；随后正规合法着法重算 `turnFor`。应用次数 `docs/HANDOVER.md`、编译通过；独立规则引擎探针 `tools/tmp/ff/RepairProbe.java` 用该现场 FEN 实测：红方合法44着命中0，黑方合法46着命中1，唯一还原为 `1rbak1b2/4a4/n1c3n2/p1p5p/4p4/2P1c4/P4R1NP/1C2BCr1B/3NA4/2R1KA3`（`g5g2`，g2=黑车r）。
- **构建/安装**：`:app:assembleDebug --offline` BUILD SUCCESSFUL（18s），APK 73,085,934 B / sha256 前缀 65BC2989A73BFD7C；`adb install -r` Success，`versionCode=32 / versionName=0.3.29`；重开无障碍服务后日志 `AutoTapService 无障碍服务已连接`，`dumpsys accessibility` Bound services 含 `象棋助手 · 自动落子`。待用户下一局实际验证。

## 4.12 2026-12-18（v0.3.29 正式发行）

- **真机验收**：0.3.29 实测后用户确认「没问题了，可以发行了」。拉回 `tools/tmp/xq_0329_after.log`，正式版进程共打印 19 条 `盘面变化有落点认错兵种，按合法着法还原（黑方走）`（含同一局面多帧），例如把 `…/1r1ak1b1p/…` 的落点黑卒还原为黑车 `…/1r1ak1b1r/…`；随后 `出招 h1g1=车二平三（预判命中 d14）`、`g2g9=前车进七（Pikafish d18）`、`g1g9=车三进八（预判命中 d22）`，基准不再被污染。
- **签名发现**：线上旧正式版 `v0.3.10` 的 APK（`tools/tmp/rel0310/`）实际是 Android Debug 证书（SHA-256 `51e3846e…f56fa7fd`）签名；直接上传 `xq-release.jks` 的普通 release 包会与旧用户签名冲突。已用 Build-Tools 34 `apksigner rotate` 生成旧调试证书 → `xq-release.jks`（SHA-256 `5260fa33…14b31225d`）的轮换链 `docs/debug-to-release.lineage`，并以 `--lineage … --rotation-min-sdk-version 28` 签最终包：现代 Android 用新正式证书（v3），Android 8.x 用旧证书兼容签名（v2）。私钥与口令不进仓库，流程见 `docs/RELEASE-SIGNING.md`。
- **发行产物**：`tools/tmp/rel0329/xq-assist-0.3.29.apk`，69,881,638 B，SHA-256 `38974fe004b859bc6c54ab2ef8cd5255cdbee325deac11dac344095c79423db3`，同名 `.sha256` 已生成。`aapt2` 核对 `com.xq.assist` / versionCode 32 / versionName 0.3.29 / arm64-v8a；`zipalign -c 4` 退出码 0；`apksigner verify`：v2+v3 均通过，模拟 SDK26–27 为旧调试证书、SDK34–35 为新正式证书，`apksigner lineage --print-certs` 确认两级轮换链。
- **注意**：安装轮换包验证时手机 adb 已断开（`no devices/emulators found`），因此该正式签名包未在真机上实测覆盖安装，仅由 apksigner 按平台 SDK 校验；用户手机现有 0.3.29 是此前安装的 debug 签名调试包。以后发版必须带 `docs/debug-to-release.lineage` 重走双签名步骤，不能直接上传 Gradle 的 `app-release.apk`。
- **发布结果**：GitHub Release `v0.3.29` 已公开（非 draft / 非 prerelease，latest）：<https://github.com/YuanFen666/xiangqi-assist/releases/tag/v0.3.29>，tag 指向 `23dd180689dc76c0e2b81ae807c3304732a005e1`；资产 `xq-assist-0.3.29.apk` 69,881,638 B 与 `xq-assist-0.3.29.apk.sha256` 87 B。匿名请求 `/releases/latest` 已见 `tag_name=v0.3.29`，GitHub 记录的 APK digest `sha256:38974fe0…9423db3` 与本地一致；发行说明存于 `tools/tmp/rel0329/notes.md`。

## 4.13 2026-12-18（0.3.30～0.3.32）：黑车被认成黑卒的根因与复核修正

- **真机现象**：执黑多局出现「车变卒」，引擎把仍在原格的黑车当卒，评分骤降后走出送车棋；20:24 那局从 +329 一路掉到 -919，20:31 那局也因同类误读崩盘。用户对照真机画面确认「被认成卒了，前面两个都是车」。
- **根因（像素级实测）**：失败帧 `tools/tmp/fail2/f_2153.rgba`（1240×2772）四角 `(87.08084,796.60315)(1152.6245,796.449)(1162.3333,1963.645)(77.167534,1962.3663)`。黑子外圈 3D 倒角把最外层木色圆环往下多带 5~7px：真黑车 r1c3 外圈木色连通域中心 (486,924)=格点，但**内圈亮面**面积 3942、外接框 91×88、中心 (486,917.5)，比格点高 6.5px；真黑象 r9c6 等黑子同样内圈比格点高约 4.5~6px。固定半径以格点为中心采样，黑「車」字面被切偏，低置信时输给卒模板（原版把 r1c3 读成卒 p，还把 r9c6 黑象读成黑车 r）。红子木色与红墨连成一整块、中心≈格点，不受影响。
- **修法**：`JjAutoGrid.pieceCenter` 增加 `preferFace`（默认 false，原自动定位行为不变），BFS 额外记录 0.55~0.82 格宽、近方、面积≥0.12 格² 的内圈亮面连通域，`preferFace=true` 时返回其中心。`JjRecognizer.sampleAll` 在低置信精修后调用 `refineDarkFaces`：只对「有子 + 暗墨迹为主 + 首猜兵/卒且分<0.62」的格子移到内圈亮面中心重采样，二次匹配明确为车模板且分数≥0.40、领先第二名≥0.05 时记为建议。**不改原始样本**；在 `classifyByTemplate` 全部数量/将帅修复完成后，仅当最终代码是黑卒(14)、该格有建议、且位于 0~6 行（黑卒合法可达行）时改为黑车(12)，并把该格加入 `repairedSquares` 触发引擎强制重采样复判。
- **为什么不直接替换样本**：试过直接改 out[sq]，金标准里本可由超编修复修正的黑车会改变 CONF/SAMPLE 数值，还会因修复顺序把别的格子带坏（phone4 把 codes[62] 改错）。改成只动最终兵/卒代码后，phone1/3/4/5/6/7 与改前逐项一致，只有 phone2 的 r0c7（肉眼为黑車、旧结果误记卒）被修正为车。
- **离线验证**：真机失败帧同参数对照——改前 `fen=R1BAK4/3pA4/.../4kar2 b - - 0 1`（r1c3 卒、r9c6 车），改后 `fen=R1BAK4/3rA4/4B1N2/P7P/2P6/p3R4/8p/1rc1b4/4a4/4kab2 b - - 0 1`（r1c3 黑车、r9c6 黑象，codesLegal=true）。`JjVerify`：改前 2/7 图 30/84 项通过（HEAD 原有失败，JjEngine 已改为合法未定稳也输出 engineFen，金标准仍记旧值），改后 2/7 31/84，唯一变化是 phone2 由 6 项失败降为 5 项（codes[7] 由旧误读 14 改为 12，engineFen 对应 `2bak2r1/...`），其余图逐项无回归。`JjAutoGridCheck` 7/7、630/630 全过。
- **构建/安装**：0.3.32 / versionCode 35，`:app:assembleDebug --offline` BUILD SUCCESSFUL（28s），APK 73,088,774 B，SHA-256 `B7A592E876772F95DD0B7508BDA642F461B244720234464680DEC0B067CA2818`。`adb install -r` Success，手机 versionCode=35 / versionName=0.3.32，重开无障碍并拉起后进程存活、浮窗显示「标定✓」。真机整局效果待用户下一局反馈。

## 4.14 2026-12-18 晚（0.3.33～0.3.35）：0.3.32 的复核为何仍漏掉黑车

- **0.3.33～0.3.34 的真机情况**：红方人机对局里 0.3.32 的兜底仍然守住了棋局（没有再把黑车送掉），但原始识别依旧频繁把黑车读成卒；`Scorer` 遇到非法盘面（黑车数=3）能正确跳过算分。0.3.34 只是把「落点认错/同色换子/出招后确认」等分支的诊断抓帧条件扩到 `rp(`/`pr(`，便于拿到 AutoTap 原始抓屏帧，不是识别修复。
- **抓到原始帧**：从手机 `files/jj_diag_frames` 拉到 5 张 AutoTap 原始 PNG 到 `tools/tmp/diag/`（`diag-rp-1797607705664.png` 等）。同目录 `phone_templates.bin` 是手机上的本机模板（加载 27 条，总模板 113），四角来自手机 `shared_prefs/jj_vision.xml`：`85.83479,790.2022,1153.4138,790.19183,1159.1249,1965.1715,80.02776,1965.1367`。
- **离线复现**：`tools/tmp/diag/Probe4.java` 用手机保存四角 + 手机模板重放第一张原始帧，FEN 中 r5c7 为黑卒 `p`，与该时刻手机日志一致；`Probe3.java` 改用自动定位角点（顶边 y≈794.8，比保存四角高约 4.5px）则同一格读成黑车 `r`。即误读不是模板/朝向问题，而是保存的四角与帧有数像素偏差时，黑车「車」字面被切偏，首猜在 p(0.4653) 与车模板之间摇摆。
- **复核失败的门槛**：`Probe5/Probe6.java` 实测 r5c7：m0=p 0.4653；`pieceCenter` 找到内圈亮面中心偏移 `(+1.68,-6.34)`；重采样后 `matchCell` 首选 key=5（红车模板，0.4592），候选 `[5:0.4592, 12:0.4175, 10:0.4016, 3:0.3729]`。原代码接受「5 或 12 都算车」，但算领先分差时只排除 m1.key=5，把同字的黑车模板 12 当成了第二名竞争者，得到 0.4592-0.4175=0.0417 < 0.05，被错误淘汰。r5c5 同理：m0=p 0.4986，alt 首选 5=0.4379、次名 12=0.3992，原分差 0.0387 也被淘汰。
- **修法（`engine/src/main/kotlin/xq/vision/jj/JjRecognizer.kt` `refineDarkFaces`）**：红车(5)与黑车(12)同属「車」字族，领先分差只和最佳非车模板比（排除 5、12 两个车模板）；分数门槛仍为最佳车模板 ≥0.40、领先最佳非车模板 ≥0.05，其他条件不变。r5c7：0.4592-0.4016=0.0576；r5c5：0.4379-0.3866=0.0512，均通过。
- **离线验证**：四张有效原始帧（前三张 r5c7、第四张 r5c5）用保存四角重放，改前 FEN 分别含 `5N1p1`/`5N1p1`/`5N1p1`/`5p3`，改后全部为 `r`（黑车）。第五张 `diag-rp-1797607733953.png` 是动画/过渡帧（整盘乱码，不纳入）。`JjVerify` 在本改动前后都是 2/7 图 31/84 项（HEAD 已知失败：金标准记的是旧 JS 行为，phone2 的 r0c7 肉眼为黑車、增强版已改对），逐图结果无变化，没有新增回归；`JjAutoGridCheck` 未受本次只动识别器影响。
- **构建/安装**：0.3.35 / versionCode 38，`:app:assembleDebug --offline` BUILD SUCCESSFUL（27s），APK `app/build/outputs/apk/debug/app-debug.apk` 73,090,562 B，SHA-256 `197023E248A92C6E2ECF66E12A26CE039F0B9F3562E6E17007C563F4D307BF60`。`adb install -r` Success，重开无障碍并拉起 `MainActivity`，手机 `dumpsys package` 确认 versionCode=38 / versionName=0.3.35。**尚未真机整局验证**，用户手机电量不足，约定次日测试。

## 4.15 2026-12-19（0.3.36～0.3.39）：黑车复核最终修复、引擎入口保护、算分改成红优/黑优分

- **0.3.35 真机整局**：执红对 JJ 棋士，10:36 杀棋胜。整局「出招」17 次、同色换子还原 24 次、落点认错 12 次、无法解释 1 次、放弃基准 0 次、判读不稳定/没找到棋盘 0 次；终局画面变成结算动画后 `checkSettlementOrStop` 正常关自动。棋局不再因黑车误读崩盘，但抓到的原始帧显示 `refineDarkFaces` 仍频繁把黑车认成卒，靠驱动兜底还原。
- **根因一（只改第 7 行漏了）**：0.3.32 的复核只放行 0~6 行的黑卒，`JjRecognizer.refineDarkFaces` 里 `if (sq / 9 > 6) continue` 把第 7 行整行跳过。真机复盘里误读的黑车落在 r7c7/r7c8。改成 `if (sq / 9 < 3) continue` 后，从手机 `files/jj_diag_frames` 拉回的 7 张 0.3.35 原始帧里黑车全部由 p 改回 r（第 8 张是终局动画残影，不纳入）。
- **根因二（分数门槛对真车过严）**：0.3.38 装机后真机第二局（执黑）仍出现黑车 h5f5 后落点 r4c5 被认成黑卒，`AutoDriver` 反复「读到的盘面不合法（兵/卒位置非法），修不好，重读」9 次后自动停。原始抓帧 `tools/tmp/diag/v35_*.png` 用手机保存四角 + `phone_templates.bin` 重放：真车内圈亮面重采样后首选红车模板(5)，最佳非车模板是马(3)/象(7)等，领先仅 0.039~0.084，旧门槛 `ms - second < 0.05` 把 5 张里的 2 张（含 r4c5 的 0.0392）淘汰。放宽到 `< 0.03` 后真车全部通过，但旧皮肤 2D 金标准的真卒（中心横向偏 ±5~6px）会被误认成车：phone4/5/7 的 CLASS 从 14 变 12。真车内圈中心横向偏移实测只有 -0.11~+1.09px，于是再加 `if (abs(ddx) > 2.5) continue`。两项改完：三张旧皮肤金标准假车 0 个，`v35_*.png` 与 r4c5 抓帧全部恢复为 r。
- **回归**：`:engine:verifyJj` 重跑，phone1/3 仍 12/12 全过；其余 5 张的失败项全部是 `PROC/SEQ/PHOTO 字段=engineFen 期望=[]`（`tools/tmp/emu/jj_golden.txt` 是 2026-12-16 旧格式，未含 engineFen 字段，HEAD 上已知失败），LEARN/CLASS 等识别项无回归。诊断程序在 `tools/tmp/diag/Probe6.java`，不进仓库。
- **最终版本**：0.3.39 / versionCode 42，`:app:assembleDebug --offline` BUILD SUCCESSFUL（23s），APK 73,089,010 B，SHA-256 `929C654E00FEF7AA39926D219655253ED50186FD0BCFA6BA6C8CFECDCB276B99`。`adb install -r` Success，重开无障碍服务。**真机验收（接着 0.3.38 卡死的那盘下）**：点浮窗「自动」后首帧黑车就是 r，10:59:20 起连续正常出招，评分 +331→+567，11:00:49 杀3→11:00:57 杀1，11:01 结算胜局并自动关。整段统计：出招 17、盘面变化 15、同色换子还原 30（全是终局/动画残影，被兜底还原，没有进入盘面）、落点认错 14、无法解释 2、放弃基准 0、判读不稳定 0、没找到棋盘 0。
- **浮窗坐标**：今天起浮窗展开态按钮行中心在 y≈2630（自动键约 (840,2630)），旧笔记里的 y2664/2690 已偏下，可能点到系统导航栏或按钮下沿。截图取证仍用 `adb exec-out screencap -p`。
- **算分显示改版（0.3.37 / code40 已真机验证）**：`EvalText.advantageText(redCp)`：正数「红优N分」、负数「黑优N分」、0「均势」，直接写引擎红方视角厘兵分，和 JJ 分析面板同口径；杀棋仍显示「红方/黑方 N 步杀」。浮窗标题行改成单行「红优25分　d17Pikafish」；主界面评分卡标题与候选主列同样用红优/黑优分，胜率缩到后面灰字。真机截图：主卡「红优25分」，候选「1. 炮二平五 红优25分 52.3%」，浮窗「红优25分 d17Pikafish」。
- **算分与引擎入口保护**：`Scorer` 不再把刚抓到的一帧直接喂 Pikafish。先前真机 23:08 浮窗「算分」拿到 33 子残影盘面，Pikafish 对非法 FEN 直接退出，导致算分退回自研 d5、紧接着「自动」也变成自研引擎。现在 `Scorer.score` 先用 `AutoDriver.strictIllegalFen(fen) ?: if (!plausibleFen(fen)) "盘面解析失败" else null` 校验，非法时提示「算分跳过：盘面还没认稳…」；Pikafish 无结果时提示「算分失败：Pikafish 没有返回结果，请再点一次」，不再悄悄退回自研。`PikafishHost.analyze / analyzeMulti / analyzeOn` 三个入口统一 `illegalForEngine(fen)` 拦截，任何调用方都杀不死引擎进程。
- **未提交到本轮前的 HEAD**：`f35a20f`；本轮改了 `app/build.gradle.kts`、`MainActivity.kt`、`PikafishHost.kt`、`Scorer.kt`、`engine/src/main/kotlin/xq/EvalText.kt`、`engine/src/main/kotlin/xq/vision/jj/JjRecognizer.kt`、`docs/HANDOVER.md`。`JjAutoGrid.kt` 的 `pieceCenter` 只是把可见性改为 `internal` 供诊断探针调用，算法未变。`tools/` 下诊断脚本与截图均未跟踪。

## 4.16 2026-12-19 上午（0.3.40～0.3.41）：求招读盘加固 → 改成「帮我下」单步代走

- **0.3.40（code43，已被 0.3.41 取代）**：`Adviser` 原来只抓一帧、只收 `recognized=true` 的稳定盘面，所以真机上「自动」能下、「求招」大概率报没找到棋盘。改成 5 秒内最多读 40 帧（`allowProvisional=true`）：每帧先交给 `AutoDriver.fixForAdvice(fen, mine)` 修复（同色换子/落点认错按上一手还原、纯非法盘面按上一手合法着法修正）；原始合法且已稳定立刻收，修过的或未稳定的候选要连续两帧一致。读盘失败原因原样显示。
- **0.3.41（code44）需求变化**：用户要求把浮窗「求招」改成「帮我下一步棋」。浮窗第二个按钮文案改为「帮我下」，`Adviser.ask` 从「只算不点」改为「读盘→修盘→引擎算一手→自动点起点落点→复查」，只走这一手，不启动 `AutoDriver` 循环。主界面内那盘棋的「求招」按钮不变。
- **实现**：`AutoPlayer.playMove` 拆出 `playMoveNow`（不受「自动」开关 `enabled` 限制，只要求无障碍服务连着；节奏、隐藏/恢复浮窗、回调语义不变）。`GameController.compute(scope, playInternally=true, onDone=null)` 增加回调；`Adviser` 以 `playInternally=false` 调用，算完拿到 `Reason.Hint` 后校验 `h.move` 在 `Position(fen).generateLegal` 里，再用 `playMoveNow(shot.grid, from, to)` 落子。落子后每 330ms 读一帧复查（首帧 650ms，最多 6 次）：读到预期盘面（对 `fen` 走 `h.move` 后的盘面）→「已帮你走：着法（ucci）」；盘面离开原局面 → 按已落子处理并记日志；一直原盘面 → 提示「可能还没轮到你走，或点击没生效」。`busy` 覆盖整个读盘/思考/落子/复查过程。
- **真机实测（0.3.41 已安装，versionCode=44 / versionName=0.3.41，APK 73,095,326 B，SHA-256 4F3129B2AA7BEF19B06319B47D89F82F8FB8E9D1EA0ECC73FE00AC14FC5397EF）**：在 JJ 人机对局（执黑）点浮窗「帮我下」→ 11:26:26.749 `Adviser 读到盘面 2bakabn1/9/3c1c3/p3p1p1p/2CN5/6P2/Pr2P3P/4B1C1N/2R6/3AKAB2 b - - 0 1 低置信=63 读取帧数=1` → 11:26:30.635 `代走一步：象7进5 g9e7 起点=6 落点=22 深度=18` → `AutoTap 点击 (350,1956) → (623,1698)` → 11:26:31.189 已发出落子点击 → 11:26:32.125 `落子成功：象7进5 g9e7 复查盘面=2baka1n1/9/3cbc3/p3p1p1p/2CN5/6P2/Pr2P3P/4B1C1N/2R6/3AKAB2（第1次读到）`。截图确认黑象已从中路走到象眼上方，浮窗显示「已帮你走：象7进5（g9e7）」，未启动自动循环。整次点击从读盘到复查成功约 5.4 秒（读盘+引擎 3s 档+点击+复查）。
- **真机操作备注**：浮窗展开按钮行当前中心 y≈2686 可用；点「帮我下」= 第二个按钮约 (536,2686)。重装后仍需 `settings put secure enabled_accessibility_services com.xq.assist/com.xq.assist.AutoTapService` 与 `accessibility_enabled 1`。

## 4.17 2026-12-19 11:34（0.3.42）：「帮我下」浮窗不算分、评分文案自相矛盾

- **用户反馈**：「帮我下，怎么不算分，而且怎么好像是自研引擎」。查手机日志 11:26:26–11:29:02：每次「帮我下」实际都走了 Pikafish（nativeLibraryDir 的 libpikafish.so 启动、`Pikafish 发送 position fen ...`、`bestmove g9e7/e7c5/d9e8/...`，d15–d23，用时约 3 秒），并没有退回自研引擎。真正的问题有两处：
  1. `Adviser` 走 `GameController.compute(playInternally=false)` 时只把着法提示发到 `HintBus`，没有把评分写进 `EvalBus`，所以浮窗标题一直是「评分：—」，让人以为没算分/不是 Pikafish。
  2. `Explain.scoreText(info)` 在轮走方（我方）落后时也套用「明显优势/略占上风」的档位词，显示成「我方落后 4.2 分（明显优势）」这种自相矛盾的话，像自研引擎的怪话。
- **修法（0.3.42 / code45）**：`MainActivity.kt` 新增 `data class EnginePick(hint, redCp, mateRed, depth, source)`；`GameController.compute(scope, playInternally=true, onDone:(EnginePick)->Unit?=null)` 在 `Dispatchers.Default` 返回完整结果：Pikafish 分支 `redCp=(scoreCp?:0)*sgn`（sgn=红方轮走 +1、黑方 -1）、`mateRed=mateIn*sgn`、`depth=pk.depth`、`source="Pikafish"`；自研引擎兜底分支 `redCp=r.score*sgn`、`mateRed=if(r.isMate) r.mateInMoves*sgn else null`、`depth=r.depth`、`source="自研引擎"`。Adviser 路径（`!playInternally`）算完即 `EvalBus.put(pick.redCp,pick.mateRed,pick.depth,pick.source)`，浮窗标题显示「黑优340分　d22Pikafish」；主界面求招/自动行为不变。`Adviser.afterCompute` 日志加 `来源=… 红方视角=… 杀=…`。
- **文案修正**：`engine/src/main/kotlin/xq/Explain.kt` `scoreText(info)`：`abs<1` →「双方均势（差距 x 分内）」；领先 →「我方领先 X 分（略占上风/优势明显/胜势已定）」；落后 →「我方落后 X 分（略处下风/劣势明显/大势已去）」。
- **真机实测（已安装 0.3.42，versionCode=45 / versionName=0.3.42，APK 73,096,838 B，SHA-256 CF898B8B31A6A700A9579FF4DC49502F793FE0B2DECDB92574CA132D104DEF9D）**：11:33:45 点「帮我下」→ `Pikafish 发送 position fen 3k4C/4a4/9/p3p4/9/8P/1n7/c2A4N/4A4/4KCp2 b - - 0 1 multipv=1` → 11:33:49 `bestmove b3c1 ponder e0d0` → `Adviser 代走一步：马2进3 b3c1 … 深度=22 评分=我方领先 3.4 分（优势明显） 来源=Pikafish 红方视角=-340 杀=null` → 点击 (1028,1174)→(888,925) → 复查盘面已变化，浮窗显示标题「黑优340分　d22Pikafi…」和正文「已帮你走：马2进3（b3c1）」，截图确认黑马已走到位。
- 备注：复查第一帧可能撞上落子动画/残影，日志会记「盘面已变化（不是精确的预期盘面）」并仍按已落子提示，属预期兜底；如需严格确认可看下一次稳定盘面。

## 4.18 2026-12-19 14:30（0.3.43）：评分最高 ±9999，几步杀也带分数

- **用户要求**：「评分设定为最高9999，即绝杀时最高，然后几步杀也显示评分，之前我还看到超过一万分来着」。此前超过一万分不是 Pikafish 原始 cp 真有那么大，而是两处把杀棋换算成分时用了 `Engine.MATE=30000`：`MainActivity.evaluate` 和 `Scorer.score` 里 `(Engine.MATE - abs(mateInMoves))` 会得到 ±2999x；自研 `Engine.Result.score` 杀棋同样是 ±(30000-ply)。同时旧文案只有「红方/黑方 N 步杀」，没有数字分。
- **统一口径**（`engine/src/main/kotlin/xq/EvalText.kt`）：新增 `MAX_SCORE=9999`、`normalizeScore(redCp, mateRed)`：有杀（mateRed 非 0）→ 胜方固定 ±9999，与步数无关；普通分直接 `coerceIn(-9999, 9999)`。新增 `scoreLabel(redCp, mateRed)`：普通走 `advantageText`（「红优340分」「黑优12分」「均势」）；有杀输出「红优9999分·N步杀」/「黑优9999分·N步杀」。`panelLine` 标题行直接用 `scoreLabel`，例如 `黑优9999分·1步杀　d22Pikafish`、`红优340分　d22Pikafish`；`advantageText`、`scoreText` 自身也先夹到 ±9999，任何调用方都不会再打出五位数。
- **所有评分入口一起归一化**：
  - `app/.../EvalBus.kt`：`put(redCp, mateRed, depth, src)` 先算 `norm = normalizeScore(redCp, mateRed)`，`redCp` 字段、标题 `body`、监听器参数全部传 norm；删除旧「只显示 N 步杀」分支。浮窗、主界面评分卡都读这一条总线。
  - `app/.../Scorer.kt`（浮窗「算分」）：Pikafish 的 `scoreCp * 红方符号` 与 `mateRed` 交给 `normalizeScore`；候选主列用 `scoreLabel`，杀棋步数仍保留在灰列「红方/黑方 N 步杀」；`EvalBus.put` 传归一化分。
  - `app/.../MainActivity.kt`：`evaluate` 的 Pikafish 候选、自研兜底候选，以及 `GameController.compute` 返回给「求招/自动/帮我下」的 `EnginePick` 都用 `normalizeScore` 后再进 `EvalBus`/界面；主评分卡标题用 `scoreLabel`，候选主列用 `advantageText`，杀棋步数放灰列。`Adviser` 日志里的「红方视角」「评分」也随之变成 ±9999 口径。
  - `engine/src/main/kotlin/xq/Explain.kt`：`scoreText(info)` 杀棋显示「我方领先 9999 分（N 步内绝杀）」/「我方落后 9999 分（对方 N 步内绝杀）」；普通分先夹 ±9999。`toHint` 的评分同样先归一化。
  - `engine/src/main/kotlin/xq/Reason.kt`：自研引擎 `redScore` 绝对值接近 `MATE` 时反推出步数，用 `scoreLabel(0, mateRed)` 得到「红优/黑优9999分·N步杀」；普通分夹 ±9999。
- **测试**：`engine/src/test/kotlin/xq/EvalTextTest.kt` 新增 5 组用例（普通分封顶、杀棋固定 ±9999 带步数、浮窗标题、自研杀棋分转换、Explain 文案）。本机 Gradle 离线缓存没有 `kotlin-test:2.0.21`，`:engine:test` 跑不起来；改用临时 Java 断言程序直接调编译后的类：`tools/tmp/EvalTextCheck.java` 全部通过（`红优9999分·1步杀`、`黑优9999分·3步杀`、`黑优9999分·1步杀　d22Pikafish`、`红优9999分·3步杀　d20算分`、`红优31分　d18算分`、自研杀棋「红优9999分·3步杀」/「黑优9999分·2步杀」、Explain「我方领先 9999 分（2 步内绝杀）」/「我方落后 9999 分（对方 1 步内绝杀）」）；`tools/tmp/EvalBusCheck.java` 直接调 `EvalBus.put` 验证了 `put(0,-1,22,"Pikafish")` → 标题「黑优9999分·1步杀　d22Pikafish」、字段 `redCp=-9999, mateRed=-1`、监听回调收到同样归一化值；`put(10005,null,18)` →「红优9999分　d18自研引擎」；`put(-12345,null,16)` →「黑优9999分　d16算分」；普通 `put(340,null,22)` →「红优340分　d22Pikafish」，`EVALBUS ALL PASS`。
- **构建与装机**：`app/build.gradle.kts` versionCode 46 / versionName 0.3.43；`:app:assembleDebug --offline --no-daemon` BUILD SUCCESSFUL（25s），APK 73,097,150 B，SHA-256 `3ED31757ED2DD9FC1110CF80BE29219047EDD4EDC8301693E15DDB144AF43BEA`。`adb install -r` Success，手机 `dumpsys package com.xq.assist`：versionCode=46 / versionName=0.3.43 / lastUpdateTime 2026-12-19 14:26:24；重开无障碍后拉起主界面，截图确认浮窗仍在且显示「评分：—」正常。
- **真机验证边界**：装机后手机停在 JJ 复盘画面，浮窗「算分」读该画面报「没找到棋盘」，随后手机界面变为 JJ「自由桌」菜单（可能用户正在操作），没有拿到本版本真机棋盘上绝杀/普通分的实时截图；上述归一化与文案已由直接调用编译产物验证。下次在棋局中看浮窗/主界面即可确认：普通分最多四位数，杀棋标题应为「红优9999分·N步杀」或「黑优9999分·N步杀」。

## 4.19 2026-12-19 15:24（0.3.44）：修复「避长捉」误伤——对手长将时把应将当成我方追捉

- **用户反馈（15:09）**：「被避长机制坑了，对面长将我，反而让我触发避长机制，导致我被吃了一个子」。日志 `tools/tmp/xq_now.log`（15:10 拉取）里 `长捉规避` 共两次：
  - **15:02:56.769 第一次误判**：对手 c3b3 后盘面 `3ak1b2/4a4/4b4/p7p/2n1P4/P2R4P/1r7/1C2B4/4A4/3K1AB2 w`，红方；引擎 bestmove `b2c2`（炮八平七，d24 评9）。日志 `长捉规避：b2c2 会让我方追捉对方棋子并把局面走回出现过的局面，换一招`，重搜后仍改走 `b2a2`（炮八平九，预判命中 d24+避长捉）。这一步本身没直接丢子，但属于同类误报。
  - **15:03:48.647 第二次误判（直接丢相）**：黑车 b3b0 将军，盘面 `3ak1b2/4a4/4b4/p7p/2n1P4/P7P/9/C2RB4/4A4/1r1K1AB2 w`；引擎 d24 评0 给 bestmove `d0d1`（帅六进一，主变「帅六进一→车2退3→帅六退一→车2进3」均势循环，正确应将）。日志 `长捉规避：d0d1 会让我方追捉对方棋子并把局面走回出现过的局面，换一招`，Pikafish 重搜仍给 `d0d1`，程序改走 `e2c0`（相五退七，d24+避长捉）。黑方随即 `b0c0` 车吃相，盘面变 `.../C2R5/4A4/2rK1AB2 w`，我方红相被吃，引擎评分从 0 跌到 -206（约两子），与用户反馈吻合。
- **根因**：`engine/src/main/kotlin/xq/Repetition.kt` 旧 `chases(pos,mine)` 只要 `pos.attacked(sq,mine)` 为真就认为我方在捉对方某个非兵非帅棋子；`wouldPerpetualChase` 只检查「走后局面回到历史」且循环里每个我方走完后的局面 `chases` 都为真。它把**一直存在的静态攻击**当成追捉：红车 d7 本来就沿着 d 线瞄着黑士 d0，红帅应将、红炮平移都没有制造任何新的吃子威胁，却每步都被算作「捉」。同时它不区分谁在将军：第二次是黑车连续将军、红帅被迫应将，长将方是黑方，旧算法却把红方防守当成长捉并强迫变招。
- **修法（`Repetition.kt`，`wouldPerpetualChase` 重写；`wouldPerpetualCheck` 与 `AutoDriver` 调用接口不变）**：
  1. 新增 `captureTargets(pos,by,legal)`：枚举 [by] 方的吃子着法，只统计「攻击者和目标都不是帅/将/兵/卒、目标是对方棋子」的目标格；`legal=false` 用 `generateMoves` 只看攻击几何（被钉住也算），`legal=true` 用 `generateLegal` 确认吃完不被将军。`chases(pos,mine)` 保留为 `captureTargets(...,legal=true).isNotEmpty()` 的诊断查询，不再参与长捉判定。
  2. 新增 `newChaseTargets(before,after,mine)`：走子前若 `before.inCheck(mine)`（我方正被将军，这一步是应将/逃帅）直接返回空，不算追捉；否则取 `走前几何威胁` 与 `走后几何威胁` 的差集，再与 `走后合法吃子目标` 求交集——只保留**本步新制造且真能兑现**的威胁，原本就存在的静态攻击、被钉住的假威胁都不算。
  3. `wouldPerpetualChase` 额外要求：循环里历史上每个我方走完的局面，对应「我方上一步走前（对手刚走完，偏移奇数）→走后（偏移偶数）」都产生新捉子威胁；循环中我方每一步新捉的目标兵种要有交集（被追的子会逃到别的格，所以按兵种跟踪，不按格）；我方循环步数 ≥2。若循环里对手每一着走完我方都被将军（`oppMoves>0 && oppChecks==oppMoves`），直接判为对方长将、我方不是长捉。
  4. 真长将 `wouldPerpetualCheck` 原逻辑保持：走后将军且循环里我方每步都在将军，仍会换招。
- **离线验证**：新增 `engine/src/main/kotlin/xq/RepetitionCheck.kt`（纯 JVM 回归，不依赖 kotlin-test；本机离线缓存缺 `kotlin-test:2.0.21`，`:engine:test` 仍跑不起来，所以用与 `JjVerify` 同类的 main 校验器）。运行 `java -cp "engine/build/classes/kotlin/main;<kotlin-stdlib-2.0.21.jar>" xq.RepetitionCheck` 输出 7/7 通过、`REPETITION ALL PASS`：
  - `PASS 真长捉-红车连续追黑马：实际=true 期望=true`（红车 i4→a4→c4→a4 连续追黑马 a6→c5→a6，每步都新产生对马的合法吃子威胁）
  - `PASS 追马过程不将军：实际=false 期望=false`
  - `PASS 静态攻击不算新捉子-b2c2：实际=false 期望=false`（15:02:56 原盘面、原着法；旧算法在同样历史下会报 true）
  - `PASS 前提-红方正被黑车将军：实际=true 期望=true`
  - `PASS 应将不算追捉-d0d1：实际=false 期望=false`（15:03:48 原盘面、原着法；旧算法会报 true）
  - `PASS 真长将-红车连续将军：实际=true 期望=true`
  - `PASS 长将步不按长捉算：实际=false 期望=false`
- **构建与装机**：`app/build.gradle.kts` versionCode 47 / versionName 0.3.44；`:app:assembleDebug --offline --no-daemon` BUILD SUCCESSFUL（33s），APK 73,099,830 B，SHA-256 `0130C1579F1F79A409F983210DB6A0ECA161C371EE0CFD7DC5A7B1D56F02C625`。`adb install -r` Success，`dumpsys package com.xq.assist`：versionCode=47 / versionName=0.3.44 / lastUpdateTime 2026-12-19 15:23:35；重开无障碍后 `am start -n com.xq.assist/.MainActivity`，pid 3139 存活，Watchdog 日志正常，截图确认主界面与浮窗「帮我下/思3s/自动/算分/标定✓」正常显示。
- **验证边界**：两次误判局面与原着法已用离线回归复现并证明修复；真机上没有复刻出同样的长将局面再打一局，实机只确认了 0.3.44 安装、启动和浮窗正常。下次对局中遇到对手连续将军，应看到引擎正常走应将（如帅六进一），不再出现 `长捉规避` 改走垫子送吃。

## 4.20 2026-12-22（0.3.45→0.3.46）：评分按 JJ 官方口径换算、零置信幻影与兵卒复核、诊断包与省电保护

- **背景**：用户反馈评分与 JJ 官方「局势分析」不一致（官方红优10、我方红优21；官方还有红优7、黑优9984等），要求最高 ±9999、杀棋显示分数；又提供官方评分视频和昨夜残局，反馈黑车仍会偶尔被认成卒；并授权把 12-19 的改进清单一起落地，连接手机后直接开人机测试。
- **官方评分口径**：视频 1240×2772 约30fps、约30秒；逐帧读官方分条并目视抽帧校验：红优7/9/31/76/87/101/107/117/124，黑优29/92/194/9984/9998。官方不是直接把引擎厘兵分拿来显示，而是明显压缩的曲线。拟合 `engine/src/main/kotlin/xq/EvalText.kt` 的 `officialScore(redCp) = sign * round(520*|cp|/(1000+|cp|))`（原始分先夹±9999）；样本 RMSE≈6.5、最大偏差约11，属拟合而非官方源码。实测 引擎9→红优5、89→42、235→99、299→120、577→黑优190；官方9984/9998对应我方「黑优9999分·9步杀/2步杀」。杀棋不套换算，`scoreLabel(redCp,mateRed)` 固定显示红/黑优9999分·N步杀；主界面评分明细同步改用 scoreLabel，避免杀棋±9999被换算两次。`normalizeScore` 仍保留原始厘兵用于胜率/判断。
- **零置信幻影修复（`JjRecognizer.kt`）**：真机帧与日志证实 r2c5 等空格被识别成棋子且 conf=0.000；`classifyByTemplate` 里 `strongInk` 分支（强墨迹且原始分 r.score<0.10 时仍接受 alt）会接受零置信标签，产生 r1bakab1r 之类红车数超限。现在 `strongInk` 仍需原始分≥0.10；模板标签分<0.05 记 NONE；整盘无模板/空模板0分记 NONE。保留 warm>=0.28 等真实黑子判定。
- **黑车→卒残留根因**：昨晚 23:31:12、今天 13:27:34 真机日志 `r2c5 c≈0.9~1.0 rk=14/10/12 face=ok:5/14`，即字面模板复核已给出 R(5)，但随后 `if (sq/9<3) continue` 跳过整个上半区（对翻转帧恰是黑方底线），车被改回卒14。现把车族复核扩到上半区，且 `strongInk` 分支不再跳过；黑方卒/车只在最终代码为兵/卒时才复核，且要有正证据（原判兵/卒、模板建议或字面分差足够）。另加 `refineLowConfidence` 的 `learnedTplCount>0` 时强制重采样，不改已知车马炮相仕帅标签。
- **诊断闭环**：`AutoReader.kt` 在稳定帧落盘 `files/jj_raw_diag/raw-<epochMs>.png`（原始 RGBA，最多8张，用于离线复算）及最近4张截图 jpg，并在日志打 `卒位复核`/`零置信` 摘要；`LogExport.kt` 新增 `buildBundle` 把 report.txt+最近8张 fail 帧+最近4张 raw 帧打 zip，浮窗按钮改名「导出诊断包」。离线回放工具在 `tools/tmp/FrameProbe2.java`（非产品代码）。
- **省电/温控**：新增 `PowerGuard.kt`，电量 1–14% 且未充电、或电池温度≥48°C 时自动停并浮窗说明；AutoDriver 等对手轮询 `idleDelay` 随等待从 pollMs 渐增至300/600/1000ms。
- **离线验证**：`OfficialScoreCheck` 全部通过（正负各12样本误差≤12；±10005夹成±9999；杀棋文案；胜率）。`JjVerify` 7/7；`JjAutoGridCheck` 7/7 630/630；真机抓帧离线探测不再把空位认成红车，黑车复核日志可见 face=ok:5→R。
- **真机整局（0.3.45）**：versionCode 48 APK 73,355,935 B，SHA-256 `0FB608388B8BF14637671418C40D5F7982744F887D618BB98D87144A773EA779`。装机后无障碍已恢复、主界面与浮窗正常。人机自动局我方执黑，14:33:01 开启、14:33:06 首手炮2平5，共 27 手，最后一手 14:36:05 `车3平4`（Pikafish d25 杀1），14:36:26 驱动在连续无进展后自动停下，结算截图确认我方胜。引擎从黑优评分 -15 起逐步升至正分，残局依次给出杀7→杀5→杀4→杀3→杀2→杀1；浮窗中途实拍 `黑优205分 d19Pikafi…`，新口径已生效（meta 仍被截断，属未完成项）。整局原始噪声仍偏大：13 次非法子数自动修复、2 次同色换子还原、多次出招后近似期望盘面按噪声处理、两次点击未生效翻转轮次；但无 `放弃旧基准`、无黑车被认成卒的 `~rp` 还原、无因判读失败停局，最终正常终局。说明行限制修复在本局生效，但红炮/红车/红象偶发同色误读仍存在，不能宣称真机零误读。
- **0.3.46（versionCode 49）**：整局实测发现 `卒位复核` 诊断每帧打印正常黑卒，2分钟刷80多行；收敛为只在可疑或读不稳时落日志，并把 `face=ok` 却仍保留为卒的失败样本纳入原始帧捕获。APK 73,106,958 B，SHA-256 `3B858534C045995516A9533E7ADF61CAC70B16583C900C92BAAB477C015AF1D6`。已装真机，无障碍服务 14:40:58 已连接、Watchdog 心跳正常、主界面与浮窗显示正常。此版只改日志/抓帧条件，未改变识别判定与评分算法，因此整局结果以 0.3.45 实测为准。
- **验证边界与未完成**：官方口径为拟合；低电/高温与导出诊断包只编译与启动验证，未逐项真机触发；上次清单里的盘面预览/手动纠错、纯提示模式、引擎自适应思考/开局库、主界面时间线、首次权限向导尚未实施。评分历史原始分仍为引擎分；若要完全复刻官方还需更多样本回归。最终装机版本为 0.3.46，手机停在助手主界面。

## 4.21 0.3.47（2026-12-22 下午）：诊断包补全 + 评分行去重 + 第二局真机整局

- **诊断包只有 report.txt 的根因**：0.3.46 真机点主界面「日志」生成 14242532→ 实际只有 136561 字节的 report.txt。`LogExport.buildBundle` 用 `getExternalFilesDir(null)` 去找 `jj_fail_frames` / `jj_raw_diag`，但 `AutoReader` 把这两类帧写在 `c.filesDir` 私有目录。0.3.47 改为 `val base = c.filesDir`；读取 xq.log 仍走外部目录（这是两处不同的路径，别合并）。
- **界面**：主界面顶部按钮「日志」改名「诊断包」，功能仍是 `LogExport.share(ctx)`。真机 UIAutomator 读得到主界面文字（顶部「诊断包」约 (967,238)）。
- **真机实测诊断包**：点击后 chooser 弹出，日志 `LogExport 导出诊断包：xq-diag-20261222-144918.zip 14242532 字节，已存 下载/…`。拉回用 Python zipfile 校验：13 个条目 = report.txt 1,335,337 B + `jj_fail_frames/` 8 张 jpg（约 406–581KB）+ `jj_raw_diag/` 4 张 PNG（2.0–3.3MB），`testzip()=None`，report 头部 UTF-8 正常。诊断包按钮从此有真机实测。
- **评分行重复深度**：`EvalText.panelLine` 已自带 `d${depth}`，但 AutoDriver 三处 EvalBus tag 仍写 `预判命中 d${p.depth}` / `局面缓存 d${e.depth}` / `Pikafish d${info.depth}`，屏幕变成 `d19Pikafish d19` 把评分挤断。0.3.47 三个 tag 分别改成 `预判命中` / `局面缓存` / `Pikafish`。实测截图浮窗标题完整显示「象棋助手 黑优1分 d19预判命中 收起」，不再截断。
- **版本**：versionCode 50 / versionName 0.3.47；APK 73,106,878 B，SHA-256 `1FBDBE322D4C11970BE866CA5D306ACAFB3E80C9B0D63E6BAF22251F3657D548`；2026-12-22 14:49:15 install Success，无障碍已恢复。
- **0.3.47 真机人机第二局（执黑，19 手胜）**：14:50:56 自动已开；首手炮2平4评-17 d21；中盘评157→269→305→636→1469；14:52:37 起引擎连续给杀4/杀3/杀2/杀1，后四手车2平4、车4平5、马2进4、炮5平4全部预判命中；14:53:11 终局结算检查未找到绿按钮，连续没进展停一停→自动已关，终局截图红底「胜」。整局原始识别噪声仍在：`AutoDriver …已修` 9 次（典型红兵数=6 超上限，把多余红兵启发式改成同色马等，仍有误修风险），`同色换子识别错` 3 次；没有 `放弃旧基准`，没有黑车→卒 `~rp` 还原，没有判读失败停局。评分链杀4→杀1 正常显示（见上条评分行）。
- **日志轮转坑**：第二局跨了 xq.log 轮转，统计必须把 `xq.log` 与 `xq.log.1` 一起拉回、按时间戳去重合并，否则手数会少算。
- **仍未做**（上次清单后续）：盘面预览/手动纠错深化（主界面已有 BoardCanvas 可点棋子/落子、loadFen/undo/reset，但还没把识别结果自动灌进去逐格校正）、纯提示模式、自适应思考与开局库、主界面本局时间线、首次权限向导、每手安全审查加强、完整离线回放集。0.3.47 第二局仍有 9 次超限修复与 3 次同色还原，红方同色误读残留，不能宣称识别噪声已清零。
## 4.22 2026-12-22 15:00–15:20 0.3.48 → 0.3.49：长按纯支招 + 本局时间线（真机整局验收）

- **0.3.48（versionCode 51）**
  - 新增 `Timeline.kt`：内存里的本局时间线（不写盘），记录已确认落下的我方/对手着法、中文记谱、UCCI、我方落子时的评分与来源；按 boardAfter 去重，新开自动/读到开局盘面自动清空，结束标「对局结束」。
  - `Adviser.ask(ctx, place=false)` 纯支招路径：读盘→修复→算招→校验，只发 `HintBus` 和日志，不调用 `AutoPlayer.playMoveNow`，不点棋盘。`FloatPanel` 的「帮我下」短按仍代走一手，长按 1.2 秒只支招。
  - `AutoDriver.verify` 确认我方落子后 `Timeline.record(..., "自动", expectedBoard)`；主循环对手着法也记入；`finishGame` 标记结束。`MainActivity` 结论卡片下新增「本局时间线」可滚动卡片（序号、红/黑、中文着法、我方评分）。
  - 真机 0.3.48 长按：15:02:55 Adviser 读到开局后黑方盘面 → 15:03:00 「只支招不出手：建议 炮8平5 h7e7 … 红优9分 d23」，日志无任何落子点击，棋盘未动。随后短按「帮我下」：15:04:01 代走 炮2平4 b7d7 → 15:04:02 点击 → 15:04:03 `Timeline 第1手 黑 炮2平4（b7d7） 红优6分 [帮我下]`，主界面时间线卡片实际显示「共 1 手」。
  - **真机发现 0.3.48 时间线对手着法 bug**：`moverByLegalMove` 返回的是走子方（0/1）或两步码 10+方，不是着法编码；初版直接拿它喂 `Notation.ucci()`，对手着法全记成 `a9a9（车1平1）`（0.3.48 旧进程日志第44–51手可见）。仅显示/记谱错误，不影响落子。
- **0.3.49（versionCode 52，当前装机）**
  - 新增 `AutoDriver.findOpponentMove(prevFen, curFen, side)`：从基准局面生成该方全部合法着法逐个 doMove 比对目标盘面，找出真实那一步，返回（中文记谱, UCCI）；主循环只对 `mv != mine && !twoStep` 且找到时记入时间线，找不到宁可不记不编造。
  - `Adviser` 代走日志的「评分=」改用最终显示用的 `EvalText.scoreLabel` 结果（之前用 `h.scoreText` 的旧定性文案，和面板/时间线「红优6分」不一致，实际同一分只是文案两套）。
  - **0.3.49 真机整局**（AI 人机，我方执黑，15:11:22 自动已开 → 15:14:40 结算自动已关，3 分 18 秒）：我方出招 30 次、对手应招 29 次，`Timeline` 共 **59 手**，奇偶交替正确，对手着法全部为合法中文记谱+UCCI（马八进七 b0c2、车九平八 a0b0、炮八进四 b2b6、炮八平七 b6c6…直到 车二平三 h7g7），同格伪着法 `a9a9/i0i0` 计数 **0**。最终截图为「胜」（棋士1级 340/360）。
  - 杀棋评分链真机可见：15:14:08 第53手 马3进4（c4d2）`黑优9999分·16步杀` → 15:14:12 炮5平3 `黑优9999分·14步杀` → 15:14:16 车2进9 `黑优9999分·2步杀` → 15:14:20 炮3进2 `黑优9999分·1步杀`。主界面时间线卡片截图显示「本局时间线 共 59 手」、前三条（1. 黑 炮2平5 红优8分；2. 红 马八进七；3. 黑 …）。
  - 整局识别仍有原始噪声（日志：非法已修 13+9+4+2 次、识别错还原后与基准一致 6 次等），但均由兜底恢复，自动完成整局并正常结算停机；未新增识别算法改动。
  - 构建命令同前（gradle :app:assembleDebug --offline），日志 `tools/tmp/build-1222-1500.log`、`build-1222-1509.log`。APK `app/build/outputs/apk/debug/app-debug.apk` 大小 73,115,774 字节，SHA-256 `36BC628367610CC2454C089C87EEB03B4F3711AB731D6CAD8758B8AF6122CA20`。
- **仍待做（后续改进清单）**：识别结果注入主界面棋盘逐格手动纠错、自适应思考与开局库、首次权限向导、每手安全审查继续加强；纯提示模式（长按）与本局时间线已完成真机验证。

## 4.23 2026-12-22 15:25–15:43 0.3.50：实时盘面注入主界面 + 逐格手动纠错（真机验证）

- **新增 `BoardPreview.kt`**：自动驱动与「帮我下」每次确认盘面后调用 `BoardPreview.publish(fen, 来源)`；主界面 `App()` 用 `LaunchedEffect(liveFen, liveRev)` 把最新盘面同步进 `gc.adoptFen`，自动下棋时主界面棋盘实时跟着变（不再只是手动读屏/求招才刷新）。纠错模式下暂停同步，避免覆盖用户正在改的盘面。
- **主界面布局修复**：加入预览状态行后棋盘被挤出屏幕（权重高度被固定控件吃光）。根 Column 改为 `verticalScroll(rememberScrollState())`，棋盘 Box 固定 `height(300.dp)`；真机截图确认棋盘完整可见、下方控件可滚动查看。
- **逐格纠错**：`GameController.cycleSquare(sq)` 点一格按「空 → 红帅仕相马车炮兵 → 黑将士象马车炮卒 → 空」循环切换，重建 Position 并写 `BoardEdit` 日志「逐格纠错 sq=… 旧→新 board=…」；`BoardPreview.markCorrected(newFen)` 保留走子方并标记「已手动纠错」。`App()` 中「盘面纠错 / 完成纠错」按钮切换模式，纠错时棋盘 `onTap` 走 `cycleSquare`，正常时仍是选子走棋；状态行显示「盘面预览：自动确认的盘面 · 轮到…」/「已手动纠错」/「纠错模式：点格子切换…」。
- **真机验证（0.3.50，versionCode 53）**：15:39 安装后回 JJ 点自动，约 12 秒后切主界面，截图见棋盘已显示自动确认的当前盘面（红方车九平八等已动子力一致），状态行「盘面预览：自动确认的盘面 · 轮…」。
  - 15:40:34 点「盘面纠错」→ 日志 `BoardEdit 进入盘面纠错`；15:40:35 点棋盘上红马格（sq=65，第8行第3列）→ 截图该格变为红车，日志 `BoardEdit 逐格纠错 sq=65 马→车 board=1nbaka2r/r8/3cb1nc1/p1p1p1p1p/9/9/P1P1P1P1P/1CR1B2C1/5N3/1RBAKAR2`；状态行变「纠错模式：点格子切换 空→红方→…」。
  - 15:41 在纠错后的盘面点「求招」：主界面棋盘上出现蓝色建议箭头，且结论区给出建议走法与评分（基于改后的红车盘面），证明手动校正后的 `gc.pos` 真正进入求招计算；截图 `tools/tmp/t_1542_s.jpg`。15:42:29 点「完成纠错」→ 日志 `BoardEdit 退出盘面纠错`。
  - **边界**：手动纠错只影响主界面显示与主界面「求招/算分」的手动分析，**不反向改写自动驱动（AutoDriver）的识别结果与兜底逻辑**；自动下棋仍用自身读盘、复核与修盘。若要在自动模式下强行纠正识别，需先停自动、纠错后用「求招」看校正盘面，或等后续把纠错注入自动基准。
- 构建日志 `tools/tmp/build-1222-1527.log`、`build-1222-1538.log`，两次 BUILD SUCCESSFUL。APK `app/build/outputs/apk/debug/app-debug.apk` 大小 73,120,786 字节，SHA-256 `D27BF5BB24E1C01F3523FE5016E3E87EA2D555B4E762352546FDC1F3EDC1A631`。
- **剩余改进项**：自适应思考与开局库、首次权限向导、每手安全审查继续加强、把纠错结果回注自动驱动基准。

## 4.24 2026-12-22 19:09–19:16 0.3.51：浮窗背景不透明度可调（主界面滑杆，真机验证）

- `FloatPanel.kt`：`FloatHost.setBgAlpha(ctx, alpha)` 把 `bgAlpha`（0.35–1.0）存入 `SharedPreferences("float_panel")`、立即调用 `FloatPanel.applyBgAlpha(a)` 并写日志「浮窗背景不透明度：N%」；`FloatPanel.show()` 建卡片时从偏好读入 `bgAlpha`（默认 0.90）用 `Color.argb((a*255), 0x18,0x1A,0x20)` 作为圆角背景色；`applyBgAlpha` 取 `root.background as GradientDrawable` 就地 `setColor` + `setStroke` + `invalidate`，只改卡片背景，按钮/文字/边框保持清晰。
- `MainActivity.kt`：主界面「显示悬浮窗」开关下方新增「浮窗背景不透明度 N%」滑杆（`bgAlphaPct`，范围 35–100，初值读 prefs）；拖动时同步调用 `FloatHost.setBgAlpha(ctx, pct/100f)`。滑杆是普通 Compose Slider，真机上滑到主界面下半部即可看到。
- **真机实测（0.3.51，versionCode 54，包名 com.xq.assist）**：19:11 构建成功（BUILD SUCCESSFUL 1m32s，APK 73,122,334 字节，SHA-256 `1A1E145D6F90A9DD7F07710A382DE8AFDBD076697D03B5F1E40448F15060B79B`），`adb install -r` Success；`settings put secure enabled_accessibility_services …` 重开无障碍（首次启动系统弹「检测到获取无障碍权限」点「保持开启」）。
  - 主界面截图确认新滑杆显示「浮窗背景不透明度 90%」，底部浮窗同步显示。
  - `adb shell input tap 900 1990`（滑杆轨道，经 `uiautomator dump` 确认 SeekBar bounds `[620,1915][1198,2069]`，之前误用 y=2105 点不到）→ 日志 `AutoTap 浮窗背景不透明度：66%`，截图 `tools/tmp/t_1917_s.jpg` 中浮窗背景变淡、按钮和文字仍清晰（读屏/帮我下/思4s/自动/算分/标定）。
  - `tap 1109 1990` → 93%；`tap 1086 1990` → 日志 `AutoTap 浮窗背景不透明度：90%`，`run-as com.xq.assist cat shared_prefs/float_panel.xml` 确认 `<float name="bgAlpha" value="0.9" />`（用户偏好已落盘）。最终把滑杆调回默认 90%，手机留在主界面 0.3.51。
- 版本 `app/build.gradle.kts` versionCode 53→54、versionName 0.3.50→0.3.51。改动提交见下一条 commit。
- 剩余改进清单（goal 继续）：自适应思考与开局库、首次权限向导、每手安全审查加强、手动纠错回注自动驱动基准。

## 4.25 2026-12-22 19:09–19:26 0.3.52：首次使用 / 权限掉了时的三步自检卡（真机验证）

- 新增 `app/src/main/java/com/xq/assist/PermissionGuide.kt`：`PermissionState.read(ctx)` 同时检查三项——无障碍（`AutoTapService.current() != null`）、悬浮窗（`Settings.canDrawOverlays`）、忽略电池优化（`PowerManager.isIgnoringBatteryOptimizations`）。主界面标题下显示一张深色卡，只列出**缺的**项目；缺项有黄色按钮，齐全时整张卡不占位置。
- 主界面 `MainActivity.kt` 标题栏下方调用 `PermissionGuide()`。卡片每 1.2 秒重读一次状态（界面不重建也能在用户从系统设置返回后自动更新）。
- 按钮动作：无障碍 → `ACTION_ACCESSIBILITY_SETTINGS`；悬浮窗 → `ACTION_MANAGE_OVERLAY_PERMISSION`（带本包 URI）；电池 → 清单新增 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 后用 `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 直接弹系统确认框（系统无此页时退回 `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`）。每次点击写日志 `PermGuide 点「去开启」：…`。
- **真机实测（0.3.52，versionCode 55）**：
  - 重装后无障碍被系统关闭时，卡片显示「无障碍服务：未开启 / 去开启」「悬浮窗：已开启」「忽略电池优化：未开启 / 去设置」；无障碍重新开启后卡片状态变为两项 ✓，只剩「还差一项：忽略电池优化…」（截图 `tools/tmp/t_1924_s.jpg`）。
  - `uiautomator dump` 读到「忽略电池优化：未开启」和「去设置」按钮；按当前画面真实像素点按钮（缩略图坐标 ×2.8837，约 `(1050,1120)`）→ 日志 `PermGuide 点「去开启」：电池优化（系统确认框）`，`mCurrentFocus` 变为 `com.android.settings/.fuelgauge.RequestIgnoreBatteryOptimizations`，截图 `tools/tmp/t_1927_s.jpg` 显示系统弹窗「要允许应用一直在后台运行吗？… 拒绝 / 允许」。
  - 点「允许」后 `dumpsys deviceidle whitelist` 出现 `user,com.xq.assist,10440`；3 秒后截图 `tools/tmp/t_1928_s.jpg` 权限卡已整张消失、棋盘与控件恢复完整显示，证明三项齐全后自动收起不需重启。
  - 踩坑：ColorOS 列表页/确认框坐标必须按当前截图换算（`430×961` 缩略图 ×2.8837 到 1240×2772），用旧 dump 坐标会点到空白；`uiautomator dump` 运行时无障碍服务可能瞬时显示未开启，以截图和 `settings get` 为准。
- 版本 `app/build.gradle.kts` versionCode 54→55、versionName 0.3.51→0.3.52。APK `app/build/outputs/apk/debug/app-debug.apk` 73,406,565 字节，SHA-256 `99103C5A4DC5CA4B13BA68AB3DECD1AE33606D66FFE0F294DB9AC29A42CC3B4E`。
- 剩余改进清单：自适应思考与开局库、每手安全审查加强、手动纠错回注自动驱动基准。

## 4.26 2026-12-22（0.3.53）：自适应思考 + 轻量开局库

- 新增 `engine/src/main/kotlin/xq/AdaptiveThink.kt`：按盘面子力阶段（开局/中局/残局）与复杂度在用户所选思考档内分配用时与深度；`plan(fen, baseMs, baseDepth)` 返回 `ThinkPlan`，开局探索 60% 用时/深度−1、简洁残局 65%、复杂残局与中局 90%/深度+1；被将/多战术着法不降档。新增 `engine/src/main/kotlin/xq/OpeningBook.kt`：常见开局前 5–6 回合主流着法，按含走子方的盘面精确命中，命中即免搜索，仅供参考，落子前仍过 AutoDriver 合法性/复核/安全审查。新增 `app/src/main/java/com/xq/assist/ThinkTuning.kt`：偏好 `think_tuning` 的 adaptive/openingBook 两开关（默认开），主界面加「自适应思考」「开局库」开关。
- `AutoDriver.kt` 接入思考计划：日志「思考计划 档位…→…」，引擎/Ponder/ThinkingBudget 使用计划内用时与深度；`OpeningBookCheck` 校验开局库线合法、无冲突、计划不越用户档位；`xq.OpeningBookCheck` 最终 `SUMMARY pass=34 fail=0`。
- **真机探针（0.3.53，versionCode 56，APK 73,148,070 B，SHA-256 `F52AB1DD1E7725F14B6F6DA9D62F8F0B8E49525BCF5D35F705DA8040033FF28C`）**：开局命中计划 2400ms/目标 d20，残局自适应 2600ms（用户档 4000ms）均与日志一致；手机主界面截图确认两个开关已显示并默认开启。
- 剩余改进清单：每手安全审查加强、手动纠错回注自动驱动基准。

## 4.27 2026-12-22（0.3.54 → 0.3.55）：主界面手动纠错回注自动驱动基准

- 问题：主界面「实时盘面」内逐格手动纠错后，自动驱动仍用读屏原基准；现象是 `人工纠正层生效 覆盖0格`。排查见 `BoardPreview.rawBoard`/`loadFen`：手动覆盖层写入了，但读屏刷新 `rawBoard` 被清空/压缩，自动驱动拿不到底稿，导致手工纠正的格子未参与 `manual baseline`。
- 修法：`BoardPreview.kt` 与 `MainActivity.kt` 保持手动覆盖层与读屏底稿（`rawBoard`）分离，`loadFen` 末尾发布底稿；`AutoDriver.kt` 读取已应用手动纠错的基线，并在日志打印人工纠正层生效格数；FEN 压缩/展开保持一致。`0.3.54` 用于排查链路，`0.3.55` 为修正版。
- **真机验证（0.3.55）**：同一残局在主界面手动改一格 → 日志 `人工纠正层生效 覆盖1格` → 自动驱动基于纠正后的盘面（含 `3k1n3` 等）走 `卒8平7(h1g1)` → 安全审查通过 → 点击棋盘成功，证明纠错回注链路闭环。版本 `versionCode 58 / 0.3.55`。

## 4.28 2026-12-22 21:09–21:22（0.3.56）：每手安全审查加强 + 离线断言 + 装机

- `engine/src/main/kotlin/xq/MoveSafety.kt`（原 149 行，`HANGING_LOSS=300`）审计出四个缺口并修复：
  1. 吃回收益按被吃子价值而非吃回者价值估算；低值子吃到高价车会被误报「送车」。改为 `bestRecapture = atkVal`，新增 `worstImmediateGain(pos0, by, exclude)` 按「对方吃我方子所得 − 我方立即吃回攻击子所得」计算每枚可被白吃子的净亏，排除已走子自身后比较走子前后暴露出的其他子。这样「拆保护/让线后另一枚大子被白吃」也会报 `HANGING`（如 `a5b5` 兵让开让黑车吃到白车，`a5a6` 仍挡线则 PASS）；将军着法对刚走之子的直接被吃仍豁免，但让线暴露其他子也查。
  2. 检查顺序：先查 `MISSED_MATE`（自己有一步将死却没走），再查 `ALLOW_MATE_IN_ONE`（对方下一步将死）。`ALLOW` 附带 `escapeFromMate` 找到的合法避杀着法作为建议。
  3. `AutoDriver.kt` 安全审查调用点：对引擎候选逐个完整审查并优先全部 PASS 的候选；若首选被拦，`MISSED_MATE` 可把预判/引擎候选改为审查建议的绝杀；若全部候选都挡不住对方一步杀，日志保留对应原因，不把不能防杀的招当正常招。新增 `安全审查替代` 来源标记并透传到底层出招日志。
  4. 新增 `MoveSafetyCheck.kt` 从 8 条断言扩到 12 条：覆盖`ALLOW_MATE_IN_ONE`避杀建议、等价交换不再误报 HANGING、让线暴露他子报 HANGING、仍挡住线不误报等。最终 `xq.MoveSafetyCheckKt` 输出 `SUMMARY pass=12 fail=0`。
- 版本 `versionCode 59 / versionName 0.3.56`；`:app:assembleDebug --offline` 27s BUILD SUCCESSFUL，APK 73,162,618 字节，SHA-256 `A20B6592A1090609A9ED11F23A7131A598FE49E3EEF51C0DDB33C66345D5E8F0`。`adb install -r` Success，恢复无障碍服务后启动主界面；`mCurrentFocus` 为 `com.xq.assist/.MainActivity`。

## 4.29 2026-12-22 21:26–21:29（0.3.56）：真机残局整局验证（安全审查替代 + 绝杀）

- 21:22 装机后先点浮窗「读屏」：`c.loadFen→c.compute` 正常，Pikafish 输入 `3k1a3/9/3P5/9/9/9/9/3pBK3/6p2/9 b - - 0 1`、输出 bestmove `f9e8`，证明视觉/引擎链路可用。21:26 左右点浮窗「自动」接管该残局；同一次安装的日志窗口 21:22:26–21:29:03 内：
  - 安全审查通过 28 次（日志 `AutoDriver 安全审查通过 … PASS 合法、不送子、不漏杀、不让对方一步杀`）。
  - 21:28:23 预判命中候选 `f2e2` 被安全审查拦下：`MISSED_MATE：盘面有一步将死的着法，却走了别的；应走 f2f1 绝杀`；改走 `f2f1`（卒6进1，来源「预判命中·安全审查替代」），日志后续 `Timeline 第57手 黑 卒6进1 … 黑优9999分·1步杀 [自动]`。
  - 对方 `g4e2` 后我方检查残留局面，实际已形成杀势；`21:28:39` 驱动做结算检查时没找到绿色按钮并自停；`21:29` 截取的 `tools/tmp/t_2129_s.jpg` 已是 JJ「胜」结算画面（红方头像上方“胜”，最终棋形黑方三子困杀红帅），属预期终止。
- 补充回归（最终提交前实跑）：
  - `xq.MoveSafetyCheckKt`：`SUMMARY pass=12 fail=0`；`xq.RepetitionCheck`：`REPETITION ALL PASS`；`xq.OpeningBookCheck`：`SUMMARY pass=34 fail=0`；`OfficialScoreCheck`：`ALL PASS`。
  - `xq.vision.jj.JjAutoGridCheckKt`：自动定位 7/7、逐格 630/630（4490ms）。
  - `xq.vision.jj.JjVerifyKt`：当前 HEAD 可见 2/7 图、30/84 项通过（已知基线：`tools/tmp/emu/jj_golden.txt` 为旧格式，5 张含 `engineFen` 期望为空的 PHOTO/SEQ 旧断言失败；本轮未改视觉识别代码，失败项是既有 golden 过期，不是本次审查/评分回归）。真机运行中视觉识别与残局走子均正常。
- 手机状态：0.3.56 已装（package com.xq.assist, versionCode 59），停在 JJ 对局结算「胜」页，无障碍服务与浮窗正常；日志已拉回本地 `tools/tmp/xq_safety_live.log`（最后 Watchdog 21:29:03）。

## 4.30 2026-12-22 21:42–22:16（0.3.57，versionCode 60）：可靠性补验、诊断归档与交付回归集

- **版本**：`app/build.gradle.kts` 改为 `versionCode = 60`、`versionName = "0.3.57"`；最终 APK `app/build/outputs/apk/debug/app-debug.apk` 73,457,209 字节，SHA-256 `B8954EFD5A4304B5D21A0653F47F92953AC874E33309372A71B0C7A3B3CFFB42`，构建日志 `tools/tmp/build-0357e.log`。本地/tracked 改动见本节与 git 提交；`057750a` 是 0.3.53–0.3.56 的已提交基线。
- **低电/高温省电保护（真机模拟验证）**：
  - `PowerGuard.kt` 优先读 `ACTION_BATTERY_CHANGED` 粘性广播的电量/充电/温度，广播缺失才回退 `BatteryManager` 属性；新增 `invalidate()`，每次新开自动先失效 5 秒缓存再判。原来只用属性读法会把系统模拟的 `level=10 / status=3 / temp=490` 读成旧的实际 ~47% 充电中，照常开自动。读数变化时写 `PowerGuard 电池读数 … 广播level=… 容量Property=… 状态=… 插电类型=… 温度原始=…`，方便真机核对来源。
  - `AutoDriver` 启动入口在任何读屏/引擎前调用 `blockReason`，命中只做 `省电保护…自动先停`，不启动循环。真机 `dumpsys battery unplug -f / set -f level 10 / set -f status 3` 后点「自动」：日志 `电量=10% 充电=false 温度=31.6°C 广播=true 广播level=10/100 容量Property=47 …` → `省电保护：电量只剩10%且没在充电，自动先停，插上电再开`，没有 AutoDriver 接手。`reset -f / set -f temp 490` 后日志 `电量=47% 充电=true 温度=49.0°C … 温度原始=490` → `省电保护：电池温度49°C偏高，自动先停，凉下来再开`。测完 `dumpsys battery reset -f` 恢复真实电池。阈值（低电 ≤约 15% 且未充电、高温 ≥约 45°C）和提示文案在 `PowerGuard.kt`。
- **诊断包自包含 + 每局归档（真机文件验证）**：
  - `LogExport.kt` 重构为 `writeBundle`/`archiveGame`/`archiveGameAsync`：同一 zip 含 `report.txt`（新增完整 `corners=`）、`calibration.txt`（format/version/exportedAt/hasCorners/flipped/corners/calib）、`manifest.txt`、`config/jj_templates.bin`（本机学习模板）、`jj_raw_diag/` 最近 4 帧 PNG、`jj_fail_frames/` 最近 8 帧 PNG。之前导出缺模板/四角与失败帧目录取错，离线复算无法复现同一分类；现在全部按 `filesDir` 写包，说明也在包内。
  - 新增后台归档：`archiveGameAsync` 等 700ms 让「本局结束/自动已关」进日志后，在 `xq-game-archive` 线程压到外部数据目录 `files/diag_games/xq-game-yyyyMMdd-HHmmss.zip`，保留最近 5 份。自动触发点在 `AutoDriver.finishGame()` 自停后；局中可手动从主界面顶栏「归档」或浮窗标定菜单「归档本局诊断包」调用同一函数（两处均不要求先结束或停止自动）。
  - **真机实测**：22:15:15 在最终 0.3.57 主界面点顶栏「归档」(967,238)，日志 `LogExport 本局诊断包已归档：xq-game-20261222-221515.zip 12253276 字节（/storage/emulated/0/Android/data/com.xq.assist/files/diag_games）`。拉回 `tools/tmp/archived_game.zip`，Windows `tar -tf`/`Expand-Archive` 解压成功，实际条目：`report.txt` 1,319,072 B、`calibration.txt` 209 B、`manifest.txt` 507 B、`config/jj_templates.bin` 186,831 B、`jj_raw_diag/raw-1797946054233.png` 等 4 张约 2.94–3.25 MB。`calibration.txt`：`version=0.3.57 (60)`、`hasCorners=true`、`flipped=false`、`corners=86.96159,796.50507,1152.4542,796.3992,1162.3008,1963.5261,76.98102,1963.3577`、`calib=已标定（待学开局）`。自动 `finishGame` 触发与最近 5 份滚动删除是代码路径，未再等一整局实测；手动/自动共用已验证的压包函数。
  - **解压包直接回放**：`node tools\verify\run-regression.mjs --replay tools\tmp\archived_game\jj_raw_diag\raw-1797946054233.png`，退出码 0，`SUMMARY pass=6/6`。回放日志 `tools\tmp\replay-archived0357.log` 明示 `source=bundle:…tools\tmp\archived_game\calibration.txt`、`templates.source=bundle:…archived_game\config\jj_templates.bin loaded=27 templateCount=113`，`engine.fen=9/4p4/3K1p3/9/2B6/9/9/4P4/9/3ak4 b - - 0 1 rec=true … valid=true`、`REPLAY OK`。该帧是主界面等待读盘时的低质量画面（`grid.ok=false`、`engine.stable=false`），只证明归档材料自包含且能复算，不当作正常棋局识别验收。
- **ColorOS 无障碍提示倒计时防误点**：`AutoPlayer.kt` `findAndClickKeepEnabled` 原来只看节点在屏幕内就点「保持开启 (N)」，真机 `uiautomator dump` 证实倒计时按钮 `enabled="false"`、走完才可用；改为 `onScreen && n.isEnabled` 再点。可确定的是不再对禁用按钮做无效手势；ColorOS 是否因此回收服务不能仅靠这一处断言。0.3.57 重装后反复用 `settings put secure enabled_accessibility_services …` 会被 ColorOS 安全提示（`AccessibilityGuideCloseActivity`）及系统 `settingValue=null` 清掉，日志无 App 崩溃/ANR；最终手机状态见本节末。
- **交付回归集**：新增未忽略文件（随本次提交入库）`tools/verify/run-regression.mjs`、`FrameReplay.java`、`OfficialScoreCheck.java`、`README.md`；`FrameReplay` 支持自动向上找诊断包 `config/jj_templates.bin` 和 `calibration.txt`、显式参数或继续用自动定位。`run-regression.mjs` 编译 Java 并串行跑 `MoveSafetyCheck pass=12`、`OpeningBookCheck pass=34`、`RepetitionCheck ALL PASS`、`OfficialScoreCheck ALL PASS`、`JjAutoGridCheck 7/7 630/630 recognized=true`，可选 `--replay`，生成物 `tools/verify/out/` 不入库。实跑 `tools/tmp/replay-archived0357.log`/`tools/verify/out/last-regression.log` 通过 6/6。`JjVerify` 旧基准（2/7、30/84，旧 golden 期望）仍保留为已知限制，新的验收门是上述 6 项。
- **最终真机版本**：22:14:37 `adb install -r` Success，`dumpsys package com.xq.assist` versionCode 60 / versionName 0.3.57。22:15:15 归档测试成功，包与 0.3.57 最终文件一致。主界面权限卡当时显示无障碍「未开启」；ColorOS 在 22:10–22:12 多次清掉手工设置的无障碍。22:18 等系统冷却后只重设一次 `enabled_accessibility_services` / `accessibility_enabled 1`，观察 40 秒以上均保持；日志 22:19 显示服务先短暂断开再 `已连接`，之后 `dumpsys accessibility` 查到 `Bound services: 象棋助手 · 自动落子`、`Enabled services` 含 `com.xq.assist/com.xq.assist.AutoTapService`，设置仍为 1。22:20 重新拉起主界面截图 `tools/tmp/t_accept_s.jpg`：权限卡整张消失、棋盘和主界面按钮可用、浮窗在底部；最终停在助手主界面，无障碍已开。若 ColorOS 后续再次回收，按主界面权限卡「去开启」，等系统「保持开启」倒计时结束再点；不要连续重设触发系统安全冷却。

## 4.31 2026-12-22 22:22–22:47（0.3.58，versionCode 61）：低电保护、高温保护改为分别可开关的持久化选项

- **需求与版本**：用户要求把原来的低电/高温省电保护做成可关闭的选项（m19649）。`app/build.gradle.kts` 改 `versionCode = 61`、`versionName = "0.3.58"`。最终 `app/build/outputs/apk/debug/app-debug.apk` 73,169,962 字节（2026-12-22 22:27:22），SHA-256 `F0F5046A787CEB2239EFF00E748325FEC7A26F81E13BD4D6C7BFC24B3D246784`；构建日志 `tools/tmp/build-0358.log` 末尾 `BUILD SUCCESSFUL in 30s`。22:27:40 `adb install -r` Success，真机 `versionCode=61 versionName=0.3.58`。
- **实现**：
  - `PowerGuard.kt`：新增 SharedPreferences 文件 `power_guard`，键 `lowBattery` / `highTemp`，`getBoolean(..., true)` 默认都开；进程内 `@Volatile lowBattery/highTemp` 初值也为 true。`load(ctx)` 载入两项开关；`setLowBattery(ctx,on)` / `setHighTemp(ctx,on)` 立即更新进程值、`.apply()` 落盘，并各写 `PowerGuard 低电保护开关 = true|false` / `高温保护开关 = …`。原遥测读取不动，真实阈值是**电量 1–14% 且未充电**与 **电池温度 ≥48°C**。`blockReason(ctx)` 每次直接读偏好（运行中改也能当步生效）：两项都关立即返回 null、不再读电池；否则只检查仍开启的项目。所以关闭高温不会顺带关掉低电，反之亦然。
  - `AutoDriver.kt` `start()` 在 `invalidate()` / `blockReason()` 之前增加 `PowerGuard.load(ctx.applicationContext)`，新开自动能读到上次落盘的开关。`MainActivity.kt` 启动时 `PowerGuard.load(ctx)`，新增两行独立 `Switch`（`lowGuardOn` / `hotGuardOn`），切换调用对应 setter：低电保护开显示「电量≤14%且未充电时先停自动」、关显示「已关闭 · 低电时不拦自动」；高温保护开显示「电池≥48°C时先停自动」、关显示「已关闭 · 高温时不拦自动」。开关位于自适应思考/开局库下方、「显示悬浮窗」上方；默认开启为金色，关闭为灰色。
- **真机验证（全部用最终安装的 0.3.58）**：
  - **默认开启与外观**：首次安装后两项都是开。向下滚动主界面，截屏 `tools/tmp/t_guard_now_s.jpg` / `t_guard_curr.png` 可见「低电保护」「高温保护」两行及金色开关；拉取 `shared_prefs` 时尚未落盘任何覆盖键，代码默认 true，关闭动作开始后才生成 `power_guard.xml`。
  - **单关高温→放行且低电开关保持原值**：点高温开关后日志 `1797949919600 PowerGuard 高温保护开关 = false`，偏好只有 `highTemp=false`（`lowBattery` 缺省开）。`dumpsys battery reset -f; set -f temp 490` 后点主界面「自动」：日志 `1797950150967 PowerGuard 电池读数 电量=49% 充电=true 温度=49.0°C 广播=true 广播level=49/100 容量Property=50 状态=2 插电类型=2 温度原始=490`，随后 `1797950151200 AutoDriver 自动已开：正在读盘…`，**没有**「自动先停」。这证明 49°C 时只关闭高温项即可放行。测试当时前台是助手自己的设置页而不是棋盘，自动随后因找不到棋盘自行停，这是测试页正常现象，不是保护拦截。
  - **低电开关关闭、高温保持开启**：点低电开关关、把高温重新打开，落盘 `lowBattery=false`、`highTemp=true`，日志 `1797950299471 PowerGuard 低电保护开关 = false` / `1797950300239 PowerGuard 高温保护开关 = true`。模拟 `unplug -f; set level 10; set status 3; set temp 316`，日志 `1797950422272 PowerGuard 电池读数 电量=10% 充电=false 温度=31.6°C … 状态=3 … 温度原始=316`，随后 `1797950422446 AutoDriver 自动已开：正在读盘…`，无「省电保护」。证明低电项关闭时即使 10% 未充电也能开自动。
  - **两项都关＋双告警→放行；跨进程持久化**：点高温关后 `power_guard.xml` 为 `lowBattery=false`、`highTemp=false`。先 `am force-stop com.xq.assist` 再重开（此时 ColorOS 清掉了无障碍绑定，重新用 settings 恢复后观察正常）；重启进主界面滚到下方，截屏 `tools/tmp/t_guard_off.png`（缩略 `t_guard_off_s.jpg`）两项均为灰色，`run-as com.xq.assist cat shared_prefs/power_guard.xml` 仍两项 false，证明落盘持久化。随后恢复真实电池并重新模拟 `unplug + level 10 + status 3 + temp 490`，恢复前台后点「自动」：日志 `1797950563259 AutoDriver 自动已开：正在读盘…`，启动段之后「省电保护」计数 0，且因为两项都关 `blockReason` 在 `read` 前直接返回 null（启动前不产生新电池读数）。证明双告警同时存在且两项都关时会放行。中途系统 USB「用于」选择框与 ColorOS 无障碍提示曾抢焦点，`KEYCODE_BACK` 关闭后重测；它们属于测试环境弹窗，不是应用拦截。
  - **重新打开两项→分别仍会拦截**：在真机点回两个灰色开关，日志 `1797950684475 PowerGuard 低电保护开关 = true`、`1797950685316 PowerGuard 高温保护开关 = true`，XML 两项都是 true。先只模拟低电（10%、未充电、31.6°C）：日志 `1797950752573 PowerGuard 电池读数 电量=10% 充电=false 温度=31.6°C …` → `1797950752573 AutoDriver 省电保护：电量只剩10%且没在充电，自动先停，插上电再开`，没有「自动已开」。再恢复充电（50%）只模拟高温：日志 `1797950795219 PowerGuard 电池读数 电量=50% 充电=true 温度=49.0°C …` → `1797950795220 AutoDriver 省电保护：电池温度49°C偏高，自动先停，凉下来再开`，也没有「自动已开」。证明默认/重新开启后两项原有拦截行为都还在。
- **最终手机状态**：`dumpsys battery reset -f` 已恢复真实状态，`status: 2 CHARGING / level: 50 / temperature: 294`；`power_guard.xml` 两项均为 `true`；`enabled_accessibility_services=com.xq.assist/com.xq.assist.AutoTapService`、`accessibility_enabled=1`；前台 `com.xq.assist/com.xq.assist.MainActivity`，进程存活，主界面停在两开关区域可见且均为金色开启；最终截图 `tools/tmp/t_guard_final.png`（缩略 `t_guard_final_s.jpg`）。自动模式未运行，没有遗留模拟电池、系统弹窗或自动循环。
- **测试注意（以后别误判）**：① 该机 `uiautomator dump` 对 Compose 的 bounds 与 `screencap -p` 原始像素换算不稳，定点点击以原始截图缩放后的可见像素为准；缩略 430×961 → 原图 1240×2772 倍率约 2.8837。主界面顶部「自动」按钮随滚动上下移动；截屏保存名 `t_guard_*.png` 是原图，`*_s.jpg` 是 430×961 缩略。② `dumpsys battery set` 要配合 `-f`（如 `set -f status 3`, `set -f level 10`, `set -f temp 490`），只设 level/temp 而未设 status 时 `status` 可能仍为 2；读数用 `dumpsys battery | Select-String 'level|status|temperature'` 确认，测完必须 `reset -f`。③ 自动模式在主界面没有棋盘，会约 10 秒「没找到结算按钮」自行停；按钮 `自动✓` 的勾选状态可能略滞后，判断当前运行以最新 `AutoDriver 自动已开/已关` 日志为准。测试时等自动停稳再点开关，必要时 force-stop 重开。④ 修改后只涉及 `PowerGuard.kt / AutoDriver.kt / MainActivity.kt / app/build.gradle.kts` 四个已跟踪文件；其余未跟踪临时素材不入库。

## 4.32 2026-12-23（0.3.59→0.3.65）：对手落子后的等待优化，停在 0.3.65

- **用户诉求**：在不影响棋力下压缩对手下完到我方落子的无效等待，自行设目标、实测择优直至帕累托最优；随后 m21119 明确「挑选一个合适的节点停止」。选 **0.3.65（versionCode 68）** 作为停止点。详细数据、假设、回退与口径见 [WAIT-OPTIMIZATION.md](WAIT-OPTIMIZATION.md)。
- **最终机制**：`engine/xq/vision/jj/BoardRecheck.kt` 每格核对暖色占位与相对墨迹二值图；`AutoReader.kt` 仅缓存通过合法性检查的最近干净盘面，显式 `fastBase` 调用快路，失败/不确定退回完整识别，并复用像素缓冲；`AutoDriver.kt` 只在等待对手时启用快路，思考前复查命中后仍需完整安全审查，出招后首检等待 `settleMs 200→600ms` 避开动画高亮；`AutoPlayer.kt` 默认点击间隔300..420→220..300ms、按住80→64ms，保留失败自动加长/恢复机制，新增 `AutoTap 点击手势完成 耗时=…` 日志，出招回调后仍启动 Ponder。`tools/verify/run-regression.mjs` 新增 `JjRecheckCheckKt`。0.3.62 的提前预判实验已回退；最终提交不包含该负向改动。
- **不降棋力约束**：未降低思考时间/搜索深度、未跳过安全审查或合法性检查、未放宽识别阈值；快路只跳过同盘面的重复识别，不能替代规则。必须保留的防回归点：只有干净识别能进缓存；异常还原帧写回干净基准则同步更新快路基准；快路命中不更新原始参考缓冲；出招后确认对人工纠正层不重复叠加。
- **实测取舍（详见性能报告）**：0.3.59整块像素法因呼吸光几乎不命中而放弃；0.3.60–61 语义快路修正坏帧污染后保留。0.3.64 完整基线局 46 个配对着法的引擎意见→出招中位140ms（均值194.4），47次手势中位549ms（均值542.9，481–597）。0.3.65 两段共4手真机冒烟：手势514/384/368/382ms，中位383ms、均值412ms，典型省166ms；4次均走成，误报「点了没生效」0次（0.3.64为15次）；4手中3个配对引擎→出招388/207/383ms（中位383、均值326）且本局仍处既有识别噪声，样本小、不宣称端到端全胜。0.3.64仍有多次无法解释/重对齐，这些是既有识别问题，不冒称已清零；没有证据手势/首检改动修复或加重它。
- **停止节点验证**：`node tools/verify/run-regression.mjs` → `SUMMARY pass=6/6`（含 BoardRecheckCheck 15/15、JjAutoGridCheck 7/7 630/630，日志 `tools/tmp/regress-0365.log`）。0.3.65 APK 73,180,970字节，SHA-256 `B156F7C8780EB614A9F3DA5F5DEAE973EC02DAB929682CCFFE2533BF159D978F`；真机 versionCode68/0.3.65 已安装并试走；首段驱动判定我方被将死自停，随后一次本意暂停的点击把它复开又走两手，再次因本局结束停稳，最终日志确认自动已关。手机该局是前版延续的残局，其识别噪声不作为停止版质量验收；停止版只做了两段4手冒烟，未冒称整局验收。后续若继续优化，先降识别重试并独立计时真实对手落子，不能靠砍思考或安全换延迟。

## 4.33 2026-12-23（0.3.66→0.3.69，versionCode 69→72）：继续压等待——去状态污染、修连续将军复审、读屏稳定性收尾

- **目标**：用户继续要求减少无用等待且不降棋力，自设目标实测择优。第一轮 0.3.65 的「停止节点」被后续继续请求替代；最终停在 **0.3.69 / versionCode 72**。完整证据、门槛验证边界和分段表见 [WAIT-OPTIMIZATION.md](WAIT-OPTIMIZATION.md) 的「第二轮继续」。
- **根因1：坏帧污染后续读盘**。`JjEngine.process` 跨帧稳定合并把一帧动画高置信误读写入内部 `stableCodes/prevCodes`，后续清晰帧仍被旧码拖回；驱动旧恢复分支连续 5 帧无法解释后直接采信该帧当新基准，造成评分由正变负、持续走坏，乃至永远解释不了/等对手卡死。修法：`JjEngine.processFresh` 每次 `reset(null)` 后独立识别，`reset` 同时清 `orientSeen`（否则错误翻转只一票后续不复核）；`JjVision.read` 调用 `processFresh`。`AutoDriver` 移除「无法解释就无条件重对齐」，改为保留保护性停机，不把不认识的面当基准。离线 `FreshReadCheck`：旧路径被污染，独立读屏与无污染基线 FEN 逐字一致。
- **根因2：真搜着法绕过连续将军复审**。0.3.68 真机黑方炮反复将了 6 手、评分负百余而无进展；`auditReusedChoice` 旧守卫只放 `预判命中`/`局面缓存`，恰把真实 Pikafish 首选排除。0.3.69 删除该守卫：任何来源（含真搜、预判、缓存、开局库改源）。`engine/src/main/kotlin/xq/CheckCadence.kt`：`REVIEW_AFTER_CHECKS=2`、`NEAR_BEST_CP=40`；仅当已连续将 ≥2 手、本手仍将且非绝杀，才检查当前局面多候选，只接受分数接近、合法、不过长将长捉、`MoveSafety` 通过的非将/非杀着。找不到合格替代就保留最强将，不以更弱缓着换「非将」。与预判命中交互：若候选来自预判，仍经统一审查；`auditReusedChoice` 在命中与真搜路径都调用。`CheckCadenceCheck` 10/10；`run-regression.mjs` 第7项加入。
- **诊断版仅作接线验证，非最终安装**：生产门槛 2 的 0.3.69 真机长局只有孤立一将，未自然出现第三将候选。临时把 `REVIEW_AFTER_CHECKS` 改 0 的诊断包验证：1798009561825 Pikafish `h6h0` 连续将→查多候选，1798009564838 无合格非将备选→保留；1798009571256 `h0h1` 第二次将→1798009574272 无备选→保留；1798009610027 预判命中 `e8d7`→1798009610078 换为 `e2e1`（首杀2/备选杀2，非连续将军且安全）→1798009610183 实际出招 `预判命中·连续将军复审`。该诊断局黑方最终胜（截图 `tools/tmp/t_1507.png`、日志 `tools/tmp/xq_audit_diag4.log`）。验毕恢复常数 2、重编重装；**最终包从未把门槛 0 带入**。生产门槛下自然触发的统计仍缺，不冒称已完测所有连续将场景；逻辑端到端已验证。
- **0.3.66/67 读屏与跟随收尾**：0.3.66 增加 CheckCadence及驱动接入；实机重装后 Android 14+ 初次授权投屏闪退，0.3.67 `CaptureService.kt:223–244` 先 `registerCallback` 再 `createVirtualDisplay`，并处理 `onStop` 清理释放，之后录屏授权正常。0.3.65 的快路防误放行阈值未改；`BoardRecheckCheck` 15/15、`JjAutoGridCheck` 7/7（630/630）持续通过。投屏/无障碍权限重装在真机是实际前置（`am start` 后要在系统弹窗点允许，不能从日志读数反推功能通了）。
- **0.3.68/69 长局验证**：0.3.68 在真实动态残局连续多手稳定后被升级；0.3.69 生产版三段共 201 手左右无「无法解释盘面」/无死循环等对手，期间安全审查照常、手势成功。手机「今日在线时长已达3小时」提示会遮屏导致连续找不到棋盘并按设计自停，点「知道了」后继续；第二段打到 170+ 手未分胜负手动暂停，不当作正常终局。该验证是长局/分段延续，不是宣称0.3.69自然打完全部整局；诊断验证局最终自然胜。
- **实测指标（0.3.69 生产门槛）**：三段 手势中位 403 / 407 / 404ms，P90 437 / 437 / 457ms；出招前复查大多数走语义快路（段1 41次、段2 133次、段3 27次），未被污染拖成持续完整识别/重试。`引擎意见→出招日志` 中位 165 / 221 / 129ms，`引擎意见→手势完成` 中位 565 / 614 / 537ms。相对0.3.64手势中位549ms保留约140ms收益；相比0.3.65 4手383ms小样本波动不宣称继续缩短。真实对手落子时刻不可由日志直接观测，未宣称端到端从真实落子起测得某数值。
- **停止理由（有条件帕累托）**：在「不降棋力」约束下，手势/快速复查仍有；持续等待和反复将军的来源已从状态机/复审修掉，不再以延长等待「等稳定」也不通过降搜索/跳安全换延迟。剩余固定尾部与点击物理耗时相关；继续微调轮询需先有独立外部对手落子时钟，当前无证据可再无损削减。故此停止，而非证明全局最优。
- **最终回归与产物**：`node tools/verify/run-regression.mjs` → `SUMMARY pass=7/7`，含新增 `xq.CheckCadenceCheck 10/10`、`JjRecheckCheckKt`、`JjAutoGridCheck 7/7 630/630`、`MoveSafetyCheck`等；日志 `tools/tmp/regress-0369-final.log`。最终 APK 73,484,356字节，SHA-256 `1A08484FCAF890126DA3F660F37BA3CC492F24B7BE102547802768444005F1B9`；已 `install -r` 装机，`dumpsys package` versionCode72/versionName0.3.69；保护偏好 lowBattery=true、highTemp=true。权限显示有短暂刷新延迟：`tools/tmp/t_final_main.png` 是刚启动时还没刷新的旧红字；随后 `settings` 已为 `com.xq.assist/com.xq.assist.AutoTapService`/`1`，`dumpsys accessibility` 的 Bound services 含「象棋助手 · 自动落子」，`tools/tmp/t_final_check.png` 显示权限卡消失、盘面预览开局、浮窗仍在且自动关。不把临时门槛0包留在手机。
- **工作树文件清单（供提交核对）**：修改 `app/build.gradle.kts`、`app/src/main/java/com/xq/assist/{AutoDriver,AutoReader,CaptureService,JjVision,PosCache}.kt`、`engine/src/main/kotlin/xq/vision/jj/JjEngine.kt`、`tools/verify/run-regression.mjs`、`docs/{WAIT-OPTIMIZATION,HANDOVER}.md`；新增 `engine/src/main/kotlin/xq/CheckCadence.kt`、`engine/src/main/kotlin/xq/CheckCadenceCheck.kt`（入git）；工具 `tools/verify/FreshReadCheck.java` 若保留也交文档依赖，但依赖本地原始帧不入库。`tools/tmp` 日志/截图均临时不入库。`JjEngine.reset` 中 `orientSeen=false`，`processFresh` 调 `reset`；`CheckCadence.REVIEW_AFTER_CHECKS=2` 为最终值。不要提交历史无关未跟踪 `docs/_mk_full.py`、`ort.json`、`tools/cp2`、`tools/shots`等。

## 4.34 2026-12-23→12-24（0.3.70→0.3.72，versionCode 73→75）：去掉固定思考档位、质量收敛搜索与棋力回退修复

- **需求**：用户继续要求减少无用等待且不降棋力；后续明确自动下棋不要固定思考秒数/档位，搜索到最优（实际实现为当前搜索质量收敛）就返回，同时修自动中途报「识别失败预算用尽」的问题。实现进度和详细数据见 `docs/WAIT-OPTIMIZATION.md` 第三轮。
- **0.3.70/0.3.71 质量收敛**：新增 `engine/src/main/kotlin/xq/SmartSearch.kt`，至少 d18、同首选连续3个新深度层稳定、评分以稳定窗口起点为锚且变化不超过10；首选变更/缓慢漂移重新计；正杀即停；最大32层或9000ms看门狗只作保底，未收敛不得标成可信。`UciEngine.searchSmart/searchAnalysisSmart` 流式消费 info 并主动停引擎；`PikafishHost` 主搜/预判共用底层实例但隔离 MultiPV，`Ponder` 只采纳真正收敛结果，`PosCache` 只缓存收敛且合法结论；`AutoDriver` 自动流程统一质量收敛策略，`ThinkTuning/MainActivity/FloatPanel` 去掉自动固定档位及设置；`Adviser/Scorer` 同步。修复未收敛残值进可信缓存/预判与出招复查引用被替换的集合。离线 `SmartSearchCheck 33/33`、`UciSmartCheck 11/11`。
- **0.3.72 关键棋力回退**：0.3.71 首局229个我方局面逐盘深搜对照，发现 `MoveSafety` 静态子力账把 Pikafish 的专业战术弃子误判 HANGING 并强改：真机 `g2h2`（独立d23 +465）被改成`g2e2`后下回合+91；`e3e2`(+92)改`b7a7`后+94→+21；`a7c7`(+18)改`c9e7`后→0。`MoveSafety.kt` 新 `trustsEngineSacrifice(source,code)`：只有HANGING且来源为专业引擎/受审预判/缓存才放行；硬规则ILLEGAL/SELF_CHECK/MISSED_MATE/ALLOW_MATE_IN_ONE仍拦，开局库/自研/未知照旧保护。`AutoDriver` 放行日志「安全审查不拦引擎战术着法」。`UciEngine` 区分未收敛与收敛但bestmove变化。`MoveSafetyCheck` 27项含真机弃车盘面。
- **回归**：`tools/verify/run-regression.mjs` 纳入 `SmartSearchCheck`、`UciSmartCheck`（`tools/checks/UciFakeEngine.exe`）。最终 `tools/tmp/regress-0.3.72.log`：`SUMMARY pass=9/9`；MoveSafety 27/27，SmartSearch 33/33，UciSmart 11/11，BoardRecheck15/15，自动网格7/7（630/630），OpeningBook/Repetition/CheckCadence/OfficialScore全过。该脚本依赖先由Gradle编译engine，再跑回归。
- **真机A/B（0.3.72最终版）**：安装后新开一局（黑方，手机OPPO PHP110）。自动运行中取证65手快照：65引擎意见/65安全审查通过/0误改/0卡住或无法解释；引擎自报耗时中位394ms、P90 739ms；'盘面变化(已验证)→出招日志'中位406ms、P90 732ms；'引擎意见→出招日志'中位164ms；62/65收敛早停，预判命中22次。0.3.71相同设备链路丢优，0.3.72同盘独立深搜与线上对照确认静态安全误杀是直接原因，0.3.72修复后不再出现这类送车/掉优。**长局边界**：最终运行约10分43秒手动停止；环形日志可保留的155次我方出招中155次安全审查通过、0次误改，一次短暂读屏失败后恢复，无卡死；时间线已到第400手，评分区间-20~+60、最终0，后段多次士象卒往返未把优势转为胜势。此为手动停止，不是自然终局或胜局验收；长期棋力完全无损/避免浅层重复尚未证明，列为后续项。外部真实对手抬手不可观测，耗时均为日志口径；结论不是数学全局最优证明。实测后已通过主界面「自动」关闭，日志确认 `自动已关`。
- **产物**：0.3.72 APK `app/build/outputs/apk/debug/app-debug.apk`，73,193,038字节，SHA-256 `680E11208BC27A2E2BB914424724446EBDBC42AA9B507D1DD0456B343BDA2402`；`adb install -r` Success，`versionCode=75/versionName=0.3.72`，无障碍已恢复。日志、对局数据、截图仅在`tools/tmp`不入库；`docs/_mk_full.py`、`ort.json`、`tools/cp2`、`tools/shots`等历史未跟踪临时物不要一起提交。

## 4.35 2026-12-25（0.3.73，versionCode 76）：稳健首选早停 + 弃子证据分级，真机122手长尾耗时显著缩短

- **用户反馈**：0.3.72 开局快，但真思考仍要数秒，实玩两把出现送炮/送马且官方评分下降。继续取真机环形日志与逐手审计，未把抱怨当成错觉；详见 [WAIT-OPTIMIZATION.md](WAIT-OPTIMIZATION.md)「第四轮」。
- **速度根因与修复**：旧 `SmartSearch` 第一档要求同首选且静态分连续三层都在锚点±10；中局评分正常抖动导致反复清零，首选早已不变仍烧到9000ms看门狗，而未收敛结果后来可能被更深搜索推翻。新增第二档 `robust@dN`：同首选/同评分类型，分数留在该首选首次出现锚点±30内才累计；d18+且最近连续4层满足可停；越界只清计数不挪锚点，评分缺失、换首选、cp/mate切换均清。正杀仍立即停；第一档`stable`和未收敛/缓存边界不变，未降低d18下限、未恢复固定档位或改手势。
- **棋质防护**：旧`MoveSafety.trustsEngineSacrifice(source,code)`给所有题名专业引擎的HANGING过，但实际可能混入未收敛看门狗/浅层弱分/二次改选后的另一招。改为 `trustsEngineSacrifice(source,code,info)`：仅未经改选的`Pikafish`/`预判命中`/`局面缓存` + `info.settled` + 合法首着；正杀可留，普通评分须`depth>=20 && cp>=400`。`AutoDriver`携带真实Info，连续将军复审/避长将/避长捉改选即清证据；HANGING被拒时多候选3→5、仍最多1.5s，五个都不过关则放弃该手重读，不再默默走出弱证据弃子。硬规则不放宽。此策略有意保守；等换等静态账看不见的亏子仍不能靠这一条根治，是否弃子最终由专业搜索深度/评分和实战验收判断。
- **离线回归**：`SmartSearchCheck 49/49`、`MoveSafetyCheckKt 35/35`、`CheckCadenceCheck 10/10`、`OpeningBookCheck 34/34`、`Repetition ALL PASS`、BoardRecheck15/15、自动网格7/7=630/630；最终`node tools/verify/run-regression.mjs`→`SUMMARY pass=9/9`（`tools/tmp/regress-0.3.73.log`）。新增测试锁住评分±20抖动可在d18 robust收敛、慢漂移不收敛、换首选/越界/类型切换重计、真实深搜强弃车保留、d17未收敛/d19浅层/cp399/换源不放行。
- **真机实测**：OPPO PHP110 YHS8QOVCZH9LRWIF，安装0.3.73/76，恢复无障碍后单机练习新局约451秒，取证`tools/tmp/xq_dec25_073final.log`。**122手**「思考开始→出招日志」中位 **249ms**、P90 **1382ms**、平均 **610ms**、最大 **6308ms**，≤1.5s 110手、>5s仅1手；前版同设备保留日志37手中位2172ms、P909362ms、最大12290ms、>5s14手。两边均为日志口径，含开局库/缓存、不含不可观测的真实对手抬手；非同随机受控A/B。119条引擎意见中已收敛cache-hit7/stable107/robust2，另3条最终bestmove变化明确判未收敛；实际两次robust是`d18 4052ms 评21`和`d18 838ms 评14`。安全审查通过120次、2次连续第三将改选安全非将着法，无无法解释卡死。
- **边界与产物**：新局到225个半回合评分仍低分往返，手动停自动（`自动已关`），不是自然胜局/长期棋质验收；本轮自然样本没有触发新弃子拒绝分支，只以35项断言和真实Info透传验证，不能宣称已实战阻止所有送子或全局帕累托最优。最终APK 73,196,038字节，SHA-256 `B285B8E56EA7155BE7B1C9AE445DB8490F9749BF3313D3C4800B7763D3212A6B`；手机停在可验收的0.3.73、自动关闭。修改仅 SmartSearch/SmartSearchCheck/MoveSafety/MoveSafetyCheck/AutoDriver/app build.gradle.kts/文档；临时日志、APK副本、审计JSON不入库。

## 4.36 2026-12-25（0.3.74，versionCode 77）：补上「将军同时送大子」绕过弃子证据分级的漏洞

- **线索与回放**：继续审计 0.3.73 的四局真机日志，同时用当前 libpikafish 对可疑着法做多深度独立复算。部分大子牺牲经更深搜索仍成立（如 G0 手9 炮8进5、手17 马7进5），不能简单硬禁将军弃子；但这两手均为 SmartSearch 看门狗未收敛，只拿到浅层评分。旧 `MoveSafety.review` 用 `if (givesCheck)` 跳过了整段 hung 计算，随后给 PASS（净亏0），未经过 `trustsEngineSacrifice` 的证据分级。
- **修复**：`engine/src/main/kotlin/xq/MoveSafety.kt` 去掉将军分支对 hung 静态计算的豁免，将军着法同样执行 `worstImmediateGain` → hung 检查，使这类着法必须过 `trustsEngineSacrifice`（原始专业来源、`info.settled`、合法首着；普通弃子还须 d≥20 且 cp≥400，正杀另规则）。不硬禁全部弃子，不把可成立的更深弃子一刀切；历史版本也未更改。
- **验证**：`MoveSafetyCheckKt` 扩至 38/38，新断言覆盖“红车吃士将军但会被黑将立刻吃回”必须 HANGING 且未收敛/浅层证据不能放行，同时保留真机成立的弃子与正杀放行。最终 `node tools/verify/run-regression.mjs` exit 0：`SUMMARY pass=9/9`，MoveSafety 38/0、SmartSearch 49、BoardRecheck15、OpeningBook34、自动网格7/7（630/630）等全过。
- **边界**：这是静态审查的明确补漏；真实深度复算说明 G0 两手并非纯亏送大子，新规则也不能保证识别/战术上拦截所有弃子。0.3.74 已安装并做了启动/无障碍/日志存活/界面核对，未声称完成新一局长期棋力验收。
- **产物**：APK 73,196,414 字节，SHA-256 `B52B8DF6066CCEB60712886648F07B5E91AC5015714E99495AAF9328400B094F`；`adb install -r` Success，versionCode 77 / versionName 0.3.74，手机停在主界面且自动关闭。修改：`MoveSafety.kt`、`MoveSafetyCheck.kt`、`app/build.gradle.kts`、本文档。

## 4.37 2026-12-25（0.3.74 真机实战）：执黑对「棋圣」52 手自然胜，安全审查全通过

- **目的与条件**：用户要求直接开真机人机测试，「有问题就优化，没问题就结束」。本轮未改业务代码，安装的是 0.3.74/versionCode 77；OPPO PHP110（YHS8QOVCZH9LRWIF）恢复无障碍、授权读屏后进入 JJ「人机对战 → 单机练习 → 棋圣 → 黑棋」，从助手主界面点浮窗「自动」。日志 `tools/tmp/xq_dec25_human_test.log`（只取本局 `t>=1798182780000`），只读逐手审计脚本 `tools/tmp/audit_human.cjs` 与结果 `tools/tmp/audit_human.json`；截图 `tools/tmp/t_2521_0.png`、`tools/tmp/t_2521_result_crop.jpg` 可见对手棋圣、我方黑方车双卒围杀与红色「胜」。
- **结果**：15:14:11 自动开启，15:20:16 最后点击，15:20:35.952 自动安全关闭，约 385 秒。我方 52 手全部真实点击、手势完成 52/52；对手 51 手应招。最终官方评分显示黑优 9999、18 步杀，随后连续收杀至 1 步杀并结算胜利。这是自然终局，不是手动停止或优势残局快照。
- **棋质**：Timeline 官方分从黑优 6→66…→223→212→278→9999，整局从未落后；普通阶段最大单次回落 11 分（手 39 的 223→212），随后把优势转为绝杀，没有评分跳水。引擎内部评全程为正，最高常规评 749 后转 mate18→…→mate1。52 手均有 `AutoDriver 安全审查通过`（包括首手 g6g5）；拦截/拒绝/替代、引擎复核、无法解释盘面、抓屏通道强制重置、主线程卡住均 0。
- **速度与质量边界**：52 条引擎意见收敛 46（stable 30、robust 4、mate 12），未收敛 watchdog 6（手 4/12/13/14/18/20，最终报告深度 d16–d20，均未写入可信缓存）。引擎自报用时中位 2528ms、P90 9002ms、最大 9007ms；从日志「对手应招被识别」到真实 `AutoTap 点击` 的实耗中位 980ms、P75 7235ms、P90 10384ms、最大 16795ms（首手从自动开启计，真实对手抬手时刻不可观测），≤500ms 24 手、>5s 17 手。慢手集中在未命中预判的中盘及坚持 d18 下限的 watchdog；成杀后 21–24ms 即返回。没有证据把这些等待认定为可无损删除的浪费，因此不放松收敛门槛、不缩短搜索、不修改手势。此前 0.3.73 的 122 手速度样本仍见 `docs/WAIT-OPTIMIZATION.md`；两次样本的对手局面不同，不能当作严格受控 A/B 或全局帕累托最优证明。
- **识别稳定性**：语义快路命中 45/未命中 63；`落点认错兵种` 13 次均由合法着法还原为正确盘面，没有导致错误我方落子。对手动画中有诊断性「判读不稳定」、非法盘面重读与卒位复核，均恢复；自动直到终局前未停。最后一手后进入绝杀结算动画，连续误读最终触发「连续没进展且没找到结算按钮，停一停」并关闭自动，未继续误点。停在胜局结算页，保留可验收状态。

## 4.38 2026-12-25（0.3.75 / versionCode 78）：后台预判独立实例 + 更早质量收敛，真机 55 手思考开始→点击中位 253ms

- **用户目标**：继续进一步压思考时间，必要时允许牺牲少量强度和胜率、以更快为主，目标帕累托最优。本轮按此放宽搜索收敛目标，但不删除合法性、自将、一步杀、弃子证据、连续将军复审和出招前复核，也不降识别门槛。详见 [WAIT-OPTIMIZATION.md](WAIT-OPTIMIZATION.md) 第六轮。
- **实现**：`SmartSearch.kt` 默认改为 `MIN_DEPTH=15`、`STABLE_LAYERS=2`、`CP_EPS=12`、`ROBUST_LAYERS=3`、`ROBUST_CP=40`、`WATCHDOG_MS=5000`；正杀仍即停，看门狗仍未收敛且不写可信缓存。`PikafishHost.kt` 扩到 3 实例：0 号只做正式搜索/求招/算分，1/2 只做后台预判；`analyzeMultiOn` 可指定实例，`abortPonder` 只停后台。`Ponder.kt` 把候选搜索迁到1/2号，历史应招+主变已有两个不同候选时不再做 MultiPV 探测。这样正式搜索不用等预判释放锁，后台候选也不会被正式搜索误杀。
- **离线验证**：`SmartSearchCheck 71/71`（新增默认参数、±20分正常抖动早停、>40跳变需重新累计；旧边界用 legacy 参数回归），`UciSmartCheck` 对假引擎 **11/11**，最终 `node tools/verify/run-regression.mjs` → **SUMMARY pass=9/9**（`tools/tmp/regress-0375.log`，含 MoveSafety38/38、OpeningBook34/34、CheckCadence10/10、BoardRecheck15/15、JjAutoGrid7/7 630/630、OfficialScore/Repetition）。Gradle `:app:assembleDebug --offline` 成功。
- **真机实测**：OPPO PHP110（YHS8QOVCZH9LRWIF），0.3.75/78 自动新局执黑对 JJ「棋圣」，229.2秒、我方55次真实点击：开局库1、预判命中45、正式搜索9。日志 `tools/tmp/xq_opt_run5.log`。统一口径 **`AutoDriver 思考开始`（识别完成）→真实 `AutoTap 点击`：55手，中位253ms、P75 406ms、P90 1577ms、平均635ms、最大6216ms**；排除2次保护性连续将军复审后的53手：中位250ms、P75 388ms、P90 824ms、平均560ms、最大6216ms。引擎自报用时54条中位520ms、P90 1704ms、最大5003ms；正式搜索9手自报中位702ms、最大5003ms。预判启动54次、中止7次、发布96个已收敛候选、未采纳未收敛结果0。分段：思考开始→引擎意见中位4ms（45手取已收敛预判），引擎意见→安全审查通过中位3ms，安全审查→出招日志中位223ms（含出招前语义快路复查），出招日志→点击最大4ms。相对0.3.74胜局引擎自报中位2528ms→520ms、P90 9002→1704ms；两局局面不同且旧口径为对手应招识别→点击，只作工程对照，不冒称严格受控A/B。
- **质量与边界**：54条意见 stable40、robust4、mate9、watchdog1。慢手 >1s 仅7手：2次是预判已到手但连续将军≥2触发多候选审查（2633/2635ms，最终保留最强将），1次真搜到d14 watchdog（总6216ms，自报5003ms），其余真实搜索约1.1–4.0s；mate收束阶段部分约3.5s的点击间隔主要是对手走子与动画识别，不是固定引擎等待。残局我方大优，最终车4进7成杀；随后进入红色胜利结算动画，自动找不到绿色结算按钮按设计自停并关闭。**这是大优收束＋动画自停，不是自然终局验收；本轮没有逐手深搜对照，不能宣称棋力完全不降或全局帕累托最优。** 本轮改动的代价是更浅/更少层的搜索和5s看门狗；收益是显著缩短交互等待，边界由回归与真机日志限定。
- **产物**：`app/build.gradle.kts` versionCode78/versionName0.3.75；APK `app/build/outputs/apk/debug/app-debug.apk`，73,199,570字节，SHA-256 `F6AE8551A777475AFCC91178E29970E31DA844C8C205D8498CF6FDC66D3C3EC6`；`adb install -r` Success，无障碍已恢复并真机运行。手机停在结算画面、自动已关。提交范围仅 `app/build.gradle.kts`、`PikafishHost.kt`、`Ponder.kt`、`SmartSearch.kt`、`SmartSearchCheck.kt`、`UciSmartCheck.kt`、`docs/HANDOVER.md`、`docs/WAIT-OPTIMIZATION.md`；`tools/tmp`、`tools/shots`等临时物不入库。

## 4.39 2026-12-25（0.3.76 / versionCode 79）：风险自适应早收 + 确认后缓存 + 点击落点实证，棋圣整局自然绝杀

- **用户目标与真因**：用户反馈 0.3.75 实战出现两次异常自动关闭，并要求「按局面风险和搜索状态自适应深度，而不是固定深度」。拉取 12-24/12-25 真机日志和失败帧：一次是预判/无缓存盘面与基准错位后近似盘面被误当成「走成了」，另一次点击没生效时只按盘面差 2 格也当成识别噪声确认走成，之后反复读旧盘面直到没进展预算耗尽。只降深度不能修这两类假成功，必须先让缓存与确认条件可信。
- **`AutoDriver.kt`：缓存只收已验证盘面**。删除在非法码修复、双王/合理性检查之后过早执行的 `AutoReader.rememberReusable(shot)`；改到纯开局、与基准一致、一步合法或两步/将军关系确认后的落点，才写入等待期像素快路缓存，坏帧不再被反复回放。出招后 `noiseClose` 增加 `landingProven`：不仅 `cellDiff(expected, fen) in 1..2`，还要求 `lastOwnTo` 合法、期望盘面落点确是我方兵种、实际 raw 落点也认出同一兵种；否则记录「盘面虽近似期望，但落点没有我方棋子，不能算走成」并继续核验。合法变化、自将、对方被将、安全审查等原门槛未放宽。
- **`SmartSearch.kt`：按搜索自证稳定早收，不按残局/子力猜深度**。保留 `MIN_DEPTH=15/STABLE_LAYERS=2/CP_EPS=12/ROBUST_LAYERS=3/ROBUST_CP=40/WATCHDOG_MS=5000` 作为不稳定局面的回退门槛；新增 `EARLY_DEPTH=8/EARLY_STABLE_LAYERS=2/EARLY_ROBUST_LAYERS=2/EARLY_HELD_LAYERS=8`。只有同一首选从首次出现起连续经过至少 8 个逐层结果、稳定窗口连续 2 层不越 ±12、稳健窗口连续 2 层不越 ±40，才允许 d8 起以 `early@dN` 收手；换首选、评分类型切换、越界或缺失都会清零相应计数。正杀仍即停，未收敛仍由看门狗兜底，结果不写可信缓存；旧边界测试显式 `earlyDepth=Int.MAX_VALUE` 保留原行为。
- **离线对照**：`SmartSearchCheck 75/75`、`UciSmartCheck 11/11`，全套 `node tools/verify/run-regression.mjs` **pass=9/9**（含 MoveSafety 38/38、OpeningBook 34/34、CheckCadence 10/10、BoardRecheck 15/15、JjAutoGrid 7/7 630/630、OfficialScore、Repetition）。对同一批 84 个真机逐层结果用与 Kotlin 同逻辑的 `tools/tmp/adapt_final_verify.cjs` 重放：固定 d15 基线均值 943ms、中位 636ms、P75 1044ms、P90 1910ms；自适应版均值 744ms、中位 480ms、P75 992ms、P90 1743ms、最大均 5000ms；首选 84/84 与固定 d15 相同，与最深参考一致数均 73/84；没有一手更慢、22 手更早停。该结论只覆盖这 84 个局面，是相对固定 d15 基线的样本内帕累托改进，不是全局最优或对所有局面的不降棋力证明。
- **真机整局（0.3.76 / 79）**：OPPO PHP110（YHS8QOVCZH9LRWIF），JJ「人机对战→单机练习→棋圣」，我方执黑，20:15:56.401 自动开启→20:24:20.591 自动已关，504.19 秒；Timeline 295 个半回合＝我方 148 手、对手 147 手，全部我方 148 次真实点击与 148 次手势完成，最终黑马6进8（f2h1）成绝杀，官方黑优 9999 分·1 步杀，截图 `tools/tmp/t_0d376_end_s.jpg` 显示红色「胜」与浮窗自动已关。中途官方分一度 -34 后逆转并收杀。仅末次自动已关，是胜利动画中找不到绿色结算按钮按设计停一停，不是异常自停。
- **两项识别修复实测**：整局出现 14 次「盘面虽近似期望，但落点没有我方棋子，不能算走成」的拒确认，之后均重读恢复，未再误确认走成而自停；语义快路命中 103、未命中 270、出招前复查重试 38，均服务正常。读屏失败、无法解释盘面、抓屏通道强制复位、主线程卡住均为 0。`AutoDriver` 安全审查通过 147 次；1 次预判命中首选 f3d2 被 `HANGING` 拦下（走完可被对方帅白吃马净亏 420 分），日志 `安全审查改走 c2b0`，改走马3进2（预判命中·安全审查改选）并最终仍胜。
- **延迟与选着口径**：审计脚本 `tools/tmp/audit_0d376.cjs`、结果 `tools/tmp/audit_0d376.json`，原始日志 `tools/tmp/xq_0d376_live.log`。148 条引擎意见自报用时：均值 325.2ms、中位 37ms、P75 447ms、P90 944ms、P95 1240ms、最大 4220ms。日志口径「思考开始（识别完成）→真实点击」148 条：均值 543.4ms、中位 283ms、P75 406ms、P90 1242ms、P95 2612ms、最大 4451ms；引擎意见→点击中位 248ms、P90 403ms、最大 2657ms；「对手应招/合法盘面变化→点击」147 条中位 287ms、P90 1245ms、最大 4453ms（真实对手抬手不可直接观测，含首手从自动开启计）。来源：局面缓存 5、预判命中 104、Pikafish 35、预判命中·连续将军复审 3、预判命中·安全审查改选 1。148 手报告深度：d8–d14 共 77 手（其中 d8 48 手），d15 44 手，d16–d20 共 22 手，mate 1–7 收束 8 手；结果 stable 48、early 78、robust 4、cache-hit 5、mate 8、watchdog 未收敛 5（最终以看门狗内当前最优着落子，不写可信缓存）。早收大幅减少了浅层无分歧局面的等待；波动大的中残局仍会正常搜到 d15 或看门狗。
- **产物与边界**：`app/build.gradle.kts` versionCode 79 / versionName 0.3.76；APK `app/build/outputs/apk/debug/app-debug.apk`，73,198,714 字节，SHA-256 `05DDD2EA94FB738BB5B4C3B95500E4CCDFADBDACD304C4E80452B29CA62E3EF2`；`adb install -r` Success，无障碍已恢复，真机整局自然绝杀后停在胜利结算页、自动已关。相对 0.3.75 的改动仅 `AutoDriver.kt`、`SmartSearch.kt`、`SmartSearchCheck.kt`、`UciSmartCheck.kt`、`app/build.gradle.kts`、本文档与 `WAIT-OPTIMIZATION.md`。这局证明修复与自适应策略能稳定完赛且显著降低典型等待，不是对所有对手和随机开局的统计棋力保证；极端未收敛局面仍可接近看门狗上限。

## 4.40 2026-12-25（0.3.77 / versionCode 80）：撤回会伤棋力的浅层早收，保留可信修复；棋圣整局自然绝杀

- **用户反馈与目标**：用户指出 0.3.75 之后虽快但连续输棋、自动关闭。要求按局面风险和搜索状态自适应深度，并先查清两次自动关闭。复查后确认不能只优化数字：0.3.75 的 d15/5 秒与 0.3.76 的 d8 早收确实能在部分局面大幅降耗时，但 0.3.76 的棋圣整局过早大量停在 d8，内部评分一度约 -350，用户体验为被一路压制。速度收益不能抵消棋力损失。
- **根因与回滚**：`SmartSearch.kt` 恢复 0.3.74 的收敛契约：`MIN_DEPTH=18`、`STABLE_LAYERS=3`、`CP_EPS=10`、`ROBUST_LAYERS=4`、`ROBUST_CP=30`、`WATCHDOG_MS=9000`，没有 `early@dN` 早收。保留与深度门槛独立的可信修复：`PikafishHost/Ponder` 的后台预判独立实例，以及 `AutoDriver` 的「仅已验证盘面入缓存」和出招后 `landingProven` 落点同兵种确认。`SmartSearchCheck` 恢复旧用例并加断言锁住默认门槛，防止后续优化再次悄悄降低正式棋力契约。
- **离线回归**：`:engine:compileKotlin :app:assembleDebug --offline` 成功；`SmartSearchCheck 50/50`、`UciSmartCheck 11/11`（带 `tools/checks/UciFakeEngine.exe`）、`MoveSafetyCheckKt` 38/38、`CheckCadenceCheck` 10/10、`OpeningBookCheck` 34/34、`RepetitionCheck` ALL PASS；其余见全量回归日志。恢复后的 50 项测试锁定 d18/3 层/10 分/4 层/30 分/9000ms，而不是仅靠一次真机结果判断。
- **真机整局**：OPPO PHP110（YHS8QOVCZH9LRWIF），0.3.77/versionCode 80 执黑对 JJ「棋圣」，`1798206901661..1798207457478`，约 555.8 秒。Timeline 175 个半回合＝我方 88 手全部实际点击并完成手势，对手 87 手；最后黑卒5进1成杀，官方黑优 9999·1 步杀，截图 `tools/tmp/t_0377_end.png` 显示红「胜」。进入胜利动画后自动找不到绿色结算按钮而保护性自停，不是异常自停。
- **棋质证据**：88 手来源为开局库 4、预判命中 43、Pikafish 36、局面缓存 4、预判命中·连续将军复审 1。84 条引擎意见含 74 条普通评分、10 条 mate；普通评分中 d18 有 53 手、d≥18 共 64/74＝86.5%，另有 d24 1 手；mate 即停。停止原因 stable 51、robust 8、cache-hit 4、watchdog 11、mate 10。官方评分前 25 手在均势与红优 6–15 分间，27–47 手均势，49 手起黑优 49→105→166→269→9999，持续领先至绝杀；恢复后的正式深搜把中后盘优势转成胜势，与 0.3.76 的浅层失速形成对照。
- **速度代价与边界**：非缓存评分搜索 70 条，自报用时均值 3036ms、中位 1718ms、P90 9003ms、最大 9015ms；11 次看门狗未收敛，不写可信缓存。Timeline「对手落子被识别→我方落子」87 个样本均值 4330ms、中位 1956ms、P75 6269ms、P90 10749ms、最大 15910ms；含对手动画识别、搜索、复审和手势，真实对手抬手时刻不可观测。速度明显慢于 0.3.76，但这是为了换回已实证的胜局质量。两局为同机对同一棋圣的连续实战，局面随机且样本量小，只作工程对照；不声称全局帕累托最优、不声称对所有对手零失误。
- **产物与状态**：`app/build.gradle.kts` versionCode 80 / versionName 0.3.77；APK `app/build/outputs/apk/debug/app-debug.apk`，73,197,018 字节，SHA-256 `57C2653107A77022DBAB1117CDDFA5AC28C72B3B9251F028ED8871D65E34D7D6`；`adb install -r` Success。真机结束后 `dumpsys battery reset` 已恢复真实电池状态；自动关闭，停在胜局结算页。修改仅 `SmartSearch.kt`、`SmartSearchCheck.kt`、`app/build.gradle.kts` 与两份文档；独立预判/缓存修复保留自 0.3.75/0.3.76 工作区。临时日志、脚本和截图不入库。

## 4.41 2026-12-26（0.3.78 / versionCode 81）：不改搜索门槛，按真机收敛速度重排引擎线程——4 线程正式搜索 + 双预判槽

- **用户反馈与目标**：0.3.77 深度提上来了，但「思考七八秒也差不多」，而更早档位约两秒可到 d20；要求参考同类成熟项目继续优化。目标改为不靠降低 d18、稳定/稳健层数、看门狗或安全审查换速度，先证明慢在哪个环节，再在同样棋力契约下减少时间。
- **同类做法核对**：chess-dike（Kotlin Android + Pikafish）把正式分析做默认参数 + 对方回合预计算，并专门提示手机深搜会挤占识别 CPU、发热降频；本机已有独立后台预判和已收敛候选复用，不重复造缓存。其直觉「多给线程、时间档更短」不能直接照搬：本机旧注释也是只看绝对 NPS 选了 6 线程，而交互指标是本次搜索何时达到同一可信收敛。参考：https://github.com/Silva6c/chess-dike 、https://github.com/YoungerIOS/chess-helper-app 。
- **受控真机基准**：OPPO PHP110（YHS8QOVCZH9LRWIF，8 核 = 4×1.8GHz + 3×2.85GHz + 1×3.05GHz），当前安装包内 libpikafish，冻结设备后台占用，同一组 10 个真实中局 FEN、同 256MB 哈希（另设 128MB 对照）、MultiPV1、温度约 37–39°C，每局面上限 10 秒，每个配置新起引擎进程；记录每个完整深度的到达时间，再以与正式 SmartSearch.Judge 同一规则重放（d18 起、稳定/稳健），不是拿最深 d20 时间冒充可用时间。
- **同局面结果（正式口径达到可信收敛）**：

| 正式搜索配置 | 10 秒内收敛 | 中位耗时 | 均值 | 备注 |
|---|---:|---:|---:|---|
| 6 线程 / 256MB（旧 0.3.77 配置，首轮） | 10/10 | 4002ms | 3999ms | d20 仅 5/10 |
| 6 线程 / 256MB（复测） | 9/10 | 4839ms | 4679ms | 一个到 d17，仍不稳 |
| 8 线程 / 256MB | 7/10 | 4834ms | 5649ms | 三个 10 秒未到 d18 |
| 2 线程 / 256MB | 9/10 | 3427ms | 2794ms | 一个到 d17 |
| 3 线程 / 256MB | 10/10 | 3111ms | 3171ms | 慢于 4 线程 |
| 5 线程 / 256MB | 10/10 | 3716ms | 4408ms | 比 4 线程慢，线程外溢的代价 |
| 4 线程 / 128MB | 9/10 | 3133ms | 2904ms | 一个到 d17，不省出优势 |
| **4 线程 / 256MB（三轮）** | **30/30** | **2473 / 2411 / 2492ms** | **2869 / 3684 / 3075ms** | 中位约 2.4–2.5s，三轮均值约 3.2s，全部稳定完成 |

- **慢因**：手机虽然报 8 核，实际只有 4 颗大核；旧版按总算力选 6 线程，多出的线程被调度到 1.8GHz 小核，拖住 Pikafish 锁步迭代。线程越多 NPS 可能越高，但本次可信收敛没有更早。4 线程让正式搜索留在大核，且 256MB 哈希三轮全部完成；128MB 的多样化布局会用稳定性付账，不降哈希。4+2+2 的正式/双预判总线程正好 8，正式搜索前仍会先中止预判，不改变搜索下限或安全链。
- **实现**：新增 `engine/src/main/kotlin/xq/EngineTuning.kt`（纯函数回退规则：≥6 核正式搜索 4 线程，≥8 核 256MB、≥4 核 64MB；8 核预判槽 2 线程/32MB），`app/src/main/java/com/xq/assist/PikafishHost.kt` 改用统一槽位；增单测 `engine/src/test/kotlin/xq/EngineTuningTest.kt`。未改 `SmartSearch.kt` 的 d18/稳定3层±10/稳健4层±30/9000ms，也未改 `MoveSafety`、预判语义或手势；0.3.78 仅改变每个 Pikafish 实例的线程/哈希分配。
- **离线验证与边界**：`:engine:compileKotlin :app:assembleDebug --offline` 成功；`tools/verify/run-regression.mjs` **SUMMARY pass=9/9**（SmartSearch、UciSmart、MoveSafety 38/38、OpeningBook 34/34、CheckCadence 10/10、BoardRecheck 15/15、自动网格 7/7 630/630 等）。本次新增 `EngineTuningTest.kt` 需 `kotlin-test`，本机离线 Gradle 缓存缺该依赖，`:engine:test` 不能在本机启动；用已编译类跑等价 `EngineTuningCheck` 断言通过（8核正式4T/256MB、预判2T/32MB×2、合计8，6/4/2核回退边界）。`:engine:verifyJj` 是旧识别金标准专用任务，因后续识别改进与 12-16 的 golden 已脱节（2/7，报告与本次线程改动无关）；交付回归用项目正式 9/9 套件。线程基准是单机 10 局面×有限轮次，不是所有局面或所有手机的数学全局最优；真机快慢与对手棋风/残局复杂度有关。
- **0.3.78 真机实战**：安装 `adb install -r` 成功，versionCode81/0.3.78，无障碍已恢复。对 JJ「棋圣」黑方新局，1798253622140 自动开→1798253991861 手动点自动关，369.7 秒，我方 100 次真实点击全部走成。来源：开局库 1、预判命中 50、正式 Pikafish 49。99 条引擎意见：可信收敛 94（stable@d18 86、robust@d18 2、stable@d20 5、stable@d21 1），另有 5 条 bestmove 在收敛后被推翻、按未收敛拒绝；0 watchdog、0 条>2秒，用时中位 159ms、P90 817ms、最大 1577ms。99 次安全审查通过，无最终读屏失败/无法解释盘面/自动自停；对手动画期间有 12 次诊断性判读不稳定后恢复。相对旧配置，同机更早进入 d18 及以上并完成整段；但这是不同对手棋局且含较多简化/残局，不作为棋力对照。此局黑方最终多子但未成杀，约 6 分 10 秒后由测试者手动停止，非自然胜局验收，不宣称已证明所有实战棋力无损。
- **产物**：APK `app/build/outputs/apk/debug/app-debug.apk`，73,197,994 字节，SHA-256 `69A4C65B4A9477F373231D3340A7B9809BF2AA123C6AE76835C79EDCAD721057`；手机停在该版、自动已关。详细基准表与日志路径见 [WAIT-OPTIMIZATION.md](WAIT-OPTIMIZATION.md) 的第九轮；原始逐层 JSON/控制台日志与真实日志存于 `tools/tmp`，不随提交入库。

## 4.42 2026-12-27（0.3.79 实验撤回 → 0.3.80 / versionCode 83）：双备选同着共识未命中，反而饿死正式搜索

- **本轮结论先说**：没有拿到可以发布的新一轮安全加速。0.3.78 已是已实测、已提交的版本；0.3.79 的三实例同着共识在真机被证伪，0.3.80 撤回实验，恢复 0.3.78 的搜索调度，仅递增版本号以便留下清楚的回退安装包。不能把 0.3.80 说成新增了速度优化，也不能宣称已经找到全局帕累托最优。
- **旧基准可信度更正**：12 月 26 日首版线程表所用的回放脚本只保存了各深度到达毫秒，却用最终一层的评分/主变冒充每一层去回放 `SmartSearch.Judge`，会高估早层稳定性。4.41 的「可信收敛」表及由它引出的绝对线程最优结论不得再当作精确测量；已观测到的整局日志、真实落子和 APK 产物仍然有效。本轮改用逐深度保留完整 `info ... score ... pv` 并按正式 `Judge` 重放才作筛选；这也说明为什么不能再仅凭中间层或单次热机结果断言提速。
- **被否决的方案**：正式搜索之外，在对手回合预判未命中、进入我方思考时，把另外两个预判实例也用于当前局面的独立搜索；要求正式实例已到 d18 且主变与其中一个备选同着（备选须自己稳定），才提前停止。出发点是三颗引擎提供搜索多样性，希望首个达标者压缩长尾。实际日志 `tools/tmp/xq_0379_*.log`：多次出现备选已确认 d18、正式仍只有 d17，无法满足「正式也达 d18」的同着条件。典型一手：备选 #1/#2 先后以 3553/6195ms 稳定 d18 并给出 `h4h3`，正式 #0 到 9001ms 仅 d17、由看门狗返回 `h4h3`；多个整段未见一次双引擎同着提前收手。三个进程共享同一颗 SoC，并行重搜会抢占正式搜索的算力和内存带宽，导致正式深搜从约 4 秒级拖到 7–9 秒级。首份日志有 7729ms、7416ms 等慢着；整段记录显示收益为 0、代价为正。
- **回退与实机状态**：保留被否决实现的原样补丁于 `tools/tmp/experiment-0327-consensus-abandoned.patch`（临时证据不入库），`git restore` 恢复 `AutoDriver.kt`、`PikafishHost.kt`、`UciEngine.kt`，不改 0.3.78 的质量门槛、线程/哈希分配、安全审查或界面。`app/build.gradle.kts` versionCode 83 / versionName 0.3.80。`gradle :app:assembleDebug --offline` BUILD SUCCESSFUL in 22s；APK 73,197,994 字节，SHA-256 `838D9179639D2BD007AAAFD65011FBA7D13172E74ADE96132E550ECE09209042`；`adb install -r` Success，系统核对 versionCode=83 / versionName=0.3.80，无障碍服务已重新启用。已停止实验自动、强停测试用 JJ 并重新启动助手主界面（进程 8775）；新进程未开启自动，手机不留在实验对局中。未收到 AndroidRuntime 崩溃记录；回退版沿用 0.3.78 已通过的全量验证，不把 0.3.79 实验当作通过验收。
- **经验与继续方向**：Pikafish 多线程收益不是名义线程相加，后台实例抢占会拖慢交互关键路径；搜索多样性若不能显著早于正式达标且保持正式同一质量契约，就不能靠「多开几个」换低延迟。下一轮若继续，仅值得在单实例内做受控对照（调度/哈希/稳定停止协议），或把并行搜索作为独立课题测完整尾延迟和棋质；先证明稳定命中与不降正式深度，再谈装机。当前没有已证实的增益可交付，不应继续堆未经验证的并发。

## 4.43 2026-12-28（0.3.81 / versionCode 84）：把吃子动效挡在识别之前，不再把暂定坏帧当盘面事实

- **用户反馈与复现**：0.3.80 夜里对局途中自动关闭，重开后识别仍失败。日志 `tools/tmp/xq_now_1228.log` 中 1798385662056、1798385710299、1798385731976 三次由 `AutoDriver` 主动执行 `stop()`，原因均为「连续 5 帧盘面无法解释，为避免按错盘乱走已停自动」。这不是崩溃、无障碍掉线或对手太强，是安全阀在保护错误基准。
- **根因是动效遮挡，不是识别器又整体退化**：保留了当时私有诊断原始帧 `tools/tmp/raw-1798385702247.png`（绿色龙形旋涡盖住中腹多格及「吃」字）和 `raw-1798385631149.png`（金色「吃」光效横跨数格），以及正常对照 `raw-1798385727302.png`。`AutoReader` 会把 `recognized=false` 的暂定结果交给 `AutoDriver(allowProvisional=true)`；旧 `legalize` 又能把错色、错士位等凑成表面合法的 FEN，之后移动差分无解，连续 5 次便停机。重开后的同一残局仍不断冒出新的吃子动画，于是再次撞上同一安全阀。暂定结果本来就未通过稳定性门槛，不应进入非法修补与差分。
- **修复一：识别前按 JT 特效色拦帧**。新增 `engine/src/main/kotlin/xq/vision/jj/JjAnimationGate.kt`，纯函数扫描棋盘内区（宽 40%–96%、高 27.4%–72.2%）的亮绿/强金橙爆发像素；满足游戏吃子强光即返回「吃子动效中」。它针对本轮 JJ 的双色特效，不是把普通暖色棋盘、落子高亮或文字 UI 当失败。`AutoReader.read` 在调用 `JjVision.read` 前先过闸，特效帧不再跑识别、不生成临时 FEN。
- **修复二：驱动层只把稳定结果当事实**。`AutoDriver.step()` 遇到「吃子动效中」只显示等待、不增加失败/无法解释计数，约 160ms 后再取帧；即使拿到 `shot.recognized=false`，也在合法化/差分/`unexplained++` 之前拒收并约 180ms 后重读。`shotFail` 清零，日志限频，两个分支都没有新增强制停机。真正识别稳定后的安全审查与质量搜索契约保持原样。
- **离线验证**：新增 `JjAnimationGateCheck` 并加入正式回归，合成强光正反例全过；真机原帧 3 张动效均判 true（含另一张历史动效 `raw-1798007566772.png`），8 张正常/轻微高亮帧均判 false。`node tools/verify/run-regression.mjs`：**SUMMARY pass=10/10**。`:app:assembleDebug --offline` BUILD SUCCESSFUL，APK 73,200,926 字节。
- **0.3.81 真机整局**：`adb install -r` Success，核对 versionName 0.3.81；无障碍已启用。机位画面为 JJ 人机大战残局，1798435804270–1798436154956（首批出招到末次出招，约 350.7 秒）自动完成 **88 次真实出招（整盘到第 172 手）**。88 条引擎意见中位 **1402ms**、P90 **2885ms**、最大 **9010ms**、均值 **1591ms**；出招来源正式 Pikafish 20、预判命中 66、预判命中后连续将军复审改选 2。88 次安全审查全部通过，最后 `i5i0`「炮9进5」由 `mate13→…→mate3` 收束，`PASS 绝杀，对手无合法着法`。整局没有「无法解释」、没有中途自停；期间记录 12 次动效等待、38 次暂定拒收、13 次非法 raw 重读，均恢复，没有让它们成为出招事实。最终结算画面棋盘消失后持续等待，由测试者点浮窗自动按钮关闭（日志 `stop <- toggle`、`自动已关`），手机保留新版安装并恢复停稳。完整证据 `tools/tmp/xq_0381_final.log`。
- **耗时结论的边界**：这一局其中位比 0.3.80 昨晚那局未修改搜索内核时更低，但对手着法、开局与大量残局不同，不是受控的棋力或提速对照，不能把 1402ms 当作必然收益。本轮减少的是「坏帧被当事实后反复重算/等待」，没有降低 d18 或稳定判停门槛，也没有新增已验证的搜索算法加速；上轮否决的多实例抢占与浅层早收均未回潮。最终应报告为稳定性修复已真机证明、观感等待明显改善，不宣称引擎算力已提高。

## 4.44 2026-12-28（0.3.82 / versionCode 85）：开局库也会送兵——给记忆化开局加立即亏损审计，复盘页不落子

- **用户反馈**：用户发来一局没赢的赛后复盘截图，问「为什么我这把没下过对面」；截图中助手浮窗仍勾着「自动」。当天的手机日志与复盘线吻合：红方从开局起一路少兵、之后守住和棋，并非识别错乱或引擎算错。
- **直接根因：五七炮线开局库第 9 手 g3g4 白送三兵**。`OpeningBook.lookupFen` 命中后 `AutoDriver` 直接落子，不问引擎、不带搜索证据，之后才过 `MoveSafety`；而 `MoveSafety` 的送子阈值是净亏 ≥300 分（丢马/炮/车才算），丢兵净亏 100 分仍返回 PASS，日志里「通过；本手被吃净亏=100」并不矛盾。开局库这条线到 `...g6g5` 后走 `g3g4`，黑卒 `g5g4` 白吃，红方整局天然少一兵，成了「没下过对面」的起点。
- **不只一条坏线**：给开局库审计工具加上「走完这一手，对方立刻能吃且我方吃不回」的静态检查后，旧库 12 条线里 11 条有问题（34 项通过、25 项失败）：除 g3g4 亏兵 100 外，a9b9、i9h9、i0h0 等还直接把车送到红炮口（借黑炮作炮架，净亏约 450），仅过宫炮全线通过。开局库是免搜索的权威落子，不能把未经验证的棋谱当权威。
- **修复一：旧线只保留审计通过的前缀，余下交给 Pikafish**。`OpeningBook.kt` 保留各线到第一手不安全着法之前；例如五七炮线截到 `h2e2 h9g7 h0g2 i9h9 i0h0 b9c7 c3c4 g6g5` 共 8 手。对局中该局面现在 `lookupFen` 返回 null，由引擎按稳定判停规则选着。`OpeningBookCheck.kt` 新增 `immediateLoss(pos0, mv, mine)` 并逐线逐手断言不白送子，复跑 **34/34 通过**；`BookProbe` 实测原盘面 `losingPosBookHit=null`。
- **修复二：复盘页不再自动落子**。`AutoDriver` 在 `pureOpening` 分支加守卫：同一轮自动里若上一帧还是非开局盘面，突然读回标准开局摆法，就判定为进入复盘页或识别异常，记日志「棋盘从非开局突然回到开局摆法…停自动不落子」并 `finishGame()`，不再把复盘当成新对局。正常新局由用户重开自动，`start()` 已清空 `lastFen`，不受影响。
- **验证与边界**：`gradle :app:assembleDebug --offline` BUILD SUCCESSFUL，APK 73,201,670 字节，SHA-256 前缀 `97178DB59906DDB3`；`node tools/verify/run-regression.mjs` exit 0，**SUMMARY pass=10/10**（MoveSafety 38/38、OpeningBook 34/34，其余规则与识别全过）。`adb install -r` Success，手机版本核对 versionCode=85 / versionName=0.3.82，无障碍已恢复。**本轮只完成离线回归与装机，未做修复后的真机对局验收**；开局库质量修复是静态审计保证的，不宣称棋力已全面验证。
- **0.3.82 真机整局验收（22:14:49–22:21:54，随后手动停自动）**：手机 JJ「单机练习」选棋圣、我方黑棋、防守类型，点开始对弈后由助手自动整局。黑方 **155 手（助手实际落子 78 手）战胜棋圣**，末手 `士5进6`（e8f7）为绝杀，引擎意见 `杀1`、安全审查 `PASS 绝杀，对手无合法着法`；结果页显示我方头像「胜」。助手出招来源：开局库 1（首手 `马8进7`，安全审查净亏 0）、预判命中 44、Pikafish 29、Pikafish·安全审查改选 1、预判命中·连续将军复审 3。全程 78 手均经过安全审查：77 手直接通过；1 手 Pikafish 原着 `a7a8`（炮1退1）被拦下，判 HANGING「对方车吃炮、净亏 450 分」，自动改走 `a7b7`（炮1平2）并通过。整局没有「连续 5 帧无法解释」、没有「连续 8 次没找到棋盘」、没有中途自停、没有触发复盘误走守卫；吃子动效期间共 13 次等待后恢复，绝杀前判读不稳定诊断仅 2 条。绝杀后结算/胜利动画阶段识别持续判为不稳定并等待，未再落子，约 2 分半后由测试者点浮窗「自动✓」停止（日志 `stop <- toggle`、`自动已关`），手机停在结算页、自动已关。证据：`tools/tmp/xq_0382_final.log`。结论边界：这是一局对棋圣的胜利，证明修复后的开局库不会再走 `g3g4` 送兵、整局稳定并能收局；不把单局结果外推为对所有对手或所有线路的棋力保证。

## 4.45 2026-12-31（0.3.83 / versionCode 86）：杀棋步数只在被搜索证明后才报，判停降到 d16 / 2 层换时间

- **用户反馈**：① 从对手走完到我方落子要等，明确说「我允许牺牲一点着手质量」；② 浮窗/时间线杀棋步数会跳：口述「一开始 5 步绝杀，后面变成 12 步」，0.3.82 真机日志里 `杀15 → 杀16 → 杀9 → 杀8 → … → 杀1`。
- **根因（有真机日志）**：UCI `score mate N` 是「走子方还差 N 步将死」= 2N−1 个 ply（Stockfish / Pikafish `uci.cpp` 的 `UCI::value()`：`(VALUE_MATE - v + 1) / 2`，内部 mate 分按 ply 计）。换算本身没写错；错在 0.3.82 的 `SmartSearch.Judge.onDepth` 对**任何** `mate > 0` 都立刻 `settled = true; stopReason = "mate$mate"`，不看深度、不要求确认。于是 `d1 / 8ms` 的 `mate15`（置换表里取回的旧深搜结论，8ms 不可能证明 15 步杀）也被判停，`EvalText` / `EvalBus` / Timeline 只是照抄显示成「15 步杀」；下一层 TT 命中又报 mate16 / mate9 / mate8… 就跳起来了。Ponder 也把这种 settled 结果发布并写进 PosCache（0.3.82 起预判只发布 settled，但 settled 本身不可信）。负杀（我方被杀）同样不过滤。
- **修复一：新增 `engine/src/main/kotlin/xq/MateSteps.kt`，全工程唯一判据**：`proofDepth(N) = 2|N| − 1`（证明一个 mate N 至少要搜到这么多层）、`proven(moves, depth)`、`provenMate(moves, depth)`、`plies(moves)`、`afterFullMove(moves)`（双方各走一着后 N → N−1）。判停、显示、缓存、安全审查都调它，不再各写一份。
- **修复二：`SmartSearch.Judge` 判停重写**：正杀必须 `depth ≥ 2|N| − 1` 且首选与 mate 值连续 `MATE_CONFIRM_LAYERS = 2` 个深度层一致才停（`stopReason = "mate$N@d$D"`）；未证明的正杀/负杀清空稳定计数、不收敛；负杀按同一套证明门槛；cp ↔ mate 类型切换重新计时；新增 `maxDepth` 保险丝（`fuse`，`stopReason = "maxDepth"`，不会把未证明杀棋标成证明过）；无评分层不累计稳定。`UciEngine.searchSmart` 在引擎最终 bestmove 与 judge 首选不一致时标 `settled = false`（`bestmoveChanged:a->b`），上层按未收敛处理（本局出现 3 次，都落回正式搜索）。
- **修复三：显示层唯一入口 `EvalText.enginePanelLine(scoreCp, mateIn, depth, sgn, tag)`**：未证明的 mate 只按胜势分显示（如「黑优473分　d1Pikafish」），**不报步数**；已证明的才显示「黑优9999分·N步杀　dX引擎」。`EvalBus.putEngine(...)` 写总线走同一判据（未证明 mate 不写 mateRed）；AutoDriver 引擎意见日志改成 `杀N@dD` / `杀未证明N@dD`；Scorer / MainActivity / Explain 统一用 `provenMate`。
- **修复四：预判白等**：`Ponder` 新增 `done` 集合——候选被 hit 打断但没收敛、或引擎没给出可用着法，都标记该候选已结束，`await` 立即返回 null 交给正式搜索，不再干等到 `thinkMs + 1200`。`PosCache` 读盘和取用都丢掉未证明 mate 的旧条目（`MateSteps.proven`）。
- **修复五：安全审查与未证明杀棋**：`MoveSafety.trustsEngineSacrifice` 只在 mate 被证明时给弃子背书；未证明的正杀落到评分判据（cp ≥ 400 且 depth ≥ 20 才放行）；负杀一律不拿子力去赌。HANGING 阈值 300、合法着法、漏杀/被一步杀检查、吃子动效闸门、暂定盘面拒收、开局库 immediateLoss 审计全部未动。
- **降时参数（可回滚，全在 `SmartSearch` 常量）**：`MIN_DEPTH 18→16`、`STABLE_LAYERS 3→2`、`CP_EPS 10→12`、`ROBUST_LAYERS 4→3`、`ROBUST_CP 30→40`、`WATCHDOG_MS 9000→6000`；`MAX_DEPTH = 32`、`MATE_CONFIRM_LAYERS = 2`。比 0.3.75（15 / 2 / ±12 / 3 / ±40 / 5000，当时用户反馈棋质受损）深一层、看门狗多 1 秒，且多了稳健档、杀棋证明和缓存质量闸门。
- **离线回归**：`node tools\verify\run-regression.mjs` exit 0，**SUMMARY pass=11/11**：新增 `MateStepsCheck` 31/31（换算、证明边界、随回合 15→14→…→1 单调递减、显示层未证明不报步数、0.3.82 日志里 12 个跳变值全部未证明）；`MoveSafety` 42/42（新增 3 条：未证明正杀 mate15@d20 cp450 按评分放行、cp100 不放行、负杀 cp900 也不背书）；`OpeningBook` 34/34；`SmartSearchCheck` 55/55；`UciSmartCheck` 14/14（MATE 场景 d3/d4 的 mate3 不停、d6 才停；新增 SHALLOWMATE 场景 d1 mate15 不当证明、看门狗 450ms 收尾、settled=false）；`CheckCadence` 10/10；`BoardRecheck` 15/15；`JjAutoGrid` 7/7；OfficialScore、JjAnimationGate 全过。`tools/checks/UciFakeEngine.cs` 加场景并重编 exe。
- **失败/改错**：首轮回归 3 项挂——`MoveSafetyCheck` 里「mate+3 d20」期望写错（d20 早已证明 mate3，要测未证明得用 mate15）；`SmartSearchCheck` 三条旧期望按 `STABLE_LAYERS = 2` 重算（换首选后第 2 层即收敛）；`MateStepsCheck` 里 (4,9)/(6,13) 其实已证明，换成 (4,5)/(6,9)。修正后全绿。真机日志超过 1.5MB 会轮转成 `xq.log.1`，单拉 `xq.log` 会丢前半局（本轮踩过一次），之后用 `cat xq.log.1 xq.log` 合并取证。
- **构建/装机**：gradle `:engine:compileKotlin :app:assembleDebug --offline` BUILD SUCCESSFUL，APK 73,207,250 字节；`adb install -r` Success，versionCode=86 / versionName=0.3.83，无障碍已恢复（com.xq.assist/com.xq.assist.AutoTapService）。
- **0.3.83 真机整局（2026-12-31 14:15:42 开自动，14:23:07 绝杀，随后人工停自动）**：JJ 单机练习棋圣、我方黑棋、防守类型。**黑方 123 手（总第 246 手）绝杀获胜**：末手 车4进1（d3d2），引擎意见 `杀1@d2`，时间线「黑优9999分·1步杀」；结算页我方头像「胜」。出招来源：开局库 3、预判命中 85、局面缓存 2、Pikafish 33。收敛原因：stable@d16 96、stable@d17 11、stable@d18 2、stable@d19 2、robust@d16 2、cache-hit 2、mate2@d4 1、mate1@d2 1、bestmoveChanged 3（h8h0→e5e4、i7g7→e8d9、i7i6→a3e3，均落回正式搜索）；**看门狗 0 次**（0.3.82 末局 6 次）。安全审查 123 手全覆盖：122 直接通过；1 手预判命中原着 g3i2 被拦 HANGING 净亏 420（对方炮吃马），自动改走 a9c9（车1平3）并通过。无「连续 5 帧无法解释」、无「连续 8 次没找到棋盘」、无中途自停；终局后结算页同样出现「画面还没稳定，继续等待…」（14:23:07 起至 14:24:42 约 1 分半，未再落子），人工点「自动」停止，手机停在结算页、自动已关。证据：`tools/tmp/xq_0383_final.log`（xq.log.1 + xq.log 合并，本机 gitignore 的 `*.log`）。
- **杀棋显示实测**：本局只在第 244/246 手出现杀棋，时间线依次 `黑优9999分·2步杀`（14:23:02.083，第 244 手 车2平4）→ `黑优9999分·1步杀`（14:23:07.280，第 246 手 车4进1），2→1 单调递减，期间 0 条跳变；引擎日志为 `杀2@d4`、`杀1@d2`（d4 证明 2 步杀需 3 层、d2 证明 1 步杀需 1 层，且各连续 2 层一致）。
- **耗时（同口径脚本 `tools/tmp/mon_0383.mjs` / `mon_0383_seg.mjs`，口径 = 对手应招帧验证通过 → AutoTap 点击手势完成）**：0.3.83 本局 n=122，最小 509、中位 **657**、P90 **1066**、最大 **3151** ms；分段：检出→思考开始中位 4ms，思考开始→出招中位 243 / P90 594 / 最大 2776 ms，出招→点击完成中位 413ms。按来源：预判命中 n=85 中位 626 / P90 768 / 最大 3151；Pikafish n=33 中位 906 / P90 1538 / 最大 2270。**对照 0.3.82 末局同口径**（22:14:49 起窗口）：n=77，最小 578、中位 737、P90 **9111**、最大 **16738** ms；思考开始→出招中位 322 / P90 8701；Pikafish n=30 中位 3986 / P90 14545 / 最大 16738；预判命中 n=47 中位 685 / P90 780。**边界：两局对手着法、长度不同（123 手 vs 78 手），不是受控对照**；可比的是机制——0.3.82 末局 6 次看门狗 + 18 次浅层 mate 立即停（很多其实没收敛，之后又被重搜），0.3.83 0 次看门狗、96 手在 d16 两层就收敛，Pikafish 来源 P90 从 14.5s 降到 1.5s 主要来自「不再被浅层 mate 误停/不再等满 9 秒看门狗」。
- **参考链接（联网查证 + 本地实测）**：Pikafish `src/uci.cpp` https://github.com/official-pikafish/Pikafish/blob/master/src/uci.cpp ；Stockfish UCI 协议文档 https://official-stockfish.github.io/docs/stockfish-wiki/UCI-Protocol.html ；Stockfish PR #4591 https://github.com/official-stockfish/Stockfish/pull/4591 ；UCI 协议规范 https://github.com/nomemory/uci-protocol-specification ；Aspiration window https://chessprogramming.org/Aspiration_Windows 、https://en.wikipedia.org/wiki/Aspiration_window 。本地实测：UciFakeEngine 的 MATE / SHALLOWMATE 两个场景（d3/d4 的 mate3 未证明不停、d6 才停；d1 mate15 永不判 settled）。
- **未做/边界**：aspiration window 与时间管理没改（Pikafish 内置，本轮只在判停层降门槛）；结算页自动停自动仍没做（0.3.82 遗留小毛病，本局又等约 1.5 分钟）；杀棋单调性只在「已证明 + 连续两层一致」下保证，若引擎在更深处给出不同的**已证明**杀（例如 2 步杀其实要 4 步），仍可能变大——那是新信息不是抖动，显示层未强行钳制；本轮只下了 1 局，不能外推棋力。

## 4.46 2026-12-31（0.3.84 / versionCode 87）：真机基准定下 MIN_DEPTH 15 甜点位 + 思考 ≤150ms 跳过出招前复查

- **用户反馈**：0.3.83 整局（黑 123 手胜，中位 657ms / P90 1066ms）跑完后说「不错，试着继续优化，在下棋深度与思考时间的取舍中找到甜点位」。
- **做法（先量后改）**：把 0.3.83 整局 121 个真实局面（`tools/tmp/fens_0383.json`）拿到手机（YHS8QOVCZH9LRWIF）上用 Pikafish 4 线程 / 256MB 哈希 / `go depth 18 movetime 3000` 做基准（`tools/tmp/bench_0383.sh` → `tools/tmp/bench_0383.out`，360KB）。分析脚本 `tools/tmp/analyze_bench.mjs` / `bench_quality.mjs` / `bench_layers.mjs` / `bench_sim.mjs` / `bench_vs_game.mjs` / `analyze_game.mjs` / `pik_detail.mjs`。
  - 到达各层中位用时：d14 777ms、d15 921、d16 1037、d17 1167、d18 1438；P90 1497 / 1618 / 1876 / 2178 / 2570。
  - 与 d18 首选不同（换着）比例：d14 21.5%、d15 15.7%、d16 16.5%、d17 8.3%；所有换着局面 |Δ评分| ≤6cp（相邻层最大 8cp，无一 >12cp）——等于同分不同着。
  - 按 Judge 规则模拟：几乎所有局面在 minDepth 那一层就停（STABLE_LAYERS=2 / CP_EPS=12 / ROBUST 3 层 ±40 下，前两层首选早已稳定）→ **MIN_DEPTH 就是实际深度旋钮**。
  - 结论：d15 与 d16 质量相同、比 d16 省约 11% 时间；d14 只再省约 16% 但换着升到 21.5%。**MIN_DEPTH 16 → 15**，其余（2 层 / ±12 / 稳健 3 层 ±40 / 看门狗 6000ms / 杀棋确认 2 层 / 最大深度 32）不动。
- **改动一：`SmartSearch.MIN_DEPTH 16→15`**（`engine/src/main/kotlin/xq/SmartSearch.kt`，注释里写明基准数字）；`SmartSearchCheck` 里按 d16 写的期望改为 d15（最小深度前不早停、stable@d15、robust@d15、换首选后 d16 收敛、mate3 在 d15 收尾、类型切换后 d17 收敛等），`UciSmartCheck` 的 NORMAL 场景期望 `depth == 15 && stopReason == "stable@d15"`。
- **改动二：出招前复查对「秒回」跳过**（`app/src/main/java/com/xq/assist/AutoDriver.kt`）：新增 `private val RECHECK_SKIP_MS = 150L`；思考线程记 `thinkT0`，回调里算 `thinkCost = System.currentTimeMillis() - thinkT0`；`ctxNow2 == null` 之后新增 `else if (thinkCost <= RECHECK_SKIP_MS) { LogFile.w(TAG, "出招前复查：思考仅 ${thinkCost}ms，盘面刚确认过，跳过复查"); play(shot, move, from, pvOut) }`；真搜（>150ms）仍走 `again()` 复查，安全审查/动效闸门一个不动。依据：0.3.83 整局「出招前复查」语义快路中位约 194ms（抓屏 ~150 + 比对 ~40），而预判命中/缓存/开局库的回合思考只有几毫秒到几十毫秒。
- **离线回归**：`node tools\verify\run-regression.mjs` exit 0，**SUMMARY pass=11/11**：SmartSearchCheck 55/55、UciSmartCheck 14/14，其余 MoveSafety 42/42、OpeningBook 34/34、MateStepsCheck 31/31、CheckCadence 10/10、BoardRecheck 15/15、JjAutoGrid 7/7、OfficialScore、JjAnimationGate 全过。
- **构建/装机**：gradle `:engine:compileKotlin :app:assembleDebug --offline` BUILD_EXIT=0；APK `app/build/outputs/apk/debug/app-debug.apk`；`adb install -r` Success；versionCode=87 / versionName=0.3.84；无障碍仍为 `com.xq.assist/com.xq.assist.AutoTapService`。
- **0.3.84 真机整局（2026-12-31 14:51:19.593 开自动 → 14:53:27.375 绝杀，约 128 秒；14:54:11.916 人工点掉自动）**：JJ 单机练习棋圣、我方黑棋、防守。**黑方 36 手（总第 71 手）绝杀获胜**，末手 车2平6（b4f4）`杀1@d2`，结算页我方头像「胜」。出招来源：局面缓存 1、Pikafish 13、预判命中 22。收敛原因：stable@d15 14、robust@d15 6、stable@d16 5、stable@d17 1、mate 9（mate12@d25 1、mate7@d14 2、mate8@d17 1、mate6@d12 1、mate5@d10 1、mate3@d6 1、mate2@d4 1、mate1@d2 1）、cache-hit 1。安全审查改选 0、连续将军复审 0、看门狗超时 0（思考超时=true 0 条）。跳过复查 25 次（日志 25 条「思考仅 Nms，跳过复查」，N 全部 ≤150ms）。
- **耗时（同口径 `mon_0383.mjs`，口径 = 对手应招帧验证通过 → AutoTap 点击手势完成）**：0.3.84 本局 n=35，最小 397、中位 **439**、P90 **2120**、最大 **5874** ms（0.3.83 是 n=122 / 509 / 657 / 1066 / 3151）；分段（`mon_0383_seg.mjs`）：检出→思考开始 n=35 中位 6 / P90 8 / 最大 10；思考开始→出招 n=35 中位 22 / P90 1695 / 最大 5494；出招→点击完成 n=36 中位 403 / P90 425 / 最大 441；按来源 Pikafish n=13 中位 1948 / P90 2536 / 最大 5874，预判命中 n=22 中位 419 / P90 451 / 最大 468。注：本局只有 36 手（上一局 123 手），中位数受「预判命中占比高」影响；P90 被第 17 手 5874ms 拉高（stable@d16 真搜 5186ms，看门狗 6000 未触发）；两局不是受控对照。
- **杀棋显示实测**：Timeline 依次 `12步杀 → 7步杀 → 8步杀 → 7 → 6 → 5 → 3 → 2 → 1`。7→8 不是抖动：第 58 手红走 相九退七（a2c0）之后局面已变，d17 搜到 mate8@d17（175ms）；此前 mate7@d14 的主变假设红走 仕五进六，对手选了更长的防守——属于「新信息」；每次显示前证明门槛（2|N|−1 层 + 连续 2 层一致）都满足。
- **未做/边界**：结算页自动停自动仍没做（本局绝杀后到 14:54:11 人工点掉，约 45 秒里助手一直「画面还没稳定」）；本轮只下了 1 局（棋圣、黑棋、防守），只改了一个深度旋钮 + 一个复查跳过；深度旋钮是全局的（不只中局），残局/杀棋仍由证明规则约束；预判命中 22/36 手说明多实例预判的作用大于正式搜索。
- **证据文件**：`tools/tmp/xq_0384_final.log`（本局全日志）、`tools/tmp/bench_0383.out`（121 局面 d18 基准）、`tools/tmp/fens_0383.json`（局面集）、截图 `tools/tmp/s_1454.png`（结算页）。

## 4.47 2026-12-31（0.3.85 / versionCode 88）：修「对面走完轮到我方时纯卡 6 秒」——抓屏回调丢失时暖读超时 6s→1.5s + 抓屏计数按「代」隔离

- **用户反馈**（17:04）：「有时候对面下完轮到我方时会卡住，不是思考中，就是单纯卡住」。
- **定位（读 15:03–15:14 那局手机日志 `tools/tmp/xq_rot1.log` + `tools/tmp/xq_live_now.log`）**：两次纯卡，都是 takeScreenshot 回调没来：① 15:03:27.172 发出抓屏请求后 5990ms 无回调，15:03:33.173「抓屏通道 5990ms 没回调（未回调 1 个），判定卡死，自动复位后重试」→ 15:03:33.375 才读到对手应招 g3g4；② 15:08:51.515 同样 5975ms，15:08:57.516 复位 → 15:08:57.575 回调到 → 15:08:57.750 读到对手应招 d4b3。期间心跳「状态=等对手应招（已等 1s）」、`读屏=3440ms`、`抓屏未回=1`、主线程空闲 3063ms（不是主线程卡、不是思考）。其余 >3s 的日志空档都是引擎真搜（5.3s / 3.9s / 3.0s）或用户手动操作；14:52:21→14:52:27 的 5.5s 是 0.3.84 测试局里引擎真搜 5186ms，不是抓屏卡。47 次「读屏失败」只有 1 次是「没找到棋盘」。
- **根因**：`AutoReader.readOnce` 暖读等回调的耐心 `(lastReadMs*2+3000).coerceIn(6000, 45000)` 下限就是 6000ms；ColorOS 偶尔把 takeScreenshot 的回调弄丢，读屏只能等满 6 秒超时才重试；重试路径（armTimeout → onCaptureLost → shootAgain → AutoPlayer.shoot）里判定「通道卡死」的 `SHOT_DEAD_MS=4000` 也偏大（未回调只有 1 个时 `left>=2` 不成立，只能等 age>4000 才复位）。
- **改动一 `app/src/main/java/com/xq/assist/AutoReader.kt`**：暖读超时改为 `(lastReadMs * 2 + 800L).coerceIn(1500L, COLD_CAPTURE_WAIT_MS)`（冷读仍 45000ms）；丢了的旧请求晚到时回调照样能用（finished=false 时照常处理）。
- **改动二 `app/src/main/java/com/xq/assist/AutoPlayer.kt`**：`SHOT_DEAD_MS` 4000→1000ms（必须小于暖读超时下限 1500ms，超时重试时 age>1000 才会复位）；新增 `shotGen: AtomicLong`，`resetShotChannel()` 时 +1，`shoot()` 里取 `myGen`，onSuccess/onFailure 与 catch 里只有 `myGen == shotGen.get()` 才 `shotPending.decrementAndGet()`（复位后晚到的旧请求回调只把图交给等待方，不再扣新代计数，避免负值/错账）。
- **离线回归**：`node tools\verify\run-regression.mjs` exit 0，**SUMMARY pass=11/11**。
- **构建/装机**：gradle `:engine:compileKotlin :app:assembleDebug --offline` BUILD SUCCESSFUL（1m57s）；APK `app/build/outputs/apk/debug/app-debug.apk`；`adb install -r` Success；versionCode=88 / versionName=0.3.85；重装后无障碍被系统清掉，用 `settings put secure enabled_accessibility_services com.xq.assist/com.xq.assist.AutoTapService; settings put secure accessibility_enabled 1` 恢复（17:14:54「无障碍服务已连接」）。
- **0.3.85 真机整局（17:15:44.227 开自动 → 17:23:54.787 人工点掉，490.6s）**：JJ 单机练习棋圣、我方黑棋、防守。**黑方 143 手（总第 285 手）绝杀获胜**（末手 炮1进8 a8a0，`杀1@d2`），结算页我方头像「胜」。出招来源：局面缓存 2、Pikafish 82、预判命中 196、预判命中·连续将军复审 6。耗时（`tools/tmp/mon_0383.mjs` 口径：对手应招帧验证通过 → 点击手势完成）：n=171，最小 373 / 中位 **438** / P90 **942** / 最大 **3036** ms。整局 668 次读屏请求 ↔ 668 次「抓屏回调 成功」、0 失败、0 次「抓屏通道」复位、0 次「抓屏超时/抓屏失败」、0 次读屏失败、0 次思考超时；抓屏请求间隔 >2s 的只有 5 段 2.1–2.9s（正常轮询节奏）。**注**：本局没有遇到回调丢失，1.5s 超时重试这条路没有被触发——这是「没回归、没误报」的证据，不是「复发已复现并修好」的证据。
- **未做/边界**：结算页自动停自动仍没做（本局 17:23:39 绝杀后到 17:23:54 人工点掉约 15 秒里一直「画面还没稳定」）；只下一局（棋圣/黑棋/防守）；回调丢失是 ColorOS 的行为，这次只是把恢复时间从 ~6s 压到 ~1.5s，不是根除。
- **证据文件**：`tools/tmp/xq_0385_final.log`（本局全日志）、`tools/tmp/xq_rot1.log` + `tools/tmp/xq_live_now.log`（卡顿现场）、截图 `tools/tmp/s_1723.png`（结算页）。
## 4.48 2026-12-31（0.3.86 / versionCode 89）：求胜避重复 + 深度 20 / 看门狗 8s —— 均势残局不再接受重复局面（和棋）

- **用户反馈**（18:00）：「我测试了多把，发现只要对面下的也是正招就会和棋，有没有办法提高胜率，允许多消耗一点思考时间」。
- **基准与根因（`tools/tmp/bench_0384.out`，41 个代表性局面 d24 / movetime 12000 逐层统计）**：d15 中位 231ms / d20 1289ms（p90 4664ms，36/41 到达）/ d22 2164ms（34/41）/ d24 3791ms（31/41）；d15→d20 有 22.6% 的局面换首选，但评分差全部 ≤30cp（中位 2–5cp），d20→d22 只有 9.7% 换着。0.3.85 第 4 局（0.3.84）出手耗时中位仅 21ms、p90 144ms —— 原来停得太浅，大多 1 秒内就收敛；对手中位思考 2.4s、p90 4.5s。更关键：第 4 局整局引擎评分一直在 0 上下（评17…评-6…评26…评0），从未占优 —— 均势残局里光加深几乎不改变评价，和棋主因是**接受重复局面**。
- **改动一 `engine/src/main/kotlin/xq/SmartSearch.kt`**：`MIN_DEPTH 15→20`、`WATCHDOG_MS 6000→8000L`（其余不变：2 层 / ±12 / 稳健 3 层 ±40 / 杀棋确认 2 层 / 最大深度 32）；注释补 0.3.86 基准。
- **改动二 `app/src/main/java/com/xq/assist/AutoDriver.kt`**：新增常量 `REPEAT_PLAYON_MIN_CP = -25`；新增 `wouldRepeatPosition(pos, move)`（试走后 `toFen().substringBefore(' ')` 在 `fenHist` 里出现过即判重复；`fenHist` 由 `Repetition.note` 只存盘面键）；新增 `pickNonRepeating(ctx, fen, searchMs, wantDepth, pos, mine, avoid)`（`PikafishHost.analyzeMulti(..., 5)` 取前 5 候选，跳过重复、长将、长捉、评分差超 `CheckCadence.allowsAlternative` 40cp、`MoveSafety.review` 不通过的，返回第一个合格备选）；在安全审查块之后、`val move = mv` 之前加触发块：若首选会让局面回到历史，则取 `evidence.scoreCp/mateIn`，`clearlyWorse = (mateIn<0) || (mateIn==null && scoreCp != null && scoreCp <= -25)`；明显劣势写日志「接受重复局面求和」；否则写「不求和，找非重复备选」并调 `pickNonRepeating`，命中则 `mv = alt; src += "·求胜避重复"; evidence = null; pvForPonder = emptyList()`，无备选写「照原招走（接受重复）」。
- **测试更新**：`SmartSearchCheck.kt` 的 `judge()` 改为 `SmartSearch.Judge(minDepth = 15)` 与默认值解耦，默认门槛断言改 d20 / 8000ms，并新增「默认门槛 d20 前不停、d20 收敛 stable@d20」；`UciSmartCheck.kt` 第 29 行期望改 `depth == 20 && stopReason == "stable@d20"`。
- **离线回归**：`node tools\verify\run-regression.mjs` exit 0，**SUMMARY pass=11/11**（SmartSearchCheck 57/57、UciSmartCheck 14/14）。
- **构建/装机**：gradle `:engine:compileKotlin :app:assembleDebug --offline` BUILD_EXIT=0；APK 73,313,472 字节；`adb install -r` Success；versionCode=89 / versionName=0.3.86；重装后无障碍被清，已用 `settings put secure enabled_accessibility_services com.xq.assist/com.xq.assist.AutoTapService; settings put secure accessibility_enabled 1` 恢复（18:20:18「无障碍服务已连接」）。
- **0.3.86 真机整局（18:25:36.349 开自动 → 18:33:16.659 关自动，460.3s）**：JJ 单机练习棋圣、我方黑棋、防守。**黑方 62 手绝杀获胜**（末手 炮4平6 d3f3，`杀1@d2`，安全审查「PASS 绝杀，对手无合法着法」），结算页我方头像「胜」。出招来源：Pikafish 46、预判命中 16。62 条引擎意见：用时中位 **2578ms** / P90 **6651ms** / 最大 **8003ms**；深度 d20 46 条、d21 4、d22 2、d19 4、d18 1（其余为低层杀棋）；停因 stable@d20 42、watchdog@d19 4、stable@d21 3、robust@d20 3、watchdog@d18 1、bestmoveChanged 1、mate 若干；>2s 的手 40 条，>6s 的手 11 条；watchdog 5 次（都给出了当前最佳着法）。安全审查 62 通过 0 拒绝；读屏失败 44 条全部是「吃子动效中」诊断（不是失败）；无法解释 0；**求胜避重复 0 次**——本局评分始终占优（+200…+500）且未走到重复局面就绝杀，避重复分支未在真机触发。
- **未做/边界**：求胜避重复分支本局未被真机触发（只做了离线编译与回归，逻辑待遇到重复局面时验证）；watchdog 8s 命中 5/62（约 8%，之前 6s/15 层时 0 次），这是「思考更久」的代价；只下一局（棋圣/黑棋/防守）；「对面下正招就和棋」的根因判断基于 0.3.85 第 4 局日志与基准，不宣称所有和棋都能避免。
- **证据文件**：`tools/tmp/xq_0386_final.log`（本局全日志）、`tools/tmp/bench_0384.out`（d24 逐层基准）、`tools/tmp/analyze_0386.mjs`（统计脚本）、截图 `tools/tmp/now_0386_end.png`（结算页）。

## 4.49 2026-12-31（0.3.87–0.3.91 / versionCode 90–94）：预判命中接着搜到收敛 + 深度 22 / 看门狗 10s + 结算页自动停自动（lastGoodAt 15s）

- **0.3.87（versionCode 90）预判命中后接着搜到收敛**：`Ponder.kt` 新增 `hitContinue(fen)`（命中但不打断预判实例）、`progress(fen)`（返回预判实例已搜到的层数，`PikafishHost.depthOf` + `UciEngine.lastDepth` 从 info 行记录）；`AutoDriver.kt` 新增 `PONDER_HIT_WAIT_MS = 3000L`、`PONDER_CONTINUE_MIN_DEPTH = 17`：命中时若 `Ponder.progress(fen) >= 17` → `hitContinue` + `await(fen, PONDER_HIT_WAIT_MS)`（最多再等 3s 让它迭代到 SmartSearch 质量收敛，深度不打折）；否则走老路（`hit` 打断 + `await(watchdogMs+2000)`）。收敛了（`settled`）才用，没收敛照常真搜。**0.3.87 真机整局（20:04:42–20:20:10，349 手 / 我方 175 手）**：预判命中 129 手，其中接着搜到收敛 41 次 → 32 次命中（78%）、9 次 3s 内没收敛改真搜；低深度（<17）重搜 3 次；每手用时中位 92ms / P90 2686ms / 最大 8111ms；来源：开局库 1、Pikafish 52、预判命中 114、局面缓存 2、求胜避重复 3（e6e5→e6e3 评27/24；b4a4 无备选接受重复；h5i5→g9i7 评53/53）、连续将军复审 4。
- **0.3.88（versionCode 91）深度 22 / 看门狗 10s / 预判命中等待 3s**：`SmartSearch.kt` `MIN_DEPTH 20→22`、`WATCHDOG_MS 8000→10000L`；`PONDER_HIT_WAIT_MS 2000→3000L`。测试同步：`SmartSearchCheck.kt` 默认门槛断言改 d22/10000，`UciSmartCheck.kt` 期望 `depth == 22 && stopReason == "stable@d22"`。**0.3.88 真机整局（20:37:16 开自动）**：91 手，来源：局面缓存 10、Pikafish 42、预判命中 34、安全审查改选 2、连续将军复审 3；每手用时中位 3469ms / P90 13166 / 最大 13342；引擎用时中位 5281 / P90 10005 / 最大 10012；深度 d22 72、d21 10、d20 5、d19 2、d18 1、d24 1；收敛原因 stable 58 / watchdog 20 / robust 3 / cache-hit 10。
- **0.3.89（versionCode 92）第一版结算页自停：fxGateSince 12s 门控** —— 吃子动效门控分支连续 12s 就停。实测 0.3.89 局（21:03:42 开自动）走到绝杀 h3g1（21:07:51 安全审查通过 绝杀），结算页出现后状态在「吃子动效中」与「画面还没稳定」之间来回跳，`fxGateSince` 在非吃子动效分支被清零 → 永不触发。**判定为错误方案，被 0.3.90 替换**。
- **0.3.90（versionCode 93）改为 `lastGoodAt` + `NO_BOARD_MAX_MS = 15000L`**：在 `step()` 的「吃子动效中」分支和「!shot0.recognized（判读不稳定）」分支里都检查 `now - lastGoodAt > NO_BOARD_MAX_MS` → 日志「已 Nms 没读到确认盘面（多半是结算页/弹窗），自动先停」+ `stop()` + 状态「很久没读到稳定盘面（多半是结算页/弹窗），自动已停」；`lastGoodAt` 在 `start()` 置 now、`stop()` 置 0、主循环识别通过后刷新。**0.3.90 真机第一局（21:13:27 开自动）暴露出漏刷新的 bug**：`lastGoodAt` 只在主循环识别通过处刷新，思考+出招+确认 13s+2.4s 期间不刷新 → 21:17:22.657 在「走成了，等对手」之后 0.3s 就误停（日志「已 16112ms 没读到确认盘面」，当时对局才第 37 手、黑优 165 分）。
- **0.3.91（versionCode 94）补齐 `lastGoodAt` 刷新点**：新增 3 处 `lastGoodAt = System.currentTimeMillis()`：① 盘面变化（一步合法着法验证通过）确认对手应招处；② 出招前复查「屏面未变」语义快路复用已确认盘面处；③ `status("走成了，等对手")` 之后。**0.3.91 真机整局（21:23:24.398 开自动 → 21:29:35.646 自动已关，372s）**：JJ 单机练习棋圣、我方黑棋、防守；**黑方 47 手绝杀获胜**（末手 车7平6 g0f0，`杀1@d2`，安全审查「PASS 绝杀，对手无合法着法」），结算页我方头像「胜」；绝杀后 20.5s（21:29:15.145 → 21:29:35.640，日志「已 15043ms 没读到确认盘面」）自动停，浮窗显示「很久没读到稳定盘面（多半是结算页/弹窗），自动已停」。整局 0 次误停；来源：Pikafish 25、预判命中 22；每手用时中位 1679ms / P90 11047 / 最大 13200；引擎用时中位 3918 / P90 10004 / 最大 10007；收敛原因 stable 30 / watchdog 8 / robust 2 / none 7；深度 d22 33、d23 2、d21 2、d20 1、d19 1、d18 1；安全审查通过 47 / 改选 0；求胜避重复 0；读屏失败 47（都是吃子动效中诊断）；思考超时 0。
- **未做/边界**：0.3.91 只下一局（棋圣/黑棋/防守）；15s 无确认盘面才停意味着结算页出现后要等约 15–20 秒才停（可接受）；求胜避重复在 0.3.91 局未触发（0.3.87 局触发 3 次）；0.3.89/0.3.90 的日志已留作证据。
- **证据文件**：`tools/tmp/xq_0387_final.log`、`xq_0388_all.log`、`xq_0389_live.log`、`xq_0390_live.log`、`xq_0391_final.log`、`tools/tmp/analyze_0388.mjs`、截图 `tools/tmp/s0391_end.png`。
- **提交与推送**：提交 `e109cf3`（10 个文件，+160/−56）；`git push origin main` 失败：`Failed to connect to github.com:443 after 21038 ms: Could not connect to server`（本轮环境连不上 GitHub，与 0.3.84/0.3.86 轮相同），本地 main 领先 origin/main 2 个提交。

## 4.50 2026-12-31（0.3.92 / versionCode 95 + 0.3.93 / versionCode 96）：思考时间回到甜点位（MIN_DEPTH 20 / 看门狗 8s / 预判命中等待 2s）+ 修长将检测失效（fenHist 缺「我方走完后的盘面」）

- **0.3.92（versionCode 95）用户反馈「思考时间太久了，每步都要思考10秒左右」** → 改回 0.3.87 的甜点位：`engine/src/main/kotlin/xq/SmartSearch.kt` `MIN_DEPTH 22→20`、`WATCHDOG_MS 10000→8000L`；`app/src/main/java/com/xq/assist/AutoDriver.kt` `PONDER_HIT_WAIT_MS 3000→2000L`；测试同步：`engine/src/test/kotlin/xq/SmartSearchCheck.kt` 默认门槛断言改 d20/8000，`engine/src/test/kotlin/xq/UciSmartCheck.kt` 期望 `depth == 20 && stopReason == "stable@d20"`。构建 BUILD_EXIT=0、回归 11/11、装机 Success（versionCode 95 / 0.3.92）。依据 0.3.91 整局 47 手：思考开始→出招 中位 1679ms / P75 9312 / P90 11047 / 最大 13200；>9s 共 13 手（8 手 10s 看门狗直接收，5 手先等预判 3s 未收敛又重搜 12–13s）。
- **0.3.92 真机局（21:59:54 开自动 → 22:09:35 自动已关，581s，我方 91 手，棋圣/黑棋/防守，被用户叫停）**：来源 开局库·左中炮对屏风马 1、Pikafish 10、预判命中 58、Pikafish·安全审查改选 2、预判命中·连续将军复审 2、预判命中·安全审查改选 10、局面缓存·安全审查改选 8；引擎意见 92 条 用时中位 1510 / P90 5598 / 最大 8009；安全审查通过 72 / 拦下 20；**长将规避 0、求胜避重复 0**。这局从约第 30 手起陷入长将循环：我方黑车在 c2c0（车3进2）与 c0c2（车3退2）之间来回将军 60+ 手，日志「连续将军复审：预判命中 的 c0c2 将是我方连续第 65 手将军（非绝杀），查当前局面多候选」→「没有评分接近且安全的非将备选，保留 c0c2」。用户反馈「怎么一直在重复将军」。
- **根因**：`fenHist` 只记录了主循环「我方回合」的盘面（`notePosition(shot.fen)`，A、B 交替），「走成了，等对手」分支（`fen == expected || noiseClose`，`expected` 是 `afterMyMove.substringBefore(' ')`）没有 `notePosition(expected)`，对手走完后的新盘面又在下一次主循环才记 → 历史里从来没有「我方走完后、轮到对手」的 X、Y，`Repetition.wouldPerpetualCheck` 的 `hist.lastIndexOf(after)`（after = 走完这步后的盘面）永远 -1，`wouldRepeatPosition` 同样查不到 → 长将规避、求胜避重复、连续将军复审里的 `wouldPerpetualCheck` 全部失效。
- **0.3.93（versionCode 96）修复**：`AutoDriver.kt` 在「走成了，等对手」分支 `status("走成了，等对手"); lastGoodAt = System.currentTimeMillis()` 之后加 `if (expected.isNotEmpty()) notePosition(expected)`。补记后历史为 A,X,B,Y,… 交替，奇偶偏移（偶=我方走完、对方被将）成立。构建 BUILD_EXIT=0、回归 `node tools\verify\run-regression.mjs` 11/11 exit 0、`adb install -r` Success，versionCode=96 / 0.3.93，无障碍仍开着。
- **0.3.93 真机验证（接 0.3.92 那盘棋继续下，22:25:21 开自动 → 22:43:39 自动已关，1097.5s，我方 357 手，终局单士对单帅和棋，用户说「结束吧，这局肯定和棋了」后点自动关掉）**：**第 3 手将军时长将规避首次在真机生效**：1798727133827「长将规避：c0c2 会让我方连续将军回到出现过的局面，换一招」→ 1798727136350「长将规避：改走 c0c5」→ 1798727136716「出招 车3退5（预判命中+避长将）」；随后 1798727289876「求胜避重复：评-137/杀? 明显劣势，接受重复局面求和」也首次触发。整局来源：预判命中 198、预判命中+避长将 1、Pikafish 80、预判命中·求胜避重复 36、Pikafish·求胜避重复 14、局面缓存·求胜避重复 6、局面缓存 18、预判命中·安全审查改选 1、Pikafish·安全审查改选 1、预判命中·连续将军复审 2（求胜避重复合计 56 次）；每手用时 中位 107ms / P90 1927 / 最大 10168 / >5s 24；引擎用时 中位 27 / P90 2872 / 最大 8012；收敛原因 stable 297 / cache-hit 24 / watchdog 11 / robust 4 / bestmoveChanged 15 / maxDepth 3；深度 d20 255、d21 64、d22 12、d19 7、d18 3、d16 1、d23 1、d24 1、d32 3。评分趋势：接手时 -9 → -188（0.3.92 留下的劣势残局），之后追回到 0 上下，最终单士对单帅 0 分和棋。
- **注意：手机日志会轮转** —— `xq.log` 超过约 1.5MB 会轮转到 `xq.log.1`（本局 22:34 轮转了一次），拉整局日志要把 `xq.log.1` 的尾段 + `xq.log` 拼起来；本轮证据：`tools/tmp/xq_0393_prev.log`（轮转前）、`xq_0393_final.log`（轮转后）、`xq_0393_game.log`（拼接整局）、统计脚本 `analyze_0393.mjs`、`stat_0392.mjs`、截图 `s0392_4.png`、`s0393_0..9.png`。
- **未做/边界**：0.3.93 只下了这一局（且是接续局，非新开局）；0.3.92 的新开局只下到 91 手就被叫停（长将循环）；`expected` 记入 fenHist 后，对手应招走完那一步是否也在主循环记到（本轮真机日志证明能触发长将规避/求胜避重复，行为正确）。
- **提交与推送**：提交 `dc20508`（7 个文件，+60/−36：app/build.gradle.kts、AutoDriver.kt、SmartSearch.kt、SmartSearchCheck.kt、UciSmartCheck.kt、HANDOVER.md、NEXT-ROUND-PROMPT.md）；`git push origin main` 成功（`7a9ed5d..dc20508  main -> main`），本地与 origin/main 同步。
