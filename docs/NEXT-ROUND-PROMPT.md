# 新对话交接提示词：xq2 象棋助手下一轮优化（建议版本 0.3.86 / versionCode 89）

你要接手 Android 象棋助手项目 `E:\system\Desktop\xq2`（包名 `com.xq.assist`，应用名「象棋助手」）。直接开工，中文白话汇报，先做后说，结论要有实测证据。当前对话太长，以下背景自包含，不需要回看旧对话。

## 上一轮（0.3.85，已完成并提交）做了什么

- **用户反馈**（17:04）：「有时候对面下完轮到我方时会卡住，不是思考中，就是单纯卡住」。
- **定位**：读 15:03–15:14 那局手机日志（`tools/tmp/xq_rot1.log` + `tools/tmp/xq_live_now.log`），两次纯卡都是 takeScreenshot 回调没来：15:03:27.172 发出抓屏请求后 5990ms 无回调（15:03:33.173「抓屏通道 5990ms 没回调（未回调 1 个），判定卡死，自动复位后重试」→ 15:03:33.375 才读到对手应招 g3g4）；15:08:51.515 同样 5975ms（15:08:57.516 复位 → 15:08:57.575 回调到 → 15:08:57.750 读到对手应招 d4b3）。期间心跳「状态=等对手应招（已等 1s）」、`读屏=3440ms`、`抓屏未回=1`、主线程空闲 3063ms（不是主线程卡、不是思考）。其余 >3s 空档都是引擎真搜（5.3s / 3.9s / 3.0s）或用户手动操作。
- **根因**：`AutoReader.readOnce` 暖读等回调的耐心 `(lastReadMs*2+3000).coerceIn(6000, 45000)` 下限就是 6000ms；ColorOS 偶尔把 takeScreenshot 回调弄丢，只能等满 6 秒超时才重试；重试路径里 `SHOT_DEAD_MS=4000` 也偏大（未回调只有 1 个时 `left>=2` 不成立，只能等 age>4000 才复位）。
- **改动一 `app/src/main/java/com/xq/assist/AutoReader.kt`**：暖读超时改为 `(lastReadMs * 2 + 800L).coerceIn(1500L, COLD_CAPTURE_WAIT_MS)`（冷读仍 45000ms）；旧请求晚到回调照样能用（finished=false 时照常处理）。
- **改动二 `app/src/main/java/com/xq/assist/AutoPlayer.kt`**：`SHOT_DEAD_MS` 4000→1000ms（必须小于暖读超时下限 1500ms，超时重试时 age>1000 才会复位）；新增 `shotGen: AtomicLong`，`resetShotChannel()` 时 +1，`shoot()` 里取 `myGen`，onSuccess/onFailure 与 catch 里只有 `myGen == shotGen.get()` 才 `shotPending.decrementAndGet()`（复位后晚到的旧请求回调只把图交给等待方，不再扣新代计数，避免负值/错账）。
- **离线回归**：`node tools\verify\run-regression.mjs` exit 0，**SUMMARY pass=11/11**。
- **0.3.85 真机整局（2026-12-31 17:15:44.227 开自动 → 17:23:54.787 人工点掉，490.6s）**：JJ 单机练习棋圣、我方黑棋、防守。**黑方 143 手（总第 285 手）绝杀获胜**（末手 炮1进8 a8a0，`杀1@d2`），结算页我方头像「胜」。出招来源：局面缓存 2、Pikafish 82、预判命中 196、预判命中·连续将军复审 6。耗时（口径：对手应招帧验证通过 → AutoTap 点击手势完成，`tools/tmp/mon_0383.mjs`）：n=171，最小 373 / 中位 **438** / P90 **942** / 最大 **3036** ms。整局 668 次读屏请求 ↔ 668 次「抓屏回调 成功」、0 失败、0 次「抓屏通道」复位、0 次「抓屏超时/抓屏失败」、0 次读屏失败、0 次思考超时；抓屏请求间隔 >2s 的只有 5 段 2.1–2.9s。**注意**：本局没有遇到回调丢失，1.5s 超时重试这条路没有被触发——这是「没回归、没误报」的证据，不是「复发已复现并修好」的证据。
- **证据与文档**：`docs/HANDOVER.md` §4.47（0.3.85 全记录）；真机日志 `tools/tmp/xq_0385_final.log`；卡顿现场 `tools/tmp/xq_rot1.log` + `tools/tmp/xq_live_now.log`；结算截图 `tools/tmp/s_1723.png`。

## 当前项目状态

- git 最新提交：`cd37185`（0.3.85 代码 + 文档），已推送到 origin/main（2026-12-31 17:25 推送成功）。远端 https://github.com/YuanFen666/xiangqi-assist.git 。
- 已装版本：0.3.85 / versionCode 88。APK：`app/build/outputs/apk/debug/app-debug.apk`。
- 手机：OPPO PHP110，序列号 `YHS8QOVCZH9LRWIF`，1240×2772，density 3.5；JJ 象棋包名 `cn.jj.chess.nearme.gamecenter`。**测试结束时手机停在 JJ 结算页、浮窗显示「自动已关」**；用户随时可能拿手机，操作前先截图看前台，别在微信等用户界面乱点。
- adb：`E:\system\Desktop\xq-tools\sdk\platform-tools\adb.exe`。

## 关键代码地图

- `engine/src/main/kotlin/xq/SmartSearch.kt`：判停常量与 `Judge.onDepth`（0.3.84 起 MIN_DEPTH=15；正杀证明+2 层确认、负杀同门槛、`stopReason` 形如 `stable@d15` / `robust@d15` / `mate2@d4` / `maxDepth`）。
- `engine/src/main/kotlin/xq/MateSteps.kt`：杀棋语义唯一判据。`EvalText.kt`：`enginePanelLine` 显示唯一入口。
- `engine/src/main/kotlin/xq/UciEngine.kt`：UCI 解析、`searchSmart`（bestmove 与 judge 不一致时 `settled=false`，`bestmoveChanged`）。
- `app/src/main/java/com/xq/assist/PikafishHost.kt`：3 实例（正式 4 线程/256MB，两个预判各 2 线程/32MB）、`analyzeSmartOn`、abort、看门狗。
- `app/src/main/java/com/xq/assist/Ponder.kt`：落子后预判对手两个候选，`hit(fen)` 打断、`await(fen, ms)` 等结果，`done` 集合防白等；结果必须 `settled` 才发布。
- `app/src/main/java/com/xq/assist/AutoDriver.kt`（约 186KB，用 grep 定位）：读屏/稳定帧/思考线程/出招/`RECHECK_SKIP_MS=150` 跳过复查/落子确认/安全审查/Timeline；日志「引擎意见 杀N@dD」「出招 xxxx = …（来源）」「安全审查通过/拦下/改走」「出招前复查：思考仅 Nms，盘面刚确认过，跳过复查」。
- `app/src/main/java/com/xq/assist/AutoReader.kt`：`readOnce` 读屏主流程（暖读超时 0.3.85 起 1500ms 下限；`armTimeout` 超时重试 `TIMEOUT_RETRY=2` → `onCaptureLost` → `shootAgain`；`COLD_CAPTURE_WAIT_MS=45000`）。
- `app/src/main/java/com/xq/assist/AutoPlayer.kt`：`AutoTapService.shoot()` 抓屏通道（`shotPending`/`shotGen`/`shotIssuedAt`，`SHOT_DEAD_MS=1000`，`SHOT_MIN_INTERVAL_MS=400`，`resetShotChannel()`）。
- `app/src/main/java/com/xq/assist/EvalBus.kt`（`putEngine`）、`Timeline.kt`、`PosCache.kt`、`Scorer.kt`、`MainActivity.kt`。
- `engine/src/main/kotlin/xq/MoveSafety.kt`（HANGING 阈值 300，`trustsEngineSacrifice`）、`OpeningBook.kt`、`JjAnimationGate.kt`。
- `docs/WAIT-OPTIMIZATION.md`：历轮耗时基准与失败实验（0.3.79 多实例共识已否决，别再引入）。
- `app/build.gradle.kts`：当前 88 / 0.3.85，下一版建议 89 / 0.3.86。

## 下一轮可做的事（按优先级，自行判断）

1. **结算页/胜利动画自动停自动**（0.3.82 / 0.3.83 / 0.3.84 / 0.3.85 四轮都遗留）：绝杀后识别持续判不稳定，助手一直「画面还没稳定，继续等待…」，要等用户手动点掉（0.3.85 那局约等了 15 秒）。可做「终局/结算页识别 → 日志记录 → 停自动（不落子）」，注意不要误判正常走棋中的不稳定帧。先看 `tools/tmp/xq_0385_final.log` 17:23:39 之后的识别输出与截图 `tools/tmp/s_1723.png`。
2. **抓屏回调丢失的更稳恢复（0.3.85 只把恢复时间 6s→1.5s，没复现验证）**：可在真机上故意压测（如连续快速触发抓屏、或临时把暖读超时调小做故障注入）验证 `armTimeout → onCaptureLost → shootAgain → shoot() 复位 → 新请求` 这条路真的能在 ~1.5s 内恢复；也可考虑在 `readOnce` 超时重试时先不 `resetShotChannel` 直接新发请求（等旧回调）等替代策略，但要有真机证据。注意 `shotGen` 的代际语义：复位后旧回调只交图不扣计数。
3. **杀棋单调性的更强保证**：目前只保证「已证明 + 连续两层一致」才显示；若对手走了一步更长的防守、或引擎在更深层给出不同的已证明杀，步数仍可能变大。可评估显示层是否对同一局面链做钳制（新信息 vs 抖动），但别把真实的杀棋变远藏起来，要有日志区分。
4. **耗时继续优化（可选，需可回滚开关 + 真机证据）**：0.3.85 本局真搜 Pikafish 82 手（中位 438ms 总体、最大 3036ms），预判命中 196 手已很快（出招→点击完成 ~400ms 是点击手势本身）。可研究预判候选的深度/用时配置、预判命中后正式搜索直接采用预判结果的条件、时间管理等；参考 Pikafish 源码（见 HANDOVER §4.45 参考链接）。
5. 若改动搜索/安全/开局库/读屏：补 `*Check.kt` 并接进 `tools/verify/run-regression.mjs`；跑全量回归、装机、至少一局真机整局，统计延迟（中位/P90/最大）、来源、安全审查、自停/异常、抓屏告警（`抓屏通道` / `抓屏超时` / `读屏失败`）；更新 `docs/HANDOVER.md` 新节（§4.48）和本提示词，提交并推送。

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