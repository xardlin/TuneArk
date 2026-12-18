package com.savewave.app.media

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.savewave.app.SaveWaveApp
import com.savewave.app.network.DiagnosticsLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Low-priority background worker that enriches already-downloaded offline tracks
 * (e.g. after fastBatchMode 800-track downloads) with missing cover art and LRC lyrics.
 */
class ArtworkLyricsEnrichWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as SaveWaveApp
        val store = app.trackStore
        if (!app.isNetworkAllowed()) return Result.success()
        val playlistId = inputData.getString(KEY_PLAYLIST_ID)
        val attemptPrefs = applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val nowMs = System.currentTimeMillis()
        val cutoffMs = nowMs - RETRY_COOLDOWN_MS

        val candidates = store.state.value.tracks
            .asSequence()
            .filter { t ->
                (playlistId == null || t.playlistId == playlistId) &&
                    t.isPlayableOffline &&
                    !t.localPath.isNullOrBlank() &&
                    store.isAppOwnedAudioPath(t.localPath) &&
                    attemptPrefs.getLong(t.id, 0L) < cutoffMs
            }
            .mapNotNull { t ->
                val file = File(t.localPath ?: return@mapNotNull null)
                if (!file.isFile) return@mapNotNull null
                val hasEmbeddedLyrics = !AudioTagWriter.readEmbeddedLyrics(file).isNullOrBlank()
                val needsCover = t.coverUrl.isNullOrBlank()
                if (hasEmbeddedLyrics && !needsCover) null else Triple(t, file, Pair(needsCover, hasEmbeddedLyrics))
            }
            .take(MAX_PER_RUN)
            .toList()

        if (candidates.isEmpty()) return Result.success()

        val sem = Semaphore(3)
        val enriched = AtomicInteger(0)
        val attemptedIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        try {
            coroutineScope {
                candidates.map { (track, file, flags) ->
                    val (needsCover, hasEmbeddedLyrics) = flags
                    async {
                        sem.withPermit {
                            ensureActive()
                            if (isStopped) return@withPermit
                            if (!file.isFile) return@withPermit
                            val ext = track.localExt ?: file.extension.lowercase()

                            try {
                                if (needsCover) {
                                    val fallbackUrl = app.artworkLyricsRepo.findCoverFallbackUrl(track.artist, track.title)
                                    if (!fallbackUrl.isNullOrBlank()) {
                                        store.updateTrackIfPresent(track.id) { cur ->
                                            if (cur.coverUrl.isNullOrBlank()) cur.copy(coverUrl = fallbackUrl) else cur
                                        }
                                        val bmp = app.artworkLyricsRepo.loadCoverBitmap(fallbackUrl, maxPx = 500)
                                        if (bmp != null && !bmp.isRecycled) {
                                            val baos = java.io.ByteArrayOutputStream()
                                            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, baos)
                                            AudioTagWriter.writeCoverBytesIfSupported(file, ext, baos.toByteArray())
                                        }
                                    }
                                }
                                if (!hasEmbeddedLyrics) {
                                    val lyr = app.artworkLyricsRepo.getOrFetchLyrics(track)
                                    val lyrText = lyr?.syncedLyrics ?: lyr?.plainLyrics
                                    if (!lyrText.isNullOrBlank()) {
                                        AudioTagWriter.writeLyricsIfSupported(file, ext, lyrText)
                                    }
                                }
                                attemptedIds.add(track.id)
                                enriched.incrementAndGet()
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (t: Throwable) {
                                DiagnosticsLog.record("ENRICH", "${track.artist} - ${track.title}: ${t.message ?: t.javaClass.simpleName}")
                            }
                        }
                    }
                }.awaitAll()
            }
        } finally {
            if (attemptedIds.isNotEmpty()) {
                val ed = attemptPrefs.edit()
                val doneMs = System.currentTimeMillis()
                attemptedIds.forEach { ed.putLong(it, doneMs) }
                ed.apply()
            }
        }
        DiagnosticsLog.record("ENRICH", "Докачано обложек/текстов для треков: ${enriched.get()}")
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "tuneark_enrich_artwork_lyrics"
        private const val PREFS_NAME = "tuneark_enrich_attempted"
        private const val KEY_PLAYLIST_ID = "playlist_id"
        private const val MAX_PER_RUN = 150
        private const val RETRY_COOLDOWN_MS = 7L * 24L * 3600L * 1000L

        fun enqueue(context: Context, playlistId: String? = null, wifiOnly: Boolean = false) {
            val data = Data.Builder().putString(KEY_PLAYLIST_ID, playlistId).build()
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val req = OneTimeWorkRequestBuilder<ArtworkLyricsEnrichWorker>()
                .setInputData(data)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, req)
        }
    }
}
