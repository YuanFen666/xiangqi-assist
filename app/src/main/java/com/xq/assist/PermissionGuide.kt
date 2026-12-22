package com.xq.assist

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** 首次使用/权限掉了时的三步自检：无障碍、悬浮窗、忽略电池优化。缺哪项就只显示哪一项。 */
data class PermissionState(val accessibility: Boolean, val overlay: Boolean, val batteryOk: Boolean) {
    val allOk: Boolean get() = accessibility && overlay && batteryOk

    companion object {
        fun read(ctx: Context): PermissionState {
            val a11y = AutoTapService.current() != null
            val overlay = Settings.canDrawOverlays(ctx)
            val battery = try {
                val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
                pm.isIgnoringBatteryOptimizations(ctx.packageName)
            } catch (t: Throwable) {
                false
            }
            return PermissionState(a11y, overlay, battery)
        }
    }
}

@Composable
fun PermissionGuide() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    // 用户去系统设置里开完权限回来，页面不重建，所以每 1.2 秒重读一次状态。
    LaunchedEffect(Unit) {
        while (true) {
            delay(1200)
            tick++
        }
    }
    val st = remember(tick) { PermissionState.read(ctx) }
    if (st.allOk) return

    val accent = Color(0xFFFFD54F)
    val warn = Color(0xFFFF8A80)
    val dim = Color(0xFFB8BDC7)
    val bg = Color(0xFF1A1C23)

    fun open(intent: Intent, tag: String) {
        LogFile.w("PermGuide", "点「去开启」：$tag")
        try {
            ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (t: Throwable) {
            LogFile.w("PermGuide", "打不开设置 $tag：$t")
        }
    }

    @Composable
    fun Item(ok: Boolean, title: String, hint: String, action: String, onGo: () -> Unit) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(if (ok) "✓" else "!", color = if (ok) accent else warn, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Text(title + (if (ok) "：已开启" else "：未开启"), color = if (ok) accent else warn, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                if (!ok) Text(hint, color = dim, fontSize = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(6.dp))
            if (!ok) {
                Text(
                    action,
                    color = Color(0xFF101218),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(accent)
                        .clickable { onGo() }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }

    Column(
        Modifier.fillMaxWidth().padding(bottom = 6.dp)
            .clip(RoundedCornerShape(8.dp)).background(bg).padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Text(
            if (st.accessibility && st.overlay) "还差一项：忽略电池优化，否则锁屏/后台时自动可能被系统停掉"
            else "首次使用 / 权限自检：缺的项点右边按钮去系统设置开启，回来会自动更新",
            color = dim, fontSize = 11.sp, fontWeight = FontWeight.Bold
        )
        Item(
            st.accessibility, "无障碍服务", "自动下棋、读屏、点击都靠它（设置 → 无障碍 → 已下载的应用 → 象棋助手）", "去开启"
        ) {
            open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), "无障碍")
        }
        Item(
            st.overlay, "悬浮窗（显示在其他应用上层）", "浮窗条和标定取点层需要它（设置 → 应用 → 象棋助手 → 悬浮窗）", "去开启"
        ) {
            open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + ctx.packageName)), "悬浮窗")
        }
        Item(
            st.batteryOk, "忽略电池优化", "防止 ColorOS 在后台冻结象棋助手（电池 → 不限制电量使用）", "去设置"
        ) {
            // 直接弹系统「允许始终后台运行？」确认框；个别系统没有该页时退回电池优化列表。
            val direct = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                android.net.Uri.parse("package:" + ctx.packageName)
            )
            try {
                ctx.startActivity(direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                LogFile.w("PermGuide", "点「去开启」：电池优化（系统确认框）")
            } catch (t: Throwable) {
                open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), "电池优化")
            }
        }
    }
}
