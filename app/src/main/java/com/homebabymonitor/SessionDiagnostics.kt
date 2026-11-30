package com.homebabymonitor

import android.content.Context
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import androidx.core.content.edit
import com.homebabymonitor.core.SessionEvent
import com.homebabymonitor.core.SessionJournal

/** Local bounded technical history. The active marker is committed at lifecycle boundaries. */
internal object SessionDiagnostics {
    private fun store(context: Context) =
        context.getSharedPreferences("session-diagnostics", Context.MODE_PRIVATE)

    private fun load(context: Context) =
        SessionJournal.restore(store(context).getString("journal", "").orEmpty())

    @Synchronized fun start(context: Context, event: SessionEvent) {
        val journal = load(context)
        journal.interrupted(System.currentTimeMillis())
        journal.start(event, System.currentTimeMillis())
        store(context).edit(commit = true) { putString("journal", journal.encode()) }
    }

    @Synchronized fun record(context: Context, event: SessionEvent) {
        val journal = load(context)
        if (!journal.active) return
        val before = journal.encode()
        journal.record(event, System.currentTimeMillis())
        val after = journal.encode()
        if (before != after) store(context).edit { putString("journal", after) }
    }

    @Synchronized fun stop(context: Context) {
        val journal = load(context)
        journal.stop(System.currentTimeMillis())
        store(context).edit(commit = true) { putString("journal", journal.encode()) }
    }

    @Synchronized fun recoverInterrupted(context: Context): Boolean {
        val journal = load(context)
        if (!journal.interrupted(System.currentTimeMillis())) return false
        store(context).edit(commit = true) { putString("journal", journal.encode()) }
        return true
    }

    @Synchronized fun report(context: Context): String = buildString {
        val journal = load(context)
        @Suppress("DEPRECATION")
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        appendLine("HomeBabyMonitor $version session diagnostics")
        appendLine("Android API: ${android.os.Build.VERSION.SDK_INT}")
        appendLine("Session active: ${journal.active}")
        val state = MonitorBus.state.value
        appendLine("Role: ${state.role?.name ?: "NONE"}")
        appendLine("Audio only: ${state.audioOnly}")
        appendLine("Connected: ${state.connected}")
        appendLine("Audio status: ${state.audioStatus.name}")
        appendLine("Camera microphone enabled: ${state.cameraMicEnabled}")
        appendLine("Speaker enabled: ${state.speakerEnabled}")
        appendLine("Requested quality: ${com.homebabymonitor.core.VideoQuality.fromWire(state.videoQuality)?.name ?: "UNKNOWN"}")
        appendLine("Active quality: ${com.homebabymonitor.core.VideoQuality.fromWire(state.actualVideoQuality)?.name ?: "UNKNOWN"}")
        appendLine("Codec: ${state.negotiatedCodec.takeIf { it in setOf("H264","H265","VP8","VP9","AV1") } ?: "UNKNOWN"}")
        appendLine("Events (UTC epoch ms):")
        for (entry in journal.entries()) appendLine("${entry.timestamp} ${entry.event.name}")
    }

    @Synchronized fun prepareReport(context: Context): Uri {
        val folder = File(context.cacheDir, "diagnostics")
        check(folder.isDirectory || folder.mkdirs())
        val file = File(folder, "HomeBabyMonitor-diagnostics.txt")
        file.writeText(report(context), Charsets.UTF_8)
        return FileProvider.getUriForFile(context, "${context.packageName}.diagnostics", file)
    }

    fun shareReport(context: Context, uri: Uri) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(context.contentResolver, "Диагностика сеанса", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Экспорт диагностики"))
    }
}
