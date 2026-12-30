package com.bp.tracker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 恢复闹钟的兜底入口。
 * 除了开机完成，还监听：快速开机（部分 ROM）、时间/时区变化、应用升级后首次启动。
 * 这些场景下系统都会清掉已注册的闹钟，需要重新排上。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val a = intent.action ?: return
        val ok = a == Intent.ACTION_BOOT_COMPLETED ||
            a == "android.intent.action.QUICKBOOT_POWERON" ||
            a == "android.intent.action.LOCKED_BOOT_COMPLETED" ||
            a == Intent.ACTION_TIME_CHANGED ||
            a == Intent.ACTION_TIMEZONE_CHANGED ||
            a == Intent.ACTION_MY_PACKAGE_REPLACED
        if (ok) {
            ReminderStore.ensureChannel(context)
            ReminderStore.scheduleAll(context)
        }
    }
}
