# 读屏失败：三类根因与修法

> 症状：浮窗报「读屏失败」，或者自动模式跑着跑着自己停下。
> 原先失败只有一个字符串，事后什么都查不了。这一轮把三类失败拆开，各给各的修法。

## 一、三类失败，处理方式完全不同

| `detail` | 根因 | 原先的行为 | 现在的行为 |
| --- | --- | --- | --- |
| `无障碍服务未开启` | 服务没开 | 当普通失败重试 6 次再停 | **立刻停**（重试没意义） |
| `抓屏超时` / `抓屏失败` | 系统截图通道卡死 | 重试 1.5s × 6 次后停，**且永久好不了** | 满 2 次先复位通道计数，6 次才停 |
| `没找到棋盘` | 识别侧：浮窗遮挡 / 弹窗 / 结算页 / 换界面 | 混进「抓屏连续失败」计数，重试 1.5s | 下一帧**无条件藏浮窗**，重试缩到 700ms，8 次才停；失败帧存 PNG |

## 二、最要命的一条：抓屏通道会永久死锁

`AutoTapService.shoot`（`app/src/main/java/com/xq/assist/AutoPlayer.kt`）用
`shotPending`（`AtomicInteger`）数「还没回调的请求」：

```kotlin
val left = shotPending.get()
if (left >= 2) { onResult(null); return }   // 卡住就跳过本帧
...
shotPending.incrementAndGet()
shotIssue.execute { takeScreenshot(..., cb) }
```

而 `takeScreenshot` 在 ColorOS 上会**永久阻塞**（源码注释原话：binder 调用会永久阻塞，
实测主线程卡死 5 分钟）—— 既不回调 `onSuccess`/`onFailure`，也不抛异常，
于是 `shotPending` **只增不减**。堆到 2 之后，每一帧都直接返回 null，
读屏永久失败，**没有任何自愈路径**。这就是「读屏失败」反复出现却好不了的原因。

**修法**（`AutoPlayer.kt`）：

- 新增 `shotIssuedAt: AtomicLong`，发请求时记时刻。
- `shoot()` 入口：`left >= 2` 时先看 `age = now - shotIssuedAt`。
  `age > SHOT_DEAD_MS(6000L)` 就判定回调永远不来了，调 `resetShotChannel()` 清零后**继续发请求**；
  不到 6 秒才按原逻辑跳过本帧。
- 新增 `fun resetShotChannel()`（`getAndSet(0)` + 清时间戳 + 打日志），
  `AutoDriver` 连续 2 次抓屏失败时也会主动调一次。

配合 `readOnce` 的 9 秒超时，一轮卡死后第二轮 `age` 已经超过 6 秒，通道自动复活。

**已知边界**：`shotIssue` 是 cached thread pool，每次永久阻塞会泄漏一个线程。
自动模式 6 次失败就停了，泄漏有上限；手动连点「读屏」按钮才会堆起来。

## 三、浮窗遮挡：隐藏是异步的，会被拍进棋盘

`FloatPanel.setHidden` 原来一律 `r.post { r.visibility = INVISIBLE }`。
但 `pause()` 本身就跑在主线程（`readOnce` ← `step()` ← main），
`post` 会排到下一轮主循环；`svc.shoot` 在 **120ms** 后触发。
主线程一忙，隐藏还没生效就截图了 —— 浮窗被拍进棋盘，缺子。

**修法**：

- `setHidden` 改成 `Looper.myLooper() == Looper.getMainLooper()` 时**立刻改**，否则才 `post`
  （抓屏回调在别的线程，那条路仍然要 post）。
- `FloatHost` 新增 `@Volatile forceHideNext` + `fun hideNextShot()` +
  `fun wasHiddenForShot(): Boolean`。`AutoDriver` 在「没找到棋盘」后调 `hideNextShot()`，
  下一帧 `pause()` **无条件**把浮窗藏起来 —— `cachedRect` 可能已经过期
  （浮窗被系统挪过、换局后棋盘位置变了），靠相交判断会漏掉遮挡。宁可多闪一次。
- `overlapInfo()` 原先只在「盘面变化无法用一步合法着法解释」分支里打，
  现在读屏失败时也打，并附上 `浮窗已藏=`。

## 四、失败帧存盘（最大的诊断缺口）

原先失败只有一个字符串。现在 `AutoReader.dumpFailFrame(px, w, h, why)`：

- 存的是**识别用的同一份像素**（`px` 数组），所以看到的跟识别器看到的完全一样。
- 位置：`getExternalFilesDir(null)/fail-frames/fail-<时间戳>.png`，只留最近 8 张。
- 失败时同时打：`定位=<BoardVision.lastLocator>`、`阶段=<BoardVision.lastPhases>`、
  `FloatHost.overlapInfo()`、`浮窗已藏=`。
- **必须在后台线程**：整屏 1080×2400 压 PNG 大约 100~300ms，放主线程会冻住界面和超时计时器。

## 五、相关代码位置

| 文件 | 改动 |
| --- | --- |
| `app/src/main/java/com/xq/assist/AutoPlayer.kt` | `shotIssuedAt`、`SHOT_DEAD_MS = 6000L`、`resetShotChannel()`、`shoot()` 自愈 |
| `app/src/main/java/com/xq/assist/FloatPanel.kt` | `setHidden` 主线程同步；`FloatHost.hideNextShot()` / `wasHiddenForShot()` / `forceHideNext` |
| `app/src/main/java/com/xq/assist/AutoReader.kt` | `dumpDir`、`dumpFailFrame()`、失败诊断日志 |
| `app/src/main/java/com/xq/assist/AutoDriver.kt` | `step()` 里按 `detail` 前缀分三类处理 |

编译：`export PATH="/e/system/Desktop/xq-tools/gradle-8.9/bin:$PATH" && export GRADLE_USER_HOME="E:/system/Desktop/xq-tools/gradle-home" && gradle --no-daemon :app:compileDebugKotlin`（BUILD SUCCESSFUL）。

## 六、没做的

- 手机上没实跑验证（通道自愈、失败帧存盘都只在编译层面确认）。
- 抓屏通道泄漏的线程没有上限保护。
- 「没找到棋盘」仍然只重试 8 次就停，没有区分「结算页」和「真识别不出来」。
