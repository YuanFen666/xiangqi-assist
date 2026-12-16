# 路 5 · xq2diff — 「xq2 现有代码接 B 路线」的逐文件改造清单

日期：2026-12-16　范围：只读代码做分析，**只写本文件**，不改任何源码。
配套文档：`docs/B-ROUTE-PREP.md`（识别层）、`docs/B-ROUTE-ENGINE.md`（引擎层，结论：保留 Pikafish，JS 引擎不进 APK）。

---

## 0. 一句话版

**xq2 的路径跟任务书给的平面路径不一样，先纠正**：源码在 `app/src/main/java/com/xq/assist/`（package `com.xq.assist`），不在 `app/src/main/kotlin/xq/auto/`；Engine 模块在 `engine/src/main/kotlin/xq/`，但 vision 文件都在 `engine/src/main/kotlin/xq/vision/`。下文全部用实测路径。

结论四条：

1. **像素**：截下来的 Bitmap 是 ARGB_8888（`Bitmap.Config.ARGB_8888`，Skia 内部 RGBA 序），`getPixels` 拿到的 `IntArray` 是每像素 `0xAARRGGBB`、行序自上而下、截图不透明（alpha=FF，预乘与否无影响）。要喂 upstream `process(pixels, w, h)` 的扁平 RGBA `Uint8Array`（`i=(y*w+x)*4`，只读 `[i]/[i+1]/[i+2]`），需自己转：**主机实测 15.66 ms/帧（IntArray 严循环）/ 8.53 ms（写 direct ByteBuffer）**，1145×2560 输出 11.7 MB/帧；手机 ART 按 2–3× 估约 30–45 ms/帧（未真机实测，是清单里第二个待验点）。
2. **点击坐标**：xq2 **全仓没有任何缩放**，`AutoPlayer` 把 `grid.xOf/yOf`（截图位图像素坐标）直接喂 `dispatchGesture`（屏幕坐标），两者只在「抓图分辨率 = 逻辑屏分辨率」时相等。override 期间 `getRealMetrics` 返回 1145×2560（=截图尺寸=逻辑屏=手势坐标系，代码里 `dm.widthPixels*0.226=259/1145`、`dm.heightPixels*0.8922=2284/2560` 可证），所以 **`gridPoints()` 返回的像素坐标可以直接用于点击，不需要乘 1240/1145**。**但有一个必做的坐标旋转**：`process` 给的 `from/to` 是引擎坐标（红恒在下），玩家执黑（`flipped=true`）时要先转回屏幕格 `screenSq = (9 - r)*9 + (8 - c)` 再取 `gridPoints()`。硬编码按钮常量 `BTN_REMATCH_X=621f / BTN_REMATCH_Y=2435f / BTN_START_X=617f / BTN_START_Y=1869f`（1240×2772 实测）在 override 下会偏 7.7%，只剩「颜色定位失败兜底」一条路能用，要按 dm 比例换算。
3. **ClockJudge / 计时牌 / 头像环（3.1）整体去除**：牵连 `AutoReader` 的 7 个字段 + `updateClocks` + `glowSide/greenPixels`、`AutoDriver` 的 4 个字段 + `clockTurn()` + 5 处调用、`FloatPanel` 的 `FloatHost.clockBand` + `pause()` 里那一段、`TestBench` 的 7 个落盘字段；engine 侧 `ClockJudge.kt / ClockReader.kt / ClockTemplates.kt` 三个文件整个删。轮次依据改由 `process` 的 `mySide`（永远我方）提供。
4. **纯删文件**：vision 侧 8 个 + app 侧 2 个 + 3 个 assets（详见 §5），但 **删除动作排在 B 路线跑通之后**，清单里按「先并跑、再删」排。

---

## 1. Q1 · 像素格式、行序、预乘、转换开销

### 1.1 抓下来的 Bitmap 是什么

| 事实 | 证据 |
| --- | --- |
| 抓图入口 | `AutoTapService.shoot`（`autoplayer` 文件路径 `AutoPlayer.kt:373` 起）调 `AccessibilityService.takeScreenshot(displayId, executor, callback)` |
| 回调里拷贝一次 | `Bitmap.wrapHardwareBuffer(res.hardwareBuffer, res.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)`，随后 `res.hardwareBuffer.close()`；callback 外有三道闸：`shotPending` 计数、`SHOT_MIN_INTERVAL_MS=333`、`SHOT_DEAD_MS` 卡死复位 |
| 拿图 | `AutoReader.grabBitmap`（`AutoReader.kt:934`）：`svc.shoot` + `FloatHost.pause()`（抓图时藏浮窗）+ 9 秒超时 |
| 读像素 | `AutoReader.readOnce`（`AutoReader.kt:1084`）主路径约 `:1310-1345`：`val w = bmp.width; val hh = bmp.height`；横屏 `if (w > hh) { …拒… }`；`val px = IntArray(w * hh)`；`bmp.getPixels(px, 0, w, 0, 0, w, hh)`；`bmp.recycle()`；`lastPx = px`（给 dump 用） |
| 颜色空间 | 截图 Bitmap 是 `Config.ARGB_8888`（`getPixels` 已转成 0xAARRGGBB 的 int，不透明，alpha=0xFF，预乘与否对 RGB 无影响）；`dumpFailFrame` 里另建 `createBitmap(..., Bitmap.Config.ARGB_8888)` 仅做取证 |
| 行序 | `getPixels(px, 0, w, 0, 0, w, hh)` 是自上而下（行 0 = 屏幕顶）、每行从左到右；一维下标 `y*w + x` |
| 已写死的假设 | `AutoReader.kt:235/281`（dump）、`:306` 等全按 `px[y*w+x]` int 取色 |

### 1.2 B 路线要的像素形态

`vendor/jjcheat/dist/engine.js` 里读像素是 `const R = pixels[i], G = pixels[i + 1], B = pixels[i + 2]`（`engine.js:1946, 2258, 2305, 2897, 2966, 3775, 3798`；灰度转换在 `:2633, :3034`）。即：

- `pixels` 是 **扁平 RGBA 字节数组**（`Uint8Array` 或任何下标可读的数组），步长 4，下标 `i = (y*w + x)*4`；
- 行序同屏幕（顶行在前），与 `getPixels` 一致，**不用翻行**；
- 只要 `[i], [i+1], [i+2]` 三个字节，alpha 不读（可写 255）。

### 1.3 转换实现与实测开销

`IntArray(w*hh)`（ARGB int）→ `ByteArray(w*hh*4)`（RGBA）两次实测（主机 JVM 21，`C:\Program Files\Microsoft\jdk-21.0.13.21-hotspot\bin\java.exe`，1145×2560=2,931,200 像素，各跑 5 次取最优）：

| 写法 | 耗时 | 说明 |
| --- | --- | --- |
| 严循环 `for i in 0 until n { px[i] = … }` 拆 int 到 4 字节 | **15.66 ms** | 2.93M 像素/帧，最笨也最稳 |
| 写 `ByteBuffer.allocateDirect(n*4)` / 大数组顺序写 | **8.53 ms** | 绑定内存带宽上限 |
| 输出体积 | **11,724,800 字节 / 帧** | 每帧 11.7 MB，GC 压力要算进去 |
| 手机 ART 估 | **约 30–45 ms / 帧** | 主机 2–3× 经验系数，**未真机实测** |

**建议**：复用同一个 `ByteArray(w*hh*4)`（或一块 direct ByteBuffer），别每帧 `ByteArray(11.7MB)`，否则 GC 抖动比转换本身贵；帧率本来就是 333ms 一帧，30–45 ms 可接受；若想省掉转换：`bmp.copyPixelsToBuffer(ByteBuffer)` 一次 memcpy 后是 native 序（Skia ARGB_8888 ≡ RGBA8888，可查 AOSP `Bitmap.Config.ARGB_8888` 的 `kRGBA_8888_SkColorType`），但**这是待真机验证的字节序**（拿一帧已知颜色的角像素自检：读出来 `(i,i+1,i+2)` 是不是 R,G,B），验不过就退回循环。

注意：换 B 路线后 `AutoReader` 现有的 `cellFinger(:527)/finger(:490)/diffCount(:512)/stripFinger(:632)/coverRatio(:659)/occInBand(:677)/glowSide(:879)/greenPixels(:896)` 这一大票 int[]-像素分析全部作废，可随旧视觉管线一起删（见 §6）。

---

## 2. Q2 · 点击坐标：现在怎么算，B 路线怎么接

### 2.1 现状链路（实测）

1. `AutoPlayer.points(grid: BoardVision.Grid, from: Int, to: Int): Pair<PointF, PointF>`（`AutoPlayer.kt:541`）：
   - `PointF(jitter(grid.xOf(from % 9)), jitter(grid.yOf(from / 9)))`，同法算 `to`；
   - `jitter` 是 ±8 px 随机(`nextFloat()*16f - 8f`)。
   - 注释原文：「屏幕坐标下的两个落点」。
2. `AutoPlayer.playMove(grid, from, to, onDone)`（`AutoPlayer.kt:552`）：`points` → `FloatHost.pause()` → `tap(p1.x,p1.y, holdMs=80)` → `main.postDelayed(tapGapNow 随机 300–420ms)` 后 `tap(p2.x,p2.y)` → `FloatHost.resume()` → `onDone(true)`。
3. `AutoPlayer.tap(x, y, holdMs, then)`（`AutoPlayer.kt:453`）：`GestureDescription.StrokeDescription(Path().moveTo(x,y), 0, holdMs)` → `dispatchGesture(…, null, null)`。**直接吃屏幕坐标，没有任何换算**。
4. `AutoPlayer.kt:24` 的类头注释写死了前提：「dispatchGesture 用的是屏幕坐标（物理像素），和 MediaProjection 抓到的图像坐标只有在『抓图分辨率 = 屏幕分辨率』时才一一对应 ⇒ 抓图必须用全分辨率」。

### 2.2 「截图 1145×2560 vs 物理屏 1240×2772」到底要不要换算

查证结果：**不需要，代码里压根就没有换算。**

- `FloatPanel.screenMetrics()`（`FloatPanel.kt:239`）用 `wm.defaultDisplay.getRealMetrics(out)`（竖屏摆正）。`show()` 里几处用 `dm.widthPixels/density`、`dm.heightPixels` 算横条贴底位置，另有 `dm.widthPixels*0.226 = 259/1145`、`dm.heightPixels*0.8922 = 2284/2560` 两个常数（`FloatPanel.kt:284-293` 附近），恰好说明 **override（`wm size 1145x2560`）期间 `getRealMetrics` 返回的就是 1145×2560**，不是物理 1240×2772。
- `takeScreenshot` 抓到的 Bitmap 尺寸 = 逻辑显示尺寸（该系统服务内部就是按 display 逻辑尺寸缩放的），等于 `dm.widthPixels × dm.heightPixels`（override 后 1145×2560，reset 后回到 1240×2772）。
- `dispatchGesture` 的坐标空间也是当前逻辑显示坐标（override 后同样 1145×2560）。
- 所以：`gridPoints()` 返回的 `Float32Array(180)`（`engine.js:2809-2823`，`index=(r*9+c)*2`，r 0..9 自上而下、c 0..8 自左而右，由 `corners=[左上,右上,右下,左下]` 双线性插值得到）**就是该帧图像像素坐标系 = 屏幕坐标系**，直接喂 `tap(x, y)` 即可。
- 实测佐证：原生 1240×2772 下 `AutoPlayer` 点击（不缩放的）落子已成功（文档 `progress-float.md` 有「下一手 卒4进1 走成验证了」）。
- **唯一需要换算的兜底**：如果哪天抓图被降采样（`resize`），或 `takeScreenshot` 在某机型返回跟逻辑尺寸不一致的图，则 `gestureX = x_img * dm.widthPixels / bmp.width`、`gestureY = y_img * dm.heightPixels / bmp.height`。给个现成判据：在 `readOnce` 里 `if (w != dm.widthPixels) 记日志` 即可暴露。
- **真正会偏的是两个硬编码按钮常量**：`AutoDriver.kt:41-44` 的 `BTN_REMATCH_X=621f / BTN_REMATCH_Y=2435f / BTN_START_X=617f / BTN_START_Y=1869f`（注释「1240×2772 实测：预览 (413,1560) × 1.505」）。它们只在 `findStartButton/findGreenButton` 颜色定位失败时用作兜底（`AutoDriver.kt:1222, 1244`）。override 期间（1145×2560）应 ×0.9234 或改成 `按 dm.widthPixels/1240f` 动态算。

### 2.3 B 路线的坐标映射（必做，别搞反）

- `process` 输出的 `from/to`（`engine.js:4925-4926`, `4941-4942`）来自 `analyzeFen`/`analyze` 的结果，**引擎坐标**：红恒在下。`engine.js:4826` `engCodes = session.flipped ? flipCodes(cls.codes) : cls.codes` 后喂引擎；`flipCodes` 做 180° 旋转（`r' = 9 - r, c' = 8 - c`，`engine.js:4124-4128` 附近）。
- `gridPoints()` 的标定角是**屏幕序**（左上角是 `p00` 即屏幕左上）。所以：
  - `flipped == false`（玩家执红）：`screenSq = sq`；
  - `flipped == true`（玩家执黑，屏幕下排是黑）：`screenSq = (9 - sq/9)*9 + (8 - sq%9)`。
- `session.flipped` 是每帧重判的（`engine.js:4726` 起，用帅/将/仕/相位置投票，需连续 2 帧一致），**不要缓存在 Kotlin 侧猜**——直接读 `process` 输出（或让它返回 `flipped` 字段/用 `out.mySide === 'black'` 推断）。
- 取点：`pts[(screenSq)*2]`, `pts[(screenSq)*2+1]`（`Float32Array(180)` 布局），再加 ±8 px 抖动、`holdMs=80` 点两下。
- 另一条可选路：直接用 `out.suggest`（ucci 字符串）+ `JJEngine.isLegalMove` 之类从方块名字反算行列——但 upstream 的 ucci 行号是「屏幕行」（黑顶=0）这一点已由 `B-ROUTE-ENGINE.md §5` 实测确认，与 `screenSq` 同序，可作二次校验。

**风险（Q2 唯一未验项）**：`gridPoints()` 在 1145×2560 真截图上的落点是否落在棋子正中（`setCorners` 标定 + `learnBoard` 之后应该准，但没在真机上点过）。验证方法：看过 `process` 的 90 点分布，与棋盘点位叠加目检（可离线画图到 png）。

---

## 3. Q3 · FloatPanel 加「标定」按钮的改法

### 3.1 要碰的函数清单

| 函数/位置 | 现在干什么 | 改成什么 |
| --- | --- | --- |
| `FloatPanel.show()`（`FloatPanel.kt:265`） | 建 `LinearLayout` 卡片：标题行 + 正文 `MaxScrollView` + 底部一行按钮，`smallBtn()` 工厂函数每个按钮 `weight=1, marginEnd=dp(3)` | 在按钮行里加第 N 个 `smallBtn("标定") { startCalibration() }`；按钮行已有 `btnAuto(:421)`、`btnRead(:438)`、`btnHint(:452)`、`btnThink(:461)`；注意 `linear` 行现在放得下几个由 density 决定，必要时把按钮行改成 `HorizontalScrollView`（低风险） |
| `FloatPanel.smallBtn(label, on)`（`FloatPanel.kt:404`） | 造 `TextView` 样式的按钮 | 不用改，直接复用 |
| **新增** `startCalibration()`（FloatPanel 或新文件 `Calibration.kt`） | 打开全屏透明触摸层（`TYPE_ACCESSIBILITY_OVERLAY` / `TYPE_APPLICATION_OVERLAY`，WrapContent 或 MATCH），依次收 4 个落点 | 每点一次把点画个圈标序号，第 4 点后把 `[tl, tr, br, bl]` 的 `FloatArray(8)`（屏幕像素）交给 `JjVision.setCorners(...)`，并写入 `prefs`（同 `FloatPanel` 用的 `"float_panel"` 或新建 `"xq_calib"`） |
| `FloatPanel.hide()`（`:913`）/`setHidden()`（`:753`） | 显隐浮窗 | 标定期间需把浮窗藏掉（用户要看到整个棋盘），用现成 `hide()/setHidden(true)`，标定完 `resume()` |
| `FloatHost.pause()/resume()`（`:108`/`:137`） | 抓图时藏浮窗；`pause()` 用 `boardRect` 与 `clockBand` 判是否遮挡 | B 路线保留 `boardRect` 逻辑（浮窗不遮棋盘），**删 clockBand 那一段**（见 §4） |
| `AutoReader.finish()` 里 `FloatHost.boardRect = Rect(xs[0]-40, ys[0]-40, xs[8]+40, ys[9]+40)`（`AutoReader.kt:1123`） | 用旧 `BoardVision.Grid` 的 xs/ys 算棋盘外接矩形 | B 路线改用 `gridPoints()` 的 min/max（或 `corners` 四点 min/max）±40 算外接矩形；删 `:1142` 的 `clockBand` 赋值 |

### 3.2 标定流程的落地细节

1. 用户点「标定」→ 进入全屏取点层，提示「依次点棋盘 4 个角：左上 → 右上 → 右下 → 左下」；
2. 取 4 点（`MotionEvent.getRawX/getRawY` 即屏幕像素，与截图/手势同坐标系，**不用换算**）；
3. 调 JS 桥：`JJEngine.setCorners([[x1,y1],[x2,y2],[x3,y3],[x4,y4]])`（顺序 `[左上, 右上, 右下, 左下]`，`B-ROUTE-PREP` §6.4 已确认）；
4. 调一次 `learnBoard(px, w, h)`（需一帧当前截图；`learnBoard` 的入参签名从 upstream 读，是 `(pixels, w, h)` 或带 `baseCorners`），拿到模板；
5. 持久化：`SharedPreferences` 存 4 点 `FloatArray(8)`；**upstream 没有 `exportTemplates/importTemplates`**（那是 Oxmaner 才有），要持久化就得自己序列化 recognizer 状态（`session.recognizer` 里 `templates/背景/阈值`），或者接受「每次开局重新 `learnBoard` 一次」（B-ROUTE-PREP §6.4 已给结论）。第一版建议：只存 4 角，开局首帧重学一次 `learnBoard`（最省事）；
6. 标定完立即用当前帧跑一次 `process` 做自检：结果 `recognized==0/fen==""` 就提示重标（可加一个「试读」按钮）。

---

## 4. Q4 · 去掉 3.1（ClockJudge / 计时牌 / 头像环）的连带调用点（全量）

按文件列，行号以当前工作区为准。

### 4.1 `engine/.../xq/vision/`（整文件删）

- `ClockJudge.kt`（整个类，3.1 计时牌状态机）
- `ClockReader.kt`（`geomOf(g)`、`readPill`、`readRing` 等 OCR/环读数）
- `ClockTemplates.kt`（OCR 模板）

grep 证实：仅这三文件互相引用；app 侧只 `AutoReader`、`FloatPanel`（注释）、`TestBench`（注释+落盘）引用。

### 4.2 `app/.../com/xq/assist/AutoReader.kt`

| 行 | 符号/内容 | 处置 |
| --- | --- | --- |
| 606, 610 | `redClockMoving`, `blackClockMoving` | 删 |
| 619, 623 | `redClockSeen`, `blackClockSeen` | 删 |
| 717 | `clockJudge` 字段 | 删 |
| 721, 726 | `topClockText`, `botClockText` | 删（`Shot` 里如带需一起删） |
| 729–734 附近 | `ringUpper`, `ringLower`, `ringSide` 等 | 删 |
| 744 | `turnByClock` | 删（改由 `process.mySide`） |
| 749 | `clockDetail` | 删（状态串里一并改） |
| 752–877 | `updateClocks(px, w, h, g)` 整函数 | 删 |
| 879 / 896 | `glowSide()` / `greenPixels()`（亮色/绿点判走子） | B 路线用不上，删（`Shot.glowSide` 与 `AutoDriver` 10 处引用一起处理） |
| 1351 | `readOnce` 里「识别槽满」分支调 `updateClocks(...)` | 删该调用 |
| 1386 | `readOnce` 里 `updateClocks(px, w, h, …)` | 删 |
| 1563 | `readOnce` 尾段 `updateClocks(...)` | 删 |
| 1131 | `finish()` 里 `ClockReader.geomOf(g)` 算 `clockBand` | 删（整段 try） |
| 1142 | `FloatHost.clockBand = Rect(0, y0, 100000, y1)` | 删 |
| 467–486 | `resetCache()` 里 `clockJudge.reset()`(:479) + 清 6 个时钟字段 | 删对应行 |

### 4.3 `app/.../com/xq/assist/AutoDriver.kt`

| 行 | 符号/内容 | 处置 |
| --- | --- | --- |
| 169, 170, 173, 176 | `clockRun`, `clockLast`, `clockVerdict`, `clockBlock` 字段 | 删 |
| 259–262 | `start()` 里重置上述字段 | 删 |
| 728–729 | `step()` 里 `clockVerdict = clockTurn()` 及拦截 | 删（或恒为 0 保留字段最省事——**推荐先把它置 0 再删**，降低一次性改动面） |
| 741–747 | `step()` 里用 `clockVerdict` 改判 `turnFor` | 删 |
| 760–761 | 「执黑等红方先走」用 `clockVerdict` | 删 |
| 795–798 | `needOppMove` 放行用 `clockVerdict` | 删 |
| 809 | 超时日志嵌 `clockDetail` | 删字段引用 |
| 822, 868 | 状态串/日志拼 `AutoReader.clockDetail`、`FloatHost.overlapInfo()` | 只删 `clockDetail` 部分 |
| 1629–1655 | `clockTurn()` 整函数 | 删 |
| 1664–1672 | `play()` 里 `if (clockVerdict < 0 && clockBlock < 4) {…放弃}` | 删 |
| 1618, 1660 | 注释里提到 `clockVerdict` | 改注释 |

### 4.4 `app/.../com/xq/assist/FloatPanel.kt`

| 行 | 内容 | 处置 |
| --- | --- | --- |
| 76–78 | 注释提到计时牌 | 改注释 |
| `FloatHost.clockBand`（约 :85） | `@Volatile var clockBand: Rect?` | 删 |
| `pause()`（:108）里 `clockBand` 的 intersects 判据与日志 | 浮窗「压住下计时牌就藏」 | 删；保留 `boardRect` 判据 |
| :123 附近 | `clockBand` 相关日志/注释 | 删 |
| :276 附近 | 注释提到 `clockBand` | 改注释 |

### 4.5 `app/.../com/xq/assist/TestBench.kt`

- :24 / :94 / :116 注释（计时牌相关）；
- :183–190：`f.put("topClock"/"botClock"/"ringUpper"/"ringLower"/"ringSide"/"turnByClock"/"clockDetail", AutoReader.xxx)` → 删这 7 个落盘字段；
- :196 日志 `${AutoReader.clockDetail}` → 改。

### 4.6 检查干净（已 grep 全仓，无其它引用）

`ClockJudge`/`ClockReader`/`clockBand`/`updateClocks`/`turnByClock` 在 `engine/` 与 `app/` 之外的引用为零；`TestShowActivity.kt`、`BoardCanvas.kt`、`Adviser.kt`、`Scorer.kt`、`MainActivity.kt`、`AutoPlayer.kt` 均无引用（`MainActivity` 无）。

---

## 5. Q5 · 哪些文件可以整个删掉

**前提：B 路线跑通之后才能删。**（先并跑，避免瞎删）

### 5.1 app 侧

| 文件 | 删的原因 | 连带的 gradle/assets |
| --- | --- | --- |
| `app/src/main/java/com/xq/assist/CaptureService.kt` | 只服务旧的 MediaProjection 读屏（`ImageReader` RGBA_8888 + `BoardVision.read` + `lastGrid`）；引用点：`MainActivity.kt:301-302, 346-362, 476-483`、`Manifest` 声明 | 删 `MainActivity` 里 `mpLauncher`/权限请求；删 Manifest 的 service + `FOREGROUND_SERVICE_MEDIA_PROJECTION` |
| `app/src/main/java/com/xq/assist/TemplateStore.kt` | 只为旧 `BoardVision.loadTemplates` 服务（读 `assets/tpl/pieces.bin`）；引用：`Adviser.kt:61`、`AutoDriver`、`CaptureService.kt:109`、`FloatPanel.kt:442, 490`、`MainActivity.kt:465`、`TestBench.kt:104` | 删 `assets/tpl/pieces.bin`(1,179,912 B) |
| `assets/jj_piece_model.onnx` (8,950,257 B) | 旧 `PieceNetOnnx` 的模型 | 删 |
| 旧 assets 校验 | — | 保留 `assets/pik/pikafish.nnue`、`poscache.txt`（Pikafish 用） |

### 5.2 engine 侧（`engine/src/main/kotlin/xq/vision/`）

| 文件 | 删的原因 | 谁在引用（删后需要一起清） |
| --- | --- | --- |
| `BoardVision.kt`（122,869 B） | 整体替换为 JS 引擎桥；`AutoReader` 现用的全部接口都在这（read/calibrate/occupancy/openingFenIfShape/loadTemplates/loadSkinTemplates/clearSkinTemplates/skinColor/boardColor/altGrid/lastPhases/lastLocator/lastFail/memTrace/memTraceOn/cancelAt/Cancelled/lastGlow/lastOrigin/skinTpl） | `AutoReader.kt`、`AutoPlayer.kt`（`BoardVision.Grid` 参数类型）、`AutoDriver.kt`（`Shot.grid: BoardVision.Grid`、`tpl` 字段）、`TestBench.kt`、`Cli.kt`（若用） |
| `ClockJudge.kt` / `ClockReader.kt` / `ClockTemplates.kt` | 3.1 全删 | `AutoReader`、`FloatPanel`（注释）、`TestBench` |
| `DiscGrid.kt` / `Tracker.kt` / `PieceNet.kt` / `PieceNetOnnx.kt` | 旧识别 + 追踪 + 神经网络 | 仅 `BoardVision` / `AutoReader`；删 `BoardVision` 后成孤儿 |
| `FrameGate.kt` | 仅自测 `FrameGateTest.kt` 引用，app 未用 | `FrameGateTest.kt` 同步删 |

`Cli.kt`/`Opening.kt`/`Board.kt`/其余 `xq/*.kt` 不动（`Cli.kt` 若只引旧 vision 则改掉或随删；`Opening.kt` 是开局库文本，仍被 `Cli.kt` 用，留）。

### 5.3 保留不动（别误删）

`AutoPlayer.kt`（改签名即可，不删）、`Adviser.kt`（改读屏调用）、`BoardCanvas.kt`（自绘小棋盘 UI，与 BoardVision 无关）、`Scorer.kt`（只注释提 BoardVision）、`PikafishHost.kt`、`Engine`、`EvalBus.kt`、`MainActivity.kt`（大改但保留）、`OverlayService.kt`、`KeepAliveService.kt`、`PosCache.kt`、`ReplyBook.kt`、`Ponder.kt`、`LogFile.kt`、`UpdateChecker.kt`、`Notation.kt`、`EvalText.kt`、`Explain.kt`、`Search.kt` 等。

---

## 6. 逐文件改造表（交付主体）

> 路径以仓库根 `E:\system\Desktop\xq2\` 为基准。状态：**保留** / **改造** / **删除** / **新增**。

| 文件 | 保留/改造/删除 | 具体改什么 | 风险 |
| --- | --- | --- | --- |
| `app/src/main/java/com/xq/assist/AutoReader.kt` | **改造**（核心改） | ① 保留抓屏链：`grabBitmap`（:934）、`recSlot`、`net`、`recExec`、`dumpFailFrame`、`dumpLastFrame`、`memNote`、`isAllBlack`、`showShot` 相关；② 把 `readOnce`（:1084）旧视觉部分换掉：`getPixels` 得到的 `IntArray` 转 RGBA 字节（复用缓冲，见 §1.3）→ 调新桥 `JjVision.process(rgba, w, h)`；③ `Shot` 重定义（:127）：`fen, low, w, h, gridPts: FloatArray, flipped: Boolean, mySide: String, stable: Int, moveDetected: Boolean, suggest/from/to/scoreText/mate/depth/pv`；`grid` 类型换成新 `Pts` 类（或 `BoardVision.Grid` 的替代品，含 `pts: FloatArray, flipped: Boolean`，方法 `xOf(c)/yOf(r)`、`pointOf(sq)`）；④ 删旧像素分析函数：`finger`、`diffCount`、`cellFinger`、`describeDiff`、`stripFinger`、`coverRatio`、`occInBand`、`clipBandY`、`glowSide`、`greenPixels`、`updateClocks`、`gridPlausible`、`overCount`、`resetTracker`、`trackShot`、`anchorTracker`、`stickyGrid`（:949）等；⑤ 删 3.1 时钟全部字段（§4.2）；⑥ `finish()`（:1115）：删 `ClockReader.geomOf` + `clockBand`，`boardRect` 改用 `gridPoints` 外接框 ±40；⑦ `readOnce` 的 `onResult(Shot?, detail)` 签名不变，detail 文本改成新引擎的识别状态（`recognized/fen/conf90`） | **高**：`readOnce` 是 700+ 行的大函数，里面有大量历史兜底（`armTimeout`、`stuckMs`、`retryGap`、`shootAgain`、`float hide`）；建议保留外壳，只换 `:1310–1570` 识别体，别整文件重写。转换耗时 30–45ms/帧未真机验 |
| `app/src/main/java/com/xq/assist/AutoDriver.kt` | **改造**（大）+ 删校验族 | ① 保留：主循环 `step()` 的回合状态机、`start/stop/toggle/status/heartbeat/again/finishGame/rematch/tryTap/checkSettlementOrStop/findStartButton/findGreenButton/play/verify/startPonder`；② `shot.grid` 全部改成新 `Pts`（引用：`:469, 501, 534, 548, 1679, 1686, 1695` 等，**63 处 `shot.fen` 不动**）；③ `play()`（:1657）里 `AutoPlayer.playMove(shot.grid, from, to)` → 传 `shot.gridPts + 翻转后的 screenSq`（§2.3）；④ `sideOf(g)`（:2183）/`mySide(pos)`（:2190）改读 `shot.mySide`/`g.flipped`；⑤ 删或旁路旧的「盘面二次校验/修复」函数族（B 路线 `process` 已给稳定 fen）：`plausibleFen`、`boardCells`、`cellsToFen`、`strictIllegalFen`、`legalize`、`repairOverCount`、`repaintPawn`、`plausible`、`inTransit`、`quickAcceptable`、`pieceCount`、`diffCells`、`cellDiff`、`repairTypeSwap`、`restoreToBase`、`boardToFen`、`fenDiff`、`hasBothKings`、`sideName`、`moverOf`、`sideFen`、`sameBoard`、`moverByLegalMove`、`singleMoveUcci`、`fenBoard`；⑥ 删时钟 4 字段 + `clockTurn()`（:1629）+ 5 处调用（§4.3）；⑦ `BTN_*` 常量（:41-44）改成 `按 dm` 比例；⑧ `tpl` 字段（旧模板）删；`shot.glowSide` 10 处删（不再有）；⑨ `needOppMove`/`oppCheck` 等计时代码**先保留**，确认 `mySide` 恒为「我方」后的回合判断够用再删 | **高**：`step()` 700+ 行是好几年真机踩坑堆出来的（轮次/对手反应/结算识别/复活节），别一刀切；校验族里有几处可能还兜着 `process` 的误判（如走法合法性）。建议：**先只换数据源（shot 字段/点击），保留旧校验编译通过**，跑真机看日志再删 |
| `app/src/main/java/com/xq/assist/AutoPlayer.kt` | **改造** | ① `points(grid: BoardVision.Grid, from, to)`（:541）→ `points(pts: FloatArray, screenSqFrom: Int, screenSqTo: Int)`：`PointF(pts[2*sq], pts[2*sq+1])` + jitter；② `playMove` 签名同样换 `FloatArray + sq`；③ `tap()`（:453）**不改**（已经是屏幕坐标直接派发）；④ `:24` 类头注释更新（移走「MediaProjection」的描述） | 中：改签名会连到 AutoDriver 与 MainActivity 的调用（`MainActivity` 走 `CaptureService.lastGrid` 那条路会随 CaptureService 删除一起没了，改由 AutoDriver 统一） |
| `app/src/main/java/com/xq/assist/FloatPanel.kt` | **改造** | ① 删 `FloatHost.clockBand` + `pause()` 里的判据（§4.4）；② `show()`（:265）按钮行加「标定」按钮 `smallBtn("标定"){ … }`；③ 新增 `startCalibration()` 与 4 点取点层（见 §3）；④ `FloatHost.boardRect` 改由新 `gridPoints` 外接框写入（`AutoReader.finish` 改）；⑤ `FloatHost.pause()`/`resume()` 的 `boardRect` 遮挡逻辑保留 | 中：全屏取点层要 `TYPE_ACCESSIBILITY_OVERLAY` 权限（无障碍服务已具备），注意取点时别被浮窗自己挡住（先 `setHidden(true)`） |
| `app/src/main/java/com/xq/assist/TestBench.kt` | **改造** | ① 删 7 个时钟落盘字段（§4.5）；② `Shot` 字段改名后跟着改 `f.put(...)`（`fen/low/w/h/grid{x0,x8,y0,y9,dx,dy,flipped}` → `gridPts` 摘要/`flipped`/`mySide`）；③ `TemplateStore.load` 调用删；④ 保留为「离线回归台架」：把 `shot` 序列化用于对照 `B-ROUTE-PREP` 的 phone1_dc 真值 | 低–中：TestBench 是唯一能在真机上对真值的地方，别删，改完继续用 |
| `app/src/main/java/com/xq/assist/MainActivity.kt` | **改造** | ① 删 `CaptureService` 相关：`:301-302, 346-362, 476-483`、`mpLauncher`、`MediaProjection` 权限请求、Manifest 对应声明；② 「读屏」按钮（:465 起）改调 `AutoReader.readOnce` 新签名（不再传 `List<BoardVision.Template>`）；③ `:290-305` 的「Pikafish → 自研 Engine」分支**保留**（B-ROUTE-ENGINE 结论）；④ `BoardCanvas` 喂的数据源改 `Shot`（`:444` 附近）；⑤ `:232 / 260-267` 的 `PikafishHost.analyzeMulti → Engine` 不动 | 中：MainActivity 有 900+ 行、两个布局（竖/横），改动集中在 300–500 行区间 |
| `app/src/main/java/com/xq/assist/Adviser.kt` | **改造**（小） | `:61` `AutoReader.readOnce(TemplateStore.load(c))` → `AutoReader.readOnce(null)` 或新签名（去掉模板入参） | 低 |
| `app/src/main/java/com/xq/assist/BoardCanvas.kt` | **保留** | 自绘小棋盘不依赖 BoardVision；若它画「当前识别结果」则数据来源改为 `Shot.gridPts`/`fen` | 低 |
| `app/src/main/java/com/xq/assist/Scorer.kt` | **保留** | 仅注释提到 BoardVision，无代码依赖 | 低 |
| `app/src/main/java/com/xq/assist/PikafishHost.kt` | **保留** | B-ROUTE-ENGINE 结论：保留 Pikafish；`analyze/analyzeMulti` 继续供 `AutoDriver`/`MainActivity`/`Scorer` 用 | 低 |
| `app/src/main/java/com/xq/assist/CaptureService.kt` | **删除**（跑通后） | 见 §5.1 | 中：删除前确认 `MainActivity` 已切走 |
| `app/src/main/java/com/xq/assist/TemplateStore.kt` | **删除**（跑通后） | 见 §5.1 | 低 |
| **新增** `app/src/main/java/com/xq/assist/JjVision.kt` | **新增** | B 路线桥：把 `vendor/jjcheat/dist/engine.js`（打 `redTh: 0.20` 补丁后）放 `assets/jj_engine.js`，在 Android 上起 JS 运行时（xq2 现状**无任何 JS 运行时**——`assets` 只有 pik/tpl/onnx/poscache，无 QuickJS/WebView 引用，这是 B 路线唯一新依赖，选型见 B-ROUTE-PREP）；暴露 `setCorners(corners: FloatArray)`、`learnBoard(rgba, w, h)`、`process(rgba, w, h): Shot`、`gridPoints(): FloatArray`、`analyzeTop/analyzeFen`（可选）；JNI 侧要能拿 `Float32Array` 结果 | **高**：新增第三方 JS 运行时 + 每帧 11.7MB 过桥；若 QuickJS 不能直接吃 ByteArray 需设全局 `Pixel` 再调 JS（避免 base64）。**建议第一版把 JS 序列化成纯函数 + 每帧 setGlobal('PX', buf)** |
| `assets/jj_engine.js`（新增） | **新增** | 从 `vendor/jjcheat/dist/engine.js` 拷贝，`redTh: 0.012` → `0.20`（上游 :3717 的 bug）；只留 upstream，不引 Oxmaner 581 行（B-ROUTE-PREP §6.2 结论） | 中：还要带上 `search.js/eval.js` 的打包版本（dist 已打） |
| `engine/src/main/kotlin/xq/vision/BoardVision.kt` | **删除**（跑通后） | 被 `JjVision` 取代；连带 `Engine` 里 `BoardVision` 引用 | 高：删前 `AutoReader`/`AutoPlayer`/`AutoDriver`/`TestBench` 必须全切完 |
| `engine/src/main/kotlin/xq/vision/{ClockJudge,ClockReader,ClockTemplates}.kt` | **删除** | 3.1 全去 | 低（已确认无其它引用） |
| `engine/src/main/kotlin/xq/vision/{DiscGrid,Tracker,PieceNet,PieceNetOnnx,FrameGate}.kt` | **删除**（跑通后） | 旧视觉管线内部件 | 中：先删引用方再删它们 |
| `engine/src/test/.../FrameGateTest.kt` | **删除** | 随 FrameGate | 低 |
| `app/src/main/AndroidManifest.xml` | **改造** | 删 `CaptureService` 的 `<service>` 声明与 `FOREGROUND_SERVICE_MEDIA_PROJECTION` 权限（若只在它用）；`AccessibilityService` 配置（`AutoTapService`）保留；**若**标定要独立 overlay service，则加一条（或复用现有无障碍 overlay） | 低 |
| `engine/src/main/kotlin/xq/Cli.kt` | **改造**（小） | 若引用 `BoardVision` 则改成新桥或去掉该子命令；保留其余 CLI | 低 |
| `engine/src/main/kotlin/xq/{Opening,EvalText,Notation,...}.kt` | **保留** | 无关 | — |

---

## 7. 接入顺序（建议，不代表本次要改）

1. **JjVision 桥 + assets**：`assets/jj_engine.js`（打补丁）+ 运行时 + `setCorners/learnBoard/process/gridPoints` 四个壳，先在 `TestBench` 上对 phone1_dc 真值跑通 90/90；
2. **AutoReader 换芯**：RGBA 转换 + `process` → 新 `Shot`，`readOnce(模板参数删)`；`FloatHost.boardRect` 用新点算；
3. **AutoDriver 换数据源**：`shot.grid`→`Pts`，`from/to` 翻转映射（§2.3），`AutoPlayer.points/playMove` 换签名；先保留旧校验函数编译；
4. **FloatPanel 标定按钮**（§3）；
5. **删 3.1**（§4 全表）+ `Clock*` 三文件；
6. **真机验证** `gridPoints()` 落点是否正中（Q2 唯一未验项）；
7. **最后**删 §5 的整套旧文件与 assets。

## 8. 未验证 / 待真机确认（说清楚，别当已验证）

| # | 项 | 现状 |
| --- | --- | --- |
| 1 | `gridPoints()` 像素坐标 → 真机落子点精度 | 只有在 1145×2560 截图上算过；**真机没点过** |
| 2 | 像素转换 30–45 ms/帧（手机 ART） | 主机 JVM 实测 15.66/8.53 ms，手机是估的 |
| 3 | `copyPixelsToBuffer` 走 native 序是否真 RGBA（能省掉 15ms 的循环） | **未验**（无手机）；验法：已知色像素自检 |
| 4 | JS 运行时选型（B 路线新增依赖） | 未定，见 B-ROUTE-PREP；本清单只给接口形状 |
| 5 | `process` 的 `from/to` 翻转后与 `gridPoints()` 对齐 | 由源码推得（`flipCodes` 180°、`gridPoints` 屏幕序），**未在真机验证** |
| 6 | `BTN_*` 常量在 override 下的偏移 | 由 1240×2772 实测坐标系推得 ×0.9234，未改源码 |
