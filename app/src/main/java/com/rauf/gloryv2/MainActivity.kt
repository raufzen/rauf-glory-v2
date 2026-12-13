package com.rauf.gloryv2

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

class MainActivity : AppCompatActivity() {

    private lateinit var ivHeaderLogo: ImageView
    private lateinit var tvStatus: TextView
    private lateinit var btnToggleBot: Button
    private lateinit var btnHomeEngine: Button
    private lateinit var btnTabHome: Button
    private lateinit var btnTabTerminal: Button
    private lateinit var btnTabDashboard: Button
    private lateinit var btnTabSettings: Button

    private lateinit var layoutHome: ScrollView
    private lateinit var layoutTerminal: LinearLayout
    private lateinit var layoutDashboard: LinearLayout
    private lateinit var layoutSettings: ScrollView

    private lateinit var tvStatGlory: TextView
    private lateinit var tvStatMatches: TextView
    private lateinit var tvStatActive: TextView
    private lateinit var tvStatStarted: TextView
    private lateinit var tvStatBots: TextView
    private lateinit var tvStatUptime: TextView
    private lateinit var tvStatExp: TextView
    private lateinit var tvStatExpRate: TextView
    private lateinit var tvHomeLogs: TextView
    private lateinit var etHomeInput: EditText

    private lateinit var scrollLogs: ScrollView
    private lateinit var tvLogs: TextView
    private lateinit var etInput: EditText
    private lateinit var webDashboard: WebView
    private lateinit var tvActiveScript: TextView
    private lateinit var tvBatteryStatus: TextView
    private lateinit var etPipPkg: EditText

    private val handler = Handler(Looper.getMainLooper())
    private val logRenderExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "RaufLogRenderer").apply { isDaemon = true }
    }
    private val statsExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "RaufStatsPoller").apply { isDaemon = true }
    }
    private val renderScheduled = AtomicBoolean(false)
    private val statsInFlight = AtomicBoolean(false)

    private var currentTab = 0
    private var lastRenderedLogVersion = -1L
    private var lastUiRunning: Boolean? = null
    private var webLoadedOnce = false
    private var webRetryCount = 0
    private var modulesRefreshed = false

    private val logRenderRunnable = Runnable {
        renderScheduled.set(false)
        performAsyncLogRender()
    }

    private val logListener: () -> Unit = {
        scheduleLogRender(immediate = false)
    }

    private val stateListener: (Boolean) -> Unit = { running ->
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                updateStatusUi(running)
            }
        }
    }

    private val statsTicker = object : Runnable {
        override fun run() {
            if (currentTab == 0 && BotService.isRunning) {
                fetchLiveStats()
            }
            handler.postDelayed(this, 2000L)
        }
    }

    private val filePickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) handleImportedFile(uri)
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        loadCompactHeaderLogo()
        requestStartupPermissions()
        UpdateChecker.check(this, manual = false)

        setupWebView()
        setupHomeControls()
        setupTerminalControls()
        setupSettingsTab()
        setupBottomNav()

        refreshActiveScriptLabel()
        refreshBatteryStatus()
        showTab(0)
        ensureBotStarted()
        scheduleLogRender(immediate = true)
    }

    private fun bindViews() {
        ivHeaderLogo = findViewById(R.id.ivHeaderLogo)
        tvStatus = findViewById(R.id.tvStatus)
        btnToggleBot = findViewById(R.id.btnToggleBot)
        btnHomeEngine = findViewById(R.id.btnHomeEngine)
        btnTabHome = findViewById(R.id.btnTabHome)
        btnTabTerminal = findViewById(R.id.btnTabTerminal)
        btnTabDashboard = findViewById(R.id.btnTabDashboard)
        btnTabSettings = findViewById(R.id.btnTabSettings)

        layoutHome = findViewById(R.id.layoutHome)
        layoutTerminal = findViewById(R.id.layoutTerminal)
        layoutDashboard = findViewById(R.id.layoutDashboard)
        layoutSettings = findViewById(R.id.layoutSettings)

        tvStatGlory = findViewById(R.id.tvStatGlory)
        tvStatMatches = findViewById(R.id.tvStatMatches)
        tvStatActive = findViewById(R.id.tvStatActive)
        tvStatStarted = findViewById(R.id.tvStatStarted)
        tvStatBots = findViewById(R.id.tvStatBots)
        tvStatUptime = findViewById(R.id.tvStatUptime)
        tvStatExp = findViewById(R.id.tvStatExp)
        tvStatExpRate = findViewById(R.id.tvStatExpRate)
        tvHomeLogs = findViewById(R.id.tvHomeLogs)
        etHomeInput = findViewById(R.id.etHomeInput)

        scrollLogs = findViewById(R.id.scrollLogs)
        tvLogs = findViewById(R.id.tvLogs)
        etInput = findViewById(R.id.etInput)
        webDashboard = findViewById(R.id.webDashboard)
        tvActiveScript = findViewById(R.id.tvActiveScript)
        tvBatteryStatus = findViewById(R.id.tvBatteryStatus)
        etPipPkg = findViewById(R.id.etPipPkg)
    }

    private fun loadCompactHeaderLogo() {
        logRenderExecutor.execute {
            try {
                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                val bmp = BitmapFactory.decodeResource(resources, R.drawable.app_logo, opts)
                if (bmp != null) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            ivHeaderLogo.setImageBitmap(bmp)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun toggleBotState() {
        if (BotService.isRunning) {
            startService(Intent(this, BotService::class.java).setAction(BotService.ACTION_STOP))
            updateStatusUi(false)
        } else {
            BotService.userStoppedExplicitly = false
            ensureBotStarted()
        }
    }

    private fun setupHomeControls() {
        btnToggleBot.setOnClickListener { toggleBotState() }
        btnHomeEngine.setOnClickListener { toggleBotState() }
        findViewById<Button>(R.id.btnHomeWeb).setOnClickListener {
            showTab(2)
            if (!BotService.isRunning && !BotService.userStoppedExplicitly) ensureBotStarted()
        }
        findViewById<TextView>(R.id.tvOpenTerminalLink).setOnClickListener {
            showTab(1)
        }

        val submitHome = {
            val text = etHomeInput.text.toString()
            etHomeInput.setText("")
            BotService.sendInput(text)
        }
        findViewById<Button>(R.id.btnHomeSend).setOnClickListener { submitHome() }
        etHomeInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                submitHome()
                true
            } else false
        }
    }

    private fun setupBottomNav() {
        btnTabHome.setOnClickListener { showTab(0) }
        btnTabTerminal.setOnClickListener { showTab(1) }
        btnTabDashboard.setOnClickListener {
            showTab(2)
            if (!BotService.isRunning && !BotService.userStoppedExplicitly) ensureBotStarted()
        }
        btnTabSettings.setOnClickListener {
            showTab(3)
            refreshActiveScriptLabel()
            refreshBatteryStatus()
            if (!modulesRefreshed) {
                refreshModuleStatusCards()
            } else {
                updateRamModuleCard()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webDashboard.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
        }
        webDashboard.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                webLoadedOnce = true
                webRetryCount = 0
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true && currentTab == 2 && BotService.isRunning && webRetryCount < 3) {
                    webRetryCount++
                    handler.postDelayed({
                        if (!isFinishing && !isDestroyed && currentTab == 2 && BotService.isRunning) {
                            webDashboard.loadUrl("http://127.0.0.1:20000")
                        }
                    }, 1800L)
                }
            }
        }
        webDashboard.webChromeClient = WebChromeClient()
        findViewById<Button>(R.id.btnRefreshWeb).setOnClickListener {
            if (!BotService.isRunning && !BotService.userStoppedExplicitly) ensureBotStarted()
            webRetryCount = 0
            webDashboard.loadUrl("http://127.0.0.1:20000")
        }
    }

    private fun setupTerminalControls() {
        val submitInput = {
            val text = etInput.text.toString()
            etInput.setText("")
            BotService.sendInput(text)
        }
        findViewById<Button>(R.id.btnSend).setOnClickListener { submitInput() }
        etInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                submitInput()
                true
            } else false
        }

        findViewById<Button>(R.id.btnQuick1).setOnClickListener { BotService.sendInput("1") }
        findViewById<Button>(R.id.btnQuick2).setOnClickListener { BotService.sendInput("2") }
        findViewById<Button>(R.id.btnQuick3).setOnClickListener { BotService.sendInput("3") }
        findViewById<Button>(R.id.btnQuick4).setOnClickListener { BotService.sendInput("4") }
        findViewById<Button>(R.id.btnQuickEnter).setOnClickListener { BotService.sendInput("") }
        findViewById<Button>(R.id.btnCopyLogs).setOnClickListener {
            val plain = AnsiRenderer.stripAnsi(BotService.getLogsSnapshot())
            if (plain.isEmpty()) {
                Toast.makeText(this, "No logs to copy", Toast.LENGTH_SHORT).show()
            } else {
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("Rauf Glory Logs", plain))
                Toast.makeText(this, "Logs copied to clipboard", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<Button>(R.id.btnClearLogs).setOnClickListener {
            BotService.clearLogs()
            lastRenderedLogVersion = -1L
            tvLogs.text = ""
            tvHomeLogs.text = ""
        }
    }

    private fun setupSettingsTab() {
        try {
            val pInfo = packageManager.getPackageInfo(packageName, 0)
            findViewById<TextView>(R.id.tvAppVersion).text = "Installed Version: v${pInfo.versionName}"
        } catch (_: Exception) {
        }

        findViewById<Button>(R.id.btnBatteryIgnore).setOnClickListener { requestIgnoreBattery() }
        findViewById<Button>(R.id.btnMiuiAutostart).setOnClickListener { openMiuiAutostart() }
        findViewById<Button>(R.id.btnBgTutorial).setOnClickListener { showBackgroundTutorial() }

        findViewById<Button>(R.id.btnImportFile).setOnClickListener {
            filePickerLauncher.launch(arrayOf("*/*"))
        }

        findViewById<Button>(R.id.btnSelectScript).setOnClickListener {
            showScriptChooser()
        }

        findViewById<Button>(R.id.btnPipInstall).setOnClickListener {
            val pkg = etPipPkg.text.toString().trim()
            if (pkg.isEmpty()) {
                Toast.makeText(this, "Enter a package name", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            etPipPkg.setText("")
            showTab(1)
            BotService.appendLog("\u001B[96m[*] Installing Python package: $pkg\u001B[0m")
            BotService.installPackagesAsync(this, pkg)
        }

        findViewById<Button>(R.id.btnResetDefault).setOnClickListener {
            BotService.setEntryScript(this, BotService.BUILTIN_RAM_ENTRY)
            File(filesDir, "bot_data/.v40_assets").delete()
            refreshActiveScriptLabel()
            Toast.makeText(this, "Switched to Built-in 100% RAM Engine", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnCheckUpdate).setOnClickListener {
            UpdateChecker.check(this, manual = true)
        }

        findViewById<Button>(R.id.btnTgOwner).setOnClickListener { openUrl("https://t.me/Rauf02") }
        findViewById<Button>(R.id.btnTgChannel).setOnClickListener { openUrl("https://t.me/Next_DYS") }
        findViewById<Button>(R.id.btnTgGroup).setOnClickListener { openUrl("https://t.me/raufxlucifer") }
        findViewById<Button>(R.id.btnTgAi).setOnClickListener { openUrl("https://t.me/buildwithrauf") }
    }

    private fun updateRamModuleCard() {
        findViewById<TextView>(R.id.tvModRamEngine).text = if (BotService.isRunning) {
            "AES-256 Active in RAM ✓"
        } else {
            "AES-256 Ready Offline ✓"
        }
    }

    private fun refreshModuleStatusCards() {
        updateRamModuleCard()
        statsExecutor.execute {
            val raw = BotService.getRuntimeModulesJson(this) ?: return@execute
            try {
                val j = JSONObject(raw)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    modulesRefreshed = true
                    findViewById<TextView>(R.id.tvModCrypto).text = j.optString("pycryptodome", "Installed")
                    findViewById<TextView>(R.id.tvModRequests).text = j.optString("requests", "Installed")
                    findViewById<TextView>(R.id.tvModHttpx).text = j.optString("httpx", "Installed")
                    findViewById<TextView>(R.id.tvModUrllib3).text = j.optString("urllib3", "Installed")
                    findViewById<TextView>(R.id.tvModProtobuf).text = j.optString("protobuf", "Installed")
                    findViewById<TextView>(R.id.tvModAiohttp).text = j.optString("aiohttp", "Installed")
                    findViewById<TextView>(R.id.tvModScraper).text = j.optString("google-play-scraper", "Installed")
                    updateRamModuleCard()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun fetchLiveStats() {
        if (!statsInFlight.compareAndSet(false, true)) return
        statsExecutor.execute {
            try {
                val conn = (URL("http://127.0.0.1:20000/api/stats").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 500
                    readTimeout = 800
                }
                if (conn.responseCode == 200) {
                    val body = conn.inputStream.bufferedReader().readText()
                    conn.disconnect()
                    val j = JSONObject(body)
                    val glory = j.optInt("total_glory", 0)
                    val matches = j.optInt("total_matches", 0)
                    val active = j.optInt("total_active_matches", 0)
                    val started = j.optInt("total_matches_started", 0)
                    val online = j.optInt("total_online", 0)
                    val totalAcc = j.optInt("total_accounts", 0)
                    val exp = j.optInt("total_gained_exp", 0)
                    val expHr = j.optInt("exp_per_hour", 0)
                    val upSec = j.optInt("uptime", 0)
                    val h = upSec / 3600
                    val m = (upSec % 3600) / 60
                    val s = upSec % 60
                    val upStr = String.format("%02d:%02d:%02d", h, m, s)

                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        tvStatGlory.text = glory.toString()
                        tvStatMatches.text = "Matches: $matches"
                        tvStatActive.text = active.toString()
                        tvStatStarted.text = "Started: $started"
                        tvStatBots.text = "$online/$totalAcc"
                        tvStatUptime.text = "Uptime: $upStr"
                        tvStatExp.text = "+$exp"
                        tvStatExpRate.text = "Rate: $expHr/hr"
                    }
                } else {
                    conn.disconnect()
                }
            } catch (_: Exception) {
            } finally {
                statsInFlight.set(false)
            }
        }
    }

    private fun handleImportedFile(uri: Uri) {
        val name = getDisplayName(uri) ?: "imported_script.py"
        val dataDir = File(filesDir, "bot_data")
        if (!dataDir.exists()) dataDir.mkdirs()

        Toast.makeText(this, "Importing $name...", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                if (name.endsWith(".zip", ignoreCase = true)) {
                    var detectedMain: String? = null
                    var reqText: String? = null
                    contentResolver.openInputStream(uri)?.use { raw ->
                        ZipInputStream(BufferedInputStream(raw, 65536)).use { zis ->
                            val buf = ByteArray(32768)
                            while (true) {
                                val entry = zis.nextEntry ?: break
                                val cleanName = entry.name.replace("\\", "/")
                                val outFile = File(dataDir, cleanName)
                                if (!outFile.canonicalPath.startsWith(dataDir.canonicalPath + File.separator)) {
                                    zis.closeEntry()
                                    continue
                                }
                                if (entry.isDirectory) {
                                    outFile.mkdirs()
                                } else {
                                    outFile.parentFile?.mkdirs()
                                    FileOutputStream(outFile).use { fos ->
                                        while (true) {
                                            val len = zis.read(buf)
                                            if (len <= 0) break
                                            fos.write(buf, 0, len)
                                        }
                                    }
                                    val base = outFile.name
                                    if (base == "app.py" || base == "main.py" || base == "bot.py") {
                                        detectedMain = cleanName
                                    } else if (base == "requirements.txt") {
                                        reqText = outFile.readText()
                                    }
                                }
                                zis.closeEntry()
                            }
                        }
                    }
                    runOnUiThread {
                        if (detectedMain != null) {
                            BotService.setEntryScript(this, detectedMain!!)
                            refreshActiveScriptLabel()
                        }
                        showTab(1)
                        BotService.appendLog("\u001B[92m[✓] Fast-extracted ZIP: $name\u001B[0m")
                        if (!reqText.isNullOrBlank()) {
                            BotService.appendLog("\u001B[96m[*] Checking requirements.txt in parallel...\u001B[0m")
                            BotService.installPackagesAsync(this, reqText!!)
                        }
                        Toast.makeText(this, "Imported $name", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    val outFile = File(dataDir, name)
                    contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(outFile).use { output ->
                            input.copyTo(output, 32768)
                        }
                    }
                    runOnUiThread {
                        if (name.endsWith(".py", ignoreCase = true)) {
                            BotService.setEntryScript(this, name)
                            refreshActiveScriptLabel()
                        }
                        showTab(1)
                        BotService.appendLog("\u001B[92m[✓] Imported file: $name\u001B[0m")
                        Toast.makeText(this, "Imported & selected $name", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Import failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun showScriptChooser() {
        val dataDir = File(filesDir, "bot_data")
        val customScripts = dataDir.walkTopDown()
            .filter { it.isFile && it.extension == "py" && !it.name.endsWith("_pb2.py") }
            .map { it.relativeTo(dataDir).path }
            .sorted()
            .toList()

        val labels = mutableListOf("Built-in Rauf Glory Pro (100% RAM Encrypted)")
        val values = mutableListOf(BotService.BUILTIN_RAM_ENTRY)
        for (s in customScripts) {
            labels.add(s)
            values.add(s)
        }

        AlertDialog.Builder(this)
            .setTitle("Choose Engine / Script")
            .setItems(labels.toTypedArray()) { _, idx ->
                BotService.setEntryScript(this, values[idx])
                refreshActiveScriptLabel()
                Toast.makeText(this, "Selected: ${labels[idx]} (restart engine to apply)", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showBackgroundTutorial() {
        val msg = """
            To keep Rauf Glory Pro running 24/7 in background (even when minimized or after Clear All Apps on Xiaomi/Redmi/Android):

            1. UNRESTRICTED BATTERY
               Tap 'Unrestrict Battery' -> Select 'No restrictions'.

            2. ENABLE AUTOSTART (Xiaomi / MIUI / HyperOS)
               Tap 'MIUI Autostart' -> Turn ON Autostart for Rauf Glory Pro.

            3. LOCK APP IN RECENTS (Important!)
               • Open Recent Apps (square/swipe up)
               • Long-press 'Rauf Glory Pro' card
               • Tap the Lock (🔒) icon
               Now 'Clear All Apps' will NEVER close your bot!
        """.trimIndent()

        AlertDialog.Builder(this)
            .setTitle("Background Protection Guide")
            .setMessage(msg)
            .setPositiveButton("Unrestrict Battery") { _, _ -> requestIgnoreBattery() }
            .setNeutralButton("MIUI Autostart") { _, _ -> openMiuiAutostart() }
            .setNegativeButton("Close", null)
            .show()
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBattery() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(PowerManager::class.java)
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                    return
                } catch (_: Exception) {
                }
            }
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
            }
        }
    }

    private fun openMiuiAutostart() {
        val intents = listOf(
            Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
            Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.powercenter.PowerSettings")),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        )
        for (i in intents) {
            try {
                startActivity(i)
                return
            } catch (_: Exception) {
            }
        }
    }

    private fun refreshBatteryStatus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(PowerManager::class.java)
            val ok = pm.isIgnoringBatteryOptimizations(packageName)
            tvBatteryStatus.text = if (ok) {
                "Battery Protection: Unrestricted (Recommended ✓)"
            } else {
                "Battery Protection: Restricted — tap 'Unrestrict Battery'"
            }
            tvBatteryStatus.setTextColor(Color.parseColor(if (ok) "#10B981" else "#FBBF24"))
        }
    }

    private fun requestStartupPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
            }
        }
        val prefs = getSharedPreferences(BotService.PREFS_NAME, MODE_PRIVATE)
        if (!prefs.getBoolean("asked_battery_v4", false)) {
            prefs.edit().putBoolean("asked_battery_v4", true).apply()
            handler.postDelayed({
                if (!isFinishing && !isDestroyed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val pm = getSystemService(PowerManager::class.java)
                    if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                        requestIgnoreBattery()
                    }
                }
            }, 2200L)
        }
    }

    private fun getDisplayName(uri: Uri): String? {
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                return cursor.getString(idx)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(this, url, Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshActiveScriptLabel() {
        val script = BotService.getEntryScript(this)
        tvActiveScript.text = if (script == BotService.BUILTIN_RAM_ENTRY) {
            "Active Engine: Built-in 100% RAM (Encrypted)"
        } else {
            "Active Script: $script"
        }
    }

    private fun scheduleLogRender(immediate: Boolean) {
        if (currentTab != 0 && currentTab != 1) return
        if (immediate) {
            handler.removeCallbacks(logRenderRunnable)
            renderScheduled.set(false)
            performAsyncLogRender()
            return
        }
        if (renderScheduled.compareAndSet(false, true)) {
            handler.postDelayed(logRenderRunnable, 160L)
        }
    }

    private fun performAsyncLogRender() {
        if (isFinishing || isDestroyed) return
        val tab = currentTab
        if (tab != 0 && tab != 1) return
        val ver = BotService.getLogVersion()
        if (ver == lastRenderedLogVersion) return

        val lines = if (tab == 1) {
            BotService.getLogsListSnapshot()
        } else {
            BotService.getTailListSnapshot(10)
        }
        if (lines.isEmpty()) {
            lastRenderedLogVersion = ver
            return
        }

        logRenderExecutor.execute {
            val spanned = AnsiRenderer.renderLines(lines)
            runOnUiThread {
                if (isFinishing || isDestroyed || currentTab != tab) return@runOnUiThread
                lastRenderedLogVersion = ver
                if (tab == 1) {
                    val wasAtBottom = !scrollLogs.canScrollVertically(1)
                    tvLogs.setText(spanned, TextView.BufferType.SPANNABLE)
                    if (wasAtBottom) {
                        scrollLogs.post { scrollLogs.fullScroll(View.FOCUS_DOWN) }
                    }
                } else if (tab == 0) {
                    tvHomeLogs.setText(spanned, TextView.BufferType.SPANNABLE)
                }
            }
        }
    }

    private fun ensureBotStarted() {
        if (!BotService.isRunning && !BotService.userStoppedExplicitly) {
            val intent = Intent(this, BotService::class.java).setAction(BotService.ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            updateStatusUi(true)
        } else {
            updateStatusUi(BotService.isRunning)
        }
    }

    override fun onStart() {
        super.onStart()
        BotService.addLogListener(logListener)
        BotService.addStateListener(stateListener)
        handler.post(statsTicker)
        scheduleLogRender(immediate = true)
    }

    override fun onResume() {
        super.onResume()
        updateStatusUi(BotService.isRunning)
        refreshBatteryStatus()
        if (currentTab == 2) {
            webDashboard.onResume()
            webDashboard.resumeTimers()
        }
    }

    override fun onPause() {
        super.onPause()
        webDashboard.onPause()
        webDashboard.pauseTimers()
    }

    override fun onStop() {
        super.onStop()
        BotService.removeLogListener(logListener)
        BotService.removeStateListener(stateListener)
        handler.removeCallbacks(statsTicker)
        handler.removeCallbacks(logRenderRunnable)
        renderScheduled.set(false)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        logRenderExecutor.shutdownNow()
        statsExecutor.shutdownNow()
        try {
            webDashboard.stopLoading()
            webDashboard.destroy()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun showTab(idx: Int) {
        currentTab = idx
        layoutHome.visibility = if (idx == 0) View.VISIBLE else View.GONE
        layoutTerminal.visibility = if (idx == 1) View.VISIBLE else View.GONE
        layoutDashboard.visibility = if (idx == 2) View.VISIBLE else View.GONE
        layoutSettings.visibility = if (idx == 3) View.VISIBLE else View.GONE

        val buttons = listOf(btnTabHome, btnTabTerminal, btnTabDashboard, btnTabSettings)
        buttons.forEachIndexed { i, btn ->
            val active = (i == idx)
            btn.backgroundTintList = ColorStateList.valueOf(
                if (active) Color.parseColor("#1E293B") else Color.TRANSPARENT
            )
            btn.setTextColor(Color.parseColor(if (active) "#10B981" else "#94A3B8"))
        }

        if (idx == 2) {
            webDashboard.onResume()
            webDashboard.resumeTimers()
            if (!webLoadedOnce) {
                webRetryCount = 0
                webDashboard.loadUrl("http://127.0.0.1:20000")
            }
        } else {
            webDashboard.onPause()
            webDashboard.pauseTimers()
        }

        if (idx == 0 || idx == 1) {
            lastRenderedLogVersion = -1L
            scheduleLogRender(immediate = true)
        }
    }

    private fun updateStatusUi(running: Boolean) {
        if (lastUiRunning == running) return
        lastUiRunning = running
        if (running) {
            tvStatus.text = "100% RAM • 127.0.0.1:20000"
            tvStatus.setTextColor(Color.parseColor("#10B981"))
            btnToggleBot.text = "Stop"
            btnToggleBot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#EF4444"))
            btnToggleBot.setTextColor(Color.WHITE)
            btnHomeEngine.text = "Stop Engine"
            btnHomeEngine.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#EF4444"))
            btnHomeEngine.setTextColor(Color.WHITE)
        } else {
            tvStatus.text = "STOPPED • 127.0.0.1:20000"
            tvStatus.setTextColor(Color.parseColor("#94A3B8"))
            btnToggleBot.text = "Start"
            btnToggleBot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#10B981"))
            btnToggleBot.setTextColor(Color.parseColor("#070B10"))
            btnHomeEngine.text = "Start Engine"
            btnHomeEngine.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#10B981"))
            btnHomeEngine.setTextColor(Color.parseColor("#070B10"))
        }
    }
}
