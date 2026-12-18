package com.savewave.app.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.savewave.app.SaveWaveApp
import com.savewave.app.healer.HealWorker
import com.savewave.app.importer.LinkResolver
import com.savewave.app.importer.MultiPlatformImporter
import com.savewave.app.importer.ResolvedLink
import com.savewave.app.importer.VkPlaylistImporter
import com.savewave.app.importer.YandexMusicImporter
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.network.DiagnosticsLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * Periodic / on-demand playlist sync worker for Yandex Music, VK, and Multi-Platform playlists.
 * Appends only newly added tracks idempotently (never deletes existing tracks on transient errors),
 * and optionally queues new tracks for Wi-Fi-only offline download.
 */
class PlaylistAutoSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as SaveWaveApp
        val store = app.trackStore
        val state = store.state.value
        val cfg = state.playlistAutoSync
        val isManual = inputData.getBoolean(KEY_MANUAL_TRIGGER, false)
        if (!isManual && !cfg.enabled) return Result.success()
        if (!app.isNetworkAllowed()) return Result.success()

        val ymImporter = YandexMusicImporter(app.httpClient)
        val vkImporter = VkPlaylistImporter(app.httpClient)
        val multiImporter = MultiPlatformImporter(app.httpClient)

        val ymToken = store.getYmToken()
        val vkToken = store.getVkWebToken()
        val vkClientId = store.getVkClientId()
        val vkCookie = store.getVkCookieHeader()
        val vkHasAuth = (vkToken.isNotBlank() && vkClientId.isNotBlank()) || vkCookie.isNotBlank()
        val syncablePlaylists = state.playlists.filter { pl ->
            pl.sourcePlatform != SourcePlatform.LOCAL_FILE &&
                pl.sourcePlatform != SourcePlatform.MANUAL &&
                pl.sourcePlatform != SourcePlatform.M3U &&
                pl.sourcePlatform != SourcePlatform.CUE &&
                when (pl.sourcePlatform) {
                    SourcePlatform.VK ->
                        (isVkPersonalAudioSource(pl.sourceUrl) && vkHasAuth) ||
                            (!isVkPersonalAudioSource(pl.sourceUrl) && pl.sourceUrl.startsWith("http", ignoreCase = true))
                    SourcePlatform.YANDEX_MUSIC -> pl.sourceUrl.isNotBlank() || ymToken.isNotBlank()
                    else -> pl.sourceUrl.isNotBlank()
                }
        }
        if (syncablePlaylists.isEmpty()) {
            store.markPlaylistAutoSyncDone(System.currentTimeMillis())
            return Result.success()
        }

        val newlyAddedIds = mutableListOf<String>()
        var totalAdded = 0
        var syncedPlaylists = 0

        for (pl in syncablePlaylists) {
            coroutineContext.ensureActive()
            if (isStopped) break
            val beforeIds = store.state.value.tracks
                .asSequence()
                .filter { it.playlistId == pl.id }
                .mapTo(HashSet()) { it.id }

            val fetched: Pair<PlaylistEntry, List<TrackItem>>? = try {
                when (pl.sourcePlatform) {
                    SourcePlatform.YANDEX_MUSIC -> {
                        val target = pl.sourceUrl.ifBlank { "likes" }
                        ymImporter.importFromUrlOrLikes(target, ymToken).getOrNull()
                    }
                    SourcePlatform.VK -> {
                        if (isVkPersonalAudioSource(pl.sourceUrl)) {
                            if (vkHasAuth) {
                                vkImporter.fetchMyVkAudio(pl.id, vkToken, vkClientId, vkCookie).getOrNull()
                                    ?.takeIf { it.isNotEmpty() }
                                    ?.let { pl to it }
                            } else null
                        } else if (pl.sourceUrl.startsWith("http", ignoreCase = true)) {
                            vkImporter.importPublicUrl(pl.sourceUrl).getOrNull()
                        } else null
                    }
                    else -> {
                        if (pl.sourceUrl.startsWith("http", ignoreCase = true)) {
                            val unwrapped = multiImporter.unwrapShortLinkIfNeeded(pl.sourceUrl)
                            when (val resolved = LinkResolver.resolve(unwrapped).getOrNull()) {
                                is ResolvedLink.Spotify -> multiImporter.importSpotify(resolved).getOrNull()
                                is ResolvedLink.Deezer -> multiImporter.importDeezer(resolved).getOrNull()
                                is ResolvedLink.AppleMusic -> multiImporter.importAppleMusic(resolved).getOrNull()
                                is ResolvedLink.Bandcamp -> multiImporter.importBandcamp(resolved).getOrNull()
                                is ResolvedLink.YouTubePlaylist -> multiImporter.importNewPipePlaylist(resolved.canonicalUrl, SourcePlatform.YOUTUBE).getOrNull()
                                is ResolvedLink.SoundCloudSet -> multiImporter.importNewPipePlaylist(resolved.canonicalUrl, SourcePlatform.SOUNDCLOUD).getOrNull()
                                else -> null
                            }
                        } else null
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                DiagnosticsLog.record("AUTOSYNC", "Пропуск «${pl.name}»: ${t.message ?: t.javaClass.simpleName}")
                null
            }

            if (fetched != null) {
                val (_, rawTracks) = fetched
                if (rawTracks.isNotEmpty()) {
                    val remapped = rawTracks.map { it.copy(playlistId = pl.id) }
                    val res = store.syncPlaylistIncremental(pl, remapped)
                    syncedPlaylists++
                    if (res.added > 0) {
                        totalAdded += res.added
                        store.state.value.tracks
                            .filter { it.playlistId == pl.id && it.id !in beforeIds && !it.isPlayableOffline }
                            .forEach { newlyAddedIds += it.id }
                    }
                }
            }
        }

        if (!isStopped) {
            store.markPlaylistAutoSyncDone(System.currentTimeMillis())
        }
        DiagnosticsLog.record("AUTOSYNC", "Проверено плейлистов: $syncedPlaylists, новых треков: $totalAdded")

        val uniqueNew = newlyAddedIds.distinct()
        if (uniqueNew.isNotEmpty() && cfg.autoDownloadWifiOnly) {
            store.appendToHealQueue(uniqueNew)
            if (!HealWorker.isMeteredConnection(applicationContext)) {
                HealWorker.enqueueQueue(
                    context = applicationContext,
                    playlistId = null,
                    append = true,
                    cumulativeDone = 0,
                    grandTotal = store.remainingHealQueueCount()
                )
            }
        }
        return Result.success()
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "tuneark_playlist_autosync_periodic"
        private const val MANUAL_WORK_NAME = "tuneark_playlist_autosync_manual"
        private val VK_PERSONAL_HOSTS = setOf("vk.ru", "m.vk.ru", "vk.com", "m.vk.com")

        internal fun isVkPersonalAudioSource(sourceUrl: String): Boolean {
            val trimmed = sourceUrl.trim()
            if (trimmed.isEmpty() ||
                trimmed.equals("webview", ignoreCase = true) ||
                trimmed.equals("desktop-cdp", ignoreCase = true)
            ) return true
            if (!trimmed.startsWith("http://", ignoreCase = true) &&
                !trimmed.startsWith("https://", ignoreCase = true)
            ) return false
            val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return false
            val host = uri.host?.lowercase() ?: return false
            if (host !in VK_PERSONAL_HOSTS) return false
            val path = uri.path?.trimEnd('/')?.lowercase().orEmpty()
            val query = uri.rawQuery?.lowercase().orEmpty()
            if (query.contains("audio_playlist") || query.contains("playlist=")) return false
            return path == "/audio" || path == "/audios"
        }
        private const val KEY_MANUAL_TRIGGER = "manual_trigger"

        fun schedule(context: Context, enabled: Boolean, intervalHours: Int = 24, wifiOnly: Boolean = true) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(PERIODIC_WORK_NAME)
                return
            }
            val hours = intervalHours.coerceIn(6, 168).toLong()
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val req = PeriodicWorkRequestBuilder<PlaylistAutoSyncWorker>(hours, TimeUnit.HOURS)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15L, TimeUnit.MINUTES)
                .build()
            wm.enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun enqueueImmediateCheck(context: Context) {
            val data = androidx.work.Data.Builder().putBoolean(KEY_MANUAL_TRIGGER, true).build()
            val req = OneTimeWorkRequestBuilder<PlaylistAutoSyncWorker>()
                .setInputData(data)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(MANUAL_WORK_NAME, ExistingWorkPolicy.KEEP, req)
        }
    }
}
