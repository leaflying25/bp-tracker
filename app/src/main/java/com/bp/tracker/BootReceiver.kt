package com.bp.tracker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 手机重启后系统会清掉闹钟，这里重新排上 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            ReminderStore.ensureChannel(context)
            ReminderStore.scheduleAll(context)
        }
    }
}
