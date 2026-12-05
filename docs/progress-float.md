# 悬浮窗 + 自主下棋 · 进度（2026-12-05）

目标：JJ 象棋之上常驻可拖动浮窗，实时显示着法+理由；**能自主下棋**（能自主下棋就意味着也能随时读盘给提示）；启动 ≤2 次点击；UI 统一深色可读。

## 一、能力现状

| 能力 | 状态 | 证据 |
|---|---|---|
| 浮窗常驻、可拖动、松手吸边、位置记忆 | ✅ | `dumpsys` 里 mAttrs 随拖动变化，重启后仍在原位 |
| 点一下收起/展开正文 | ✅ | 位移 <6dp 视为点击 |
| 不依赖无障碍显示浮窗 | ✅ | 纯 `TYPE_APPLICATION_OVERLAY` |
| 深色 UI + 去手写体 | ✅ | 显式 `FontFamily(Font(R.font.xq_sans))`（等线），#0F1115/#171A21/#FFD54F/#E8EAED |
| 浮窗三按钮 读屏/求招/自动 | ✅ | 跨应用可用，直连 `AppCore.gc` / `AutoDriver` |
| 自动点掉 ColorOS「保持开启」提示 | ✅ | 先 `dispatchGesture` 点节点中心，`performAction` 只兜底；另有 700ms 轮询 |
| 无障碍抓屏读盘（免 MediaProjection 授权） | ✅ | 每帧 1.4–2 秒，读屏/落子前自动隐藏浮窗 |
| 识别 JJ 棋盘 | ✅ | `logs/v36.png` 读出 `RNBAKABNR/9/4C2C1/…`，与人工核对完全一致 |
| 引擎 | ✅ | Pikafish（NNUE）接管，`d14–d22`，0.8 秒思考；失败退回自研引擎 |
| **自主下棋** | ✅ | 真机连续下满整局并赢下「业余1~3」，单局出招 149 次无人工干预 |
| 结算→再来一局 | ⚠️ 半成品 | 按颜色找绿色胶囊，未完整跑通一轮 |

## 二、自动下棋循环（`AutoDriver`）

```
前台守卫(只要不是我们自己的界面就继续)
  → 无障碍截图 → BoardVision 识别 → FEN
  → 帅/将在下面的一方就是我方（JJ 永远把玩家放下方）
  → Pikafish 算 800ms → ucci 着法
  → 用识别出的网格把「起点」「落点」两下点到棋盘上（点击前隐藏浮窗，防误触）
  → 等 1.7 秒复查：盘面 == 自己走一遍算出的 FEN → 走成，等对手
                    盘面 == 走前        → 没点中，重试（前 3 次快，之后放慢）
                    其它                → 对手已应招，继续下一轮
```

自愈机制（每条都是踩坑换来的）：

1. **`gen` 代号**：start/stop 只递增代号，旧延时任务作废；不用 `removeCallbacksAndMessages(null)`（会误删别的模块的回调）。
2. **心跳 + 看门狗**：每 3 秒一条「心跳」日志（写 `xq.log`）；「思考中」超 25 秒跳过本轮；30 秒无进展重新拉起循环；读屏卡 >12 秒强制释放并恢复浮窗。
3. **前台服务 `KeepAliveService`**：不加这个，ColorOS 在 JJ 前台时会把整进程冻结（`isPendingFreeze=true`，连超时计时器都不执行）。
4. **抓屏三件套**：`takeScreenshot` 丢到独立线程发（binder 调用会永久阻塞）、未回调请求数 >2 直接跳帧、9 秒超时兜底。

## 三、已经踩平的坑（按代价排序）

| 坑 | 症状 | 根因 | 处置 |
|---|---|---|---|
| **识别耗时爆炸** | 跑一阵就「抓屏超时」，之后每帧都超时，循环静默停摆 | `BoardVision.read` 的 dy 兜底扫 100..146 全区间，每档跑一遍完整 scan（90 格 × 32 模板 × 48×48），残局里 broken 条件常成立 → 一次 read 几十秒；上层 9 秒超时后重发，单线程识别队列越堆越长 | 只扫估计行距 ±12，加 2.5 秒硬预算 |
| ColorOS 冻结进程 | 日志断在半路、浮窗一直隐藏、CPU 全 0 | 进程被 `isPendingFreeze` 冻结 | 前台服务常驻 |
| 主线程读窗口树 | 点一下就卡死 | `rootInActiveWindow` 是同步 binder，JJ 是 Unity 大进程 | 点击全丢后台线程，事件只更新缓存包名 |
| 浮窗被自己点掉 | 走完一步后循环静默消失 | 浮窗盖在棋盘右上角，落子点击打在「自动」按钮上 | 落子两下前先隐藏浮窗 |
| FEN 缺「轮到谁走」 | Pikafish 起手就退出 | UCI 引擎解析残缺 FEN 直接 abort | 补成 `… w - - 0 1` |
| Pikafish 起不来 | `error=13 Permission denied` | Android 10+ 禁止 exec 私有目录 | 放 `jniLibs/arm64-v8a/libpikafish.so` + `extractNativeLibs=true` |
| 底线约束 | 红炮坐黑底线被读成车 | 早前为修「底线不可能是兵/炮」加的强制重判 | 删除（红炮坐底线是常见走法） |
| 光晕染色 | 黑车被读成红车 | 棋子外圈暖色光晕把 R−B 拉高 | `redness()` 只取内圈 62%、只统计暗像素 |
| lastFen 基准错 | 走完一步后永久卡死 | 把复查读到的盘面当基准，而 JJ 1.7 秒内就应招 | 用「自己走一遍算出的 FEN」当预期值，三态判定 |
| 我方判定错 | 连点 5 次非法着法 | 按 rank 9/8/7 子数判我方，残局红线已空 | 改看帅/将位置 |

## 四、还差什么（下午的活）

1. **识别容错**：没有置信度投票，单格读错就照错下；对手走了但没识别出来会漏一轮。方向：连续两帧一致才落子、`lowConfidence` 触发重读。
2. **结算闭环**：胜负只判「将死 / 无子可动」，长将、和棋、认输、超时判负都没处理；「再来一局」的颜色定位没跑通一轮。
3. **节奏与步时**：`thinkMs` 固定 800ms，没按 JJ 读秒调整；抓屏偶尔 5 秒才回，慢帧可能被判超时。
4. **断线恢复**：进程被杀后「自动」状态不持久化，要手动再点。
5. **只覆盖单机练习**：棋力评测的「普通场」点了没反应（原因未查），联机模式没试。
6. **工程收尾**：`xq.log` 调试日志太吵、没 git 提交。

## 五、怎么跑

```bash
cd /e/system/Desktop/xiangqi-assist
export GRADLE_USER_HOME=E:\system\Desktop\xiangqi-assist\.gradlehome
MSYS_NO_PATHCONV=1 cmd.exe /c "dl\g\gradle-8.9\bin\gradle.bat --no-daemon :app:assembleRelease --console=plain"

adb install -r app/build/outputs/apk/release/app-release.apk
adb shell settings put secure enabled_accessibility_services com.xq.assist/com.xq.assist.AutoTapService
adb shell settings put secure accessibility_enabled 1
adb shell am start -n com.xq.assist/.MainActivity
```

设备日志：`adb shell cat /sdcard/Android/data/com.xq.assist/files/xq.log`

JJ 坐标（1240×2772）：大厅→象棋 (351,2243)；象棋→更多玩法 (617,1957)（`input tap` 常无效，用 `input swipe x y x y 150`）；更多玩法→人机对战 (677,1971)；单机练习「业余1~3」圆圈 (229,951)；开始对弈 (640,1791)；浮窗 读屏/求招/自动 (596,470)/(826,470)/(1059,470)。
