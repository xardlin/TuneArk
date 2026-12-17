package com.savewave.app.station

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import com.savewave.app.data.TrackStore
import com.savewave.app.model.TrackItem
import com.savewave.app.network.DiagnosticsLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Proxy
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

enum class StationConnStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    PIN_MISMATCH,
    ERROR
}

data class StationCastUiState(
    val isDiscovering: Boolean = false,
    val stations: List<DiscoveredStation> = emptyList(),
    val connectedStation: DiscoveredStation? = null,
    val status: StationConnStatus = StationConnStatus.DISCONNECTED,
    val playerState: StationPlayerState = StationPlayerState(),
    val activeQueue: List<TrackItem> = emptyList(),
    val activeIndex: Int = -1,
    val suggestBluetoothFallback: Boolean = false,
    val lastError: String? = null
)

class StationPinMismatchException(message: String) : CertificateException(message)

class YandexStationCastManager(
    private val app: Application,
    private val store: TrackStore,
    private val cloudClient: OkHttpClient
) {
    private val castExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "TuneArkGlagol").apply { isDaemon = true }
    }
    private val castDispatcher = castExecutor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + castDispatcher)

    private val _state = MutableStateFlow(StationCastUiState())
    val state: StateFlow<StationCastUiState> = _state.asStateFlow()

    private val httpServer = StationLocalHttpServer(listOf(store.audioDir, store.mixCacheDir), app.applicationContext)
    private var webSocket: WebSocket? = null
    private var currentToken: String = ""
    private var tokenFetchedAtMs: Long = 0L
    private var lastSentTimeMs: Long = 0L
    private var castGeneration: Long = 0L
    private var lastAudioPlayAtMs: Long = 0L
    private var lastStatusObserved: String = "idle"
    private var lastProgressObserved: Double = 0.0
    private var lastDurationObserved: Double = 0.0
    private var pendingSeekSec: Long = -1L
    private var pendingSeekTrackId: String? = null
    private var watchdogJob: Job? = null
    private var heartbeatJob: Job? = null
    private val discovering = AtomicBoolean(false)
    private var discoveryGeneration: Long = 0L

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    suspend fun discoverStations(): Result<List<DiscoveredStation>> = withContext(Dispatchers.IO) {
        if (discovering.getAndSet(true)) {
            return@withContext Result.success(_state.value.stations)
        }
        val gen = ++discoveryGeneration
        _state.value = _state.value.copy(isDiscovering = true, lastError = null)
        val wifiMgr = app.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = runCatching {
            wifiMgr?.createMulticastLock("TuneArkNsd")?.apply { setReferenceCounted(false); acquire() }
        }.getOrNull()

        val nsd = app.getSystemService(Context.NSD_SERVICE) as? NsdManager
        val foundLan = linkedMapOf<String, Triple<String, String, Int>>() // deviceId -> (ip, modelHint, port)
        val pendingCallbacks = mutableListOf<NsdManager.ServiceInfoCallback>()
        var discoverListener: NsdManager.DiscoveryListener? = null

        try {
            val cloudSpeakers = fetchDeviceList()
            val byId = cloudSpeakers.associateBy { it.deviceId }

            if (nsd != null && getWifiLanIpv4(null) != null) {
                val listener = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(regType: String) {}
                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                        runCatching { nsd.stopServiceDiscovery(this) }
                    }
                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                        runCatching { nsd.stopServiceDiscovery(this) }
                    }
                    override fun onDiscoveryStopped(serviceType: String) {}
                    override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
                    override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                        if (gen != discoveryGeneration) return
                        resolveNsdInfo(nsd, serviceInfo, gen, pendingCallbacks) { id, ip, port, modelHint ->
                            synchronized(foundLan) {
                                foundLan[id] = Triple(ip, modelHint, port)
                            }
                        }
                    }
                }
                discoverListener = listener
                nsd.discoverServices("_yandexio._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
                delay(4200L)
            }

            val merged = synchronized(foundLan) {
                foundLan.entries.map { (id, info) ->
                    val cloud = byId[id]
                    DiscoveredStation(
                        deviceId = id,
                        name = cloud?.name ?: "Станция ${id.takeLast(6)}",
                        platform = cloud?.platform?.ifBlank { info.second } ?: info.second,
                        lanIp = info.first,
                        port = info.third
                    )
                }
            }
            if (merged.isEmpty() && cloudSpeakers.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Войдите в Яндекс (ЯМ) и проверьте, что телефон и Станция в одной Wi-Fi сети"))
            }
            _state.value = _state.value.copy(stations = merged)
            Result.success(merged)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DiagnosticsLog.record("STATION_NSD", t.message ?: "discovery error")
            Result.failure(t)
        } finally {
            discoverListener?.let { l -> runCatching { nsd?.stopServiceDiscovery(l) } }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && nsd != null) {
                synchronized(pendingCallbacks) {
                    pendingCallbacks.forEach { cb -> runCatching { nsd.unregisterServiceInfoCallback(cb) } }
                }
            }
            runCatching { if (multicastLock?.isHeld == true) multicastLock.release() }
            discovering.set(false)
            _state.value = _state.value.copy(isDiscovering = false)
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveNsdInfo(
        nsd: NsdManager,
        info: NsdServiceInfo,
        gen: Long,
        callbacks: MutableList<NsdManager.ServiceInfoCallback>,
        onResolved: (String, String, Int, String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val cb = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {}
                override fun onServiceLost() {}
                override fun onServiceInfoCallbackUnregistered() {}
                override fun onServiceUpdated(updated: NsdServiceInfo) {
                    if (gen != discoveryGeneration) return
                    val ip = updated.hostAddresses.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress ?: return
                    val txtDev = updated.attributes["deviceId"]?.toString(Charsets.UTF_8)
                    val devId = txtDev?.takeIf { it.isNotBlank() }
                        ?: updated.serviceName.removePrefix("YandexIOReceiver-").trim()
                    val platform = updated.attributes["platform"]?.toString(Charsets.UTF_8).orEmpty()
                    val port = if (updated.port in 1..65535) updated.port else 1961
                    if (devId.isNotBlank()) onResolved(devId, ip, port, platform)
                }
            }
            synchronized(callbacks) { callbacks += cb }
            runCatching { nsd.registerServiceInfoCallback(info, castExecutor, cb) }
        } else {
            runCatching {
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        if (gen != discoveryGeneration) return
                        val ip = resolved.host?.takeIf { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress ?: return
                        val devId = runCatching { resolved.attributes["deviceId"]?.toString(Charsets.UTF_8) }.getOrNull()
                            ?.takeIf { it.isNotBlank() }
                            ?: resolved.serviceName.removePrefix("YandexIOReceiver-").trim()
                        val platform = runCatching { resolved.attributes["platform"]?.toString(Charsets.UTF_8) }.getOrNull().orEmpty()
                        val port = if (resolved.port in 1..65535) resolved.port else 1961
                        if (devId.isNotBlank()) onResolved(devId, ip, port, platform)
                    }
                })
            }
        }
    }

    private fun fetchDeviceList(): List<QuasarSpeaker> {
        val token = store.getYmToken().trim()
        val cookie = store.getYmCookieHeader().trim()
        if (token.isBlank() && cookie.isBlank()) return emptyList()
        val req = Request.Builder()
            .url("https://quasar.yandex.net/glagol/device_list")
            .header("Accept", "application/json")
            .apply {
                if (token.isNotBlank()) header("Authorization", "OAuth $token")
                else header("Cookie", cookie)
            }
            .build()
        return runCatching {
            cloudClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    DiagnosticsLog.record("STATION_API", "device_list HTTP ${resp.code}")
                    emptyList()
                } else {
                    StationProtocol.parseDeviceListJson(resp.body?.string().orEmpty())
                }
            }
        }.getOrElse {
            DiagnosticsLog.record("STATION_API", it.message ?: "device_list fail")
            emptyList()
        }
    }

    private fun fetchGlagolToken(deviceId: String, platform: String): String? {
        val token = store.getYmToken().trim()
        val cookie = store.getYmCookieHeader().trim()
        if (token.isBlank() && cookie.isBlank()) return null
        val url = "https://quasar.yandex.net/glagol/token".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("device_id", deviceId)
            .apply { if (platform.isNotBlank()) addQueryParameter("platform", platform) }
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .apply {
                if (token.isNotBlank()) header("Authorization", "OAuth $token")
                else header("Cookie", cookie)
            }
            .build()
        return runCatching {
            cloudClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    DiagnosticsLog.record("STATION_API", "glagol/token HTTP ${resp.code}")
                    null
                } else {
                    StationProtocol.parseGlagolTokenJson(resp.body?.string().orEmpty())
                }
            }
        }.getOrNull()
    }

    private fun buildStationWsClient(deviceId: String): OkHttpClient {
        val sysTmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(null as KeyStore?)
        }
        val sysTm = sysTmf.trustManagers.filterIsInstance<X509TrustManager>().first()
        val pinTm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = sysTm.acceptedIssuers
            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                if (chain.isEmpty()) throw CertificateException("Empty server cert chain")
                val leaf = chain[0]
                val spkiSha = sha256Hex(leaf.publicKey.encoded)
                val sysValid = runCatching { sysTm.checkServerTrusted(chain, authType); true }.getOrDefault(false)
                if (sysValid) {
                    if (store.getStationSpkiPin(deviceId) == null) {
                        store.saveStationSpkiPin(deviceId, spkiSha)
                    }
                    return
                }
                val pinned = store.getStationSpkiPin(deviceId)
                if (pinned == null) {
                    store.saveStationSpkiPin(deviceId, spkiSha)
                    return
                }
                if (!MessageDigest.isEqual(pinned.toByteArray(), spkiSha.toByteArray())) {
                    throw StationPinMismatchException("Сертификат Станции изменился")
                }
            }
        }
        val sslCtx = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(pinTm), SecureRandom())
        }
        val hostVerifier = HostnameVerifier { _, session ->
            val certs = runCatching { session.peerCertificates }.getOrNull()
            val leaf = certs?.firstOrNull() as? X509Certificate ?: return@HostnameVerifier false
            val pinned = store.getStationSpkiPin(deviceId) ?: return@HostnameVerifier false
            val presented = sha256Hex(leaf.publicKey.encoded)
            MessageDigest.isEqual(pinned.toByteArray(), presented.toByteArray())
        }
        return OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .retryOnConnectionFailure(false)
            .sslSocketFactory(sslCtx.socketFactory, pinTm)
            .hostnameVerifier(hostVerifier)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }

    private fun getWifiLanIpv4(targetStationIp: String?): String? {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            val nets = cm.allNetworks
            for (net in nets) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
                val lp = cm.getLinkProperties(net) ?: continue
                val v4List = lp.linkAddresses.mapNotNull { it.address as? Inet4Address }
                    .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                val prefixMatch = targetStationIp?.substringBeforeLast('.')?.let { pref ->
                    v4List.firstOrNull { it.hostAddress?.startsWith("$pref.") == true }
                }
                val chosen = prefixMatch ?: v4List.firstOrNull()
                if (chosen?.hostAddress != null) return chosen.hostAddress
            }
        }
        return runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
            for (ni in ifaces) {
                if (!ni.isUp || ni.isLoopback) continue
                val n = ni.name.lowercase()
                if (n.contains("tun") || n.contains("rmnet") || n.contains("ccmni") || n.contains("ppp")) continue
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress && addr.isSiteLocalAddress) {
                        return@runCatching addr.hostAddress
                    }
                }
            }
            null
        }.getOrNull()
    }

    fun resetPinAndConnect(station: DiscoveredStation) {
        store.clearStationSpkiPin(station.deviceId)
        connect(station)
    }

    fun connect(station: DiscoveredStation) {
        scope.launch {
            disconnectInternal(clearQueue = false)
            _state.value = _state.value.copy(
                connectedStation = station,
                status = StationConnStatus.CONNECTING,
                suggestBluetoothFallback = false,
                lastError = null
            )
            val tok = fetchGlagolToken(station.deviceId, station.platform)
            if (tok.isNullOrBlank()) {
                _state.value = _state.value.copy(
                    status = StationConnStatus.ERROR,
                    lastError = "Не удалось получить Glagol-токен. Проверьте вход в Яндекс (ЯМ)."
                )
                return@launch
            }
            currentToken = tok
            tokenFetchedAtMs = System.currentTimeMillis()
            acquirePowerLocks()
            runCatching { httpServer.start() }

            val client = buildStationWsClient(station.deviceId)
            val req = Request.Builder().url("wss://${station.lanIp}:${station.port}").build()
            webSocket = client.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(ws: WebSocket, response: Response) {
                    scope.launch {
                        _state.value = _state.value.copy(status = StationConnStatus.CONNECTED, lastError = null)
                        sendPayload(StationProtocol.buildControlPayload("softwareVersion"))
                        startHeartbeat()
                        val q = _state.value.activeQueue
                        val idx = _state.value.activeIndex
                        if (q.isNotEmpty() && idx in q.indices) {
                            playTrackAtIndex(idx)
                        }
                    }
                }

                override fun onMessage(ws: WebSocket, text: String) {
                    scope.launch { handleIncomingState(text) }
                }

                override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                    ws.close(1000, null)
                }

                override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                    scope.launch {
                        val isPin = t is StationPinMismatchException || t.cause is StationPinMismatchException ||
                            (t is SSLPeerUnverifiedException && store.getStationSpkiPin(station.deviceId) != null)
                        DiagnosticsLog.record("STATION_WS", t.message ?: "ws fail")
                        heartbeatJob?.cancel()
                        watchdogJob?.cancel()
                        _state.value = _state.value.copy(
                            status = if (isPin) StationConnStatus.PIN_MISMATCH else StationConnStatus.ERROR,
                            lastError = if (isPin) "Ключ Станции изменился — сбросьте пин и переподключитесь" else (t.message ?: "Потеряно соединение со Станцией")
                        )
                    }
                }
            })
        }
    }

    fun disconnect() {
        scope.launch { disconnectInternal(clearQueue = true) }
    }

    private fun disconnectInternal(clearQueue: Boolean) {
        heartbeatJob?.cancel()
        watchdogJob?.cancel()
        castGeneration++
        runCatching { webSocket?.close(1000, "bye") }
        webSocket = null
        httpServer.stop()
        releasePowerLocks()
        pendingSeekSec = -1L
        pendingSeekTrackId = null
        lastStatusObserved = "idle"
        lastProgressObserved = 0.0
        lastDurationObserved = 0.0
        _state.value = _state.value.copy(
            connectedStation = if (clearQueue) null else _state.value.connectedStation,
            status = StationConnStatus.DISCONNECTED,
            activeQueue = if (clearQueue) emptyList() else _state.value.activeQueue,
            activeIndex = if (clearQueue) -1 else _state.value.activeIndex,
            suggestBluetoothFallback = false
        )
    }

    fun playQueue(tracks: List<TrackItem>, startIndex: Int, initialSeekSec: Long = 0L) {
        val playable = tracks.filter { it.isPlayableOffline && !it.localPath.isNullOrBlank() }
        if (playable.isEmpty()) return
        val clampedIdx = startIndex.coerceIn(0, playable.lastIndex)
        scope.launch {
            pendingSeekSec = if (initialSeekSec > 0L) initialSeekSec else -1L
            pendingSeekTrackId = if (initialSeekSec > 0L) playable[clampedIdx].id else null
            _state.value = _state.value.copy(activeQueue = playable, activeIndex = clampedIdx, suggestBluetoothFallback = false)
            if (_state.value.status == StationConnStatus.CONNECTED) {
                playTrackAtIndex(clampedIdx)
            }
        }
    }

    private suspend fun ensureFreshGlagolToken(): Boolean {
        val st = _state.value.connectedStation ?: return false
        val age = System.currentTimeMillis() - tokenFetchedAtMs
        if (currentToken.isNotBlank() && age < 180_000L) return true
        val refreshed = fetchGlagolToken(st.deviceId, st.platform)
        if (!refreshed.isNullOrBlank()) {
            currentToken = refreshed
            tokenFetchedAtMs = System.currentTimeMillis()
            return true
        }
        return currentToken.isNotBlank()
    }

    private suspend fun playTrackAtIndex(index: Int) {
        val station = _state.value.connectedStation ?: return
        val queue = _state.value.activeQueue
        if (index !in queue.indices) return
        val track = queue[index]
        val path = track.localPath
        val isContentUri = path?.startsWith("content://") == true
        val file = if (!path.isNullOrBlank() && !isContentUri) File(path) else null
        if (path.isNullOrBlank() || (!isContentUri && (file == null || !file.isFile))) {
            _state.value = _state.value.copy(lastError = "Файл не найден локально: ${track.title}")
            return
        }
        val ext = (track.localExt ?: file?.extension ?: "mp3").lowercase().ifBlank { "mp3" }
        val gen = ++castGeneration
        if (track.id != pendingSeekTrackId) {
            pendingSeekSec = -1L
            pendingSeekTrackId = null
        }
        lastAudioPlayAtMs = System.currentTimeMillis()
        lastStatusObserved = "loading"
        lastProgressObserved = 0.0
        lastDurationObserved = track.durationSec.toDouble()
        _state.value = _state.value.copy(activeIndex = index, suggestBluetoothFallback = false, lastError = null)

        if (!StationProtocol.isStationNativeFormat(ext)) {
            _state.value = _state.value.copy(
                suggestBluetoothFallback = station.supportsBluetoothSink,
                lastError = if (station.supportsBluetoothSink) {
                    "Формат .$ext не поддерживается по Wi-Fi — переключитесь на Bluetooth Станции"
                } else {
                    "Формат .$ext не поддерживается этой Станцией (нужен MP3/M4A/FLAC)"
                }
            )
            return
        }

        ensureFreshGlagolToken()
        val lanIp = getWifiLanIpv4(station.lanIp)
        if (lanIp.isNullOrBlank()) {
            _state.value = _state.value.copy(lastError = "Не определён локальный Wi-Fi IP телефона")
            return
        }
        val trackKey = "tr_${gen}_${sha256Hex(track.id).take(10)}"
        val registered = if (isContentUri) {
            httpServer.registerContentUri(trackKey, android.net.Uri.parse(path))
        } else {
            httpServer.registerTrack(trackKey, file!!)
        }
        if (!registered) {
            _state.value = _state.value.copy(lastError = "Файл вне безопасного каталога")
            return
        }
        val url = httpServer.buildTrackUrl(lanIp, trackKey, ext)
        val payload = StationProtocol.buildAudioPlayPayload(
            streamUrl = url,
            ext = ext,
            streamId = "ta_${gen}_${track.id}",
            title = track.title,
            artist = track.artist,
            coverUrl = track.coverUrl
        )
        sendPayload(payload)

        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            delay(7500L)
            if (gen == castGeneration && lastStatusObserved != "playing") {
                _state.value = _state.value.copy(
                    suggestBluetoothFallback = station.supportsBluetoothSink,
                    lastError = "Станция не начала воспроизведение по Wi-Fi (проверьте Яндекс Плюс / изоляцию Wi-Fi)"
                )
            }
        }
    }

    private suspend fun handleIncomingState(rawJson: String) {
        val (ps, authInvalid) = StationProtocol.parseStationStateMessage(rawJson)
        if (authInvalid) {
            DiagnosticsLog.record("STATION_AUTH", "AUTH_TOKEN_INVALID -> refreshing token")
            tokenFetchedAtMs = 0L
            ensureFreshGlagolToken()
            return
        }
        if (ps == null) return
        val prevStatus = lastStatusObserved
        val prevProgress = lastProgressObserved
        val prevDur = if (lastDurationObserved > 0.0) lastDurationObserved else ps.durationSec
        lastStatusObserved = ps.status
        lastProgressObserved = ps.progressSec
        if (ps.durationSec > 0.0) lastDurationObserved = ps.durationSec

        val curGen = castGeneration
        _state.value = _state.value.copy(
            playerState = ps,
            suggestBluetoothFallback = if (ps.status == "playing") false else _state.value.suggestBluetoothFallback
        )
        if (ps.status == "playing" && pendingSeekSec > 0L &&
            curGen == castGeneration &&
            (System.currentTimeMillis() - lastAudioPlayAtMs) >= 600L
        ) {
            val s = pendingSeekSec
            pendingSeekSec = -1L
            pendingSeekTrackId = null
            sendSeekSec(s)
        }

        val queue = _state.value.activeQueue
        val idx = _state.value.activeIndex
        if (idx !in queue.indices || idx + 1 >= queue.size) return

        val elapsedSinceStart = System.currentTimeMillis() - lastAudioPlayAtMs
        if (elapsedSinceStart < 3000L) return

        val finishedByEnd = prevDur > 8.0 && ps.status == "playing" && ps.progressSec >= prevDur - 0.8
        val finishedByIdle = prevStatus == "playing" && ps.status in setOf("idle", "stop", "stopped") &&
            prevProgress > 3.0 && (prevDur <= 0.0 || prevProgress >= prevDur * 0.55 || prevProgress >= prevDur - 2.5)
        if ((finishedByEnd || finishedByIdle) && curGen == castGeneration) {
            playTrackAtIndex(idx + 1)
        }
    }

    fun sendPlay() = scope.launch { sendPayload(StationProtocol.buildControlPayload("play")) }
    fun sendPause() = scope.launch { sendPayload(StationProtocol.buildControlPayload("stop")) }
    fun sendNext() = scope.launch {
        val cur = _state.value.activeIndex
        val q = _state.value.activeQueue
        if (cur + 1 in q.indices) playTrackAtIndex(cur + 1)
        else sendPayload(StationProtocol.buildControlPayload("next"))
    }
    fun sendPrev() = scope.launch {
        val cur = _state.value.activeIndex
        val q = _state.value.activeQueue
        if (cur - 1 in q.indices) playTrackAtIndex(cur - 1)
        else sendPayload(StationProtocol.buildControlPayload("prev"))
    }
    fun sendSeekSec(posSec: Long) = scope.launch { sendPayload(StationProtocol.buildRewindPayload(posSec)) }
    fun sendVolume(vol01: Double) = scope.launch { sendPayload(StationProtocol.buildSetVolumePayload(vol01)) }
    fun enableStationBluetooth() = scope.launch {
        sendPayload(StationProtocol.buildSendTextPayload("включи bluetooth"))
    }

    private fun sendPayload(payload: JsonObject) {
        val ws = webSocket ?: return
        if (currentToken.isBlank()) return
        lastSentTimeMs = StationProtocol.monotonicSentTime(System.currentTimeMillis(), lastSentTimeMs)
        val env = StationProtocol.buildEnvelope(
            conversationToken = currentToken,
            requestId = UUID.randomUUID().toString(),
            sentTimeMs = lastSentTimeMs,
            payloadJsonObj = payload
        )
        ws.send(env)
    }

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (_state.value.status == StationConnStatus.CONNECTED) {
                delay(4000L)
                sendPayload(StationProtocol.buildControlPayload("ping"))
            }
        }
    }

    private fun acquirePowerLocks() {
        if (wakeLock == null) {
            val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TuneArk:StationCast")?.apply {
                setReferenceCounted(false)
            }
        }
        runCatching { if (wakeLock?.isHeld == false) wakeLock?.acquire(4 * 3600_000L) }
        if (wifiLock == null) {
            val wm = app.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL
            wifiLock = wm?.createWifiLock(mode, "TuneArk:StationWifi")?.apply { setReferenceCounted(false) }
        }
        runCatching { if (wifiLock?.isHeld == false) wifiLock?.acquire() }
    }

    private fun releasePowerLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
    }

    fun release() {
        scope.launch { disconnectInternal(clearQueue = true) }
        castExecutor.shutdown()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))
}
