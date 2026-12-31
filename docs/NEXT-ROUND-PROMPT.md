# 新对话交接提示词：xq2 象棋助手下一轮优化（建议版本 0.3.87 / versionCode 90）

你要接手 Android 象棋助手项目 `E:\system\Desktop\xq2`（包名 `com.xq.assist`，应用名「象棋助手」）。直接开工，中文白话汇报，先做后说，结论要有实测证据。当前对话太长，以下背景自包含，不需要回看旧对话。

## 上一轮（0.3.86，已完成）做了什么

- **用户反馈**（18:00）：「我测试了多把，发现只要对面下的也是正招就会和棋，有没有办法提高胜率，允许多消耗一点思考时间」。
- **基准**（`tools/tmp/bench_0384.out`，41 个局面 d24 / movetime 12000 逐层统计）：d15 中位 231ms / d20 1289ms（36/41 到达）/ d22 2164ms（34/41）/ d24 3791ms（31/41）；d15→d20 有 22.6% 局面换首选但评分差全部 ≤30cp（中位 2–5cp）；0.3.85 第 4 局出手耗时中位仅 21ms、p90 144ms；对手中位思考 2.4s、p90 4.5s。均势残局里光加深几乎不改变评价，和棋主因是**接受重复局面**。
- **改动一 `engine/src/main/kotlin/xq/SmartSearch.kt`**：`MIN_DEPTH 15→20`、`WATCHDOG_MS 6000L→8000L`（其余不变：2 层 / ±12 / 稳健 3 层 ±40 / 杀棋确认 2 层 / 最大深度 32）。
- **改动二 `app/src/main/java/com/xq/assist/AutoDriver.kt`**：新增 `REPEAT_PLAYON_MIN_CP = -25`；`wouldRepeatPosition(pos, move)`（试走后盘面键在 `fenHist` 里出现过即判重复）；`pickNonRepeating(ctx, fen, searchMs, wantDepth, pos, mine, avoid)`（`analyzeMulti(..., 5)` 取前 5 候选，跳过重复/长将/长捉/评分差超 `CheckCadence.allowsAlternative` 40cp/`MoveSafety.review` 不通过的，返回第一个合格备选）；安全审查块之后、`val move = mv` 之前加触发块：首选会让局面回到历史时，若 `clearlyWorse = (mateIn<0) || (mateIn==null && scoreCp != null && scoreCp <= -25)` 写「接受重复局面求和」；否则写「不求和，找非重复备选」并调 `pickNonRepeating`，命中则 `mv = alt; src += "·求胜避重复"; evidence = null; pvForPonder = emptyList()`，无备选写「照原招走（接受重复）」。
- **测试更新**：`SmartSearchCheck.kt` 的 `judge()` 改 `SmartSearch.Judge(minDepth = 15)`、默认门槛断言改 d20/8000ms 并新增默认门槛 d20 测试；`UciSmartCheck.kt` 期望改 `depth == 20 && stopReason == "stable@d20"`。
- **离线回归**：`node tools\verify\run-regression.mjs` exit 0，**SUMMARY pass=11/11**（SmartSearchCheck 57/57、UciSmartCheck 14/14）。
- **0.3.86 真机整局（18:25:36.349 开自动 → 18:33:16.659 关自动，460.3s）**：JJ 单机练习棋圣、我方黑棋、防守。**黑方 62 手绝杀获胜**（末手 炮4平6 d3f3，`杀1@d2`）。出招来源：Pikafish 46、预判命中 16；引擎意见 62 条：用时中位 **2578ms** / P90 **6651ms** / 最大 **8003ms**；停因 stable@d20 42、watchdog@d19 4、stable@d21 3、robust@d20 3、watchdog@d18 1、bestmoveChanged 1、mate 若干；watchdog 5 次（8%，之前 6s/15 层时 0 次）；>2s 的手 40 条；安全审查 62 通过 0 拒绝；**求胜避重复 0 次**——本局评分始终占优（+200…+500）且未走到重复局面，避重复分支未在真机触发（只做了编译与离线回归，待遇到重复局面时验证）。
- **证据与文档**：`docs/HANDOVER.md` §4.48（0.3.86 全记录）；真机日志 `tools/tmp/xq_0386_final.log`；基准 `tools/tmp/bench_0384.out`；统计脚本 `tools/tmp/analyze_0386.mjs`；结算截图 `tools/tmp/now_0386_end.png`。

## 当前项目状态

- 已装版本：0.3.86 / versionCode 89。APK：`app/build/outputs/apk/debug/app-debug.apk`（73,313,472 字节）。
- 手机：OPPO PHP110，序列号 `YHS8QOVCZH9LRWIF`，1240×2772，density 3.5；JJ 象棋包名 `cn.jj.chess.nearme.gamecenter`。**测试结束时手机停在 JJ 结算页、浮窗显示「自动已关」**；用户随时可能拿手机，操作前先截图看前台，别在微信等用户界面乱点。
- adb：`E:\system\Desktop\xq-tools\sdk\platform-tools\adb.exe`。
- 手机坐标：单机练习对话框「开始对弈」中心 **(620,1816)**，棋圣单选钮 (741,1494)，类型下拉箭头 (1060,1674)，浮窗「自动」按钮 (759,2700)。重装后系统弹「检测到象棋助手获取无障碍权限/保持开启(4)」会被 AutoTap 自己按 (620,2391) 点掉。

## 关键代码地图

- `engine/src/main/kotlin/xq/SmartSearch.kt`：判停常量与 `Judge.onDepth`（0.3.86 起 MIN_DEPTH=20、WATCHDOG_MS=8000L；正杀证明+2 层确认、负杀同门槛、`stopReason` 形如 `stable@d20` / `robust@d20` / `mate2@d4` / `maxDepth`）。
- `engine/src/main/kotlin/xq/MateSteps.kt`：杀棋语义唯一判据。`EvalText.kt`：`enginePanelLine` 显示唯一入口。
- `engine/src/main/kotlin/xq/UciEngine.kt`：UCI 解析、`searchSmart`（bestmove 与 judge 不一致时 `settled=false`，`bestmoveChanged`）。
- `app/src/main/java/com/xq/assist/PikafishHost.kt`：3 实例（正式 4 线程/256MB，两个预判各 2 线程/32MB）、`analyzeSmartOn`、`analyzeMulti`、abort、看门狗。
- `app/src/main/java/com/xq/assist/Ponder.kt`：落子后预判对手两个候选，`hit(fen)` 打断、`await(fen, ms)` 等结果，`done` 集合防白等；结果必须 `settled` 才发布。
- `app/src/main/java/com/xq/assist/AutoDriver.kt`（约 186KB，用 grep 定位）：读屏/稳定帧/思考线程/出招/`RECHECK_SKIP_MS=150` 跳过复查/落子确认/安全审查/`pickNonRepeating` 求胜避重复/Timeline；日志「引擎意见 杀N@dD」「出招 xxxx = …（来源）」「安全审查通过/拦下/改走」「求胜避重复：…」「出招前复查：思考仅 Nms，盘面刚确认过，跳过复查」。
- `app/src/main/java/com/xq/assist/AutoReader.kt`：`readOnce` 读屏主流程（0.3.85 起暖读超时 1500ms 下限；`armTimeout` 超时重试 `TIMEOUT_RETRY=2` → `onCaptureLost` → `shootAgain`；`COLD_CAPTURE_WAIT_MS=45000`）。
- `app/src/main/java/com/xq/assist/AutoPlayer.kt`：`AutoTapService.shoot()` 抓屏通道（`shotPending`/`shotGen`/`shotIssuedAt`，`SHOT_DEAD_MS=1000`，`SHOT_MIN_INTERVAL_MS=400`，`resetShotChannel()`）。
- `app/src/main/java/com/xq/assist/EvalBus.kt`（`putEngine`）、`Timeline.kt`、`PosCache.kt`、`Scorer.kt`、`MainActivity.kt`。
- `engine/src/main/kotlin/xq/MoveSafety.kt`（HANGING 阈值 300，`trustsEngineSacrifice`）、`Repetition.kt`（`wouldPerpetualCheck` / 长捉）、`CheckCadence.kt`（`allowsAlternative` 40cp）、`OpeningBook.kt`、`JjAnimationGate.kt`。
- `docs/WAIT-OPTIMIZATION.md`：历轮耗时基准与失败实验（0.3.79 多实例共识已否决，别再引入）。
- `app/build.gradle.kts`：当前 89 / 0.3.86，下一版建议 90 / 0.3.87。

## 下一轮可做的事（按优先级，自行判断）

1. **验证「求胜避重复」在真机重复局面下真的生效**（0.3.86 只编译+离线回归，未触发）：可对棋圣防守/进攻多下几局找到均势重复的局面，或读日志确认「求胜避重复：不求和…」分支与 `pickNonRepeating` 结果；也可补一个 JVM 层测试覆盖 `wouldRepeatPosition`（盘面键去走子方/计数后比较）。
2. **结算页/胜利动画自动停自动**（0.3.82–0.3.86 五轮遗留）：绝杀后浮窗一直「画面还没稳定，继续等待…」，要人工点「自动」关掉（0.3.86 那局约在绝杀后数秒）。可做「终局/结算页识别 → 日志记录 → 停自动（不落子）」，注意不要误判正常走棋中的不稳定帧。
3. **watchdog 8s 命中 5/62（8%）**：思考更深后部分局面 8s 内不收敛（watchdog@d19/d18）。可评估「watchdog 时是否仍发布」或分档（均势/复杂局面允许更久，简单局面更短），要有真机证据与可回滚开关。
4. **抓屏回调丢失的更稳恢复（0.3.85 只把恢复时间 6s→1.5s，没复现验证）**：可在真机上故意压测验证 `armTimeout → onCaptureLost → shootAgain → shoot() 复位 → 新请求` 能否在 ~1.5s 内恢复；注意 `shotGen` 的代际语义。
5. 若改动搜索/安全/开局库/读屏：补 `*Check.kt` 并接进 `tools/verify/run-regression.mjs`；跑全量回归、装机、至少一局真机整局，统计耗时（中位/P90/最大）、来源、安全审查、自停/异常、抓屏告警（`抓屏通道` / `抓屏超时` / `读屏失败` 要区分「吃子动效中」诊断）；更新 `docs/HANDOVER.md` 新节（§4.49）和本提示词，提交并推送。

## 构建、离线回归与装机（在 E:\system\Desktop\xq2 下）

```powershell
$env:GRADLE_USER_HOME='E:\system\Desktop\xq-tools\gradle-home'
$env:ANDROID_HOME='E:\system\Desktop\xq-tools\sdk'
$env:JAVA_HOME='C:\Program Files\Microsoft\jdk-21.0.13.21-hotspot'
& 'E:\system\Desktop\xq-tools\gradle-8.9\bin\gradle.bat' :engine:compileKotlin :app:assembleDebug --offline --console=plain
node tools\verify\run-regression.mjs
```

装机并恢复无障碍（重装后系统会清掉无障碍）：

```powershell
$adb='E:\system\Desktop\xq-tools\sdk\platform-tools\adb.exe'
& $adb -s YHS8QOVCZH9LRWIF install -r app\build\outputs\apk\debug\app-debug.apk
& $adb -s YHS8QOVCZH9LRWIF shell "settings put secure enabled_accessibility_services com.xq.assist/com.xq.assist.AutoTapService; settings put secure accessibility_enabled 1"
& $adb -s YHS8QOVCZH9LRWIF shell "dumpsys package com.xq.assist | grep -E 'versionCode=|versionName=' | head -2"
```

手机日志：`adb -s YHS8QOVCZH9LRWIF exec-out cat /sdcard/Android/data/com.xq.assist/files/xq.log > tools\tmp\xxx.log`（UTF-8 无 BOM，行首是毫秒时间戳）。
