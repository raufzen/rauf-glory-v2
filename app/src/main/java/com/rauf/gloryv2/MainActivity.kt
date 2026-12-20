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
import android.os.Debug
import android.os.Environment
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

    private enum class TermMode(val label: String) {
        AUTO("Auto Cmd"),
        SHELL("Shell Cmd"),
        BOT("Bot Input")
    }

    private lateinit var rootLayout: LinearLayout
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
    private lateinit var tvRamTelemetry: TextView
    private lateinit var tvHomeLogs: TextView
    private lateinit var etHomeInput: EditText

    private lateinit var scrollLogs: ScrollView
    private lateinit var tvLogs: TextView
    private lateinit var etInput: EditText
    private lateinit var btnTermMode: Button
    private lateinit var btnToggleScroll: Button
    private lateinit var webDashboard: WebView
    private lateinit var tvActiveScript: TextView
    private lateinit var tvBatteryStatus: TextView
    private lateinit var tvStorageStatus: TextView
    private lateinit var tvThemeStatus: TextView
    private lateinit var btnToggleTheme: Button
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
    private var termMode = TermMode.AUTO
    private var followScroll = true

    private val shellCommandsSet = setOf(
        "cd", "ls", "ll", "dir", "pwd", "cat", "head", "tail", "mkdir", "rm", "cp", "mv",
        "touch", "echo", "chmod", "clear", "cls", "help", "?", "pip", "pip3", "pkg", "apt",
        "apt-get", "git", "curl", "wget", "unzip", "python", "python3", "py", "run",
        "termux-setup-storage", "storage", "uname", "whoami", "id", "df", "ps", "ping",
        "env", "date"
    )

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
                updateStatusUi(running, force = true)
                refreshActiveScriptLabel()
            }
        }
    }

    private val storageListener: () -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                requestStoragePermission()
            }
        }
    }

    private val statsTicker = object : Runnable {
        override fun run() {
            updateRamTelemetry()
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
        applyTheme()
        requestStartupPermissions()
        UpdateChecker.check(this, manual = false)

        setupWebView()
        setupHomeControls()
        setupTerminalControls()
        setupSettingsTab()
        setupBottomNav()

        refreshActiveScriptLabel()
        refreshBatteryStatus()
        refreshStorageStatus()
        updateRamTelemetry()
        showTab(0)
        ensureBotStarted()
        scheduleLogRender(immediate = true)
    }

    private fun bindViews() {
        rootLayout = findViewById(R.id.rootLayout)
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
        tvRamTelemetry = findViewById(R.id.tvRamTelemetry)
        tvHomeLogs = findViewById(R.id.tvHomeLogs)
        etHomeInput = findViewById(R.id.etHomeInput)

        scrollLogs = findViewById(R.id.scrollLogs)
        tvLogs = findViewById(R.id.tvLogs)
        etInput = findViewById(R.id.etInput)
        btnTermMode = findViewById(R.id.btnTermMode)
        btnToggleScroll = findViewById(R.id.btnToggleScroll)
        webDashboard = findViewById(R.id.webDashboard)
        tvActiveScript = findViewById(R.id.tvActiveScript)
        tvBatteryStatus = findViewById(R.id.tvBatteryStatus)
        tvStorageStatus = findViewById(R.id.tvStorageStatus)
        tvThemeStatus = findViewById(R.id.tvThemeStatus)
        btnToggleTheme = findViewById(R.id.btnToggleTheme)
        etPipPkg = findViewById(R.id.etPipPkg)
    }

    private fun applyTheme() {
        val dark = ThemeManager.isDark(this)
        ThemeManager.applySystemBars(this, dark)
        rootLayout.setBackgroundResource(
            if (dark) R.drawable.bg_ios_canvas_dark else R.drawable.bg_ios_canvas_light
        )

        val elevatedIds = listOf(R.id.cardHeader, R.id.bottomDock)
        for (id in elevatedIds) {
            findViewById<View>(id).setBackgroundResource(ThemeManager.elevatedBgRes(dark))
        }

        val cardIds = listOf(
            R.id.cardStatGlory, R.id.cardStatActive, R.id.cardStatBots, R.id.cardStatExp,
            R.id.cardHomeControls, R.id.cardHomeLogs, R.id.layoutTerminal, R.id.layoutDashboard,
            R.id.cardEngineVersion, R.id.cardTheme, R.id.cardStorage, R.id.cardModules, R.id.cardBackground,
            R.id.cardScripts, R.id.cardUpdates, R.id.cardDeveloper
        )
        for (id in cardIds) {
            findViewById<View>(id).setBackgroundResource(ThemeManager.cardBgRes(dark))
        }

        val tileIds = listOf(
            R.id.tileMod1, R.id.tileMod2, R.id.tileMod3, R.id.tileMod4,
            R.id.tileMod5, R.id.tileMod6, R.id.tileMod7, R.id.tileMod8
        )
        for (id in tileIds) {
            findViewById<View>(id).setBackgroundResource(ThemeManager.pillBgRes(dark))
        }

        val skipIds = setOf(R.id.tvHomeLogs, R.id.tvLogs, R.id.tvStatus, R.id.tvBatteryStatus, R.id.tvStorageStatus)
        ThemeManager.applyTextHierarchy(rootLayout, dark, skipIds)

        ThemeManager.styleEditText(etHomeInput, dark)
        ThemeManager.styleEditText(etInput, dark)
        ThemeManager.styleEditText(etPipPkg, dark)

        val primaryBtns = listOf(
            R.id.btnHomeSend, R.id.btnSend, R.id.btnToggleTheme, R.id.btnGrantStorage,
            R.id.btnBatteryIgnore, R.id.btnImportFile, R.id.btnPipInstall, R.id.btnCheckUpdate
        )
        for (id in primaryBtns) {
            ThemeManager.stylePrimaryButton(findViewById(id), dark)
        }

        val secondaryBtns = listOf(
            R.id.btnHomeWeb, R.id.btnHomeFiles, R.id.btnRefreshWeb, R.id.btnBrowseFiles,
            R.id.btnBackupAccounts, R.id.btnMiuiAutostart, R.id.btnBgTutorial,
            R.id.btnSelectScript, R.id.btnTgOwner, R.id.btnTgChannel, R.id.btnTgGroup, R.id.btnTgAi,
            R.id.btnQuick1, R.id.btnQuick2, R.id.btnQuick3, R.id.btnQuick4,
            R.id.btnQuickEnter, R.id.btnShortSd, R.id.btnShortPip, R.id.btnShortStorage,
            R.id.btnToggleScroll, R.id.btnCopyLogs
        )
        for (id in secondaryBtns) {
            ThemeManager.styleSecondaryButton(findViewById(id), dark)
        }

        ThemeManager.styleDangerButton(findViewById(R.id.btnResetDefault), dark)
        ThemeManager.styleDangerButton(findViewById(R.id.btnClearLogs), dark)

        tvThemeStatus.text = if (dark) {
            "Active Theme: Aurora Liquid Glass (Dark)"
        } else {
            "Active Theme: Frosted Sky Glass (Light)"
        }
        btnToggleTheme.text = if (dark) "Switch to Light Glass" else "Switch to Dark Aurora Glass"

        refreshEngineVersionUi()
        updateTermModeButtonUi()
        updateStatusUi(BotService.isRunning, force = true)
        styleBottomTabs()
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

    private fun getUsedRamMb(): Int {
        return try {
            val mi = Debug.MemoryInfo()
            Debug.getMemoryInfo(mi)
            (mi.totalPss / 1024).coerceAtLeast(1)
        } catch (_: Exception) {
            ((Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024 * 1024)).toInt()
        }
    }

    private fun updateRamTelemetry() {
        val mb = getUsedRamMb()
        tvRamTelemetry.text = "RAM ${mb}MB"
    }

    private fun toggleBotState() {
        if (BotService.isRunning) {
            startService(Intent(this, BotService::class.java).setAction(BotService.ACTION_STOP))
            updateStatusUi(false, force = true)
        } else {
            BotService.userStoppedExplicitly = false
            ensureBotStarted()
        }
    }

    private fun looksLikeShellCommand(raw: String): Boolean {
        val text = raw.trim()
        if (text.isEmpty()) return false
        if (text.contains('\n') || text.contains("&&") || text.contains(';')) return true
        if (text.startsWith("$ ")) return true
        if (text.startsWith("/sdcard", true) ||
            text.startsWith("/storage/", true) ||
            text.startsWith("~/") ||
            text.startsWith("./")
        ) return true
        val firstTok = text.split(Regex("\\s+"), limit = 2)[0].lowercase()
        if (firstTok in shellCommandsSet) return true
        if (firstTok.endsWith(".py") || firstTok.endsWith(".zip")) return true
        return false
    }

    private fun dispatchTerminalSubmission(rawText: String, showToastIfEmpty: Boolean = false) {
        val trimmed = rawText.trim()
        val cleanCmd = if (trimmed.startsWith("$ ")) trimmed.substring(2).trim() else trimmed

        val useShell = when (termMode) {
            TermMode.SHELL -> true
            TermMode.BOT -> false
            TermMode.AUTO -> !BotService.isRunning || looksLikeShellCommand(cleanCmd)
        }

        if (useShell) {
            if (cleanCmd.isEmpty()) {
                if (showToastIfEmpty) Toast.makeText(this, "Enter a command", Toast.LENGTH_SHORT).show()
                return
            }
            BotService.runShellCommandAsync(this, cleanCmd)
        } else {
            BotService.sendInput(rawText)
        }
    }

    private fun setupHomeControls() {
        btnToggleBot.setOnClickListener { toggleBotState() }
        btnHomeEngine.setOnClickListener { toggleBotState() }
        findViewById<Button>(R.id.btnHomeWeb).setOnClickListener {
            showTab(2)
            if (!BotService.isRunning && !BotService.userStoppedExplicitly) ensureBotStarted()
        }
        findViewById<Button>(R.id.btnHomeFiles).setOnClickListener {
            openFileExplorer()
        }
        findViewById<Button>(R.id.btnHomeRestartApp).setOnClickListener {
            confirmRestartAndResetApp()
        }
        findViewById<Button>(R.id.btnHomeTutorial).setOnClickListener {
            showTutorialDialog()
        }
        findViewById<Button>(R.id.btnHomeFloating).setOnClickListener {
            toggleFloatingWindow()
        }
        handler.postDelayed({ maybeShowTutorial() }, 900L)
        findViewById<TextView>(R.id.tvOpenTerminalLink).setOnClickListener {
            showTab(1)
        }

        val submitHome = {
            val text = etHomeInput.text.toString()
            etHomeInput.setText("")
            dispatchTerminalSubmission(text)
        }
        findViewById<Button>(R.id.btnHomeSend).setOnClickListener { submitHome() }
        etHomeInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                submitHome()
                true
            } else false
        }
    }

    private fun openFileExplorer() {
        val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val startDir = if (hasStoragePermission() && dlDir.exists()) dlDir else File(filesDir, "bot_data")
        FileExplorerDialog.show(
            context = this,
            startDir = startDir,
            onNeedStoragePermission = { requestStoragePermission() },
            onLaunchedScript = {
                showTab(1)
                refreshActiveScriptLabel()
            }
        )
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
            refreshStorageStatus()
            if (!modulesRefreshed) {
                refreshModuleStatusCards()
            } else {
                updateRamModuleCard()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webDashboard.isVerticalScrollBarEnabled = true
        webDashboard.isHorizontalScrollBarEnabled = false
        webDashboard.isNestedScrollingEnabled = true
        webDashboard.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        webDashboard.requestFocusFromTouch()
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

    private fun updateTermModeButtonUi() {
        val dark = ThemeManager.isDark(this)
        btnTermMode.text = termMode.label
        when (termMode) {
            TermMode.AUTO -> {
                ThemeManager.stylePrimaryButton(btnTermMode, dark)
                etInput.hint = "Cmd (pip, git, cd, python /sdcard/...) or reply..."
            }
            TermMode.SHELL -> {
                ThemeManager.styleSecondaryButton(btnTermMode, dark)
                etInput.hint = "Shell Cmd (cd, ls, pip, git clone, python ...)"
            }
            TermMode.BOT -> {
                ThemeManager.styleSecondaryButton(btnTermMode, dark)
                etInput.hint = "Bot Stdin Reply (1, 2, IND, Guild ID...)"
            }
        }
    }

    private fun setupTerminalControls() {
        btnTermMode.setOnClickListener {
            val nextIdx = (termMode.ordinal + 1) % TermMode.values().size
            termMode = TermMode.values()[nextIdx]
            updateTermModeButtonUi()
        }

        val submitInput = {
            val text = etInput.text.toString()
            etInput.setText("")
            dispatchTerminalSubmission(text)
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

        findViewById<Button>(R.id.btnShortSd).setOnClickListener {
            BotService.runShellCommandAsync(this, "ls /sdcard/Download")
        }
        findViewById<Button>(R.id.btnShortPip).setOnClickListener {
            BotService.runShellCommandAsync(this, "pip list")
        }
        findViewById<Button>(R.id.btnShortStorage).setOnClickListener {
            BotService.runShellCommandAsync(this, "termux-setup-storage")
        }

        btnToggleScroll.setOnClickListener {
            followScroll = !followScroll
            btnToggleScroll.text = if (followScroll) "Follow ↓" else "Paused ⏸"
            if (followScroll) {
                scrollLogs.post { scrollLogs.fullScroll(View.FOCUS_DOWN) }
            }
        }

        findViewById<Button>(R.id.btnCopyLogs).setOnClickListener {
            val plain = AnsiRenderer.stripAnsi(BotService.getLogsSnapshot())
            if (plain.isEmpty()) {
                Toast.makeText(this, "No logs to copy", Toast.LENGTH_SHORT).show()
            } else {
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("RAUF Glory Logs", plain))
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

        btnToggleTheme.setOnClickListener {
            ThemeManager.toggle(this)
            applyTheme()
        }

        findViewById<Button>(R.id.btnEngineV1).setOnClickListener { switchEngineVersion(BotService.ENGINE_V1) }
        findViewById<Button>(R.id.btnEngineV2).setOnClickListener { switchEngineVersion(BotService.ENGINE_V2) }
        refreshEngineVersionUi()

        findViewById<Button>(R.id.btnGrantStorage).setOnClickListener { requestStoragePermission() }
        findViewById<Button>(R.id.btnBrowseFiles).setOnClickListener { openFileExplorer() }
        findViewById<Button>(R.id.btnBackupAccounts).setOnClickListener { backupAccountsToSdcard() }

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

    private fun switchEngineVersion(target: String) {
        val current = BotService.getEngineVersion(this)
        if (current == target) {
            Toast.makeText(this, "Already using ${target.uppercase()} Engine", Toast.LENGTH_SHORT).show()
            return
        }
        BotService.setEngineVersion(this, target)
        refreshEngineVersionUi()
        webLoadedOnce = false
        webDashboard.clearCache(true)
        val label = if (target == BotService.ENGINE_V2) "V2 (Guild Web)" else "V1 (BR Rank Pro)"
        if (BotService.isRunning) {
            Toast.makeText(this, "Switching to $label & restarting engine...", Toast.LENGTH_SHORT).show()
            BotService.restartWithScript(this, BotService.BUILTIN_RAM_ENTRY)
        } else {
            Toast.makeText(this, "Engine set to $label", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshEngineVersionUi() {
        val dark = ThemeManager.isDark(this)
        val isV2 = BotService.getEngineVersion(this) == BotService.ENGINE_V2
        val tv = findViewById<TextView>(R.id.tvEngineStatus)
        val btnV1 = findViewById<Button>(R.id.btnEngineV1)
        val btnV2 = findViewById<Button>(R.id.btnEngineV2)
        tv.text = if (isV2) {
            "Active Engine: Web Dashboard (Guild Glory · PK)"
        } else {
            "Active Engine: Web Dashboard (Guild Glory · PK)"
        }
        if (isV2) {
            ThemeManager.styleSecondaryButton(btnV1, dark)
            ThemeManager.stylePrimaryButton(btnV2, dark)
        } else {
            ThemeManager.stylePrimaryButton(btnV1, dark)
            ThemeManager.styleSecondaryButton(btnV2, dark)
        }
    }

    private fun backupAccountsToSdcard() {
        if (!hasStoragePermission()) {
            Toast.makeText(this, "Grant Storage Access first", Toast.LENGTH_SHORT).show()
            requestStoragePermission()
            return
        }
        val src = File(filesDir, "bot_data/data/accounts.json")
        if (!src.exists()) {
            Toast.makeText(this, "accounts.json not found yet", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!dl.exists()) dl.mkdirs()
            val dst = File(dl, "rauf_accounts_backup.json")
            src.copyTo(dst, overwrite = true)
            Toast.makeText(this, "Backed up to /sdcard/Download/rauf_accounts_backup.json", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Backup failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun updateRamModuleCard() {
        findViewById<TextView>(R.id.tvModRamEngine).text = if (BotService.isRunning) {
            "Active in RAM ✓"
        } else {
            "Ready Offline ✓"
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
                    connectTimeout = 1500
                    readTimeout = 2000
                }
                if (conn.responseCode == 200) {
                    val body = conn.inputStream.bufferedReader().readText()
                    conn.disconnect()
                    val j = JSONObject(body)
                    var glory = j.optInt("total_glory", 0)
                    val clansObj = j.optJSONObject("clans")
                    if (clansObj != null) {
                        var clanGained = 0
                        val keys = clansObj.keys()
                        while (keys.hasNext()) {
                            val c = clansObj.optJSONObject(keys.next())
                            if (c != null) {
                                clanGained += maxOf(c.optInt("total_gained", 0), c.optInt("weekly_gained", 0))
                            }
                        }
                        if (clanGained > glory) glory = clanGained
                    }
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

        val labels = mutableListOf("Built-in RAUF BR RANK GLORY (Encrypted · PK)")
        val values = mutableListOf(BotService.BUILTIN_RAM_ENTRY)
        for (s in customScripts) {
            labels.add(s)
            values.add(s)
        }

        AlertDialog.Builder(this)
            .setTitle("Choose Engine / Script")
            .setItems(labels.toTypedArray()) { _, idx ->
                BotService.restartWithScript(this, values[idx], "[]")
                refreshActiveScriptLabel()
                showTab(1)
                Toast.makeText(this, "Launching ${labels[idx]}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun hasStoragePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestStoragePermission() {
        if (hasStoragePermission()) {
            refreshStorageStatus()
            Toast.makeText(this, "Storage Access Already Granted ✓", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
                return
            } catch (_: Exception) {
            }
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (_: Exception) {
            }
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ),
                101
            )
        }
    }

    private fun refreshStorageStatus() {
        val ok = hasStoragePermission()
        tvStorageStatus.text = if (ok) {
            "All Files Access: Granted (/sdcard Ready ✓)"
        } else {
            "All Files Access: Restricted — Tap 'Grant Storage' for /sdcard"
        }
        val dark = ThemeManager.isDark(this)
        tvStorageStatus.setTextColor(
            if (ok) ThemeManager.primaryText(dark) else Color.parseColor(if (dark) "#FCA5A5" else "#B91C1C")
        )
    }

    private fun showBackgroundTutorial() {
        val msg = """
            To keep RAUF BR RANK GLORY running 24/7 in background (even when minimized or after Clear All Apps on Xiaomi/Redmi/Android):

            1. UNRESTRICTED BATTERY
               Tap 'Unrestrict Battery' -> Select 'No restrictions'.

            2. ENABLE AUTOSTART (Xiaomi / MIUI / HyperOS)
               Tap 'MIUI Autostart' -> Turn ON Autostart for RAUF BR RANK GLORY.

            3. LOCK APP IN RECENTS (Important!)
               • Open Recent Apps (square/swipe up)
               • Long-press 'RAUF BR RANK GLORY' card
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
            val dark = ThemeManager.isDark(this)
            tvBatteryStatus.text = if (ok) {
                "Battery Protection: Unrestricted (Recommended ✓)"
            } else {
                "Battery Protection: Restricted — tap 'Unrestrict Battery'"
            }
            tvBatteryStatus.setTextColor(
                if (ok) ThemeManager.primaryText(dark) else Color.parseColor(if (dark) "#FCA5A5" else "#B91C1C")
            )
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
        if (!prefs.getBoolean("asked_storage_v5", false) && !hasStoragePermission()) {
            prefs.edit().putBoolean("asked_storage_v5", true).apply()
            handler.postDelayed({
                if (!isFinishing && !isDestroyed && !hasStoragePermission()) {
                    AlertDialog.Builder(this)
                        .setTitle("Storage Access Recommended")
                        .setMessage("Grant All Files Access so terminal commands (cd /sdcard, python /sdcard/bot.py, file browser) can auto-import and run bots directly.")
                        .setPositiveButton("Grant Storage") { _, _ -> requestStoragePermission() }
                        .setNegativeButton("Later", null)
                        .show()
                }
            }, 1400L)
        } else if (!prefs.getBoolean("asked_battery_v4", false)) {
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
                    tvLogs.setText(spanned, TextView.BufferType.SPANNABLE)
                    if (followScroll) {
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
            updateStatusUi(true, force = true)
        } else {
            updateStatusUi(BotService.isRunning, force = true)
        }
    }

    override fun onStart() {
        super.onStart()
        BotService.addLogListener(logListener)
        BotService.addStateListener(stateListener)
        BotService.addStorageListener(storageListener)
        handler.post(statsTicker)
        scheduleLogRender(immediate = true)
    }

    override fun onResume() {
        super.onResume()
        updateStatusUi(BotService.isRunning, force = true)
        refreshBatteryStatus()
        refreshStorageStatus()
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
        BotService.removeStorageListener(storageListener)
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

    private fun styleBottomTabs() {
        val dark = ThemeManager.isDark(this)
        val buttons = listOf(btnTabHome, btnTabTerminal, btnTabDashboard, btnTabSettings)
        buttons.forEachIndexed { i, btn ->
            val active = (i == currentTab)
            btn.backgroundTintList = ColorStateList.valueOf(
                if (active) ThemeManager.accentPrimaryBg(dark) else Color.TRANSPARENT
            )
            btn.setTextColor(
                if (active) ThemeManager.accentPrimaryFg(dark) else ThemeManager.secondaryText(dark)
            )
            btn.elevation = 0f
            btn.jumpDrawablesToCurrentState()
            btn.invalidate()
        }
    }

    private fun showTab(idx: Int) {
        currentTab = idx
        layoutHome.visibility = if (idx == 0) View.VISIBLE else View.GONE
        layoutTerminal.visibility = if (idx == 1) View.VISIBLE else View.GONE
        layoutDashboard.visibility = if (idx == 2) View.VISIBLE else View.GONE
        layoutSettings.visibility = if (idx == 3) View.VISIBLE else View.GONE

        styleBottomTabs()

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

    private fun toggleFloatingWindow() {
        if (FloatingWindowService.isActive) {
            stopService(Intent(this, FloatingWindowService::class.java))
            Toast.makeText(this, "Floating Window closed", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this)
                .setTitle("Floating Window Permission")
                .setMessage("Allow 'Display over other apps' so RAUF BR RANK GLORY can float over Free Fire and other apps with live Terminal & Stats.")
                .setPositiveButton("Allow Now") { _, _ ->
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        startService(Intent(this, FloatingWindowService::class.java))
        Toast.makeText(this, "Floating Window enabled! Tap bubble to expand.", Toast.LENGTH_SHORT).show()
    }

    private fun confirmRestartAndResetApp() {
        AlertDialog.Builder(this)
            .setTitle("Restart App & Reset Bots?")
            .setMessage("This will stop all active bots, clear temporary bot/guild/team session files, and restart RAUF BR RANK GLORY cleanly.")
            .setPositiveButton("Restart Now") { _, _ ->
                BotService.userStoppedExplicitly = true
                startService(Intent(this, BotService::class.java).setAction(BotService.ACTION_STOP))
                Thread {
                    val dirs = listOf(File(filesDir, "bot_data"), File(filesDir, "bot_data/data"))
                    val filesToClear = listOf("accounts.json", "token_cache.json", "clan_state.json", "glory.json")
                    for (d in dirs) {
                        for (fn in filesToClear) {
                            runCatching { File(d, fn).delete() }
                        }
                        runCatching { File(d, "teams").deleteRecursively() }
                    }
                    Thread.sleep(350)
                    runOnUiThread {
                        val i = Intent(this, SplashActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        }
                        startActivity(i)
                        finishAffinity()
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun maybeShowTutorial() {
        val prefs = getSharedPreferences("rauf_prefs", MODE_PRIVATE)
        if (!prefs.getBoolean("tutorial_v59_seen", false)) {
            prefs.edit().putBoolean("tutorial_v59_seen", true).apply()
            showTutorialDialog()
        }
    }

    private fun showTutorialDialog() {
        val msg = """
            1. RAUF BR RANK GLORY (Pakistan server default)
               • Engine phone par local chalta hai (encrypted, no visible source).
               • Server region default: PK — Pakistan.

            2. Web dashboard:
               • Home -> Web UI (ya http://127.0.0.1:20000)
               • Admin login: /admin  (default raufbot / rauf)
               • Pehle login ke baad Dashboard -> Settings -> Account me password change karo.

            3. Guild setup:
               • Dashboard me PK region select karo (default PK).
               • Apni guild ID dalo aur 1–10 bots launch karo.
               • Accounts RAUFZEN prefix se on-demand generate hote hain.

            4. Region lock:
               • Garena accounts ko aapke network ke country pe lock karta hai.
               • PK guild join karne ke liye phone/network Pakistan (ya PK VPN) hona chahiye.

            5. Restart & Reset:
               • 'Restart & Reset Bots' se sessions wipe hoke fresh start hota hai.
               • Update: Settings -> Check Update (GitHub release se).
        """.trimIndent()
        AlertDialog.Builder(this)
            .setTitle("📖 How to Use RAUF BR RANK GLORY")
            .setMessage(msg)
            .setPositiveButton("Got It!", null)
            .show()
    }

    private fun updateStatusUi(running: Boolean, force: Boolean = false) {
        if (!force && lastUiRunning == running) return
        lastUiRunning = running
        val dark = ThemeManager.isDark(this)
        if (running) {
            tvStatus.text = "ACTIVE • 127.0.0.1:20000"
            tvStatus.setTextColor(Color.parseColor(if (dark) "#34D399" else "#059669"))
            btnToggleBot.text = "Stop"
            ThemeManager.styleDangerButton(btnToggleBot, dark)
            btnHomeEngine.text = "Stop Engine"
            ThemeManager.styleDangerButton(btnHomeEngine, dark)
        } else {
            tvStatus.text = "STOPPED • 127.0.0.1:20000"
            tvStatus.setTextColor(ThemeManager.secondaryText(dark))
            btnToggleBot.text = "Start"
            ThemeManager.stylePrimaryButton(btnToggleBot, dark)
            btnHomeEngine.text = "Start Engine"
            ThemeManager.stylePrimaryButton(btnHomeEngine, dark)
        }
    }
}
