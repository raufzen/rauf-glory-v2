package com.rauf.gloryv2

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

object UpdateChecker {
    private const val CONFIG_URL =
        "https://raw.githubusercontent.com/raufzen/rauf-glory-v2/main/app_config.json"

    fun check(activity: Activity, manual: Boolean = false) {
        Thread {
            try {
                val conn = (URL("$CONFIG_URL?t=${System.currentTimeMillis()}").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                if (conn.responseCode != 200) {
                    if (manual) activity.runOnUiThread {
                        Toast.makeText(activity, "Unable to reach update server.", Toast.LENGTH_SHORT).show()
                    }
                    return@Thread
                }
                val body = conn.inputStream.bufferedReader().readText()
                conn.disconnect()

                val json = JSONObject(body)
                val remoteCode = json.optInt("update_version_code", 0)
                val remoteName = json.optString("update_version_name", "New Version")
                val apkUrl = json.optString("update_apk_url", "").trim()
                val force = json.optBoolean("force_update", false)
                val changelog = json.optString("update_changelog", "Bug fixes and improvements.")

                val pInfo = activity.packageManager.getPackageInfo(activity.packageName, 0)
                val currentCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pInfo.longVersionCode.toInt()
                } else {
                    @Suppress("DEPRECATION")
                    pInfo.versionCode
                }

                if (remoteCode > currentCode && apkUrl.startsWith("http")) {
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        showGlassUpdateDialog(activity, remoteName, changelog, apkUrl, force)
                    }
                } else if (manual) {
                    activity.runOnUiThread {
                        Toast.makeText(activity, "You're on the latest version (v${pInfo.versionName})!", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                if (manual) activity.runOnUiThread {
                    Toast.makeText(activity, "Update check failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun showGlassUpdateDialog(
        activity: Activity,
        remoteName: String,
        changelog: String,
        apkUrl: String,
        force: Boolean
    ) {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.dialog_update_glass)
        dialog.setCancelable(!force)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val width = (activity.resources.displayMetrics.widthPixels * 0.90).toInt()
            setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        val tvBadge = dialog.findViewById<TextView>(R.id.tvUpdateBadge)
        val tvVersion = dialog.findViewById<TextView>(R.id.tvUpdateVersion)
        val tvTitle = dialog.findViewById<TextView>(R.id.tvUpdateTitle)
        val tvSubtitle = dialog.findViewById<TextView>(R.id.tvUpdateSubtitle)
        val tvChangelog = dialog.findViewById<TextView>(R.id.tvUpdateChangelog)
        val layoutProgress = dialog.findViewById<LinearLayout>(R.id.layoutDownloadProgress)
        val tvDownloadLabel = dialog.findViewById<TextView>(R.id.tvDownloadLabel)
        val tvDownloadPct = dialog.findViewById<TextView>(R.id.tvDownloadPct)
        val pbDownload = dialog.findViewById<ProgressBar>(R.id.pbUpdateDownload)
        val layoutButtons = dialog.findViewById<LinearLayout>(R.id.layoutUpdateButtons)
        val btnLater = dialog.findViewById<Button>(R.id.btnUpdateLater)
        val btnUpdateNow = dialog.findViewById<Button>(R.id.btnUpdateNow)

        tvBadge.text = if (force) "REQUIRED UPDATE" else "UPDATE AVAILABLE"
        tvVersion.text = "v$remoteName"
        tvTitle.text = if (force) "Update Required" else "New Update Ready"
        tvSubtitle.text = "RAUF BR RANK GLORY v$remoteName is ready to install"
        tvChangelog.text = changelog

        if (force) {
            btnLater.visibility = View.GONE
        } else {
            btnLater.setOnClickListener { dialog.dismiss() }
        }

        btnUpdateNow.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !activity.packageManager.canRequestPackageInstalls()
            ) {
                Toast.makeText(
                    activity,
                    "Allow 'Install unknown apps' for RAUF BR RANK GLORY, then retry.",
                    Toast.LENGTH_LONG
                ).show()
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${activity.packageName}")
                )
                activity.startActivity(intent)
                return@setOnClickListener
            }

            dialog.setCancelable(false)
            layoutProgress.visibility = View.VISIBLE
            layoutButtons.visibility = View.GONE
            tvDownloadLabel.text = "Downloading v$remoteName..."
            tvDownloadPct.text = "0%"
            pbDownload.progress = 0

            downloadAndInstall(
                activity = activity,
                apkUrl = apkUrl,
                onProgress = { pct ->
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        pbDownload.progress = pct
                        tvDownloadPct.text = "$pct%"
                    }
                },
                onDone = {
                    if (dialog.isShowing) dialog.dismiss()
                },
                onError = { msg ->
                    tvDownloadLabel.text = "Download failed: $msg"
                    tvDownloadPct.text = "!"
                    layoutButtons.visibility = View.VISIBLE
                    btnLater.visibility = View.VISIBLE
                    btnLater.text = "Close"
                    btnUpdateNow.text = "Retry"
                    if (!force) dialog.setCancelable(true)
                }
            )
        }

        dialog.show()
    }

    private fun downloadAndInstall(
        activity: Activity,
        apkUrl: String,
        onProgress: (Int) -> Unit,
        onDone: () -> Unit,
        onError: (String) -> Unit
    ) {
        Thread {
            try {
                val outFile = File(activity.cacheDir, "rauf_glory_update.apk")
                val conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15000
                    readTimeout = 30000
                }
                val total = conn.contentLength
                conn.inputStream.use { input ->
                    FileOutputStream(outFile).use { output ->
                        val buf = ByteArray(32768)
                        var downloaded = 0L
                        var lastPct = -1
                        while (true) {
                            val read = input.read(buf)
                            if (read == -1) break
                            output.write(buf, 0, read)
                            downloaded += read
                            if (total > 0) {
                                val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    activity.runOnUiThread { onProgress(pct) }
                                }
                            }
                        }
                    }
                }
                conn.disconnect()

                activity.runOnUiThread {
                    onDone()
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    val uri = FileProvider.getUriForFile(
                        activity,
                        "${activity.packageName}.fileprovider",
                        outFile
                    )
                    val installIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    activity.startActivity(installIntent)
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    onError(e.message ?: "Unknown error")
                }
            }
        }.start()
    }
}
