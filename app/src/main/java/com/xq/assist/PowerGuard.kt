package com.xq.assist

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.BatteryManager

/**
 * 自动模式的省电/温控闸门。
 *
 * 只读系统粘性电量广播，不改任何系统设置；每 5 秒最多查询一次，避免每次轮询都跨进程取状态。
 * 低电且未充电、电池温度过高时主动停自动。两项分别可在主界面关闭，默认都开。
 */
object PowerGuard {
    private const val PREFS = "power_guard"
    private const val K_LOW = "lowBattery"
    private const val K_HOT = "highTemp"

    data class State(val percent: Int, val charging: Boolean, val tempC: Float)

    @Volatile private var cachedAt = 0L
    @Volatile private var cached = State(-1, true, 0f)

    @Volatile var lowBattery: Boolean = true
        private set
    @Volatile var highTemp: Boolean = true
        private set

    fun load(ctx: Context) {
        val p = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        lowBattery = p.getBoolean(K_LOW, true)
        highTemp = p.getBoolean(K_HOT, true)
    }

    fun setLowBattery(ctx: Context, on: Boolean) {
        lowBattery = on
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(K_LOW, on).apply()
        LogFile.w("PowerGuard", "低电保护开关 = $on")
    }

    fun setHighTemp(ctx: Context, on: Boolean) {
        highTemp = on
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(K_HOT, on).apply()
        LogFile.w("PowerGuard", "高温保护开关 = $on")
    }

    /** 新开自动时强制读一次硬件/系统当前值，不沿用上一轮最多 5 秒前的缓存。 */
    fun invalidate() {
        cachedAt = 0L
    }

    fun read(ctx: Context): State {
        val now = System.currentTimeMillis()
        if (now - cachedAt < 5000L) return cached
        var note = ""
        var i: Intent? = null
        try {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            i = if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(null, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                ctx.registerReceiver(null, filter)
            }
        } catch (t: Throwable) {
            note = "粘性广播异常=${t.javaClass.simpleName}:${t.message}"
        }
        val bm = try { ctx.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager } catch (_: Throwable) { null }
        val cap = try { bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1 } catch (_: Throwable) { -1 }
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val pctFromBroadcast = if (level >= 0 && scale > 0) level * 100 / scale else -1
        val pct = if (pctFromBroadcast in 0..100) pctFromBroadcast else cap
        val propStatus = try {
            bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_STATUS) ?: BatteryManager.BATTERY_STATUS_UNKNOWN
        } catch (_: Throwable) { BatteryManager.BATTERY_STATUS_UNKNOWN }
        val broadcastStatus = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val status = if (broadcastStatus >= 0) broadcastStatus else propStatus
        val plugged = i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val bmCharging = try { bm?.isCharging == true } catch (_: Throwable) { false }
        // 粘性广播是当时快照；只有拿不到广播时才退回 BatteryManager 的聚合状态。
        val charging = if (i != null) {
            plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
        } else bmCharging
        val rawTemp = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val temp = if (rawTemp > 0) rawTemp / 10f else 0f
        val s = State(pct, charging, temp)
        val src = "广播=${i != null} 广播level=$level/$scale 容量Property=$cap 状态=$status(Property=$propStatus) 插电类型=$plugged 温度原始=$rawTemp"
        val prev = cached
        cached = s
        cachedAt = now
        if (s != prev || note.isNotEmpty()) {
            LogFile.w("PowerGuard", "电池读数 电量=${s.percent}% 充电=${s.charging} 温度=${s.tempC}°C $src $note".trim())
        }
        return s
    }

    /** 返回非空就是应当停自动的中文原因 */
    fun blockReason(ctx: Context): String? {
        // 每步直接读偏好：自动运行中关掉某一项也能立刻放行，不依赖进程内缓存。
        val p = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val checkLow = p.getBoolean(K_LOW, true)
        val checkHot = p.getBoolean(K_HOT, true)
        if (!checkLow && !checkHot) return null
        val s = read(ctx)
        if (checkLow && s.percent in 1..14 && !s.charging) return "电量只剩${s.percent}%且没在充电，自动先停，插上电再开"
        if (checkHot && s.tempC >= 48f) return "电池温度${s.tempC.toInt()}°C偏高，自动先停，凉下来再开"
        return null
    }
}
