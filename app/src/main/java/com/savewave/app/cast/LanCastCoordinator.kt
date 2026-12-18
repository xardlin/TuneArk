package com.savewave.app.cast

import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import android.provider.MediaStore
import com.savewave.app.SaveWaveApp
import com.savewave.app.model.TrackItem
import com.savewave.app.sync.LanDiscovery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream

class LanCastCoordinator(
    private val app: SaveWaveApp,
    private val scope: CoroutineScope,
    private val onBanner: (String) -> Unit
) {
    private val dlnaClient = DlnaCastClient()
    private val mediaServer = LanMediaStreamServer()
    private val _state = MutableStateFlow(LanCastState())
    val state: StateFlow<LanCastState> = _state.asStateFlow()

    private val castClient = GoogleCastV2Client(
        onStatusUpdate = { st ->
            _state.value = _state.value.let { cur ->
                cur.copy(
                    isPlaying = if (st.durationMs > 0L || st.positionMs > 0L) st.isPlaying else cur.isPlaying,
                    positionMs = if (st.positionMs > 0L) st.positionMs else cur.positionMs,
                    durationMs = if (st.durationMs > 0L) st.durationMs else cur.durationMs,
                    volume01 = st.volume01 ?: cur.volume01
                )
            }
        },
        onDisconnected = { reason ->
            if (_state.value.status == LanCastConnStatus.CONNECTED) {
                mediaServer.clearSession()
                _state.value = _state.value.copy(
                    status = LanCastConnStatus.IDLE,
                    connectedDevice = null,
                    isPlaying = false,
                    lastError = reason
                )
            }
        }
    )

    private var activeQueue: List<TrackItem> = emptyList()
    private var activeIndex: Int = 0

    fun discover() {
        if (_state.value.status == LanCastConnStatus.DISCOVERING) return
        _state.value = _state.value.copy(status = LanCastConnStatus.DISCOVERING, lastError = null)
        scope.launch {
            val wifiMgr = app.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val mcastLock = runCatching {
                wifiMgr?.createMulticastLock("TuneArkLanCast")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()
            try {
                val all = coroutineScope {
                    val dlnaDeferred = async { dlnaClient.discoverDevices(2200) }
                    val castDeferred = async { MdnsCastDiscovery.discover(2200) }
                    (dlnaDeferred.await() + castDeferred.await()).distinctBy { it.id }
                }
                _state.value = _state.value.copy(
                    status = if (_state.value.connectedDevice != null) LanCastConnStatus.CONNECTED else LanCastConnStatus.IDLE,
                    devices = all,
                    lastError = if (all.isEmpty()) "Устройства DLNA / Cast в текущей Wi-Fi сети не найдены" else null
                )
            } catch (t: Throwable) {
                _state.value = _state.value.copy(
                    status = if (_state.value.connectedDevice != null) LanCastConnStatus.CONNECTED else LanCastConnStatus.IDLE,
                    lastError = t.message
                )
            } finally {
                runCatching { if (mcastLock?.isHeld == true) mcastLock.release() }
            }
        }
    }

    fun connect(
        device: LanCastDevice,
        queue: List<TrackItem>,
        currentTrackId: String?,
        onPauseLocalPlayer: () -> Unit
    ) {
        scope.launch {
            _state.value = _state.value.copy(status = LanCastConnStatus.CONNECTING, lastError = null)
            onPauseLocalPlayer()
            castClient.disconnect()
            mediaServer.start()
            if (device.protocol == LanCastProtocol.GOOGLE_CAST) {
                val res = castClient.connect(device)
                if (res.isFailure) {
                    _state.value = _state.value.copy(status = LanCastConnStatus.ERROR, lastError = res.exceptionOrNull()?.message)
                    return@launch
                }
            }
            _state.value = _state.value.copy(
                status = LanCastConnStatus.CONNECTED,
                connectedDevice = device,
                lastError = null
            )
            onBanner("Подключено: ${device.name} (${device.protocol.label})")
            val idx = currentTrackId?.let { tid -> queue.indexOfFirst { it.id == tid } }?.takeIf { it >= 0 } ?: 0
            if (queue.isNotEmpty()) playQueue(queue, idx)
        }
    }

    fun playQueue(tracks: List<TrackItem>, startIndex: Int) {
        val dev = _state.value.connectedDevice ?: return
        val localOnly = tracks.filter { it.isPlayableOffline && !it.localPath.isNullOrBlank() }
        if (localOnly.isEmpty()) {
            onBanner("Для трансляции на DLNA/Cast скачайте треки локально")
            return
        }
        val targetId = tracks.getOrNull(startIndex)?.id
        val idx = targetId?.let { tid -> localOnly.indexOfFirst { it.id == tid } }?.takeIf { it >= 0 } ?: 0
        activeQueue = localOnly
        activeIndex = idx
        playActiveIndex(dev)
    }

    private fun playActiveIndex(device: LanCastDevice) {
        val tr = activeQueue.getOrNull(activeIndex) ?: return
        val source = buildCastSource(tr) ?: run {
            onBanner("Не удалось открыть файл для трансляции")
            return
        }
        val lanIp = LanDiscovery.findLocalLanIpv4() ?: run {
            onBanner("Не найден локальный Wi-Fi IP")
            return
        }
        val url = mediaServer.registerSingleTrack(lanIp, tr.id, source) ?: run {
            onBanner("Файл трека недоступен")
            return
        }
        val ref = LanCastTrackRef(
            id = tr.id,
            title = tr.title,
            artist = tr.artist,
            album = tr.albumName,
            durationSec = tr.durationSec,
            mimeType = source.mimeType,
            ext = source.ext
        )
        scope.launch {
            val res = when (device.protocol) {
                LanCastProtocol.DLNA -> dlnaClient.playMedia(device, url, ref)
                LanCastProtocol.GOOGLE_CAST -> castClient.loadAndPlay(url, ref)
            }
            res.onSuccess {
                _state.value = _state.value.copy(
                    currentTitle = tr.title,
                    currentArtist = tr.artist,
                    isPlaying = true,
                    positionMs = 0L,
                    durationMs = tr.durationSec * 1000L,
                    lastError = null
                )
            }.onFailure { err ->
                _state.value = _state.value.copy(lastError = err.message)
            }
        }
    }

    fun togglePlayPause() {
        val dev = _state.value.connectedDevice ?: return
        val nextPlay = !_state.value.isPlaying
        scope.launch {
            val res = when (dev.protocol) {
                LanCastProtocol.DLNA -> if (nextPlay) dlnaClient.play(dev) else dlnaClient.pause(dev)
                LanCastProtocol.GOOGLE_CAST -> castClient.sendMediaCommand(if (nextPlay) "PLAY" else "PAUSE")
            }
            res.onSuccess { _state.value = _state.value.copy(isPlaying = nextPlay, lastError = null) }
                .onFailure { _state.value = _state.value.copy(lastError = it.message) }
        }
    }

    fun next() {
        val dev = _state.value.connectedDevice ?: return
        if (activeQueue.isEmpty()) return
        activeIndex = (activeIndex + 1) % activeQueue.size
        playActiveIndex(dev)
    }

    fun prev() {
        val dev = _state.value.connectedDevice ?: return
        if (activeQueue.isEmpty()) return
        activeIndex = if (activeIndex <= 0) activeQueue.lastIndex else activeIndex - 1
        playActiveIndex(dev)
    }

    fun seekMs(positionMs: Long) {
        val dev = _state.value.connectedDevice ?: return
        val safeMs = positionMs.coerceAtLeast(0L)
        scope.launch {
            val res = when (dev.protocol) {
                LanCastProtocol.DLNA -> dlnaClient.seekSec(dev, safeMs / 1000L)
                LanCastProtocol.GOOGLE_CAST -> castClient.sendMediaCommand("SEEK", safeMs / 1000.0)
            }
            res.onSuccess { _state.value = _state.value.copy(positionMs = safeMs, lastError = null) }
                .onFailure { _state.value = _state.value.copy(lastError = it.message) }
        }
    }

    fun setVolume(volume01: Float) {
        val dev = _state.value.connectedDevice ?: return
        val clamped = volume01.coerceIn(0f, 1f)
        scope.launch {
            val res = when (dev.protocol) {
                LanCastProtocol.DLNA -> dlnaClient.setVolume(dev, clamped)
                LanCastProtocol.GOOGLE_CAST -> castClient.setVolume(clamped)
            }
            res.onSuccess { _state.value = _state.value.copy(volume01 = clamped, lastError = null) }
                .onFailure { _state.value = _state.value.copy(lastError = it.message) }
        }
    }

    fun disconnect() {
        val dev = _state.value.connectedDevice
        mediaServer.clearSession()
        if (dev != null) {
            scope.launch {
                when (dev.protocol) {
                    LanCastProtocol.DLNA -> dlnaClient.stop(dev)
                    LanCastProtocol.GOOGLE_CAST -> castClient.disconnect()
                }
            }
        } else {
            castClient.disconnect()
        }
        _state.value = _state.value.copy(
            status = LanCastConnStatus.IDLE,
            connectedDevice = null,
            isPlaying = false,
            lastError = null
        )
    }

    fun close() {
        castClient.disconnect()
        mediaServer.stop()
    }

    private fun buildCastSource(track: TrackItem): CastMediaSource? {
        val lp = track.localPath?.takeIf { it.isNotBlank() } ?: return null
        val ext = (track.localExt ?: lp.substringAfterLast('.', "mp3")).lowercase()
        if (!lp.startsWith("content://")) {
            val f = File(lp)
            return if (f.isFile) FileCastMediaSource(f, ext) else null
        }
        val uri = runCatching { Uri.parse(lp) }.getOrNull() ?: return null
        if (uri.authority != MediaStore.AUTHORITY) return null
        val cr = app.applicationContext.contentResolver
        val len = runCatching {
            cr.openAssetFileDescriptor(uri, "r")?.use { afd ->
                if (afd.length >= 0L) afd.length else afd.parcelFileDescriptor.statSize
            } ?: -1L
        }.getOrDefault(-1L)
        if (len <= 0L) return null
        return object : CastMediaSource {
            override val sizeBytes: Long = len
            override val ext: String = ext
            override val mimeType: String = LanMediaStreamServer.mimeForExt(ext)
            override fun streamTo(offset: Long, length: Long, out: BufferedOutputStream, isRunning: () -> Boolean) {
                cr.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    FileInputStream(afd.fileDescriptor).use { fis ->
                        val base = if (afd.startOffset > 0L) afd.startOffset else 0L
                        fis.channel.position(base + offset)
                        val buf = ByteArray(32 * 1024)
                        var rem = length
                        while (rem > 0L && isRunning()) {
                            val n = fis.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            rem -= n
                        }
                    }
                }
            }
        }
    }
}
