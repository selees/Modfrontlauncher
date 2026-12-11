package com.tossfront.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager

class AlarmTriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_TRIGGER_ALARM) return
        val alarmId = intent.getStringExtra(EXTRA_ALARM_ID) ?: "scheduled"
        val alarmLabel = intent.getStringExtra(EXTRA_ALARM_LABEL) ?: "기상 알람"

        // Briefly wake screen if device was asleep
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            @Suppress("DEPRECATION")
            val wl = pm?.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "FrontLauncher:AlarmWakeLock"
            )
            wl?.acquire(10_000L)
        }

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            action = ACTION_TRIGGER_ALARM
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
            putExtra(EXTRA_ALARM_ID, alarmId)
            putExtra(EXTRA_ALARM_LABEL, alarmLabel)
        }
        runCatching { context.startActivity(launchIntent) }
    }

    companion object {
        const val ACTION_TRIGGER_ALARM = "com.tossfront.launcher.ACTION_TRIGGER_ALARM"
        const val EXTRA_ALARM_ID = "extra_alarm_id"
        const val EXTRA_ALARM_LABEL = "extra_alarm_label"
    }
}
