package com.xq.assist

import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import xq.Engine
import xq.Explain
import xq.Notation
import xq.Pc
import xq.Position
import xq.Reason

// ---- 统一视觉：深色底 + 琥珀色强调，字体固定打包的等线，避免被系统手写体覆盖 ----

private val Bg = Color(0xFF0F1115)
private val CardBg = Color(0xFF171A21)
private val BtnBg = Color(0xFF1B2029)
private val BtnOn = Color(0xFF2A2416)
private val Accent = Color(0xFFFFD54F)
private val TextMain = Color(0xFFE8EAED)
private val TextDim = Color(0xFF9AA0A6)
private val Link = Color(0xFF8AB4F8)
private val Line = Color(0xFF2A303C)

private val XqFont = FontFamily(Font(R.font.xq_sans))

/**
 * 全局单例：浮窗要在别的应用上层用，不能依赖主界面 Activity 还活着，
 * 所以局面/引擎/自动落子这些状态放在这里，Activity 和浮窗共用同一份。
 */
object AppCore {
    val gc = GameController()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
}

/** 「算分」里最好的一步 */
data class TopMove(
    val ucci: String,
    val chinese: String,
    val redCp: Int,      // 红方视角分数（cp）；杀棋时是 ±(MATE - 步数)
    val mateRed: Int?,   // 正 = 红方杀，负 = 黑方杀，单位步
    val depth: Int
)

/** 「算分」的结果：当前局面谁占优 + 最好的几步 */
data class EvalInfo(
    val fen: String,
    val redCp: Int,
    val mateRed: Int?,
    val depth: Int,
    val elapsedMs: Long,
    val source: String,
    val top: List<TopMove>
)

/** 胜率 / 定性词 / 分数换算统一走 [xq.EvalText] —— 全工程只此一处实现，别再在这里抄一份 */
private fun winRate(redCp: Int): Double = xq.EvalText.winRate(redCp)

/** 一次引擎计算的完整结果：界面提示 + 红方视角评分 + 来源（Pikafish / 自研引擎） */
data class EnginePick(
    val hint: Reason.Hint?,
    val redCp: Int,
    val mateRed: Int?,
    val depth: Int,
    val source: String
)

class GameController {
    var pos by mutableStateOf(Position())
    var hint by mutableStateOf<Reason.Hint?>(null)
    var thinking by mutableStateOf(false)
    var selected by mutableStateOf(-1)
    var targets by mutableStateOf<Set<Int>>(emptySet())
    var lastMove by mutableStateOf(0)
    var message by mutableStateOf("点你的棋子选中，再点落点")
    var thinkMs by mutableIntStateOf(AutoDriver.thinkMs.toInt())
    var appCtx: android.content.Context? = null
    var autoHint by mutableStateOf(true)
    /** 交给电脑算棋（需 USB 连电脑 + adb reverse）。默认关，只用手机引擎。 */
    var usePc by mutableStateOf(false)
    var auto by mutableStateOf(false)
    /** 「算分」的结果；null = 还没算 */
    var evalInfo by mutableStateOf<EvalInfo?>(null)
    var evaluating by mutableStateOf(false)

    private val undoStack = ArrayList<Pair<Int, Int>>()

    /** 读屏得到的局面直接装进来 */
    fun loadFen(fen: String, low: Int = 0) {
        pos = Position(fen)
        hint = null
        selected = -1
        targets = emptySet()
        lastMove = 0
        undoStack.clear()
        message = "读屏成功（低置信 $low），点「求招」"
        // 读屏/免授权读/算分拿到的这一帧也要登记为「原样识别盘面」：
        // 否则主界面虽画出预览，BoardPreview.rawBoard 却是空的，用户随后点
        // 「盘面纠错」时算不出改了哪格（保存成覆盖 0 格，纠正层不生效）。
        // 自动/帮我下稍后会用自己的来源再 publish 一次，这里先登记原始识别结果。
        BoardPreview.publish(fen, "读屏")
    }

    fun reset() {
        pos = Position()
        hint = null
        selected = -1
        targets = emptySet()
        lastMove = 0
        undoStack.clear()
        message = "点你的棋子选中，再点落点"
    }

    /** 把自动/帮我下确认过的盘面同步到主界面棋盘（不覆盖当前提示文字）。 */
    fun adoptFen(fen: String) {
        val board = fen.substringBefore(' ').trim()
        if (board.isEmpty() || board == pos.toFen().substringBefore(' ')) return
        pos = Position(fen)
        hint = null
        selected = -1
        targets = emptySet()
        lastMove = 0
        undoStack.clear()
    }

    /**
     * 盘面纠错：点一格按「空 → 红帅仕相马车炮兵 → 黑将士象马车炮卒 → 空」循环切换棋子。
     * 改完的盘面交给 gc.pos 用于显示与手动求招/算分，并登记到 BoardPreview。
     */
    fun cycleSquare(sq: Int) {
        if (sq !in 0..89) return
        val order = intArrayOf(
            0,
            xq.Pc.of(xq.Pc.RED, xq.Pc.K), xq.Pc.of(xq.Pc.RED, xq.Pc.A), xq.Pc.of(xq.Pc.RED, xq.Pc.B),
            xq.Pc.of(xq.Pc.RED, xq.Pc.N), xq.Pc.of(xq.Pc.RED, xq.Pc.R), xq.Pc.of(xq.Pc.RED, xq.Pc.C),
            xq.Pc.of(xq.Pc.RED, xq.Pc.P),
            xq.Pc.of(xq.Pc.BLACK, xq.Pc.K), xq.Pc.of(xq.Pc.BLACK, xq.Pc.A), xq.Pc.of(xq.Pc.BLACK, xq.Pc.B),
            xq.Pc.of(xq.Pc.BLACK, xq.Pc.N), xq.Pc.of(xq.Pc.BLACK, xq.Pc.R), xq.Pc.of(xq.Pc.BLACK, xq.Pc.C),
            xq.Pc.of(xq.Pc.BLACK, xq.Pc.P)
        )
        val cur = pos.b[sq]
        var idx = 0
        for (i in order.indices) if (order[i] == cur) { idx = i; break }
        val next = order[(idx + 1) % order.size]
        val oldName = xq.Pc.name(cur)
        pos.b[sq] = next
        val side = if (pos.side == xq.Pc.RED) "w" else "b"
        val newFen = "${pos.toFen().substringBefore(' ')} $side - - 0 1"
        pos = Position(newFen)
        hint = null
        selected = -1
        targets = emptySet()
        BoardPreview.markCorrected(newFen)
        message = "盘面纠错：第 ${sq / 9 + 1} 行第 ${sq % 9 + 1} 列 $oldName → ${xq.Pc.name(next)}（点「完成纠错」退出）"
        LogFile.w("BoardEdit", "逐格纠错 sq=$sq $oldName→${xq.Pc.name(next)} board=${newFen.substringBefore(' ')}")
    }

    fun tap(sq: Int, scope: CoroutineScope) {
        val p = pos.b[sq]
        if (selected < 0) {
            if (p == 0) { message = "这一格是空的"; return }
            if (xq.Pc.side(p) != pos.side) { message = "现在轮到" + (if (pos.side == 0) "红方" else "黑方"); return }
            selected = sq
            targets = legalTargets(sq)
            message = "已选 " + xq.Pc.name(p)
            return
        }
        if (sq == selected) { selected = -1; targets = emptySet(); return }
        if (p != 0 && xq.Pc.side(p) == pos.side) {
            selected = sq
            targets = legalTargets(sq)
            return
        }
        val m = (selected shl 8) or sq
        val legal = IntArray(192)
        val n = pos.generateLegal(legal)
        var ok = false
        for (i in 0 until n) if (legal[i] == m) { ok = true; break }
        if (!ok) {
            message = "这步不合规则"
            return
        }
        // 中文记谱要在走子之前算：走完起点就空了，Notation.move 会返回 "??"
        val cnMove = runCatching { xq.Notation.move(pos, m) }.getOrDefault("")
        val cap = pos.doMove(m)
        undoStack.add(m to cap)
        lastMove = m
        selected = -1
        targets = emptySet()
        pos = pos.clone()
        message = "已走 " + (if (cnMove.isEmpty() || cnMove == "??") xq.Notation.ucci(m) else cnMove)
        hint = null
        if (autoHint) compute(scope)
    }

    private fun legalTargets(from: Int): Set<Int> {
        val legal = IntArray(192)
        val n = pos.generateLegal(legal)
        val out = HashSet<Int>()
        for (i in 0 until n) if ((legal[i] shr 8) == from) out.add(legal[i] and 255)
        return out
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        val (m, cap) = undoStack.removeAt(undoStack.size - 1)
        pos.undoMove(m, cap)
        pos = pos.clone()
        lastMove = if (undoStack.isNotEmpty()) undoStack.last().first else 0
        hint = null
        selected = -1
        targets = emptySet()
        message = "已悔棋"
    }

    /**
     * 算当前局面的分数：不是「该走哪步」，是「谁占优」。
     * 用 MultiPV 3 一次拿回最好的三步和它们的分数；拿不到 Pikafish 就退回自研引擎（只给最优一步）。
     */
    fun evaluate(scope: CoroutineScope) {
        val ctx = appCtx
        if (evaluating || thinking) return
        val snapshot = pos.clone()
        evaluating = true
        evalInfo = null
        scope.launch {
            val info = withContext(Dispatchers.Default) {
                val fen = snapshot.toFen()
                val sign = if (snapshot.side == Pc.RED) 1 else -1
                val list = if (ctx != null) runCatching {
                    PikafishHost.analyzeMulti(ctx, fen, thinkMs.toLong(), AutoDriver.depthFor(thinkMs.toLong()), 3)
                }.getOrNull() else null
                if (!list.isNullOrEmpty()) {
                    val top = list.mapNotNull { i ->
                        val m = runCatching { Notation.parseUcci(snapshot, i.bestMove) }.getOrNull() ?: 0
                        if (m == 0) return@mapNotNull null
                        val mateRed = i.mateIn?.let { it * sign }
                        // 评分统一口径：杀棋 ±9999（绝杀最高），普通评分夹在 ±9999。
                        val red = xq.EvalText.normalizeScore((i.scoreCp ?: 0) * sign, mateRed)
                        TopMove(
                            i.bestMove,
                            runCatching { Notation.move(snapshot, m) }.getOrDefault(i.bestMove),
                            red, mateRed, i.depth
                        )
                    }
                    val b = top.firstOrNull()
                    EvalInfo(fen, b?.redCp ?: 0, b?.mateRed, b?.depth ?: 0, list.first().elapsedMs, "Pikafish", top)
                } else {
                    val eng = Engine(snapshot, ttBits = 16)
                    val r = eng.think(64, thinkMs.toLong())
                    val mateRed = if (!r.isMate) null
                        else (if (r.score > 0) r.mateInMoves else -r.mateInMoves) * sign
                    val rawRed = if (mateRed != null)
                        (if (mateRed > 0) 1 else -1) * (Engine.MATE - kotlin.math.abs(mateRed))
                    else r.redScore(snapshot.side)
                    val red = xq.EvalText.normalizeScore(rawRed, mateRed)
                    val m = r.move
                    val top = if (m != 0) listOf(
                        TopMove(
                            Notation.ucci(m),
                            runCatching { Notation.move(snapshot, m) }.getOrDefault(""),
                            red, mateRed, r.depth
                        )
                    ) else emptyList()
                    EvalInfo(fen, red, mateRed, r.depth, r.timeMs, "自研引擎", top)
                }
            }
            evalInfo = info
            // 浮窗上那行常驻评分也一起刷新
            if (info != null) EvalBus.put(info.redCp, info.mateRed, info.depth, info.source)
            evaluating = false
            LogFile.w(
                "MainActivity",
                "算分 ${info?.source} d${info?.depth} 红方视角=${info?.redCp} 杀=${info?.mateRed} 候选=${info?.top?.size}"
            )
        }
    }

    fun compute(
        scope: CoroutineScope,
        playInternally: Boolean = true,
        onDone: ((EnginePick) -> Unit)? = null
    ) {
        val ctx = appCtx
        if (thinking) {
            onDone?.invoke(EnginePick(null, 0, null, 0, ""))
            return
        }
        val snapshot = pos.clone()
        val snapshotSide = snapshot.side
        thinking = true
        scope.launch {
            val pick = withContext(Dispatchers.Default) {
                val fen = snapshot.toFen()
                // 先用 Pikafish（真·最优解），拿不到再退回自研引擎
                val pik = if (ctx != null) PikafishHost.analyze(ctx, fen, thinkMs.toLong()) else null
                val byPik = if (pik != null) Explain.toHint(fen, pik) else null
                val pk = pik
                if (byPik != null && pk != null) {
                    val sgn = if (snapshotSide == xq.Pc.RED) 1 else -1
                    val mateRed = pk.mateIn?.let { it * sgn }
                    EnginePick(
                        hint = byPik,
                        redCp = xq.EvalText.normalizeScore((pk.scoreCp ?: 0) * sgn, mateRed),
                        mateRed = mateRed,
                        depth = pk.depth,
                        source = "Pikafish"
                    )
                } else {
                    val eng = Engine(snapshot, ttBits = 16)
                    val r = eng.think(64, thinkMs.toLong())
                    val sgn = if (snapshotSide == xq.Pc.RED) 1 else -1
                    val mateRed = if (r.isMate) r.mateInMoves * sgn else null
                    EnginePick(
                        hint = Reason.explain(snapshot, r),
                        redCp = xq.EvalText.normalizeScore(r.score * sgn, mateRed),
                        mateRed = mateRed,
                        depth = r.depth,
                        source = "自研引擎"
                    )
                }
            }
            val h = pick.hint
            hint = h
            thinking = false
            if (h != null) HintBus.publish(h)
            // 「帮我下」算的这一步顺便把评分写到浮窗标题：红优/黑优多少分、深度、来源一目了然
            if (!playInternally && h != null) {
                EvalBus.put(pick.redCp, pick.mateRed, pick.depth, pick.source)
            }
            if (playInternally && auto && AutoPlayer.available && CaptureService.lastGrid != null) {
                val g = CaptureService.lastGrid!!
                if (h != null && h.ucci.length >= 4) {
                    val from = (9 - (h.ucci[1] - '0')) * 9 + (h.ucci[0] - 'a')
                    val to = (9 - (h.ucci[3] - '0')) * 9 + (h.ucci[2] - 'a')
                    AutoPlayer.toggle(true)
                    AutoPlayer.playMove(g, from, to) { ok -> if (!ok) message = "自动落子失败（检查无障碍权限）" }
                }
            }
            onDone?.invoke(pick)
        }
    }
}

/** 统一按钮：40dp 高、圆角 10dp、选中态琥珀色描边 */
@Composable
private fun Ctrl(label: String, on: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .height(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (on) BtnOn else BtnBg)
            .border(1.dp, if (on) Accent else Line, RoundedCornerShape(10.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (on) Accent else TextMain,
            fontSize = 13.sp,
            fontFamily = XqFont,
            maxLines = 1,
            overflow = TextOverflow.Clip
        )
    }
}

@Composable
fun App() {
    val ctx = LocalContext.current
    val scope = AppCore.scope
    val gc = AppCore.gc
    // 盘面预览/纠错：自动或帮我下每确认一帧就同步到主棋盘；纠错模式下点格子循环切换棋子。
    var correcting by remember { mutableStateOf(false) }
    var autoStoppedForEdit by remember { mutableStateOf(false) }
    val liveFen = BoardPreview.fen
    val liveRev = BoardPreview.revision
    LaunchedEffect(liveFen, liveRev) {
        if (!correcting && liveFen.isNotEmpty()) gc.adoptFen(liveFen)
    }
    val mpLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val d = res.data
        if (res.resultCode == android.app.Activity.RESULT_OK && d != null) {
            gc.message = "正在读屏…"
            CaptureService.grab(ctx, res.resultCode, d)
        } else {
            gc.message = "没有授予读屏权限"
        }
    }
    DisposableEffect(Unit) {
        CaptureService.listener = object : CaptureService.Listener {
            override fun onFen(fen: String?, lowConfidence: Int, detail: String) {
                if (fen == null) {
                    gc.message = "读屏失败：$detail"
                } else {
                    gc.loadFen(fen, lowConfidence)
                    if (CaptureService.continuous && gc.autoHint) gc.compute(scope)
                }
            }
        }
        onDispose { CaptureService.listener = null }
    }
    gc.appCtx = ctx.applicationContext
    gc.usePc = ctx.getSharedPreferences("float_panel", Context.MODE_PRIVATE).getBoolean("usePc", false)
    ThinkTuning.load(ctx)
    PowerGuard.load(ctx)
    var adaptiveOn by remember { mutableStateOf(ThinkTuning.adaptive) }
    var bookOn by remember { mutableStateOf(ThinkTuning.openingBook) }
    var lowGuardOn by remember { mutableStateOf(PowerGuard.lowBattery) }
    var hotGuardOn by remember { mutableStateOf(PowerGuard.highTemp) }
    // 浮窗开关：初值取 FloatHost 里记住的选择（ensure() 会先把它从 prefs 读出来）。
    var floatOn by remember { mutableStateOf(!FloatHost.userHidden) }
    var bgAlphaPct by remember {
        mutableIntStateOf(
            (ctx.getSharedPreferences("float_panel", Context.MODE_PRIVATE).getFloat("bgAlpha", 0.90f) * 100)
                .toInt().coerceIn(35, 100)
        )
    }
    // 浮窗只要「显示在其他应用上层」权限，和无障碍无关：一进来就挂上
    LaunchedEffect(Unit) {
        JjVision.attach(ctx.applicationContext)
        FloatHost.ensure(ctx)
    }
    val h = gc.hint

    MaterialTheme(
        colorScheme = darkColorScheme(
            background = Bg, surface = CardBg, primary = Accent,
            onBackground = TextMain, onSurface = TextMain
        )
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Bg)
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            // 标题栏
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "象棋助手",
                    color = Accent,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = XqFont
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    if (gc.thinking) "思考中…" else gc.message,
                    color = TextDim,
                    fontSize = 12.sp,
                    fontFamily = XqFont,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "悬浮窗",
                    color = Link,
                    fontSize = 12.sp,
                    fontFamily = XqFont,
                    modifier = Modifier
                        .clickable { startOverlay(ctx) }
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                )
                Text(
                    "诊断包",
                    color = Link,
                    fontSize = 12.sp,
                    fontFamily = XqFont,
                    modifier = Modifier
                        .clickable { LogExport.share(ctx) }
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                )
                Text(
                    "归档",
                    color = Link,
                    fontSize = 12.sp,
                    fontFamily = XqFont,
                    modifier = Modifier
                        .clickable { LogExport.archiveGameAsync(ctx) }
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                )
                Text(
                    "更新",
                    color = Link,
                    fontSize = 12.sp,
                    fontFamily = XqFont,
                    modifier = Modifier
                        .clickable {
                            scope.launch {
                                UpdateChecker.check(ctx)
                                    .onSuccess { info ->
                                        if (info == null) {
                                            Toast.makeText(ctx, "已是最新版本 v" + UpdateChecker.currentVersion(ctx), Toast.LENGTH_SHORT).show()
                                        } else {
                                            Toast.makeText(ctx, "发现 " + info.version + "，开始下载…", Toast.LENGTH_SHORT).show()
                                            runCatching { UpdateChecker.download(ctx, info) { p -> gc.message = "下载中 $p%" } }
                                                .onSuccess { UpdateChecker.install(ctx, it) }
                                                .onFailure { Toast.makeText(ctx, "更新失败：" + it.message, Toast.LENGTH_LONG).show() }
                                        }
                                    }
                                    .onFailure { Toast.makeText(ctx, "检查更新失败：" + it.message, Toast.LENGTH_LONG).show() }
                            }
                        }
                        .padding(start = 4.dp, end = 2.dp, top = 6.dp, bottom = 6.dp)
                )
            }

            // 首次使用 / 权限掉了：缺哪项显示哪项，点按钮直接去系统设置；齐全时不占位置。
            PermissionGuide()

            Spacer(Modifier.height(6.dp))

            // 棋盘
            Box(Modifier.fillMaxWidth().height(300.dp)) {
                BoardCanvas(
                    pos = gc.pos,
                    selected = gc.selected,
                    targets = gc.targets,
                    lastMove = gc.lastMove,
                    hintMove = h?.move,
                    onTap = { if (correcting) gc.cycleSquare(it) else gc.tap(it, scope) },
                    modifier = Modifier.fillMaxSize()
                )
            }

            // 盘面预览状态行：来源、走子方、是否已纠错；按钮切换纠错模式。
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val previewText = when {
                    liveFen.isEmpty() -> "盘面预览：还没有识别结果"
                    correcting -> "纠错模式：点格子切换 空→红方→黑方"
                    BoardPreview.corrected -> "盘面预览：已手动纠错（${BoardPreview.source}）"
                    else -> "盘面预览：${BoardPreview.source}确认的盘面 · 轮到" +
                        (if (liveFen.contains(" w ")) "红方" else "黑方")
                }
                Text(
                    previewText, color = if (correcting) Accent else TextDim, fontSize = 11.sp,
                    fontFamily = XqFont, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Ctrl(if (correcting) "完成纠错" else "盘面纠错", on = correcting, modifier = Modifier.weight(0.42f)) {
                    if (!correcting) {
                        // 自动还在读屏/落子时改盘面会被下一帧识别覆盖，也容易被自动当成新着法：
                        // 进纠错先停自动，改完回注基准，再由用户点「自动」继续。
                        autoStoppedForEdit = AutoDriver.running
                        if (autoStoppedForEdit) {
                            AutoDriver.stop()
                            LogFile.w("BoardEdit", "进入盘面纠错：已暂停自动，避免下一帧覆盖手动修改")
                        }
                        correcting = true
                        gc.message = "纠错模式：点格子切换棋子，改完点「完成纠错」回注自动基准"
                        LogFile.w("BoardEdit", "进入盘面纠错")
                    } else {
                        val err = AutoDriver.adoptManualBoard(BoardPreview.fen, BoardPreview.rawBoard)
                        if (err == null) {
                            correcting = false
                            gc.message = "已回注自动基准" + (if (autoStoppedForEdit) "（自动已暂停，点「自动」按校正盘面继续）" else "；点自动即可按校正盘面走")
                            LogFile.w("BoardEdit", "退出盘面纠错并回注自动基准")
                        } else {
                            gc.message = "回注失败：$err（盘面保留，可继续修改）"
                            LogFile.w("BoardEdit", "回注失败：$err")
                        }
                    }
                }
            }

            Spacer(Modifier.height(4.dp))

            // 控制区：两行等宽按钮，视觉一致
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Ctrl("读屏", modifier = Modifier.weight(1f)) {
                    val mpm = ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    mpLauncher.launch(mpm.createScreenCaptureIntent())
                }
                Ctrl("免授权读", modifier = Modifier.weight(1f)) {
                    gc.message = "正在免授权读屏…"
                    AutoReader.readOnce { shot, detail ->
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            if (shot == null) gc.message = "免授权读屏失败：$detail"
                            else {
                                gc.loadFen(shot.fen, shot.low)
                                gc.compute(scope)
                            }
                        }
                    }
                }
                Ctrl(if (CaptureService.continuous) "停读" else "连读", on = CaptureService.continuous, modifier = Modifier.weight(1f)) {
                    if (CaptureService.continuous) {
                        CaptureService.continuous = false
                        ctx.stopService(Intent(ctx, CaptureService::class.java))
                        gc.message = "已停止连续读屏"
                    } else {
                        CaptureService.continuous = true
                        val mpm = ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                        mpLauncher.launch(mpm.createScreenCaptureIntent())
                    }
                }
                Ctrl(if (gc.auto) "自动✓" else "自动", on = gc.auto, modifier = Modifier.weight(1f)) {
                    // 这里必须真的把自动循环启停，而不是只翻个开关：
                    // 之前只调 AutoPlayer.toggle，界面显示「已开启自动落子」，实际循环根本没跑（踩过）。
                    AutoPlayer.toggle(true)
                    val on = AutoDriver.toggle(ctx)
                    gc.auto = on
                    if (on && !AutoPlayer.available) {
                        gc.message = "请先开启无障碍：设置 → 无障碍 → 象棋助手"
                        try {
                            ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } catch (e: Exception) {
                        }
                    } else if (!on && AutoTapService.current() == null) {
                        // 自动没起来是因为无障碍服务没连着（不是用户点了关闭）
                        gc.message = "无障碍服务未连接：请到设置里重新开启象棋助手无障碍"
                        try {
                            ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } catch (e: Exception) {
                        }
                    } else {
                        gc.message = if (on) "已开启自动落子" else "已关闭自动落子"
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Ctrl("求招", modifier = Modifier.weight(1f)) { gc.compute(scope) }
                Ctrl("算分", modifier = Modifier.weight(1f)) { gc.evaluate(scope) }
                Ctrl("悔棋", modifier = Modifier.weight(1f)) { gc.undo() }
                Ctrl("新局", modifier = Modifier.weight(1f)) { gc.reset() }
            }

            Spacer(Modifier.height(8.dp))

            // 棋盘标定（B 路线 JjVision）：显示状态 + 入口。标定层是系统悬浮窗，
            // 点完「标定」后切回游戏、把棋盘摆成开局再点一次「标定」即可学底图。
            var calibRev by remember { mutableStateOf(0) }
            DisposableEffect(Unit) {
                val l: () -> Unit = { calibRev++ }
                Calib.addListener(l)
                onDispose { Calib.removeListener(l) }
            }
            val calibStatus = remember(calibRev, gc.message) { Calib.status(ctx) }
            val hasCorners = remember(calibRev, gc.message) { JjVision.hasCorners() }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "棋盘标定：$calibStatus",
                    color = if (hasCorners) Color(0xFF81C784) else TextDim,
                    fontSize = 12.sp,
                    fontFamily = XqFont,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Ctrl("标定", on = hasCorners && !Calib.isPending(ctx), modifier = Modifier.weight(0.62f)) {
                    Calib.onClick(ctx)
                }
                Spacer(Modifier.width(8.dp))
                Ctrl("清除标定", modifier = Modifier.weight(0.82f)) {
                    Calib.clear(ctx)
                }
            }

            Spacer(Modifier.height(6.dp))

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("自动提示", color = TextDim, fontSize = 12.sp, fontFamily = XqFont)
                Switch(
                    checked = gc.autoHint,
                    onCheckedChange = { gc.autoHint = it },
                    colors = SwitchDefaults.colors(checkedThumbColor = Accent, checkedTrackColor = Color(0xFF3A3320))
                )
                Spacer(Modifier.width(6.dp))
                Text("思考 ${gc.thinkMs} ms", color = TextDim, fontSize = 12.sp, fontFamily = XqFont)
                Slider(
                    value = gc.thinkMs.toFloat(),
                    onValueChange = {
                        gc.thinkMs = (it / 100f).roundToInt() * 100
                        AutoDriver.thinkMs = gc.thinkMs.toLong()   // 滑杆同步到自动下棋
                        LogFile.w("MainActivity", "滑杆改档 " + gc.thinkMs)
                    },
                    valueRange = 300f..15000f,
                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp)
                )
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("用电脑算棋（需 USB 连电脑）", color = TextDim, fontSize = 12.sp, fontFamily = XqFont)
                Spacer(Modifier.width(6.dp))
                Switch(
                    checked = gc.usePc,
                    onCheckedChange = { v ->
                        gc.usePc = v
                        gc.appCtx?.getSharedPreferences("float_panel", Context.MODE_PRIVATE)
                            ?.edit()?.putBoolean("usePc", v)?.commit()
                        LogFile.w("MainActivity", "用电脑算棋 = " + v)
                    },
                    colors = SwitchDefaults.colors(checkedThumbColor = Accent, checkedTrackColor = Color(0xFF3A3320))
                )
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("自适应思考", color = TextDim, fontSize = 12.sp, fontFamily = XqFont)
                Spacer(Modifier.width(4.dp))
                Switch(
                    checked = adaptiveOn,
                    onCheckedChange = { v ->
                        adaptiveOn = v
                        ThinkTuning.setAdaptive(ctx, v)
                    },
                    colors = SwitchDefaults.colors(checkedThumbColor = Accent, checkedTrackColor = Color(0xFF3A3320))
                )
                Spacer(Modifier.width(4.dp))
                Text("开局库", color = TextDim, fontSize = 12.sp, fontFamily = XqFont)
                Spacer(Modifier.width(4.dp))
                Switch(
                    checked = bookOn,
                    onCheckedChange = { v ->
                        bookOn = v
                        ThinkTuning.setOpeningBook(ctx, v)
                    },
                    colors = SwitchDefaults.colors(checkedThumbColor = Accent, checkedTrackColor = Color(0xFF3A3320))
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    if (adaptiveOn || bookOn) "简单局面省时 · 库招直出" else "已关 · 严格按滑杆档位搜索",
                    color = TextDim,
                    fontSize = 11.sp,
                    fontFamily = XqFont,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("低电保护", color = TextDim, fontSize = 12.sp, fontFamily = XqFont)
                Spacer(Modifier.width(4.dp))
                Switch(
                    checked = lowGuardOn,
                    onCheckedChange = { v ->
                        lowGuardOn = v
                        PowerGuard.setLowBattery(ctx, v)
                    },
                    colors = SwitchDefaults.colors(checkedThumbColor = Accent, checkedTrackColor = Color(0xFF3A3320))
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    if (lowGuardOn) "电量≤14%且未充电时先停自动" else "已关闭 · 低电时不拦自动",
                    color = TextDim,
                    fontSize = 11.sp,
                    fontFamily = XqFont,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("高温保护", color = TextDim, fontSize = 12.sp, fontFamily = XqFont)
                Spacer(Modifier.width(4.dp))
                Switch(
                    checked = hotGuardOn,
                    onCheckedChange = { v ->
                        hotGuardOn = v
                        PowerGuard.setHighTemp(ctx, v)
                    },
                    colors = SwitchDefaults.colors(checkedThumbColor = Accent, checkedTrackColor = Color(0xFF3A3320))
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    if (hotGuardOn) "电池≥48°C时先停自动" else "已关闭 · 高温时不拦自动",
                    color = TextDim,
                    fontSize = 11.sp,
                    fontFamily = XqFont,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("显示悬浮窗", color = TextDim, fontSize = 12.sp, fontFamily = XqFont)
                Spacer(Modifier.width(6.dp))
                Switch(
                    checked = floatOn,
                    onCheckedChange = { v ->
                        floatOn = v
                        FloatHost.setUserVisible(ctx, v)
                    },
                    colors = SwitchDefaults.colors(checkedThumbColor = Accent, checkedTrackColor = Color(0xFF3A3320))
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    if (floatOn) "关掉后自动下棋照跑，只是不显示面板" else "已隐藏 · 自动下棋照跑",
                    color = TextDim,
                    fontSize = 11.sp,
                    fontFamily = XqFont
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("浮窗背景不透明度 ${bgAlphaPct}%", color = TextDim, fontSize = 12.sp, fontFamily = XqFont)
                Slider(
                    value = bgAlphaPct.toFloat(),
                    onValueChange = { v ->
                        bgAlphaPct = v.toInt().coerceIn(35, 100)
                        FloatHost.setBgAlpha(ctx, bgAlphaPct / 100f)
                    },
                    valueRange = 35f..100f,
                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp)
                )
            }

            // 结论卡片
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 110.dp, max = 240.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(CardBg)
                    .border(1.dp, Line, RoundedCornerShape(12.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp)
            ) {
                if (h == null) {
                    Text(
                        if (gc.thinking) "引擎正在计算…" else "点「求招」或直接走棋，这里会显示下一步该怎么走、为什么。浮窗「帮我下」点一下代走一手，长按只支招不出手。",
                        color = TextDim, fontSize = 13.sp, fontFamily = XqFont
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            h.chinese, color = Accent, fontSize = 28.sp,
                            fontWeight = FontWeight.Bold, fontFamily = XqFont
                        )
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(
                                if (h.chinese.isNotBlank() && h.chinese != "??") h.chinese else h.ucci,
                                color = Color(0xFF757575),
                                fontSize = 12.sp,
                                fontFamily = XqFont
                            )
                            Text(h.scoreText, color = Color(0xFF81C784), fontSize = 13.sp, fontFamily = XqFont)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    h.reasons.forEach { r ->
                        Text(
                            "· $r", color = TextMain, fontSize = 13.sp, fontFamily = XqFont,
                            modifier = Modifier.padding(vertical = 2.dp)
                        )
                    }
                    if (h.pvChinese.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "预计：" + h.pvChinese.joinToString("  "),
                            color = Color(0xFF90CAF9), fontSize = 12.sp, fontFamily = XqFont
                        )
                    }
                }
            }

            // 本局时间线：自动下棋 / 帮我下确认落下的每一手（含对手应招），只存在内存里。
            val tlMoves = Timeline.moves
            if (tlMoves.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 54.dp, max = 150.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(CardBg)
                        .border(1.dp, Line, RoundedCornerShape(12.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("本局时间线", color = Accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = XqFont)
                        Spacer(Modifier.weight(1f))
                        Text(
                            if (Timeline.result.isNotEmpty()) Timeline.result else "共 ${tlMoves.size} 手",
                            color = TextDim, fontSize = 11.sp, fontFamily = XqFont
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    tlMoves.forEach { m ->
                        val isRed = m.side == Pc.RED
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 1.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${m.n}.", color = TextDim, fontSize = 11.sp, fontFamily = XqFont, modifier = Modifier.width(24.dp))
                            Text(
                                if (isRed) "红" else "黑",
                                color = if (isRed) Color(0xFFE57373) else Color(0xFF90CAF9),
                                fontSize = 12.sp, fontFamily = XqFont, modifier = Modifier.width(20.dp)
                            )
                            Text(
                                m.cn, color = TextMain, fontSize = 13.sp, fontFamily = XqFont,
                                modifier = Modifier.weight(1f)
                            )
                            if (m.score.isNotEmpty()) {
                                Text(m.score, color = TextDim, fontSize = 10.sp, fontFamily = XqFont, maxLines = 1)
                            }
                        }
                    }
                }
            }

            // 局面评分卡片（点「算分」才有）
            val ev = gc.evalInfo
            if (ev != null || gc.evaluating) {
                Spacer(Modifier.height(8.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(CardBg)
                        .border(1.dp, Line, RoundedCornerShape(12.dp))
                        .padding(14.dp)
                ) {
                    if (ev == null) {
                        Text("引擎正在算分…", color = TextDim, fontSize = 13.sp, fontFamily = XqFont)
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("局面评分", color = TextDim, fontSize = 12.sp, fontFamily = XqFont)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "${ev.source}  深度 ${ev.depth}  ${ev.elapsedMs}ms",
                                color = Color(0xFF757575), fontSize = 11.sp, fontFamily = XqFont
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            xq.EvalText.scoreLabel(ev.redCp, ev.mateRed),
                            color = if (ev.redCp >= 0) Color(0xFFE57373) else Color(0xFF90CAF9),
                            fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = XqFont
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "红方胜率约 ${xq.EvalText.winRateText(ev.redCp)}",
                            color = TextMain, fontSize = 13.sp, fontFamily = XqFont
                        )
                        Spacer(Modifier.height(6.dp))
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color(0xFF90CAF9))
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth((winRate(ev.redCp) / 100.0).toFloat())
                                    .height(8.dp)
                                    .background(Color(0xFFE57373))
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        ev.top.forEachIndexed { i, t ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "${i + 1}.", color = TextDim, fontSize = 12.sp,
                                    fontFamily = XqFont, modifier = Modifier.width(20.dp)
                                )
                                Text(
                                    t.chinese, color = Accent, fontSize = 14.sp,
                                    fontFamily = XqFont, modifier = Modifier.width(92.dp)
                                )
                                // 2026-12-19：主列改成 JJ 风格的「红优31分 / 黑优31分」，胜率缩到后面灰字。
                                Text(
            xq.EvalText.scoreLabel(t.redCp, t.mateRed),
                                    color = TextMain, fontSize = 13.sp,
                                    fontFamily = XqFont, modifier = Modifier.width(82.dp)
                                )
                                Text(
                                    if (t.mateRed != null && t.mateRed != 0) {
                                        if (t.mateRed > 0) "红方${t.mateRed}步杀" else "黑方${-t.mateRed}步杀"
                                    } else xq.EvalText.winRateText(t.redCp),
                                    color = Color(0xFF757575),
                                    fontSize = 12.sp, fontFamily = XqFont
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LogFile.init(this)
        Watchdog.start()
        setContent { App() }
    }
}

fun startOverlay(ctx: android.content.Context) {
    if (!Settings.canDrawOverlays(ctx)) {
        ctx.startActivity(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } else {
        FloatHost.ensure(ctx)
    }
}
