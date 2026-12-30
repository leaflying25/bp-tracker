package com.bp.tracker

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * 提醒的存储与调度。
 * JS 侧把全部提醒（含所有成员）通过 AndroidBP.syncReminders(json) 传进来，
 * 这里写入 SharedPreferences 并逐条注册精确闹钟；触发后由 ReminderReceiver 自动排下一次。
 */
object ReminderStore {

    private const val PREFS = "bp_reminders"
    private const val KEY_LIST = "list"
    const val CHANNEL_ID = "bp_med_reminder"

    data class Reminder(
        val id: String,
        val title: String,
        val hour: Int,
        val minute: Int,
        val intervalDays: Int,
        val startDay: Long,   // 起始日期的"天数序号"（epochDays），用于隔 N 天对齐
        val userLabel: String,
        val enabled: Boolean
    )

    fun fromJson(json: String): List<Reminder> {
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id", "").take(64)
                if (id.isEmpty()) return@mapNotNull null
                Reminder(
                    id = id,
                    title = o.optString("title", "吃药提醒").take(60),
                    hour = o.optInt("hour", 8).coerceIn(0, 23),
                    minute = o.optInt("minute", 0).coerceIn(0, 59),
                    intervalDays = o.optInt("intervalDays", 1).coerceIn(1, 365),
                    startDay = o.optLong("startDay", 0L),
                    userLabel = o.optString("userLabel", "").take(20),
                    enabled = o.optBoolean("enabled", true)
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveAll(context: Context, reminders: List<Reminder>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LIST, JSONArray().apply {
                reminders.forEach { r ->
                    put(JSONObject().apply {
                        put("id", r.id)
                        put("title", r.title)
                        put("hour", r.hour)
                        put("minute", r.minute)
                        put("intervalDays", r.intervalDays)
                        put("startDay", r.startDay)
                        put("userLabel", r.userLabel)
                        put("enabled", r.enabled)
                    })
                }
            }.toString())
            .apply()
    }

    fun loadAll(context: Context): List<Reminder> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LIST, null) ?: return emptyList()
        return fromJson(raw)
    }

    /** 计算某条提醒的下一次触发时间（毫秒），无下一次返回 null */
    fun nextTriggerAt(r: Reminder, now: Calendar = Calendar.getInstance()): Long? {
        val today = TimeUnit.MILLISECONDS.toDays(now.timeInMillis)
        // 与 startDay 对齐：只在 (day - startDay) % interval == 0 的当天 hh:mm 触发
        var day = today
        // 今天若不在周期上，向后找最近的周期日
        if (r.startDay > 0 && ((day - r.startDay) % r.intervalDays) != 0L) {
            val offset = r.intervalDays - ((day - r.startDay) % r.intervalDays)
            day += offset
        }
        while (true) {
            val c = (now.clone() as Calendar).apply {
                timeInMillis = TimeUnit.DAYS.toMillis(day)
                set(Calendar.HOUR_OF_DAY, r.hour)
                set(Calendar.MINUTE, r.minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            if (c.timeInMillis > now.timeInMillis + 1000L) return c.timeInMillis
            day += r.intervalDays
            // 防御：最多向后找 400 个周期
            if (day - today > 400L) return null
        }
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        // 提醒声/震动跟随系统通知设置（用户可在系统设置里改这个渠道）
        val ch = NotificationChannel(
            CHANNEL_ID,
            "吃药提醒",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "血压记录应用的服药提醒"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 400, 250, 400)
            setSound(
                android.provider.Settings.System.DEFAULT_NOTIFICATION_URI,
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION_EVENT)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
        }
        nm.createNotificationChannel(ch)
    }

    fun scheduleAll(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.canScheduleExactAlarms()
        } else true
        loadAll(context).filter { it.enabled }.forEach { r ->
            val at = nextTriggerAt(r) ?: return@forEach
            val pi = PendingIntent.getBroadcast(
                context,
                r.id.hashCode(),
                Intent(context, ReminderReceiver::class.java).apply {
                    putExtra("id", r.id)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            // 尽量用精确闹钟；系统不允许时退回非精确（最多延迟十几分钟）
            if (canExact && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }
    }

    /** 触发一次后，重新安排这条提醒的下一轮 */
    fun rescheduleAfterFire(context: Context, id: String) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val r = loadAll(context).firstOrNull { it.id == id } ?: return
        if (!r.enabled) return
        val at = nextTriggerAt(r) ?: return
        val pi = PendingIntent.getBroadcast(
            context,
            r.id.hashCode(),
            Intent(context, ReminderReceiver::class.java).apply { putExtra("id", r.id) },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.canScheduleExactAlarms()
        } else true
        if (canExact && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            am.setExact(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }
}
