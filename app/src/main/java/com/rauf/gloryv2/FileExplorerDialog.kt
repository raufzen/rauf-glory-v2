package com.rauf.gloryv2

import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.os.Environment
import android.widget.EditText
import android.widget.Toast
import java.io.File

object FileExplorerDialog {

    fun show(
        context: Context,
        startDir: File,
        onNeedStoragePermission: () -> Unit,
        onLaunchedScript: () -> Unit
    ) {
        val dataDir = File(context.filesDir, "bot_data").apply { if (!exists()) mkdirs() }
        val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val sdRoot = Environment.getExternalStorageDirectory()

        if (!startDir.exists() || !startDir.canRead()) {
            if (startDir.absolutePath.startsWith("/sdcard") ||
                startDir.absolutePath.startsWith(sdRoot.absolutePath)
            ) {
                Toast.makeText(context, "Grant storage access to browse ${startDir.name}", Toast.LENGTH_SHORT).show()
                onNeedStoragePermission()
                return
            }
        }

        val rawEntries = try {
            startDir.listFiles()?.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
                ?: emptyList()
        } catch (_: SecurityException) {
            onNeedStoragePermission()
            return
        }

        val labels = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        // Quick root switches
        if (startDir.absolutePath != dataDir.absolutePath) {
            labels.add("⚡ Switch -> bot_data (Workspace)")
            actions.add { show(context, dataDir, onNeedStoragePermission, onLaunchedScript) }
        }
        if (startDir.absolutePath != dlDir.absolutePath) {
            labels.add("📥 Switch -> /sdcard/Download")
            actions.add { show(context, dlDir, onNeedStoragePermission, onLaunchedScript) }
        }
        if (startDir.absolutePath != sdRoot.absolutePath) {
            labels.add("📱 Switch -> /sdcard")
            actions.add { show(context, sdRoot, onNeedStoragePermission, onLaunchedScript) }
        }
        val parent = startDir.parentFile
        if (parent != null && parent.canRead()) {
            labels.add("⬆ .. (${parent.name.ifEmpty { "/" }})")
            actions.add { show(context, parent, onNeedStoragePermission, onLaunchedScript) }
        }

        for (f in rawEntries.take(150)) {
            if (f.name.startsWith(".") && f.name != ".v40_assets") continue
            if (f.isDirectory) {
                labels.add("📁 ${f.name}/")
                actions.add { show(context, f, onNeedStoragePermission, onLaunchedScript) }
            } else {
                val sz = formatSize(f.length())
                val icon = when {
                    f.name.endsWith(".py", true) -> "🐍"
                    f.name.endsWith(".zip", true) -> "📦"
                    f.name.endsWith(".json", true) -> "📋"
                    else -> "📄"
                }
                labels.add("$icon ${f.name}  ($sz)")
                actions.add {
                    showFileActions(context, f, startDir, onNeedStoragePermission, onLaunchedScript)
                }
            }
        }

        AlertDialog.Builder(context)
            .setTitle(startDir.absolutePath.replace(dataDir.absolutePath, "~/bot_data"))
            .setItems(labels.toTypedArray()) { _, which ->
                actions[which].invoke()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showFileActions(
        context: Context,
        file: File,
        parentDir: File,
        onNeedStoragePermission: () -> Unit,
        onLaunchedScript: () -> Unit
    ) {
        val opts = mutableListOf<String>()
        val handlers = mutableListOf<() -> Unit>()

        if (file.name.endsWith(".py", true) || file.name.endsWith(".zip", true)) {
            opts.add("▶ Auto-Import & Run")
            handlers.add {
                val safePath = file.absolutePath.replace("\"", "\\\"")
                BotService.runShellCommandAsync(context, "python \"$safePath\"")
                onLaunchedScript()
            }
        }
        if (file.name.endsWith(".zip", true)) {
            opts.add("📦 Extract Here")
            handlers.add {
                val safePath = file.absolutePath.replace("\"", "\\\"")
                BotService.runShellCommandAsync(context, "unzip \"$safePath\"")
                onLaunchedScript()
            }
        }
        if (file.length() <= 256 * 1024 && !file.name.endsWith(".zip", true)) {
            opts.add("✏ View / Edit")
            handlers.add { showTextEditor(context, file) }
        }
        opts.add("🗑 Delete")
        handlers.add {
            AlertDialog.Builder(context)
                .setTitle("Delete ${file.name}?")
                .setMessage("This action cannot be undone.")
                .setPositiveButton("Delete") { _, _ ->
                    if (file.delete()) {
                        Toast.makeText(context, "Deleted ${file.name}", Toast.LENGTH_SHORT).show()
                        show(context, parentDir, onNeedStoragePermission, onLaunchedScript)
                    } else {
                        Toast.makeText(context, "Unable to delete file", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        AlertDialog.Builder(context)
            .setTitle(file.name)
            .setItems(opts.toTypedArray()) { _, idx ->
                handlers[idx].invoke()
            }
            .setNegativeButton("Back") { _, _ ->
                show(context, parentDir, onNeedStoragePermission, onLaunchedScript)
            }
            .show()
    }

    private fun showTextEditor(context: Context, file: File) {
        val text = try {
            file.readText()
        } catch (e: Exception) {
            Toast.makeText(context, "Read error: ${e.message}", Toast.LENGTH_SHORT).show()
            return
        }
        val editor = EditText(context).apply {
            setText(text)
            typeface = Typeface.MONOSPACE
            textSize = 11.5f
            setPadding(28, 20, 28, 20)
            isSingleLine = false
            maxLines = 22
        }
        AlertDialog.Builder(context)
            .setTitle("Edit ${file.name}")
            .setView(editor)
            .setPositiveButton("Save") { _, _ ->
                try {
                    file.writeText(editor.text.toString())
                    Toast.makeText(context, "Saved ${file.name}", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(context, "Save failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun formatSize(bytes: Long): String {
        return when {
            bytes < 1024 -> "${bytes}B"
            bytes < 1024 * 1024 -> "${bytes / 1024}KB"
            else -> String.format("%.1fMB", bytes / (1024.0 * 1024.0))
        }
    }
}
