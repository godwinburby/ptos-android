package com.godwinburby.ptosandroid

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import org.json.JSONArray

/**
 * Converts reminders produced by PTOS's own Python todo parser into Android alarms.
 * Alarm identity is derived from the PTOS todo identity so a resync replaces stale alarms.
 */
object ReminderScheduler {
    private const val TAG = "PTOSReminderScheduler"
    private const val PREFS = "ptos_native_reminders"
    private const val KEY_IDS = "scheduled_ids"
    private const val KEY_FIRED = "fired_ids"
    private const val CHANNEL_ID = "ptos_todo_reminders"

    fun sync(context: Context, remindersJson: String) {
        createNotificationChannel(context)
        val reminders = JSONArray(remindersJson)
        val desired = linkedSetOf<String>()
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val previous = preferences.getStringSet(KEY_IDS, emptySet())?.toSet() ?: emptySet()
        val fired = preferences.getStringSet(KEY_FIRED, emptySet())?.toMutableSet() ?: mutableSetOf()
        val activeIds = linkedSetOf<String>()
        var scheduledCount = 0
        var alreadyFiredCount = 0

        ReminderDiagnostics.record(context, "Scheduling snapshot received: reminders=${reminders.length()} previousAlarms=${previous.size}")
        Log.i(TAG, "Scheduling snapshot received: reminders=${reminders.length()} previousAlarms=${previous.size}")

        for (index in 0 until reminders.length()) {
            val item = reminders.optJSONObject(index) ?: continue
            val id = item.optString("id")
            val fireAt = item.optLong("fire_at_ms", 0L)
            if (id.isBlank() || fireAt <= 0L) {
                ReminderDiagnostics.record(context, "WARNING: Skipping invalid reminder at index=$index")
                Log.w(TAG, "Skipping invalid reminder at index=$index")
                continue
            }
            activeIds.add(id)
            if (id in fired) {
                alreadyFiredCount += 1
                Log.d(TAG, "Reminder already fired; not rescheduling id=$id")
                continue
            }
            desired.add(id)
            val todoId = item.opt("todo_id")
                ?.takeIf { it != org.json.JSONObject.NULL }
                ?.toString()
                ?.takeIf { it.isNotBlank() }
            val intent = Intent(context, TodoReminderReceiver::class.java).apply {
                action = TodoReminderReceiver.ACTION_SHOW_REMINDER
                putExtra(TodoReminderReceiver.EXTRA_ID, id)
                putExtra(TodoReminderReceiver.EXTRA_TITLE, item.optString("title", "PTOS reminder"))
                putExtra(TodoReminderReceiver.EXTRA_BODY, item.optString("body", "A task is due soon."))
                if (todoId != null) putExtra(TodoReminderReceiver.EXTRA_TODO_ID, todoId)
            }
            val pending = PendingIntent.getBroadcast(
                context, id.hashCode() and 0x7fffffff, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val scheduledAt = maxOf(fireAt, System.currentTimeMillis() + 1000L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                alarmManager.canScheduleExactAlarms()) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, scheduledAt, pending)
            } else {
                // Android may defer this while Doze is active. Exact-alarm access is optional.
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, scheduledAt, pending)
            }
            scheduledCount += 1
            ReminderDiagnostics.record(context, "Alarm scheduled: todoId=${todoId ?: "none"} fireAtMs=$scheduledAt exact=${Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()}")
            Log.i(
                TAG,
                "Alarm scheduled: id=$id todoId=${todoId ?: "none"} " +
                    "fireAtMs=$scheduledAt delayMs=${scheduledAt - System.currentTimeMillis()} " +
                    "exact=${Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()}"
            )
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
        fired.retainAll(activeIds)
        preferences.edit()
            .putStringSet(KEY_IDS, desired)
            .putStringSet(KEY_FIRED, fired)
            .apply()
        ReminderDiagnostics.record(context, "Alarm reconciliation finished: scheduled=$scheduledCount alreadyFired=$alreadyFiredCount cancelled=${(previous - desired).size}")
        Log.i(
            TAG,
            "Alarm reconciliation finished: scheduled=$scheduledCount alreadyFired=$alreadyFiredCount " +
                "cancelled=${(previous - desired).size}"
        )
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

    fun markFired(context: Context, id: String) {
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val fired = preferences.getStringSet(KEY_FIRED, emptySet())?.toMutableSet() ?: mutableSetOf()
        fired.add(id)
        preferences.edit().putStringSet(KEY_FIRED, fired).apply()
    }

    internal fun channelId(): String = CHANNEL_ID
}
