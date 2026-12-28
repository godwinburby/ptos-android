package com.godwinburby.ptosandroid

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.app.AlertDialog
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Small, private ring buffer for reminder-pipeline diagnostics in debug builds. */
object ReminderDiagnostics {
    private const val PREFS = "ptos_reminder_diagnostics"
    private const val KEY_EVENTS = "events"
    private const val MAX_EVENTS = 100

    @Synchronized
    fun record(context: Context, message: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val events = prefs.getString(KEY_EVENTS, "").orEmpty()
            .split("\n").filter { it.isNotBlank() }.toMutableList()
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        events.add("$timestamp  $message")
        while (events.size > MAX_EVENTS) events.removeAt(0)
        prefs.edit().putString(KEY_EVENTS, events.joinToString("\n")).apply()
    }

    fun snapshot(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val events = prefs.getString(KEY_EVENTS, "").orEmpty()
        return buildString {
            appendLine("PTOS Android reminder diagnostics")
            appendLine("Captured events: " + events.split("\n").count { it.isNotBlank() })
            appendLine("Workspace: " + context.getSharedPreferences("ptos_android_settings", Context.MODE_PRIVATE)
                .getString("workspace_path", "unknown"))
            appendLine()
            if (events.isBlank()) appendLine("No reminder events have been recorded yet.")
            else appendLine(events)
        }
    }

    fun show(context: Context) {
        val details = snapshot(context)
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 8)
        }
        content.addView(TextView(context).apply {
            text = details
            textSize = 12f
            setTextIsSelectable(true)
            typeface = android.graphics.Typeface.MONOSPACE
        })
        val scroll = ScrollView(context).apply { addView(content) }
        AlertDialog.Builder(context)
            .setTitle("Reminder diagnostics")
            .setView(scroll)
            .setPositiveButton("Copy") { _, _ ->
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("PTOS reminder diagnostics", details))
                Toast.makeText(context, "Reminder diagnostics copied.", Toast.LENGTH_LONG).show()
            }
            .setNeutralButton("Clear") { _, _ ->
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_EVENTS).apply()
                Toast.makeText(context, "Diagnostics cleared.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
