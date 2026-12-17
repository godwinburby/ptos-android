package com.godwinburby.ptosandroid

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray

/**
 * Converts reminders produced by PTOS's own Python todo parser into Android alarms.
 * Alarm identity is derived from the PTOS todo identity so a resync replaces stale alarms.
 */
object ReminderScheduler {
    private const val PREFS = "ptos_native_reminders"
    private const val KEY_IDS = "scheduled_ids"
    private const val CHANNEL_ID = "ptos_todo_reminders"

    fun sync(context: Context, remindersJson: String) {
        createNotificationChannel(context)
        val reminders = JSONArray(remindersJson)
        val desired = linkedSetOf<String>()
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val previous = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_IDS, emptySet())?.toSet() ?: emptySet()

        for (index in 0 until reminders.length()) {
            val item = reminders.optJSONObject(index) ?: continue
            val id = item.optString("id")
            val fireAt = item.optLong("fire_at_ms", 0L)
            if (id.isBlank() || fireAt <= System.currentTimeMillis()) continue
            desired.add(id)
            val intent = Intent(context, TodoReminderReceiver::class.java).apply {
                action = TodoReminderReceiver.ACTION_SHOW_REMINDER
                putExtra(TodoReminderReceiver.EXTRA_ID, id)
                putExtra(TodoReminderReceiver.EXTRA_TITLE, item.optString("title", "PTOS reminder"))
                putExtra(TodoReminderReceiver.EXTRA_BODY, item.optString("body", "A task is due soon."))
            }
            val pending = PendingIntent.getBroadcast(
                context, id.hashCode() and 0x7fffffff, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                alarmManager.canScheduleExactAlarms()) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pending)
            } else {
                // Android may defer this while Doze is active. Exact-alarm access is optional.
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pending)
            }
        }

        // Cancel alarms for tasks completed, deleted or rescheduled since the last sync.
        for (oldId in previous - desired) {
            val intent = Intent(context, TodoReminderReceiver::class.java).apply {
                action = TodoReminderReceiver.ACTION_SHOW_REMINDER
            }
            val pending = PendingIntent.getBroadcast(
                context, oldId.hashCode() and 0x7fffffff, intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pending != null) {
                alarmManager.cancel(pending)
                pending.cancel()
            }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet(KEY_IDS, desired).apply()
    }

    fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            val channel = android.app.NotificationChannel(
                CHANNEL_ID, "PTOS todo reminders", android.app.NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notifications for scheduled PTOS tasks"
            }
            manager.createNotificationChannel(channel)
        }
    }

    internal fun channelId(): String = CHANNEL_ID
}
