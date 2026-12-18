package com.savewave.app.ui.coordinators

import com.savewave.app.SaveWaveApp
import com.savewave.app.crypto.BackupCrypto
import com.savewave.app.data.TrackStore
import com.savewave.app.export.ExportManager
import com.savewave.app.model.WebDavConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class PendingEncryptedRestore(
    val rawEnvelope: String,
    val mergeOnly: Boolean
)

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
    private val _pendingEncryptedRestore = MutableStateFlow<PendingEncryptedRestore?>(null)
    val pendingEncryptedRestore: StateFlow<PendingEncryptedRestore?> = _pendingEncryptedRestore.asStateFlow()

    fun dismissEncryptedRestorePrompt() {
        _pendingEncryptedRestore.value = null
    }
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

    fun buildBackupPayload(playlistId: String? = null, passphrase: String? = null): String {
        val raw = if (playlistId.isNullOrBlank()) store.exportBackupJson()
        else store.exportPlaylistBackupJson(playlistId)
        val pass = passphrase?.takeIf { it.isNotEmpty() } ?: return raw
        val chars = pass.toCharArray()
        return try {
            BackupCrypto.encrypt(raw, chars)
        } finally {
            chars.fill('\u0000')
        }
    }

    fun restoreBackupJson(rawJson: String, mergeOnly: Boolean = false) {
        if (BackupCrypto.isEncryptedEnvelope(rawJson)) {
            _pendingEncryptedRestore.value = PendingEncryptedRestore(rawJson, mergeOnly)
            return
        }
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

    fun unlockEncryptedRestore(passphrase: String) {
        val pending = _pendingEncryptedRestore.value ?: return
        if (passphrase.isEmpty()) {
            onBanner("Введите пароль от резервной копии")
            return
        }
        scope.launch {
            onBusy("Расшифровываем резервную копию…")
            val chars = passphrase.toCharArray()
            val decrypted = try {
                withContext(Dispatchers.Default) {
                    runCatching { BackupCrypto.decrypt(pending.rawEnvelope, chars) }
                }
            } finally {
                chars.fill('\u0000')
            }
            onBusy(null)
            decrypted.onSuccess { plainJson ->
                _pendingEncryptedRestore.value = null
                val res = withContext(Dispatchers.IO) { store.importBackupJson(plainJson, mergeOnly = pending.mergeOnly) }
                res.onSuccess { s ->
                    onPlaylistSelectedAfterRestore(store.state.value.playlists.firstOrNull()?.id)
                    val modeLabel = if (pending.mergeOnly) "Слито" else "Восстановлено"
                    onBanner("$modeLabel из зашифрованного бэкапа: новых треков ${s.added}, обновлено ${s.kept}")
                }.onFailure { err ->
                    onBanner("Ошибка чтения бэкапа: ${err.message}")
                }
            }.onFailure {
                onBanner("Неверный пароль или повреждённый бэкап")
            }
        }
    }

    fun uploadBackupToWebDav(passphrase: String? = null) {
        if (!app.isNetworkAllowed()) {
            onBanner("Отключите оффлайн-режим")
            return
        }
        scope.launch {
            val state = store.state.value
            val pass = store.getWebDavPassword()
            onBusy(if (!passphrase.isNullOrEmpty()) "Шифруем и отправляем бэкап в WebDAV…" else "Отправляем бэкап библиотеки в WebDAV…")
            val jsonText = withContext(Dispatchers.Default) { buildBackupPayload(null, passphrase) }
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
