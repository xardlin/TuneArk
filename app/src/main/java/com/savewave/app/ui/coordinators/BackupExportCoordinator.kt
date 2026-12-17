package com.savewave.app.ui.coordinators

import com.savewave.app.SaveWaveApp
import com.savewave.app.data.TrackStore
import com.savewave.app.export.ExportManager
import com.savewave.app.model.WebDavConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Coordinates phone Music/M3U8 exports, WebDAV cloud uploads, and JSON library backups. */
internal class BackupExportCoordinator(
    private val app: SaveWaveApp,
    private val store: TrackStore,
    private val exporter: ExportManager,
    private val scope: CoroutineScope,
    private val onBusy: (String?) -> Unit,
    private val onBanner: (String) -> Unit,
    private val onPlaylistSelectedAfterRestore: (String?) -> Unit
) {
    fun exportToPhone(playlistId: String?) {
        scope.launch {
            val state = store.state.value
            val plName = state.playlists.firstOrNull { it.id == playlistId }?.name ?: "All"
            val tracks = state.tracks.filter { playlistId == null || it.playlistId == playlistId }
            onBusy("Экспортируем в Музыку телефона…")
            val res = exporter.exportToPhoneMusic(tracks, plName, state.exportTemplate)
            onBusy(null)
            res.onSuccess { count -> onBanner("Сохранено в Music/TuneArk ($plName): $count треков") }
                .onFailure { err -> onBanner("Ошибка экспорта: ${err.message}") }
        }
    }

    fun exportM3u8(playlistId: String?) {
        scope.launch {
            val state = store.state.value
            val plName = state.playlists.firstOrNull { it.id == playlistId }?.name ?: "TuneArk_All"
            val tracks = state.tracks.filter { playlistId == null || it.playlistId == playlistId }
            val res = exporter.exportM3u8Playlist(tracks, plName, state.exportTemplate)
            res.onSuccess { path -> onBanner("Плейлист сохранён: $path") }
                .onFailure { err -> onBanner("Ошибка M3U8: ${err.message}") }
        }
    }

    fun saveAndUploadWebDav(config: WebDavConfig, password: String, playlistId: String?) {
        scope.launch {
            store.updateWebDavConfig(config, password.takeIf { it.isNotBlank() })
            val state = store.state.value
            val plName = state.playlists.firstOrNull { it.id == playlistId }?.name ?: "All"
            val tracks = state.tracks.filter { playlistId == null || it.playlistId == playlistId }
            val effectivePass = password.ifBlank { store.getWebDavPassword() }
            onBusy("Загружаем в облако WebDAV…")
            val res = exporter.uploadToWebDav(tracks, config, effectivePass, plName) { tr, remotePath ->
                store.updateTrack(tr.id) { it.copy(cloudUploadedPath = remotePath) }
            }
            onBusy(null)
            res.onSuccess { count -> onBanner("Загружено в облако ($plName): $count треков") }
                .onFailure { err -> onBanner("Ошибка WebDAV: ${err.message}") }
        }
    }

    fun buildBackupJson(): String = store.exportBackupJson()

    fun restoreBackupJson(rawJson: String, mergeOnly: Boolean = false) {
        scope.launch {
            val res = withContext(Dispatchers.IO) { store.importBackupJson(rawJson, mergeOnly = mergeOnly) }
            res.onSuccess { s ->
                onPlaylistSelectedAfterRestore(store.state.value.playlists.firstOrNull()?.id)
                val modeLabel = if (mergeOnly) "Слито" else "Восстановлено"
                onBanner("$modeLabel из бэкапа: новых треков ${s.added}, обновлено ${s.kept}")
            }.onFailure { err ->
                onBanner("Ошибка чтения бэкапа: ${err.message}")
            }
        }
    }

    fun uploadBackupToWebDav() {
        if (!app.isNetworkAllowed()) {
            onBanner("Отключите оффлайн-режим")
            return
        }
        scope.launch {
            val state = store.state.value
            val pass = store.getWebDavPassword()
            onBusy("Отправляем бэкап библиотеки в WebDAV…")
            val jsonText = withContext(Dispatchers.IO) { store.exportBackupJson() }
            val res = exporter.uploadBackupJsonToWebDav(jsonText, state.webDav, pass)
            onBusy(null)
            res.onSuccess { path -> onBanner("Бэкап сохранён: $path") }
                .onFailure { err -> onBanner("Ошибка WebDAV бэкапа: ${err.message}") }
        }
    }

    fun restoreBackupFromWebDav(mergeOnly: Boolean = false) {
        if (!app.isNetworkAllowed()) {
            onBanner("Отключите оффлайн-режим")
            return
        }
        scope.launch {
            val state = store.state.value
            val pass = store.getWebDavPassword()
            onBusy("Загружаем бэкап из WebDAV…")
            val res = exporter.downloadBackupJsonFromWebDav(state.webDav, pass)
            onBusy(null)
            res.onSuccess { restoreBackupJson(it, mergeOnly = mergeOnly) }
                .onFailure { err -> onBanner("Ошибка восстановления WebDAV: ${err.message}") }
        }
    }
}
