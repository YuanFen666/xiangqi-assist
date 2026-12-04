package com.xq.assist

import android.content.Context
import android.media.projection.MediaProjectionManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import xq.Engine
import xq.Position
import xq.Explain
import xq.Reason

class GameController {
    var pos by mutableStateOf(Position())
    var hint by mutableStateOf<Reason.Hint?>(null)
    var thinking by mutableStateOf(false)
    var selected by mutableStateOf(-1)
    var targets by mutableStateOf<Set<Int>>(emptySet())
    var lastMove by mutableStateOf(0)
    var message by mutableStateOf("点你的棋子选中，再点落点")
    var thinkMs by mutableIntStateOf(1500)
    var appCtx: android.content.Context? = null
    var autoHint by mutableStateOf(true)
    var auto by mutableStateOf(false)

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
        val cap = pos.doMove(m)
        undoStack.add(m to cap)
        lastMove = m
        selected = -1
        targets = emptySet()
        pos = pos.clone()
        message = "已走 " + xq.Notation.ucci(m)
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

    fun compute(scope: CoroutineScope) {
        val ctx = appCtx
        if (thinking) return
        val snapshot = pos.clone()
        thinking = true
        scope.launch {
            val h = withContext(Dispatchers.Default) {
                val fen = snapshot.toFen()
                // 先用 Pikafish（真·最优解），拿不到再退回自研引擎
                val pik = if (ctx != null) PikafishHost.analyze(ctx, fen, thinkMs.toLong()) else null
                val byPik = if (pik != null) Explain.toHint(fen, pik) else null
                byPik ?: run {
                    val eng = Engine(snapshot, ttBits = 16)
                    val r = eng.think(64, thinkMs.toLong())
                    Reason.explain(snapshot, r)
                }
            }
            hint = h
            thinking = false
            HintBus.publish(h)
            if (auto && AutoPlayer.available && CaptureService.lastGrid != null) {
                val g = CaptureService.lastGrid!!
                if (h.ucci.length >= 4) {
                    val from = (9 - (h.ucci[1] - '0')) * 9 + (h.ucci[0] - 'a')
                    val to = (9 - (h.ucci[3] - '0')) * 9 + (h.ucci[2] - 'a')
                    AutoPlayer.toggle(true)
                    AutoPlayer.playMove(g, from, to) { ok -> if (!ok) message = "自动落子失败（检查无障碍权限）" }
                }
            }
        }
    }
}

@Composable
fun App() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val gc = remember { GameController() }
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
    val h = gc.hint

    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF121212))
            .padding(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("象棋助手", color = Color(0xFFE8C48A), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(10.dp))
            Text(
                if (gc.thinking) "思考中…" else gc.message,
                color = Color(0xFF9E9E9E), fontSize = 12.sp, modifier = Modifier.weight(1f)
            )
            Text(
                "悬浮窗",
                color = Color(0xFF64B5F6),
                fontSize = 12.sp,
                modifier = Modifier
                    .padding(start = 6.dp)
                    .clickable { startOverlay(ctx) }
                    .padding(6.dp)
            )
            Text(
                "更新",
                color = Color(0xFF64B5F6),
                fontSize = 12.sp,
                modifier = Modifier
                    .padding(start = 2.dp)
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
                    .padding(6.dp)
            )
        }

        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            BoardCanvas(
                pos = gc.pos,
                selected = gc.selected,
                targets = gc.targets,
                lastMove = gc.lastMove,
                hintMove = h?.move,
                onTap = { gc.tap(it, scope) },
                modifier = Modifier.fillMaxSize()
            )
        }

        Row(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(onClick = {
                val mpm = ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mpLauncher.launch(mpm.createScreenCaptureIntent())
            }, modifier = Modifier.weight(1f)) { Text("读屏") }
            Button(onClick = {
                if (CaptureService.continuous) {
                    CaptureService.continuous = false
                    ctx.stopService(Intent(ctx, CaptureService::class.java))
                    gc.message = "已停止连续读屏"
                } else {
                    CaptureService.continuous = true
                    val mpm = ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    mpLauncher.launch(mpm.createScreenCaptureIntent())
                }
            }, modifier = Modifier.weight(1f)) { Text(if (CaptureService.continuous) "停读" else "连读") }
            Button(onClick = {
                gc.auto = !gc.auto
                AutoPlayer.toggle(gc.auto)
                if (gc.auto && !AutoPlayer.available) {
                    gc.message = "请先开启无障碍：设置 → 无障碍 → 象棋助手"
                    try {
                        ctx.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e: Exception) {
                    }
                } else {
                    gc.message = if (gc.auto) "已开启自动落子" else "已关闭自动落子"
                }
            }, modifier = Modifier.weight(1f)) { Text(if (gc.auto) "自动✓" else "自动") }
            Button(onClick = { gc.compute(scope) }, modifier = Modifier.weight(1f)) { Text("求招") }
            Button(onClick = { gc.undo() }, modifier = Modifier.weight(1f)) { Text("悔棋") }
            Button(onClick = { gc.reset() }, modifier = Modifier.weight(1f)) { Text("新局") }
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("自动提示", color = Color(0xFFBDBDBD), fontSize = 12.sp)
            Switch(checked = gc.autoHint, onCheckedChange = { gc.autoHint = it })
            Spacer(Modifier.width(8.dp))
            Text("思考 ${gc.thinkMs} ms", color = Color(0xFFBDBDBD), fontSize = 12.sp)
            Slider(
                value = gc.thinkMs.toFloat(),
                onValueChange = { gc.thinkMs = (it / 100f).roundToInt() * 100 },
                valueRange = 300f..5000f,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
            )
        }

        Card(
            Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 260.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
            shape = RoundedCornerShape(10.dp)
        ) {
            Column(Modifier.padding(12.dp).verticalScroll(rememberScrollState())) {
                if (h == null) {
                    Text(
                        if (gc.thinking) "引擎正在计算…" else "点「求招」或直接走棋，这里会显示下一步该怎么走、为什么。",
                        color = Color(0xFF9E9E9E), fontSize = 13.sp
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(h.chinese, color = Color(0xFFFFD54F), fontSize = 30.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(h.ucci, color = Color(0xFF757575), fontSize = 12.sp)
                            Text(h.scoreText, color = Color(0xFF81C784), fontSize = 13.sp)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    h.reasons.forEach { r ->
                        Text("· $r", color = Color(0xFFE0E0E0), fontSize = 13.sp,
                            modifier = Modifier.padding(vertical = 2.dp))
                    }
                    if (h.pvChinese.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text("预计：" + h.pvChinese.joinToString("  "), color = Color(0xFF90CAF9), fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        ctx.startService(Intent(ctx, OverlayService::class.java))
    }
}
