package com.savewave.app.cast

import com.savewave.app.station.DiscoveredStation
import com.savewave.app.sync.LanSyncProtocol
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

data class CastWireMessage(
    val protocolVersion: Int = 0,
    val sourceId: String,
    val destinationId: String,
    val namespace: String,
    val payloadType: Int = 0,
    val payloadUtf8: String
)

object CastV2Protobuf {
    private const val MAX_FRAME_BYTES = 262_144

    fun encode(msg: CastWireMessage): ByteArray {
        val out = ByteArrayOutputStream(msg.payloadUtf8.length + 128)
        writeTag(out, 1, 0); writeVarint(out, msg.protocolVersion.toLong())
        writeString(out, 2, msg.sourceId)
        writeString(out, 3, msg.destinationId)
        writeString(out, 4, msg.namespace)
        writeTag(out, 5, 0); writeVarint(out, msg.payloadType.toLong())
        if (msg.payloadType == 0) writeString(out, 6, msg.payloadUtf8)
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): CastWireMessage {
        var idx = 0
        var proto = 0
        var src = ""
        var dst = ""
        var ns = ""
        var pType = 0
        var payload = ""
        while (idx < bytes.size) {
            val (tag, nextIdx) = readVarint(bytes, idx)
            idx = nextIdx
            val field = (tag ushr 3).toInt()
            val wire = (tag and 7L).toInt()
            when (wire) {
                0 -> {
                    val (v, ni) = readVarint(bytes, idx); idx = ni
                    when (field) {
                        1 -> proto = v.toInt()
                        5 -> pType = v.toInt()
                    }
                }
                2 -> {
                    val (lenLong, ni) = readVarint(bytes, idx)
                    val len = lenLong.toInt()
                    require(len >= 0 && ni + len <= bytes.size) { "Invalid Cast wire length" }
                    val str = String(bytes, ni, len, Charsets.UTF_8)
                    idx = ni + len
                    when (field) {
                        2 -> src = str
                        3 -> dst = str
                        4 -> ns = str
                        6 -> payload = str
                    }
                }
                5 -> idx += 4
                1 -> idx += 8
                else -> error("Unsupported protobuf wire type $wire")
            }
        }
        return CastWireMessage(proto, src, dst, ns, pType, payload)
    }

    fun writeFramed(dos: DataOutputStream, msg: CastWireMessage) {
        val body = encode(msg)
        dos.writeInt(body.size)
        dos.write(body)
        dos.flush()
    }

    fun readFramed(dis: DataInputStream): CastWireMessage {
        val len = dis.readInt()
        require(len in 1..MAX_FRAME_BYTES) { "Invalid Cast frame length: $len" }
        val buf = ByteArray(len)
        dis.readFully(buf)
        return decode(buf)
    }

    private fun writeTag(out: ByteArrayOutputStream, field: Int, wireType: Int) =
        writeVarint(out, ((field shl 3) or wireType).toLong())

    private fun writeString(out: ByteArrayOutputStream, field: Int, s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        writeTag(out, field, 2)
        writeVarint(out, b.size.toLong())
        out.write(b)
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt()); return
            }
            out.write(((v.toInt() and 0x7F) or 0x80))
            v = v ushr 7
        }
    }

    private fun readVarint(bytes: ByteArray, start: Int): Pair<Long, Int> {
        var res = 0L
        var shift = 0
        var i = start
        while (i < bytes.size && shift < 64) {
            val b = bytes[i++].toInt() and 0xFF
            res = res or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return res to i
            shift += 7
        }
        error("Malformed varint")
    }
}

object MdnsCastDiscovery {
    private const val MDNS_ADDR = "224.0.0.251"
    private const val MDNS_PORT = 5353
    private const val SERVICE = "_googlecast._tcp.local"
    private const val YANDEX_SERVICE = "_yandexio._tcp.local"

    data class MdnsBrowseResult(
        val srvTargets: Map<String, Pair<String, Int>>,
        val txtProps: Map<String, Map<String, String>>,
        val hostIps: Map<String, String>
    )

    suspend fun discover(timeoutMs: Int = 2200): List<LanCastDevice> = withContext(Dispatchers.IO) {
        val browse = browseService(SERVICE, timeoutMs)
        val out = LinkedHashMap<String, LanCastDevice>()
        for ((inst, targetPort) in browse.srvTargets) {
            val (targetHost, port) = targetPort
            val ip = browse.hostIps[targetHost.lowercase()] ?: continue
            if (!LanSyncProtocol.isLanIpv4(ip) || port !in 1..65535) continue
            val txt = browse.txtProps[inst].orEmpty()
            val fn = txt["fn"]?.takeIf { it.isNotBlank() } ?: inst.substringBefore("._googlecast").ifBlank { "Chromecast ($ip)" }
            val md = txt["md"].orEmpty()
            val id = txt["id"]?.takeIf { it.isNotBlank() } ?: "$ip:$port"
            out.putIfAbsent("cast:$id", LanCastDevice(id = "cast:$id", name = fn, protocol = LanCastProtocol.GOOGLE_CAST, host = ip, port = port, modelName = md))
        }
        out.values.toList()
    }

    suspend fun discoverYandexStations(timeoutMs: Int = 3000): List<DiscoveredStation> = withContext(Dispatchers.IO) {
        val browse = browseService(YANDEX_SERVICE, timeoutMs)
        val out = LinkedHashMap<String, DiscoveredStation>()
        for ((inst, targetPort) in browse.srvTargets) {
            val (targetHost, srvPort) = targetPort
            val ip = browse.hostIps[targetHost.lowercase()] ?: continue
            if (!LanSyncProtocol.isLanIpv4(ip)) continue
            val txt = browse.txtProps[inst].orEmpty()
            val devId = txt["deviceId"]?.trim()?.takeIf { it.isNotBlank() }
                ?: inst.substringBefore("._yandexio").removePrefix("YandexIOReceiver-").trim()
            if (devId.isBlank()) continue
            val platform = txt["platform"]?.trim().orEmpty()
            val port = if (srvPort in 1..65535) srvPort else 1961
            out.putIfAbsent(
                devId,
                DiscoveredStation(
                    deviceId = devId,
                    name = "Станция ${devId.takeLast(6)}",
                    platform = platform,
                    lanIp = ip,
                    port = port
                )
            )
        }
        out.values.toList()
    }

    private fun enumerateMdnsInterfaces(): List<Pair<NetworkInterface, Inet4Address>> {
        val out = ArrayList<Pair<NetworkInterface, Inet4Address>>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual || !nif.supportsMulticast()) continue
                val n = nif.name.lowercase()
                if (n.contains("utun") || n.startsWith("tun") || n.startsWith("tap") || n.startsWith("ppp") ||
                    n.startsWith("wg") || n.startsWith("docker") || n.startsWith("veth")
                ) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (a is Inet4Address && !a.isLoopbackAddress && LanSyncProtocol.isLanIpv4(a.hostAddress)) {
                        out += nif to a
                        break
                    }
                }
            }
        }
        return out
    }

    suspend fun browseService(service: String, timeoutMs: Int = 2200): MdnsBrowseResult = withContext(Dispatchers.IO) {
        val srvTargets = LinkedHashMap<String, Pair<String, Int>>()
        val txtProps = LinkedHashMap<String, Map<String, String>>()
        val hostIps = LinkedHashMap<String, String>()
        val lock = Any()
        val ifaces = enumerateMdnsInterfaces()
        val group = InetAddress.getByName(MDNS_ADDR)
        val groupSockAddr = InetSocketAddress(group, MDNS_PORT)
        val queryQu = buildPtrQuery(service, unicastResponse = true)
        val queryQm = buildPtrQuery(service, unicastResponse = false)
        val effectiveTimeout = timeoutMs.coerceIn(800, 6000)

        fun browseOnInterface(nif: NetworkInterface?, localAddr: Inet4Address?) {
            // 1. Ephemeral socket sending QU query (receives unicast replies directly, critical on macOS)
            val quSock = runCatching {
                if (localAddr != null) DatagramSocket(0, localAddr) else DatagramSocket()
            }.getOrNull()
            // 2. Multicast socket joined to 224.0.0.251:5353 (catches responders that reply via multicast)
            val mcSock = runCatching {
                MulticastSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(MDNS_PORT))
                    if (nif != null) {
                        runCatching { networkInterface = nif }
                        runCatching { joinGroup(groupSockAddr, nif) }
                    } else {
                        runCatching { joinGroup(groupSockAddr, null) }
                    }
                    soTimeout = 350
                }
            }.getOrNull()
            try {
                quSock?.use { sock ->
                    sock.soTimeout = 350
                    runCatching { sock.send(DatagramPacket(queryQu, queryQu.size, group, MDNS_PORT)) }
                    runCatching { mcSock?.send(DatagramPacket(queryQm, queryQm.size, group, MDNS_PORT)) }
                    val buf = ByteArray(8192)
                    val deadline = System.currentTimeMillis() + effectiveTimeout
                    var resent = false
                    while (System.currentTimeMillis() < deadline) {
                        if (!resent && deadline - System.currentTimeMillis() < effectiveTimeout / 2) {
                            resent = true
                            runCatching { sock.send(DatagramPacket(queryQu, queryQu.size, group, MDNS_PORT)) }
                        }
                        val pkt = DatagramPacket(buf, buf.size)
                        try {
                            sock.receive(pkt)
                            val senderIp = (pkt.address as? Inet4Address)?.hostAddress
                            if (senderIp != null && LanSyncProtocol.isLanIpv4(senderIp)) {
                                val raw = pkt.data.copyOfRange(pkt.offset, pkt.offset + pkt.length)
                                synchronized(lock) { parseMdnsResponse(raw, senderIp, srvTargets, txtProps, hostIps) }
                            }
                        } catch (_: Throwable) {
                        }
                        if (mcSock != null) {
                            val mcPkt = DatagramPacket(buf, buf.size)
                            try {
                                mcSock.receive(mcPkt)
                                val senderIp = (mcPkt.address as? Inet4Address)?.hostAddress
                                if (senderIp != null && LanSyncProtocol.isLanIpv4(senderIp)) {
                                    val raw = mcPkt.data.copyOfRange(mcPkt.offset, mcPkt.offset + mcPkt.length)
                                    synchronized(lock) { parseMdnsResponse(raw, senderIp, srvTargets, txtProps, hostIps) }
                                }
                            } catch (_: Throwable) {
                            }
                        }
                    }
                }
            } finally {
                if (mcSock != null) {
                    if (nif != null) runCatching { mcSock.leaveGroup(groupSockAddr, nif) }
                    runCatching { mcSock.close() }
                }
            }
        }

        if (ifaces.isEmpty()) {
            browseOnInterface(null, null)
        } else {
            coroutineScope {
                ifaces.map { (nif, addr) ->
                    async(Dispatchers.IO) { browseOnInterface(nif, addr) }
                }.awaitAll()
            }
        }
        MdnsBrowseResult(srvTargets, txtProps, hostIps)
    }

    internal fun buildPtrQuery(service: String, unicastResponse: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream(64)
        out.write(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        service.trimEnd('.').split('.').forEach { lbl ->
            val b = lbl.toByteArray(Charsets.UTF_8)
            out.write(b.size.coerceAtMost(63))
            out.write(b, 0, b.size.coerceAtMost(63))
        }
        out.write(0)
        // QTYPE=PTR(12), QCLASS=IN(1) with optional QU bit (0x8000) for unicast response
        val qClassHi = if (unicastResponse) 0x80.toByte() else 0x00.toByte()
        out.write(byteArrayOf(0, 12, qClassHi, 1))
        return out.toByteArray()
    }

    internal fun parseMdnsResponse(
        data: ByteArray,
        senderIp: String,
        srvTargets: MutableMap<String, Pair<String, Int>>,
        txtProps: MutableMap<String, Map<String, String>>,
        hostIps: MutableMap<String, String>
    ) {
        if (data.size < 12) return
        val qdCount = u16(data, 4)
        val totalRr = u16(data, 6) + u16(data, 8) + u16(data, 10)
        var pos = 12
        repeat(qdCount.coerceAtMost(32)) {
            val (_, nextPos) = readDnsName(data, pos) ?: return
            pos = nextPos + 4
            if (pos > data.size) return
        }
        repeat(totalRr.coerceAtMost(128)) {
            val (name, afterName) = readDnsName(data, pos) ?: return
            if (afterName + 10 > data.size) return
            val rType = u16(data, afterName)
            val rdLen = u16(data, afterName + 8)
            val rStart = afterName + 10
            val rEnd = rStart + rdLen
            if (rEnd > data.size) return
            when (rType) {
                1 -> if (rdLen == 4) { // A
                    val ip = "${data[rStart].toInt() and 0xFF}.${data[rStart + 1].toInt() and 0xFF}.${data[rStart + 2].toInt() and 0xFF}.${data[rStart + 3].toInt() and 0xFF}"
                    hostIps[name.lowercase()] = ip
                }
                33 -> if (rdLen >= 7) { // SRV
                    val port = u16(data, rStart + 4)
                    val target = readDnsName(data, rStart + 6)?.first
                    if (!target.isNullOrBlank()) {
                        srvTargets[name] = target to port
                        hostIps.putIfAbsent(target.lowercase(), senderIp)
                    }
                }
                16 -> { // TXT
                    val map = LinkedHashMap<String, String>()
                    var t = rStart
                    while (t < rEnd) {
                        val l = data[t++].toInt() and 0xFF
                        if (t + l > rEnd) break
                        val kv = String(data, t, l, Charsets.UTF_8)
                        t += l
                        val eq = kv.indexOf('=')
                        if (eq > 0) map[kv.substring(0, eq)] = kv.substring(eq + 1)
                    }
                    txtProps[name] = map
                }
            }
            pos = rEnd
        }
    }

    private fun readDnsName(data: ByteArray, start: Int): Pair<String, Int>? {
        val parts = ArrayList<String>()
        var pos = start
        var jumped = false
        var endPos = start
        var hops = 0
        val visited = HashSet<Int>()
        while (pos < data.size && hops < 32) {
            hops++
            val len = data[pos].toInt() and 0xFF
            if (len == 0) {
                if (!jumped) endPos = pos + 1
                return parts.joinToString(".") to endPos
            }
            if ((len and 0xC0) == 0xC0) {
                if (pos + 1 >= data.size) return null
                val ptr = ((len and 0x3F) shl 8) or (data[pos + 1].toInt() and 0xFF)
                if (!visited.add(ptr) || ptr >= data.size) return null
                if (!jumped) endPos = pos + 2
                pos = ptr
                jumped = true
            } else {
                pos++
                if (pos + len > data.size) return null
                parts += String(data, pos, len, Charsets.UTF_8)
                pos += len
                if (!jumped) endPos = pos
            }
        }
        return null
    }

    private fun u16(d: ByteArray, i: Int): Int = ((d[i].toInt() and 0xFF) shl 8) or (d[i + 1].toInt() and 0xFF)
}

data class CastMediaStatusUpdate(
    val isPlaying: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val volume01: Float?
)

class GoogleCastV2Client(
    private val onStatusUpdate: (CastMediaStatusUpdate) -> Unit = {},
    private val onDisconnected: (String?) -> Unit = {}
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val reqIdGen = AtomicInteger(1)
    private val connected = AtomicBoolean(false)

    private val sendLock = Any()
    private var socket: SSLSocket? = null
    private var dos: DataOutputStream? = null
    private var readerJob: Job? = null
    private var heartbeatJob: Job? = null

    @Volatile private var transportId: String? = null
    private val mediaSessionId = AtomicLong(0L)
    private val pendingReplies = ConcurrentHashMap<Int, CompletableFuture<JsonObject>>()

    suspend fun connect(device: LanCastDevice): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            disconnect()
            require(LanSyncProtocol.isLanIpv4(device.host) && device.port in 1..65535) { "Некорректный LAN-адрес Cast" }
            val sslCtx = SSLContext.getInstance("TLS")
            // Cast devices present self-signed ephemeral/device certificates on port 8009.
            // Scoped strictly to this single Cast socket; never installed globally.
            val perSocketTrust = arrayOf<javax.net.ssl.TrustManager>(object : X509TrustManager {
                override fun checkClientTrusted(c: Array<X509Certificate>, a: String) {}
                override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            })
            sslCtx.init(null, perSocketTrust, SecureRandom())
            val sock = sslCtx.socketFactory.createSocket() as SSLSocket
            sock.soTimeout = 15_000
            sock.connect(InetSocketAddress(InetAddress.getByName(device.host), device.port), 4_000)
            sock.startHandshake()

            socket = sock
            dos = DataOutputStream(sock.getOutputStream())
            connected.set(true)

            sendRaw(NS_CONN, "receiver-0", buildJsonObject { put("type", "CONNECT") }.toString())
            val dis = DataInputStream(sock.getInputStream())
            readerJob = scope.launch { readLoop(dis) }
            heartbeatJob = scope.launch {
                while (isActive && connected.get()) {
                    delay(4_500L)
                    if (!connected.get()) break
                    runCatching { sendRaw(NS_HEARTBEAT, "receiver-0", """{"type":"PING"}""") }
                }
            }
        }
    }

    suspend fun loadAndPlay(mediaUrl: String, track: LanCastTrackRef): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(connected.get()) { "Cast не подключён" }
            val tid = ensureReceiverAppLaunched()
            val loadReq = buildJsonObject {
                val rid = reqIdGen.getAndIncrement()
                put("requestId", rid)
                put("type", "LOAD")
                put("autoplay", true)
                put("currentTime", 0)
                put("media", buildJsonObject {
                    put("contentId", mediaUrl)
                    put("streamType", "BUFFERED")
                    put("contentType", track.mimeType)
                    if (track.durationSec > 0L) put("duration", track.durationSec.toDouble())
                    put("metadata", buildJsonObject {
                        put("metadataType", 3)
                        put("title", track.title)
                        put("artist", track.artist)
                        track.album?.let { put("albumName", it) }
                    })
                })
            }
            val rid = loadReq["requestId"]!!.jsonPrimitive.intOrNull ?: 0
            val fut = CompletableFuture<JsonObject>()
            pendingReplies[rid] = fut
            val reply = try {
                sendRaw(NS_MEDIA, tid, loadReq.toString())
                fut.get(8, TimeUnit.SECONDS)
            } finally {
                pendingReplies.remove(rid)
            }
            if (reply["type"]?.jsonPrimitive?.contentOrNull == "LOAD_FAILED") {
                error("Cast не смог открыть медиапоток")
            }
        }
    }

    suspend fun sendMediaCommand(type: String, currentTimeSec: Double? = null): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val tid = transportId ?: error("Cast медиа-сессия не активна")
            val msid = mediaSessionId.get()
            if (msid <= 0L) error("Трек ещё не загружен на Cast")
            val obj = buildJsonObject {
                put("requestId", reqIdGen.getAndIncrement())
                put("type", type)
                put("mediaSessionId", msid)
                if (currentTimeSec != null) put("currentTime", currentTimeSec)
            }
            sendRaw(NS_MEDIA, tid, obj.toString())
        }
    }

    suspend fun setVolume(volume01: Float): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val obj = buildJsonObject {
                put("requestId", reqIdGen.getAndIncrement())
                put("type", "SET_VOLUME")
                put("volume", buildJsonObject { put("level", volume01.coerceIn(0f, 1f).toDouble()) })
            }
            sendRaw(NS_RECEIVER, "receiver-0", obj.toString())
        }
    }

    private fun ensureReceiverAppLaunched(): String {
        transportId?.takeIf { it.isNotBlank() }?.let { return it }
        val rid = reqIdGen.getAndIncrement()
        val fut = CompletableFuture<JsonObject>()
        pendingReplies[rid] = fut
        val launch = buildJsonObject {
            put("requestId", rid)
            put("type", "LAUNCH")
            put("appId", DEFAULT_MEDIA_RECEIVER_APP_ID)
        }
        val reply = try {
            sendRaw(NS_RECEIVER, "receiver-0", launch.toString())
            fut.get(8, TimeUnit.SECONDS)
        } finally {
            pendingReplies.remove(rid)
        }
        val apps = reply["status"]?.jsonObject?.get("applications")?.jsonArray
        val firstApp = apps?.firstOrNull()?.jsonObject
        val tid = firstApp?.get("transportId")?.jsonPrimitive?.contentOrNull
            ?: error("Cast не запустил DefaultMediaReceiver")
        transportId = tid
        sendRaw(NS_CONN, tid, """{"type":"CONNECT"}""")
        return tid
    }

    private fun readLoop(dis: DataInputStream) {
        try {
            while (connected.get()) {
                val msg = CastV2Protobuf.readFramed(dis)
                if (msg.namespace == NS_HEARTBEAT && msg.payloadUtf8.contains("\"PING\"")) {
                    runCatching { sendRaw(NS_HEARTBEAT, "receiver-0", """{"type":"PONG"}""") }
                    continue
                }
                if (msg.namespace == NS_CONN && msg.payloadUtf8.contains("\"CLOSE\"")) {
                    onDisconnected("Cast закрыл соединение")
                    break
                }
                if (msg.payloadType == 0 && msg.payloadUtf8.isNotBlank()) {
                    handleJsonPayload(msg.namespace, msg.payloadUtf8)
                }
            }
        } catch (t: Throwable) {
            if (connected.get()) onDisconnected(t.message ?: "Соединение Cast прервано")
        } finally {
            disconnect()
        }
    }

    private fun handleJsonPayload(ns: String, raw: String) {
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
        val rid = obj["requestId"]?.jsonPrimitive?.intOrNull
        if (rid != null && rid > 0) {
            pendingReplies.remove(rid)?.complete(obj)
        }
        if (ns == NS_RECEIVER && obj["type"]?.jsonPrimitive?.contentOrNull == "RECEIVER_STATUS") {
            val vol = obj["status"]?.jsonObject?.get("volume")?.jsonObject?.get("level")?.jsonPrimitive?.contentOrNull?.toFloatOrNull()
            val apps = obj["status"]?.jsonObject?.get("applications")?.jsonArray
            val activeTid = apps?.firstOrNull()?.jsonObject?.get("transportId")?.jsonPrimitive?.contentOrNull
            if (!activeTid.isNullOrBlank()) transportId = activeTid
            if (vol != null) onStatusUpdate(CastMediaStatusUpdate(false, 0L, 0L, vol))
        } else if (ns == NS_MEDIA && obj["type"]?.jsonPrimitive?.contentOrNull == "MEDIA_STATUS") {
            val first = obj["status"]?.jsonArray?.firstOrNull()?.jsonObject ?: return
            first["mediaSessionId"]?.jsonPrimitive?.longOrNull?.let { if (it > 0L) mediaSessionId.set(it) }
            val state = first["playerState"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val curSec = first["currentTime"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: 0.0
            val durSec = first["media"]?.jsonObject?.get("duration")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: 0.0
            onStatusUpdate(
                CastMediaStatusUpdate(
                    isPlaying = state == "PLAYING" || state == "BUFFERING",
                    positionMs = (curSec * 1000.0).toLong().coerceAtLeast(0L),
                    durationMs = (durSec * 1000.0).toLong().coerceAtLeast(0L),
                    volume01 = null
                )
            )
        }
    }

    private fun sendRaw(namespace: String, destId: String, payloadJson: String) {
        synchronized(sendLock) {
            val out = dos ?: error("Cast сокет не открыт")
            CastV2Protobuf.writeFramed(
                out,
                CastWireMessage(sourceId = "sender-0", destinationId = destId, namespace = namespace, payloadUtf8 = payloadJson)
            )
        }
    }

    fun disconnect() {
        connected.set(false)
        transportId = null
        mediaSessionId.set(0L)
        pendingReplies.values.forEach { it.cancel(true) }
        pendingReplies.clear()
        heartbeatJob?.cancel()
        readerJob?.cancel()
        heartbeatJob = null
        readerJob = null
        runCatching { socket?.close() }
        socket = null
        dos = null
    }

    companion object {
        const val DEFAULT_MEDIA_RECEIVER_APP_ID = "CC1AD845"
        private const val NS_CONN = "urn:x-cast:com.google.cast.tp.connection"
        private const val NS_HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
        private const val NS_RECEIVER = "urn:x-cast:com.google.cast.receiver"
        private const val NS_MEDIA = "urn:x-cast:com.google.cast.media"
    }
}
