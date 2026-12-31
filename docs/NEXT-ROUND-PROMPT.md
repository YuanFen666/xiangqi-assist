# 新对话交接提示词：xq2 象棋助手下一轮优化（建议版本 0.3.94 / versionCode 97）

你要接手 Android 象棋助手项目 `E:\system\Desktop\xq2`（包名 `com.xq.assist`，应用名「象棋助手」）。直接开工，中文白话汇报，先做后说，结论要有实测证据。当前对话太长，以下背景自包含，不需要回看旧对话。

## 上一轮（0.3.92 + 0.3.93，已完成并真机验证）

- **0.3.92（vc95）思考时间回到甜点位**：用户反馈「思考时间太久了，每步都要思考10秒左右」→ `SmartSearch.kt` `MIN_DEPTH 22→20`、`WATCHDOG_MS 10000→8000L`；`AutoDriver.kt` `PONDER_HIT_WAIT_MS 3000→2000L`；`SmartSearchCheck.kt` 默认门槛断言改 d20/8000，`UciSmartCheck.kt` 期望 `depth == 20 && stopReason == "stable@d20"`。0.3.92 真机局（581s、我方 91 手，被用户叫停）：来源 开局库 1 / Pikafish 10 / 预判命中 58 / 安全审查改选 12 / 连续将军复审 2；引擎意见 92 条 中位 1510 / P90 5598 / 最大 8009；安全审查通过 72 / 拦下 20。
- **0.3.92 局暴露长将循环**：我方黑车在 c2c0 / c0c2 之间来回将军 60+ 手（「连续将军第 65 手将军（非绝杀）」→「没有评分接近且安全的非将备选，保留 c0c2」），用户反馈「怎么一直在重复将军」。**根因**：`fenHist` 只记录我方回合盘面（`notePosition(shot.fen)`），「走成了，等对手」分支没记 `expected`（我方走完后的盘面）→ `Repetition.wouldPerpetualCheck` 的 `hist.lastIndexOf(after)` 永远 -1 → 长将规避 / 求胜避重复 / 连续将军复审里的长将检测全部失效（0.3.92 局长将规避 0、求胜避重复 0）。
- **0.3.93（vc96）修复**：`AutoDriver.kt` 在「走成了，等对手」分支 `status("走成了，等对手"); lastGoodAt = ...` 之后加 `if (expected.isNotEmpty()) notePosition(expected)`。**0.3.93 真机（接 0.3.92 那盘棋继续，22:25:21 开自动 → 22:43:39 自动已关，1097.5s，我方 357 手，终局单士对单帅和棋，用户叫停）**：第 3 手将军时长将规避首次真机生效（「长将规避：c0c2 会让我方连续将军回到出现过的局面，换一招」→「改走 c0c5」→「出招 车3退5（预判命中+避长将）」）；「求胜避重复：评-137/杀? 明显劣势，接受重复局面求和」也首次触发；整局求胜避重复 56 次；来源 预判命中 198、预判命中+避长将 1、Pikafish 80、预判命中·求胜避重复 36、Pikafish·求胜避重复 14、局面缓存·求胜避重复 6、局面缓存 18、安全审查改选 2、连续将军复审 2；每手用时 中位 107ms / P90 1927 / 最大 10168；引擎用时 中位 27 / P90 2872 / 最大 8012；收敛原因 stable 297 / cache-hit 24 / watchdog 11 / robust 4 / bestmoveChanged 15 / maxDepth 3；深度 d20 255、d21 64、d22 12、d19 7、d18 3、d16 1、d23 1、d24 1、d32 3。
- **离线回归**：`node tools\verify\run-regression.mjs` exit 0，SUMMARY pass=11/11。
- **证据**：`docs/HANDOVER.md` §4.50；日志 `tools/tmp/xq_0393_game.log`（整局拼接）、`xq_0393_prev.log`（轮转前 xq.log.1）、`xq_0393_final.log`（轮转后 xq.log）；统计脚本 `tools/tmp/analyze_0393.mjs`、`stat_0392.mjs`；截图 `s0393_9.png`、`s0392_4.png`。

## 当前项目状态

- 已装版本：**0.3.93 / versionCode 96**。APK：`app/build/outputs/apk/debug/app-debug.apk`。
- 手机：OPPO PHP110，序列号 `YHS8QOVCZH9LRWIF`，1240×2772；JJ 象棋包名 `cn.jj.chess.nearme.gamecenter`。**测试结束时手机停在 JJ 对局中（单士对单帅和棋残局），浮窗「自动」已关**；用户随时可能拿手机，操作前先截图看前台。
- adb：`E:\system\Desktop\xq-tools\sdk\platform-tools\adb.exe`。
- 手机坐标：单机练习对话框「开始对弈」中心 (620,1816)；结算页「再来一局」中心 (620,2400)（点了直接开新局，不经过对话框）；浮窗「自动」按钮 (759,2700)。重装后系统弹「检测到象棋助手获取无障碍权限/保持开启(4)」会被 AutoTap 自己按 (620,2391) 点掉。
- **手机日志会轮转**：`xq.log` 超过约 1.5MB 轮转到 `xq.log.1`（本轮 22:34 轮转过一次），拉整局日志要把两个文件拼起来（`/sdcard/Android/data/com.xq.assist/files/xq.log` 与 `xq.log.1`）。
- 未提交的改动：本轮 0.3.92/0.3.93 的 5 个文件（app/build.gradle.kts、AutoDriver.kt、SmartSearch.kt、SmartSearchCheck.kt、UciSmartCheck.kt）已随文档一起提交。

## 关键代码地图

- `engine/src/main/kotlin/xq/SmartSearch.kt`：判停常量与 `Judge.onDepth`（0.3.92 起 MIN_DEPTH=20、WATCHDOG_MS=8000L；2 层 / ±12 / 稳健 3 层 ±40 / 杀棋确认 2 层 / 最大深度 32；stopReason 形如 `stable@d20` / `robust@d20` / `mate2@d4` / `maxDepth`）。
- `engine/src/main/kotlin/xq/UciEngine.kt`：UCI 解析、`lastDepth`（info 行层数）、`searchSmart`。
- `app/src/main/java/com/xq/assist/PikafishHost.kt`：3 实例（正式 4 线程/256MB，两个预判各 2 线程/32MB）、`analyzeSmartOn`、`analyzeMulti`、`depthOf`、abort、看门狗。
- `app/src/main/java/com/xq/assist/Ponder.kt`：`candidates` / `matches` / `hit`（打断）/ `hitContinue`（不打断）/ `progress`（已到层数）/ `await` / `abort`。
- `app/src/main/java/com/xq/assist/AutoDriver.kt`（约 190KB，用 grep 定位）：`PONDER_HIT_WAIT_MS=2000L`、`PONDER_CONTINUE_MIN_DEPTH=17`、`lastGoodAt`、`NO_BOARD_MAX_MS=15000L`、`RECHECK_SKIP_MS=150`、`REPEAT_PLAYON_MIN_CP=-25`、`wouldRepeatPosition`、`pickNonRepeating`；「走成了，等对手」分支里 `notePosition(expected)`（0.3.93 长将修复）；日志「预判命中：预判已到 dN，接着搜到收敛」「长将规避：…」「求胜避重复：…」「已 Nms 没读到确认盘面」「很久没读到稳定盘面」。
- `app/src/main/java/com/xq/assist/AutoReader.kt`：`readOnce`（0.3.85 起暖读超时下限 1500ms；`TIMEOUT_RETRY=2`；`COLD_CAPTURE_WAIT_MS=45000`）。
- `app/src/main/java/com/xq/assist/AutoPlayer.kt`：抓屏通道（`shotPending`/`shotGen`/`SHOT_DEAD_MS=1000`/`SHOT_MIN_INTERVAL_MS=400`）。
- `engine/src/main/kotlin/xq/MoveSafety.kt`（HANGING 阈值 300、`trustsEngineSacrifice`）、`Repetition.kt`（`wouldPerpetualCheck` / `wouldRepeatPosition`）、`CheckCadence.kt`（`allowsAlternative` 40cp）、`OpeningBook.kt`、`JjAnimationGate.kt`。
- `app/build.gradle.kts`：当前 96 / 0.3.93，下一版建议 97 / 0.3.94。

## 下一轮可做的事（按优先级，自行判断）

1. **新开一局验证 0.3.93 稳定性**（0.3.93 这局是接续局，非新开局）：棋圣防守 + 进攻、我方黑/红，确认长将规避/求胜避重复在正常对局里该触发时触发、不该触发时不误触发；确认 `notePosition(expected)` 没有打乱 `fenHist` 的奇偶偏移（若出现误判长将/误避重复，先查这里）。
2. **0.3.92 局被用户叫停前的思考时长**：0.3.92 真机 91 手里每手用时分布尚未单独统计（本轮只统计了 0.3.93 局），可补一条脚本看「改回 20 层 / 8s 看门狗 / 2s 等待」后实际每手时长是否回到 0.3.87 的水平（中位 ~100ms–2s、P90 ~3s）。
3. **和棋收场时的自停**：0.3.93 这局以单士对单帅和棋收场，用户手动关的自动（「结束吧，这局肯定和棋了」）；`NO_BOARD_MAX_MS=15000` 只在读不到盘面时停，和棋/自然限着结算页可能仍会等 15–20s，可评估 JJ 和棋结算页的识别。
4. **求胜避重复触发很频繁（56 次/357 手）**：多在残局均势（评分 0 上下）时来回；可评估在评分接近 0 时是否该更积极换招求变，或在明显优势（+30 以上）时更积极避免重复。
5. **残局/底兵**：0.3.93 局最终 单士 vs 单帅（和棋定式），引擎评 0 分；`maxDepth` 3 次、`d32` 3 次都出现在残局，可评估残局专用规则（如 60 回合自然限着提示）。
6. 若改动搜索/安全/开局库/读屏：补 `*Check.kt` 并接进 `tools/verify/run-regression.mjs`；跑全量回归、装机、至少一局真机整局；更新 `docs/HANDOVER.md` 新节（§4.51）和本提示词，提交并推送。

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

手机日志：`adb -s YHS8QOVCZH9LRWIF exec-out cat /sdcard/Android/data/com.xq.assist/files/xq.log > tools\tmp\xxx.log`（UTF-8 无 BOM，行首是毫秒时间戳；超过约 1.5MB 会轮转到 `xq.log.1`）。
