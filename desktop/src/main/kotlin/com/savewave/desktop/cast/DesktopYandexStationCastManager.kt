package com.savewave.desktop.cast

import com.savewave.app.cast.FileCastMediaSource
import com.savewave.app.cast.LanCastDevice
import com.savewave.app.cast.LanCastProtocol
import com.savewave.app.cast.LanCastTrackRef
import com.savewave.app.cast.LanMediaStreamServer
import com.savewave.app.cast.MdnsCastDiscovery
import com.savewave.app.network.DiagnosticsLog
import com.savewave.app.station.DiscoveredStation
import com.savewave.app.station.QuasarSpeaker
import com.savewave.app.station.StationProtocol
import com.savewave.app.sync.LanDiscovery
import com.savewave.desktop.DesktopTrackStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.File
import java.net.Proxy
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

class DesktopStationPinMismatchException(message: String) : CertificateException(message)

class DesktopYandexStationCastManager(
    private val store: DesktopTrackStore,
    private val mediaServer: LanMediaStreamServer,
    private val cloudClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()
) {
    private val sessionLock = Any()
    private var webSocket: WebSocket? = null
    private var activeDeviceId: String? = null
    private var currentToken: String = ""
    private var lastSentTimeMs: Long = 0L

    suspend fun discoverStations(timeoutMs: Int = 3000): List<LanCastDevice> = withContext(Dispatchers.IO) {
        val cloudSpeakers = fetchDeviceList()
        val byId = cloudSpeakers.associateBy { it.deviceId }
        val lanStations = MdnsCastDiscovery.discoverYandexStations(timeoutMs)
        lanStations.map { st ->
            val cloud = byId[st.deviceId]
            val name = cloud?.name?.ifBlank { st.name } ?: st.name
            val platform = cloud?.platform?.ifBlank { st.platform } ?: st.platform
            LanCastDevice(
                id = "station:${st.deviceId}",
                name = name,
                protocol = LanCastProtocol.YANDEX_STATION,
                host = st.lanIp,
                port = st.port,
                controlUrl = st.deviceId,
                modelName = platform
            )
        }
    }

    suspend fun playFile(device: LanCastDevice, file: File, ref: LanCastTrackRef): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val deviceId = device.controlUrl.ifBlank { device.id.removePrefix("station:") }
                val platform = device.modelName
                val localIp = LanDiscovery.findLanIpv4ForPeer(device.host)
                    ?: error("Не найден локальный IPv4 в одной сети со Станцией (${device.host})")
                val streamUrl = mediaServer.registerSingleTrack(localIp, ref.id, FileCastMediaSource(file))
                    ?: error("Не удалось запустить локальный HTTP-поток")

                val glagolToken = fetchGlagolToken(deviceId, platform)
                    ?: error("Не удалось получить Glagol-токен. Войдите в Яндекс Музыку в настройках.")

                val ws = connectWebSocket(deviceId, device.host, device.port, glagolToken)
                val now = System.currentTimeMillis()
                val sentTime = synchronized(sessionLock) {
                    val prev = webSocket
                    if (prev != null && prev !== ws) runCatching { prev.close(1000, "switch") }
                    webSocket = ws
                    activeDeviceId = deviceId
                    currentToken = glagolToken
                    lastSentTimeMs = StationProtocol.monotonicSentTime(now, lastSentTimeMs)
                    lastSentTimeMs
                }
                val ext = file.extension.lowercase().ifBlank { ref.ext }
                val payload = StationProtocol.buildAudioPlayPayload(
                    streamUrl = streamUrl,
                    ext = ext,
                    streamId = ref.id,
                    title = ref.title,
                    artist = ref.artist
                )
                val envelope = StationProtocol.buildEnvelope(
                    conversationToken = glagolToken,
                    sentTimeMs = sentTime,
                    payloadJsonObj = payload
                )
                if (!ws.send(envelope)) error("Не удалось отправить команду воспроизведения на Станцию")
                Unit
            }
        }

    fun stopAndDisconnect() {
        synchronized(sessionLock) {
            val ws = webSocket
            val tok = currentToken
            if (ws != null && tok.isNotBlank()) {
                val st = StationProtocol.monotonicSentTime(System.currentTimeMillis(), lastSentTimeMs)
                lastSentTimeMs = st
                runCatching {
                    ws.send(StationProtocol.buildEnvelope(tok, sentTimeMs = st, payloadJsonObj = StationProtocol.buildControlPayload("stop")))
                }
            }
            runCatching { ws?.close(1000, "bye") }
            webSocket = null
            activeDeviceId = null
            currentToken = ""
        }
    }

    fun resetPin(deviceId: String) {
        val clean = deviceId.removePrefix("station:")
        store.saveSecrets { s -> s.copy(stationSpkiPins = s.stationSpkiPins - clean) }
    }

    private fun fetchDeviceList(): List<QuasarSpeaker> {
        val token = store.loadSecrets().ymOAuthToken.trim()
        if (token.isBlank()) return emptyList()
        val req = Request.Builder()
            .url("https://quasar.yandex.net/glagol/device_list")
            .header("Accept", "application/json")
            .header("Authorization", "OAuth $token")
            .build()
        return runCatching {
            cloudClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    DiagnosticsLog.record("DESKTOP_STATION", "device_list HTTP ${resp.code}")
                    emptyList()
                } else {
                    StationProtocol.parseDeviceListJson(resp.body?.string().orEmpty())
                }
            }
        }.getOrElse {
            DiagnosticsLog.record("DESKTOP_STATION", it.message ?: "device_list error")
            emptyList()
        }
    }

    private fun fetchGlagolToken(deviceId: String, platform: String): String? {
        val token = store.loadSecrets().ymOAuthToken.trim()
        if (token.isBlank()) return null
        val url = "https://quasar.yandex.net/glagol/token".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("device_id", deviceId)
            .apply { if (platform.isNotBlank()) addQueryParameter("platform", platform) }
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Authorization", "OAuth $token")
            .build()
        return runCatching {
            cloudClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    DiagnosticsLog.record("DESKTOP_STATION", "glagol/token HTTP ${resp.code}")
                    null
                } else {
                    StationProtocol.parseGlagolTokenJson(resp.body?.string().orEmpty())
                }
            }
        }.getOrNull()
    }

    private suspend fun connectWebSocket(
        deviceId: String,
        host: String,
        port: Int,
        glagolToken: String
    ): WebSocket {
        val current = synchronized(sessionLock) {
            if (activeDeviceId == deviceId && webSocket != null && currentToken == glagolToken) webSocket else null
        }
        if (current != null) return current

        val client = buildStationWsClient(deviceId)
        val req = Request.Builder().url("wss://$host:$port").build()
        return suspendCancellableCoroutine { cont ->
            var wsRef: WebSocket? = null
            wsRef = client.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(ws: WebSocket, response: Response) {
                    if (cont.isActive) cont.resume(ws)
                }

                override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                    DiagnosticsLog.record("DESKTOP_STATION_WS", t.message ?: "ws fail")
                    synchronized(sessionLock) {
                        if (webSocket === ws) {
                            webSocket = null
                            activeDeviceId = null
                            currentToken = ""
                        }
                    }
                    if (cont.isActive) cont.resumeWith(Result.failure(t))
                }

                override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                    synchronized(sessionLock) {
                        if (webSocket === ws) {
                            webSocket = null
                            activeDeviceId = null
                            currentToken = ""
                        }
                    }
                }
            })
            cont.invokeOnCancellation { runCatching { wsRef?.cancel() } }
        }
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
                val spkiSha = sha256Hex(chain[0].publicKey.encoded)
                val pinned = store.loadSecrets().stationSpkiPins[deviceId]
                val sysValid = runCatching { sysTm.checkServerTrusted(chain, authType); true }.getOrDefault(false)
                if (sysValid) {
                    if (pinned == null) {
                        store.saveSecrets { s -> s.copy(stationSpkiPins = s.stationSpkiPins + (deviceId to spkiSha)) }
                    }
                    return
                }
                if (pinned == null) {
                    store.saveSecrets { s -> s.copy(stationSpkiPins = s.stationSpkiPins + (deviceId to spkiSha)) }
                    return
                }
                if (!MessageDigest.isEqual(pinned.toByteArray(Charsets.UTF_8), spkiSha.toByteArray(Charsets.UTF_8))) {
                    throw DesktopStationPinMismatchException("Сертификат Станции изменился (возможна подмена)")
                }
            }
        }
        val sslCtx = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(pinTm), SecureRandom())
        }
        val hostVerifier = HostnameVerifier { _, session ->
            val leaf = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull()
                ?: return@HostnameVerifier false
            val pinned = store.loadSecrets().stationSpkiPins[deviceId] ?: return@HostnameVerifier false
            val presented = sha256Hex(leaf.publicKey.encoded)
            MessageDigest.isEqual(pinned.toByteArray(Charsets.UTF_8), presented.toByteArray(Charsets.UTF_8))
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

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
