package com.rauf.gloryv2

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var btnToggleBot: Button
    private lateinit var btnTabTerminal: Button
    private lateinit var btnTabDashboard: Button
    private lateinit var btnTabSettings: Button
    private lateinit var layoutTerminal: LinearLayout
    private lateinit var layoutDashboard: LinearLayout
    private lateinit var layoutSettings: ScrollView
    private lateinit var scrollLogs: ScrollView
    private lateinit var tvLogs: TextView
    private lateinit var etInput: EditText
    private lateinit var btnSend: Button
    private lateinit var btnRefreshWeb: Button
    private lateinit var webDashboard: WebView
    private lateinit var tvActiveScript: TextView
    private lateinit var etPipPkg: EditText

    private val handler = Handler(Looper.getMainLooper())
    private var showingDashboard = false

    private val logListener: (String, Boolean) -> Unit = { _, running ->
        runOnUiThread {
            updateStatusUi(running)
            renderLogs()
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

        tvStatus = findViewById(R.id.tvStatus)
        btnToggleBot = findViewById(R.id.btnToggleBot)
        btnTabTerminal = findViewById(R.id.btnTabTerminal)
        btnTabDashboard = findViewById(R.id.btnTabDashboard)
        btnTabSettings = findViewById(R.id.btnTabSettings)
        layoutTerminal = findViewById(R.id.layoutTerminal)
        layoutDashboard = findViewById(R.id.layoutDashboard)
        layoutSettings = findViewById(R.id.layoutSettings)
        scrollLogs = findViewById(R.id.scrollLogs)
        tvLogs = findViewById(R.id.tvLogs)
        etInput = findViewById(R.id.etInput)
        btnSend = findViewById(R.id.btnSend)
        btnRefreshWeb = findViewById(R.id.btnRefreshWeb)
        webDashboard = findViewById(R.id.webDashboard)
        tvActiveScript = findViewById(R.id.tvActiveScript)
        etPipPkg = findViewById(R.id.etPipPkg)

        requestNotificationPermissionIfNeeded()
        UpdateChecker.check(this, manual = false)

        setupWebView()
        setupTerminalControls()
        setupSettingsTab()

        btnToggleBot.setOnClickListener {
            if (BotService.isRunning) {
                startService(Intent(this, BotService::class.java).setAction(BotService.ACTION_STOP))
                updateStatusUi(false)
            } else {
                ensureBotStarted()
            }
        }

        btnTabTerminal.setOnClickListener { showTab(0) }
        btnTabDashboard.setOnClickListener {
            showTab(1)
            if (!BotService.isRunning) ensureBotStarted()
            webDashboard.loadUrl("http://127.0.0.1:20000")
        }
        btnTabSettings.setOnClickListener {
            showTab(2)
            refreshActiveScriptLabel()
        }

        btnRefreshWeb.setOnClickListener {
            if (!BotService.isRunning) ensureBotStarted()
            webDashboard.loadUrl("http://127.0.0.1:20000")
        }

        renderLogs()
        refreshActiveScriptLabel()
        ensureBotStarted()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webDashboard.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
        }
        webDashboard.webViewClient = object : WebViewClient() {
            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true && showingDashboard && BotService.isRunning) {
                    handler.postDelayed({
                        if (showingDashboard && BotService.isRunning) {
                            webDashboard.loadUrl("http://127.0.0.1:20000")
                        }
                    }, 1500L)
                }
            }
        }
        webDashboard.webChromeClient = WebChromeClient()
    }

    private fun setupTerminalControls() {
        val submitInput = {
            val text = etInput.text.toString()
            etInput.setText("")
            BotService.sendInput(text)
        }
        btnSend.setOnClickListener { submitInput() }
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
        findViewById<Button>(R.id.btnClearLogs).setOnClickListener {
            BotService.clearLogs()
            tvLogs.text = ""
        }
    }

    private fun setupSettingsTab() {
        try {
            val pInfo = packageManager.getPackageInfo(packageName, 0)
            findViewById<TextView>(R.id.tvAppVersion).text = "Installed Version: v${pInfo.versionName}"
        } catch (_: Exception) {
        }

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
            showTab(0)
            BotService.appendLog("\u001B[96m[*] Installing Python package: $pkg\u001B[0m")
            BotService.installPackagesAsync(this, pkg)
        }

        findViewById<Button>(R.id.btnResetDefault).setOnClickListener {
            BotService.setEntryScript(this, "app.py")
            File(filesDir, "bot_data/.v23_extracted").delete()
            refreshActiveScriptLabel()
            Toast.makeText(this, "Reset to default Rauf Glory V2 (app.py)", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnCheckUpdate).setOnClickListener {
            UpdateChecker.check(this, manual = true)
        }

        findViewById<Button>(R.id.btnTgOwner).setOnClickListener {
            openUrl("https://t.me/Rauf02")
        }
        findViewById<Button>(R.id.btnTgChannel).setOnClickListener {
            openUrl("https://t.me/Next_DYS")
        }
        findViewById<Button>(R.id.btnTgGroup).setOnClickListener {
            openUrl("https://t.me/raufxlucifer")
        }
        findViewById<Button>(R.id.btnTgAi).setOnClickListener {
            openUrl("https://t.me/buildwithrauf")
        }
    }

    private fun handleImportedFile(uri: Uri) {
        val name = getDisplayName(uri) ?: "imported_script.py"
        val dataDir = File(filesDir, "bot_data")
        if (!dataDir.exists()) dataDir.mkdirs()

        try {
            if (name.endsWith(".zip", ignoreCase = true)) {
                var detectedMain: String? = null
                var reqText: String? = null
                contentResolver.openInputStream(uri)?.use { raw ->
                    ZipInputStream(raw).use { zis ->
                        val buf = ByteArray(8192)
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
                if (detectedMain != null) {
                    BotService.setEntryScript(this, detectedMain!!)
                    refreshActiveScriptLabel()
                }
                showTab(0)
                BotService.appendLog("\u001B[92m[✓] Extracted ZIP: $name\u001B[0m")
                if (!reqText.isNullOrBlank()) {
                    BotService.appendLog("\u001B[96m[*] Found requirements.txt — installing pure-Python packages...\u001B[0m")
                    BotService.installPackagesAsync(this, reqText!!)
                }
                Toast.makeText(this, "Imported $name", Toast.LENGTH_SHORT).show()
            } else {
                val outFile = File(dataDir, name)
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output)
                    }
                }
                if (name.endsWith(".py", ignoreCase = true)) {
                    BotService.setEntryScript(this, name)
                    refreshActiveScriptLabel()
                }
                showTab(0)
                BotService.appendLog("\u001B[92m[✓] Imported file: $name\u001B[0m")
                Toast.makeText(this, "Imported & selected $name", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Import failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun showScriptChooser() {
        val dataDir = File(filesDir, "bot_data")
        val scripts = dataDir.walkTopDown()
            .filter { it.isFile && it.extension == "py" && !it.name.endsWith("_pb2.py") }
            .map { it.relativeTo(dataDir).path }
            .sorted()
            .toList()
            .toTypedArray()

        if (scripts.isEmpty()) {
            Toast.makeText(this, "No .py scripts found in bot_data", Toast.LENGTH_SHORT).show()
            return
        }

        AlertDialog.Builder(this)
            .setTitle("Choose Script to Run")
            .setItems(scripts) { _, idx ->
                val chosen = scripts[idx]
                BotService.setEntryScript(this, chosen)
                refreshActiveScriptLabel()
                Toast.makeText(this, "Selected: $chosen (restart bot to run)", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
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
        tvActiveScript.text = "Active Script: $script"
    }

    private fun renderLogs() {
        val snap = BotService.getLogsSnapshot()
        if (snap.isNotEmpty()) {
            tvLogs.text = AnsiRenderer.render(snap)
            scrollLogs.post { scrollLogs.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun ensureBotStarted() {
        if (!BotService.isRunning) {
            val intent = Intent(this, BotService::class.java).setAction(BotService.ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        }
        updateStatusUi(true)
    }

    override fun onStart() {
        super.onStart()
        BotService.addListener(logListener)
    }

    override fun onStop() {
        super.onStop()
        BotService.removeListener(logListener)
    }

    private fun showTab(idx: Int) {
        showingDashboard = (idx == 1)
        layoutTerminal.visibility = if (idx == 0) View.VISIBLE else View.GONE
        layoutDashboard.visibility = if (idx == 1) View.VISIBLE else View.GONE
        layoutSettings.visibility = if (idx == 2) View.VISIBLE else View.GONE

        val buttons = listOf(btnTabTerminal, btnTabDashboard, btnTabSettings)
        buttons.forEachIndexed { i, btn ->
            val active = (i == idx)
            btn.setBackgroundColor(if (active) Color.parseColor("#1E293B") else Color.parseColor("#121B26"))
            btn.setTextColor(if (active) Color.parseColor("#10B981") else Color.parseColor("#94A3B8"))
        }
    }

    private fun updateStatusUi(running: Boolean) {
        if (running) {
            tvStatus.text = "RUNNING • 127.0.0.1:20000"
            tvStatus.setTextColor(Color.parseColor("#10B981"))
            btnToggleBot.text = "Stop"
            btnToggleBot.setBackgroundColor(Color.parseColor("#EF4444"))
            btnToggleBot.setTextColor(Color.WHITE)
        } else {
            tvStatus.text = "STOPPED • 127.0.0.1:20000"
            tvStatus.setTextColor(Color.parseColor("#94A3B8"))
            btnToggleBot.text = "Start"
            btnToggleBot.setBackgroundColor(Color.parseColor("#10B981"))
            btnToggleBot.setTextColor(Color.parseColor("#070B10"))
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    100
                )
            }
        }
    }
}
