package com.savewave.app.ui.coordinators

import android.os.Build
import com.savewave.app.data.TrackStore
import com.savewave.app.media.AudioTagWriter
import com.savewave.app.model.TrackStatus
import com.savewave.app.sync.LanDiscovery
import com.savewave.app.sync.LanPeerInfo
import com.savewave.app.sync.LanServerStatus
import com.savewave.app.sync.LanSyncClient
import com.savewave.app.sync.LanSyncManifestMeta
import com.savewave.app.sync.LanSyncServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class LanSyncUiState(
    val serverRunning: Boolean = false,
    val localIp: String? = null,
    val port: Int = 0,
    val pin: String = "",
    val lockedOut: Boolean = false,
    val peers: List<LanPeerInfo> = emptyList(),
    val isSyncing: Boolean = false
)

/**
 * Coordinates encrypted LAN Wi-Fi Sync between Android, Android TV, and Desktop.
 */
internal class LanSyncCoordinator(
    private val store: TrackStore,
    private val scope: CoroutineScope,
    private val onBusy: (String?) -> Unit,
    private val onBanner: (String) -> Unit
) {
    private val discovery = LanDiscovery(
        deviceNameProvider = {
            val model = Build.MODEL?.trim().orEmpty().ifBlank { "Android" }
            "TuneArk ($model)"
        }
    )
    private val client = LanSyncClient()
    private val server = LanSyncServer(
        manifestProvider = { buildManifest() },
        trackFileProvider = { tid -> resolveLocalFile(tid) },
        onStatusChanged = { st -> publishServerState(st) }
    )

    private val _uiState = MutableStateFlow(LanSyncUiState(localIp = LanDiscovery.findLocalLanIpv4()))
    val uiState: StateFlow<LanSyncUiState> = _uiState.asStateFlow()

    private var discoveryJob: Job? = null

    fun ensureDiscoveryStarted() {
        discovery.startListener()
        if (discoveryJob == null) {
            discoveryJob = scope.launch {
                discovery.peers.collect { list ->
                    _uiState.value = _uiState.value.copy(peers = list)
                }
            }
        }
        val ip = LanDiscovery.findLocalLanIpv4()
        if (ip != null) {
            _uiState.value = _uiState.value.copy(localIp = ip)
        }
    }

    fun startHosting() {
        ensureDiscoveryStarted()
        val st = server.start()
        val ip = LanDiscovery.findLocalLanIpv4()
        discovery.startBroadcast(
            portProvider = { server.listeningPort },
            trackCountProvider = { store.state.value.tracks.count { it.isPlayableOffline } }
        )
        _uiState.value = _uiState.value.copy(
            serverRunning = st.running,
            localIp = ip,
            port = st.port,
            pin = st.pin,
            lockedOut = st.lockedOut
        )
        onBanner(
            if (ip != null) "LAN-сервер запущен: $ip:${st.port} (PIN ${st.pin})"
            else "LAN-сервер запущен на порту ${st.port} (PIN ${st.pin})"
        )
    }

    fun rotatePin() {
        if (!_uiState.value.serverRunning) return
        val st = server.rotatePin()
        publishServerState(st)
        onBanner("Новый PIN: ${st.pin}")
    }

    fun stopHosting() {
        discovery.stopBroadcast()
        server.stop()
        publishServerState(server.currentStatus())
    }

    fun syncFromPeer(host: String, port: Int, pin: String) {
        if (_uiState.value.isSyncing) return
        scope.launch {
            _uiState.value = _uiState.value.copy(isSyncing = true)
            onBusy("Подключаемся к $host:$port (ECDH + AES-GCM)…")
            try {
                val existingLocalIds = store.state.value.tracks
                    .filter { t ->
                        t.isPlayableOffline && t.localPath?.let { p ->
                            p.startsWith("content://") || File(p).isFile
                        } == true
                    }
                    .mapTo(HashSet()) { it.id }

                val pullRes = client.syncFromPeer(
                    host = host,
                    port = port,
                    pin = pin,
                    destAudioDir = store.audioDir,
                    existingLocalTrackIds = existingLocalIds,
                    onProgress = { msg -> onBusy(msg) }
                )
                pullRes.onSuccess { pull ->
                    val syncRes = withContext(Dispatchers.IO) {
                        val merged = store.importBackupJson(pull.backupJson, mergeOnly = true).getOrThrow()
                        for ((tid, file) in pull.downloadedFiles) {
                            val rg = AudioTagWriter.readReplayGainInfo(file)
                            store.updateTrackIfPresent(tid) { cur ->
                                cur.copy(
                                    status = TrackStatus.READY_OFFLINE,
                                    localPath = file.absolutePath,
                                    localExt = file.extension.lowercase(),
                                    healedSource = cur.healedSource ?: "LAN Sync",
                                    replayGainDb = rg.gainDb ?: cur.replayGainDb,
                                    replayGainPeak = rg.peak ?: cur.replayGainPeak,
                                    lastError = null
                                )
                            }
                        }
                        merged
                    }
                    onBanner("LAN Sync завершён: новых ${syncRes.added}, обновлено ${syncRes.kept}, аудиофайлов ${pull.downloadedFiles.size}")
                }.onFailure { err ->
                    onBanner("Ошибка LAN Sync: ${err.message}")
                }
            } finally {
                _uiState.value = _uiState.value.copy(isSyncing = false)
                onBusy(null)
            }
        }
    }

    fun close() {
        discoveryJob?.cancel()
        discoveryJob = null
        discovery.stopAll()
        server.stop()
    }

    private fun publishServerState(st: LanServerStatus) {
        _uiState.value = _uiState.value.copy(
            serverRunning = st.running,
            port = st.port,
            pin = st.pin,
            lockedOut = st.lockedOut
        )
    }

    private fun buildManifest(): LanSyncManifestMeta {
        val tracks = store.state.value.tracks
        val availableIds = ArrayList<String>()
        val exts = LinkedHashMap<String, String>()
        val sizes = LinkedHashMap<String, Long>()
        for (t in tracks) {
            val f = resolveLocalFile(t.id) ?: continue
            availableIds += t.id
            exts[t.id] = f.extension.lowercase()
            sizes[t.id] = f.length()
        }
        return LanSyncManifestMeta(
            backupJson = store.exportBackupJson(),
            availableTrackIds = availableIds,
            trackExts = exts,
            trackSizes = sizes
        )
    }

    private fun resolveLocalFile(trackId: String): File? {
        val t = store.state.value.tracks.firstOrNull { it.id == trackId } ?: return null
        val path = t.localPath?.takeIf { it.isNotBlank() && !it.startsWith("content://") } ?: return null
        val f = File(path)
        return f.takeIf { it.isFile }
    }
}
