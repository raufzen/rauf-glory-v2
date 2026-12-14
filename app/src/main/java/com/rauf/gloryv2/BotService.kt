package com.rauf.gloryv2

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.ArrayDeque
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream

class BotService : Service() {

    interface RunnerCallback {
        fun onLog(line: String)
        fun onStopped()
        fun onClear()
        fun onRequestStorage()
        fun onLaunchScript(relScriptPath: String, argsJson: String)
    }

    open class BaseCallback : RunnerCallback {
        override fun onLog(line: String) = appendLog(line)
        override fun onStopped() {}
        override fun onClear() = clearLogs()
        override fun onRequestStorage() = notifyStorageRequest()
        override fun onLaunchScript(relScriptPath: String, argsJson: String) {}
    }

    companion object {
        const val ACTION_START = "com.rauf.gloryv2.START"
        const val ACTION_STOP = "com.rauf.gloryv2.STOP"
        const val ACTION_RESTART = "com.rauf.gloryv2.RESTART"
        const val PREFS_NAME = "rauf_glory_prefs"
        const val KEY_ENTRY_SCRIPT = "entry_script"
        const val BUILTIN_RAM_ENTRY = "__builtin__"
        const val KEY_ENGINE_VERSION = "engine_version"
        const val ENGINE_V1 = "v1"
        const val ENGINE_V2 = "v2"
        private const val CHANNEL_ID = "rauf_glory_bot"
        private const val NOTIF_ID = 1001
        private const val MAX_LOG_LINES = 250

        private val MASKED_SEED = byteArrayOf(
            0xF5.toByte(), 0xE6.toByte(), 0xF2.toByte(), 0xE1.toByte(),
            0xF8.toByte(), 0xE0.toByte(), 0xEB.toByte(), 0xE8.toByte(),
            0xF5.toByte(), 0xFE.toByte(), 0xF8.toByte(), 0xF7.toByte(),
            0xF5.toByte(), 0xE8.toByte(), 0xF8.toByte(), 0x95.toByte(),
            0x97.toByte(), 0x95.toByte(), 0x91.toByte(), 0xF8.toByte(),
            0xF5.toByte(), 0xE6.toByte(), 0xEA.toByte(), 0xF8.toByte(),
            0xEC.toByte(), 0xE2.toByte(), 0xFE.toByte(), 0x86.toByte(),
            0xE7.toByte(), 0x84.toByte(), 0x9E.toByte(), 0x9E.toByte()
        )

        private val LEGACY_BUILTIN_PY = setOf(
            "app.py", "auto_deps.py", "br_engine.py", "guest_generator.py",
            "homor_rudp.py", "message_ids.py", "StartMatch_pb2.py",
            "data_pb2.py", "infoClan_pb2.py", "reqClan_pb2.py", "thunderFF_pb2.py"
        )

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var userStoppedExplicitly: Boolean = false

        @Volatile
        var pendingScriptArgsJson: String = "[]"

        private val logBuffer = ArrayDeque<String>(MAX_LOG_LINES + 8)
        private val logVersion = AtomicLong(0L)
        private val logListeners = CopyOnWriteArrayList<() -> Unit>()
        private val stateListeners = CopyOnWriteArrayList<(Boolean) -> Unit>()
        private val storageListeners = CopyOnWriteArrayList<() -> Unit>()

        // Offload Chaquopy JNI & Shell execution off the Main UI thread
        private val jniExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "RaufJniBridge").apply { isDaemon = true }
        }
        private val shellExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "RaufShellRunner").apply { isDaemon = true }
        }

        @Volatile
        private var runnerModule: PyObject? = null

        @Volatile
        private var activeWorkerRef: Thread? = null

        fun addLogListener(listener: () -> Unit) {
            logListeners.add(listener)
        }

        fun removeLogListener(listener: () -> Unit) {
            logListeners.remove(listener)
        }

        fun addStateListener(listener: (Boolean) -> Unit) {
            stateListeners.add(listener)
        }

        fun removeStateListener(listener: (Boolean) -> Unit) {
            stateListeners.remove(listener)
        }

        fun addStorageListener(listener: () -> Unit) {
            storageListeners.add(listener)
        }

        fun removeStorageListener(listener: () -> Unit) {
            storageListeners.remove(listener)
        }

        private fun notifyState(running: Boolean) {
            isRunning = running
            for (l in stateListeners) {
                l(running)
            }
        }

        private fun notifyStorageRequest() {
            for (l in storageListeners) {
                l()
            }
        }

        fun getLogVersion(): Long = logVersion.get()

        fun getLogsSnapshot(): String {
            synchronized(logBuffer) {
                return logBuffer.joinToString("\n")
            }
        }

        fun getLogsListSnapshot(): List<String> {
            synchronized(logBuffer) {
                return ArrayList(logBuffer)
            }
        }

        fun getTailListSnapshot(maxLines: Int = 10): List<String> {
            synchronized(logBuffer) {
                val sz = logBuffer.size
                if (sz == 0) return emptyList()
                val skip = (sz - maxLines).coerceAtLeast(0)
                val out = ArrayList<String>(minOf(sz, maxLines))
                var idx = 0
                for (line in logBuffer) {
                    if (idx++ >= skip) out.add(line)
                }
                return out
            }
        }

        fun clearLogs() {
            synchronized(logBuffer) {
                logBuffer.clear()
                logVersion.incrementAndGet()
            }
            for (l in logListeners) {
                l()
            }
        }

        fun appendLog(line: String) {
            synchronized(logBuffer) {
                logBuffer.addLast(line)
                while (logBuffer.size > MAX_LOG_LINES) {
                    logBuffer.removeFirst()
                }
                logVersion.incrementAndGet()
            }
            for (l in logListeners) {
                l()
            }
        }

        fun sendInput(text: String) {
            jniExecutor.execute {
                try {
                    runnerModule?.callAttr("push_input", text)
                } catch (_: Exception) {
                }
            }
        }

        fun getEngineVersion(context: Context): String {
            return context.getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getString(KEY_ENGINE_VERSION, ENGINE_V1) ?: ENGINE_V1
        }

        fun setEngineVersion(context: Context, ver: String) {
            val clean = if (ver == ENGINE_V2) ENGINE_V2 else ENGINE_V1
            context.getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit().putString(KEY_ENGINE_VERSION, clean).apply()
        }

        fun getEntryScript(context: Context): String {
            val saved = context.getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getString(KEY_ENTRY_SCRIPT, BUILTIN_RAM_ENTRY) ?: BUILTIN_RAM_ENTRY
            return if (saved == "app.py" && !File(context.filesDir, "bot_data/app.py").exists()) {
                BUILTIN_RAM_ENTRY
            } else {
                saved
            }
        }

        fun setEntryScript(context: Context, script: String) {
            context.getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit().putString(KEY_ENTRY_SCRIPT, script).apply()
        }

        fun restartWithScript(context: Context, relScript: String, argsJson: String = "[]") {
            val appCtx = context.applicationContext
            setEntryScript(appCtx, relScript)
            pendingScriptArgsJson = argsJson
            userStoppedExplicitly = false
            jniExecutor.execute {
                try {
                    runnerModule?.callAttr("request_stop")
                } catch (_: Exception) {
                }
            }
            val intent = Intent(appCtx, BotService::class.java).setAction(ACTION_RESTART)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appCtx.startForegroundService(intent)
            } else {
                appCtx.startService(intent)
            }
        }

        fun runShellCommandAsync(context: Context, cmdText: String) {
            val appCtx = context.applicationContext
            shellExecutor.execute {
                try {
                    if (!Python.isStarted()) {
                        Python.start(AndroidPlatform(appCtx))
                    }
                    val py = Python.getInstance()
                    val mod = py.getModule("android_runner")
                    runnerModule = mod
                    val dataDir = File(appCtx.filesDir, "bot_data")
                    if (!dataDir.exists()) dataDir.mkdirs()

                    val cb = object : BaseCallback() {
                        override fun onLaunchScript(relScriptPath: String, argsJson: String) {
                            restartWithScript(appCtx, relScriptPath, argsJson)
                        }
                    }
                    mod.callAttr("run_shell_command", cmdText, dataDir.absolutePath, cb)
                } catch (e: Exception) {
                    appendLog("\u001B[91m[!] Shell error: ${e.message}\u001B[0m")
                }
            }
        }

        fun getRuntimeModulesJson(context: Context): String? {
            return try {
                if (!Python.isStarted()) {
                    Python.start(AndroidPlatform(context.applicationContext))
                }
                val py = Python.getInstance()
                val mod = py.getModule("android_runner")
                mod.callAttr("get_runtime_modules").toString()
            } catch (_: Exception) {
                null
            }
        }

        fun installPackagesAsync(context: Context, specsText: String, onDone: () -> Unit = {}) {
            shellExecutor.execute {
                try {
                    if (!Python.isStarted()) {
                        Python.start(AndroidPlatform(context.applicationContext))
                    }
                    val py = Python.getInstance()
                    val mod = py.getModule("android_runner")
                    val dataDir = File(context.filesDir, "bot_data")
                    if (!dataDir.exists()) dataDir.mkdirs()
                    mod.callAttr("install_packages", specsText, dataDir.absolutePath, BaseCallback())
                } catch (e: Exception) {
                    appendLog("\u001B[91m[!] Package install error: ${e.message}\u001B[0m")
                } finally {
                    onDone()
                }
            }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var workerThread: Thread? = null
    private val activeGeneration = AtomicLong(0L)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                userStoppedExplicitly = true
                stopBot()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                userStoppedExplicitly = false
                notifyState(false)
                startForegroundNotification()
                startBotThread(forceNew = true)
            }
            ACTION_START, null -> {
                userStoppedExplicitly = false
                startForegroundNotification()
                startBotThread(forceNew = false)
            }
        }
        return START_STICKY
    }

    private fun startForegroundNotification() {
        val mgr = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Rauf Glory Pro Engine",
                NotificationManager.IMPORTANCE_LOW
            )
            mgr.createNotificationChannel(ch)
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, BotService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("RAUF GLORY PRO — Active")
            .setContentText("Running in background • 127.0.0.1:20000")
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

    private fun extractRuntimeAssets(
        dataDir: File,
        assetZipName: String = "bot_assets.zip",
        forceOverwrite: Boolean = false
    ) {
        if (!dataDir.exists()) dataDir.mkdirs()

        val cleanMarker = File(dataDir, ".v40_ram_clean")
        if (!cleanMarker.exists()) {
            for (name in LEGACY_BUILTIN_PY) {
                File(dataDir, name).delete()
            }
            File(dataDir, "__pycache__").deleteRecursively()
            cleanMarker.writeText("ok")
        }

        val assetsMarker = File(dataDir, ".v52_assets_$assetZipName")
        if (assetsMarker.exists() && !forceOverwrite) return

        val preserveFiles = setOf(
            "accounts.json",
            "clan_history.json",
            "clan_state.json",
            "glory.json",
            "token_cache.json"
        )
        assets.open(assetZipName).use { rawIn ->
            ZipInputStream(BufferedInputStream(rawIn, 65536)).use { zis ->
                val buf = ByteArray(32768)
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val outFile = File(dataDir, entry.name)
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        if (!forceOverwrite && entry.name in preserveFiles && outFile.exists()) {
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
        assetsMarker.writeText("ok")
    }

    private fun deriveSeedBytes(): ByteArray {
        val out = ByteArray(MASKED_SEED.size)
        val mask = 0xA7
        for (i in MASKED_SEED.indices) {
            out[i] = (MASKED_SEED[i].toInt() xor mask).toByte()
        }
        return out
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        try {
            val pm = getSystemService(PowerManager::class.java)
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RaufGloryPro::EngineLock")
            }
            if (wakeLock?.isHeld != true) wakeLock?.acquire(24 * 60 * 60 * 1000L)

            val wm = applicationContext.getSystemService(WifiManager::class.java)
            if (wifiLock == null) {
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "RaufGloryPro::WifiLock")
            }
            if (wifiLock?.isHeld != true) wifiLock?.acquire()
        } catch (_: Exception) {
        }
    }

    private fun releaseLocks() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
            wifiLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
    }

    private fun startBotThread(forceNew: Boolean = false) {
        if (!forceNew && isRunning) return
        val myGen = activeGeneration.incrementAndGet()
        notifyState(true)
        acquireLocks()

        val prevWorker = activeWorkerRef
        val argsToUse = pendingScriptArgsJson
        pendingScriptArgsJson = "[]"

        val t = Thread {
            try {
                if (prevWorker != null && prevWorker.isAlive) {
                    try {
                        runnerModule?.callAttr("request_stop")
                    } catch (_: Exception) {
                    }
                    try {
                        prevWorker.join(3500)
                    } catch (_: Exception) {
                    }
                }
                val engineVer = getEngineVersion(applicationContext)
                val isV2 = (engineVer == ENGINE_V2)
                val dataDir = if (isV2) File(filesDir, "bot_data/tom_v2") else File(filesDir, "bot_data")
                val assetsZip = if (isV2) "tom_assets.zip" else "bot_assets.zip"
                val rgxName = if (isV2) "tom_core.rgx" else "bot_core.rgx"
                val label = if (isV2) "V2 (Guild Web)" else "V1 (BR Rank Pro)"

                appendLog("\u001B[38;5;45m[*] Preparing Rauf Glory Pro [$label]...\u001B[0m")
                extractRuntimeAssets(dataDir, assetsZip)

                if (!Python.isStarted()) {
                    Python.start(AndroidPlatform(applicationContext))
                }
                val py = Python.getInstance()
                val mod = py.getModule("android_runner")
                runnerModule = mod

                val entryScript = getEntryScript(applicationContext)
                val cb = object : BaseCallback() {
                    override fun onStopped() {
                        if (activeGeneration.get() == myGen) {
                            notifyState(false)
                            releaseLocks()
                            appendLog("\u001B[93m[*] Engine stopped.\u001B[0m")
                            stopSelf()
                        }
                    }

                    override fun onLaunchScript(relScriptPath: String, argsJson: String) {
                        restartWithScript(applicationContext, relScriptPath, argsJson)
                    }
                }

                if (entryScript == BUILTIN_RAM_ENTRY) {
                    val rgxBytes = assets.open(rgxName).use { it.readBytes() }
                    val seedBytes = deriveSeedBytes()
                    mod.callAttr("start_ram_bot", rgxBytes, seedBytes, dataDir.absolutePath, cb)
                } else {
                    mod.callAttr("start_bot", dataDir.absolutePath, entryScript, argsToUse, cb)
                }
            } catch (e: Exception) {
                if (activeGeneration.get() == myGen) {
                    notifyState(false)
                    releaseLocks()
                    appendLog("\u001B[91m[!] Fatal error: ${e.message}\u001B[0m")
                    stopSelf()
                }
            }
        }.apply {
            name = "RaufGloryProThread"
            isDaemon = true
            start()
        }
        workerThread = t
        activeWorkerRef = t
    }

    private fun stopBot() {
        activeGeneration.incrementAndGet()
        notifyState(false)
        releaseLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        appendLog("\u001B[93m[!] Stop requested.\u001B[0m")
        jniExecutor.execute {
            try {
                runnerModule?.callAttr("request_stop")
            } catch (_: Exception) {
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        notifyState(false)
        releaseLocks()
    }
}
