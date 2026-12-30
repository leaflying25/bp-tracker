package com.bp.tracker

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

/** 闹钟触发：弹出"该吃药了"通知，并把这条提醒排到下一轮 */
class ReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: return
        val r = ReminderStore.loadAll(context).firstOrNull { it.id == id } ?: return
        if (!r.enabled) return

        ReminderStore.ensureChannel(context)
        val title = r.title.ifBlank { "吃药提醒" }
        val text = buildString {
            append("%02d:%02d".format(r.hour, r.minute))
            if (r.intervalDays > 1) append(" · 每 ${r.intervalDays} 天")
            if (r.userLabel.isNotBlank()) append(" · ${r.userLabel}")
        }

        val open = PendingIntent.getActivity(
            context,
            id.hashCode(),
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("openReminders", true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif: Notification = NotificationCompat.Builder(context, ReminderStore.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text + "　到点了，记得按量服药～"))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(id.hashCode(), notif)

        // 触发后自动安排下一次（每天 / 隔 N 天）
        ReminderStore.rescheduleAfterFire(context, id)
    }
}
