package com.godwinburby.ptosandroid

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

class TodoReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SHOW_REMINDER) return
        ReminderScheduler.createNotificationChannel(context)
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "PTOS reminder"
        val body = intent.getStringExtra(EXTRA_BODY) ?: "A task is due soon."
        val openIntent = Intent(context, MainActivity::class.java).apply {
            intent.getStringExtra(EXTRA_TODO_ID)
                ?.takeIf { it.isNotBlank() }
                ?.let { putExtra(EXTRA_TODO_ID, it) }
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        // Each reminder gets its own PendingIntent identity and destination.
        val openApp = PendingIntent.getActivity(
            context, id.hashCode() and 0x7fffffff, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, ReminderScheduler.channelId())
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }.setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .build()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(id.hashCode() and 0x7fffffff, notification)
        ReminderScheduler.markFired(context, id)
    }

    companion object {
        const val ACTION_SHOW_REMINDER = "com.godwinburby.ptosandroid.SHOW_TODO_REMINDER"
        const val EXTRA_ID = "reminder_id"
        const val EXTRA_TITLE = "reminder_title"
        const val EXTRA_BODY = "reminder_body"
        const val EXTRA_TODO_ID = "todo_id"
    }
}
