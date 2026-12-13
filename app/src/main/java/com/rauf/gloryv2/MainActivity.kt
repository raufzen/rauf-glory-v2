package com.rauf.gloryv2

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var btnToggleBot: Button
    private lateinit var btnTabTerminal: Button
    private lateinit var btnTabDashboard: Button
    private lateinit var layoutTerminal: LinearLayout
    private lateinit var layoutDashboard: LinearLayout
    private lateinit var scrollLogs: ScrollView
    private lateinit var tvLogs: TextView
    private lateinit var etInput: EditText
    private lateinit var btnSend: Button
    private lateinit var btnRefreshWeb: Button
    private lateinit var webDashboard: WebView

    private val logListener: (String, Boolean) -> Unit = { _, running ->
        runOnUiThread {
            updateStatusUi(running)
            tvLogs.text = BotService.getLogsSnapshot()
            scrollLogs.post { scrollLogs.fullScroll(View.FOCUS_DOWN) }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        btnToggleBot = findViewById(R.id.btnToggleBot)
        btnTabTerminal = findViewById(R.id.btnTabTerminal)
        btnTabDashboard = findViewById(R.id.btnTabDashboard)
        layoutTerminal = findViewById(R.id.layoutTerminal)
        layoutDashboard = findViewById(R.id.layoutDashboard)
        scrollLogs = findViewById(R.id.scrollLogs)
        tvLogs = findViewById(R.id.tvLogs)
        etInput = findViewById(R.id.etInput)
        btnSend = findViewById(R.id.btnSend)
        btnRefreshWeb = findViewById(R.id.btnRefreshWeb)
        webDashboard = findViewById(R.id.webDashboard)

        requestNotificationPermissionIfNeeded()

        webDashboard.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
        }
        webDashboard.webViewClient = WebViewClient()
        webDashboard.webChromeClient = WebChromeClient()

        btnToggleBot.setOnClickListener {
            if (BotService.isRunning) {
                startService(Intent(this, BotService::class.java).setAction(BotService.ACTION_STOP))
                updateStatusUi(false)
            } else {
                val intent = Intent(this, BotService::class.java).setAction(BotService.ACTION_START)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
                updateStatusUi(true)
            }
        }

        btnTabTerminal.setOnClickListener { showTab(terminal = true) }
        btnTabDashboard.setOnClickListener {
            showTab(terminal = false)
            webDashboard.loadUrl("http://127.0.0.1:20000")
        }

        btnRefreshWeb.setOnClickListener {
            webDashboard.loadUrl("http://127.0.0.1:20000")
        }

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

        val existing = BotService.getLogsSnapshot()
        if (existing.isNotEmpty()) {
            tvLogs.text = existing
            scrollLogs.post { scrollLogs.fullScroll(View.FOCUS_DOWN) }
        }
        updateStatusUi(BotService.isRunning)
    }

    override fun onStart() {
        super.onStart()
        BotService.addListener(logListener)
    }

    override fun onStop() {
        super.onStop()
        BotService.removeListener(logListener)
    }

    private fun showTab(terminal: Boolean) {
        layoutTerminal.visibility = if (terminal) View.VISIBLE else View.GONE
        layoutDashboard.visibility = if (terminal) View.GONE else View.VISIBLE

        btnTabTerminal.setTextColor(if (terminal) Color.parseColor("#10B981") else Color.parseColor("#94A3B8"))
        btnTabDashboard.setTextColor(if (!terminal) Color.parseColor("#10B981") else Color.parseColor("#94A3B8"))
    }

    private fun updateStatusUi(running: Boolean) {
        if (running) {
            tvStatus.text = "RUNNING • 127.0.0.1:20000"
            tvStatus.setTextColor(Color.parseColor("#10B981"))
            btnToggleBot.text = "Stop Bot"
            btnToggleBot.setBackgroundColor(Color.parseColor("#EF4444"))
        } else {
            tvStatus.text = "STOPPED • 127.0.0.1:20000"
            tvStatus.setTextColor(Color.parseColor("#94A3B8"))
            btnToggleBot.text = "Start Bot"
            btnToggleBot.setBackgroundColor(Color.parseColor("#10B981"))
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
