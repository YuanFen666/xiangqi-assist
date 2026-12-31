# 新对话交接提示词：xq2 象棋助手下一轮优化（建议版本 0.3.85 / versionCode 88）

你要接手 Android 象棋助手项目 `E:\system\Desktop\xq2`（包名 `com.xq.assist`，应用名「象棋助手」）。直接开工，中文白话汇报，先做后说，结论要有实测证据。当前对话太长，以下背景自包含，不需要回看旧对话。

## 上一轮（0.3.84，已完成并提交）做了什么

- **用户要求**：「试着继续优化，在下棋深度与思考时间的取舍中找到甜点位」。做法是先量后改：把 0.3.83 整局 121 个真实局面（`tools/tmp/fens_0383.json`）在手机上用 Pikafish 4 线程 / 256MB / `go depth 18 movetime 3000` 跑基准（`tools/tmp/bench_0383.sh` → `bench_0383.out`）。
  - 到达各层中位用时：d14 777ms、d15 921、d16 1037、d17 1167、d18 1438；P90 1497 / 1618 / 1876 / 2178 / 2570。
  - 与 d18 首选不同（换着）比例：d14 21.5%、d15 15.7%、d16 16.5%、d17 8.3%；所有换着局面 |Δ评分| ≤6cp（相邻层最大 8cp）——等于同分不同着。
  - 按 Judge 规则模拟几乎所有局面在 minDepth 那一层就停 → **MIN_DEPTH 就是实际深度旋钮**。
  - 结论：d15 与 d16 质量相同、省约 11% 时间；d14 只再省约 16% 但换着升到 21.5% → **MIN_DEPTH 16→15**（`engine/src/main/kotlin/xq/SmartSearch.kt`），其余参数（STABLE_LAYERS=2 / CP_EPS=12 / ROBUST 3 层 ±40 / WATCHDOG_MS=6000 / MATE_CONFIRM_LAYERS=2 / MAX_DEPTH=32）不动。`SmartSearchCheck`、`UciSmartCheck` 里按 d16 写的期望改为 d15。
- **改动二：出招前复查对「秒回」跳过**（`app/src/main/java/com/xq/assist/AutoDriver.kt`）：新增 `private val RECHECK_SKIP_MS = 150L`；思考线程记 `thinkT0`，回调算 `thinkCost = now - thinkT0`；`ctxNow2 == null` 之后新增 `else if (thinkCost <= RECHECK_SKIP_MS) { LogFile.w(TAG, "出招前复查：思考仅 ${thinkCost}ms，盘面刚确认过，跳过复查"); play(shot, move, from, pvOut) }`；真搜（>150ms）仍走 `again()` 复查。依据：0.3.83 整局复查语义快路中位约 194ms（抓屏 ~150 + 比对 ~40）。
- **离线回归**：`node tools\verify\run-regression.mjs` exit 0，**pass=11/11**（SmartSearchCheck 55/55、UciSmartCheck 14/14，其余同前）。
- **0.3.84 真机整局（2026-12-31 14:51:19.593 开自动 → 14:53:27.375 绝杀，约 128 秒；14:54:11.916 人工点掉自动）**：JJ 单机练习棋圣、我方黑棋、防守。**黑方 36 手（总第 71 手）绝杀获胜**，末手 车2平6（b4f4）`杀1@d2`，结算页我方头像「胜」。来源：局面缓存 1、Pikafish 13、预判命中 22。收敛：stable@d15 14、robust@d15 6、stable@d16 5、stable@d17 1、mate 9（mate12@d25 / mate7@d14×2 / mate8@d17 / mate6@d12 / mate5@d10 / mate3@d6 / mate2@d4 / mate1@d2）、cache-hit 1。安全审查改选 0、连续将军复审 0、看门狗超时 0。跳过复查 25 次。
- **耗时（口径：对手应招帧验证通过 → AutoTap 点击手势完成，同 0.3.83）**：0.3.84 n=35，最小 397 / 中位 **439** / P90 **2120** / 最大 **5874** ms（0.3.83：n=122 / 509 / 657 / 1066 / 3151）；分段：检出→思考开始中位 6 / P90 8 / 最大 10；思考开始→出招中位 22 / P90 1695 / 最大 5494；出招→点击完成中位 403 / P90 425 / 最大 441；按来源 Pikafish n=13 中位 1948 / P90 2536 / 最大 5874，预判命中 n=22 中位 419 / P90 451 / 最大 468。**两局不是受控对照**（36 手 vs 123 手，预判命中占比不同），只能说单局里没变慢；P90 被第 17 手 5874ms（stable@d16 真搜 5186ms，看门狗 6000 未触发）拉高。
- **杀棋显示实测**：Timeline `12步杀 → 7步杀 → 8步杀 → 7 → 6 → 5 → 3 → 2 → 1`。7→8 不是抖动：红 相九退七 之后局面已变，d17 搜到 mate8@d17；此前 mate7@d14 的主变假设红走仕五进六，对手选了更长的防守——新信息；每次显示前证明门槛（2|N|−1 层 + 连续 2 层一致）都满足。
- **证据与文档**：`docs/HANDOVER.md` §4.46（0.3.84 全记录）；真机日志 `tools/tmp/xq_0384_final.log`；基准 `tools/tmp/bench_0383.out`；结算截图 `tools/tmp/s_1454.png`。

## 当前项目状态

- git 最新提交：见 `git log --oneline -1`（0.3.84 代码 + 文档）。远端 https://github.com/YuanFen666/xiangqi-assist.git 的 `main` 本地领先若干提交，2026-12-31 推送多次均因网络失败（超时 / 连不上 github.com:443），联网后先 `git push origin main`。
- 已装版本：0.3.84 / versionCode 87。APK：`app/build/outputs/apk/debug/app-debug.apk`。
- 手机：OPPO PHP110，序列号 `YHS8QOVCZH9LRWIF`，1240×2772，density 3.5；JJ 象棋包名 `cn.jj.chess.nearme.gamecenter`。**测试结束时手机停在 JJ 结算页、浮窗显示「自动已关」**；用户随时可能拿手机，操作前先截图看前台，别在微信等用户界面乱点。
- adb：`E:\system\Desktop\xq-tools\sdk\platform-tools\adb.exe`。

## 关键代码地图

- `engine/src/main/kotlin/xq/SmartSearch.kt`：判停常量与 `Judge.onDepth`（0.3.84：MIN_DEPTH=15；正杀证明+2 层确认、负杀同门槛、`stopReason` 形如 `stable@d15` / `robust@d15` / `mate2@d4` / `maxDepth`）。
- `engine/src/main/kotlin/xq/MateSteps.kt`：杀棋语义唯一判据。`EvalText.kt`：`enginePanelLine` 显示唯一入口。
- `engine/src/main/kotlin/xq/UciEngine.kt`：UCI 解析、`searchSmart`（bestmove 与 judge 不一致时 `settled=false`，`bestmoveChanged`）。
- `app/src/main/java/com/xq/assist/PikafishHost.kt`：3 实例（正式 4 线程/256MB，两个预判各 2 线程/32MB）、`analyzeSmartOn`、abort、看门狗。
- `app/src/main/java/com/xq/assist/Ponder.kt`：落子后预判对手两个候选，`hit(fen)` 打断、`await(fen, ms)` 等结果，`done` 集合防白等；结果必须 `settled` 才发布。
- `app/src/main/java/com/xq/assist/AutoDriver.kt`（约 186KB，用 grep 定位）：读屏/稳定帧/思考线程/出招/`RECHECK_SKIP_MS` 跳过复查/落子确认/安全审查/Timeline；日志「引擎意见 杀N@dD」「出招 xxxx = …（来源）」「安全审查通过/拦下/改走」「出招前复查：思考仅 Nms，盘面刚确认过，跳过复查」。
- `app/src/main/java/com/xq/assist/EvalBus.kt`（`putEngine`）、`Timeline.kt`、`PosCache.kt`、`Scorer.kt`、`MainActivity.kt`。
- `engine/src/main/kotlin/xq/MoveSafety.kt`（HANGING 阈值 300，`trustsEngineSacrifice`）、`OpeningBook.kt`、`JjAnimationGate.kt`。
- `docs/WAIT-OPTIMIZATION.md`：历轮耗时基准与失败实验（0.3.79 多实例共识已否决，别再引入）。
- `app/build.gradle.kts`：当前 87 / 0.3.84，下一版建议 88 / 0.3.85。

## 下一轮可做的事（按优先级，自行判断）

1. **结算页/胜利动画自动停自动**（0.3.82 / 0.3.83 / 0.3.84 三轮都遗留）：绝杀后识别持续判不稳定，助手一直「画面还没稳定，继续等待…」，要等用户手动点掉。可做「终局/结算页识别 → 日志记录 → 停自动（不落子）」，注意不要误判正常走棋中的不稳定帧。先看 `tools/tmp/xq_0384_final.log` 14:53:27 之后的识别输出与截图 `tools/tmp/s_1454.png`。
2. **杀棋单调性的更强保证**：目前只保证「已证明 + 连续两层一致」才显示；若对手走了一步更长的防守、或引擎在更深层给出不同的已证明杀，步数仍可能变大（本局 7→8 就是红 相九退七 后的新信息）。可评估显示层是否对同一局面链做钳制（新信息 vs 抖动），但别把真实的杀棋变远藏起来，要有日志区分。
3. **耗时继续优化（可选，需可回滚开关 + 真机证据）**：本局最大头是「真搜 Pikafish n=13 中位 1948ms」（第 17 手 5186ms 到 d16）；预判命中 n=22 已经很快（中位 419ms，其中出招→点击完成就占 403ms）。可研究：预判候选的深度/用时配置、预判命中后正式搜索直接采用预判结果的条件、aspiration window、时间管理等；参考 Pikafish / Stockfish 文档（见 §4.45 参考链接）。**不要**未经验证重引 0.3.79 多实例共识，不要降低安全审查/动效闸门/暂定盘面拒收/开局库审计。
4. 若改动搜索/安全/开局库：补 `*Check.kt` 并接进 `tools/verify/run-regression.mjs`；跑全量回归、装机、至少一局真机整局，统计延迟（中位/P90/最大）、来源、安全审查、自停/异常、杀棋显示序列是否单调；更新 `docs/HANDOVER.md` 新节（§4.47）和本提示词，提交并推送。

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

- **日志会轮转**：`/sdcard/Android/data/com.xq.assist/files/xq.log` 超过约 1.5MB 会变成 `xq.log.1`。整局取证必须两段都拉再合并：`exec-out cat xq.log.1 > _p1.log; exec-out cat xq.log > _p2.log`，本地按时间戳合并。只拉 xq.log 会丢前半局。本轮 xq.log 已含整局（2349 行，窗口 14:51:10–14:54:12）。
- 现成统计脚本（可复用/改窗口）：`node tools\tmp\mon_0383.mjs tools\tmp\xq_0384_final.log <起始毫秒时间戳>` 出整局摘要；`node tools\tmp\mon_0383_seg.mjs <日志> <起始时间戳>` 出分段耗时与按来源分组。口径 = 对手应招帧验证通过 → AutoTap 点击手势完成。日志格式：`AutoDriver 引擎意见 评-20 d16 用时1417ms 收敛=true stable@d16 主变黑 …`、`Pikafish smart 收敛 stable@d15 d=15 cp=-21 mate=null mv=h9g7`、`AutoDriver 出招 i9h9 = 车9平8（预判命中）`、`Timeline 第N手 黑 … 黑优999分 [自动]`。
- 截图：`exec-out screencap -p > tools\tmp\t_HHMM.png`；本机 1240×2772，工具返回的预览是 895×2000，坐标要乘 1.3855 换算成真实像素再 `input tap`。uiautomator 对 JJ 自绘界面不可靠。
- 浮窗收起态约 `[280,2473][1240,2769]`，按钮行真实 y≈2706：读屏 x≈370、帮我下 x≈569、自动 x≈766、算分 x≈935、标定 x≈1090（预览坐标乘 1.3855 所得）；点「自动」开/关，开启时按钮文字为「自动✓」、日志「AutoDriver 自动已开：正在读盘… / 自动已关」。位置可能被用户拖动，先截图核对。
- 开新局（本轮实测坐标，真实像素）：JJ 大厅「单机练习」弹窗（棋圣/我方黑棋/防守已是上次选项）→「开始对弈」约 (621,1854) → 等 3 秒棋盘出来 → 点浮窗「自动」(766,2706)。测试完把自动关掉，手机停在稳定页面。
- 工具偏好：一条命令干完一串事；日志大先统计不要整份打印；中文 grep 参数在 adb shell 里会丢，拉回本地过滤。

## 边界与教训

- 开局库只能保留经 immediateLoss 审计的前缀；MoveSafety 的 300 分阈值会放行丢兵，所以开局库/缓存/预判结果都要另有质量审计。
- 搜索判停、安全审查、动效闸门、稳定性门槛都是真机坏帧踩出来的，不要为速度一刀切删除；任何降质都要有真机证据和可回滚开关。
- 单局数据不能宣称普遍提速或棋力提升；比较必须同口径并说明对手/棋局差异（本轮 36 手 vs 上局 123 手，预判命中占比 61% vs 69%）。
- 0.3.79 多实例共识、未经验证的浅层早收不要回潮。
- 深度旋钮是全局的：MIN_DEPTH 15 意味着残局/杀棋局面也先搜到 d15 才判停；杀棋证明门槛（2|N|−1 层 + 连续 2 层）不受影响。
