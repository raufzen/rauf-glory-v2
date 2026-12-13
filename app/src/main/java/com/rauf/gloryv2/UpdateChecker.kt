package com.rauf.gloryv2

import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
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
                        val builder = AlertDialog.Builder(activity)
                            .setTitle(if (force) "Update Required (v$remoteName)" else "Update Available (v$remoteName)")
                            .setMessage(changelog)
                            .setCancelable(!force)
                            .setPositiveButton("Update Now") { _, _ ->
                                downloadAndInstall(activity, apkUrl)
                            }
                        if (!force) {
                            builder.setNegativeButton("Later", null)
                        }
                        builder.show()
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

    @Suppress("DEPRECATION")
    private fun downloadAndInstall(activity: Activity, apkUrl: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            Toast.makeText(activity, "Allow 'Install unknown apps' for Rauf Glory Pro, then retry.", Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}")
            )
            activity.startActivity(intent)
            return
        }

        val progress = ProgressDialog(activity).apply {
            setTitle("Downloading Update")
            setMessage("Fetching Rauf Glory Pro from GitHub...")
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            max = 100
            setCancelable(false)
            show()
        }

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
                                val pct = ((downloaded * 100) / total).toInt()
                                if (pct != lastPct) {
                                    lastPct = pct
                                    activity.runOnUiThread {
                                        if (!activity.isFinishing && !activity.isDestroyed) {
                                            progress.progress = pct
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                conn.disconnect()

                activity.runOnUiThread {
                    if (progress.isShowing) progress.dismiss()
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
                    progress.dismiss()
                    AlertDialog.Builder(activity)
                        .setTitle("Download Failed")
                        .setMessage(e.message ?: "Unknown error")
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }.start()
    }
}
