package com.bp.tracker

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

object ReminderStore {
    const val PREFS = "bp_reminders"

    fun canScheduleExactAlarms(ctx: Context): Boolean {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }

    fun statusJson(ctx: Context): String {
        val o = JSONObject()
        o.put("exact", canScheduleExactAlarms(ctx))
        o.put("count", JSONArray(load(ctx)).length())
        return o.toString()
    }

    fun load(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("list", "[]") ?: "[]"

    // 同步网页端提醒设置到系统闹钟
    fun sync(ctx: Context, json: String): Boolean {
        return try {
            val arr = JSONArray(json)
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString("list", json).apply()
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            // 先清掉旧闹钟再重建
            for (i in 0 until arr.length()) {
                val r = arr.getJSONObject(i)
                cancel(ctx, am, r)
            }
            for (i in 0 until arr.length()) {
                val r = arr.getJSONObject(i)
                if (r.optBoolean("enabled", true)) schedule(ctx, am, r)
            }
            true
        } catch (e: Exception) { false }
    }

    private fun requestCode(r: JSONObject) = (r.optString("id", "r").hashCode() and 0x7FFFFFFF)

    private fun pending(ctx: Context, r: JSONObject): PendingIntent {
        val it = Intent(ctx, ReminderReceiver::class.java)
            .putExtra("title", r.optString("title", "吃药提醒"))
            .putExtra("rid", r.optString("id", "r"))
        return PendingIntent.getBroadcast(ctx, requestCode(r), it,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun schedule(ctx: Context, am: AlarmManager, r: JSONObject) {
        val intervalDays = r.optInt("intervalDays", 1).coerceAtLeast(1)
        // startDay: "yyyy-MM-dd" 起始日，计算下一次触发时间
        val startDay = r.optString("startDay", "")
        val cal = java.util.Calendar.getInstance()
        if (startDay.isNotEmpty()) {
            try {
                val p = startDay.split("-")
                cal.set(java.util.Calendar.YEAR, p[0].toInt())
                cal.set(java.util.Calendar.MONTH, p[1].toInt() - 1)
                cal.set(java.util.Calendar.DAY_OF_MONTH, p[2].toInt())
            } catch (e: Exception) { }
        }
        cal.set(java.util.Calendar.HOUR_OF_DAY, r.optInt("hour", 8))
        cal.set(java.util.Calendar.MINUTE, r.optInt("minute", 0))
        cal.set(java.util.Calendar.SECOND, 0)
        val interval = intervalDays * 86400000L
        var t = cal.timeInMillis
        while (t <= System.currentTimeMillis()) t += interval
        if (Build.VERSION.SDK_INT >= 31 && !canScheduleExactAlarms(ctx)) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pending(ctx, r))
        } else {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pending(ctx, r))
        }
    }

    private fun cancel(ctx: Context, am: AlarmManager, r: JSONObject) {
        try { am.cancel(pending(ctx, r)) } catch (e: Exception) { }
    }

    // 触发后推到下一次（周期提醒）
    fun rescheduleNext(ctx: Context, rid: String) {
        val arr = JSONArray(load(ctx))
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            if (r.optString("id") == rid) {
                val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                val interval = r.optInt("intervalDays", 1).coerceAtLeast(1) * 86400000L
                val pi = pending(ctx, r)
                var t = System.currentTimeMillis() + interval
                if (Build.VERSION.SDK_INT >= 31 && !canScheduleExactAlarms(ctx)) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
                } else {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
                }
                return
            }
        }
    }
}
