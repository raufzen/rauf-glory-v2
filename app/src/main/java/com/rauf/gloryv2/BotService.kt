package com.rauf.gloryv2

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipInputStream

class BotService : Service() {

    interface RunnerCallback {
        fun onLog(line: String)
        fun onStopped()
    }

    companion object {
        const val ACTION_START = "com.rauf.gloryv2.START"
        const val ACTION_STOP = "com.rauf.gloryv2.STOP"
        private const val CHANNEL_ID = "rauf_glory_bot"
        private const val NOTIF_ID = 1001

        @Volatile
        var isRunning: Boolean = false
            private set

        private val logBuffer = ArrayList<String>()
        private val listeners = CopyOnWriteArrayList<(String, Boolean) -> Unit>()
        private var runnerModule: PyObject? = null

        fun addListener(listener: (String, Boolean) -> Unit) {
            listeners.add(listener)
        }

        fun removeListener(listener: (String, Boolean) -> Unit) {
            listeners.remove(listener)
        }

        fun getLogsSnapshot(): String {
            synchronized(logBuffer) {
                return logBuffer.joinToString("\n")
            }
        }

        fun appendLog(line: String) {
            synchronized(logBuffer) {
                logBuffer.add(line)
                if (logBuffer.size > 400) {
                    logBuffer.removeAt(0)
                }
            }
            for (l in listeners) {
                l(line, isRunning)
            }
        }

        fun sendInput(text: String) {
            try {
                runnerModule?.callAttr("push_input", text)
            } catch (_: Exception) {
            }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var workerThread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopBot()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                startForegroundNotification()
                startBotThread()
            }
        }
        return START_STICKY
    }

    private fun startForegroundNotification() {
        val mgr = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Rauf Glory V2 Engine",
                NotificationManager.IMPORTANCE_LOW
            )
            mgr.createNotificationChannel(ch)
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, BotService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Rauf Glory V2 — Running")
            .setContentText("Bot engine active on 127.0.0.1:20000")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun extractBotAssets(dataDir: File) {
        if (!dataDir.exists()) dataDir.mkdirs()
        val preserveFiles = setOf(
            "accounts.json",
            "clan_history.json",
            "clan_state.json",
            "glory.json",
            "token_cache.json"
        )
        assets.open("bot_src.zip").use { rawIn ->
            ZipInputStream(rawIn).use { zis ->
                val buf = ByteArray(8192)
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val outFile = File(dataDir, entry.name)
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        if (entry.name in preserveFiles && outFile.exists()) {
                            zis.closeEntry()
                            continue
                        }
                        FileOutputStream(outFile).use { fos ->
                            while (true) {
                                val len = zis.read(buf)
                                if (len <= 0) break
                                fos.write(buf, 0, len)
                            }
                        }
                    }
                    zis.closeEntry()
                }
            }
        }
    }

    private fun startBotThread() {
        if (isRunning) return
        isRunning = true

        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RaufGloryV2::BotLock")
        wakeLock?.acquire(12 * 60 * 60 * 1000L)

        workerThread = Thread {
            try {
                val dataDir = File(filesDir, "bot_data")
                appendLog("[*] Extracting Rauf Glory V2 workspace...")
                extractBotAssets(dataDir)

                if (!Python.isStarted()) {
                    Python.start(AndroidPlatform(applicationContext))
                }
                val py = Python.getInstance()
                val mod = py.getModule("android_runner")
                runnerModule = mod

                val cb = object : RunnerCallback {
                    override fun onLog(line: String) {
                        appendLog(line)
                    }

                    override fun onStopped() {
                        isRunning = false
                        appendLog("[*] Engine stopped.")
                        stopSelf()
                    }
                }
                mod.callAttr("start_bot", dataDir.absolutePath, cb)
            } catch (e: Exception) {
                isRunning = false
                appendLog("[!] Fatal error: ${e.message}")
                stopSelf()
            }
        }.apply {
            name = "RaufGloryPythonThread"
            isDaemon = true
            start()
        }
    }

    private fun stopBot() {
        try {
            runnerModule?.callAttr("request_stop")
        } catch (_: Exception) {
        }
        isRunning = false
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        appendLog("[!] Stop requested.")
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
    }
}
