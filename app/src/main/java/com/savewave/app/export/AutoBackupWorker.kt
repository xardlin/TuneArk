package com.savewave.app.export

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.savewave.app.SaveWaveApp
import com.savewave.app.data.AtomicFiles
import com.savewave.app.network.DiagnosticsLog
import java.io.File
import java.util.concurrent.TimeUnit

/** Periodic background backup worker: writes local atomic JSON backup and optionally uploads to WebDAV. */
class AutoBackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? SaveWaveApp ?: return Result.success()
        val store = app.trackStore
        val cfg = store.state.value.autoBackup
        if (!cfg.enabled) return Result.success()

        val jsonText = runCatching { store.exportBackupJson() }
            .onFailure { DiagnosticsLog.record("AUTOBACKUP", "Export error: ${it.message}") }
            .getOrNull()
            ?: return if (runAttemptCount < 3) Result.retry() else Result.failure()

        val backupDir = File(app.filesDir, "backups").apply { mkdirs() }
        val localFile = File(backupDir, "tuneark_auto_latest.json")
        val localOk = runCatching { AtomicFiles.writeTextAtomic(localFile, jsonText) }
            .onFailure { DiagnosticsLog.record("AUTOBACKUP", "Local error: ${it.message}") }
            .isSuccess

        var webDavOk = true
        if (cfg.uploadToWebDav) {
            val webDav = store.state.value.webDav
            val pass = store.getWebDavPassword()
            if (webDav.baseUrl.isNotBlank() && webDav.username.isNotBlank() && pass.isNotBlank()) {
                if (!app.isNetworkAllowed()) {
                    webDavOk = false
                } else {
                    val exporter = ExportManager(app, app.httpClient)
                    webDavOk = exporter.uploadBackupJsonToWebDav(jsonText, webDav, pass)
                        .onSuccess { DiagnosticsLog.record("AUTOBACKUP", "Uploaded to WebDAV: $it") }
                        .onFailure { DiagnosticsLog.record("AUTOBACKUP", "WebDAV error: ${it.message}") }
                        .isSuccess
                }
            }
        }
        if (!localOk || !webDavOk) {
            return if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
        store.markAutoBackupDone(System.currentTimeMillis())
        return Result.success()
    }

    companion object {
        private const val UNIQUE_NAME = "tuneark_periodic_auto_backup"

        fun schedule(context: Context, enabled: Boolean, intervalDays: Int, uploadToWebDav: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(UNIQUE_NAME)
                return
            }
            val days = intervalDays.coerceIn(1, 30).toLong()
            val constraints = Constraints.Builder()
                .apply {
                    if (uploadToWebDav) setRequiredNetworkType(NetworkType.UNMETERED)
                }
                .build()
            val req = PeriodicWorkRequestBuilder<AutoBackupWorker>(days, TimeUnit.DAYS)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build()
            wm.enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}
