# B-ROUTE-QJS：QuickJS 嵌 `vendor/jjcheat/dist/engine.js` 可行性验证

日期：2026-12-16
结论先说：**技术上走得通，但按「实时逐帧识别」落地走不通。** QuickJS 裸上下文能零依赖加载 247,885 B 的 `engine.js`，23 个导出、中文记谱都正常；但 `process` 在桌面版 qjs-ng 上实测中位 **2.7–3.0 s/帧**（V8 同机 167 ms，慢约 16 倍），手机单核不会更快。瓶颈不是像素读取，而是 `refineLowConfidence` 的 18 格模板重采样（约 1.8–1.9 s，占 75%）。只关它或把预算降到 8 会让 `phone1_dc` 的 FEN 判错（变成开局），不能简单砍。作为校准/手动分析/低频兜底可用；作为每帧都跑的识别主路线不可接受。

---

## 0. 测试环境与证据边界

- 本机没有连手机（按要求没碰 adb），**Kotlin 代码未在 Android 上编译/运行过**；API 签名是从 Maven 下载的 AAR 里 `javap` + 源码包逐行核对出来的，属「API 已核实、真机未验」。
- JS 性能用官方发布的 `qjs.exe` **quickjs-ng v0.18.0**（Windows x86_64，2025 年版本）跑同一份 `engine.js`（只打 `redTh: 0.012 → 0.20` 补丁）和同一张 `tools/tmp/emu/phone1_dc.rgba`（1145×2560 RGBA）。
- 对照的 V8 是 Node v24.22.3。硬件同一台 i5-13420H。
- 手机上的绝对值是**外推**，标「估算」的地方没有真机数字。

---

## 1. 依赖坐标、版本、arm64-v8a 产物与包体

### 1.1 推荐：`io.github.dokar3:quickjs-kt`（1.0.0-alpha13）

```kotlin
// app/build.gradle.kts
implementation("io.github.dokar3:quickjs-kt:1.0.0-alpha13")
```

- 坐标来源：GitHub `dokar3/quickjs-kt` README 的 Installation 段；Maven Central 上 Android 变体实际产物是 `io.github.dokar3:quickjs-kt-android:1.0.0-alpha13`（Gradle 元数据会自动选）。2026-12-16 实测可下载：
  `https://repo1.maven.org/maven2/io/github/dokar3/quickjs-kt-android/1.0.0-alpha13/quickjs-kt-android-1.0.0-alpha13.aar`
- AAR 共 **1,643,358 B**；内含：
  - `jni/arm64-v8a/libquickjs.so` 解包后 **852,488 B**（zip 内约 381,860 B）
  - `classes.jar` **140,474 B**
  - 其余 ABI（armeabi-v7a/x86/x86_64）也在 AAR 里，但工程 `abiFilters` 只要 arm64-v8a，不会进 APK。
- so 里的版本线索：含 `2024-02-14` 日期串，是 QuickJS-ng 系（不是 2021 老版 Bellard QuickJS）。README 写 "The latest version of QuickJS"。
- 许可证 Apache-2.0（POM）。传递依赖：`kotlin-stdlib:2.0.0`、`kotlinx-coroutines-core-jvm:1.8.1`。工程本身 Kotlin 2.0.21 + `kotlinx-coroutines-android:1.9.0`，版本向上兼容，协程不会新增一套。
- API 特点：**`Uint8Array ↔ UByteArray` 内置映射**（README「Type mappings」表），可直接把像素字节数组作为 JS typed array 传给引擎，不用 base64。
- 注意：它是 `1.0.0-alpha13`（alpha）；README 展示的 `evaluationTimeoutMillis` / `interruptEvaluation()` **在 alpha13 的 jar 里不存在**（`javap` 无此方法，源码包也无），别照 README 主分支写。

### 1.2 其它候选（都从 Maven Central 实拉 AAR 核对过）

| 坐标 / 版本 | AAR 大小 | arm64-v8a so（解包后） | classes.jar | QuickJS 版本 | 像素传法 | 评价 |
|---|---:|---:|---:|---|---|---|
| `io.github.dokar3:quickjs-kt:1.0.0-alpha13` | 1,643,358 B | 852,488 B | 140,474 B | ng 2024-02-14 线索 | **`UByteArray ↔ Uint8Array`** | ⭐首选，Kotlin 协程 API、新版引擎、alpha |
| `app.cash.quickjs:quickjs-android:0.9.2` | 1,505,720 B | 854,224 B | 6,191 B | 2021-03-27 | **没有 typed array API**，只能传 String/数字/接口代理 | 能跑，但像素只能 base64，实测解码 +1.19 s/帧，直接出局 |
| `io.github.penfeizhou:quickjs4a:0.0.3` | 2,856,248 B | 1,878,352 B | 23,756 B | BigNum 2021-03-27 | `JavaValue(byte[])` → `ArrayBuffer`，源码是一次 `ByteBuffer.allocateDirect` + `put`，**单次拷贝** | 低拷贝最好，但 so 大 2.2 倍、Java API、引擎老 |
| `io.github.taoweiji.quickjs:quickjs-android:1.4.6` | 2,097,810 B | 997,336 B（另有 239,672 B wrapper so） | 49,735 B | 2021-03-27 | 只支持 int/double/String/JSON，**无 typed array** | base64 同样 +1.19 s，不选 |
| `com.amplitude:quickjs-android:1.0.1` / `quickjs-java:1.0.1` | 只有 POM，无 AAR/JAR | — | — | — | — | 不可直接用，排除 |

### 1.3 APK / 包体增量

minSdk 26、AGP 8.7.3 默认 `extractNativeLibs=false`，`.so` 在 APK 里原样存储：

- quickjs-kt：so **+852,488 B** + classes/DEX（classes.jar 140,474 B，D8 后量级相当）≈ **+0.9–1.0 MB**（arm64-v8a 单 ABI）。
- quickjs4a：so **+1,878,352 B** + classes ≈ **+1.9 MB**。
- app.cash：so **+854,224 B** + classes 6,191 B ≈ **+0.86 MB**，但像素传输不可用。

### 1.4 ArrayBuffer / Uint8Array 的「零拷贝 / 低拷贝」结论

- **没有真零拷贝**：QuickJS 的 JNI 绑定都要把 Kotlin/Java 的 byte[] 拷进 QuickJS 的 JS 值。可用的低拷贝路径：
  1. **quickjs-kt**：绑定函数返回 `UByteArray` → JS 侧自动成为 `Uint8Array`（README 类型表）。代价是一次 11.7MB 的 JNI 拷贝（估几十 ms，量级远小于 process 的秒级），**不是零拷贝，但可用**。
  2. **quickjs4a**：`JavaValue(byte[])` → `ArrayBuffer`，源码 `JavaValue.java` 里 `ByteBuffer.allocateDirect(data.length); put(data)`，也是一次拷贝，但 JS 侧可直接拿到 `ArrayBuffer`。
  3. **app.cash / taoweiji**：没有 typed array 桥，只能把 RGBA 转 base64 字符串。qjs-ng 桌面实测（`bench_b64.js`）：`phone1_dc.rgba` 11,724,800 B → base64 15,633,068 字符，**解码耗时 1,192.5 ms**（外加文本读取 100.8 ms）。还没开始 `process` 就先花 1.3 s，不可接受。
- 像素传参格式引擎侧只要求 `pixels[(y*w+x)*4]` 起 3 个通道，`Uint8Array` / `Uint8ClampedArray` 都行（全代码统一按这个索引，不读 alpha）。

---

## 2. Kotlin 最小可跑代码（quickjs-kt 1.0.0-alpha13，完整文件）

前提：把 `vendor/jjcheat/dist/engine.js`（**已改 `redTh: 0.20`**）放到 `app/src/main/assets/engine.js`。

```kotlin
package com.example.jjassist

import android.content.Context
import com.dokar.quickjs.QuickJs
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.util.concurrent.Executors

@OptIn(ExperimentalUnsignedTypes::class)
class JjQuickJs(context: Context) : Closeable {

    private val appContext = context.applicationContext

    // QuickJS 上下文必须在同一个线程上用；所有 evaluate 都串到这个单线程调度器
    private val jsDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "jj-quickjs").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val js = QuickJs.create(jsDispatcher)

    @Volatile
    private var framePixels: UByteArray? = null

    init {
        // JS 调 __frame() 时把当前帧像素以 Uint8Array 形式取走（内部一次拷贝）
        js.defineBinding("__frame") { _: Array<Any?> ->
            framePixels ?: UByteArray(0)
        }
    }

    private suspend fun evalString(code: String): String =
        withContext(jsDispatcher) { js.evaluate<String>(code) }

    suspend fun loadEngine() {
        val source = appContext.assets.open("engine.js").use { inp ->
            inp.readBytes().decodeToString()
        }
        val r = evalString(
            source + "\n; (typeof globalThis.JJEngine === 'object') ? 'ok' : 'missing'"
        )
        check(r == "ok") { "engine.js load failed: $r" }
        // 只建一次全局别名，避免每次脚本里写 const 造成顶层词法重声明
        check(evalString("globalThis.JJ = globalThis.JJEngine; 'ok'") == "ok")
    }

    /** corners: [x0,y0, x1,y1, x2,y2, x3,y3]（左上、右上、右下、左下） */
    suspend fun setCorners(corners: DoubleArray) {
        require(corners.size == 8) { "need 8 numbers" }
        val json = (0 until 4).joinToString(prefix = "[", postfix = "]") { i ->
            "[${corners[i * 2]},${corners[i * 2 + 1]}]"
        }
        val r = evalString("(function(){ JJ.setCorners($json); return 'ok'; })()")
        check(r == "ok") { "setCorners failed: $r" }
    }

    suspend fun learnBoard(pixels: ByteArray, width: Int, height: Int) {
        framePixels = pixels.toUByteArray()
        try {
            val r = evalString(
                "(function(){ globalThis.__px = __frame(); " +
                    "JJ.learnBoard(__px, $width, $height); return 'ok'; })()"
            )
            check(r == "ok") { "learnBoard failed: $r" }
        } finally {
            framePixels = null
        }
    }

    /** 返回识别后的 FEN；识别结果内部存在 JJ 单例里 */
    suspend fun process(pixels: ByteArray, width: Int, height: Int): String {
        framePixels = pixels.toUByteArray()
        try {
            val code =
                "(function(){ globalThis.__px = __frame(); " +
                    "JJ.process(__px, $width, $height, { live: true }); " +
                    "return JJ.currentFen(); })()"
            return withContext(jsDispatcher) { js.evaluate<String>(code) }
        } finally {
            framePixels = null
        }
    }

    suspend fun currentFen(): String = evalString("JJ.currentFen()")

    /** 引擎内置搜索，timeMs 下限 120；返回 JSON 字符串（bestmove/chinese/score/...） */
    suspend fun analyzeFen(timeMs: Int = 300): String =
        evalString("JSON.stringify(JJ.analyzeFen(JJ.currentFen(), $timeMs))")

    override fun close() {
        js.close()
        jsDispatcher.close()
    }
}
```

调用（放在已有协程作用域里）：

```kotlin
val jj = JjQuickJs(context)
try {
    jj.loadEngine()
    jj.setCorners(
        doubleArrayOf(
            x0, y0,
            x0 + 8 * dx, y0,
            x0 + 8 * dx, y0 + 9 * dy,
            x0, y0 + 9 * dy
        )
    )
    jj.learnBoard(rgba, width, height)   // rgba: ByteArray，长度 width*height*4
    val fen = jj.process(rgba, width, height)
    val analysisJson = jj.analyzeFen(300)
} finally {
    jj.close()
}
```

说明：
- `setCorners` 的角度是 `engine.js` 实测调用顺序（见 `vendor/probe-upstream-e2e.js`）；`learnBoard` 必须先于 `process`，否则 `process` 抛「未标定」。
- `quickjs-kt` 的 `evaluate` 是 **suspend**，且它内部只加互斥锁、不切线程；所以上面用单线程执行器 + `withContext(jsDispatcher)` 保证 QuickJS 始终同一线程。
- 每帧 `pixels.toUByteArray()` 会多复制一次（ByteArray→UByteArray）；若上游截图本来就能给 `UByteArray`，可省这一步。JS 侧 `__frame()` 再拷进 `Uint8Array` 一次。两次 11.7MB 拷贝在桌面预计几十 ms 量级，真机未量。
- `analyzeFen(300)` 是可选项，不参与识别热路径。

---

## 3. 耗时实测与 Android 量级估算

### 3.1 同机实测（qjs-ng 0.18.0 桌面）与 V8 对照

| 操作 | QuickJS 实测 | Node/V8 实测 | 倍数 / 备注 |
|---|---:|---:|---|
| 加载并 eval `engine.js` | 27–85 ms | 12.5 ms | 23 个导出都在 |
| `setCorners` | 63 ms | — | 一次性 |
| `learnBoard`（90 格 + 模板学习） | 2.0–4.6 s（多次中位约 2.4–3.1 s） | 412 ms | 约 6–7× |
| `process` 单帧 | **2.1–5.4 s，中位约 2.7–3.0 s** | **167 ms** | **约 16×** |
| `autoDetectBoard` | 0.86–1.16 s | 105 ms | 约 8–14× |
| `analyzeFen(fen, 300)` | 0.23–0.62 s | 312 ms（depth 7） | 约 1–2×，受 300ms 时间预算限制 |
| `analyzeTop(fen, 3)`（数字当 opts 被忽略，实际默认 1200ms/8 候选） | 1.39–2.02 s | 1.23 s（depth 8） | 约 1–1.6× |
| base64 解码 11.7MB 像素 | 1.19 s（另读文本 0.10 s） | — | 仅 app.cash / taoweiji 路线需要 |

注：`process` 单帧波动大（2.1–5.4 s），与机器负载有关；桌面多次测的中位数在 2.7–3.0 s。

### 3.2 `process` 内部打点（qjs-ng，一次典型运行）

| 阶段 | 耗时 | 说明 |
|---|---:|---|
| 90 格 `sampleCell` | 142–179 ms | 24×24×4 子采样/格，约 62 万次通道读 |
| `estimateGain` | 0.5–0.7 ms | 90 格 × 25 点 = 2,250 点 |
| `findPipRect` 整帧扫描 | 68–99 ms | `y+=2, x+=2`：573×1280 = 733,440 点 × 3 通道 ≈ 220 万次读 |
| **`refineLowConfidence`** | **1,777–1,930 ms** | **最大头；18 个低置信格，每格最多 8 偏移 + 4 缩放重采样，实测 18 格共 312 次 `sampleCell` 调用** |
| 其余（模板匹配 `matchCell`、分类、tracker） | 220–1,000 ms | 波动大 |
| **合计** | **2.30–3.02 s** | |

整帧像素访问量（bench1 代理计数）：`process` 约 **4,363,614 次**、`learnBoard` 同量级；远高于最初「~1M」的估计。但访问次数不等于耗时：`findPipRect` 220 万次读只花 70–100 ms，`refine` 约 150 万次读却花 1.8 s，因为后者每次都走模板匹配。

### 3.3 能不能砍（refine 预算扫描，phone1_dc）

| `refine` 预算 | `process` 中位 | FEN 是否正确 | 结论 |
|---:|---:|---|---|
| 18（默认） | 2.42 s | 对 | 必须保留的量级 |
| 12 | 2.64 s | 对 | 没有更快 |
| 8 | 1.40 s | **错**（返回开局 FEN） | 不能砍到 8 |
| 6 / 4 / 2 / 0 | 1.81 / 1.73 / 1.23 / 0.60 s | **全错**（都变开局 FEN） | 直接关掉 refine 不可行 |

- 把 `refineLowConfidence` 整个关掉（`enableLowConfRefine=false` 或条件改 `if(false)`）：`process` 降到 0.45 s，但 phone1_dc 的 FEN 立刻错。**「关 refine 提速」这条路被实测否掉。**
- 把 `findPipRect` 置空（缓存标定值）：`process` 中位约 2.14 s（对比 2.67–3.03 s），FEN 仍正确；但打点显示 `findPipRect` 本身只有 68–99 ms，中位差主要是运行方差。**保守收益约 0.1 s，最多不超过 0.4 s，解决不了问题。**
- 因此没有「改一个开关」的廉价优化；要压到可用，必须重写 `refineLowConfidence`（例如把 18 格的 300 多次重采样搬 Kotlin、跨帧复用上次结果、或减少模板/偏移），这已经超出「嵌一个 JS 文件」的范围。

### 3.4 Android 量级估算

- quickjs-kt 的 so 是 2024 年的 QuickJS-ng，解释器架构与 qjs-ng 0.18 接近；手机大核单线程通常不会比 i5-13420H 的 P 核快。合理估计 **`process` 在真机 2.5–6 s/帧**，`learnBoard` 2–6 s，`analyzeFen(300)` 0.3–1 s。**（估算，未真机实测）**
- 项目现有做法是「连续多帧识别一致才算稳定」（`docs/参考项目调研.md`），按 2 帧算，一次走子确认就要 **5–12 s**，还没算 `analyzeFen`。这不是能接受的实时体验。

---

## 4. 已知坑与核实结果

1. **ES 版本**
   - `engine.js` 由 rollup/esbuild 打到单文件，用了 `class`、箭头函数、展开，但**没有可选链 `?.`、空值合并 `??`、BigInt**（全文件 grep 0 命中）；QuickJS 2021-03-27（ES2020）和 QuickJS-ng 2024（ES2023）都能解析。实测裸 vm 与 qjs-ng 均加载成功。
   - 引擎里只用 `Date.now()`（用于搜索的 `timeLimit`），**不用 `performance`、`setTimeout`、`TextDecoder`、`structuredClone`、`Buffer`、`process`**；宿主零依赖。
2. **`globalThis`**
   - 文件头是 `(function (global) { ... })(typeof globalThis !== 'undefined' ? globalThis : this)`，尾部 `global.JJEngine = JJEngine; if (typeof module !== 'undefined' && module.exports) ...`。
   - QuickJS（2021 起）有 `globalThis`；在 quickjs-kt 里要按普通 script 模式 `asModule=false` 跑（默认就是），不要 `asModule=true`；`module` 未定义，走全局赋值分支，得到 `globalThis.JJEngine`。已在 qjs-ng 上实测 23 个导出。
3. **顶层 `var` / `const` 泄漏**
   - `engine.js` 自己的变量都在 IIFE 里，不会泄漏；它只故意挂了 `globalThis.JJEngine`。
   - 但你自己拼的脚本若不包 IIFE，`const E = ...` 会在同一个 QuickJS 全局词法环境里**残留**，第二次 evaluate 就报重复声明。本文件第 2 节的 Kotlin 代码统一用 `(function(){ ... })()`，并且只在 `loadEngine` 里设一次 `globalThis.JJ = ...`。
   - QuickJS 里 `var` 顶层会挂到全局对象，容易污染，也建议避免。
4. **JSON 与中文**
   - QuickJS 内置 `JSON`。`analyzeFen` 等返回 JS 对象，经 JNI 到 Kotlin 前用 `JSON.stringify` 转字符串最稳（`analyzeFen` 的例子里也有中文 `chinese` 字段）。中文记谱 qjs-ng 实测正常（`analyzeFen` 返回 `"炮八平七"` 一类文本）；`engine.js` 从 assets 用 UTF-8 解码，JNI 的 Java String 是 UTF-16，不需要额外转码。**真机上中文是否完整没有实测（无设备）。**
5. **超时/中断 API 不存在于 alpha13**
   - README 主分支写的 `evaluationTimeoutMillis`、`interruptEvaluation()` 在 1.0.0-alpha13 的 jar/源码包中都没有（`javap` 无该方法）。不要依赖 `withTimeout` 能打断正在跑的 JS；当前 `process` 一次 2–3 s 没法由协程取消强行终止。使用时靠引擎自身有限循环（`process`/搜索均由 `Date.now` 限时）。
6. **内存**
   - 每帧 `ByteArray + UByteArray` 再进 JS 的 `Uint8Array`，同时存在 2–3 份 11.7 MB；加上 QuickJS 堆，峰值估计几十 MB。可用 `QuickJs.memoryLimit` 设上限（alpha13 有 `var memoryLimit: Long`），但要注意别低于引擎需要。真机未测。
7. **线程**
   - QuickJS 非线程安全。quickjs-kt 内部只做互斥，`evaluate` 不会自动切线程；必须像第 2 节那样固定单线程调度器。

---

## 5. 结论与卡点

**路线判定：走不通（按实时识别主路线）。** 不是「加载不了」——QuickJS 完全能零依赖吃下 `engine.js`，23 个导出、`analyzeFen` 中文记谱都正常；**卡死的是每帧 `process` 的耗时**。

卡点按严重度：
1. **`process` 单帧 2.7–3.0 s（桌面 QuickJS-ng，V8 只要 167 ms，慢约 16×）**。按 2 帧稳定确认，走一步要 5 s 以上；Android 上只会更差。
2. **耗时 75% 在 `refineLowConfidence`**（1.8–1.9 s/帧）。实测关掉它或把预算降到 8，`phone1_dc` 的 FEN 立即判错（变成开局）；所以不能靠改开关解决。
3. `findPipRect` 整帧扫描虽然占 220 万次读，但只花 70–100 ms；缓存它收益很小，不是解法。
4. 选库也有坑：`app.cash.quickjs` 和 `taoweiji` 没有 typed array API，只能 base64 传 11.7 MB 像素，QuickJS 里实测解码 +1.19 s/帧；必须选 `quickjs-kt`（`UByteArray ↔ Uint8Array`）或 `quickjs4a`（`byte[] → ArrayBuffer`）。
5. `quickjs-kt` 是 `1.0.0-alpha13`，没有超时/强制中断 API；`engine.js` 需要预先改 `redTh: 0.20`（上游已知 bug，改了才不把 16 个黑子判成红子）。

如果仍想用这条路：
- 只把 JS 引擎放进**校准、手动触发识别或低频兜底**（比如用户点一次按钮才 `process` 一帧，2–3 s 可忍受）；
- 或者只为 `analyzeFen`/`analyzeTop` 的记谱/胜率展示而嵌 JS（0.2–0.6 s，可接受），识别仍用原生/ Kotlin 实现；
- 想要真正的实时帧识别，必须把 `process`（尤其 `refineLowConfidence`）移到 Kotlin 或 C/JNI，或者换 WebView/V8 类引擎再量——但那就是另外两条路了。

---

## 6. 复现材料（临时目录，仅供复查）

目录：`C:\Users\11977\AppData\Local\Temp\qjs_aar_4e6b583d791f4121a1ae389372decb24\`

- `qjs.exe`（quickjs-ng 0.18.0）、`bench.js`、`bench2.js`、`bench3.js`、`bench4.js`、`bench_b64.js`、`node-bench.js`
- `phone1_dc.rgba.b64`（15,633,068 字符）
- `quickjs-android-0.9.2.aar`、`quickjskt-android.aar`、`penfeizhou-quickjs4a-0.0.3.aar`、`taoweiji-quickjs-android-1.4.6.aar` 及解包产物
- 复跑：`qjs.exe --std bench4.js`（refine 预算）、`qjs.exe --std bench_b64.js`（base64 开销）；Node 对照：`node node-bench.js`。

证据来源：Maven Central 实拉 AAR（`repo1.maven.org` 上的 quickjs-kt / app.cash / quickjs4a / taoweiji 目录）、quickjs-kt README（GitHub API 取回并 word 解码）、`javap` 与 alpha13 源码包（`quickjs-kt-android-1.0.0-alpha13-sources.jar`）、`strings` 查 so 版本。
