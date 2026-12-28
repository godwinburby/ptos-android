package com.godwinburby.ptosandroid

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.app.AlertDialog
import android.Manifest
import android.content.pm.PackageManager
import android.app.DownloadManager
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.provider.MediaStore
import android.webkit.WebView
import android.webkit.WebChromeClient
import android.webkit.ValueCallback
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebViewClient
import android.webkit.WebViewDatabase
import android.webkit.JavascriptInterface
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.text.method.HideReturnsTransformationMethod
import android.view.ViewGroup
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import android.util.Log
import android.os.SystemClock
import com.chaquo.python.Python
import com.chaquo.python.PyObject
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import java.util.UUID
import android.util.Base64

class MainActivity : android.app.Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val monitorHandler = Handler(Looper.getMainLooper())
    private val monitorInFlight = AtomicBoolean(false)
    private var webView: WebView? = null
    private var systemBarsRoot: FrameLayout? = null
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    @Volatile private var webAuthUsername: String? = null
    @Volatile private var webAuthPassword: String? = null
    @Volatile private var serverStarted = false
    @Volatile private var activePort = 0
    private var activeWorkspacePath = ""
    @Volatile private var pendingTodoId: String? = null
    private var consecutiveHealthFailures = 0
    private var pythonModule: PyObject? = null
    @Volatile private var authCheckInProgress = false
    @Volatile private var authSetupDialogShowing = false
    private val startupDiagnosticLines = mutableListOf<String>()
    @Volatile private var startupStatusView: TextView? = null
    @Volatile private var startupDetailsView: TextView? = null
    @Volatile private var startupDiagnosticsContainer: ScrollView? = null
    @Volatile private var startupStartedAt = 0L

    private inner class StartupProgressBridge {
        fun onStage(stage: String, status: String, durationMs: Int) {
            val detail = if (status == "finished") "$stage — ${durationMs} ms" else "$stage — running"
            appendStartupDiagnostic(detail, stage.replace('_', ' ') + if (status == "finished") " completed" else "…")
        }
    }

    private val healthMonitor = object : Runnable {
        override fun run() {
            if (!serverStarted || isFinishing || isDestroyed) return
            if (!monitorInFlight.compareAndSet(false, true)) {
                monitorHandler.postDelayed(this, 8000)
                return
            }
            executor.execute {
                try {
                    if (isServerHealthy(activePort)) {
                        consecutiveHealthFailures = 0
                    } else {
                        consecutiveHealthFailures += 1
                        if (consecutiveHealthFailures >= 2) recoverFlaskServer()
                    }
                } finally {
                    monitorInFlight.set(false)
                    if (serverStarted && !isFinishing && !isDestroyed) {
                        monitorHandler.postDelayed(this, 8000)
                    }
                }
            }
        }
    }
    private val workspaceMarker = ".ptos_android_integration_test"
    private val sourceWorkspace = File("/storage/emulated/0/ptos-data")
    private val targetWorkspace by lazy { File(filesDir, "ptos-workspace") }

    private val appPrefs by lazy { getSharedPreferences("ptos_android_settings", MODE_PRIVATE) }
    private val uiThemeMirrorKey = "ui_theme_mirror"
    private val uiScaleMirrorKey = "ui_scale_mirror"

    private fun applySystemBarTheme(theme: String? = appPrefs.getString(uiThemeMirrorKey, null)) {
        val dark = when (theme) {
            "dark" -> true
            "light" -> false
            else -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        }
        val barColor = if (dark) Color.rgb(16, 18, 24) else Color.WHITE

        // Android 15 enforces edge-to-edge for newer target SDKs. Set both the
        // window/decor background and the inset root so transparent system bars
        // reveal a matching surface instead of the theme's default white.
        window.statusBarColor = barColor
        window.navigationBarColor = barColor
        window.decorView.setBackgroundColor(barColor)
        systemBarsRoot?.setBackgroundColor(barColor)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }

        val lightBarMask =
            android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val appearance = if (dark) 0 else lightBarMask
            window.insetsController?.setSystemBarsAppearance(appearance, lightBarMask)
        } else {
            @Suppress("DEPRECATION")
            val lightFlags = android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (dark) {
                window.decorView.systemUiVisibility and lightFlags.inv()
            } else {
                window.decorView.systemUiVisibility or lightFlags
            }
        }
    }
    @Volatile private var uiBridgeToken: String? = null

    private inner class UiPreferenceBridge(private val token: String) {
        @JavascriptInterface
        fun setPreference(key: String, value: String, suppliedToken: String) {
            if (suppliedToken != token) return
            when (key) {
                "ptos-theme" -> when (value) {
                    "dark", "light" -> {
                        appPrefs.edit().putString(uiThemeMirrorKey, value).commit()
                        runOnUiThread { applySystemBarTheme(value) }
                    }
                    "auto" -> {
                        appPrefs.edit().remove(uiThemeMirrorKey).commit()
                        runOnUiThread { applySystemBarTheme(null) }
                    }
                }
                "ptos.uiScale" -> when (value) {
                    "1.15", "1.3", "1.5" -> appPrefs.edit().putString(uiScaleMirrorKey, value).commit()
                    "1" -> appPrefs.edit().remove(uiScaleMirrorKey).commit()
                }
            }
        }

        @JavascriptInterface
        fun removePreference(key: String, suppliedToken: String) {
            if (suppliedToken != token) return
            when (key) {
                "ptos-theme" -> {
                    appPrefs.edit().remove(uiThemeMirrorKey).commit()
                    runOnUiThread { applySystemBarTheme(null) }
                }
                "ptos.uiScale" -> appPrefs.edit().remove(uiScaleMirrorKey).commit()
            }
        }
    }

    private inner class TodoReminderBridge(private val token: String) {
        @JavascriptInterface
        fun refreshAfterTodoMutation(suppliedToken: String) {
            if (suppliedToken != token) return
            val workspace = activeWorkspacePath.takeIf { it.isNotBlank() } ?: return
            executor.execute {
                try {
                    ReminderSyncCoordinator.sync(this@MainActivity, workspace)
                } catch (error: Throwable) {
                    android.util.Log.e("PTOSReminderSync", "Immediate Todo reminder sync failed", error)
                }
            }
        }
    }

    private fun loadPreferenceBootstrap(view: WebView, port: Int) {
        val theme = appPrefs.getString(uiThemeMirrorKey, null)?.takeIf { it == "dark" || it == "light" }
        val scale = appPrefs.getString(uiScaleMirrorKey, null)?.takeIf { it == "1.15" || it == "1.3" || it == "1.5" }
        val token = UUID.randomUUID().toString()
        uiBridgeToken = token
        val themeJson = theme?.let { JSONObject.quote(it) } ?: "null"
        val scaleJson = scale?.let { JSONObject.quote(it) } ?: "null"
        val todoId = pendingTodoId
        val targetUrl = if (todoId != null) {
            "http://127.0.0.1:$port/todo?open_todo_id=${Uri.encode(todoId)}"
        } else {
            "http://127.0.0.1:$port/"
        }

        view.addJavascriptInterface(UiPreferenceBridge(token), "PTOSNativePrefsBridge")
        view.addJavascriptInterface(DownloadBridge(token), "PTOSNativeDownloads")
        view.addJavascriptInterface(TodoReminderBridge(token), "PTOSNativeReminders")
        val bootstrap = """
            <!doctype html><html><head><meta charset="utf-8"><script>
            (function () {
                var token = ${JSONObject.quote(token)};
                var nativeTheme = $themeJson;
                var nativeScale = $scaleJson;
                try {
                    var storage = window.localStorage;
                    if (storage.getItem("ptos-theme") === null && (nativeTheme === "dark" || nativeTheme === "light")) {
                        storage.setItem("ptos-theme", nativeTheme);
                    }
                    if (storage.getItem("ptos.uiScale") === null &&
                        (nativeScale === "1.15" || nativeScale === "1.3" || nativeScale === "1.5")) {
                        storage.setItem("ptos.uiScale", nativeScale);
                    }
                } catch (e) {}
                window.location.replace(${JSONObject.quote(targetUrl)});
            })();
            </script></head><body></body></html>
        """.trimIndent()
        view.loadDataWithBaseURL(targetUrl, bootstrap, "text/html", "UTF-8", null)
    }

    private fun captureUiPreferences() {
        val view = webView ?: return
        if (view.url?.startsWith("http://127.0.0.1:") != true) return
        val script = """(function () {
            try { return {theme: localStorage.getItem("ptos-theme"), scale: localStorage.getItem("ptos.uiScale")}; }
            catch (e) { return null; }
        })()"""
        view.evaluateJavascript(script) { result ->
            try {
                if (result == null || result == "null") return@evaluateJavascript
                val values = JSONObject(result)
                val editor = appPrefs.edit()
                var changed = false
                val themeValue = values.opt("theme")
                if (themeValue is String && (themeValue == "dark" || themeValue == "light")) {
                    editor.putString(uiThemeMirrorKey, themeValue)
                    changed = true
                } else if (themeValue == "auto") {
                    editor.remove(uiThemeMirrorKey)
                    changed = true
                }
                val scaleValue = values.opt("scale")
                if (scaleValue is String && (scaleValue == "1.15" || scaleValue == "1.3" || scaleValue == "1.5")) {
                    editor.putString(uiScaleMirrorKey, scaleValue)
                    changed = true
                } else if (scaleValue == "1") {
                    editor.remove(uiScaleMirrorKey)
                    changed = true
                }
                // Keep the mirror if WebView storage vanished. Explicit resets
                // are synchronously mirrored by the JavaScript bridge.
                if (changed) editor.commit()
            } catch (_: Exception) { }
        }
    }
    private val authRetryUsed = mutableSetOf<String>()
    private val fileChooserRequestCode = 4101

    private inner class DownloadBridge(private val token: String) {
        @JavascriptInterface
        fun saveBlob(base64: String, filename: String, mimeType: String, suppliedToken: String) {
            if (suppliedToken != token || base64.length > 100_000_000) return
            try {
                val bytes = Base64.decode(base64, Base64.DEFAULT)
                val safeName = filename.substringAfterLast('/').substringAfterLast('\\')
                    .replace(Regex("[^A-Za-z0-9._-]"), "_").take(120).ifBlank { "ptos-export" }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val destination = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Android could not create the export file.")
                contentResolver.openOutputStream(destination)?.use { it.write(bytes) }
                    ?: throw IllegalStateException("Android could not write the export file.")
                val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                contentResolver.update(destination, ready, null, null)
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Saved $safeName to Downloads.", Toast.LENGTH_LONG).show()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Export failed: ${error.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingTodoId = intent?.getStringExtra(TodoReminderReceiver.EXTRA_TODO_ID)
            ?.trim()?.takeIf { it.isNotEmpty() }
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        applySystemBarTheme()
        startupStartedAt = SystemClock.elapsedRealtime()
        logStartupStage("activity_created")
        showLoadingScreen("Checking PTOS workspace…")
        measureStartupStage("workspace_validation") {
            openSavedWorkspaceOrShowSetup()
        }
        ReminderWork.ensurePeriodic(this)
        requestTodoNotificationPermission()
        // If notification permission is already decided, check exact alarms
        // immediately. Otherwise the permission-result callback does so after
        // the user responds, regardless of whether notifications were granted.
        if (Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            requestExactAlarmAccessIfNeeded()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val todoId = intent.getStringExtra(TodoReminderReceiver.EXTRA_TODO_ID)
            ?.trim()?.takeIf { it.isNotEmpty() } ?: return
        pendingTodoId = todoId
        val port = activePort
        if (serverStarted && port > 0) {
            webView?.loadUrl("http://127.0.0.1:$port/todo?open_todo_id=${Uri.encode(todoId)}")
        }
    }

    private fun requestTodoNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 5201)
        }
    }


    private fun requestExactAlarmAccessIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val alarmManager = getSystemService(ALARM_SERVICE) as android.app.AlarmManager
        if (alarmManager.canScheduleExactAlarms()) return
        if (appPrefs.getBoolean("exact_alarm_prompted", false)) return
        appPrefs.edit().putBoolean("exact_alarm_prompted", true).apply()
        AlertDialog.Builder(this)
            .setTitle("Enable on-time PTOS reminders")
            .setMessage(
                "Allow PTOS to schedule exact alarms so task reminders can appear close to their configured time. " +
                "If you skip this, Android may delay reminders, especially during battery saving."
            )
            .setPositiveButton("Open settings") { _, _ ->
                try {
                    startActivity(Intent(
                        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.parse("package:$packageName")
                    ))
                } catch (_: Exception) {
                    Toast.makeText(this, "Enable Alarms & reminders for PTOS in Android special app access settings.", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 5201) {
            // Offer exact-alarm access whether notifications were granted or denied.
            requestExactAlarmAccessIfNeeded()
        }
    }

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (getSystemService(ALARM_SERVICE) as android.app.AlarmManager).canScheduleExactAlarms() &&
            appPrefs.getBoolean("exact_alarm_prompted", false) &&
            !appPrefs.getBoolean("exact_alarm_sync_done", false)) {
            appPrefs.edit().putBoolean("exact_alarm_sync_done", true).apply()
            ReminderWork.syncSoon(this)
        }
        if (!serverStarted && !isFinishing) openSavedWorkspaceOrShowSetup()
    }

    private fun openSavedWorkspaceOrShowSetup() {
        if (serverStarted || authCheckInProgress || authSetupDialogShowing || isFinishing || isDestroyed) return
        // Existing, valid workspaces should open directly on subsequent launches.
        // Keep the setup screen for first-run, missing permission, or an invalid workspace.
        if (hasSharedStorageAccess() && sharedWorkspaceState() == "valid") {
            ensureWorkspaceAuthentication(sourceWorkspace.absolutePath)
        } else {
            showStartupScreen()
        }
    }

    private fun hasSharedStorageAccess(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()
    }

    // "missing" includes an absent or empty folder; "invalid" means that
    // something exists there but it is not a complete PTOS workspace.
    private fun sharedWorkspaceState(): String {
        if (!sourceWorkspace.exists()) return "missing"
        if (sourceWorkspace.isDirectory && sourceWorkspace.listFiles()?.isEmpty() == true) return "missing"
        val valid = sourceWorkspace.isDirectory &&
            File(sourceWorkspace, "config/config.toml").isFile &&
            File(sourceWorkspace, "records").isDirectory &&
            File(sourceWorkspace, "notes").isDirectory
        return if (valid) "valid" else "invalid"
    }

    private fun openExistingWorkspace() {
        // Revalidate immediately before authentication in case the folder
        // changed after the startup screen was rendered.
        if (!hasSharedStorageAccess()) {
            showStartupScreen()
            requestStorageAccess()
            return
        }
        if (sharedWorkspaceState() != "valid") {
            showStartupScreen()
            Toast.makeText(this, "The shared PTOS workspace is no longer valid. Nothing was changed.", Toast.LENGTH_LONG).show()
            return
        }
        ensureWorkspaceAuthentication(sourceWorkspace.absolutePath)
    }

    private fun showStartupScreen() {
        val darkMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val screenBackground = if (darkMode) Color.rgb(16, 18, 24) else Color.WHITE
        val primaryText = if (darkMode) Color.WHITE else Color.rgb(25, 25, 25)
        val secondaryText = if (darkMode) Color.rgb(220, 220, 220) else Color.rgb(55, 55, 55)
        val storageGranted = hasSharedStorageAccess()
        val workspaceState = if (storageGranted) sharedWorkspaceState() else "unknown"

        val heading: String
        val message: String
        val primaryAction: String
        when {
            !storageGranted -> {
                heading = "Welcome to PTOS"
                message = "PTOS keeps your workspace in a shared folder on your phone. This makes it accessible to compatible file-management and cloud-storage apps, so you can manage or back up your files outside PTOS.\n\n" +
                    "First, grant PTOS “All files access”. Android will open the app's storage-access settings. After granting access, return to PTOS and this screen will update automatically.\n\n" +
                    "Shared workspace: /storage/emulated/0/ptos-data"
                primaryAction = "Grant storage access"
            }
            workspaceState == "valid" -> {
                heading = "Welcome back to PTOS"
                message = "An existing PTOS workspace was found in shared storage. Open it using your existing PTOS credentials.\n\n" +
                    "Your PTOS workspace is stored in shared phone storage. Compatible file-management and cloud-storage apps can access it if you choose to grant them permission. Avoid opening the same workspace in another PTOS instance at the same time.\n\n" +
                    "Workspace: /storage/emulated/0/ptos-data\n\n" +
                    "PTOS keeps backups separately in /storage/emulated/0/ptos-backups. Keep another copy of important data somewhere safe."
                primaryAction = "Open existing workspace"
            }
            workspaceState == "missing" -> {
                heading = "Welcome to PTOS"
                message = "No existing PTOS workspace was found in shared storage. You can create a new workspace here.\n\n" +
                    "You can start with sample data or create a blank workspace. PTOS will set up sign-in and verify the initial backup before opening.\n\n" +
                    "Workspace: /storage/emulated/0/ptos-data"
                primaryAction = "Create a new PTOS workspace"
            }
            else -> {
                heading = "Workspace needs attention"
                message = "The shared ptos-data folder exists, but it does not have the structure of a complete PTOS workspace.\n\n" +
                    "PTOS has not modified this folder. To protect your data, it will not treat an incomplete folder as a new workspace or overwrite it.\n\n" +
                    "Check the folder and its contents before trying again. Expected items include config/config.toml, records/ and notes/.\n\n" +
                    "Location: /storage/emulated/0/ptos-data"
                primaryAction = "Refresh workspace status"
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(screenBackground)
            setOnApplyWindowInsetsListener { view, insets ->
                val topInset = insets.getInsets(WindowInsets.Type.statusBars()).top
                val bottomInset = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
                view.setPadding(32, topInset + 16, 32, bottomInset + 32)
                insets
            }
        }
        val instructions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(8, 8, 8, 16)
        }
        instructions.addView(TextView(this).apply {
            text = heading
            textSize = 26f
            setTextColor(primaryText)
        })
        instructions.addView(TextView(this).apply {
            text = message
            textSize = 16f
            setTextColor(secondaryText)
            setPadding(0, 16, 0, 8)
        })

        val scroll = ScrollView(this).apply {
            isFillViewport = false
            setBackgroundColor(screenBackground)
            addView(instructions)
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 8, 0, 32)
            setBackgroundColor(screenBackground)
        }
        actions.addView(Button(this).apply {
            text = primaryAction
            setOnClickListener {
                when {
                    !hasSharedStorageAccess() -> requestStorageAccess()
                    workspaceState == "valid" -> openExistingWorkspace()
                    workspaceState == "missing" -> showFirstRunSetupChoices()
                    else -> showStartupScreen()
                }
            }
        })
        if (storageGranted && workspaceState == "valid") {
            actions.addView(Button(this).apply {
                text = "Back up existing workspace"
                setOnClickListener { backupSharedWorkspaceNow() }
            })
        }
        root.addView(actions)
        setContentView(root)
        root.requestApplyInsets()
    }

    private var setupDialog: AlertDialog? = null

    private fun showFirstRunSetupChoices() {
        // Use a custom dialog view rather than combining setMessage() and
        // setItems(). AlertDialog displays the message in place of the item
        // list on some Android versions/OEM builds (observed on Samsung).
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 8, 48, 8)
        }
        content.addView(TextView(this).apply {
            text = "This creates a new PTOS data folder and a separate backup folder on this phone. " +
                "Setup will continue only if the PTOS data folder does not exist or is empty. " +
                "If it already contains files, PTOS will stop rather than overwrite them."
            textSize = 16f
            setPadding(0, 8, 0, 24)
        })
        content.addView(Button(this).apply {
            text = "Start with sample data (recommended)"
            setOnClickListener {
                setupDialog?.dismiss()
                showNewWorkspaceCredentials(withDemoData = true)
            }
        })
        content.addView(Button(this).apply {
            text = "Start with a blank workspace"
            setOnClickListener {
                setupDialog?.dismiss()
                showNewWorkspaceCredentials(withDemoData = false)
            }
        })
        setupDialog = AlertDialog.Builder(this)
            .setTitle("Set up PTOS")
            .setView(content)
            .setNegativeButton("Cancel", null)
            .create()
        setupDialog?.show()
    }

    private fun addPasswordField(fields: LinearLayout, input: EditText) {
        // Explicitly apply the transformation: some Android themes/input-method
        // combinations can leave an EditText visually readable despite inputType.
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        input.transformationMethod = PasswordTransformationMethod.getInstance()

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        row.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val toggle = Button(this).apply {
            text = "Show"
            isAllCaps = false
            minWidth = 0
            setPadding(12, 0, 12, 0)
            contentDescription = "Show password"
        }
        var passwordVisible = false
        toggle.setOnClickListener {
            val cursor = input.selectionStart.coerceAtLeast(0)
            passwordVisible = !passwordVisible
            input.transformationMethod = if (passwordVisible) {
                HideReturnsTransformationMethod.getInstance()
            } else {
                PasswordTransformationMethod.getInstance()
            }
            input.setSelection(cursor.coerceAtMost(input.length()))
            toggle.text = if (passwordVisible) "Hide" else "Show"
            toggle.contentDescription = if (passwordVisible) "Hide password" else "Show password"
        }
        row.addView(toggle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        fields.addView(row)
    }

    private fun showNewWorkspaceCredentials(withDemoData: Boolean) {
        val usernameInput = EditText(this).apply {
            hint = "Choose a PTOS username"
            setSingleLine(true)
        }
        val passwordInput = EditText(this).apply {
            hint = "Create a password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        val confirmInput = EditText(this).apply {
            hint = "Confirm password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 8, 48, 0)
            addView(usernameInput)
            addPasswordField(this, passwordInput)
            addPasswordField(this, confirmInput)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Secure your PTOS workspace")
            .setMessage("Create a username and password. You will need these credentials whenever you sign in to PTOS.")
            .setView(fields)
            .setPositiveButton("Create workspace", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val username = usernameInput.text.toString().trim()
                val password = passwordInput.text.toString()
                val confirmation = confirmInput.text.toString()
                when {
                    username.isBlank() -> Toast.makeText(this, "Enter a username.", Toast.LENGTH_SHORT).show()
                    password.isBlank() -> Toast.makeText(this, "Create a password.", Toast.LENGTH_SHORT).show()
                    password != confirmation -> Toast.makeText(this, "The passwords do not match.", Toast.LENGTH_SHORT).show()
                    else -> {
                        dialog.dismiss()
                        createNewWorkspace(withDemoData, username, password)
                    }
                }
            }
        }
        dialog.show()
    }

    private fun createNewWorkspace(withDemoData: Boolean, username: String, password: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            Toast.makeText(this, "Grant shared-storage access before setting up PTOS.", Toast.LENGTH_LONG).show()
            requestStorageAccess()
            return
        }
        setContentView(TextView(this).apply {
            text = if (withDemoData) {
                "Creating secure PTOS workspace with sample data…\n\nThe app will enable sign-in and verify the first backup before opening."
            } else {
                "Creating secure empty PTOS workspace…\n\nThe app will enable sign-in and verify the first backup before opening."
            }
            textSize = 18f
            setPadding(40, 80, 40, 40)
        })
        executor.execute {
            try {
                if (!Python.isStarted()) Python.start(AndroidPlatform(this))
                val module = Python.getInstance().getModule("ptos_android_server")
                module.callAttr(
                    "create_workspace",
                    sourceWorkspace.absolutePath,
                    withDemoData,
                    username,
                    password
                )
                appPrefs.edit().putString("workspace_path", sourceWorkspace.absolutePath).apply()
                runOnUiThread {
                    Toast.makeText(
                        this,
                        "Secure PTOS workspace created. Initial backup verified.",
                        Toast.LENGTH_LONG
                    ).show()
                    startPythonServer(sourceWorkspace.absolutePath)
                }
            } catch (error: Throwable) {
                val details = "PTOS first-time setup failed\n\n" + error.toString() + "\n\n" + error.stackTraceToString()
                runOnUiThread { showErrorScreen(details) }
            }
        }
    }

    private fun ensureWorkspaceAuthentication(workspacePath: String) {
        if (serverStarted || authCheckInProgress || authSetupDialogShowing || isFinishing || isDestroyed) return
        authCheckInProgress = true
        showLoadingScreen("Checking PTOS sign-in…")
        executor.execute {
            try {
                if (!Python.isStarted()) {
                    measureStartupStage("chaquopy_start") { Python.start(AndroidPlatform(this)) }
                }
                val module = measureStartupStage("android_adapter_import") {
                    Python.getInstance().getModule("ptos_android_server")
                }
                val status = measureStartupStage("workspace_auth_status") {
                    module.callAttr("get_auth_status", workspacePath).toString()
                }
                runOnUiThread {
                    authCheckInProgress = false
                    if (status == "enabled") {
                        appPrefs.edit().putString("workspace_path", workspacePath).apply()
                        startPythonServer(workspacePath)
                    } else {
                        showExistingWorkspaceAuthSetup(workspacePath)
                    }
                }
            } catch (error: Throwable) {
                authCheckInProgress = false
                val details = "PTOS could not verify workspace authentication.\n\n" +
                    error.toString() + "\n\n" + error.stackTraceToString()
                runOnUiThread { showErrorScreen(details) }
            }
        }
    }

    private fun showExistingWorkspaceAuthSetup(workspacePath: String) {
        if (authSetupDialogShowing || isFinishing || isDestroyed) return
        authSetupDialogShowing = true
        val usernameInput = EditText(this).apply {
            hint = "Choose a PTOS username"
            setSingleLine(true)
        }
        val passwordInput = EditText(this).apply {
            hint = "Create a password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        val confirmInput = EditText(this).apply {
            hint = "Confirm password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 8, 48, 0)
            addView(usernameInput)
            addPasswordField(this, passwordInput)
            addView(confirmInput)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Protect this PTOS workspace")
            .setMessage("This existing workspace does not have working sign-in protection. Set a username and password to continue. Any previously stored but disabled credentials will be replaced by the credentials you enter; your records and notes will not be changed.")
            .setView(fields)
            .setPositiveButton("Enable sign-in", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnDismissListener { authSetupDialogShowing = false }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val username = usernameInput.text.toString().trim()
                val password = passwordInput.text.toString()
                val confirmation = confirmInput.text.toString()
                when {
                    username.isBlank() -> Toast.makeText(this, "Enter a username.", Toast.LENGTH_SHORT).show()
                    password.isBlank() -> Toast.makeText(this, "Create a password.", Toast.LENGTH_SHORT).show()
                    password != confirmation -> Toast.makeText(this, "The passwords do not match.", Toast.LENGTH_SHORT).show()
                    else -> {
                        dialog.dismiss()
                        setContentView(TextView(this).apply {
                            text = "Enabling PTOS sign-in…"
                            textSize = 18f
                            setPadding(40, 80, 40, 40)
                        })
                        executor.execute {
                            try {
                                if (!Python.isStarted()) Python.start(AndroidPlatform(this))
                                val module = Python.getInstance().getModule("ptos_android_server")
                                module.callAttr(
                                    "configure_existing_workspace_auth",
                                    workspacePath,
                                    username,
                                    password
                                )
                                WebViewDatabase.getInstance(this).clearHttpAuthUsernamePassword()
                                runOnUiThread {
                                    appPrefs.edit().putString("workspace_path", workspacePath).apply()
                                    startPythonServer(workspacePath)
                                }
                            } catch (error: Throwable) {
                                val details = "Could not enable PTOS sign-in.\n\n" +
                                    error.toString() + "\n\n" + error.stackTraceToString()
                                runOnUiThread { showErrorScreen(details) }
                            }
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun backupSharedWorkspaceNow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            Toast.makeText(this, "Grant shared-storage access first, then create the backup.", Toast.LENGTH_LONG).show()
            requestStorageAccess()
            return
        }
        setContentView(TextView(this).apply {
            text = "Preparing and verifying PTOS backup…"
            textSize = 18f
            setPadding(40, 80, 40, 40)
        })
        executor.execute {
            try {
                if (!Python.isStarted()) Python.start(AndroidPlatform(this))
                val module = Python.getInstance().getModule("ptos_android_server")
                val result = module.callAttr("backup_workspace", sourceWorkspace.absolutePath, true)
                val path = result.callAttr("get", "path").toString()
                runOnUiThread {
                    Toast.makeText(
                        this,
                        "Backup created and ZIP-verified:\\n" + (path ?: result.toString()),
                        Toast.LENGTH_LONG
                    ).show()
                    showStartupScreen()
                }
            } catch (error: Throwable) {
                val details = "PTOS backup failed\\n\\n" + error.toString() + "\\n\\n" + error.stackTraceToString()
                runOnUiThread { showErrorScreen(details) }
            }
        }
    }

    private fun importSharedWorkspace() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            Toast.makeText(this, "Grant All files access first, then import again.", Toast.LENGTH_LONG).show()
            requestStorageAccess()
            return
        }
        showImportingScreen()
        executor.execute {
            try {
                val result = copyWorkspaceSafely(sourceWorkspace, targetWorkspace)
                runOnUiThread {
                    Toast.makeText(
                        this,
                        "Imported ${result.first} files. Previous Android copy: ${result.second}",
                        Toast.LENGTH_LONG
                    ).show()
                    startPythonServer(targetWorkspace.absolutePath)
                }
            } catch (error: Throwable) {
                val details = "PTOS workspace import failed\n\n" + error.toString() + "\n\n" + error.stackTraceToString()
                runOnUiThread { showErrorScreen(details) }
            }
        }
    }

    private fun copyWorkspaceSafely(source: File, target: File): Pair<Int, String> {
        if (!source.isDirectory) {
            throw IllegalStateException("Source folder not found: ${source.absolutePath}")
        }
        if (!File(source, "config/config.toml").isFile ||
            !File(source, "records").isDirectory ||
            !File(source, "notes").isDirectory) {
            throw IllegalStateException(
                "The selected source does not look like a PTOS data workspace. " +
                "Expected config/config.toml, records/ and notes/ inside ptos-data."
            )
        }

        val staging = File(filesDir, "ptos-workspace-importing")
        if (staging.exists() && !staging.deleteRecursively()) {
            throw IllegalStateException("Could not remove an incomplete previous import.")
        }
        if (!staging.mkdirs()) throw IllegalStateException("Could not create private import staging folder.")

        var count = 0
        val entries = source.listFiles() ?: throw IllegalStateException("Cannot list the shared ptos-data folder.")
        for (entry in entries) {
            if (entry.name == ".git" || entry.name == workspaceMarker) continue
            count += copyEntry(entry, File(staging, entry.name))
        }
        File(staging, workspaceMarker).writeText(
            "Imported from shared /ptos-data. Source copy was not modified.\n",
            Charsets.UTF_8
        )

        var backupName = "none"
        if (target.exists()) {
            val stamp = System.currentTimeMillis().toString()
            val backup = File(filesDir, "ptos-workspace-backup-$stamp")
            if (!target.renameTo(backup)) {
                staging.deleteRecursively()
                throw IllegalStateException("Could not preserve the previous Android workspace; import cancelled.")
            }
            backupName = backup.name
        }
        if (!staging.renameTo(target)) {
            val backups = filesDir.listFiles()?.filter { it.name.startsWith("ptos-workspace-backup-") }
            val previous = backups?.maxByOrNull { it.lastModified() }
            if (previous != null) previous.renameTo(target)
            staging.deleteRecursively()
            throw IllegalStateException("Could not activate the imported copy. Previous workspace restoration was attempted.")
        }
        return Pair(count, backupName)
    }

    private fun copyEntry(source: File, target: File): Int {
        if (source.isDirectory) {
            if (!target.mkdirs() && !target.isDirectory) {
                throw IllegalStateException("Could not create folder ${target.name}.")
            }
            var count = 0
            val children = source.listFiles()
                ?: throw IllegalStateException("Cannot read folder ${source.absolutePath}.")
            for (child in children) {
                if (child.name.endsWith(".lock") || child.name.endsWith(".tmp")) continue
                count += copyEntry(child, File(target, child.name))
            }
            return count
        }
        if (!source.isFile) return 0
        if (source.name.endsWith(".lock") || source.name.endsWith(".tmp")) return 0
        FileInputStream(source).use { input ->
            FileOutputStream(target).use { output -> input.copyTo(output) }
        }
        return 1
    }

    private fun showImportingScreen() {
        setContentView(TextView(this).apply {
            text = "Importing PTOS data…\n\nThe app is copying your workspace into private Android storage. The shared source folder is read-only during this operation."
            textSize = 18f
            setPadding(40, 80, 40, 40)
        })
    }

    private fun testWorkspacePath(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()) {
            "/storage/emulated/0/PTOS-Android-Integration-Test"
        } else {
            File(getExternalFilesDir(null) ?: filesDir, "PTOS-Android-Integration-Test").absolutePath
        }
    }

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()) {
            showStartupScreen()
            return
        }
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }

    private fun appendStartupDiagnostic(detail: String, status: String? = null) {
        synchronized(startupDiagnosticLines) { startupDiagnosticLines.add(detail) }
        runOnUiThread {
            status?.let { startupStatusView?.text = it }
            startupDetailsView?.text = synchronized(startupDiagnosticLines) {
                startupDiagnosticLines.joinToString("\n")
            }
        }
    }

    private fun startupDiagnosticsText(): String {
        val elapsed = if (startupStartedAt > 0L) SystemClock.elapsedRealtime() - startupStartedAt else 0L
        val lines = synchronized(startupDiagnosticLines) { startupDiagnosticLines.toList() }
        return buildString {
            appendLine("PTOS Android startup diagnostics")
            appendLine("Total elapsed: ${elapsed} ms")
            appendLine()
            lines.forEach { appendLine(it) }
        }
    }

    private fun copyStartupDiagnostics() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("PTOS startup diagnostics", startupDiagnosticsText()))
        Toast.makeText(this, "Startup diagnostics copied. Paste them into ChatGPT.", Toast.LENGTH_LONG).show()
    }

    private fun showLoadingScreen(message: String) {
        if (isFinishing || isDestroyed) return
        val darkMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val background = if (darkMode) Color.rgb(16, 18, 24) else Color.WHITE
        val foreground = if (darkMode) Color.WHITE else Color.rgb(25, 25, 25)
        val secondary = if (darkMode) Color.rgb(175, 184, 198) else Color.rgb(90, 98, 110)
        fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // The splash content is one group, centred in the usable screen
            // area rather than anchored near the status bar.
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(28), dp(28), dp(28))
            setBackgroundColor(background)
        }
        val iconSize = dp(144)
        content.addView(android.widget.ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            contentDescription = "PTOS"
        }, LinearLayout.LayoutParams(iconSize, iconSize).apply {
            bottomMargin = dp(18)
        })
        content.addView(TextView(this).apply {
            text = "PTOS"
            textSize = 28f
            setTextColor(foreground)
            gravity = Gravity.CENTER
        })
        content.addView(TextView(this).apply {
            text = "Your personal workspace"
            textSize = 13f
            setTextColor(secondary)
            gravity = Gravity.CENTER
            setPadding(0, dp(5), 0, dp(8))
        })
        content.addView(TextView(this).apply {
            text = "Log it. Query it. Own it."
            textSize = 12f
            setTextColor(secondary)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(18))
        })
        content.addView(android.widget.ProgressBar(this).apply {
            isIndeterminate = true
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER_HORIZONTAL })
        val statusView = TextView(this).apply {
            text = message
            textSize = 16f
            setTextColor(foreground)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(20))
        }
        startupStatusView = statusView
        content.addView(statusView)

        val diagnosticsContainer = ScrollView(this).apply {
            visibility = android.view.View.GONE
            isFillViewport = true
            setBackgroundColor(if (darkMode) Color.rgb(27, 32, 42) else Color.rgb(245, 247, 250))
        }
        startupDiagnosticsContainer = diagnosticsContainer
        val diagnosticsContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        diagnosticsContent.addView(TextView(this).apply {
            text = "Startup details"
            textSize = 14f
            setTextColor(foreground)
            setPadding(0, 0, 0, dp(8))
        })
        val detailsView = TextView(this).apply {
            text = synchronized(startupDiagnosticLines) { startupDiagnosticLines.joinToString("\n") }
            textSize = 12f
            setTextColor(secondary)
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        startupDetailsView = detailsView
        diagnosticsContent.addView(detailsView)
        diagnosticsContent.addView(Button(this).apply {
            text = "Copy diagnostics"
            setOnClickListener { copyStartupDiagnostics() }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })
        diagnosticsContainer.addView(diagnosticsContent)
        content.addView(diagnosticsContainer, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(220)
        ).apply { bottomMargin = dp(12) })

        content.addView(Button(this).apply {
            text = "View startup diagnostics"
            setOnClickListener {
                val expanded = diagnosticsContainer.visibility != android.view.View.VISIBLE
                diagnosticsContainer.visibility = if (expanded) {
                    android.view.View.VISIBLE
                } else {
                    android.view.View.GONE
                }
                text = if (expanded) "Hide startup diagnostics" else "View startup diagnostics"
            }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        val root = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(background)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(
                    WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
                )
                view.setPadding(0, bars.top, 0, bars.bottom)
                insets
            }
            addView(content, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }
        setContentView(root)
        root.requestApplyInsets()
    }


    private fun showErrorScreen(details: String, retryAction: (() -> Unit)? = null) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 32)
        }
        layout.addView(TextView(this).apply { text = "PTOS could not start"; textSize = 22f })
        layout.addView(TextView(this).apply {
            text = "Your workspace has not been reset. If another PTOS instance is using it, close that instance before retrying."
            textSize = 15f
            setPadding(0, 16, 0, 16)
        })
        val errorText = TextView(this).apply {
            text = details
            textSize = 13f
            setTextIsSelectable(true)
            setPadding(16, 16, 16, 16)
        }
        layout.addView(ScrollView(this).apply { addView(errorText) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        if (retryAction != null) {
            layout.addView(Button(this).apply {
                text = "Retry PTOS"
                setOnClickListener {
                    setContentView(TextView(this@MainActivity).apply {
                        text = "Retrying PTOS startup…"
                        textSize = 18f
                        setPadding(40, 80, 40, 40)
                    })
                    retryAction()
                }
            })
        }
        layout.addView(Button(this).apply {
            text = "Copy complete error"
            setOnClickListener {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("PTOS startup error", details))
                Toast.makeText(this@MainActivity, "Full error copied. Paste it into ChatGPT.", Toast.LENGTH_LONG).show()
            }
        })
        layout.addView(Button(this).apply {
            text = "Back to workspace choices"
            setOnClickListener { showStartupScreen() }
        })
        setContentView(layout)
    }

    private fun showAuthenticationCancelledScreen(view: WebView) {
        if (isFinishing || isDestroyed) return
        val retryUrl = view.url?.takeIf { it.startsWith("http://127.0.0.1:$activePort/") }
            ?: "http://127.0.0.1:$activePort/"
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32, 32, 32, 32)
            setBackgroundColor(Color.rgb(16, 18, 24))
            addView(TextView(this@MainActivity).apply {
                text = "Sign-in cancelled"
                textSize = 22f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
            })
            addView(TextView(this@MainActivity).apply {
                text = "PTOS is still running. Sign in whenever you are ready."
                textSize = 15f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(0, 16, 0, 24)
            })
            addView(Button(this@MainActivity).apply {
                text = "Retry authentication"
                setOnClickListener {
                    // Restore the original root, which still owns the WebView.
                    // Reattaching the WebView directly would crash because it
                    // already has the original FrameLayout as its parent.
                    val root = systemBarsRoot
                    if (root != null) {
                        setContentView(root)
                        view.loadUrl(retryUrl)
                    } else {
                        showWebViewLoadError("The PTOS view is no longer available. Please restart PTOS.")
                    }
                }
            })
        }
        setContentView(layout)
    }

    private fun showWebViewLoadError(details: String) {
        if (isFinishing || isDestroyed) return
        serverStarted = false
        monitorHandler.removeCallbacks(healthMonitor)
        webView?.stopLoading()
        webView?.destroy()
        webView = null
        val workspacePath = activeWorkspacePath
        showErrorScreen(
            "Android's WebView could not load the PTOS page.\n\n$details\n\n" +
                "The local PTOS server may still be running; retrying reconnects to it. " +
                "Your workspace files have not been recreated or changed."
        ) {
            if (workspacePath.isNotBlank()) startPythonServer(workspacePath)
            else showStartupScreen()
        }
    }


    private fun startPythonServer(workspacePath: String) {
        if (serverStarted) return
        serverStarted = true
        showLoadingScreen("Starting PTOS services…")
        logStartupStage("android_server_start_requested")
        executor.execute {
            try {
                if (!Python.isStarted()) {
                    measureStartupStage("chaquopy_start") { Python.start(AndroidPlatform(this)) }
                }
                val module = measureStartupStage("android_adapter_import") {
                    Python.getInstance().getModule("ptos_android_server")
                }
                pythonModule = module
                val port = measureStartupStage("flask_start_and_health_check") {
                    startAndVerifyFlaskServer(module, workspacePath, StartupProgressBridge())
                }
                // Schedule reminders using PTOS's own parser/config. Android owns delivery
                // after this point, even when the Activity and Flask server are stopped.
                measureStartupStage("reminder_sync") {
                    ReminderSyncCoordinator.sync(this@MainActivity, workspacePath)
                    ReminderWork.ensurePeriodic(this@MainActivity)
                }
                activePort = port
                activeWorkspacePath = workspacePath
                consecutiveHealthFailures = 0
                runOnUiThread {
                    logStartupStage("webview_creation")
                    val view = WebView(this).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        webViewClient = object : WebViewClient() {
                            override fun onReceivedError(
                                view: WebView,
                                request: android.webkit.WebResourceRequest,
                                error: android.webkit.WebResourceError
                            ) {
                                super.onReceivedError(view, request, error)
                                if (!request.isForMainFrame) return
                                val description = error.description?.toString()
                                    ?.takeIf { it.isNotBlank() } ?: "Unknown page-load error."
                                showWebViewLoadError(description)
                            }

                            override fun onReceivedHttpError(
                                view: WebView,
                                request: android.webkit.WebResourceRequest,
                                errorResponse: android.webkit.WebResourceResponse
                            ) {
                                super.onReceivedHttpError(view, request, errorResponse)
                                if (!request.isForMainFrame || errorResponse.statusCode < 400 ||
                                    errorResponse.statusCode == 401) return
                                showWebViewLoadError(
                                    "PTOS returned HTTP ${errorResponse.statusCode} " +
                                        errorResponse.reasonPhrase.orEmpty()
                                )
                            }

                            override fun onReceivedHttpAuthRequest(
                                view: WebView,
                                handler: android.webkit.HttpAuthHandler,
                                host: String,
                                realm: String
                            ) {
                                runOnUiThread {
                                    // Cache against stable loopback host because Flask uses an ephemeral port.
                                    val authHost = host.substringBefore(":")
                                    val authKey = "$authHost|$realm"
                                    val authDb = WebViewDatabase.getInstance(this@MainActivity)
                                    val cached = authDb.getHttpAuthUsernamePassword(authHost, realm)
                                    val previousAttemptRejected = authRetryUsed.contains(authKey)

                                    // Try saved credentials once. A repeated challenge means the
                                    // server rejected them, so clear the stale entry and ask again.
                                    if (cached != null && !previousAttemptRejected) {
                                        authRetryUsed.add(authKey)
                                        webAuthUsername = cached[0]
                                        webAuthPassword = cached[1]
                                        handler.proceed(cached[0], cached[1])
                                        return@runOnUiThread
                                    }
                                    if (cached != null) authDb.clearHttpAuthUsernamePassword()

                                    val usernameInput = EditText(this@MainActivity).apply {
                                        hint = "PTOS username"
                                        setSingleLine(true)
                                    }
                                    val passwordInput = EditText(this@MainActivity).apply {
                                        hint = "PTOS password"
                                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                                        setSingleLine(true)
                                    }
                                    val fields = LinearLayout(this@MainActivity).apply {
                                        orientation = LinearLayout.VERTICAL
                                        setPadding(48, 8, 48, 0)
                                        addView(usernameInput)
                                        addPasswordField(this, passwordInput)
                                    }
                                    val message = if (previousAttemptRejected) {
                                        "Those credentials were not accepted. Check your PTOS username and password, then try again."
                                    } else {
                                        "Enter the credentials configured in this PTOS workspace."
                                    }
                                    val dialog = AlertDialog.Builder(this@MainActivity)
                                        .setTitle("PTOS sign in")
                                        .setMessage(message)
                                        .setView(fields)
                                        .setPositiveButton("Sign in", null)
                                        .setNegativeButton("Cancel") { _, _ ->
                                            authRetryUsed.remove(authKey)
                                            handler.cancel()
                                            showAuthenticationCancelledScreen(view)
                                        }
                                        .setOnCancelListener {
                                            authRetryUsed.remove(authKey)
                                            handler.cancel()
                                            showAuthenticationCancelledScreen(view)
                                        }
                                        .create()
                                    dialog.setOnShowListener {
                                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                                            val username = usernameInput.text.toString()
                                            val password = passwordInput.text.toString()
                                            if (username.isBlank() || password.isBlank()) {
                                                Toast.makeText(this@MainActivity, "Enter both username and password.", Toast.LENGTH_SHORT).show()
                                            } else {
                                                authDb.setHttpAuthUsernamePassword(authHost, realm, username, password)
                                                authRetryUsed.add(authKey)
                                                webAuthUsername = username
                                                webAuthPassword = password
                                                handler.proceed(username, password)
                                                dialog.dismiss()
                                            }
                                        }
                                    }
                                    dialog.show()
                                }
                            }

                            override fun onPageFinished(view: WebView, url: String) {
                                super.onPageFinished(view, url)
                                logStartupStage("webview_page_finished")
                                val token = uiBridgeToken ?: return
                                if (!url.startsWith("http://127.0.0.1:$port/")) return
                                // A successful local page proves the cached credentials worked.
                                // Reset the one-retry guard so later requests can reuse them.
                                authRetryUsed.clear()
                                val requestedTodoId = pendingTodoId
                                if (requestedTodoId != null && Uri.parse(url).path == "/todo") {
                                    pendingTodoId = null
                                    val navigationScript = """
                                        (function () {
                                            var id = ${JSONObject.quote(requestedTodoId)};
                                            var attempts = 0;
                                            var timer = window.setInterval(function () {
                                                var rows = document.querySelectorAll(".todo-row[data-id]");
                                                for (var i = 0; i < rows.length; i++) {
                                                    var row = rows[i];
                                                    if (row.getAttribute("data-id") !== id) continue;
                                                    window.clearInterval(timer);
                                                    var group = row.closest("details.todo-group");
                                                    if (group) group.open = true;
                                                    row.scrollIntoView({behavior: "smooth", block: "center"});
                                                    var edit = row.querySelector("[data-todo-act=edit]");
                                                    if (edit) edit.click();
                                                    else window.alert("PTOS found the task, but could not open its editor.");
                                                    try {
                                                        var cleanUrl = new URL(window.location.href);
                                                        cleanUrl.searchParams.delete("open_todo_id");
                                                        window.history.replaceState({}, "", cleanUrl.pathname + cleanUrl.search + cleanUrl.hash);
                                                    } catch (e) {}
                                                    return;
                                                }
                                                attempts += 1;
                                                if (attempts >= 40) {
                                                    window.clearInterval(timer);
                                                    window.alert("PTOS could not find this task. It may have been completed, deleted, or changed.");
                                                }
                                            }, 250);
                                        })();
                                    """.trimIndent()
                                    view.evaluateJavascript(navigationScript, null)
                                }
                                // The WebView is already inset below Android's status bar.
                                // Avoid applying the browser safe-area inset a second time to the drawer.
                                view.evaluateJavascript("""
                                    (function () {
                                        if (document.getElementById('ptos-android-drawer-inset')) return;
                                        var style = document.createElement('style');
                                        style.id = 'ptos-android-drawer-inset';
                                        style.textContent = '@media (max-width: 767px) { #more-menu .more-menu-content { padding-top: 8px !important; } }';
                                        document.head.appendChild(style);
                                    })();
                                """.trimIndent(), null)
                                val hook = """
                                    (function () {
                                        if (window.__ptosPrefsBridgeInstalled) return;
                                        window.__ptosPrefsBridgeInstalled = true;
                                        var token = ${JSONObject.quote(token)};
                                        var storage = window.localStorage;
                                        try {
                                            var currentTheme = storage.getItem("ptos-theme");
                                            if (currentTheme === "dark" || currentTheme === "light" || currentTheme === "auto") {
                                                window.PTOSNativePrefsBridge.setPreference("ptos-theme", currentTheme, token);
                                            } else {
                                                window.PTOSNativePrefsBridge.removePreference("ptos-theme", token);
                                            }
                                        } catch (e) {}
                                        var proto = Storage.prototype;
                                        var originalSet = proto.setItem;
                                        var originalRemove = proto.removeItem;
                                        proto.setItem = function (key, value) {
                                            originalSet.call(this, key, value);
                                            if (this === storage && (key === "ptos-theme" || key === "ptos.uiScale")) {
                                                try { window.PTOSNativePrefsBridge.setPreference(key, String(value), token); } catch (e) {}
                                            }
                                        };
                                        proto.removeItem = function (key) {
                                            originalRemove.call(this, key);
                                            if (this === storage && (key === "ptos-theme" || key === "ptos.uiScale")) {
                                                try { window.PTOSNativePrefsBridge.removePreference(key, token); } catch (e) {}
                                            }
                                        };
                                    })();
                                """.trimIndent()
                                view.evaluateJavascript(hook, null)
                                // Refresh native alarms immediately after a successful PTOS Todo mutation.
                                // The API response has completed, so the file write/lock has already finished.
                                val todoReminderHook = """
                                    (function () {
                                        if (window.__ptosTodoReminderHookInstalled) return;
                                        window.__ptosTodoReminderHookInstalled = true;
                                        var token = ${JSONObject.quote(token)};
                                        var endpoints = {
                                            "/todo/add": true,
                                            "/todo/complete": true,
                                            "/todo/undo": true,
                                            "/todo/delete": true,
                                            "/todo/edit": true,
                                            "/todo/bulk-edit": true,
                                            "/todo/delete-done": true,
                                            "/todo/edit-done": true
                                        };
                                        function isTodoMutation(url, method) {
                                            if (String(method || "GET").toUpperCase() !== "POST") return false;
                                            try {
                                                return !!endpoints[new URL(url, window.location.href).pathname];
                                            } catch (e) {
                                                return false;
                                            }
                                        }
                                        function notifyNative() {
                                            try {
                                                window.PTOSNativeReminders.refreshAfterTodoMutation(token);
                                            } catch (e) {}
                                        }
                                        function notifyIfSuccessful(response) {
                                            if (!response || !response.ok) return;
                                            response.clone().json().then(function (data) {
                                                if (data && data.ok === true) notifyNative();
                                            }).catch(function () {});
                                        }

                                        if (window.fetch) {
                                            var originalFetch = window.fetch;
                                            window.fetch = function (input, init) {
                                                var method = (init && init.method) || (input && input.method) || "GET";
                                                var url = typeof input === "string" ? input : (input && input.url);
                                                var shouldSync = isTodoMutation(url, method);
                                                var request = originalFetch.apply(this, arguments);
                                                if (!shouldSync) return request;
                                                return request.then(function (response) {
                                                    notifyIfSuccessful(response);
                                                    return response;
                                                });
                                            };
                                        }
                                    })();
                                """.trimIndent()
                                view.evaluateJavascript(todoReminderHook, null)
                                val blobDownloadHook = """
                                    (function () {
                                        if (window.__ptosBlobDownloadHook) return;
                                        window.__ptosBlobDownloadHook = true;
                                        var token = ${JSONObject.quote(token)};
                                        document.addEventListener("click", function (event) {
                                            var link = event.target && event.target.closest
                                                ? event.target.closest("a[download]") : null;
                                            if (!link || !link.href || !link.href.startsWith("blob:")) return;
                                            event.preventDefault();
                                            var name = link.getAttribute("download") || "ptos-export";
                                            fetch(link.href).then(function (response) { return response.blob(); })
                                                .then(function (blob) {
                                                    var reader = new FileReader();
                                                    reader.onloadend = function () {
                                                        var payload = String(reader.result || "").split(",")[1] || "";
                                                        window.PTOSNativeDownloads.saveBlob(
                                                            payload, name, blob.type || "application/octet-stream", token
                                                        );
                                                    };
                                                    reader.readAsDataURL(blob);
                                                }).catch(function () {});
                                        }, true);
                                    })();
                                """.trimIndent()
                                view.evaluateJavascript(blobDownloadHook, null)
                            }
                        }

                        webChromeClient = object : WebChromeClient() {
                            override fun onJsAlert(view: WebView, url: String, message: String, result: android.webkit.JsResult): Boolean {
                                AlertDialog.Builder(this@MainActivity)
                                    .setMessage(message)
                                    .setPositiveButton(android.R.string.ok) { _, _ -> result.confirm() }
                                    .setOnCancelListener { result.cancel() }
                                    .show()
                                return true
                            }

                            override fun onJsConfirm(view: WebView, url: String, message: String, result: android.webkit.JsResult): Boolean {
                                AlertDialog.Builder(this@MainActivity)
                                    .setMessage(message)
                                    .setPositiveButton(android.R.string.ok) { _, _ -> result.confirm() }
                                    .setNegativeButton(android.R.string.cancel) { _, _ -> result.cancel() }
                                    .setOnCancelListener { result.cancel() }
                                    .show()
                                return true
                            }

                            override fun onJsPrompt(
                                view: WebView, url: String, message: String, defaultValue: String,
                                result: android.webkit.JsPromptResult
                            ): Boolean {
                                // Keep the WebView prompt result alive until the user makes
                                // an explicit choice. Set the button listener after show() so
                                // Android does not dismiss the dialog before confirmation.
                                val completed = AtomicBoolean(false)
                                val input = EditText(this@MainActivity).apply {
                                    setText(defaultValue)
                                    setSelection(text.length)
                                    setSingleLine(true)
                                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                                    imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                                    requestFocus()
                                }
                                val dialog = AlertDialog.Builder(this@MainActivity)
                                    .setMessage(message)
                                    .setView(input)
                                    .setPositiveButton(android.R.string.ok, null)
                                    .setNegativeButton(android.R.string.cancel, null)
                                    .create()

                                dialog.setOnShowListener {
                                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                                        if (completed.compareAndSet(false, true)) {
                                            val value = input.text?.toString().orEmpty()
                                            android.util.Log.d(
                                                "PTOSFavorites",
                                                "JavaScript prompt confirmed for ${Uri.parse(url).path}; characters=${value.length}"
                                            )
                                            result.confirm(value)
                                        }
                                        dialog.dismiss()
                                    }
                                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                                        if (completed.compareAndSet(false, true)) {
                                            android.util.Log.d("PTOSFavorites", "JavaScript prompt cancelled")
                                            result.cancel()
                                        }
                                        dialog.dismiss()
                                    }
                                    dialog.window?.setSoftInputMode(
                                        WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                                    )
                                    input.post { input.requestFocus() }
                                }
                                dialog.setOnCancelListener {
                                    if (completed.compareAndSet(false, true)) result.cancel()
                                }
                                dialog.show()
                                return true
                            }

                            override fun onShowFileChooser(
                                webView: WebView,
                                filePathCallback: ValueCallback<Array<Uri>>,
                                fileChooserParams: WebChromeClient.FileChooserParams
                            ): Boolean {
                                fileChooserCallback?.onReceiveValue(null)
                                fileChooserCallback = filePathCallback
                                return try {
                                    startActivityForResult(fileChooserParams.createIntent(), fileChooserRequestCode)
                                    true
                                } catch (_: Exception) {
                                    fileChooserCallback?.onReceiveValue(null)
                                    fileChooserCallback = null
                                    false
                                }
                            }
                        }

                        setDownloadListener { downloadUrl, userAgent, contentDisposition, mimeType, _ ->
                            enqueueDownload(downloadUrl, userAgent, contentDisposition, mimeType)
                        }
                        loadPreferenceBootstrap(this, port)
                    }
                    webView = view
                    // Apply the status-bar inset to a native parent container.
                    // The WebView itself may consume window insets, so handle them
                    // at the content root on Android 15+.
                    val contentRoot = FrameLayout(this).apply {
                        setOnApplyWindowInsetsListener { root, insets ->
                            val topInset = insets.getInsets(WindowInsets.Type.statusBars()).top
                            val navigationBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
                            val keyboardBottom = insets.getInsets(WindowInsets.Type.ime()).bottom
                            root.setPadding(0, topInset, 0, keyboardBottom)
                            insets
                        }
                        addView(
                            view,
                            FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.MATCH_PARENT,
                                FrameLayout.LayoutParams.MATCH_PARENT
                            )
                        )
                    }
                    systemBarsRoot = contentRoot
                    setContentView(contentRoot)
                    applySystemBarTheme()
                    contentRoot.requestApplyInsets()
                    monitorHandler.removeCallbacks(healthMonitor)
                    monitorHandler.postDelayed(healthMonitor, 8000)
                }
            } catch (error: Throwable) {
                serverStarted = false
                val details = "PTOS Android startup failed\n\n" + error.toString() + "\n\n" + error.stackTraceToString()
                runOnUiThread {
                    showErrorScreen(details) { startPythonServer(workspacePath) }
                }
            }
        }
    }

    private fun enqueueDownload(url: String, userAgent: String, contentDisposition: String?, mimeType: String?) {
        try {
            val uri = Uri.parse(url)
            if (uri.scheme != "http" && uri.scheme != "https") {
                Toast.makeText(this, "This download link is not supported.", Toast.LENGTH_LONG).show()
                return
            }
            val filename = URLUtil.guessFileName(url, contentDisposition, mimeType)
            // PTOS credentials and session cookies belong only to this app's
            // loopback Flask server. Never forward them to an external URL.
            val isLocalPtosOrigin =
                uri.host == "127.0.0.1" && uri.port == activePort && activePort > 0
            val request = DownloadManager.Request(uri).apply {
                setTitle(filename)
                setDescription("Downloading from PTOS")
                setMimeType(mimeType ?: "application/octet-stream")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
                if (userAgent.isNotBlank()) addRequestHeader("User-Agent", userAgent)
                if (isLocalPtosOrigin) {
                    CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }?.let {
                        addRequestHeader("Cookie", it)
                    }
                    val username = webAuthUsername
                    val password = webAuthPassword
                    if (!username.isNullOrBlank() && password != null) {
                        val credentials = Base64.encodeToString(
                            "$username:$password".toByteArray(Charsets.UTF_8), Base64.NO_WRAP
                        )
                        addRequestHeader("Authorization", "Basic $credentials")
                    }
                }
            }
            val manager = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
            manager.enqueue(request)
            Toast.makeText(this, "Downloading $filename to Downloads.", Toast.LENGTH_LONG).show()
        } catch (error: Exception) {
            Toast.makeText(this, "Download could not start: ${error.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != fileChooserRequestCode) return
        val callback = fileChooserCallback ?: return
        fileChooserCallback = null
        val results = if (resultCode == RESULT_OK && data != null) {
            val clip = data.clipData
            when {
                clip != null -> Array(clip.itemCount) { index -> clip.getItemAt(index).uri }
                data.data != null -> arrayOf(data.data!!)
                else -> null
            }
        } else null
        callback.onReceiveValue(results)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val current = webView
        if (current != null && current.canGoBack()) {
            current.goBack()
            return
        }
        super.onBackPressed()
    }

    private fun isServerHealthy(port: Int): Boolean {
        if (port <= 0) return false
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL("http://127.0.0.1:$port/android/health").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 2000
                readTimeout = 2000
                useCaches = false
            }
            // PTOS Basic Auth protects this endpoint too. HTTP 401 means
            // Flask is responding normally and is waiting for credentials.
            connection.responseCode == 200 || connection.responseCode == 401
        } catch (_: Exception) {
            false
        } finally {
            connection?.disconnect()
        }
    }

    // Wait for the loopback endpoint to become responsive before exposing it to WebView.
    // A newly started Werkzeug thread may need a short moment before it accepts requests.
    private fun waitForServerHealthy(port: Int): Boolean {
        repeat(10) {
            if (isServerHealthy(port)) return true
            Thread.sleep(300L)
        }
        return false
    }

    // Startup and recovery share the same bounded retry path. Every failed attempt
    // is stopped before retrying; no workspace files are reset, migrated or recreated.
    private fun startAndVerifyFlaskServer(
        module: PyObject,
        workspacePath: String,
        progressCallback: StartupProgressBridge? = null
    ): Int {
        var lastFailure: Throwable? = null
        for (attempt in 1..3) {
            try {
                val port = if (progressCallback != null) {
                    module.callAttr("start_server", workspacePath, progressCallback).toInt()
                } else {
                    module.callAttr("start_server", workspacePath).toInt()
                }
                if (waitForServerHealthy(port)) return port
                throw IllegalStateException(
                    "Flask did not answer its health endpoint on loopback port $port."
                )
            } catch (error: Throwable) {
                lastFailure = error
                try {
                    module.callAttr("stop_server")
                } catch (stopError: Throwable) {
                    error.addSuppressed(stopError)
                }
                if (attempt < 3) Thread.sleep(500L * attempt)
            }
        }
        throw IllegalStateException(
            "PTOS Flask server did not become healthy after three attempts.",
            lastFailure
        )
    }

    private fun logStartupStage(stage: String) {
        val elapsed = SystemClock.elapsedRealtime()
        Log.i("PTOSStartup", "stage=" + stage + " elapsed_ms=" + elapsed)
        appendStartupDiagnostic("$stage — ${elapsed} ms elapsed")
    }

    private inline fun <T> measureStartupStage(stage: String, block: () -> T): T {
        val startedAt = SystemClock.elapsedRealtime()
        Log.i("PTOSStartup", "stage=" + stage + " status=started elapsed_ms=" + startedAt)
        appendStartupDiagnostic("$stage — running", stage.replace('_', ' ') + "…")
        try {
            return block()
        } finally {
            val duration = SystemClock.elapsedRealtime() - startedAt
            Log.i("PTOSStartup", "stage=" + stage + " status=finished duration_ms=" + duration)
            appendStartupDiagnostic("$stage — ${duration} ms")
        }
    }

    // Runs on the background executor. Android process death is handled by a fresh
    // Activity launch, which starts a new Python runtime and verifies Flask again.
    private fun recoverFlaskServer() {
        if (!serverStarted) return
        try {
            val module = pythonModule ?: throw IllegalStateException("PTOS Python runtime is unavailable.")
            val newPort = startAndVerifyFlaskServer(module, activeWorkspacePath)
            activePort = newPort
            consecutiveHealthFailures = 0
            runOnUiThread {
                webView?.loadUrl("http://127.0.0.1:$newPort/")
                Toast.makeText(this, "PTOS connection recovered.", Toast.LENGTH_SHORT).show()
            }
        } catch (error: Throwable) {
            serverStarted = false
            val details = "PTOS server recovery failed after three attempts.\n\n" +
                error.toString() + "\n\n" + error.stackTraceToString() +
                "\n\nYour shared PTOS workspace was not recreated or migrated. " +
                "Return to the workspace screen and try opening it again."
            runOnUiThread {
                showErrorScreen(details) { startPythonServer(activeWorkspacePath) }
            }
        }
    }

    override fun onPause() {
        captureUiPreferences()
        super.onPause()
    }

    override fun onStop() {
        captureUiPreferences()
        super.onStop()
    }

    override fun onDestroy() {
        captureUiPreferences()
        serverStarted = false
        monitorHandler.removeCallbacks(healthMonitor)
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
        webView?.destroy()
        try { pythonModule?.callAttr("stop_server") } catch (_: Exception) { }
        executor.shutdown()
        super.onDestroy()
    }
}