# B-ROUTE-XQ2-DIFF —— 「xq2 现有代码接 B 路线」逐文件清单（2026-12-17 实测版）

范围：只读 `E:\system\Desktop\xq2` 源码做核对，本文件是唯一写入；未改任何 `.kt/.kts/.xml/.js`。
基线：`HEAD = 8ea946c`（2026-12-17 12:40:43，`versionName = 0.3.14`，`versionCode = 17`）。
配套：`docs/B-ROUTE-PREP.md`、`docs/B-ROUTE-ENGINE.md`、`docs/B-KOTLIN-PORT.md`。

---

## 0. 先纠正前提：**B 路线已经接完了，任务书里点名的 5 个旧文件早就不在树里**

任务书描述的是 12-16 之前的状态。仓库现状（`git log` + 文件树实测）：

| 任务书写法 | 仓库实际 |
| --- | --- |
| `app/src/main/kotlin/xq/auto/AutoReader.kt` | **不存在**。实际 `app/src/main/java/com/xq/assist/AutoReader.kt`（16,989 B） |
| `app/src/main/kotlin/xq/auto/AutoDriver.kt` | 同上目录：`app/src/main/java/com/xq/assist/AutoDriver.kt`（112,703 B） |
| `app/src/main/kotlin/xq/ui/FloatPanel.kt` | `app/src/main/java/com/xq/assist/FloatPanel.kt`（78,494 B） |
| `app/src/main/kotlin/xq/auto/ClockJudge.kt` | **不存在**（整个 3.1 管线已删） |
| `engine/src/main/kotlin/xq/vision/BoardVision.kt` | **不存在**（已删） |
| `engine/src/main/kotlin/xq/vision/BoardGrid.kt` | 存在（928 B，旧 `BoardVision.Grid` 抽出来的最小坐标类） |

已发生的两次提交：

- `eb6d71a` 2026-12-16 15:01:44 —— *feat: 识别核心换成 JjVision（jjcheat 管线 Kotlin 移植）+ 四角标定，移除旧 BoardVision/PieceNet/时钟管线；版本 0.3.5*。该提交删除了 `engine/.../vision/BoardVision.kt`（1002 行）、`FrameGate.kt`、`FrameGateTest.kt`、`TemplateStore.kt`，新增 `app/.../JjVision.kt` 与 `engine/.../vision/jj/*`。
- `8ea946c` 2026-12-17 12:40:43 —— *fix: 真机自动读盘全链路修通（0.3.11-0.3.14）—— 日志异步写盘/透视单应网格/墨迹分界门槛/合法性兜底重采样；真机 标定→学开局→自动 连续出招 28 步无「没找到棋盘」；版本 0.3.14*。

**B 路线的落地形态是「Kotlin 移植」而不是「Android 上嵌 JS 运行时」**：`app/build.gradle.kts` 的依赖里没有任何 QuickJS / Rhino / WebView / J2V8；`engine` 是纯 Kotlin JVM 模块（`engine/build.gradle.kts` 只有 `testImplementation(kotlin("test"))`）。也就是说旧版清单（2026-12-16 那版）里「新增 `assets/jj_engine.js` + JS 运行时 + 每帧 11.7MB 过桥」的方案**没有采用，也不需要再做**。

下面逐条按当前代码回答原 5 问，并给当前仍然成立的逐文件表。

---

## 1. Q1 · AutoReader 抓到的 Bitmap 像素格式 / 行序 / 预乘 / 转换开销

结论：**ARGB_8888，`getPixels` 得到 `IntArray`（0xAARRGGBB，行序自上而下），截图 alpha=0xFF，预乘与否对 RGB 无影响；当前管线直接把这个 `IntArray` 喂 `JjEngine.process(px: IntArray, …)`，没有 RGBA 扁平化转换，转换开销 = 0。**

证据链（逐行核对）：

1. 抓屏：`AutoPlayer.kt:393-398`，`AutoTapService.shoot` 的回调：
   ```kotlin
   val bmp = try {
       Bitmap.wrapHardwareBuffer(res.hardwareBuffer, res.colorSpace)
           ?.copy(Bitmap.Config.ARGB_8888, false)
   } catch (e: Exception) { null }
   ```
   → 位图配置固定 `ARGB_8888`；`copy(config, isMutable)` 第二参是 `false`（不可变），不是预乘开关；截图全屏不透明，alpha 恒 0xFF。
2. 读像素：`AutoReader.kt:311-312`
   ```kotlin
   val px = IntArray(w * hh)
   bmp.getPixels(px, 0, w, 0, 0, w, hh)
   ```
   `getPixels` 输出每像素一个 `Int`：`0xAARRGGBB`（R 在 bit16..23），offset/stride = w，起点 (0,0)，**行 0 = 屏幕顶**；一维下标 `y*w + x`。
3. 喂引擎：`AutoReader.kt:327`
   ```kotlin
   val res = JjVision.read(appCtx, px, w, hh, false)
   ```
   → `JjVision.read`（`JjVision.kt:166`）→ `engine.process(px, w, h, live, System.currentTimeMillis())`（`JjEngine.kt:274`），参数类型就是 `px: IntArray`。`JjRecognizer` 内部按 `px[y*w+x]` 取 int 再拆通道；**没有 `(y*w+x)*4` 的扁平字节路径**。
4. 另外还有两处在用 `IntArray`：`AutoReader.isAllBlack`（`AutoReader.kt:160-186`，逐行 `getPixels(row, …)` 抽样）、`FloatPanel` 标定抓帧（`FloatPanel.kt:1098-1100`、`:1301-1303` `bmp.getPixels(px, …)`）——同一约定。

关于「扁平 RGBA 转换开销」的旧数据只属于 **JS upstream 路线**，现在不适用：2026-12-16 在主机 JVM 21 上对 1145×2560（2,931,200 像素）实测 `IntArray → ByteArray(w*h*4)`：严格循环 **15.66 ms/帧**、写 direct ByteBuffer **8.53 ms/帧**，输出 **11,724,800 B/帧**。该数据可作为「若哪天真要走 JS 桥」的预算，但**当前 Kotlin 路线没有这一步**。首帧真正的内存开销是 `IntArray(w*h)` 本身（1145×2560×4 ≈ 11.7 MB，`AutoReader.kt:310` 每帧新分配，`bmp.recycle()` 紧随其后 `:314`）。

顺带记一处**失效注释**：`JjVision.kt:13` 写「像素一律是 Bitmap.getPixels 得到的 IntArray ARGB（866x变高 屏幕坐标）」——实际是 1145×2560（`w×h` 来自 bitmap，代码本身不依赖 866），改注释即可，不影响行为。

---

## 2. Q2 · 点击坐标怎么算；`gridPoints()` 属于哪个坐标系；1145×2560 与 1240×2772 怎么换算

结论：**`gridPoints()` 和 `BoardGrid` 都在「截图/逻辑屏幕像素坐标系」（当前就是 1145×2560 那一套），与 `MotionEvent.rawX/rawY`、`dispatchGesture` 同一空间；代码里没有任何缩放。override 期间截图 1145×2560 = 逻辑屏 1145×2560 = 手势坐标 1145×2560，所以直接点，不用乘 `1240/1145`。唯一必须做对的是「引擎坐标 → 屏幕坐标」的 180° 翻转，当前由 `BoardGrid.flipped` 承担，已经是对的。**

### 2.1 当前链路（实测，非推测）

| 环节 | 代码 | 事实 |
| --- | --- | --- |
| 角点来源 | `FloatPanel.kt:1474-1477` `PickView.onTouchEvent` | 取 `e.rawX / e.rawY`（屏幕物理像素，注释明写） |
| 角点持久化 | `JjVision.kt:120-142` | 8 个 float（TL,TR,BR,BL）原样存 `SharedPreferences("jj_vision") / "jj_corners"`，不存屏幕尺寸 |
| 屏幕像素网格 | `JjVision.kt:228-242` `gridFromCorners(flipped)` | 用 `JjGridMap.map(c, col/8.0, 0.5)` 采 `xs[0..8]`、`map(c, 0.5, row/9.0)` 采 `ys[0..9]`，`Math.round` 成 Int |
| 90 交叉点 | `JjRecognizer.kt:227-242` `gridPoints()` → `JjEngine.kt:526` → `JjVision.points()` | `FloatArray(180)`，下标 `(r*9+c)*2`，r=0..9 自上而下，c=0..8 自左而右，由单应 `JjGridMap.map` 算出，**屏幕像素** |
| 读帧后的网格 | `AutoReader.kt:332` | `val g = JjVision.gridFromCorners(JjVision.flipped())` 写入 `Shot.grid` |
| 走法 → 点击点 | `AutoPlayer.kt:547-552` `points(grid, from, to)` | `PointF(jitter(grid.xOf(from % 9)), jitter(grid.yOf(from / 9)))`，jitter ±8 px（`nextFloat()*16f - 8f`）；`to` 同法 |
| 翻转映射 | `BoardGrid.kt` | `xOf(file) = if (flipped) xs[8-file] else xs[file]`；`yOf(rank) = if (flipped) ys[9-rank] else ys[rank]` |
| 落子 | `AutoPlayer.kt:558-576` `playMove` | `points` → `FloatHost.pause()` → `tap(p1, holdMs=80)` → 300–420ms → `tap(p2)` → `resume()` |
| 注入 | `AutoPlayer.kt:459-471` `tap` | `GestureDescription.StrokeDescription(Path().moveTo(x,y), 0, holdMs)` → `dispatchGesture(...)`，**参数就是屏幕像素** |
| 自动模式调用 | `AutoDriver.kt:1547-1573` `play` | `from = mv shr 8`、`to = mv and 255`，直接 `AutoPlayer.playMove(shot.grid, from, to)`；`mv` 来自 `Position(shot.fen)`（engineFen） |
| 坐标系底座 | `Board.kt:50-53`、`JjEngine.kt:422-423` | `Position` 约定 row 0 = 黑方底线（上方）；`JjEngine` 里 `engCodes = if (flipped) flipCodes(cls.codes) else cls.codes`，所以 `engineFen` 永远是红在下；`BoardGrid.flipped` 把引擎的 row 0 映射到屏幕的 `ys[9]`（执黑时） |

`flake` 细节：`AutoDriver.sideOf(g)`（`AutoDriver.kt:2061`）用 `g.flipped` 判我方颜色：`if (g != null && g.flipped) Pc.BLACK else Pc.RED`。

### 2.2 1145×2560 vs 物理 1240×2772 怎么换算：**不换算，但要知道为什么**

- `takeScreenshot`（`AutoTapService.shoot`，`AutoPlayer.kt:437`）返回的 Bitmap 尺寸 = **当前逻辑 display 尺寸**；`wm size 1145x2560` override 期间逻辑 display 就是 1145×2560（`AutoReader.kt:308-309` 的 `w/hh` 直接取 `bmp.width/height`，后续角点、网格、点击全部用这套像素，没有任何 `widthPixels` 归一化）。
- `dispatchGesture` 与 `MotionEvent.rawX/rawY` 也在**逻辑 display 坐标系**（override 后同样 1145×2560）。
- 代码自证：`FloatPanel.screenMetrics()`（`FloatPanel.kt:235-255`）用 `wm.defaultDisplay.getRealMetrics(out)` 并竖屏摆正；`FloatPanel.kt:278-281` 的常量注释写着 `dm.widthPixels * 0.226f → 259 / 1145`、`dm.heightPixels * 0.8922f → 2284 / 2560`——只有在 override 期间 `getRealMetrics` 返回 1145×2560 时这两组数才对得上。说明逻辑屏 = 截图 = 手势在同一尺度。
- **所以 `gridPoints()` 的 180 个 float 可直接作为 `tap(x, y)` 入参**（当前 `AutoPlayer` 用的是 `gridFromCorners` 的 xs/ys，等价；`JjVision.points()`/`gridPoints()` 目前只给 `occludeFrom` 算遮挡用：`JjVision.kt:252-305`）。
- **翻转不要手工再做一遍**：`AutoDriver.play` 的 `from/to` 是引擎坐标（红恒在下），`BoardGrid.flipped` 已经在 `xOf/yOf` 里做了 180°（`(r,c) → (9-r, 8-c)`）。如果绕过 `BoardGrid` 直接索引 `gridPoints()`，必须按 `screenSq = if (flipped) (9 - sq/9)*9 + (8 - sq%9) else sq` 转一次；走现有 `AutoPlayer.points(grid,…)` 就不需要额外处理。
- **真正会错位的两件事**：
  1. **改过 `wm size` 后旧角点作废**：`jj_corners` 存的是绝对像素，换分辨率/重置 override 后不会自动失效（只有 `jj_ver < 10` 的迁移会清，`JjVision.kt:62-71`）。换屏必须先「清除标定」再重标。
  2. **硬编码按钮常量**：`AutoDriver.kt:42-45` `BTN_REMATCH_X=621f / BTN_REMATCH_Y=2435f / BTN_START_X=617f / BTN_START_Y=1869f` 注释写「1240×2772 实测：预览 (413,1560) × 1.505」。它们只在颜色定位失败时兜底（`AutoDriver.kt:1143/1165`）。在 1145×2560 下比例是 `1145/1240 = 0.92339`、`2560/2772 = 0.92352`，直接用会偏 7.7%（约 47 px / 更可能点空）。修法：`val kx = dm.widthPixels / 1240f; val ky = dm.heightPixels / 2772f`，或 `val pt` 兜底时乘 `dm.widthPixels/1240f`。
- 若极端机型出现「截图尺寸 ≠ 逻辑屏尺寸」，兜底做法是 `gx = x_img * dm.widthPixels / bmp.width`、`gy = y_img * dm.heightPixels / bmp.height`；当前 `AutoReader` 没有这条日志判据，可加一行 `if (w != dm.widthPixels) LogFile.w(...)` 观测。**当前 1145×2560 实测不需要。**

---

## 3. Q3 · FloatPanel 「标定」按钮：点 4 个角 → `setCorners` → SharedPreferences

结论：**已经实现并可用；不需要新增。** 当前实现比任务的「纯手动 4 角」多了一步自动定位优先，手动 4 角作为失败兜底。

现状代码（`FloatPanel.kt`）：

| 功能 | 位置 | 行为 |
| --- | --- | --- |
| 浮窗按钮 | `:505-513` | `smallBtn(Calib.label()) { … Calib.onClick(ctx) }`；`Calib.label()` 返回 `"标定✓"` / `"标定"`，监听刷新文字 |
| 入口分发 | `Calib.onClick(ctx)` `:1047-1055` | 未标定 → `autoCalibrate(c, true)`（自动找 9×10 网格）；已取角未学开局（pending）→ `learnNow(c)`；已标定 → `showMenu(c)` |
| 全自动定位 | `Calib.autoCalibrate` `:1061-1135` | `FloatHost.forceHide()` → `AutoReader.grabBitmapEx` → `getPixels` → `JjVision.autoCalibrate(px,w,h)` → 成功 `setCorners` 落盘 + `pending=true`；失败且 `fallbackPick=true` 自动进 `startPick` |
| 手动取 4 点 | `Calib.startPick` `:1171-1235` | 建全屏 overlay（`TYPE_APPLICATION_OVERLAY`，`MATCH_PARENT`），提示「①左上 → ②右上 → ③右下 → ④左下」；`PickView.onTouchEvent` `:1474-1492` 在 `ACTION_DOWN` 记 `e.rawX/e.rawY`，满 4 点 `post { done }` |
| 存四角 | `Calib.onPicked` `:1237-1260` | `JjVision.setCorners(a[0..7])`；成功后 `float_panel / jjLearnPending = true` |
| 持久化 | `JjVision.setCorners` `:120-142` | 校验 8 个有限 float → `engine.setCorners(copy)` → 写 `SharedPreferences("jj_vision")` 的 `"jj_corners"`：`copy.joinToString(",")`，`.commit()` |
| 学开局底图 | `Calib.learnNow` `:1265-1334` | 抓帧 → `getPixels` → `JjVision.learnFrom(px,w,h)` → `engine.learnBoard`（`JjEngine.kt:137`）→ `learned && ok` 才清 `jjLearnPending`；模板存 `filesDir/jj_templates.bin`（`JjVision.kt:206-212`） |
| 菜单 | `Calib.showMenu` `:1337-1395` | 学习开局 / 自动定位 / 手动标定（取 4 点）/ 清除标定 |
| 清除 | `Calib.clear` `:1397-1412` | `JjVision.clearCorners()`（`:154`，删 `jj_corners`）+ `jjLearnPending=false` |
| 主界面按钮 | `MainActivity.kt:556-561` | 同一个 `Calib.onClick(ctx)` / `Calib.clear(ctx)` |

**如果要严格按任务描述「点进去直接依次点 4 角（不要自动定位）」**：只改 `Calib.onClick`（`FloatPanel.kt:1047-1055`）的首支，把 `!JjVision.hasCorners() -> autoCalibrate(c, true)` 改成 `!JjVision.hasCorners() -> startPick(c)`。其余函数（`startPick / onPicked / learnNow / showMenu / clear / PickView`）都不用动。风险：低；注意未标定时用户以为点了就等识别，需要保留 `HintBus` 提示。

注意 `Calib.label()/status()` 读写的是 `FloatPanel` 的 `float_panel` 偏好；四角本身在 `jj_vision` 偏好。两个 key 别合并错。

---

## 4. Q4 · 去掉 3.1（ClockJudge / 计时牌 OCR / 头像环）连带影响

结论：**已经删干净。当前 `app/` + `engine/` 全仓 grep 以下符号只命中 1 处注释，代码调用点 = 0：**

```
ClockJudge | ClockReader | ClockTemplates | clockBand | updateClocks |
redClockMoving | blackClockMoving | turnByClock | glowSide | greenPixels
→ 唯一命中：AutoReader.kt:14（注释「旧 3.1 时钟（ClockJudge/ClockReader/牌/环）…全部移除」）
```

- 文件：`engine/.../vision/ClockJudge.kt`、`ClockReader.kt`、`ClockTemplates.kt` 均已不存在（`git ls-files` 无记录）。
- `Shot` 结构已无时钟字段（`AutoReader.kt:25-39`：`fen, low, w, h, grid, screenFen, mySide, recognized, stable, moveDetected, move, detail`）。
- `AutoReader.kt` 已无 `updateClocks`、`ringUpper/ringLower/ringSide`、`turnByClock`、`clockDetail`；`FloatHost.clockBand` 已删。
- `AutoDriver.kt` 已无 `clockTurn()` / `clockVerdict` / `clockBlock` 等字段与调用；轮次来源改为：`JjEngine.process` 的 `out.mySide`（`JjEngine.kt:356` `mySideDetected = if (flipped) "black" else "red"`；`:446` FEN 走子方固定填我方），`FloatPanel.kt:491-495` 用 `shot.mySide` 判红走。
- `TestBench.kt` 已删 7 个时钟落盘字段（文件头 `:24` 标注「3.1 的计时牌 / 头像环时序判定已整体删除」），保留 `mySide` 落盘（`:180`）。
- **只剩下的历史文字（可留可删，不影响编译）**：`AutoReader.kt:14`、`AutoDriver.kt:114-126/728/741/786/1654`、`FloatPanel.kt:271/535-536/553/710-712/845-846/875/950`、`AutoPlayer.kt:77-78/213-215/228-232/318/331`、`TestBench.kt:24`、`TestShowActivity.kt:30`。这些注释描述的是旧的浮窗夹取历史，改代码时别被误导成「还有计时牌逻辑」。
- **旧台架脚本已失效**：`tools/bench.py`（头部仍断言 `top/bot/ring/turn` 七张图的计时牌读数）、`tools/clockprobe*.js|py`、`tools/doc-append-clocks.js`、`tools/patch-clocks.js` 全是 3.1 时代的；重跑 `bench.py` 会去读不存在的字段，属于死工具。要留就留，要删可随清理一起删。
- **Manifest 不受影响**：`FOREGROUND_SERVICE_MEDIA_PROJECTION` 是 `CaptureService`（MediaProjection 连读）用的，与 3.1 无关。

---

## 5. Q5 · 哪些文件可以整个删掉（以当前树为准）

### 5.1 已经删掉的（不在树里，无需再动）

`engine/.../vision/BoardVision.kt`、`ClockJudge.kt`、`ClockReader.kt`、`ClockTemplates.kt`、`DiscGrid.kt`、`Tracker.kt`、`PieceNet.kt`、`PieceNetOnnx.kt`、`FrameGate.kt`、`engine/src/test/.../FrameGateTest.kt`、`app/.../TemplateStore.kt`。

### 5.2 现在可删（零引用、不影响 APK）

| 文件 | 大小 | 依据 |
| --- | --- | --- |
| `engine/src/main/kotlin/xq/vision/jj/JjAutoGridCheck.kt` | 4,637 B | 独立 JVM `main` 自检（`java.io.File`/`exitProcess`），全仓 0 引用 |
| `engine/src/main/kotlin/xq/vision/jj/JjOpenCheck.kt` | 8,801 B | 独立 JVM `main` 自检（单张 rgba 离线检查），0 引用（0.3.14 新增，仅命令行用） |
| `engine/src/main/kotlin/xq/vision/jj/JjRecogCheck.kt` | 9,055 B | `object JjRecogCheck` 自检，0 外部引用 |
| `engine/src/main/kotlin/xq/vision/jj/JjUserCheck.kt` | 6,688 B | 独立 JVM `main` 自检，0 引用 |
| `engine/src/main/kotlin/xq/Cli.kt` | 9,736 B | 独立 `main` 命令行棋盘工具，app/engine 0 代码引用（想保留 CLI 就不删） |
| `app/src/main/assets/tpl/pieces.bin` | 1,179,912 B | 旧 BoardVision 棋子模板资源；`TemplateStore.kt` 已删，全仓 grep `pieces.bin` 0 引用（只剩 Pikafish 的 `poscache.txt` / `pik/pikafish.nnue` 在用） |
| `app/src/main/java/com/xq/assist/*.bak-*`（20 个）与 `engine/.../jj/JjRecognizer.kt.bak-before-facegate` | 约 1.3 MB | 未跟踪的旧备份，不参与编译；`git status` 里全是 `??` |
| 旧 3.1 台架脚本：`tools/bench.py`、`tools/clockprobe*.{js,py}`、`tools/doc-append-clocks.js`、`tools/patch-clocks.js` | — | 断言字段已不存在；删或归档到 `tools/old/` |

### 5.3 必须保留（名字像旧东西但仍在用）

- `engine/.../vision/jj/JjTypes.kt`：文件名无人 import，但里面是 `JjSample`/`JjBgModel` 等数据类，`JjRecognizer` 靠它编译 —— **不能删**。
- `engine/.../vision/jj/JjVerify.kt`：被 `engine/build.gradle.kts` 的 Gradle 任务 `verifyJj`（`mainClass = "xq.vision.jj.JjVerifyKt"`）调用。要留金标准校验就留它；删文件必须同时删 `verifyJj` 任务。
- `engine/.../vision/jj/{JjEngine,JjRecognizer,JjCodes,JjGridMap,JjAutoGrid,JjTracker,JjTemplates}.kt`、`vision/BoardGrid.kt`：B 路线主链。
- `app/.../CaptureService.kt`：**仍活着**。`MainActivity.kt:301-307` 自动落子读它 `lastGrid`，`:346-362` 请求 MediaProjection 授权，`:487-493` 「连读/停读」按钮；Manifest `:41-44` 有 `<service>` 声明，`:6` 有 `FOREGROUND_SERVICE_MEDIA_PROJECTION`。它已改用 `JjVision.read`（`CaptureService.kt:113`）。要删它必须同时改 MainActivity 三处 + Manifest 的 service 与权限；风险：中（主界面「连读」功能消失）。
- `app/.../OverlayService.kt`：包含 `HintBus`（浮窗提示通道，被 `FloatPanel`/`Calib` 大量使用）+ 一个兼容 service 壳，Manifest 有声明 —— 不能按「旧文件」删。
- `app/.../KeepAliveService.kt`：`AutoDriver.kt:263/286` 启停，防 ColorOS 冻结。
- `TestShowActivity.kt` / `TestBench.kt`：设备端测试台，Manifest 声明；保留。

---

## 6. 逐文件表（当前状态 · 交付主体）

> 基准路径 `E:\system\Desktop\xq2\`。状态只有 **保留 / 保留+小改 / 改造 / 删除**；「B 路线主链」均已就位，本表是「现在还剩什么可做」。

| 文件 | 保留/改造/删除 | 具体改什么 | 风险 |
| --- | --- | --- | --- |
| `app/src/main/java/com/xq/assist/AutoReader.kt` | **保留** | 已用 `getPixels → JjVision.read(IntArray)`（`:311-327`），`Shot.grid = gridFromCorners(flipped)`（`:332`）；无需改造。可选：删 `:13-14` 的旧 3.1 注释 | 低；`readOnce` 是 300+ 行历史兜底，别重写 |
| `app/src/main/java/com/xq/assist/AutoPlayer.kt` | **保留** | 抓屏 `ARGB_8888`（`:397`）、`tap` 屏幕坐标（`:459`）、`points/playMove`（`:547-576`）均已是 B 路线形态；无需改造。可选：更新 `:24` 类头注释（写的是 MediaProjection） | 低；`tap` 与 `points` 是落子唯一出口，别动签名 |
| `app/src/main/java/com/xq/assist/AutoDriver.kt` | **保留 + 小改（可选）** | 落子链路已对：`play`（`:1547-1573`）用 `shot.grid` + `from/to`；翻转由 `BoardGrid.flipped` 处理（`:2061`）。唯一建议改：`BTN_REMATCH_X/Y`、`BTN_START_X/Y`（`:42-45`）在 1145×2560 override 下偏 7.7%，兜底点击前按 `dm.widthPixels/1240f`、`dm.heightPixels/2772f` 缩放 | 低（只影响颜色定位失败时的兜底）；主循环状态机不要动 |
| `app/src/main/java/com/xq/assist/FloatPanel.kt` | **保留** | 标定 UI 已完整：按钮 `:505-513`、`Calib.onClick :1047`、`autoCalibrate :1061`、`startPick :1171`、`PickView :1416`、`onPicked :1237`、`learnNow :1265`、`showMenu :1337`、`clear :1397`；四角落盘走 `JjVision.setCorners`。仅当产品要求「手动四角优先」时改 `onClick` 首支 `autoCalibrate(c,true) → startPick(c)` | 低；底部横条位置/夹取逻辑是 12-08 真机调过的（注释里大量 y 坐标），别顺手改 |
| `app/src/main/java/com/xq/assist/JjVision.kt` | **保留** | B 路线桥：`read :166`、`learnFrom :199`、`autoCalibrate :183`、`gridFromCorners :228`、`points :246`、`occludeFrom :252`、`setCorners :120`（写 `jj_vision/jj_corners`）。可改进：给角点加「屏幕尺寸指纹」，`w/h` 变化时自动清角点（当前仅 `jj_ver<10` 才清） | 中：改角点失效逻辑会让用户重标，需提示 |
| `app/src/main/java/com/xq/assist/CaptureService.kt` | **保留（或整删，二选一）** | 主界面「连读」走 MediaProjection（仍用 `JjVision.read`）。若确定砍掉主界面连读：删本文件 + `MainActivity.kt:301-307, 346-362, 487-493` 的引用 + `AndroidManifest.xml:6, 41-44` 的权限与 service；否则保持不动 | 中：删除会去掉「连读」入口，且 MainActivity 需同步改 |
| `app/src/main/java/com/xq/assist/MainActivity.kt` | **保留** | 已接 `JjVision.attach`（`:370`）、`Calib.onClick/clear`（`:556-561`）、`AutoReader.readOnce`（`:477`）。无需为 B 路线改造 | 低 |
| `app/src/main/java/com/xq/assist/Adviser.kt` `BoardCanvas.kt` `Scorer.kt` `EvalBus.kt` `PikafishHost.kt` `Ponder.kt` `PosCache.kt` `ReplyBook.kt` `LogFile.kt` `LogExport.kt` `UpdateChecker.kt` `KeepAliveService.kt` `OverlayService.kt`（含 `HintBus`） | **保留** | 不依赖旧视觉；`Adviser` 只用 `xq.Position/Engine` 等 | 低 |
| `app/src/main/java/com/xq/assist/TestBench.kt` `TestShowActivity.kt` | **保留** | 设备端回归台架，已无 3.1 字段；`TestBench` 落盘 `mySide/flipped` | 低 |
| `app/src/main/AndroidManifest.xml` | **保留** | 7 个组件声明全部有引用；`largeHeap=true` 要留（注释：旧视觉峰值 120~150MB，现 `IntArray(w*h)` ≈ 11.7MB/帧仍走堆）。若删 `CaptureService` 再去掉 `:6` 权限与 `:41-44` service | 低 |
| `engine/src/main/kotlin/xq/vision/jj/JjEngine.kt` | **保留** | `setCorners :81`、`learnBoard :137`、`process :274`（`px: IntArray`）、`gridPoints :526`；`process` 产出 `mySide/engineFen/moveDetected/move` | 低 |
| `engine/src/main/kotlin/xq/vision/jj/JjRecognizer.kt` | **保留** | 识别核心，`gridPoints :227`、单应映射走 `JjGridMap` | 低 |
| `engine/src/main/kotlin/xq/vision/jj/{JjCodes,JjGridMap,JjAutoGrid,JjTracker,JjTemplates,JjTypes}.kt` | **保留** | 主链依赖（`JjTypes` 名字无人 import 但被识别器用） | 低 |
| `engine/src/main/kotlin/xq/vision/BoardGrid.kt` | **保留** | `xOf/yOf` 的 flipped 映射是落子坐标正确的关键 | 低；改动会影响所有落子 |
| `engine/src/main/kotlin/xq/vision/jj/JjVerify.kt` | **保留**（或随 `verifyJj` 任务一起删） | 金标准离线校验入口，`engine/build.gradle.kts` 的 `verifyJj` 指向它 | 低 |
| `engine/src/main/kotlin/xq/vision/jj/{JjAutoGridCheck,JjOpenCheck,JjRecogCheck,JjUserCheck}.kt` | **删除** | 独立自检 main/object，0 引用，不参与 app | 低 |
| `engine/src/main/kotlin/xq/Cli.kt` | **删除（可选）** | 独立 CLI main，0 引用；要留命令行工具就保留 | 低 |
| `engine/src/main/assets`（无）→ `app/src/main/assets/tpl/pieces.bin` | **删除** | 旧模板资源 1,179,912 B，0 引用 | 低 |
| `app/src/main/java/com/xq/assist/*.bak-*`（20 个）、`engine/.../jj/JjRecognizer.kt.bak-before-facegate` | **删除** | 未跟踪备份，约 1.3 MB | 无（未跟踪，删前仍建议留一份到仓库外） |
| `tools/bench.py`、`tools/clockprobe*.{js,py}`、`tools/doc-append-clocks.js`、`tools/patch-clocks.js` | **删除/归档** | 3.1 时代台架，字段已不存在 | 低 |
| `engine/src/main/kotlin/xq/{Board,Cli,Eval,EvalText,Explain,Notation,Opening,Reason,Repetition,Search,Threat,UciEngine}.kt` | **保留** | 棋规/搜索/记谱，被 app 的 `Position/Notation/Engine/UciEngine/PikafishHost` 使用 | — |
| `pc/src/main/kotlin/xq/pc/PerpetualMain.kt` | **保留** | pc 模块入口（`perpetual` 工具）；与 app 无关，不影响 APK | — |

---

## 7. 本次核对用过的命令与原文证据

```powershell
# 提交与版本
git log -3 --format='%h %ad %s' --date=iso
# 8ea946c 2026-12-17 12:40:43 +0800 fix: 真机自动读盘全链路修通（0.3.11-0.3.14）…
# 35ab27b 2026-12-16 17:47:07 +0800 fix: 自动模式支持随时介入…
# 1c523e2 2026-12-16 17:15:03 +0800 fix: 无障碍掉线时读屏挂起 60 秒…

git show --stat eb6d71a | Select-String 'BoardVision|Clock|TemplateStore|JjVision'
# engine/src/main/kotlin/xq/vision/BoardVision.kt | 1002 ----
# engine/src/main/kotlin/xq/vision/FrameGate.kt   | 50 ----
# app/src/main/java/com/xq/assist/TemplateStore.kt | 18 -
# app/src/main/java/com/xq/assist/JjVision.kt    | 275 ++++

# 时钟符号全仓核对（app + engine）
Select-String -Path app\src\main\java\com\xq\assist\*.kt, engine\src\main\kotlin\xq\**\*.kt `
  -Pattern 'ClockJudge|ClockReader|ClockTemplates|clockBand|updateClocks|redClockMoving|turnByClock|glowSide'
# 唯一命中: AutoReader.kt:14（注释）

# 关键 API 签名
JjVision.kt:166  fun read(ctx: Context?, px: IntArray, w: Int, h: Int, live: Boolean = false): JjProcess
JjEngine.kt:274  fun process(px: IntArray, w: Int, h: Int, live: Boolean = false, nowMs: Long = ...): JjProcess
JjEngine.kt:526  fun gridPoints(): FloatArray
JjRecognizer.kt:227 fun gridPoints(): FloatArray  // 180 float, (r*9+c)*2
JjVision.kt:120  fun setCorners(c: FloatArray): Boolean  // 写 jj_vision/jj_corners
AutoPlayer.kt:397 ?.copy(Bitmap.Config.ARGB_8888, false)
AutoPlayer.kt:547 fun points(grid: BoardGrid, from: Int, to: Int): Pair<PointF, PointF>
AutoPlayer.kt:558 fun playMove(grid: BoardGrid, from: Int, to: Int, onDone: (Boolean) -> Unit)
AutoReader.kt:312 bmp.getPixels(px, 0, w, 0, 0, w, hh)
AutoReader.kt:327 val res = JjVision.read(appCtx, px, w, hh, false)
```

---

## 8. 仍未验证 / 需要真机才能确定的

| # | 项 | 现状 |
| --- | --- | --- |
| 1 | `gridPoints()`（`JjRecognizer` 单应）与 `gridFromCorners`（`BoardGrid` 中线采样）两种取点方式在落子上的偏差 | 当前落子走 `gridFromCorners`，0.3.14 真机已连续出招 28 步（提交信息）；`gridPoints()` 只用于遮挡判定，未用于点击 |
| 2 | 改 `wm size` 后旧 `jj_corners` | 不会自动失效（无尺寸指纹），需手动「清除标定」后重标——**流程风险，代码未处理** |
| 3 | `getPixels` 在手机 ART 上的单帧耗时 | 主机未测；1145×2560 分配 `IntArray(2,931,200)` ≈ 11.7 MB，当前每帧新分配 + `recycle`，GC 压力属已知项（`largeHeap=true` 已在 Manifest） |
| 4 | `BTN_*` 常量在 1145×2560 的精确落点 | 只做了比例换算（0.9234/0.9235），未改源码、未真机验证 |
| 5 | 设备未连接 | 本轮未连 adb，所有结论来自源码静态核对 + 仓库内既有提交/文档的实测记录 |
