# 新对话交接提示词：xq2 象棋助手下一轮优化（建议版本 0.3.84 / versionCode 87）

你要接手 Android 象棋助手项目 `E:\system\Desktop\xq2`（包名 `com.xq.assist`，应用名「象棋助手」）。直接开工，中文白话汇报，先做后说，结论要有实测证据。当前对话太长，以下背景自包含，不需要回看旧对话。

## 上一轮（0.3.83，已完成并提交）做了什么

- **杀棋步数跳变根因已查明**：UCI `score mate N` = 走子方 N 步杀 = 2N−1 ply。旧 `SmartSearch.Judge` 对任何 `mate > 0` 立刻判停，`d1 / 8ms` 的 `mate15`（置换表取回的浅层估计）也被当成已证明，显示层照抄成「15 步杀」，于是出现 `杀15 → 杀16 → 杀9 → 杀8 → 杀1`。
- **修复**：新增 `engine/src/main/kotlin/xq/MateSteps.kt`（`proofDepth(N)=2|N|−1`、`proven`、`provenMate`、`plies`、`afterFullMove`），判停/显示/缓存/安全审查统一调它。`SmartSearch.Judge` 正杀必须 `depth ≥ 2|N|−1` 且连续 `MATE_CONFIRM_LAYERS=2` 层一致才停（`mateN@dD`）；负杀同门槛；未证明清空稳定计数；新增 `maxDepth` 保险丝。显示唯一入口 `EvalText.enginePanelLine(scoreCp, mateIn, depth, sgn, tag)`：未证明的 mate 不报步数，只按胜势分显示。`EvalBus.putEngine` 走同一判据。`Ponder` 新增 `done` 集合：候选被打断/未收敛时 `await` 立即返回，不再白等到 `thinkMs+1200`。`PosCache` 丢弃未证明 mate 的旧条目。`MoveSafety.trustsEngineSacrifice` 只在 mate 被证明时给弃子背书（未证明正杀按 cp≥400 且 depth≥20 的评分判据，负杀不背书）。
- **降时参数（用户明确允许「牺牲一点着手质量」）**：`SmartSearch` 里 `MIN_DEPTH 18→16`、`STABLE_LAYERS 3→2`、`CP_EPS 10→12`、`ROBUST_LAYERS 4→3`、`ROBUST_CP 30→40`、`WATCHDOG_MS 9000→6000`；`MAX_DEPTH=32`、`MATE_CONFIRM_LAYERS=2`。
- **0.3.83 真机整局**：JJ 单机练习棋圣、我方黑、防守；2026-12-31 14:15:42 开自动，14:23:07 绝杀，黑方 123 手（总第 246 手）胜，末手 车4进1（d3d2）`杀1@d2`。来源：开局库 3、预判命中 85、局面缓存 2、Pikafish 33。收敛：stable@d16 96、stable@d17 11、stable@d18 2、stable@d19 2、robust@d16 2、cache-hit 2、mate2@d4 1、mate1@d2 1、bestmoveChanged 3（落回正式搜索）；看门狗 0 次。安全审查 123 手全覆盖：122 通过，1 手预判原着 g3i2 被拦 HANGING 净亏 420，改走 a9c9 通过。无「连续 5 帧无法解释」、无「连续 8 次没找到棋盘」、无中途自停。
- **耗时（口径：对手应招帧验证通过 → AutoTap 点击手势完成）**：0.3.83 n=122，最小 509 / 中位 657 / P90 1066 / 最大 3151 ms；思考开始→出招中位 243 / P90 594 / 最大 2776；预判命中 n=85 中位 626 / P90 768 / 最大 3151；Pikafish n=33 中位 906 / P90 1538 / 最大 2270。对照 0.3.82 末局同口径 n=77：中位 737 / P90 9111 / 最大 16738，Pikafish n=30 中位 3986 / P90 14545。**两局不是受控对照**，只能说机制上不再被浅层 mate 误停、不再等满 9 秒看门狗。
- **杀棋显示实测**：第 244 手 `黑优9999分·2步杀` → 第 246 手 `黑优9999分·1步杀`，单调 2→1，0 次跳变。
- **离线回归**：`node tools\verify\run-regression.mjs` exit 0，**pass=11/11**：MateStepsCheck 31/31、MoveSafety 42/42、OpeningBook 34/34、CheckCadence 10/10、SmartSearchCheck 55/55、UciSmartCheck 14/14、BoardRecheckCheck 15/15、JjAutoGrid 7/7 等。`tools/checks/UciFakeEngine.cs` 新增 SHALLOWMATE 场景并重编 exe。
- **证据与文档**：`docs/HANDOVER.md` §4.45（0.3.83 全记录）；真机日志 `tools/tmp/xq_0383_final.log`（xq.log.1 + xq.log 合并，*.log 被 gitignore）。

## 当前项目状态

- git 最新提交：`b33b60c`（0.3.83 代码 + 文档）。远端 https://github.com/YuanFen666/xiangqi-assist.git 的 `main` 本地领先 3 个提交（b33b60c、0bccc7e、d8d594b），2026-12-31 推送两次均因网络失败（超时 / 连不上 github.com:443），联网后先 `git push origin main`。
- 已装版本：0.3.83 / versionCode 86。APK：`app/build/outputs/apk/debug/app-debug.apk`，73,207,250 字节。
- 手机：OPPO PHP110，序列号 `YHS8QOVCZH9LRWIF`，1240×2772，density 3.5；JJ 象棋包名 `cn.jj.chess.nearme.gamecenter`。**测试结束时手机停在 JJ 结算页、浮窗显示「自动已关」**；用户随时可能拿手机，操作前先截图看前台，别在微信等用户界面乱点。
- adb：`E:\system\Desktop\xq-tools\sdk\platform-tools\adb.exe`。

## 关键代码地图

- `engine/src/main/kotlin/xq/SmartSearch.kt`：判停常量与 `Judge.onDepth`（0.3.83 新逻辑：正杀证明+2 层确认、负杀同门槛、`fuse` 保险丝、`stopReason` 形如 `stable@d16` / `robust@d16` / `mate2@d4` / `maxDepth`）。
- `engine/src/main/kotlin/xq/MateSteps.kt`：杀棋语义唯一判据。`EvalText.kt`：`enginePanelLine` 显示唯一入口。
- `engine/src/main/kotlin/xq/UciEngine.kt`：UCI 解析、`searchSmart`（bestmove 与 judge 不一致时 `settled=false`，`bestmoveChanged`）。
- `app/src/main/java/com/xq/assist/PikafishHost.kt`：3 实例（正式 4 线程/256MB，两个预判各 2 线程/32MB）、`analyzeSmartOn`、abort、看门狗。
- `app/src/main/java/com/xq/assist/Ponder.kt`：落子后预判对手两个候选，`hit(fen)` 打断、`await(fen, ms)` 等结果，`done` 集合防白等；结果必须 `settled` 才发布。
- `app/src/main/java/com/xq/assist/AutoDriver.kt`（约 186KB，用 grep 定位）：读屏/稳定帧/思考线程/出招/落子确认/安全审查/Timeline；日志「引擎意见 杀N@dD」「出招 xxxx = …（来源）」「安全审查通过/拦下/改走」。
- `app/src/main/java/com/xq/assist/EvalBus.kt`（`putEngine`）、`Timeline.kt`、`PosCache.kt`、`Scorer.kt`、`MainActivity.kt`。
- `engine/src/main/kotlin/xq/MoveSafety.kt`（HANGING 阈值 300，`trustsEngineSacrifice`）、`OpeningBook.kt`（只保留审计过的前缀）、`JjAnimationGate.kt`、`OpeningBookCheck.kt`。
- `docs/WAIT-OPTIMIZATION.md`：历轮耗时基准与失败实验（0.3.79 多实例共识已否决，别再引入）。
- `app/build.gradle.kts`：当前 86 / 0.3.83，下一版建议 87 / 0.3.84。

## 下一轮可做的事（按优先级，自行判断）

1. **结算页/胜利动画自动停自动**（0.3.82 和 0.3.83 都遗留）：绝杀后识别持续判不稳定，助手一直「画面还没稳定，继续等待…」约 1.5–2.5 分钟不自己关自动。可做「终局/结算页识别 → 日志记录 → 停自动（不落子）」，注意不要误判正常走棋中的不稳定帧。先看 `tools/tmp/xq_0383_final.log` 14:23:07 之后的识别输出与截图。
2. **杀棋单调性的更强保证**：目前只保证「已证明 + 连续两层一致」才显示；若引擎在更深层给出不同的**已证明**杀（2 步杀其实要 4 步），仍可能变大。可评估显示层是否对同一局面链做钳制（新信息 vs 抖动），但别把真实的杀棋变远藏起来，要有日志区分。
3. **耗时继续优化（可选，需可回滚开关 + 真机证据）**：本轮只降了判停门槛。可研究预判命中后正式搜索直接采用预判结果的条件（当前已命中即用）、aspiration window、时间管理等；参考 Pikafish / Stockfish 文档（见 §4.45 参考链接）。**不要**未经验证重引 0.3.79 多实例共识，不要降低安全审查/动效闸门/暂定盘面拒收/开局库审计。
4. 若改动搜索/安全/开局库：补 `*Check.kt` 并接进 `tools/verify/run-regression.mjs`；跑全量回归、装机、至少一局真机整局，统计延迟（中位/P90/最大）、来源、安全审查、自停/异常、杀棋显示序列是否单调；更新 `docs/HANDOVER.md` 新节（§4.46）和本提示词，提交并推送。

## 构建、离线回归与装机（在 E:\system\Desktop\xq2 下）

```powershell
$env:GRADLE_USER_HOME='E:\system\Desktop\xq-tools\gradle-home'
$env:ANDROID_HOME='E:\system\Desktop\xq-tools\sdk'
$env:JAVA_HOME='C:\Program Files\Microsoft\jdk-21.0.13.21-hotspot'
& 'E:\system\Desktop\xq-tools\gradle-8.9\bin\gradle.bat' :app:assembleDebug --offline --console=plain
node tools\verify\run-regression.mjs
```

装机并恢复无障碍（重装后系统会清掉无障碍）：

```powershell
$adb='E:\system\Desktop\xq-tools\sdk\platform-tools\adb.exe'
& $adb -s YHS8QOVCZH9LRWIF install -r app\build\outputs\apk\debug\app-debug.apk
& $adb -s YHS8QOVCZH9LRWIF shell "settings put secure enabled_accessibility_services com.xq.assist/com.xq.assist.AutoTapService; settings put secure accessibility_enabled 1"
& $adb -s YHS8QOVCZH9LRWIF shell "dumpsys package com.xq.assist | grep -E 'versionCode=|versionName=' | head -2"
```

## 真机取证要点

- **日志会轮转**：`/sdcard/Android/data/com.xq.assist/files/xq.log` 超过约 1.5MB 会变成 `xq.log.1`。整局取证必须两段都拉再合并：`exec-out cat xq.log.1 > _p1.log; exec-out cat xq.log > _p2.log`，本地 `Get-Content _p1.log,_p2.log -Encoding UTF8 | Set-Content -Encoding UTF8 tools\tmp\xq_0384_final.log`。只拉 xq.log 会丢前半局。
- 现成统计脚本（本轮新写，可复用/改窗口）：`node tools\tmp\mon_0383.mjs tools\tmp\xq_0384_final.log <起始毫秒时间戳>` 出整局摘要；`node tools\tmp\mon_0383_seg.mjs <日志> <起始时间戳>` 出分段耗时与按来源分组。口径 = 对手应招帧验证通过 → AutoTap 点击手势完成。日志新格式：`AutoDriver 引擎意见 评-20 d16 用时1417ms 收敛=true stable@d16 主变黑 …`、`Pikafish smart 收敛 stable@d16 d=16 cp=-21 mate=null mv=h9g7`、`AutoDriver 出招 i9h9 = 车9平8（预判命中）`、`Timeline 第N手 黑 … 红优10分 [自动]`。
- 截图：`exec-out screencap -p > tools\tmp\t_HHMM.png`；PowerShell 用 System.Drawing 缩成 430×961 的 jpg 再看（路径要绝对）。uiautomator 对 JJ 自绘界面不可靠。
- 浮窗收起态约 `[280,2473][1240,2769]`，按钮行 y≈2700：读屏 x≈370、帮我下 x≈520、自动 x≈675、算分 x≈830、标定 x≈1000；点「自动」开/关，开启时按钮文字为「自动✓」、面板下方显示「自动已关/自动已开」。位置可能被用户拖动，先截图核对。
- 开新局：JJ 大厅 →「单机练习」→ 选棋圣 / 我方黑棋 / 防守 →「开始对弈」（按钮上次约 (623,1840)，界面可能变，先截图）。测试完把自动关掉，手机停在稳定页面。
- 工具偏好：一条命令干完一串事；日志大先统计不要整份打印；中文 grep 参数在 adb shell 里会丢，拉回本地过滤。

## 边界与教训

- 开局库只能保留经 immediateLoss 审计的前缀；MoveSafety 的 300 分阈值会放行丢兵，所以开局库/缓存/预判结果都要另有质量审计。
- 搜索判停、安全审查、动效闸门、稳定性门槛都是真机坏帧踩出来的，不要为速度一刀切删除；任何降质都要有真机证据和可回滚开关。
- 单局数据不能宣称普遍提速或棋力提升；比较必须同口径并说明对手/棋局差异。
- 0.3.79 多实例共识、未经验证的浅层早收不要回潮。
