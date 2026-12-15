package com.rauf.gloryv2

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class FloatingWindowService : Service() {

    companion object {
        @Volatile
        var isActive: Boolean = false
            private set
    }

    private lateinit var windowManager: WindowManager
    private lateinit var rootContainer: FrameLayout
    private lateinit var bubbleView: LinearLayout
    private lateinit var panelView: LinearLayout
    private lateinit var params: WindowManager.LayoutParams

    private lateinit var tvBubbleDot: TextView
    private lateinit var tvFloatStats: TextView
    private lateinit var tvFloatLogs: TextView
    private lateinit var scrollFloatLogs: ScrollView
    private lateinit var btnFloatStartStop: Button
    private lateinit var etFloatInput: EditText

    private val handler = Handler(Looper.getMainLooper())
    private val statsExec = Executors.newSingleThreadExecutor()
    private val statsInFlight = AtomicBoolean(false)
    private var isExpanded = false

    private val logListener: () -> Unit = {
        handler.post { refreshLogs() }
    }

    private val stateListener: (Boolean) -> Unit = { running ->
        handler.post { refreshRunningUi(running) }
    }

    private val statsTicker = object : Runnable {
        override fun run() {
            if (isActive && isExpanded && BotService.isRunning) {
                fetchFloatStats()
            }
            if (isActive) {
                handler.postDelayed(this, 2000L)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isActive = true
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        buildOverlayUi()
        BotService.addLogListener(logListener)
        BotService.addStateListener(stateListener)
        refreshRunningUi(BotService.isRunning)
        refreshLogs()
        handler.postDelayed(statsTicker, 1000L)
    }

    override fun onDestroy() {
        isActive = false
        handler.removeCallbacks(statsTicker)
        runCatching { windowManager.removeView(rootContainer) }
        statsExec.shutdownNow()
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun makeGlassBg(fillHex: String, strokeHex: String, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(Color.parseColor(fillHex))
            setStroke(dp(1), Color.parseColor(strokeHex))
        }
    }

    private fun buildOverlayUi() {
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(18)
            y = dp(140)
        }

        rootContainer = FrameLayout(this)

        // 1. Collapsed Floating Bubble
        bubbleView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = makeGlassBg("#E60B1726", "#6638D5FF", 28)
            elevation = dp(8).toFloat()
        }
        val tvIcon = TextView(this).apply {
            text = "R"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#38D5FF"))
        }
        tvBubbleDot = TextView(this).apply {
            text = " ●"
            textSize = 12f
            setTextColor(Color.parseColor("#34D399"))
        }
        bubbleView.addView(tvIcon)
        bubbleView.addView(tvBubbleDot)
        attachDragAndClick(bubbleView) { expandPanel() }

        // 2. Expanded Floating Terminal & Control Panel
        panelView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = makeGlassBg("#F207101C", "#5538D5FF", 18)
            elevation = dp(12).toFloat()
            layoutParams = FrameLayout.LayoutParams(dp(328), dp(420))
        }

        // Top Bar (Draggable)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        val tvTitle = TextView(this).apply {
            text = "RAUF GLORY · FLOAT"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#38D5FF"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnMin = makeSmallBtn("_", "#1E293B") { collapsePanel() }
        val btnClose = makeSmallBtn("✕", "#7F1D1D") { stopSelf() }
        header.addView(tvTitle)
        header.addView(btnMin)
        header.addView(btnClose)
        attachDragAndClick(header, null)
        panelView.addView(header)

        // Live Stats Strip
        tvFloatStats = TextView(this).apply {
            text = "Glory: 0  |  Bots: 0/0  |  Live: 0"
            textSize = 11f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#FDE047"))
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = makeGlassBg("#AA0D1B2A", "#3338D5FF", 10)
        }
        panelView.addView(tvFloatStats)

        // Terminal Log Output
        scrollFloatLogs = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            ).apply {
                topMargin = dp(6)
                bottomMargin = dp(6)
            }
            background = makeGlassBg("#DD04080F", "#28FFFFFF", 10)
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        tvFloatLogs = TextView(this).apply {
            text = "Floating Terminal Ready..."
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E2E8F0"))
            movementMethod = ScrollingMovementMethod()
        }
        scrollFloatLogs.addView(tvFloatLogs)
        panelView.addView(scrollFloatLogs)

        // Quick Buttons Row
        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        btnFloatStartStop = makeActionBtn("Start", "#0284C7") {
            if (BotService.isRunning) {
                startService(Intent(this, BotService::class.java).setAction(BotService.ACTION_STOP))
            } else {
                BotService.userStoppedExplicitly = false
                val i = Intent(this, BotService::class.java).setAction(BotService.ACTION_START)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
            }
        }
        quickRow.addView(btnFloatStartStop)
        for (opt in listOf("1", "2", "3", "4")) {
            quickRow.addView(makeActionBtn(opt, "#1E293B") {
                BotService.sendInput(opt)
            })
        }
        quickRow.addView(makeActionBtn("App", "#065F46") {
            val i = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            }
            startActivity(i)
            collapsePanel()
        })
        panelView.addView(quickRow)

        // Input Row
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        etFloatInput = EditText(this).apply {
            hint = "Cmd or reply (1-4)..."
            textSize = 11.5f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#94A3B8"))
            typeface = Typeface.MONOSPACE
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = makeGlassBg("#CC0B1523", "#4438D5FF", 10)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
            setOnTouchListener { _, _ ->
                setFocusableWindow(true)
                false
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                    sendFloatInput()
                    true
                } else false
            }
        }
        val btnSend = makeActionBtn("Send", "#0EA5E9") { sendFloatInput() }
        inputRow.addView(etFloatInput)
        inputRow.addView(btnSend)
        panelView.addView(inputRow)

        rootContainer.addView(bubbleView)
        rootContainer.addView(panelView)
        windowManager.addView(rootContainer, params)
    }

    private fun makeSmallBtn(label: String, bgHex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 11f
            setTextColor(Color.WHITE)
            isAllCaps = false
            setPadding(dp(8), dp(2), dp(8), dp(2))
            minWidth = dp(32)
            minimumWidth = dp(32)
            minHeight = dp(28)
            minimumHeight = dp(28)
            background = makeGlassBg(bgHex, "#44FFFFFF", 8)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)
            ).apply { marginStart = dp(6) }
            setOnClickListener { onClick() }
        }
    }

    private fun makeActionBtn(label: String, bgHex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            isAllCaps = false
            setPadding(dp(6), dp(2), dp(6), dp(2))
            minWidth = dp(32)
            minimumWidth = dp(32)
            minHeight = dp(30)
            minimumHeight = dp(30)
            background = makeGlassBg(bgHex, "#33FFFFFF", 8)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)
            ).apply { marginEnd = dp(4) }
            setOnClickListener { onClick() }
        }
    }

    private fun sendFloatInput() {
        val txt = etFloatInput.text.toString().trim()
        etFloatInput.setText("")
        setFocusableWindow(false)
        if (txt.isNotEmpty()) {
            BotService.sendInput(txt)
        } else {
            BotService.sendInput("")
        }
    }

    private fun setFocusableWindow(focusable: Boolean) {
        val flag = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        params.flags = if (focusable) {
            params.flags and flag.inv()
        } else {
            params.flags or flag
        }
        runCatching { windowManager.updateViewLayout(rootContainer, params) }
    }

    private fun expandPanel() {
        isExpanded = true
        bubbleView.visibility = View.GONE
        panelView.visibility = View.VISIBLE
        refreshLogs()
        if (BotService.isRunning) fetchFloatStats()
    }

    private fun collapsePanel() {
        isExpanded = false
        setFocusableWindow(false)
        panelView.visibility = View.GONE
        bubbleView.visibility = View.VISIBLE
    }

    private fun attachDragAndClick(view: View, onClick: (() -> Unit)?) {
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 6 || abs(dy) > 6) moved = true
                    params.x = initX + dx
                    params.y = initY + dy
                    runCatching { windowManager.updateViewLayout(rootContainer, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onClick?.invoke()
                    true
                }
                else -> false
            }
        }
    }

    private fun refreshRunningUi(running: Boolean) {
        tvBubbleDot.setTextColor(Color.parseColor(if (running) "#34D399" else "#F87171"))
        btnFloatStartStop.text = if (running) "Stop" else "Start"
        btnFloatStartStop.background = makeGlassBg(if (running) "#991B1B" else "#0284C7", "#44FFFFFF", 8)
    }

    private fun refreshLogs() {
        if (!isExpanded) return
        val lines = BotService.getTailListSnapshot(24)
        tvFloatLogs.text = if (lines.isEmpty()) "Waiting for logs..." else AnsiRenderer.render(lines.joinToString("\n"))
        scrollFloatLogs.post { scrollFloatLogs.fullScroll(View.FOCUS_DOWN) }
    }

    private fun fetchFloatStats() {
        if (!statsInFlight.compareAndSet(false, true)) return
        statsExec.execute {
            try {
                val conn = (URL("http://127.0.0.1:20000/api/stats").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 1000
                    readTimeout = 1200
                }
                if (conn.responseCode == 200) {
                    val j = JSONObject(conn.inputStream.bufferedReader().readText())
                    conn.disconnect()
                    var glory = j.optInt("total_glory", 0)
                    val clans = j.optJSONObject("clans")
                    if (clans != null) {
                        var cg = 0
                        val ks = clans.keys()
                        while (ks.hasNext()) {
                            val c = clans.optJSONObject(ks.next())
                            if (c != null) cg += maxOf(c.optInt("total_gained", 0), c.optInt("weekly_gained", 0))
                        }
                        if (cg > glory) glory = cg
                    }
                    val online = j.optInt("total_online", 0)
                    val total = j.optInt("total_accounts", 0)
                    val active = j.optInt("total_active_matches", 0)
                    handler.post {
                        if (isActive) {
                            tvFloatStats.text = "Glory: $glory  |  Bots: $online/$total  |  Live: $active"
                        }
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
}
