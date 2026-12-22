package com.xq.assist

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/**
 * 自动模式的省电/温控闸门。
 *
 * 只读系统粘性电量广播，不改任何系统设置；每 5 秒最多查询一次，避免每次轮询都跨进程取状态。
 * 低电且未充电时主动停自动；电池温度过高时也停，避免长时间边充边跑。
 */
object PowerGuard {
    data class State(val percent: Int, val charging: Boolean, val tempC: Float)

    @Volatile private var cachedAt = 0L
    @Volatile private var cached = State(-1, true, 0f)

    fun read(ctx: Context): State {
        val now = System.currentTimeMillis()
        if (now - cachedAt < 5000L) return cached
        val s = try {
            val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
            val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
                ?: BatteryManager.BATTERY_STATUS_UNKNOWN
            val plugged = i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
            val charging = plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            val temp = (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
            State(pct, charging, temp)
        } catch (_: Throwable) {
            State(-1, true, 0f)
        }
        cached = s
        cachedAt = now
        return s
    }

    /** 返回非空就是应当停自动的中文原因 */
    fun blockReason(ctx: Context): String? {
        val s = read(ctx)
        if (s.percent in 1..14 && !s.charging) return "电量只剩${s.percent}%且没在充电，自动先停，插上电再开"
        if (s.tempC >= 48f) return "电池温度${s.tempC.toInt()}°C偏高，自动先停，凉下来再开"
        return null
    }
}
