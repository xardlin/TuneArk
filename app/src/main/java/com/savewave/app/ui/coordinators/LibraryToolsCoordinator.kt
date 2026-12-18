package com.savewave.app.ui.coordinators

import com.savewave.app.SaveWaveApp
import com.savewave.app.data.StorageBreakdown
import com.savewave.app.data.StorageInspector
import com.savewave.app.data.TrackStore
import com.savewave.app.export.AutoBackupWorker
import com.savewave.app.media.ArtworkAndLyricsRepository
import com.savewave.app.media.AudioTagWriter
import com.savewave.app.media.LyricsSearchOption
import com.savewave.app.model.ScrobbleConfig
import com.savewave.app.model.TrackStatus
import com.savewave.app.recognize.AudioDuplicateGroup
import com.savewave.app.recognize.AudioFingerprintEngine
import com.savewave.app.recognize.ShazamRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Coordinates batch tag editing, lyrics alternatives picker, Shazam local auto-tagging, audio dedup, scrobbling, and auto-backup. */
internal class LibraryToolsCoordinator(
    private val app: SaveWaveApp,
    private val store: TrackStore,
    private val scope: CoroutineScope,
    private val onBusy: (String?) -> Unit,
    private val onBanner: (String) -> Unit,
    private val onClearSelection: () -> Unit,
    private val onLyricsUpdated: (trackId: String, syncedLines: List<com.savewave.app.media.LyricLine>, plainText: String?, rawText: String?) -> Unit,
    private val onDeleteWithUndo: (Collection<String>) -> Unit = {},
    private val activeExcludedPaths: () -> Set<String> = { emptySet() }
) {
    private val _lyricsOptions = MutableStateFlow<List<LyricsSearchOption>>(emptyList())
    val lyricsOptions: StateFlow<List<LyricsSearchOption>> = _lyricsOptions.asStateFlow()

    private val _isSearchingLyrics = MutableStateFlow(false)
    val isSearchingLyrics: StateFlow<Boolean> = _isSearchingLyrics.asStateFlow()

    private val _duplicateGroups = MutableStateFlow<List<AudioDuplicateGroup>>(emptyList())
    val duplicateGroups: StateFlow<List<AudioDuplicateGroup>> = _duplicateGroups.asStateFlow()

    private val _storageBreakdown = MutableStateFlow<StorageBreakdown?>(null)
    val storageBreakdown: StateFlow<StorageBreakdown?> = _storageBreakdown.asStateFlow()

    fun batchEditTags(trackIds: Collection<String>, artist: String?, album: String?, coverUrl: String?) {
        if (trackIds.isEmpty()) return
        scope.launch {
            onBusy("Обновляем теги (${trackIds.size} треков)…")
            val updated = withContext(Dispatchers.IO) {
                val list = store.batchUpdateTrackMetadata(trackIds, artist, album, coverUrl)
                for (tr in list) {
                    val lp = tr.localPath
                    if (!lp.isNullOrBlank() && !lp.startsWith("content://") && !tr.isVirtualClip) {
                        val file = File(lp)
                        if (file.isFile) {
                            AudioTagWriter.writeTagsAndArtIfSupported(
                                app, file, tr.localExt ?: file.extension, tr, tr.albumName, app.artworkLyricsRepo
                            )
                        }
                    }
                }
                list
            }
            onBusy(null)
            onClearSelection()
            onBanner(
                if (updated.isNotEmpty()) "Обновлены теги у ${updated.size} треков"
                else "Нечего обновлять — проверьте поля"
            )
        }
    }

    fun searchLyricsAlternatives(trackId: String?) {
        if (trackId == null) return
        val tr = store.state.value.tracks.firstOrNull { it.id == trackId } ?: return
        if (!app.isNetworkAllowed()) {
            onBanner("Отключите оффлайн-режим для поиска вариантов текста")
            return
        }
        scope.launch {
            _isSearchingLyrics.value = true
            _lyricsOptions.value = emptyList()
            val q = "${tr.artist} ${tr.title}".trim()
            val res = app.artworkLyricsRepo.searchLyricsOptions(q)
            _lyricsOptions.value = res
            _isSearchingLyrics.value = false
        }
    }

    fun applyLyricsAlternative(trackId: String?, option: LyricsSearchOption) {
        if (trackId == null) return
        val tr = store.state.value.tracks.firstOrNull { it.id == trackId } ?: return
        scope.launch {
            val saved = app.artworkLyricsRepo.saveManualLyrics(tr.artist, tr.title, option)
            val synced = saved.syncedLyrics?.let { ArtworkAndLyricsRepository.parseLrc(it) }.orEmpty()
            val raw = saved.syncedLyrics ?: saved.plainLyrics
            onLyricsUpdated(trackId, synced, saved.plainLyrics, raw)
            onBanner("Выбран текст: ${option.artistName} — ${option.trackName}")
        }
    }

    fun saveCustomLyrics(trackId: String?, rawText: String, isCurrentlyOpenInPlayer: Boolean) {
        if (trackId == null) return
        val tr = store.state.value.tracks.firstOrNull { it.id == trackId } ?: return
        scope.launch {
            val saved = app.artworkLyricsRepo.saveCustomLyrics(tr.artist, tr.title, rawText)
            val synced = saved.syncedLyrics?.let { ArtworkAndLyricsRepository.parseLrc(it) }.orEmpty()
            val raw = saved.syncedLyrics ?: saved.plainLyrics
            onLyricsUpdated(trackId, synced, saved.plainLyrics, raw)
            val lp = tr.localPath
            if (!isCurrentlyOpenInPlayer && !lp.isNullOrBlank() && !lp.startsWith("content://")) {
                val file = File(lp)
                if (file.isFile) {
                    withContext(Dispatchers.IO) {
                        AudioTagWriter.writeLyricsIfSupported(file, tr.localExt ?: file.extension, raw.orEmpty())
                    }
                }
            }
            onBanner(if (raw.isNullOrBlank()) "Текст удалён" else "Текст песни сохранён")
        }
    }

    fun autoTagUnknownTracksWithShazam(playlistId: String?) {
        if (!app.isNetworkAllowed()) {
            onBanner("Нужен интернет для автотегирования через Shazam")
            return
        }
        scope.launch {
            val targets = store.state.value.tracks.filter { t ->
                (playlistId == null || t.playlistId == playlistId) &&
                    t.isPlayableOffline &&
                    !t.isVirtualClip &&
                    (t.status == TrackStatus.METADATA_UNKNOWN ||
                        t.artist.equals("Неизвестный", ignoreCase = true) ||
                        t.artist.equals("Неизвестный исполнитель", ignoreCase = true) ||
                        t.artist.equals("Unknown", ignoreCase = true))
            }.take(20)
            if (targets.isEmpty()) {
                onBanner("Нет оффлайн-треков с неизвестными тегами")
                return@launch
            }
            val recognizer = ShazamRecognizer(app.httpClient)
            var matched = 0
            for ((idx, tr) in targets.withIndex()) {
                onBusy("Автотеги Shazam: ${idx + 1}/${targets.size} (${tr.title})…")
                val res = AudioFingerprintEngine.recognizeLocalFile(app, recognizer, tr.localPath!!)
                val m = res.getOrNull()
                if (m != null) {
                    val updated = withContext(Dispatchers.IO) {
                        store.updateTrackIfPresent(tr.id) { cur ->
                            cur.copy(
                                artist = m.artist,
                                title = m.title,
                                coverUrl = m.coverUrl ?: cur.coverUrl,
                                status = TrackStatus.READY_OFFLINE,
                                userEdited = true
                            )
                        }
                        store.state.value.tracks.firstOrNull { it.id == tr.id }
                    }
                    val upPath = updated?.localPath
                    if (updated != null && !upPath.isNullOrBlank() && !upPath.startsWith("content://")) {
                        val file = File(upPath)
                        if (file.isFile) {
                            withContext(Dispatchers.IO) {
                                AudioTagWriter.writeTagsAndArtIfSupported(
                                    app, file, updated.localExt ?: file.extension, updated, updated.albumName, app.artworkLyricsRepo
                                )
                            }
                        }
                    }
                    matched++
                }
            }
            onBusy(null)
            onBanner("Shazam-автотеги: распознано $matched из ${targets.size} треков")
        }
    }

    fun findAndMergeAudioDuplicates(playlistId: String?) {
        scope.launch {
            val pool = store.state.value.tracks.filter { playlistId == null || it.playlistId == playlistId }
            onBusy("Анализируем аудиоотпечатки…")
            val groups = AudioFingerprintEngine.findAudioDuplicates(app, pool) { done, total ->
                onBusy("Аудиоотпечатки: $done/$total…")
            }
            onBusy(null)
            if (groups.isEmpty()) {
                _duplicateGroups.value = emptyList()
                onBanner("Аудиодубликаты по звуку не найдены")
                return@launch
            }
            _duplicateGroups.value = groups
        }
    }

    fun confirmMergeAudioDuplicates(selectedRemoveIds: Collection<String>) {
        _duplicateGroups.value = emptyList()
        if (selectedRemoveIds.isEmpty()) {
            onBanner("Удаление дубликатов отменено")
            return
        }
        onDeleteWithUndo(selectedRemoveIds.distinct())
    }

    fun dismissAudioDuplicates() {
        _duplicateGroups.value = emptyList()
    }

    fun refreshStorageBreakdown() {
        scope.launch {
            val excluded = activeExcludedPaths()
            _storageBreakdown.value = StorageInspector.inspect(store, app.cacheDir, app.filesDir, excluded)
        }
    }

    fun clearAppCaches() {
        scope.launch {
            onBusy("Очищаем кэш обложек и миксов…")
            val excluded = activeExcludedPaths()
            val freed = StorageInspector.clearCaches(store, app.cacheDir, app.filesDir, app.artworkLyricsRepo, excluded)
            _storageBreakdown.value = StorageInspector.inspect(store, app.cacheDir, app.filesDir, excluded)
            onBusy(null)
            onBanner("Кэш очищен: освобождено ${formatMb(freed)}")
        }
    }

    fun pruneOrphanAudioFiles() {
        scope.launch {
            onBusy("Проверяем непривязанные файлы…")
            val excluded = activeExcludedPaths()
            val removed = StorageInspector.pruneOrphanAudio(store, excluded)
            _storageBreakdown.value = StorageInspector.inspect(store, app.cacheDir, app.filesDir, excluded)
            onBusy(null)
            onBanner(if (removed > 0) "Удалено бесхозных файлов: $removed" else "Лишних файлов не найдено")
        }
    }

    private fun formatMb(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return String.format(java.util.Locale.US, "%.1f МБ", mb)
    }

    fun updateScrobbleSettings(
        listenBrainzEnabled: Boolean,
        lbToken: String?,
        lastFmEnabled: Boolean,
        lastFmUser: String,
        lfmKey: String?,
        lfmSecret: String?,
        lfmSession: String?
    ) {
        scope.launch {
            withContext(Dispatchers.IO) {
                store.saveScrobbleSecrets(
                    lbToken = lbToken?.takeIf { it.isNotBlank() },
                    lfmKey = lfmKey?.takeIf { it.isNotBlank() },
                    lfmSecret = lfmSecret?.takeIf { it.isNotBlank() },
                    lfmSession = lfmSession?.takeIf { it.isNotBlank() }
                )
                store.updateScrobbleConfig(
                    ScrobbleConfig(
                        listenBrainzEnabled = listenBrainzEnabled,
                        lastFmEnabled = lastFmEnabled,
                        lastFmUsername = lastFmUser.trim()
                    )
                )
            }
            onBanner("Настройки скробблинга сохранены")
        }
    }

    fun flushScrobblesNow() {
        if (!app.isNetworkAllowed()) {
            onBanner("Отключите оффлайн-режим для отправки скробблов")
            return
        }
        scope.launch {
            onBusy("Отправляем очередь скробблов…")
            val res = app.scrobbleManager.flushQueue()
            onBusy(null)
            val errPart = res.error?.let { " • $it" }.orEmpty()
            onBanner("Скробблинг: LB +${res.sentListenBrainz}, Last.fm +${res.sentLastFm}, осталось ${res.remaining}$errPart")
        }
    }

    fun updateAutoBackup(enabled: Boolean, intervalDays: Int, uploadToWebDav: Boolean) {
        scope.launch {
            withContext(Dispatchers.IO) {
                store.updateAutoBackupConfig(enabled, intervalDays, uploadToWebDav)
            }
            AutoBackupWorker.schedule(app, enabled, intervalDays, uploadToWebDav)
            onBanner(
                if (enabled) "Автобэкап включён (каждые ${intervalDays.coerceIn(1, 30)} дн.)"
                else "Автобэкап отключён"
            )
        }
    }
}
