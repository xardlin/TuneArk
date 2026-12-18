package com.savewave.app.sync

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
import com.savewave.app.model.CloudAccountConfig
import com.savewave.app.network.DiagnosticsLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Periodic WorkManager worker for zero-knowledge E2EE cloud library sync.
 * Shares [SaveWaveApp.cloudSyncMutex] with foreground sync to serialize TrackStore & If-Match state.
 */
class CloudSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? SaveWaveApp ?: return Result.success()
        val store = app.trackStore
        val cfg = store.state.value.cloudAccount
        val vaultKeyB64 = store.getCloudVaultKeyB64()
        if (!cfg.enabled || cfg.vaultId.isBlank() || vaultKeyB64.isBlank()) {
            return Result.success()
        }
        if (!app.isNetworkAllowed()) return Result.success()

        return try {
            app.cloudSyncMutex.withLock {
                val curCfg = store.state.value.cloudAccount
                val curVaultKey = store.getCloudVaultKeyB64()
                if (!curCfg.enabled || curCfg.vaultId.isBlank() || curVaultKey.isBlank()) {
                    return@withLock Result.success()
                }
                val audioFiles = withContext(Dispatchers.IO) {
                    store.audioDir.listFiles()?.filter { it.isFile }.orEmpty()
                }
                val client = CloudSyncClient(app.httpClient)
                val syncRes = client.syncNow(
                    localState = store.state.value,
                    config = curCfg,
                    authToken = store.getCloudAuthToken(),
                    vaultKeyB64 = curVaultKey,
                    webDavPassword = store.getWebDavPassword(),
                    matchLocalFile = { b ->
                        audioFiles.firstOrNull { it.nameWithoutExtension.contains(b.id) }?.let { f ->
                            LocalAudioFileMatch(f.absolutePath, f.extension.lowercase())
                        }
                    }
                )
                syncRes.fold(
                    onSuccess = { out ->
                        withContext(Dispatchers.IO) { store.applyCloudSyncedState(out.mergedState, out.updatedConfig) }
                        DiagnosticsLog.record("CLOUD_SYNC", "Background sync rev=${out.revision} +${out.syncResult.added}")
                        Result.success()
                    },
                    onFailure = { err ->
                        DiagnosticsLog.record("CLOUD_SYNC", "Background sync failed: ${err.message}")
                        if (runAttemptCount < 2) Result.retry() else Result.success()
                    }
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DiagnosticsLog.record("CLOUD_SYNC", "Worker error: ${t.message}")
            if (runAttemptCount < 2) Result.retry() else Result.success()
        }
    }

    companion object {
        private const val UNIQUE_NAME = "tuneark_periodic_cloud_sync"

        fun schedule(context: Context, config: CloudAccountConfig, hasVaultKey: Boolean) {
            runCatching {
                val wm = WorkManager.getInstance(context.applicationContext)
                if (!config.enabled || config.vaultId.isBlank() || !hasVaultKey) {
                    wm.cancelUniqueWork(UNIQUE_NAME)
                    return
                }
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(if (config.autoSyncOnWifi) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .build()
                val req = PeriodicWorkRequestBuilder<CloudSyncWorker>(6L, TimeUnit.HOURS, 30L, TimeUnit.MINUTES)
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                    .build()
                wm.enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
            }
        }
    }
}
