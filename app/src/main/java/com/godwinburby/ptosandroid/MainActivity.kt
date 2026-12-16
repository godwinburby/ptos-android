package com.godwinburby.ptosandroid

import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.chaquo.python.Python
import com.chaquo.python.PyObject
import com.chaquo.python.android.AndroidPlatform
import java.util.concurrent.Executors

class MainActivity : android.app.Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private var webView: WebView? = null
    @Volatile private var serverStarted = false
    private var pythonModule: PyObject? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showStartupScreen()
    }

    override fun onResume() {
        super.onResume()
        if ((hasSharedStorageAccess() || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) && !serverStarted) {
            startPythonServer()
        }
    }

    private fun showStartupScreen() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 80, 40, 40)
        }
        layout.addView(TextView(this).apply {
            text = "PTOS Android integration test\n\nThis build runs the original PTOS Flask application using a new, isolated workspace named PTOS-Android-Integration-Test. It will not use your existing PTOS data."
            textSize = 18f
        })
        layout.addView(Button(this).apply {
            text = "Grant shared-storage access"
            setOnClickListener { requestStorageAccess() }
        })
        setContentView(layout)
    }


    private fun showErrorScreen(details: String) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 32)
        }
        layout.addView(TextView(this).apply {
            text = "PTOS could not start"
            textSize = 22f
        })
        layout.addView(TextView(this).apply {
            text = "Please copy the complete diagnostic below and send it to ChatGPT. The short Android notification may truncate the error."
            textSize = 15f
            setPadding(0, 16, 0, 16)
        })
        val errorText = TextView(this).apply {
            text = details
            textSize = 13f
            setTextIsSelectable(true)
            setPadding(16, 16, 16, 16)
        }
        val scroll = ScrollView(this).apply {
            addView(errorText)
        }
        layout.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        layout.addView(Button(this).apply {
            text = "Copy complete error"
            setOnClickListener {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("PTOS startup error", details))
                Toast.makeText(this@MainActivity, "Full error copied. Paste it into ChatGPT.", Toast.LENGTH_LONG).show()
            }
        })
        layout.addView(Button(this).apply {
            text = "Retry PTOS"
            setOnClickListener { startPythonServer() }
        })
        setContentView(layout)
    }

    private fun hasSharedStorageAccess(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || hasSharedStorageAccess()) {
            startPythonServer()
            return
        }
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Please enable All files access for PTOS Android in Settings.", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }

    private fun startPythonServer() {
        if (serverStarted) return
        serverStarted = true
        executor.execute {
            try {
                if (!Python.isStarted()) Python.start(AndroidPlatform(this))
                val module = Python.getInstance().getModule("ptos_android_server")
                pythonModule = module
                val workspacePath = if (hasSharedStorageAccess()) {
                    "/storage/emulated/0/PTOS-Android-Integration-Test"
                } else {
                    java.io.File(getExternalFilesDir(null) ?: filesDir, "PTOS-Android-Integration-Test").absolutePath
                }
                val port = module.callAttr("start_server", workspacePath).toInt()
                runOnUiThread {
                    val view = WebView(this).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        webViewClient = WebViewClient()
                        loadUrl("http://127.0.0.1:$port/")
                    }
                    webView = view
                    setContentView(view)
                }
            } catch (error: Throwable) {
                serverStarted = false
                val details = buildString {
                    appendLine("PTOS Android startup failed")
                    appendLine()
                    appendLine(error.toString())
                    val trace = error.stackTraceToString()
                    if (trace.isNotBlank() && trace != error.toString()) {
                        appendLine()
                        append(trace)
                    }
                }
                runOnUiThread { showErrorScreen(details) }
            }
        }
    }

    override fun onDestroy() {
        webView?.destroy()
        try { pythonModule?.callAttr("stop_server") } catch (_: Exception) { }
        executor.shutdown()
        super.onDestroy()
    }
}
