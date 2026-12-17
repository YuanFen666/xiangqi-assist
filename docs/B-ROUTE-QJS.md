# B 路线：QuickJS 承载 `vendor/jjcheat/dist/engine.js` 的 Android 落地验证

> 实测日期 2026-12-17，全部结论来自本机离线实测（QuickJS-ng 桌面复跑、AAR 实拉、alpha13 源码核对、bench 台架），手机未连接、无真机数据，凡估算处均标注「估算」。

**结论：走得通「每步一次」，走不通「每帧实时」。**
- ✅ 嵌入、识别（setCorners → learnBoard → process）、分析（analyzeFen）这条闭环在 QuickJS 上成立且结果正确：FEN 与真值一致，中文记谱正常。
- ❌ 以「每帧调 process」的方式实时识别走不通：桌面 QuickJS-ng 单帧 process 中位 **2,499 ms**（5 次 2,034–3,453 ms），Android 上只慢不快（估算 2.5–6 s/帧）；而且耗时 81–84% 的 refine 是正确性必需（砍掉或降预算 FEN 立即错），拿掉的 findPipRect 只占 ~70 ms，优化不动根因。
- 可行定位：**QuickJS 当每步一次的分析/判定引擎**（analyzeFen 桌面 592 ms/次，可接受）；棋盘识别如需实时，得把那一步搬到 Kotlin/原生或改写 refine。
- 卡点（按严重度）：① process 单帧 2.5 s 量级；② alpha13 的 Android so 是 2024-02-14 的 QuickJS-ng，比桌面验证用的 qjs-ng 0.18.0 旧，真机加载未验；③ 库最新版 1.1.3（含 1.0.19）要求 compileSdk 37，本项目 compileSdk 35 只能钉 `1.0.0-alpha13`。

---

## 0. 验证对象与环境

| 项 | 值 |
|---|---|
| 目标引擎 | `E:\system\Desktop\xq2\vendor\jjcheat\dist\engine.js`，253,947 B，MD5 `9abd11db3e69461402649b4c0aab3d55`，头注「生成时间: 2026-12-16T05:42:25.039Z，模块数: 9」，CRLF 5,142 行，`redTh: 0.20`（:3806）已含 |
| 基线引擎 | `engine.js.orig-before-h123`，247,885 B，MD5 `f9c3fef2f790f1e93c6d9eeab8513d2c`，`redTh: 0.012`（bench 脚本内替换成 0.20） |
| 测试帧 | `tools/tmp/emu/phone1_dc.rgba`，1145×2560 RGBA = 11,724,800 B；网格 x0=78 dx=123.5 y0=735 dy=118.3 |
| 期望 FEN | `rnbakab2/9/1c2c1n2/p1p1p1p1p/9/6P2/P1r1P3P/1CN2CN2/9/R1BAKABR1 w - - 0 1` |
| 桌面 JS 引擎 | `C:\Users\11977\AppData\Local\Temp\qjs_aar_4e6b583d791f4121a1ae389372decb24\qjs.exe`（quickjs-ng 0.18.0，Windows x86_64，i5-13420H） |
| 对照引擎 | Node v24.21.0（V8） |
| 机器 | 本机，无手机、无 adb |

---

## 1. 依赖坐标与来源

### 1.1 选型：`io.github.dokar3:quickjs-kt:1.0.0-alpha13`

```kotlin
// app/build.gradle.kts
dependencies {
    implementation("io.github.dokar3:quickjs-kt:1.0.0-alpha13")
}
```

| 项 | 核实值 | 来源 |
|---|---|---|
| Maven 坐标 | `io.github.dokar3:quickjs-kt`，Android 实际产物 `io.github.dokar3:quickjs-kt-android`，Gradle 元数据自动选 | `https://repo1.maven.org/maven2/io/github/dokar3/quickjs-kt/maven-metadata.xml`（latest/release = 1.1.3，lastUpdated 20261207073748）；`.../quickjs-kt-android/maven-metadata.xml` |
| alpha13 AAR | `https://repo1.maven.org/maven2/io/github/dokar3/quickjs-kt-android/1.0.0-alpha13/quickjs-kt-android-1.0.0-alpha13.aar`，1,643,358 B，实测可下载 | 实拉 zip 列表 |
| arm64-v8a so | **有**，`jni/arm64-v8a/libquickjs.so` = **852,488 B**（AAR 内压缩 381,860 B）；另有 armeabi-v7a 592,380 / x86 793,820 / x86_64 834,744 | zip 条目 |
| classes.jar | 140,474 B（压缩 128,108） | zip 条目 |
| minCompileSdk | **1**（alpha13），`minAndroidGradlePluginVersion=1.0.0` | AAR 内 `META-INF/com/android/build/gradle/aar-metadata.properties` |
| POM 依赖 | `kotlin-stdlib 2.0.0`、`kotlinx-coroutines-core-jvm 1.8.1`（传递） | `quickjs-kt-android-1.0.0-alpha13.pom` |
| so 里引擎版本 | 含日期串 `2024-02-14`、符号 `quickjs.c` / `quickjs_jni.c`；属 QuickJS-ng 线 | `strings libquickjs.so` |
| 源码仓库 | `https://github.com/dokar3/quickjs-kt`（README Installation 段；Tag 带 `v` 前缀，`v1.0.0-alpha13`） | GitHub API + 源码包 |

**为什么不升 1.1.3 / 1.0.19（实测 AAR metadata）**：
- `qkt-1.1.3.aar`：1,996,215 B，so 992,472 B，classes 225,292 B，`minCompileSdk=37`，POM 升到 kotlin-stdlib 2.4.21 + coroutines 1.11.0；
- `qkt-1.0.19.aar`：1,947,771 B，so 983,704 B，classes 194,927 B，`minCompileSdk=37`。
- 本项目 `app/build.gradle.kts`：`compileSdk 35`、`minSdk 26`、`targetSdk 35`、AGP 8.7.3、Kotlin 2.0.21、`abiFilters arm64-v8a`。compileSdk 35 < 37，AGP 会直接拒绝（“requires … compile against version 37 or later”），所以钉 alpha13。alpha13 的 stdlib 2.0.0 / coroutines 1.8.1 低于项目现有的 2.0.21 / 1.9.0，Gradle 解析到高版本，方向兼容。

**包体增量（单 arm64-v8a，按 AAR 条目算，非真机安装实测）**：
- APK 增量 ≈ 381,860（so 压缩）+ 128,108（classes 压缩）+ 77,436（engine.js zlib -9）= **587,404 B ≈ 0.56 MB**；
- 安装落地 ≈ 852,488 + 140,474 + 253,947 = **1,246,909 B ≈ 1.19 MB**（`AndroidManifest.xml` 已声明 `extractNativeLibs="true"`，so 会解压落地；如果 APK 里 so 以未压缩存储，APK 增量相应变成约 +1.06 MB）。

### 1.2 备选对比（上一轮实拉数据，留档）

| 坐标 | AAR 大小 | arm64 so | 像素入参能力 | 判定 |
|---|---|---|---|---|
| `io.github.dokar3:quickjs-kt:1.0.0-alpha13` | 1,643,358 B | 852,488 B | `UByteArray ↔ Uint8Array`（见 §2.3，JNI 整块拷贝一次） | **首选** |
| `app.cash.quickjs:quickjs-android:0.9.2` | 1,505,720 B | 854,224 B | 无 typed array，只能 base64 字符串；qjs 桌面实测解码 15,633,068 字符/1,192.5 ms，+读文本 100.8 ms | 出局 |
| `io.github.penfeizhou:quickjs4a:0.0.3` | 2,856,248 B | 1,878,352 B | `JavaValue(byte[]) → ArrayBuffer`，单次拷贝 | so 大 2.2 倍、引擎老、Java API |
| `io.github.taoweiji.quickjs:quickjs-android:1.4.6` | 2,097,810 B | 997,336 B（+239,672 wrapper） | 只支持 int/double/String/JSON | 出局 |
| `com.amplitude:quickjs-android:1.0.1` | 只有 POM | — | — | 不可用 |

---

## 2. Kotlin 最小可跑代码（完整文件）

### 2.1 `app/src/main/kotlin/com/xq/assist/qjs/JjQuickJs.kt`

```kotlin
package com.xq.assist.qjs

import android.content.Context
import android.util.Log
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.util.concurrent.Executors

/**
 * quickjs-kt 1.0.0-alpha13 承载 vendor/jjcheat/dist/engine.js 的最小封装。
 *  - QuickJS 非线程安全：全部 evaluate 串到一条专用线程，再套一层 Mutex。
 *  - 帧像素走 UByteArray -> Uint8Array 的 JNI 整块拷贝：每帧每个操作一次（1145x2560 时 11,724,800 B）。
 */
@OptIn(ExperimentalUnsignedTypes::class)
class JjQuickJs(context: Context) : Closeable {

    private val appContext = context.applicationContext
    private val lock = Mutex()
    private val jsDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "jj-quickjs").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val js: QuickJs = QuickJs.create(jsDispatcher)

    @Volatile
    private var framePixels: UByteArray? = null

    init {
        // JS 调 __frame() 时拿到当前帧。显式给一个类型参数，命中 (Array<Any?>) -> R 那个重载；
        // 千万别用 (T) -> R 的 reified 重载（它要求 __frame(x) 必须传 1 个参数）。
        js.function<UByteArray>("__frame") { _ ->
            framePixels ?: UByteArray(0)
        }
    }

    private suspend fun run(code: String): String =
        withContext(jsDispatcher) { js.evaluate<String>(code) }

    private suspend fun runFrame(
        pixels: ByteArray,
        width: Int,
        height: Int,
        code: String,
    ): String {
        require(pixels.size == width * height * 4) {
            "RGBA 字节数 ${pixels.size} != ${width}x${height}x4 = ${width * height * 4}"
        }
        // ByteArray.asUByteArray() 是 Kotlin 标准库的视图（javap 核实：UArraysKt___UArraysKt.asUByteArray 返回同一 byte[]，不复制）
        framePixels = pixels.asUByteArray()
        return try {
            run(code)
        } finally {
            framePixels = null
        }
    }

    /** 加载 assets/engine.js（必须已含 redTh: 0.20），返回 "object:23" 表示 23 个导出就位。 */
    suspend fun loadEngine(): String = lock.withLock {
        val src = appContext.assets.open("engine.js")
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val t0 = System.nanoTime()
        val result = run(src + "\n;typeof JJ + \":\" + Object.keys(JJ).length")
        Log.i("JjQuickJs", "engine loaded in ${(System.nanoTime() - t0) / 1_000_000} ms -> $result")
        result
    }

    /** 四角：左上 / 右上 / 右下 / 左下，按 9 列 x 10 行网格给屏幕像素坐标。 */
    suspend fun setCorners(x0: Double, y0: Double, dx: Double, dy: Double) {
        lock.withLock {
            val x1 = x0 + 8 * dx
            val y1 = y0 + 9 * dy
            val corners = "[[$x0,$y0],[$x1,$y0],[$x1,$y1],[$x0,$y1]]"
            run("(function(){ JJ.setCorners($corners); return 'ok'; })()")
        }
    }

    /** 开局锚盘学习（选角点后调一次）。 */
    suspend fun learnBoard(pixels: ByteArray, width: Int, height: Int) {
        lock.withLock {
            val r = runFrame(
                pixels, width, height,
                "(function(){ globalThis.__px = __frame(); JJ.learnBoard(__px, $width, $height); return 'ok'; })()"
            )
            check(r == "ok") { "learnBoard 返回 $r" }
        }
    }

    /** 返回 currentFen()；live=true 与上游一致采信当前帧。 */
    suspend fun process(
        pixels: ByteArray,
        width: Int,
        height: Int,
        live: Boolean = true,
    ): String = lock.withLock {
        runFrame(
            pixels, width, height,
            "(function(){ globalThis.__px = __frame(); JJ.process(__px, $width, $height, { live: $live }); return JJ.currentFen(); })()"
        )
    }

    suspend fun currentFen(): String = lock.withLock { run("JJ.currentFen()") }

    /** 返回 analyzeFen 结果的 JSON 字符串：bestmove/chinese/score/scoreText/winrate/depth/pv/nodes/mate/from/to。 */
    suspend fun analyzeFenJson(timeMs: Int = 300): String = lock.withLock {
        run("JSON.stringify(JJ.analyzeFen(JJ.currentFen(), $timeMs))")
    }

    override fun close() {
        try {
            js.close()
        } finally {
            jsDispatcher.close()
        }
    }
}
```

### 2.2 调用（必须在协程里；离主线程，否则 2.5 s 级 process 会 ANR）

```kotlin
// app/src/main/assets/engine.js = vendor/jjcheat/dist/engine.js（redTh: 0.20）
// 在 lifecycleScope.launch(Dispatchers.Default) 里：
val jj = JjQuickJs(context)
try {
    Log.i("JJ", "load=" + jj.loadEngine())          // "object:23"
    jj.setCorners(78.0, 735.0, 123.5, 118.3)        // phone1_dc 实测网格
    jj.learnBoard(rgba, 1145, 2560)
    val fen = jj.process(rgba, 1145, 2560)
    Log.i("JJ", "FEN=$fen")                          // rnbakab2/9/... 应与真值一致
    val analysis = org.json.JSONObject(jj.analyzeFenJson(300))
    Log.i("JJ", "best=${analysis.optString("bestmove")} chinese=${analysis.optString("chinese")} score=${analysis.optInt("score")}")
} finally {
    jj.close()
}
```

### 2.3 QuickJS 侧 ArrayBuffer / Uint8Array 的拷贝实证（alpha13 源码）

- Kotlin → JS：`jobject_to_js_value.c` 的 `kt_ubyte_array_to_js_uint8array` → `byte_array_to_js_byte_array`：`GetArrayLength` → `GetByteArrayElements` → `malloc(size)` → `memcpy(c_buffer, bytes, size)` → `JS_NewArrayBuffer(context, c_buffer, size, js_free_array_buffer, NULL, 0)` → 在它上面造 `Uint8Array`。**是显式整块拷贝一次，不是零拷贝**；11,724,800 B 每次。
- JS → Kotlin：`JS_GetArrayBuffer` + `NewByteArray` + `SetByteArrayRegion` 再包成 `UByteArray`（也是拷贝；本路线不需要回传像素）。
- API 名（alpha13 源码核对）：`QuickJs.create(jobDispatcher: CoroutineDispatcher)`、`suspend inline fun <reified T> evaluate(code: String, filename: String = "main.js", asModule: Boolean = false): T`、`QuickJs.defineBinding(name, binding)`、`inline fun <R> QuickJs.function(name, noinline block: (Array<Any?>) -> R)`（`Bindings.dsl.kt`：内部直接 `defineBinding(name, FunctionBinding { adaptedCall(...) })`，挂到 `globalThis`，不是只返回对象）。
- 返回值能识别的类型里包含 `UByteArray`（`builtinTypes` / `canConvertReturnInternally`），所以 `__frame()` 直接返回 `UByteArray` 就被构造为 `Uint8Array`，不需要自己手写转换。
- 没有超时 / 强制中断 API（`QuickJs` 只有 `close()`、`gc()`、`memoryLimit`、`maxStackSize`）；`evaluate` 内部只加互斥、不切线程（`jsMutex.withLock` + `awaitAsyncJobs()`），所以调用方必须给单线程 dispatcher——上面用 `Executors.newSingleThreadExecutor().asCoroutineDispatcher()` + `withContext`。
- 每帧 `process` 会走两次 JS 调用路径（`__frame()` 是一次 JNI 拷贝，`process` 是又一次 evaluate），共 11.7 MB 复制一次 + 一次 JS 调用；拷贝时间未在真机测（估算几十 ms 量级，相对 2.5 s 不是主要矛盾）。

---

## 3. 耗时量级估算与依据

### 3.1 引擎实际访问量（已在上一轮用 Proxy 插桩数过）

- 帧大小：1145 × 2560 × 4 = **11,724,800 B**。
- `process` / `learnBoard` 一次调用：像素读取 **4,363,614 次**（90 格采样 24×24 + estimateGain 2,250 点 + findPipRect 整帧 y+=2/x+=2 约 859,320 点 × 3 读 + refine 的重采样）。
- `autoDetectBoard`：**10,993,920 次**（还有 buildDiskIntegral、findPipRectBeige 16×16 全帧逐像素无步长）。
- 所以不是「90 格 × 24×24」那么轻，QuickJS 上确实要把 11.7 MB 扫一遍（还带模板匹配）。

### 3.2 干净复跑实测（无插桩；`bench_clean.js` / `bench_clean_node.js`，current 引擎 + phone1_dc，FEN 全部与真值一致）

| 操作 | qjs-ng 0.18.0（x86_64 桌面）current | qjs-ng orig | Node 24（V8）current | qjs / V8 倍数 |
|---|---|---|---|---|
| 加载 eval | 35 ms（23 导出） | — | 21.3 ms | — |
| `setCorners` | 46.1 ms | — | 32.1 ms | — |
| `learnBoard` | **2,680.8 ms** | 2,542.3 ms | 321.3 ms（orig 234.7） | ~8.3× |
| `process` 5 次中位 | **2,499.3 ms**（2,034.3 / 2,431.2 / 2,499.3 / 2,564.1 / 3,453.2） | 2,858.7 ms（2,410–3,550） | **128.8 ms**（orig 82.3） | **~19.4×** |
| `autoDetectBoard` | 971.1 ms | — | 101.7 ms | ~9.5× |
| `analyzeFen(fen, 300)` | **591.8 ms**，depth 4，nodes 13,364，返回 `{"bestmove":"c9e7","chinese":"相七进五","score":-212,"scoreText":"-2.12","winrate":22.8,"depth":4,"pv":["c9e7","c6c7","c7e6","e2e6","c7e6"],"nodes":13364,"mate":0,"from":83,"to":67}` | 258.0 ms，depth 4，nodes 3,894 | 302.4 ms，depth 8，nodes 227,465 | ~2× |
| `currentFen` | 正确 FEN | 正确 | 正确 | — |

> 带插桩（Proxy 计数）的旧台架会把 process 抬到 ~4.6 s；上面是干净数，**按 2.0–3.5 s/帧取值**。

### 3.3 分阶段打点（`bench_phase.js`，qjs current）

| 调用 | 总 ms | cells | pip | refine | other | samples |
|---|---|---|---|---|---|---|
| learnBoard | 2,463.3 | 179.7 | 78.4 | 2,034.3 | 170.6 | 312 |
| process #0 | 3,159.6 | 163.8 | 75.2 | 1,894.6 | 1,025.6 | 312 |
| process #1 | 2,112.2 | 157.3 | 70.1 | 1,703.4 | 180.8 | 312 |
| process #2 | 2,355.9 | 149.6 | 79.2 | 1,923.6 | 203.2 | 312 |

**refine 占 process 81–84%**（每次 312 samples：90 格初采 + 222 次 refine 重采，18 格每次约 12.3 次采样；`refineLowConfidence` 在 `engine.js:3135` 起，`budget = 18`、`OFFS = [-1,0,1]`、`SCALES = [0.90,0.95,1.05,1.10,1.20,1.30]`）。pip 只有 ~70–79 ms（3%）。

### 3.4 优化实验：哪些有用哪些没用

| 改法 | qjs 实测 | FEN | 结论 |
|---|---|---|---|
| 基线 current | process 中位 2,499 ms | 对 | — |
| `findPipRect` 缓存（只在标定/首次跑） | learnBoard 2,575.6；process 中位 2,663.6（3,209.2/2,190.4/2,256.8/2,696.1/2,663.6）；无插桩 | 对 | **没有可测收益**（基线本身有噪声；省 ~70 ms），这不是解法 |
| refine budget 18 → 8 | ~1,998 ms（插桩 bench） | **错**（返回开局 FEN） | 不成立 |
| 关掉 refine | ~1,300 ms（插桩 bench） | **错** | 不成立 |
| 关 refine + 关 pip | 471 ms（插桩 bench） | **错** | 只证明 cost 在 refine |

> 结论：靠换配置把 process 降到百毫秒级不可能；要快只能重写 refiner（减少每格采样次数/模板数/尺度搜索，把 sampleCell 匹配搬到 Kotlin 或原生，或改成跨帧缓存 refine 结果做增量）以及对换帧/落子做触发式识别而不是逐帧。

### 3.5 Android 换算（估算，未真机实测）

- alpha13 so 是 2024-02-14 的 QuickJS-ng，版本比桌面验证用的 0.18.0 旧，解释器速度同一量级或略慢；手机单核通常不优于 i5-13420H P 核。
- 估：`load` 几十 ms；`learnBoard` 2.5–6 s；`process` **2.5–6 s/帧**（保守取下限 2 s）；`autoDetectBoard` 1–2.5 s；`analyzeFen(300)` 0.5–1.2 s。
- 即 Android 上「一步棋：process 一帧 + analyzeFen」≈ 3–7 s；如果每帧都 process 就完全跟不上对局节奏。JNI 拷贝未计（量级几十 ms）。

---

## 4. 已知坑（全部有实测/源码依据）

1. **ES 版本**：alpha13 的 QuickJS-ng（2024-02）支持 ES2023。`engine.js` 静态扫描（5,142 行）：无 `?.`、无 `??`/`??=`/`||=`/`&&=`、无 BigInt、无 `async`/`await`/`Promise`、无 `Promise`、无 `Atomics`、无 `performance`、无 `setTimeout`/`setInterval`、无 `TextDecoder`/`TextEncoder`、无 `structuredClone`、无 `Buffer`；用了 `class`、箭头函数、spread、模板串、解构、`for...of`、`globalThis`（2 处）、`module.exports`（11）。在裸 `vm.createContext` 下（require/module/exports/process/Buffer/setTimeout/TextDecoder/structuredClone 全 undefined）加载成功，23 个导出，冒烟 `analyzeFen(START,300)` 返回 `{"bestmove":"b7c7","chinese":"炮八平七","score":9,"depth":6,"nodes":162199}`。⇒ 依赖零、可作普通 script 跑；但 **2024-02 版 so 对当前引擎（2026-12 生成，253,947 B）的加载只在桌面 qjs-ng 0.18.0 验过**，这是真机前的唯一未验证点。
2. **`globalThis` / 导出方式**：文件头 `(function (global) {\n'use strict';\nvar __modules = {};`，尾 `global.JJEngine = JJEngine;\nif (typeof module !== 'undefined' && module.exports) module.exports = JJEngine;\n\n})(typeof globalThis !== 'undefined' ? globalThis : this);`。在 QuickJS 里 `module` 未定义走全局分支，`JJEngine` 挂在 `globalThis.JJEngine`；quickjs-kt 的 `evaluate` 默认 `asModule = false`（script 模式），不要传 `asModule = true`（模块模式下没有全局赋值，且 `export` 语义不同）。
3. **顶层 var 泄漏**：引擎整体包在一个 IIFE 内，`var __modules/__cache`、`const RED/BLACK/...` 都在函数体内，唯一污染全局的是 `JJEngine`。Kotlin 侧不要再往全局写同名变量；`globalThis.__px` 是我们的临时挂点（只存当前帧引用，`runFrame` 结束由 JS 侧 GC）。
4. **JSON**：QuickJS 原生支持 `JSON.parse/stringify`，中文走 UTF-8，`JSON.stringify(analyzeFen(...))` 在 qjs 实测能正确输出中文 `"chinese":"相七进五"` 等字段（见 §3.2 原文）。Kotlin 侧用 `org.json.JSONObject` 解析即可，不需要自己手拼 JS 字符串（setCorners 的 JSON 是纯数字，安全）。
5. **中文字符串编码（真坑在 JNI，不在引擎）**：
   - `js_value_to_jobject.c` 的 `to_java_string` 用 `JS_ToCString`（标准 UTF-8）+ `NewStringUTF`（JNI Modified UTF-8，不是 UTF-8）。**BMP 字符（中文、棋谱字、常见汉字）两边编码一致，没问题**；**4 字节 UTF-8 的增补平面字符（emoji、扩展 B 汉字）在 alpha13 会乱码**（MUTF-8 是 surrogate 对/CESU-8）。引擎能吐出的中文全是 BMP（`炮八平七`、`相七进五`等），安全；不要在 JS 返回值里塞 emoji/生僻扩展 B 字。
   - Kotlin → JS：`GetStringUTFChars`（MUTF-8）交给 `JS_NewStringLen`（按 UTF-8 解），同样只对「内嵌 NUL」与「增补平面字符」有差异；`engine.js` 里没有 NUL，源码字符全 BMP。**别在 JS 代码/字符串常量里写 emoji 或 U+10000 以上字符**。
6. **线程 / 超时**：QuickJS 非线程安全；`evaluate` 不自动切线程，只加 `jsMutex`，所以必须单线程 dispatcher，否则可能出现并发求值问题；库里**没有中断/超时 API**，引擎 `analyzeFen(fen, timeMs)` 的 `timeMs` 只是内部搜索时间盒，不能中断 `process` 的失控循环；`process` 2.5 s 放主线程必然 ANR，必须离主线程。`close()` 要等互斥，不要一边 `process` 一边 `close`。
7. **内存**：`QuickJs` 有 `memoryLimit: Long`（可设 256 MB 之类），本项目 `AndroidManifest.xml` 已开 `android:largeHeap="true"`；`engine.js` + 11.7 MB 帧 + analyzeFen 搜索节点在桌面正常，真机峰值未测。

---

## 5. 明确结论与卡点

| 问题 | 判定 | 依据 |
|---|---|---|
| QuickJS 能否嵌 `engine.js` 并跑通识别 + 分析 | **走得通** | 裸 vm 零宿主依赖 LOAD OK 10.67 ms、23 导出；qjs-ng 实测 setCorners→learnBoard→process 输出 FEN 与真值一致；analyzeFen 带中文记谱与 score/winrate |
| Android 上有可用 QuickJS 库吗 | **有**（arm64-v8a） | `io.github.dokar3:quickjs-kt:1.0.0-alpha13` AAR 实拉，so 852,488 B；APK 增量 ≈ 0.56 MB、安装 ≈ 1.19 MB |
| 像素过桥 | **可用，非零拷贝** | `UByteArray` → JNI `memcpy` 一次 → `Uint8Array`；每帧每操作 11.7 MB |
| 「每帧 process」实时 | **走不通** | 桌面 qjs process 中位 2,499 ms（2.0–3.5 s）；refine 占 81–84% 且砍不得；Android 估算 2.5–6 s/帧；缓存 findPipRect 无收益（噪声内，~70 ms） |
| 「每步一次」用 analyzeFen | **可接受** | 桌面 qjs 591.8 ms/次（depth 4，nodes 13,364）；Android 估算 0.5–1.2 s |

**卡点清单**
1. `process` 单帧 2.5 s 量级（桌面）；这是硬约束，除非改 refine 或在 Kotlin/原生侧做识别。
2. 库版本锁死：最新 1.1.3 / 1.0.19 要求 compileSdk 37（本项目 35）→ 只能 `1.0.0-alpha13`；alpha13 so 为 2024-02-14 的 QuickJS-ng，比桌面验证的 0.18.0 旧，真机加载未验（无手机）。
3. 没有任何超时/中断 API，`process` 卡死只能整实例关掉重建。
4. 可选：4 字节增补平面字符在返回字符串里会乱码（当前引擎中文全 BMP，不影响）。

**建议的落地用法**：assets 放已改 `redTh: 0.20` 的 `engine.js`→ `JjQuickJs` 标定一次（setCorners + learnBoard，选角点时做，不频繁）→ 落子后对一帧调 `process`（或换成「只对变化格 refine/缓存」的版本）得到 FEN → `analyzeFen(300)` 出 bestmove/中文建议。如果目标帧率要求 < 1 s，走 QuickJS `process` 这条路不通，需要把识别层搬到 Kotlin/原生（engine.js 只保留分析部分）。

---

## 6. 复现材料

- 台架脚本（temp 目录）：`C:\Users\11977\AppData\Local\Temp\qjs_aar_4e6b583d791f4121a1ae389372decb24\`
  - `qjs.exe`（quickjs-ng 0.18.0）
  - `bench_clean.js` / `bench_clean_node.js`：干净测速（`qjs.exe --std bench_clean.js current|orig`；`node bench_clean_node.js current|orig`）
  - `bench_phase.js`：分阶段打点
  - `bench_nopip.js`：findPipRect 缓存变体
  - `bench_variants.js`：budget / refine 开关变体
- AAR / 源码：`qkt-1.1.3.aar`、`qkt-1.0.19.aar`、`quickjskt-android.aar`（alpha13）、`qkt-sources.jar`、`qkt-a13-src.zip`（tag v1.0.0-alpha13）。
- 原文档 `E:\system\Desktop\xq2\docs\B-ROUTE-QJS.md` 已由本实测版覆盖（原版 20,187 B，2026-12-16 13:30，结论方向一致但 Kotlin 代码片段用了不存在的 `defineBinding(name) { lambda }` 写法、耗时数字为带插桩旧值，均已修正）。
