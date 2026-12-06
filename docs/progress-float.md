# 悬浮窗 + 自主下棋 · 进度（2026-12-05）

目标：JJ 象棋之上常驻可拖动浮窗，实时显示着法+理由；**能自主下棋**（能自主下棋就意味着也能随时读盘给提示）；启动 ≤2 次点击；UI 统一深色可读。

## 一、能力现状

| 能力 | 状态 | 证据 |
|---|---|---|
| 浮窗常驻、可拖动、松手吸边、位置记忆 | ✅ | `dumpsys` 里 mAttrs 随拖动变化，重启后仍在原位 |
| 展开/收缩 + 正文可上下滑 | ✅ | 标题行右侧「收起/展开」按钮，点标题也行；正文放进 `MaxScrollView`（上限 150dp）内部滚动，支招主变 10 步也看得全 |
| 不依赖无障碍显示浮窗 | ✅ | 纯 `TYPE_APPLICATION_OVERLAY` |
| 深色 UI + 去手写体 | ✅ | 显式 `FontFamily(Font(R.font.xq_sans))`（等线），#0F1115/#171A21/#FFD54F/#E8EAED |
| 浮窗三按钮 读屏/求招/自动 | ✅ | 跨应用可用，直连 `AppCore.gc` / `AutoDriver` |
| 自动点掉 ColorOS「保持开启」提示 | ✅ | 先 `dispatchGesture` 点节点中心，`performAction` 只兜底；另有 700ms 轮询 |
| 无障碍抓屏读盘（免 MediaProjection 授权） | ✅ | 每帧 1.4–2 秒，读屏/落子前自动隐藏浮窗 |
| 识别 JJ 棋盘 | ✅ | `logs/v36.png` 读出 `RNBAKABNR/9/4C2C1/…`，与人工核对完全一致 |
| 引擎 | ✅ | Pikafish（NNUE）接管，`d14–d22`，0.8 秒思考；失败退回自研引擎 |
| **自主下棋** | ✅ | 真机连续下满整局并赢下「业余1~3」，单局出招 149 次无人工干预 |
| 结算→再来一局 | ⛔ 已改为「一局一停」 | 本局结束自动停，下一局由用户自己开（2026-12-05 需求变更） |
| 支招（求招） | ✅ | 一键：无障碍读盘 → FEN → Pikafish → 浮窗显示着法/评分/主变，不点棋盘 |
| 浮窗不再闪 | ✅ | 只在不挡棋盘时**完全不藏**：9 分钟 65 手，`浮窗可见=false` 出现 0 次 |
| 不被 ColorOS 冻结 | ✅ | 前台服务 + 静音循环播放 + MediaSession，`cgroup.freeze` 连续 20 分钟保持 0 |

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
3. **前台服务 `KeepAliveService`**：不加这个，ColorOS 在 JJ 前台时会把整进程冻结（`isPendingFreeze=true`，连超时计时器都不执行）。**光有前台服务还不够**：实测 13:07 日志整段消失，`/sys/fs/cgroup/apps/uid_10171/cgroup.freeze` 读到 `1`（cgroup v2 冻结，属主 system，应用自己改不了），是 `NativeFreezeManager.freezeForAppSwitchScene` 干的。最终解法是在服务里放一段**无声 wav 循环 + STATE_PLAYING 的 MediaSession**——ColorOS 的冻结白名单里有「正在播放媒体的应用」，从此 `cgroup.freeze` 一直是 0。
4. **浮窗不闪**：`FloatHost.pause()` 先比浮窗矩形和 `boardRect`（每次识别成功后记下的棋盘范围），不相交就**根本不藏**；相交则第一次自动挪到屏幕底部，之后也就不相交了。默认位置直接贴底。之前是每读一帧都 `INVISIBLE` 一下，肉眼就是闪。
5. **抓屏三件套**：`takeScreenshot` 丢到独立线程发（binder 调用会永久阻塞）、未回调请求数 >2 直接跳帧、9 秒超时兜底。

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

1. **识别容错**：没有置信度投票，单格读错就照错下；对手走了但没识别出来会漏一轮。方向：连续两帧一致才落子、`lowConfidence` 触发重读。目前只做了「子力数量体检」兜底（见下）。
2. **结算判定**：胜负判「将死 / 无子可动」+「连续没进展 → 截图找绿色再来一局」三条路，命中任一条就 `finishGame()` 停自动（2026-12-05 需求变更：不再自动续局）。**输局那版结算页布局还没验**（赢局已验证两次）；长将、和棋、认输、超时仍靠兜底那条。
3. **引擎偶发静默退出**：已确认根因是**识别读出非法盘面**（实测读到 3 个黑士，FEN 片段 `3a2aa1`；logcat 里 Pikafish 收到 `4ka2r/5p1R1/6c1b/…` 后打一行空行就 exit）→ Pikafish 收到就退出。现在 `plausible()` 会先查子力数量（双方各 1 将、士/象/车/炮各 ≤4、兵 ≤10），再用 `Position` 查「轮到我们走但对方被将军」，任一不过就重读，不再喂给引擎。
4. **节奏与步时**：`thinkMs` 固定 800ms，没按 JJ 读秒调整；抓屏偶尔 5 秒才回，慢帧可能被判超时。
5. **断线恢复**：进程被杀后「自动」状态不持久化，要手动再点。
6. **只覆盖单机练习**：棋力评测的「普通场」点了没反应（原因未查），联机模式没试。
7. **工程收尾**：`xq.log` 调试日志太吵（Watchdog 每 3 秒一行）、没 git 提交。

## 四之二、结算页死循环（2026-12-05 下午修掉）

症状：赢下一局后停在结算页，日志里同一手反复「出招 e4d6（自研 d2）」，十几分钟不动。

三个叠加原因：

1. 结算页**仍画着完整棋盘，双方将帅都在** → 「缺帅」那条拦截不成立；
2. 识别在结算页上读出**非法子力**（3 个黑士）→ Pikafish 每次收到就退出，于是每手都退化成自研引擎；
3. 每帧识别噪声让 `fen != before` 成立，被当成「对手已应招」→ 同一手无限重来。

现在的处理（`AutoDriver.kt`）：

- `plausible(fen)`：子力数量不合理、或「轮到我们走而对方被将军」→ 重读，连续 6 次就转 `checkSettlementOrStop(hardStop=false)`；
- `stillCount` + `fenDiff()`：每帧比较盘面字符差，差 ≥4 视为真有进展；连续 8 帧几乎没变才调 `checkSettlementOrStop()`。（第一版用 `noProgress` 在「对手已应招」分支也加一，正常对局 6 手就误停，已删）
- `checkSettlementOrStop()`：截一帧找绿色「再来一局」，**找到就开下一局，找不到才停**；
- 原来「盘面连续不可信 → 直接 stop()」的两处也改成走 `checkSettlementOrStop()`；
- 「同一手连续没生效」阈值 6 → 3。

实测（14:40）：结算页上 6 次重读后打出「本局结束，找「再来一局」（第 1 次）」→ 点中绿色胶囊 → 新局开局（FEN `rnbakabnr/…`）→ 思考中 → Pikafish 正常接手。

另修一个隐蔽的开关 bug：主界面「自动」按钮原来只调 `AutoPlayer.toggle`，界面显示「已开启自动落子」但**循环根本没跑**（只有浮窗上那颗按钮会真的启停 `AutoDriver`）。现在两个按钮都调 `AutoDriver.toggle(ctx)`。

## 四之三、网格定位在残局盘面上跑偏（2026-12-05 下午修掉）

症状：中盘之后每帧都「盘面不合理（子力数量不对）」，日志里的 FEN 只剩十来个子。

定位过程：把 `logs/wl.png`（当时的真机截图）丢给桌面识别器（`java -cp "pc/build/libs/pc.jar;engine/build/libs/engine.jar;<kotlin-stdlib>" xq.pc.VisionMainKt logs/wl.png app/src/main/assets/tpl/pieces.bin`），复现出同样的垃圾 FEN，并且打出 `网格 x0=217 dx=118.3 y0=798 dy=130.2` —— 而画面上棋盘实际是 x≈85 起、格宽≈134。**网格整体右移一格、格宽少 12%**，于是 90 格里只认出 20 个。

根因：`BoardVision.locate()` 靠「比局部均值亮」的投影峰找线。开局 32 个棋子整齐排列时，峰正好落在棋子上，网格碰巧是对的；棋子一散开，峰跟着棋子跑，网格就偏。之前那局能连下 149 手，是因为定位恰好没偏。

修法（粘性网格）：

- `BoardVision.read(argb, w, h, tpl, hint: IntArray?)`：`hint` 是上一帧成功时的 `xs[9]+ys[10]`（19 个数）。有 hint 就先用它扫一遍，只认出 <12 个子才退回 `locate()` 重来。
- `AutoReader.stickyGrid`：`@Volatile var stickyGrid: IntArray?`，读屏时直接传给 `BoardVision.read`。
- `AutoDriver`：每帧 `plausible()` 通过后写 `AutoReader.stickyGrid = shot.grid.xs + shot.grid.ys`。

效果：同一块棋盘只要读对过一帧，后面就一直用这个网格；实测重开一局后第一帧读到完整初始盘面，之后连续 20 秒都是完整 FEN、正常出招。

## 四之四、结算页的绿按钮被浮窗挡住（2026-12-05 下午修掉）

症状：结算页上 `checkSettlementOrStop` 一直打「绿按钮 没找到」，每 1.2 秒重试，永远开不了下一局。

定位：截图尺寸正常（1240×2772），于是往 `findGreenButton` 里加 `绿采样 n=… 跨度=…`，得到 **n=400 跨度=90**（阈值 n≥300、跨度≥150）——只有 90px 宽的一条绿边可见。绿色胶囊实际横跨 x≈240..580，浮窗从 x=435 起，正好盖住右半边；同一张图在浮窗没盖住时是 n=1856、跨度 522。

修法（`AutoDriver.checkSettlementOrStop`）：

1. 截图前 `FloatHost.forceHide()`（新增 `forceHide/forceShow`，直接改浮窗 visibility）；
2. **延迟 250ms 再截**——立刻截会拍到还没合成完的浮窗，实测无效；
3. 阈值放宽到 `n ≥ 150 且跨度 ≥ 60`，够覆盖「只剩一条边」的情况；
4. 保留 `绿采样` 日志，下次再出问题一眼看出是被挡还是真没有。

实测（15:39）：结算页 → 「本局结束，找「再来一局」（第 1 次）」→ 自动开新局 → `出招 b2e2（Pikafish d17）` → `出招 e2e6（Pikafish d15）`。

## 四之五、一局一停 + 支招（2026-12-05 16:00 改）

需求（用户原话）：「第一，象棋助手自动下棋以一局为完整周期，象棋助手不需要自动开启新的对局，由用户自己开启，第二，把支招功能一并做出来」。

**一局一停**：`AutoDriver` 里原本有 4 处调 `rematch()`（自动点「再来一局」或「返回键 + 开始对弈」），全部改成 `finishGame()`：

```kotlin
private fun finishGame() {
    LogFile.w(TAG, "本局结束，停止自动（下一局由用户自己开）")
    stop()                                  // 停循环、关自动、停 KeepAliveService
    status("本局结束，已停自动。自己开下一局后再点「自动」")
    HintBus.plain("本局结束，已停自动")      // 浮窗正文直接显示这句
}
```

触发它的四条路：① 连续 4 次读不到完整棋盘（缺帅/将）；② 我方无合法着法且判定被将死/无子可动；③ 连续没进展且截图里找到绿色「再来一局」；④ 同一手连续 3 次没生效。`rematch()` 函数本身留着（现在没人调），要恢复「自动续局」改回去即可。

另外 `finishGame()` 会顺手 `FloatHost.moveToTop()`：结算页的「再来一局」在屏幕中下部（实测绿胶囊中心 y≈2399），浮窗停在那儿正好压住它，一局打完就把面板挪到屏幕上方（y≈110dp），用户自己点。

**支招**（新文件 `app/src/main/java/com/xq/assist/Adviser.kt`）：浮窗「求招」按钮原来只算应用内那盘棋（`gc.compute`），真机上根本没装局面，等于没用。现在一次点击跑完整链路：

```
Adviser.ask(ctx)
  → 无障碍截一帧（AutoReader.readOnce，隐藏浮窗只在挡棋盘时才做）
  → BoardVision 识别出 FEN
  → AutoDriver.plausibleFen(fen) 体检（子力数量 + 合法性），不过就提示「再点一次」
  → 判我方（帅/将位置更靠下的那方，JJ 固定玩家在下）
  → gc.loadFen + gc.compute → Pikafish → HintBus.publish → 浮窗正文
```

**不点棋盘**，纯建议；自动正在跑时点求招会提示先关自动（避免抢循环的读盘通道）。

浮窗正文同时改了两处观感：`HintBus.publish` 里把和 `scoreText` 重复的那条理由去掉（原来「我方领先 7.1 分」会印两遍），正文 `maxLines` 8 → 4，免得展开后把棋盘下半截盖住。

实测（16:00）：`Adviser 读到盘面 3r1kbr1/4a4/R2ab1n2/p1p1p1pcp/1N7/6P2/2P1P3P/4C1N1C/9/2BAKABR1 低置信=0` → 浮窗显示「马八退六 (b5d4) / 我方领先 7.1 分（明显优势）/ · 主变：红 马八退六 → 黑 卒7进1 → 红 兵三进一 →…」。

## 四之六、浮窗可展开收缩 + 正文可滚动 + 模板按本机重制（2026-12-05 16:30）

**需求**：「把悬浮窗做成可展开和收缩的形式；支招的提示内部做成可上下滑动，这样就能看到完整的提示」。

`FloatPanel.kt` 的改法：
- 标题行改成 `LinearLayout`：左边「象棋助手」（weight=1），右边一个「收起/展开」小字按钮；点标题和点按钮等价，都走 `setCollapsed()`。
- 正文从裸 `TextView` 换成 `MaxScrollView`（`onMeasure` 里超限就 `setMeasuredDimension(measuredWidth, maxH)`，上限 `dp(150)` ≈ 12 行），超出部分内部滚动。
- **拖动手柄从整张卡片挪到标题行**：原来 `card.setOnTouchListener` 会吃掉正文区域的滑动，正文就没法滚了。现在正文区域专供滑动，标题行负责拖。
- 收起状态持久化到 prefs 键 `collapsed`；「读屏」「求招」按下时先 `expand()`，免得收起状态下按了没反应。
- 新提示到达时 `scroller.scrollTo(0, 0)` 回到顶部。

**主变放长**：`engine/src/main/kotlin/xq/Reason.kt` 里 `pvCn` 上限 6 → 10，绝杀局面能看到完整杀法链（实测一条 8 步主变全显示）。

**顺手修掉的识别 bug（重要）**：开局「求招」连续两次报「盘面没读准」，日志是 `RNBAKABNK` —— 右下角红俥被判成「帅」，score 只有 0.302。原因：`pieces.bin` 里的 R 模板和 JJ 这版字体（繁体「俥」带亻旁）对不上。用 `tools/MakeTpl.java` 拿 `logs/z7.png`（开局完整局面）+ 网格 `x0=81 dx=134.5 y0=790 dy=129.8` 重制了 32 个模板（原件备份 `pieces.bin.bak`），复测同一格 score 1.000，旧截图也仍能读。

**验证**：`logs/z3.png`（收起后只剩标题+按钮）、`logs/z15.png`（展开，8 步主变，底部「对方暂时没有直接威胁」被裁 → 可滚）、`logs/z11.png`→`logs/z12.png`（22 行测试文本上滑后从「第1行」滚到「第4行」，同时 `mAttrs` 的 y 前后都是 1964，说明是正文在滚、面板没被拖走）。自动跑 100 秒：出招 19 次、`盘面不合理` 1 次、引擎退出 0 次。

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

JJ 坐标（1240×2772，全部真机实测）：

| 目标 | 坐标 | 备注 |
|---|---|---|
| 大厅「象棋」 | (346,2298) | `input tap` 有效 |
| 「更多玩法」 | (497,2002) | 必须 `input swipe x y x y 150`，`tap` 无效 |
| 「人机对战」 | (677,1862) | |
| 单机练习「开始对弈」 | **(617,1869)** | 按预览图算成 (1708,1851) 会连点无效 |
| 结算「再来一局」 | (623,2401) 附近 | 不同结果上下差 80px，必须按颜色找绿胶囊，不能写死；浮窗会压住它，截图前必须先 `forceHide` 并等 250ms |
| 浮窗按钮 | 随面板走 | 贴底且正文 2 行时：读屏 (610,2365)、求招 (870,2365)、自动 (1149,2365)。面板换位置就整体平移，**别用 mAttrs 的 y 猜**（它比实际绘制位置小 139–185px）；实在不确定就跑 `java work/gb/Btn.java <截图>`，它按琥珀色描边打印按钮行的 y 和 x 范围 |

结算页对注入点击**完全不响应**（tap / 150ms swipe 各两次都没反应），但 `input keyevent BACK` 一定能把结算关掉回到「单机练习」——所以 `rematch()` 第 2 次以后走「返回键 → 找黄底开始对弈 → 点」。找按钮用 `findStartButton()`（黄色 r>190,g>140,b<130,r−b>70），找不到会再等 1.5 秒重抓一次。

## 2026-12-05 真人对战识别错的两个根因

用户反馈「经常识别棋盘出现错误，特别是跟真人对战」。真机复现 + 日志定位到两个独立 bug，都已修。

### 1. 棋盘倒置（致命，执黑时必然发生）

轮到执黑时 JJ 把棋盘转 180°（红在上、黑在下），而 `BoardVision.read()` 永远按「第 0 行 = 黑方底线」拼 FEN，整盘倒置。红相/仕被写到对方阵地，Pikafish 收到非法局面**直接退出进程**（logcat 里没有任何报错，只有 UCI banner 后面一行「进程退出」），实测 17:53 连退 5 次、一步没算出来。

修法（`BoardVision.kt` + `AutoPlayer.kt`）：
- `Grid` 加 `flipped` 标志和 `xOf(file) / yOf(rank)`；
- `read()` 末尾找红帅：`cells.firstOrNull { it.piece == 'K' }` 的 rank < 5 就说明整盘是倒的，把所有 cell 的 file/rank 翻 180°、重建 board、`Grid(..., flipped = true)`；
- 落点统一走 `grid.xOf() / grid.yOf()`。

### 2. 上一步走的子被加光晕 → 那一格认错

JJ 会给「上一步走的子」套一圈红色光晕，圆心因此偏 20–30px。实测中心卒只认出 0.19 分、被当成車，黑方就成了 3 个車，同样会让引擎退出。

修法（都在 `BoardVision.kt`）：
- **子力上限自愈**：`read()` 末尾按「每一方每种子的数量上限」体检（K 1 / A 2 / B 2 / N 2 / R 2 / C 2 / P 5，**红黑分开算**，混算会把红兵当黑卒改掉）。超编就把那种棋子里分数最低的一格排除该棋子重认一次，最多 3 轮。排除时红黑两个写法要一起排，否则会在两边上限之间来回弹。
- **低分格放宽圆心搜索**：分数 < 0.45 的格子用 ±24 的粗偏移重试一遍（原来只给 ±3，够不到被光晕带偏的圆心）。
- 红蓝通道限幅 ±40：光晕是纯红，不加限幅会把红通道整片刷爆。

离线验证工具（不需要装机）：
```bash
gradle :pc:jar
java -cp "pc/build/libs/pc.jar;engine/build/libs/engine.jar;<kotlin-stdlib>" \
     xq.pc.VisionMainKt <截图.png> app/src/main/assets/tpl/pieces.bin
# 查某一格到底被认成什么：
java ... xq.pc.VisionMainKt <截图.png> <tpl.bin> cell 620 1553 52
```
五帧实测（含执黑倒置帧、光晕帧）全部识别正确。

### 构建环境（删库重建后）

- JDK：`C:\Program Files\Microsoft\jdk-21.0.13.21-hotspot`
- Gradle：`E:\system\Desktop\xq-tools\gradle-8.9\bin\gradle.bat`，`GRADLE_USER_HOME=E:/system/Desktop/xq-tools/gradle-home`
- SDK：`E:\system\Desktop\xq-tools\sdk`（platforms 34/35 + build-tools android-14）
- 依赖仓库：`settings.gradle.kts` 里加了阿里云镜像并排在 google() 前面，否则 dl.google.com 下载 AGP 会 Read timed out
- 签名：仓库里没有 jks，本地 `keytool -genkeypair -keystore xq-release.jks -alias xq -storepass xq2026pass -keypass xq2026pass` 生成并放到 `app/`（AGP 的 `file()` 相对 app 模块解析），签名变了所以装之前先 `adb uninstall com.xq.assist`

### 2026-12-05 第三个根因：归一化之后「我方」判错了

`BoardVision.read()` 把盘面归一成「红在下」之后，`mySide()` 还在按「帅/将在下面那一方就是我方」判断 ——
归一之后红帅**永远**在下面，于是永远判成我方执红。执黑时会去点对手的红子，JJ 拒收，连点 3 次
被 `finishGame()` 误判成「本局结束」。日志铁证：

```
AutoDriver 盘面 rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C2C4/9/RNBAKABNR 我方=红
AutoDriver 出招 e2e6（自研 d6）
AutoDriver 同一手连续 3 次没生效，多半对局已结束
```

改法（`app/src/main/java/com/xq/assist/AutoDriver.kt`）：

```kotlin
/** 翻转了就是执黑 —— 归一化时记下的 flipped 才是唯一可靠信号 */
fun sideOf(g: BoardVision.Grid?): Int = if (g != null && g.flipped) Pc.BLACK else Pc.RED
```

- `AutoDriver.kt:252`、`AutoDriver.kt:598`、`Adviser.kt:76` 三处调用点全部换成 `sideOf(shot.grid)`。
- 另外补一条：**执黑开局要先等红方走**。否则第一手就去动红子，同样会被拒。
  `step()` 里判 `mine == Pc.BLACK && lastFen.isEmpty() && 盘面 == 标准开局` → 记下 `lastFen`、显示
  「执黑，等红方先走」、继续轮询，等盘面变了再算。
- `mySide(pos)` 保留作兜底（没有网格信息时才会用到）。

### 2026-12-05 「太死板」：轮次判断改成盘面差分

前一版靠「盘面没变 = 不是我的回合」，再加一条「执黑开局先等红方」。问题：
`OPENING_FEN` 常量写错了（抄的是中炮局面 `1C2C4`，真正的开局是 `1C5C1`），
于是红方走了中炮之后盘面**恰好等于**那个错常量，永远在等。

真正稳的判据是**盘面差分**（`AutoDriver.moverOf`）：拿上一帧和这一帧逐格比，
一步棋只会让「落点」那一格从空/敌子变成走子方的子，所以按「出现」计数必然是 1:0。
- 红方出现 1 个 → 红刚走 → 轮到黑；
- 黑方出现 1 个 → 黑刚走 → 轮到红；
- 两个都出现（读错/连走）→ 返回 0，退回「盘面变了就当我走」的老逻辑。

配合 `sideOf(shot.grid)`（翻转=执黑），`turn != mine` 就等，否则算招落子。
等待期间把 `stillCount` 清零，避免被「连续 8 帧没进展 → 结算检查」的看门狗停掉。

**顺带试过但没用的方案**：JJ 的白环（上一步）确实是好信号，但同一张图上还有一圈红环
（可吃/被吃标记），两者亮度差极小 —— 实测白环 glow=0.31、红环 glow=0.48，红环反而更强；
用「红像素占比」也分不干净（真实圆心处红占比只有 0.12）。`BoardVision.glowAt` 保留作诊断，
不参与决策。

### 2026-12-05 「又识别出问题了」：plausible 把轮次问题当成品面读错

日志现场（`r1ba1ab1r/4k2R1/c5n2/p1C3p1p/4C4/9/P3P3P/N7c/9/R1BAKA3`）：
子力数量完全合法，但 `AutoDriver` 连喊 6 次「盘面不合理（子力数量不对）」→
重读到 `绿采样 n=0`（结算按钮也找不到）→「连续没进展，先停一停」→ 自动被关。

真正的原因是 `plausible(fen)` 里那条附加判断：

```kotlin
val opp = 1 - pos.side
!pos.inCheck(opp)   // 对方被将军 ⇒ 判「盘面错」
```

合法局面里当然不可能「轮到我走而对方被将军」——但那不是**盘面读错**，是**轮次**判错。
把它当坏盘面反复重读，等于用一个错判据否定一个好 FEN，最后必然卡死。

改法：
1. `plausible()` 只校验「能解析 + 子力数量不超上限」，删掉 inCheck 这一条。
2. 轮次判断之后单列一条：`pos.inCheck(1 - mine)` 为真 ⇒ **对方被将军 ⇒ 现在是对手回合**，
   状态栏显示「对方被将军，等对方应招」，`stillCount` 清零继续轮询。
3. 防死循环：只在同一 FEN 上累计，约 25 次（≈30 秒）还是「对方被将军且盘面没变」
   就判定多半是识别有误，`finishGame()` 明确停下并提示，而不是无限空转。

### 2026-12-05 Pikafish 终于能跑：仓库里少了 NNUE

日志：`Pikafish 引擎初始化异常：java.io.FileNotFoundException: pik/pikafish.nnue`。
`app/src/main/jniLibs/arm64-v8a/libpikafish.so` 在（2.4MB，`strings` 里能看到 `2026-09-06`，
典型 armv8/armv8-dotprod 双架构 Stockfish 派生），但 `.gitignore:33` 把 `app/src/main/assets/pik/`
整段排除了，权重从来没进过仓库 —— 所以一直静默退回自研引擎。

补法：从官方发布页取 `master-net/pikafish.nnue`（50,308,806 字节）

```bash
curl -L -o app/src/main/assets/pik/pikafish.nnue \
  "https://ghfast.top/https://github.com/official-pikafish/Networks/releases/download/master-net/pikafish.nnue"
```

`.nnue` 在 APK 里是 **stored（method=0）**，`AssetManager.open` 流式解包到 `filesDir/pik/` 没问题；
APK 因此从 18.8MB 涨到 **69MB**。

### 2026-12-05 编译卡 20 分钟的坑：AGP 要联网下 platform-tools

`--no-daemon :app:assembleRelease` 挂了 20 分钟不动，jstack 抓到线程停在：

```
com.android.repository.impl.manager.RemoteRepoLoaderImpl.fetchPackages
  ← DefaultSdkLoader.installSdkTool
  ← SdkHandler.ensurePlatformToolsIsInstalledWarnOnFailure
```

即 AGP 认为 SDK 里没有 platform-tools，去 Google 的 repo 下载，而国内直连超时。
`E:\system\Desktop\xq-tools\sdk\` 里当时只有 `build-tools / cmdline-tools / platforms`。
补一份进去（`cp -r D:/Tools/platform-tools sdk/platform-tools`，17MB）之后，
再用 `--offline` 编译：**1m05s 通过**。以后编译固定姿势：

```bash
export GRADLE_USER_HOME=E:/system/Desktop/xq-tools/gradle-home
export JAVA_HOME="C:/Program Files/Microsoft/jdk-21.0.13.21-hotspot"
MSYS_NO_PATHCONV=1 cmd.exe /c "E:\system\Desktop\xq-tools\gradle-8.9\bin\gradle.bat --no-daemon :app:assembleRelease --console=plain --offline"
```

### 2026-12-05 晚上：「执红时一步不走」的根因与轮次状态机

**症状**：勾了自动，日志里 `Adviser 读到盘面 ... 我方=红`、`AutoDriver` 却一直是
`等对手走（红方刚走）`，随后被 `toggle` 关掉。

**根因**：`AutoDriver` 每帧都拿 `lastFen` 重算「谁刚走过」，而 `lastFen` **只在我方落子成功后**
才更新（`verify()` 里写 `lastFen = expected`）。于是开机第一帧跟一个还没画全的旧帧相减，
差出一个红子就判「红方刚走」→ 轮到黑 → 执红时永远轮不到自己。

**修法：轮次改成状态机，只在盘面真的变了时才重算。**

- 新字段 `turnFor`（0=不知道 / `Pc.RED`=0 / `Pc.BLACK`=1）、`lastMine`、`lastFenMover`、`noEffectFlip`。
- 差分成立的条件收紧（`moverOf`）：落点新增己方子 1 个 **且** 起点消失己方子 1 个，另一色不新增、
  最多在落点少 1 个（吃子）；变化格 > 4 视为读错，返回 0。
- 差分不成立时按「轮次交替」兜底 `turnFor = 1 - turnFor`；只有 `lastFen` 非空且盘面确实变了才进入这段。
- `turnFor == 0` 且盘面等于 `OPENING_FEN`（去掉 ` w` 后缀再比）→ 红方先走。
- 我方落子成功（`verify` 里 `fen == expected`）→ `turnFor = 1 - lastMine`，并把 `noEffectFlip` 清零。
- 「点了没反应」不再直接判结束：连续 3 次无效先翻一次轮次再等（最多翻 2 次），
  否则真结算页会被误判成「还没轮到我方」而空转。
- 早退条件改成 `shot.fen == lastFen && turnFor != 0 && turnFor != sideOf(grid)`：
  盘面没变但轮到我们（点空了、刚开自动）要继续出招，不再空转。

### 2026-12-05 晚：Pikafish 一直「自研」的真相

日志只有 `Pikafish 引擎已就绪` 紧接 `进程退出`，因为 `engine/src/main/kotlin/xq/UciEngine.kt`
只记录不以 `info ` 开头的行，而引擎的致命错误恰好是 `info string ERROR: ...`（已改成
`if (!it.startsWith("info ") || it.contains("ERROR"))` 才过滤）。

把二进制 push 到 `/data/local/tmp` 手动喂 UCI 才看到：

```
info string ERROR: Network evaluation parameters compatible with the engine must be available.
info string ERROR: The network file pikafish.nnue was not loaded successfully.
```

即 **权重和引擎不是同一版**：仓库自带的 `libpikafish.so` 是 Pikafish-2026-09-06，
而从 `Networks/releases/download/master-net` 抓的 50,308,806 字节 `pikafish.nnue` 是更新版的，
版本号/哈希校验不过，引擎直接自尽。正解是下 `Pikafish-2026-09-06.7z` 官方包，
里面同一份 APK 二进制 + 配套权重（50,706,378 字节，md5 `43819bf90a990918a71897339b3b9cb9`）。
换上之后真机 `bestmove a6a5` 正常。

> `app/src/main/assets/pik/` 在 `.gitignore:33` 里，权重不进 git；换机器要重新放。

### ColorOS 悬浮窗权限：adb 给不了，只能用 UI 自动化点

`adb shell appops set com.xq.assist SYSTEM_ALERT_WINDOW allow` → `SecurityException: uid 2000
does not have android.permission.MANAGE_APP_OPS_MODES`；`pm grant` 对 targetSdk ≥ 23 的这个权限也无效。
可行姿势（2026-12-05 实测，重装后必做）：

```bash
adb shell am start -a android.settings.action.MANAGE_OVERLAY_PERMISSION -d package:com.xq.assist
adb shell uiautomator dump /sdcard/ui.xml && adb shell cat /sdcard/ui.xml   # 找「象棋助手」那行 bounds
adb shell input tap 620 1236     # 进详情页
adb shell input tap 620 1001     # 点整行（点开关本身会先变成 deny，点整行才 allow）
adb shell appops get com.xq.assist SYSTEM_ALERT_WINDOW    # 期望 allow
```

### 2026-12-05 棋力调参：真机实测的甜点是 6 线程 / 128MB / 5 秒

同一开局局面（`rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w`），
在手机上直接跑 `./pikafish`（`/data/local/tmp`，配套权重）测的：

| 线程 | 哈希 | 时间 | nps | 深度 |
| --- | --- | --- | --- | --- |
| 1 | 16MB | 800ms | 197k | d17 |
| 4 | 64MB | 3000ms | 687k | d20 |
| 4 | 128MB | 5000ms | 707k | d20 |
| 6 | 128MB | 5000ms | 795k | **d23** |
| 8 | 128MB | 5000ms | 938k | d21 |

8 线程把小核也塞满，深度反而不稳（同一局面 d21 < d23），所以 `PikafishHost` 里按核心数取
8→6、6→4、4→2。哈希 128MB 时 5 秒的 `hashfull` 只有约 170/1000，够用。
自动下棋的 `AutoDriver.thinkMs` 从 800 改成 5000；支招滑杆默认 5000、上限 15000。

### 2026-12-05 「将军」当轮次证据

差分偶尔仍会判错（对手一手吃子 + 识别噪声），所以加一条硬证据覆盖它：

- 合法局面里**非走子方不可能被将军**，因此「谁被将军，谁就是现在要走的一方」。
- `chkMine = pos.inCheck(mine)`、`chkOpp = pos.inCheck(1 - mine)`，两者恰好一真时直接
  `turnFor = 被将军的一方`（差分的结论被覆盖），并写日志
  `按将军关系纠正轮次：轮到X方（差分给的是Y）`。
- 老的「对方被将军 → 干等 25 帧 → 停自动」整段删掉——那正是把读错的盘面变成自动停摆的元凶。

### 2026-12-05 「走的都是臭棋」的真因：Pikafish 被非法盘面杀死，全程退回自研 d7

日志原文（`/sdcard/Android/data/com.xq.assist/files/xq.log`）：

```
Pikafish out: info string CRITICAL ERROR: Command `position fen 2bakab2/8r/2n1c2c1/p7p/2p2p3/...` failed.
              Reason: Unsupported position. BLACK pawn(s) on invalid positions.
Pikafish 进程退出，最后输出：bestmove ... | bestmove ...
AutoDriver 出招 f5f4（自研 d7）
```

也就是说每读错一帧，Pikafish 就**杀自己进程**，那一步只能退回自研引擎，而自研只搜到 d7 ——
臭棋不是「思考时间调坏了」，是专业引擎根本没参与。

**校验规则（`src/position.cpp`，Pikafish 用 NNUE 的 `K6H4::ValidBB` 判）**：
- 士/仕只可能在九宫 5 点；相/象只可能在 7 个田字点；
- 兵/卒：红兵在第 6 行、`A C E G I` 五条线起步，**过河前不会离开原线**；
  黑卒第 3 行同理。所以「黑卒停在 F 线（第 5 列）而还没过河」这种盘面它直接拒收。

识别把红兵认成黑卒（两边兵的字形最像）就会造出这种盘面。

**修法**（`AutoDriver.kt`）：
1. `strictIllegalFen(fen)` 按同一套规则预检，返回第一条违规原因；
2. `repaintPawn(fen)` 只修兵：把位置非法的兵换成对方的兵，合法就采用并写日志
   `盘面违规（…），兵/卒换色后合法`；
3. 修不好就 `重读`（5 次后查结算页），**绝不把非法 FEN 喂给引擎**，也就不会退回 d7；
4. `plausibleFen()` 也带上了这条，支招那边同样不会喂非法盘面。

**思考时长现在可以自己调**：浮窗按钮行多了一个「思5s」，点一下在 2s→5s→10s 之间转，
记住上次选的（`prefs` 键 `thinkMs`），应用里那根滑杆也同步同一档位。
参考量级（同一开局实测）：2s/2线程≈d18–19，5s/6线程=d23，10s≈d25 但每步等待明显变长。
JJ 的脚本/低级 AI 大概 d10–d14，d18 以上就压着打了 —— 臭棋跟时长无关。

## 2026-12-05 晚：「又走臭棋」的两个真因

### 1. Pikafish 因「非法兵位」自杀 → 全程退回自研 d7
用户一句「臭棋」背后是引擎**直接退出**，日志铁证：
`info string CRITICAL ERROR: Command position fen ... failed. Reason: Unsupported position. BLACK pawn(s) on invalid positions.` → `Pikafish 进程退出` → `出招（自研 d7）`。

Pikafish 的位置校验来自 NNUE 特征表 `src/nnue/features/k6h4.h` 的 `ValidBB`，定义见
`src/bitboard.h:63-66`：
```
constexpr Bitboard PawnBB[2] = {
    HalfBB[BLACK] | ((Rank3BB | Rank4BB) & PawnFileBB),
    HalfBB[WHITE] | ((Rank6BB | Rank5BB) & PawnFileBB)};
```
即 **黑卒只能在「过河前两行(行3/4)的偶数线」或「行5~9 任意线」**，红兵对称。识别偶尔把红兵认成黑卒、或兵落在奇线，引擎就 `PositionSetError` 后 `exit`。

修法（`app/src/main/java/com/xq/assist/AutoDriver.kt`）：出招前先 `strictIllegalFen(fen)` 预检——
士/将/象位置（含九宫）、兵位都查；只坏在兵上就 `repaintPawn()` 把该兵换色再验（红黑互认是识别层最常见的错），
能修好就用修好的盘面喂引擎，修不好就 `badCount++` 重读，**绝不把非法局面交给 Pikafish**。
支招同理：`plausibleFen = plausible && strictIllegalFen == null`。

### 2. 「思」按钮循环顺序写错：点两下从 5s 掉到 2s
第一版浮窗档位是 `<=2000→5000; <=5000→10000; else→2000`，从 5000 点两下落到 **2000ms**，还写进了 prefs，
于是每步只有 2 秒。同机同局面实测（6 线程/128MB，`/data/local/tmp/pikafish`）：

| movetime | 深度 | score |
| --- | --- | --- |
| 2000 ms | d20 | cp -30 |
| 5000 ms | d23 | cp -17 |

现在改成 5 档升序 `1500 / 3000 / 5000 / 8000 / 12000`（`AutoDriver.THINK_LEVELS`），默认 **5000ms**，
按钮直接显示 `思5s`，点一下进下一档并环绕；prefs 键换成 `thinkMs2`（旧键里存着的 2000ms 直接作废），
读回时用 `AutoDriver.snapToLevel()` 吸附到最近的档位。主界面滑杆与浮窗档位共用同一个 `thinkMs`。

### 装机后自检
- `adb install -r app/build/outputs/apk/release/app-release.apk` → `am force-stop` → `am start` → 重开无障碍（覆盖安装不会丢悬浮窗授权）。
- 主界面应显示 `思考 5000 ms`；浮窗按钮行是 `读屏 / 求招 / 思5s / 自动` 四个。
- 点 `思5s` 一次 → `思8s` 且主界面同步 `思考 8000 ms`（已实测通过）。

## 2026-12-05 22:55 开局白送一子：轮次兜底误判

- 现象：新开一局、执黑，红方一步没动，程序就先点了一手（日志开局第一手 `出招 c6c5`），白送一个兵。
- 原因：新局第一帧读到的是开局原盘，程序拿它跟**上一局残局留下的 `lastFen`** 做差，差十几格算不出谁走的，落进「差分不成立→翻转轮次」兜底分支，正好把黑方判成该走的人。
- 修法（两条独立保护）：
  1. `AutoDriver.step()` 先判开局原盘（`OPENING_FEN`）：直接把 `turnFor` 定成红方、`lastFen` 重置成开局盘面，不做差分、不翻轮次。
  2. 执黑时若本局 `applied == 0`（一次都还没走成）且没见到红方真落子（`lastFenMover != Pc.RED`），一律停在「等红方先走」。
- 顺带：档位落盘从 `apply()` 改 `commit()`（装机 `force-stop` 会吞掉异步写，导致 5s 档实际跑 3s）；目标深度档 2000/3000/4000/6000/9000 → d16/18/20/22/24；走子失败重试 300ms → 900/1500/2200/2500ms 渐进，判死 3 次放宽到 5 次。

## 2026-12-06 上午：ponder 预判 + 局面缓存 + 读屏提速 + 浮窗遮挡漏拍

提交 `407095c`。这一轮解决三件事：对手秒下时白等、2s 档反复「读屏失败重读」、以及不降质量省时间。

### 1. 读屏失败重读的真因：浮窗压在棋盘上被一起拍进去

日志里反复出现 `盘面变化无法用一步合法着法解释（第 N 次），重读`，典型一条：

```
基准 4kar1c/9/4ba2n/p3n3p/2p2N3/2P6/P3P3P/5C3/8R/2BAKAB2
读到 4kar2/9/4Na2n/p3n3p/2p2N3/2P6/P3P3P/5C3/8R/2BAKAB2
```

我方马 (4,5)→(2,4) 吃象是一步合法着法，**但同时黑炮 (0,8) 凭空消失**。而且这个错盘面连续两帧完全一致，
说明不是动画中间帧，是**持续性漏拍**——同一个位置每次都读不到。

根因在 `FloatHost.pause()`：第一次发现浮窗压着棋盘时，它只 `moveToBottom()` 挪走就 `return`，
**那一帧并没有把浮窗藏起来**，于是浮窗被一起拍进截图。挪走后的位置若仍与棋盘相交，后续才会藏。

修法：

- `pause()` 里凡是「浮窗可能压着棋盘」的情况一律先 `setHidden(true)` 再拍，挪走和隐藏同时做。
- `boardRect == null`（本局还没成功读过盘、不知道棋盘在哪）时也先藏：宁可开局多闪一次，也不拍缺子的盘面。
- 新增 `FloatHost.overlapInfo()`，读屏解释失败时把 `浮窗=Rect 棋盘=Rect 相交=true/false` 一起写进日志，
  下次一眼就能分清是**遮挡**还是**识别错**。

### 2. 对手秒下时白等到超时：轮询与稳定帧闸门都太宽

- `pollMs` 1100 → **450**。原来一轮「读屏 ~600ms + 等 1100ms」≈ 1.7 秒才看一次盘。
- 稳定帧闸门原来要求**同盘面连读两帧**才决策（260ms + 一整次读屏 ≈ 860ms）。
  现在加了「单帧放行」：只要这一帧能由上一步的**一步合法着法**解释，就直接认。
  但**只对马/相/仕/帅放行**（`quickAcceptable()`）：它们走固定格子，动画中间帧落不进任何合法格，单帧即可确定；
  车/炮/兵走直线，中途每一格都是合法落点，单帧分不清是动画还是真走，仍然要求两帧一致；吃子（同格换子）同样两帧。
- 「无法用一步合法着法解释」时的重读间隔 700ms → **220ms**（动画/残影通常几百毫秒就过去）。
- 该分支日志加了逐格差异 `差异=-c(0,8) +N(2,4)`，格式：`符号 原子 新子 (行,列)`，`-` 消失 / `+` 新增 / `~` 换子。

### 3. ponder 预判（不降质量省一整步思考）

`app/src/main/java/com/xq/assist/Ponder.kt`。我方落子确认后，趁对手思考，让引擎先搜
「对手最可能应招之后」的局面；对手真走了那步 → 结果直接用，省掉一整次思考；没走 → 丢掉，只浪费电。

- 应招取自**我们自己那次搜索主变的第二步**（引擎自己给的最优应法），不另外猜。
- `AutoDriver.play()` 用 `pv[1]` 算出 `ponderFen`（我方落子 + 对方应招后的完整 FEN），
  `verify()` 的「走成了」和「对手已应招」两支都会 `startPonder(ponderFen)`。
- 预判用时 = `thinkMs + 1200ms`、深度 = 档位深度 + 4（对手思考通常比我们长，搜深一点不亏质量）。
- `Ponder.matches()` 用 `PosCache.key(fen)` 判命中；`await()` 最多等 `thinkMs + 1200ms`。
- **只对手机本地引擎能打断**（`PikafishHost.abort()` → `UciEngine.abort()` 发 `stop`）；
  走电脑桥时打断不了，靠桥自己超时收尾，那种情况预判只当「命中就白赚」。

### 4. 局面缓存（同一局面以前搜过就直用）

`app/src/main/java/com/xq/assist/PosCache.kt`。键 = 盘面 + 走到谁；值 = `(ucci, depth, cp, mate, pv)`。
深度 ≥ 当前档位目标深度才用（`get(fen, minDepth)`），所以**零质量损失**；比当前档位浅的旧记录不覆盖深的。
落盘 `filesDir/poscache.txt`，行格式 `key|ucci|depth|cp|mate|pv`，上限 20000 条 / 2MB。
预判结果也会写进去。实战价值主要在开局前 10~15 步和重复局面，中局命中率≈0。

### 5. 引擎串行化与数据流对齐

- `PikafishHost` 新增 `ENGINE_LOCK`，`analyze()` 整体 `synchronized`——预判线程和主线程都走这里，
  避免两条命令交错写进同一个 stdin。
- `UciEngine.analyze()` 在发 `position` 之前先 `stop` + `isready` + 等 `readyok`（≤1.5s）再 `lines.clear()`。
  **这是必须的**：预判被打断后引擎会吐一个残留 `bestmove`，不做对齐的话新搜索的等待器会读到它，
  拿到的是上一次的旧着法。

### 取招三级流水（`AutoDriver` 思考线程）

```
预判命中 → 局面缓存(深度够) → 真搜(结果写回缓存)
```
`src` 标签分别是 `预判命中 dN` / `局面缓存 dN` / `Pikafish dN`，日志和浮窗状态栏都能看到。

### 装机后自检
- `adb install -r ...apk` → `am force-stop` → `am start` → 重开无障碍。
- 开一局，日志里应能看到 `预判启动 fen=... 用时上限3200ms 深度上限20`；
  对手走了预判那步时下一步的 `出招` 标签是 `预判命中 dN`，且**没有** `引擎意见` 那一行。
- 若再出现「读屏失败重读」，看日志里的 `差异=` 和 `浮窗=... 棋盘=... 相交=`：
  相交=true 是遮挡（浮窗位置问题），相交=false 而差异只有一两格是识别层（模板/阈值）问题。

---

## 2026-12-06 中午：预判命中率与识别错的第二轮优化

### 上一版实测基线（一整局 33 手）

| 指标 | 上一版 | 再上一版 |
| --- | --- | --- |
| 预判命中 | 9 / 32 = **27%** | — |
| 「无法用一步合法着法解释」 | 11 | 30 |
| 读屏超时 | 0 | 2 |
| 放弃旧基准重新对齐 | 1 | 5 |
| 出招前复查发现盘面已变 | 1 | 23 |

命中时每步 **0.88s**（0.80~0.95），真搜每步 **1.99s**（中位 1.80），每次命中省 1.1s、全局省约 9.9s。
局面缓存命中 0 次（刚装，缓存为空）。

> 统计口径提醒：同一手会打两行日志（浮窗状态栏 `出招 X（预判命中 dN）` + 详细行
> `出招 a7b9 = X（预判命中 dN）`）。用 `grep -c 预判命中` 会翻倍，必须用
> `出招 [a-i][0-9][a-i][0-9] = ` 这种详细行统计步数。

剩下 11 次重读的模式已定位：**对手走子动画期间，紧挨着移动棋子的那一格被读成红车**
（`差异=~CR(6,4)`、`~CR(6,3)`、`~CR(6,7)`）。10 次被「一步合法着法」校验当场挡掉、重读一次即对；
1 次连续 5 帧解释不了触发重新对齐（`差异=+.n(6,6) -n.(7,8) +.B(9,6)`，是旧盘面漏读了一个相），
重新对齐后正确——下一手 `卒4进1` 走成验证了。全程 `浮窗=[589,2206][1240,2571] 棋盘=[41,749][1198,1998] 相交=false`，
确认不是遮挡。

### 1. MultiPV 双候选预判 + 深度闸门

原来只预判主变里的那一步应招，命中率 27%。现在对「我方落子后的局面」跑 `MultiPV 2`，
拿对手最可能的两种应招各预判一半时间，预期命中率 40~50%。

- `UciEngine`：`analyze(fen, depth, ms)` 改为 `search(fen, depth, ms, 1).firstOrNull()`；
  新增 `fun search(fen, depth, movetimeMs, multiPv: Int = 1): List<Info>`，
  用 `HashMap<Int,String>` 按 info 行里的 `multipv N` 分桶存最后一条带 ` pv ` 的行；
  `multiPv` 变了才发 `setoption name MultiPV value N`，发完再 `isready` 对齐一次。
- `PikafishHost.analyzeMulti(ctx, fen, ms, depth, multiPv)`：走 `synchronized(ENGINE_LOCK) { e.search(...) }`，不走电脑桥。
- `Ponder` 整体重写：候选从「一个 token」改成 `Set<String>` + `HashMap<key, Info>`；
  `start(ctx, afterMyMove, knownReply, ms, depth, twoCandidates)`——
  `knownReply`（我们自己主变的第二步）直接入列；`twoCandidates` 时先用 `ms*30/100` 跑一次 MultiPV 2 补第二个应招；
  候选局面各搜 `ms*35/100`，只有一个候选时给全部 `ms`。
  `await(fen, ms)` 改成**有该局面的结果就立刻返回**，不等别的候选搜完（否则对手走候选 1 还要等候选 2）。
- **深度闸门（保质量的关键）**：分摊后每次搜索变浅（3.2s → 约 1.1s，d20 → 约 d17）。
  `AutoDriver` 取招处改成 `if (p != null && p.depth >= wantDepth)` 才采用，
  否则打日志 `预判命中但深度 X 不够本档目标 Y，照常真搜` 并照常真搜。
- 双候选只在 `thinkMs <= 4000L` 时开：高档位（9s 档目标深度 24）分摊后必然掉到目标以下，开了也白开。

### 2. 同色换子直接修（省一次重读）

象棋里棋子不会变类型，所以「同一格、同色、但类型变了」100% 是识别错，按旧值还原即可，
省掉一次约 0.8s 的重读（本局 11 次里有 8 次属这种）。

- 新增 `cellDiff(a, b): Int`——**按格子数算，不是按字符数**（FEN 里空格是数字，
  字符差会把 `9` 和 `1` 算成一样）。
- 新增 `repairTypeSwap(prevFen, curFen): String?`：`x[i] != ' ' && y[i] != ' ' && x[i].isUpperCase() == y[i].isUpperCase()`
  的格按 prev 还原；`cellDiff in 1..6` 才动手。
- 新增 `boardToFen(b: CharArray, tail: String)`：90 格写回 FEN，tail 空则不补尾巴（与读屏 FEN 同格式）。
- 应用点两处：`step()` 的读屏回调里（修向 `lastFen`，在 `shotFail = 0` 之后）；
  `verify()` 比较 `fen == expected` 之前（修向 `expected`）。
  对手落子的目标格是「空→子」或「我方子→对方子」，都不会被误修。
- **安全性论证**：同色 = 同一方的子，同方子不会被对方吃掉、也不会两子叠在一格 ⇒ 同色换子必是误读。
  唯一危险是 prev 本身把空格读成了子，修完会剩一个「凭空消失」，被后面
  「一步合法着法解释不了就重读」的闸门挡掉。

### 3. 棋谱来源（已找到，待写导入器）

- [zhengguozi/chess_book](https://github.com/zhengguozi/chess_book)：12,405 个 `.XQF`（象棋演播室二进制），
  已 shallow clone 到 `E:\system\Desktop\xq-tools\booksrc\zgz`。分布：`残局`6805、`布局`1674、`比赛对局`1582、
  `大师专集`1475、`全局`592、`实战中局夺子取胜技巧150局`150、`近代国手名局`95、`未分类`21、`让子局`11。
  仓库自带 `a.py`（依赖 `pip install cchess`）和 `XQStudio.exe`；README 提到部分文件 `no first move`。
  XQF 头部有 XOR 混淆（实测 `58 51 12 aa …`，偏移 0x50 起是未混淆的 GBK 棋手名），
  要么装 `cchess` 用现成解析，要么自己按规范解 XOR。
- [CGLemon/chinese-chess-PGN](https://github.com/CGLemon/chinese-chess-PGN)：仓库只有 README，
  棋谱本体在 Google Drive（世界象棋联合会 41,743 盘 + 东萍 99,813 盘，纯 ICCS 格式 PGN），
  样例 `1. C3-C4 C9-E7`，头部带 `[FEN "…"]` 与 `[Format "ICCS"]`。
- 不用：[Yvonne761/Chinese-Chess-Practical-Dataset](https://github.com/Yvonne761/Chinese-Chess-Practical-Dataset)（CCPD，58k+）、
  [Kaggle onlinexiangqi](https://www.kaggle.com/datasets/boyofans/onlinexiangqi)（playOK 闪电战，业余质量，不适合当开局库）。

两条用法：① **棋谱直接当开局库**（零引擎时间，只在开局前 10~15 步有效；门槛：同一局面 ≥3 局且该着法占比 ≥25%，
`depth` 填 99 让它永远够用）；② **棋谱局面离线预热**（更划算：把棋谱局面批量丢给电脑版 Pikafish
搜到 24~30 层，写 `poscache.txt` 推到手机 `/sdcard/Android/data/com.xq.assist/files/poscache.txt`，
命中即落子、零等待、深度远高于手机 16 层 ⇒ 零质量损失还变强）。
解析用「枚举合法着法、比对中文记谱字符串」，比手写解析器稳，前/后歧义自动对上。

## 2026-12-06 下午：棋谱 → 开局库（已做完，已装机验证）

### 1. 流水线

```
booksrc/zgz/**/*.XQF
   └─ tools/extract_xqf.py   （Python + cchess）
        → book_plies.tsv     每行一个 ply：branchId \t fileId \t board \t side \t move
   └─ tools/BookTool.java    （用本项目自己的 xq.Position / xq.Notation）
        → tools/poscache-book.txt   每行 key|ucci|depth|cp|mate|pv
   └─ adb push → /sdcard/Android/data/com.xq.assist/files/poscache.txt
```

跑法：

```bash
# 1) 装解析库（一次性）
PY="C:/Users/11977/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/python/python.exe"
"$PY" -m pip install --target E:/system/Desktop/xq-tools/pylib cchess

# 2) 抽棋谱（约 13 分钟，8557 个文件）
PYTHONIOENCODING=utf-8 "$PY" -u tools/extract_xqf.py

# 3) 生成开局库（约 1 分钟）
KS="E:/system/Desktop/xq-tools/gradle-home/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.0.21/618b539767b4899b4660a83006e052b63f1db551/kotlin-stdlib-2.0.21.jar"
javac -encoding UTF-8 -cp "engine/build/libs/engine.jar;$KS" -d tools/out tools/BookTool.java
java -Dstdout.encoding=UTF-8 -Xmx2g -cp "tools/out;engine/build/libs/engine.jar;$KS" \
     BookTool book_plies.tsv tools/poscache-book.txt 3 0.25 20000

# 4) 推手机（app 必须先跑过一次，目录才存在）
adb push tools/poscache-book.txt /sdcard/Android/data/com.xq.assist/files/poscache.txt
```

### 2. 实际跑出来的数

- 8557 个 XQF，其中 **5112 个初始局面是标准开局**（残局/让子局/中局谱 3442 个被过滤掉），0 个解析报错。
- `dump_fen_iccs_moves()` 返回的是**分支列表**（每个元素是一条完整着法线），不是每步一条 ——
  布局谱一个文件几十条分支，全部保留，共 **36,650 条分支、1,083,785 个 ply**。
- BookTool 用本项目引擎重新推导每一步（枚举合法着法、在盘面副本上落子、比下一手盘面）：
  **推不出着法 0、多解 0、坐标约定不一致 0、FEN 解析失败 0、轮次没交替 0** —— 说明 cchess 的
  坐标/FEN 约定和本项目完全一致，数据可信。
- 去重后 **465,520 个 (文件, 局面, 着法) 对**，**175,654 个不同局面**；
  过门槛（≥3 个文件走过且最常见着法占比 ≥25%）**46,211 个**，按「走过的文件数」降序取前 **20,000** 条。
- 文件 1,594,467 字节（低于 `PosCache.MAX_BYTES` 的 2 MB），每行 5 个竖线 = 6 段，符合 `PosCache.load` 的 `t.size >= 6`。

前几条（括号里是走过该局面的文件数 / 该着法占比）：

| 局面 | 着法 | 中文 | 文件数 | 占比 |
| --- | --- | --- | --- | --- |
| 初始 | h2e2 | 炮二平五 | 5111 | 68.7% |
| 炮二平五 后 | h9g7 | 马8进7 | 3518 | 55.8% |
| 马8进7 后 | h0g2 | 马二进三 | 1970 | 95.7% |
| 马二进三 后 | i9h9 | 车9平8 | 1894 | 78.5% |

### 3. 两个坑

1. **`dump_fen_iccs_moves()` 的返回值是「分支的列表」**，第一版把它当成「每步一条」，
   结果每个文件只写出 0~5 行、整轮 0 产出还不报错。判断依据：`len()` 等于分支数而不是步数。
2. **统计必须按「文件」去重**。布局谱一个文件有几十条分支共用同一段开局，不去重的话
   单个文件就能把某个局面刷成「100% 走这一步」。BookTool 用 `fileId` 做 `seenInFile` 去重。

### 4. 顺手修的一个 bug：PosCache 落盘位置

`PosCache.load()` 原来读 `ctx.filesDir`（内部存储 `/data/user/0/...`），非 root 机器 adb 写不进去，
所以开局库推不进去。改成 `ctx.getExternalFilesDir(null) ?: ctx.filesDir`
（和 `LogFile` 同一个目录，能 `adb push`）。**已重新打包装机**，日志确认：

```
1796530993626 PosCache 载入局面缓存 20000 条
```

### 5. 还没做的：棋谱局面离线预热

现在这份是「棋谱直接当开局库」（零引擎时间）。更划算的路线是把这些局面批量丢给电脑版 Pikafish
搜到 24~30 层再写盘（命中即落子、深度远高于手机 16 层，零质量损失还变强），
需要先下载 Windows x86-64 的 pikafish + 对应 nnue，尚未做。

## 2026-12-06 下午（续）：预判命中率没涨的真因 + 局面评分功能

### 预判命中率为什么还是 30%

装机后实测一整局（23 手，日志起点 1796531564425）：

| 项 | 数值 |
| --- | --- |
| 预判启动 | 22 次（全部 `双候选=true`） |
| 预判命中 | 7 次（30%） |
| **预判命中但被深度闸门扔掉** | **3 次** |
| 真搜 | 16 次 |
| 局面缓存命中 | 1 次（炮二平五 d99） |
| 读屏超时 / 无法解释 / 走子失败 | 0 / 0 / 0 |

也就是说**对手走的就是我们猜的那步的情况有 10 次（45%）**，其中 3 次被闸门
`p.depth >= wantDepth` 挡掉了。日志里三条：

```
预判命中但深度 15 不够本档目标 16，照常真搜
```

根因：2 秒档的 `wantDepth` 是 16，而**真搜在 2 秒内实测也只到 d15~d16**（这一局
真搜里就有一条 `Pikafish d15`）。闸门比真搜本身还严，白白扔掉三成命中。

修法（`AutoDriver.kt` / `Ponder.kt`）：

1. 闸门放宽到 `wantDepth - 2`。
2. MultiPV 那一步（只为猜对手第二可能怎么走）从 **30% 时间 / 满深度** 降到
   **20% 时间 / 深度封顶 12**，两个候选各分的时间从 35% 涨到 40%。原来那 30%
   白吃掉候选搜索的时间，实测让每次预判浅了 1~2 层。
3. 未命中时打日志 `预判未命中：猜的是 X Y，对手走了别的，照常真搜`，以后能直接
   看到猜错在哪。

### 局面评分功能（「算分」）

主界面在「求招」旁边加了「算分」按钮，点一下算**当前局面谁占优**（不是「该走哪步」）：

- `PikafishHost.analyzeMulti(ctx, fen, thinkMs, depthFor(thinkMs), 3)` 一次拿回最好的三步；
- 分数换算成**红方视角**（UCI 的 `score cp` / `score mate` 是轮走方视角），
  杀棋显示「红方 N 步内绝杀」；
- 胜率用 Stockfish 那套 logistic 近似 `100 / (1 + exp(-0.00368208 × cp))`；
- 拿不到 Pikafish 就退回自研引擎（只给最优一步）。

装机实测（初始局面）：`均势 (+0.3)　红方胜率约 53%`，
候选 `1. 兵七进一 +0.33 53%　2. 兵三进一 +0.31 53%　3. 炮八平五 +0.23 52%`。

代码位置：`MainActivity.kt` 的 `TopMove` / `EvalInfo` / `winRate()` / `GameController.evaluate()`，
卡片插在「结论卡片」下面。

## 2026-12-06 下午（再续）：开局库着法质量复核 + 提高收录门槛

### 为什么要复核

「棋谱万一是错的怎么办」分两层：**解析层**（棋谱里的坐标有没有读错）和**着法层**（读对了，但这步棋本身是不是好棋）。

解析层在生成时已经逐条验证过：465,520 条可用着法里，推不出着法 0、多解 0、坐标约定不一致 0、FEN 解析失败 0、轮次没交替 0。

着法层是新做的：用自研引擎把库里那步走出去，再让对手应一手，比较「引擎自己选的最好分」和「库里那步的分」。差值越大说明库里那步越差。

### 抽查方法

`E:\system\Desktop\xq2\tools\BookCheck2.java`：抽样若干局面，每个局面跑两次 `Engine.think(6, 500ms)`——一次拿引擎最好分，一次把库里那步走出去再让对手应。差值 = 最好分 − 库里那步分。

**踩过的坑**：一开始让子代理用 `rootAll(6)` 逐个根着法打分，跑 1113 秒才到 250/498，只能 kill。`rootAll` 对每个根着法都用满时间窗口，400 个局面要跑近一小时。改成「只算最好分 + 只算库里那步」两次搜索后，393 个局面 238 秒。

### 结果

| 库 | 条数 | 抽样 | 不合法 | 差值 >300 | 200~300 | 100~200 | 50~100 | <50 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 门槛 ≥3 个文件 | 20000 | 393 | 0 | 2 (0.5%) | 1 (0.3%) | 20 (5.1%) | 99 (25.2%) | 271 (69.0%) |
| 门槛 ≥8 个文件 | 3260 | 274 | 0 | **0 (0.0%)** | 6 (2.2%) | 21 (7.7%) | 69 (25.2%) | 178 (65.0%) |

另一套独立方法（子代理的 `BookCheck.java`，`rootAll(5)`，88 个局面）结论一致：库里那步不合法 0、差值 >300 的 0 条。

**注意这个差值是用 6 层浅搜判的**，6 层看不到战术组合，400 分的差值里有一部分是引擎自己的误差，不是库里那步真的差。它是「筛掉明显离谱着法」的粗筛，不是「库里每步都最优」的证明。

### 决定：门槛从 ≥3 个文件提到 ≥8 个文件

20000 条里被标红的两条（以及另一轮抽样标红的两条）都在低流行度区：

| 局面 | 库里那步 | ply | 走过的文件数 | 差值 |
| --- | --- | --- | --- | --- |
| `2bakab1r/r8/1cn2cn2/p1p1p2Rp/6p2/2P6/P3P1P1P/1C2C1N2/9/RNBAKAB2 w` | b0c2 | 10 | 5 | 397 |
| `1rbakr3/4a2R1/n3c3C/p1p1C1p1p/9/9/P1P1P1P1P/6N2/7R1/1cBAKAB2 b` | b9b5 | 25 | 4 | 1472 |
| `2bakabr1/3r5/2n3nc1/p1p1p1R1p/9/2P3p2/Pc2P3P/C1N1C1N2/9/R1BAKAB2 b` | h7h3 | — | <8 | 424 |
| `2r1kabr1/4a4/1Rn1b1nc1/C1p1p3p/9/1NP6/P3P1pcP/4C1N1B/5R3/2BAKA3 w` | e2a2 | — | <8 | 333 |

「≥8 个文件走过」这个门槛把四条全部剔除，代价是库从 20000 条缩到 3260 条。**这个取舍是成立的**：命中不了只是退回引擎多等 2 秒，而走错一步是实打实的质量损失，精度比召回重要。主流开局前十几手的前 8 行与原库完全一致，主线覆盖没受影响。

### 顺带确认：库里没有中局局面

给 `BookTool` 加了 `maxPly` 和 `plyStep` 两个参数（`minPly` 记录每个局面最早出现在第几个 ply）。实测所有过门槛的 46,211 个局面**全部落在前 30 个 ply 以内**（`maxPly=30` 丢弃 0 条），所以这个库是纯开局库，不掺中局。

### 流水线

```
java -Dstdout.encoding=UTF-8 -Xmx2g -cp "tools/out;engine/build/libs/engine.jar;<kotlin-stdlib>" \
  BookTool E:/system/Desktop/xq-tools/book_plies.tsv tools/poscache-book.txt 8 0.25 20000 30 0
```
参数依次是 `in out minFiles minShare cap maxPly plyStep`。

### 已装机验证

`tools/poscache-book.txt` 换成 3260 条（260,737 字节，每行 6 段）推到 `/sdcard/Android/data/com.xq.assist/files/poscache.txt`，重开应用并开关一次「自动」触发 `AutoDriver.start()` 里的 `PosCache.load`，日志：

```
1796538188129 PosCache 载入局面缓存 3260 条
```

## 2026-12-06 下午（三续）：预判实测 + 离线预热 + 开局库随 APK 发布

### 预判命中率实测（闸门放宽后）

装新包后打的一整局，27 手：

| 指标 | 数值 |
| --- | --- |
| 预判启动 | 27 |
| 预判命中并采用 | 9 |
| 预判未命中 | 17 |
| 预判命中但深度不够被拒 | **0**（上一版 3） |
| 局面缓存命中 | 1 |
| 同色换子修复 | 1 |
| 读屏超时 / 走子失败 | 0 / 0 |

命中率 **9/26 = 34.6%**（上一版 27%）。深度闸门放宽后「猜对了却被扔掉」这个情况消失了。

未命中日志现在会打出猜的是哪两步，例如：

```
预判未命中：猜的是 i0h0 c0e2，对手走了别的，照常真搜
```

从这 17 条看，对手走的大多不是引擎的前二选择（对面是 AI 或人，走得不按谱）。**两候选的天花板大概就在 35% 左右**，再往上只能加候选数，但加候选会摊薄每个候选的搜索时间、深度掉到闸门以下，得不偿失。要明显提高得开第二个引擎实例并行预判，目前没做。

### 离线预热流水线

下载 [Pikafish 2026-09-06](https://github.com/official-pikafish/Pikafish/releases/tag/Pikafish-2026-09-06)（`Pikafish.2026-09-06.7z` 53.6 MB，含 `Pikafish-Windows-x86-64-universal.exe` 6.9 MB + `pikafish.nnue` 50.7 MB）解到 `E:\system\Desktop\x-tools\pikafish\`。

**下载踩的坑**：GitHub 直连只有 36 KB/s，10 分钟只下了 21.7 MB（不完整，7z 解压报退出码 2）。实测镜像速度：`ghfast.top` 221 KB/s、`ghproxy.net` 11 KB/s、`gh-proxy.com` 3 KB/s。**用 `https://ghfast.top/https://github.com/...` 4 分钟下完**。

脚本：

- `tools/preheat.js`：起一个 pikafish 进程，对分给它的局面逐个 `position fen ... ` + `go depth N`，解析 info 行，产出 `key|ucci|depth|cp|mate|pv`。支持断点续跑（已在输出文件里的局面跳过）。
- `tools/preheat-all.js`：把局面按 `index % shards` 分给 N 个进程并行跑。

**坑**：MSYS 下 `/e/system/...` 传给 node 会被当成 `E:\e\system\...`，必须写 Windows 绝对路径 `E:/system/...`。

单进程（2 线程）实测速度：20 层 1.59 秒/个、22 层 3.47 秒/个、24 层 3.15 秒/个。

**并行不划算**：4 进程 × 2 线程时每个局面从 3.15 秒涨到约 18.5 秒，吞吐只有 13 条/分钟（i5-13420H，8 核 12 线程，CPU 总占用 35~58%）。全量 3260 个局面 24 层要 4 小时以上，**改用 20 层**，实测约 33 条/分钟，全量约 100 分钟。

深度 20 的条目能覆盖 2s / 3s / 4s 三档（目标深度 16 / 18 / 20），6s 和 9s 档（22 / 24）仍然照常真搜——缓存闸门是 `depth >= wantDepth`，不会拿浅的顶替深的。

### 开局库随 APK 发布

`PosCache.load()` 改成先读 `assets/poscache.txt`（APK 自带），再读应用外部私有目录的 `poscache.txt`（外部优先，方便 `adb push` 换更大的库）。装机实测：

```
1796541001820 PosCache 载入局面缓存：APK 自带 3260 条 + 外部文件 3330 条
```

外部文件比 3260 多出来的 70 条是应用自己在对局里 `PosCache.put` 存进去的真搜结果。

**注意**：覆盖安装后无障碍服务会被系统关掉，需要重新执行

```
adb shell "settings put secure enabled_accessibility_services com.xq.assist/com.xq.assist.AutoTapService; settings put secure accessibility_enabled 1"
```

## 2026-12-06 下午（四续）：预判改成双引擎实例并行

### 为什么命中率卡在 35% 附近

上一版实测（27 手）：预判启动 27、命中并采用 9、未命中 17、深度不够被拒 0，命中率 **34.6%**。未命中日志形如

```
预判未命中：猜的是 i0h0 c0e2，对手走了别的，照常真搜
```

两候选的天花板就在 35% 左右。再加候选会摊薄单次搜索深度，掉到深度闸门（`wantDepth - 2`）以下就白搜了。

真正的瓶颈不是候选数量，而是**串行**：单实例时第二个候选要等第一个搜完才开始，对手走得稍快就只赶得上一个。

### 改法

`PikafishHost` 从单实例改成实例池：

- `const val INSTANCES = 2`，`engs = arrayOfNulls<UciEngine>(INSTANCES)`，`locks = Array(INSTANCES) { Any() }`。
- 0 号实例保持 6 线程 / 128MB 哈希（真搜棋力不变）；1 号实例 2 线程 / 32MB 哈希（只服务预判）。
- 1 号启动失败只返回 null、**不置 `disabled`**，预判自动退回单实例。
- 新增 `analyzeOn(ctx, idx, fen, ms, depth, gate)`：`gate` 在 `synchronized(locks[idx])` **内部**再问一次，防止「预判已被打断、线程正卡在等锁上、又开一次搜索把主线程堵住」。
- `abort(ctx, idx)` / `abortAll()` 直接对已有实例发 `stop`，不走 `engine()`，以免把没起的实例拉起来。
- `analyze` / `analyzeMulti` 固定用 0 号 + `locks[0]`；`shutdown()` 遍历 `engs` 全部 `quit()`。

`Ponder.start()` 里候选改成 `fens.mapIndexed { i, f -> Thread { … } }`，然后 `workers.forEach { it.start() }; workers.forEach { it.join() }`。并行后每个候选都能用满剩下的时间（`each = ms * 80 / 100`），而串行时第二个只有 40%。

`AutoDriver.start()` 里加了后台线程预热 1 号实例（name `engine1-warm`），免得第一手预判被引擎启动时间吃掉。

预判预算、深度、闸门都**没动**（`thinkMs + 1200` / `depthFor(thinkMs) + 4` / `wantDepth - 2`），方便和上一版做 A/B 归因。

### 实测

装机后点「自动」，1 号实例 0.7 秒内就绪：

```
1796544099198 Pikafish#1 启动参数：线程=2 哈希=32MB 核心=8
1796544099884 Pikafish#1 引擎已就绪：…/lib/arm64/libpikafish.so
```

**对局实测还没做**：点「自动」时 JJ 不在棋盘界面，日志连续 6 次 `读屏失败：没找到棋盘` 后自动停下了。

### 手机环境

8 核 / 11.7 GB RAM（可用 3.2 GB）；应用 PSS 60 MB / RSS 200 MB ⇒ 第二个实例（约 100 MB）没有内存压力。

象棋应用包名 `cn.jj.chess.nearme.gamecenter`。`am start -n …/.MainActivity` 报 `Error type 3`（没有这个 Activity），要用 `adb shell monkey -p cn.jj.chess.nearme.gamecenter -c android.intent.category.LAUNCHER 1` 拉起。

## 2026-12-06 傍晚：识别提速 + 常驻评分 + 预热开局库（0.3.3）

### 1. 「到我回合后要等 4 秒才开始思考」

用户实测每步白等约 4 秒。拆开看是**读屏太慢**，不是逻辑慢：

| 环节 | 旧耗时 |
| --- | --- |
| 我方落子后 `settleMs` | 600ms |
| `verify()` 读一次屏确认走成 | ~1200ms |
| `pollMs` | 450ms |
| `step()` 再读一次屏 | ~1200ms |
| 非马/相/仕/帅的着法要稳定帧闸门再读一帧 | 200ms + ~1200ms |
| 合计 | **≈ 4.85s** |

一次读屏 = 抓屏回调 ~200ms + 识别 ~755ms（中位，181 个样本）。识别慢在
`engine/src/main/kotlin/xq/vision/BoardVision.kt`：

- `scan()` 粗定位：169 个候选位置 × 整块圆盘（R≈53、约 8800 像素）= **1.34 亿次读**
- 细定位：7×7=49 个候选 × 8800 = **3900 万次**
- `bestMatch()`：2 尺度 × 3×3 偏移 = **18 个采样窗口**，每窗口 2×2304 次双线性采样
  + 2 次 z 归一化，再加 32 模板 × 4608 维余弦 ⇒ 每格约 290 万次运算
- `read()` 里 `scan()` 会被调 1~3 次（初次 + 最多 2 次网格自校正）

三处改动（补丁 `tools/patch-fast.js`，原文件备份 `/tmp/BoardVision.kt.bak`）：

1. **`bestMatch` 快路**：默认参数下先只试「零偏移、1.00 尺度」一个窗口，分数 ≥ 0.70
   就直接返回；不够高才退回原来 18 窗口的完整搜索。结果与原来一致，省掉白试的 17 个窗口。
2. **粗定位改成行前缀和 + 等半径方框**：每格开一个 `(2*rad+25)×(2*rad+26)` 的 `DoubleArray`
   （整个 scan 复用一份），先算 133×133 局部窗口的行前缀和，再对 169 个候选各做
   `span=2*rad+1` 行的两次查表（每候选 ~214 次运算，快约 40 倍）。方框代替圆盘只会让定位
   差 1 像素以内，后面的细搜仍用精确圆盘，会修回来。窗口贴边放不下时退回原算法。
3. **耗时打点**：新增 `@Volatile var lastPhases`，`read()`/`scan()` 首尾打点，
   `AutoReader` 的「识别结束」日志会带上 `灰度=… 红度=… 扫描=…(N次) 其余=… 总=…`。

另外 `AutoDriver.pollMs` 450 → 300（识别变快之后轮询间隔成了主要等待）。
`tools/patch-poll.js` 里把声明写成了 `private var`（实际是 `var`）所以那一处 MISS，
最后用 `sed -i` 改的。

> **尚未实测**：JJ 不在对局界面时 `read()` 在找棋盘阶段就早退（92~98ms），
> 拿不到真实耗时。**要用户开一局验证**：看日志里 `识别结束 Xms 灰度=… 扫描=…` 的数字，
> 以及 `走成了，等对手` 到下一次 `思考档 thinkMs=` 的间隔。

### 2. 局面评分改成常驻（`EvalBus`）

用户要求「把算分改成常驻，这样自动下棋我就能直接看到分数」。

**没有另外再跑一次搜索** —— 自动下棋每一步的引擎结果里本来就带评分
（预判命中 / 局面缓存 / 真搜都有），直接拿来显示是零额外开销；要是每步再跑一次「算分」，
要多等一整个档位的时间。

- 新增 `app/src/main/java/com/xq/assist/EvalBus.kt`：
  `object EvalBus { fun winRate(redCp: Int): Int; fun put(redCp, mateRed, depth, src); fun putUnknown(src); fun clear(); var listener: ((String, Int, Int?) -> Unit)? }`。
  分数统一换算成**红方视角**；杀棋显示「红方 N 步杀 / 黑方 N 步杀」；
  `listener` 的 setter 会立刻回放一次当前值，浮窗一建出来就能显示上一步的评分。
- `AutoDriver`：拿到 `info` 后 `EvalBus.put((info.scoreCp ?: 0) * sgn, info.mateIn?.let { it * sgn }, info.depth, tag)`
  （`sgn = if (mine == Pc.RED) 1 else -1`，因为 `fen` 的走子方就是我方）；
  自研引擎兜底也写（`r.redScore(mine)`，`mateInMoves` 恒为正所以方向要乘 `score` 的符号）;
  `stop()` 里 `EvalBus.clear()`，免得下一局开头显示上一局的残局分数。
- `FloatPanel`：标题行下面加一行常驻评分（正文收起时也照样看得见），
  红方优势 / 黑方优势 / 均势三种颜色。
- `MainActivity`：手动点「算分」的结果也写进 `EvalBus`，浮窗跟着刷新。

**踩的坑**：`EvalBus.put` 在自动下棋时来自引擎线程、点「算分」时来自 `Dispatchers.Default`，
`TextView` 只能在主线程改 —— 监听器里一律 `Handler(Looper.getMainLooper()).post`。
（`tools/patch-evalbus.js` 第一版直接改 TextView，装机后才发现。）

**装机验证**：点「算分」后日志 `1796547807003 MainActivity 算分 Pikafish d15 红方视角=30 杀=null 候选=3`，
浮窗显示「红方 +0.30 胜率 53% / d15 Pikafish」（红色）。

### 3. 预热开局库合并进 0.3.3

预热全部跑完：3260 / 3260，跨分片重复 key 0，全部 6 字段，深度 d20×3187 + d24×73。

```
node tools/merge-preheat.js E:/system/Desktop/xq2/tools/poscache-book.txt \
     E:/system/Desktop/xq2/tools/poscache-book-merged.txt \
     E:/system/Desktop/xq-tools/preheat-s{0,1,2,3}.txt
```

结果：书局面数 3260 / 采用预热结果 3260 / 退回书里条目 0，输出 391,557 字节。

**一个值得记的数字**：3260 个局面里有 **1214 个（37%）Pikafish 20 层的着法和棋谱里的着法不同**。
棋谱那条是「≥8 个文件走过、占比 ≥25%」的流行着法，Pikafish 那条是它自己算的最优。
所以预热不只是把深度从 99（假深度）换成真实的 20，还顺手否掉了三成多的流行但非最优着法。

`tools/finish-033.js` 校验（3260 条、无重复 key、字段数全 ≥6）后覆盖
`app/src/main/assets/poscache.txt`，版本号 5→6 / 0.3.2→0.3.3，README 加 v0.3.3。

### 4. 还没做 / 待验证

- **识别提速未实测**（见第 1 节），GitHub Release v0.3.3 因此**先不发**，等一局对局确认识别没被改坏。
- 预判命中率 33%（双引擎并行后与 34.6% 基本持平）。加候选会摊薄深度掉到闸门以下，
  要明显提高得开第二个引擎实例并行搜更多候选，目前只有 2 个实例。
- 合并后预热开局库的着法质量还没抽查过（上一轮抽查的是棋谱着法）。

## 2026-12-06 傍晚（续）：修「应用连走两步」

### 现象

执黑时应用自己连走两步，对手一步没走：`车4进5` 之后紧跟 `车4平7`。

### 日志时间线（xq_run5.log，本局起点 1796548236925）

```
1796548236932 自动已开
1796548242157 连续 5 帧无法解释，放弃旧基准重新对齐     ← 白等 5.2 秒
1796548243318 等红方先走
1796548246398 盘面变化（一步合法着法验证通过） mover=红 轮到=黑
1796548249104 出招 d7d2 = 车4进5（Pikafish d15）
1796548251863 对手已应招                                ← 误判！其实是我方那步的动画中间帧
... 连续 12 秒「等红方先走」 ...
1796548265488 等红方先走超时 12 秒，按当前盘面接手
1796548267413 出招 d2g2 = 车4平7（Pikafish d16）        ← 第二步
```

### 两个独立缺陷

**① `verify()` 把「我方那步还在动画里」当成「对手已应招」，而且漏了 `applied++`。**

我方落子后 `settleMs=600` 才读屏，那一下很可能读到车还在半路的中间帧：
起点已空、落点还没出现。这时 `fen != expected && fen != before`，直接落进 `else` 分支
（`AutoDriver.kt` 的 `verify`），而 `applied++` 只写在 `fen == expected` 分支里。

**② `lastFenMover = -1` 每帧无条件执行，把「等红方先走」的守卫变成永远成立。**

守卫原本是 `mine == Pc.BLACK && applied == 0 && lastFenMover != Pc.RED`，靠
「见过红方落子」才放行。但 `step()` 每帧都把 `lastFenMover` 清成 `-1`，
所以 `lastFenMover != Pc.RED` 恒真；再叠加 ① 的 `applied` 一直是 0，
我们自己走完一步后立刻被这条守卫拦住干等 12 秒，超时后「接手」再走第二步。

### 改法（tools/patch-doublemove.js，9 处全成功）

| 位置 | 改动 |
| --- | --- |
| 字段区 | 新增 `sawOppMove: Boolean`（这一局有没有真见过对手落子）、`transitRetry: Int` |
| `start()` | 两个新字段重置 |
| `step()` 差分前 | 删掉 `lastFenMover = -1`；`lastFen` 为空且非开局盘面时**直接以当前帧为基准**，不再拿 `OPENING_FEN` 比 5 帧 |
| 差分块 | `lastFenMover = mv` 之后 `if (mv != mine) sawOppMove = true` |
| 守卫 | `lastFenMover != Pc.RED` → `!sawOppMove` |
| 12 秒接手 | 接手时 `sawOppMove = true`，避免掉回 12 秒等待的循环 |
| `verify` 的 `else` 分支 | 先判 `inTransit()`（动画中间帧）→ 最多 3 次 `later(250L)` 重读；真判定对手已应招时补 `applied++` 与 `sawOppMove = true` |
| `verify` 的 `fen == expected` 分支 | `transitRetry = 0` |
| 新增 `inTransit(before, cur, mine)` | 恰好 1 格「`before` 有我方子、`cur` 变空」，其余 89 格全同 |

`inTransit` 必须单写：`moverByLegalMove` 要求「恰好一格变空 + 一格变子」，
判不出「起点变空、落点还空」这种中间帧。

### 连带好处

中途启动（`lastFen` 为空）不再白等 5 帧 ≈ 5.2 秒，直接以首帧为基准。

### 编译装机

`BUILD SUCCESSFUL in 55s`；装机 Success，`versionName=0.3.3`。
覆盖安装后无障碍服务会被清掉，要重新 `settings put secure enabled_accessibility_services
com.xq.assist/com.xq.assist.AutoTapService` + `accessibility_enabled 1`。

**待实测**：让用户再开一局，确认 ① 连走两步消失、② 日志里出现
「我方那步还在动画里（第 N 次），重读确认」、③ 中途启动不再有 5 帧白等。

## 2026-12-06 晚上：读双方计时器判定轮到谁（防连走两步）

### 用户提的思路

> 你只能读取上方的计时，因为下方的计时被象棋助手挡住了，或者你把象棋助手改成不遮挡的也行
> （当然也不要挡住棋盘），然后读取时间可以避免我方连走两步，没有到我方走判定为等待，
> 等待的时间可以用来计算。

### 为什么不用 OCR

JJ 给双方各显示一个计时器（红方 `04:17` 在棋盘上方 x 530~730 / y 550~610，
黑方在棋盘下方 x 530~730 / y 2390~2450，实测自 `tools/shots/board_grid.png`）。
谁在思考谁的就在跳字，所以只要**比两次截图那一栏的像素**就知道谁在走 ——
不用认数字，也就不存在 OCR 认错的问题。

### 实现

`AutoReader.kt`：原来只有「棋盘上沿以上」一条（`headerMoving`），现在扩成红黑两条。

- `stripFinger(px, w, h, y0, y1, mask)`：按 4 取 1 的亮度指纹，`mask` 里的采样点一律写 0。
  **黑方那一栏必须挖掉我们自己的浮窗** —— 浮窗会刷评分和状态文字，不挖掉的话它一动
  就等于「黑方计时器在走」。
- `updateClocks()`：红方栏 `y < ys[0]-40`、黑方栏 `y > ys[9]+40`，各存一份指纹，
  亮度差 > 24 的采样点超过 `CLOCK_TOL=20` 就算「变了」，记下时间戳。
  浮窗挪过位置（`mask != footerMask`）时重建黑方基线。
- `redClockMoving` / `blackClockMoving`：最近 `CLOCK_WINDOW=1600ms` 内变过 = 在走。
- `redClockSeen` / `blackClockSeen`：这一局里**有没有真的见过那一方的计时器跳字**。
  没见过就不能拿「没动」当证据 —— 自由对局可能压根不显示计时器，
  那时「一直没动」会被误读成「对手早就走完了」。这个标志让信号在不可用时自动失效，
  而不是给出错的结论。

`AutoDriver.kt`：

- `clockTurn(mine)` → `1` 我方回合 / `-1` 对手回合 / `0` 看不出来。
  判定顺序：我方计时器在走 → 1；我方计时器停着 → -1；对手在走 → -1；对手停着 → 1。
  **连续 2 次读屏给出同样结论才算数** —— 计时器一秒跳一次，读屏间隔 0.3~1.3 秒，
  单次采样可能正好落在两次跳字之间。
- `clockVerdict` 每帧在 `step()` 里更新（这样连续计数才攒得起来）。
- **落子前的闸门**（`play()` 开头）：`clockVerdict < 0` 就不落子，
  `status("等对手走（计时器）")` + `Ponder.abort()` + 重新 `step()`。
  这是防「连走两步」的最后一道独立防线 —— 差分和光圈都可能被动画/漏拍骗过去，计时器不会。
  连着拦 4 次就放行并打日志，万一这个模式压根不显示计时器，不能把自己锁死。
- **差分 vs 计时器冲突时信计时器**：`clockVerdict > 0 && turnFor != mine` → 改 `turnFor = mine`。
- 执黑新局「等红方先走」：原来靠 `headerMoving` 连续 3 次没动（只看红方栏），
  现在直接用 `clockVerdict > 0`。

### 关于浮窗遮挡

浮窗现在在 x 589~1240 / y 2170~2660（`cardW = 186dp`，density 3.5），
黑方计时器在 x 530~730 —— 被盖掉右边三分之二，跳字的那一位正好在被盖的部分，
所以**黑方那条信号大概率一直是「没见过跳字」→ 自动不生效**，实际起作用的是红方那条。
这不是缺陷：红方那条在两种颜色下都够用
（执红时「我方计时器在走」是正面证据；执黑时「对手计时器停着」也够）。

想把黑方那条也打开就得把浮窗改窄。量过：浮窗 651px 宽，两个计时器都在 x 530~730，
**放在屏幕任何一角都会盖住其中一个**，只能把宽度从 186dp 收到 142dp 左右、
按钮改成 2×2 才放得下。这属于改界面，没连手机验证过布局之前不动。
指纹里已经把浮窗挖掉，所以将来挪了浮窗也不用再改代码。

### 还没验证

手机当时已断开，只编译通过（`BUILD SUCCESSFUL in 1m 57s`），没装机实测。
要看的日志行：

- `计时器：红方在走 黑方停了（见过跳字 红=true 黑=false）` —— 状态翻转时打
- `差分说轮到X方，但计时器显示我方计时器在走，改按计时器`
- `计时器判定不是我方回合（第 N 次），放弃这手继续等`
- `没看到上一手光圈，按计时器判定轮到X方`


## 2026-12-06 晚上（续）：浮窗卡片固定高度 + 0 号实例哈希提到 256MB

### 卡片固定高度（FloatPanel.kt）

**问题**：卡片窗口高度是 `WRAP_CONTENT`，评分行一长就换行、正文一长卡片就长高；
浮窗被拖到屏幕上方或 `moveToTop()`（结算页 y=110dp）之后，长高的卡片会压进棋盘。
18:35 那次「黑炮 (0,8) 凭空消失」就是这个原因（当时还没有读屏时自动隐藏浮窗）。

**改法**（`tools/patch-fixedsize.js`，11 处）：

- 新增 `cardHCollapsed = dp(106)` / `cardHExpanded = dp(206)`，窗口高度不再用 `WRAP_CONTENT`。
- 标题 `maxLines = 1` + `ellipsize = END`；评分行 `maxLines = 2` + `ellipsize = END`。
- 正文 `sv` 的 `layoutParams` 改成 `(MATCH_PARENT, 0, 1f)`：权重吃掉剩余高度，
  正文再长只在滚动区里滚，不再把卡片撑高。
- `defY` / `snap()` / `moveToBottom()` / `moveToTop()` / `setCollapsed()` 全部改用固定高度；
  `moveToTop()` 之前先 `setCollapsed(true)`；`setCollapsed()` 里把 `lp.y` 夹回屏内。

**实测**（截图 `tools/shots/fs1.png` / `fs2.png`，屏幕 1240×2772，density 3.5）：

| 状态 | 设计 | 实测 |
| --- | --- | --- |
| 收起 | 106dp = 371px | 190~554 = 364px |
| 展开 | 206dp = 721px | 190~944 = 754px |

**遗留风险**：浮窗存在屏幕上方（y=190）时，展开态底部 944 会压进 JJ 棋盘最上一排约 113px
（JJ 棋盘 y 831~1940）。读屏时 `FloatHost.pause()` 会 `setHidden(true)`，所以识别不受影响。
没做「展开时若压棋盘就把卡片挪到棋盘下方」的位置钳制。

### 0 号实例哈希 128MB → 256MB（线程不变）

`PikafishHost.kt` 里 `val hashMb = if (i == 0) { if (cores >= 8) 256 else if (cores >= 4) 64 else 32 } else 32`。

**为什么不动线程**：实测加线程（6→7）只多 17% 算力，alpha-beta 深度 +0.2~0.5 层，
杀棋上限 ⌊(d+1)/2⌋ 从 d20→d20.5 仍是 10 步、看不出变化；代价是预判并行时 0+1 号共 9 线程挤 8 核，
识别线程被压（实测预判在跑时识别 2572~3010ms，加 `THREAD_PRIORITY_URGENT_DISPLAY` 后才降到 800~1502ms），
1 号只有 2 线程会被压住导致预判第二候选变浅、命中率可能从 33% 掉。

**哈希的收益**：深度 +0.2~0.4 层；更实在的是 `UciEngine` 从不发 `ucinewgame`，
置换表整场不清，256MB 能多存同局面的深搜结果 —— 用户截图那条「d24 却报 14 步杀」
（30 子局面，d24 理论上限只有 12 步）就是这么来的。

**实测**（装机后日志）：

```
1796559701310 Pikafish#1 启动参数：线程=2 哈希=32MB 核心=8
1796559726185 Pikafish 启动参数：线程=6 哈希=256MB 核心=8
```

内存：`TOTAL PSS 111870 KB` / `TOTAL RSS 294348 KB`（改之前 PSS 60MB / RSS 200MB），
`MemAvailable 3838184 kB`（3.66GB），够用。

**为什么 9 秒档也只到 d20**：`THINK_LEVELS` / `LEVEL_DEPTHS` 是
`{2000,3000,4000,6000,9000}` / `{16,18,20,22,24}`，`go depth D movetime T` 谁先到停谁。
9 秒档目标 d24，但开局 32 子局面 9011ms 只到 d20 —— 6s/9s 两档在这台手机上是**时间封顶**而不是深度封顶。
要到 d24 约需 16 倍时间（≈140 秒）或 6 倍以上算力，加 1 线程或翻倍哈希都到不了。

**杀棋视野实测**（`tools/depthstat.js` + 手机 `poscache.txt` 3773 条）：
带杀棋 24 条全是应用自写 —— d16×7 最远 6 步、d20×15 最远 8 步、d24×1 14 步、d28×1 10 步。
开局库 3260 条杀棋 0 条。d28 那条来自预判（`startPonder` 用 `depthFor(thinkMs) + 4`，9 秒档 = 24+4）。
