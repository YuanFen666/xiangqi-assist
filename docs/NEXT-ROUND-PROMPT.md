# 新对话交接提示词：xq2 象棋助手下一轮优化（建议版本 0.3.92 / versionCode 95）

你要接手 Android 象棋助手项目 `E:\system\Desktop\xq2`（包名 `com.xq.assist`，应用名「象棋助手」）。直接开工，中文白话汇报，先做后说，结论要有实测证据。当前对话太长，以下背景自包含，不需要回看旧对话。

## 上一轮（0.3.87–0.3.91，已完成并真机验证）

- **0.3.87（vc90）预判命中接着搜到收敛**：`Ponder.kt` 新增 `hitContinue(fen)`、`progress(fen)`；`PikafishHost.depthOf` + `UciEngine.lastDepth`。`AutoDriver.kt` 新增 `PONDER_HIT_WAIT_MS = 3000L`、`PONDER_CONTINUE_MIN_DEPTH = 17`：命中时若预判已到 d17+ → 不打断，最多再等 3s 让它迭代到 SmartSearch 质量收敛；否则老路重搜。0.3.87 整局：175 手，预判命中 129 手（接着搜收敛 41 次 → 32 次命中 78%），每手中位 92ms / P90 2686 / 最大 8111；求胜避重复 3 次。
- **0.3.88（vc91）深度 22 / 看门狗 10s / 预判命中等待 3s**：`SmartSearch.kt` `MIN_DEPTH 20→22`、`WATCHDOG_MS 8000→10000L`；测试同步改 d22/10000。0.3.88 整局：91 手，每手中位 3469 / P90 13166 / 最大 13342；引擎中位 5281 / P90 10005 / 最大 10012；深度 d22 72、d21 10、d20 5、d19 2、d18 1、d24 1。
- **0.3.89（vc92）结算页自停第一版（fxGateSince 12s）**：实测结算页出现后状态在「吃子动效中」与「画面还没稳定」间来回跳、fxGateSince 被清零永不触发 → **已废弃**。
- **0.3.90（vc93）改为 `lastGoodAt` + `NO_BOARD_MAX_MS = 15000L`**：`step()` 的「吃子动效中」分支和「!shot0.recognized（判读不稳定）」分支里检查 `now - lastGoodAt > 15000` → 日志「已 Nms 没读到确认盘面（多半是结算页/弹窗），自动先停」+ `stop()` + 状态「很久没读到稳定盘面（多半是结算页/弹窗），自动已停」。但 0.3.90 第一局在思考+确认期间漏刷新 → 21:17:22 误停（「已 16112ms」）。
- **0.3.91（vc94）补齐 `lastGoodAt` 刷新点**：① 盘面变化（一步合法着法验证通过）处；② 出招前复查「屏面未变」语义快路处；③ `status("走成了，等对手")` 之后。**0.3.91 真机整局（21:23:24 开自动 → 21:29:35 自动已关，372s）**：棋圣/黑棋/防守，**黑方 47 手绝杀获胜**（末手 车7平6 g0f0 杀1@d2）；绝杀后 20.5s 自动停（「已 15043ms 没读到确认盘面」）；整局 0 次误停；来源 Pikafish 25、预判命中 22；每手中位 1679 / P90 11047 / 最大 13200；引擎中位 3918 / P90 10004 / 最大 10007；收敛原因 stable 30 / watchdog 8 / robust 2 / none 7；安全审查通过 47 / 改选 0；读屏失败 47（全是吃子动效中诊断）；思考超时 0。
- **离线回归**：`node tools\verify\run-regression.mjs` exit 0，SUMMARY pass=11/11。
- **证据**：`docs/HANDOVER.md` §4.49；日志 `tools/tmp/xq_0387_final.log`、`xq_0388_all.log`、`xq_0389_live.log`、`xq_0390_live.log`、`xq_0391_final.log`；统计脚本 `tools/tmp/analyze_0388.mjs`；结算截图 `tools/tmp/s0391_end.png`。

## 当前项目状态

- 已装版本：**0.3.91 / versionCode 94**。APK：`app/build/outputs/apk/debug/app-debug.apk`。
- 手机：OPPO PHP110，序列号 `YHS8QOVCZH9LRWIF`，1240×2772；JJ 象棋包名 `cn.jj.chess.nearme.gamecenter`。**测试结束时手机停在 JJ 结算页（胜），浮窗显示「很久没读到稳定盘面（多半是结算页/弹窗），自动已停」，自动已关**；用户随时可能拿手机，操作前先截图看前台。
- adb：`E:\system\Desktop\xq-tools\sdk\platform-tools\adb.exe`。
- 手机坐标：单机练习对话框「开始对弈」中心 (620,1816)；结算页「再来一局」中心 (620,2400)（点了直接开新局，不经过对话框）；浮窗「自动」按钮 (759,2700)。重装后系统弹「检测到象棋助手获取无障碍权限/保持开启(4)」会被 AutoTap 自己按 (620,2391) 点掉。
- 未提交的改动：0.3.87–0.3.91 的 8 个文件（app/build.gradle.kts、AutoDriver.kt、PikafishHost.kt、Ponder.kt、SmartSearch.kt、SmartSearchCheck.kt、UciEngine.kt、UciSmartCheck.kt）在本轮结束时已随文档一起提交。

## 关键代码地图

- `engine/src/main/kotlin/xq/SmartSearch.kt`：判停常量与 `Judge.onDepth`（0.3.88 起 MIN_DEPTH=22、WATCHDOG_MS=10000L；2 层 / ±12 / 稳健 3 层 ±40 / 杀棋确认 2 层 / 最大深度 32；stopReason 形如 `stable@d22` / `robust@d22` / `mate2@d4` / `maxDepth`）。
- `engine/src/main/kotlin/xq/UciEngine.kt`：UCI 解析、`lastDepth`（info 行层数）、`searchSmart`。
- `app/src/main/java/com/xq/assist/PikafishHost.kt`：3 实例（正式 4 线程/256MB，两个预判各 2 线程/32MB）、`analyzeSmartOn`、`analyzeMulti`、`depthOf`、abort、看门狗。
- `app/src/main/java/com/xq/assist/Ponder.kt`：`candidates` / `matches` / `hit`（打断）/ `hitContinue`（不打断）/ `progress`（已到层数）/ `await` / `abort`。
- `app/src/main/java/com/xq/assist/AutoDriver.kt`（约 190KB，用 grep 定位）：`PONDER_HIT_WAIT_MS=3000L`、`PONDER_CONTINUE_MIN_DEPTH=17`、`lastGoodAt`、`NO_BOARD_MAX_MS=15000L`、`RECHECK_SKIP_MS=150`、`REPEAT_PLAYON_MIN_CP=-25`、`wouldRepeatPosition`、`pickNonRepeating`；日志「预判命中：预判已到 dN，接着搜到收敛」「已 Nms 没读到确认盘面」「很久没读到稳定盘面」「求胜避重复：…」。
- `app/src/main/java/com/xq/assist/AutoReader.kt`：`readOnce`（0.3.85 起暖读超时下限 1500ms；`TIMEOUT_RETRY=2`；`COLD_CAPTURE_WAIT_MS=45000`）。
- `app/src/main/java/com/xq/assist/AutoPlayer.kt`：抓屏通道（`shotPending`/`shotGen`/`SHOT_DEAD_MS=1000`/`SHOT_MIN_INTERVAL_MS=400`）。
- `engine/src/main/kotlin/xq/MoveSafety.kt`（HANGING 阈值 300、`trustsEngineSacrifice`）、`Repetition.kt`、`CheckCadence.kt`（`allowsAlternative` 40cp）、`OpeningBook.kt`、`JjAnimationGate.kt`。
- `app/build.gradle.kts`：当前 94 / 0.3.91，下一版建议 95 / 0.3.92。

## 下一轮可做的事（按优先级，自行判断）

1. **多下几局验证 0.3.91 稳定性**（棋圣防守 + 进攻、我方黑/红），确认：整局无「已 Nms 没读到确认盘面」误停；结算页出现后 ~15–20s 自动停；`lastGoodAt` 在「出招后确认/连续将军复审/求胜避重复」等路径也刷新。
2. **结算页自停的等待时间可再压**：现在 `NO_BOARD_MAX_MS=15000L`，实测绝杀后 20.5s 才停。可评估更聪明的终局信号（连续 N 次「吃子动效中」/「判读不稳定」且识别帧始终非棋盘），但必须有真机证据、不要误停正常对局。
3. **watchdog 10s 命中 8/47（17%）**：可评估分档（均势复杂局面允许更久 / 简单局面更短），或看 watchdog 时的当前最佳着法质量。
4. **求胜避重复在 0.3.91 局 0 次触发**（0.3.87 局 3 次），均势局多验证。
5. **预判命中接着搜**：0.3.87 局命中 129 手、接着搜收敛 41 次（32 命中 78%）；可调 `PONDER_CONTINUE_MIN_DEPTH` / `PONDER_HIT_WAIT_MS` 看收益。
6. 若改动搜索/安全/开局库/读屏：补 `*Check.kt` 并接进 `tools/verify/run-regression.mjs`；跑全量回归、装机、至少一局真机整局；更新 `docs/HANDOVER.md` 新节（§4.50）和本提示词，提交并推送。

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