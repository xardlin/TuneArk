package com.savewave.app.sync

import com.savewave.app.time.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-JVM UDP LAN discovery on port 47821.
 * Source IP is always taken from the UDP packet origin and validated as RFC1918 LAN IPv4.
 */
class LanDiscovery(
    private val deviceNameProvider: () -> String,
    private val clock: Clock = Clock.System
) {
    val instanceId: String = UUID.randomUUID().toString()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val peersMap = ConcurrentHashMap<String, LanPeerInfo>()
    private val _peers = MutableStateFlow<List<LanPeerInfo>>(emptyList())
    val peers: StateFlow<List<LanPeerInfo>> = _peers.asStateFlow()

    private val listening = AtomicBoolean(false)
    private val broadcasting = AtomicBoolean(false)
    private var listenSocket: DatagramSocket? = null
    private var listenThread: Thread? = null
    private var broadcastThread: Thread? = null

    fun startListener() {
        if (!listening.compareAndSet(false, true)) return
        listenThread = Thread({
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    soTimeout = 2_000
                    bind(InetSocketAddress(LanSyncProtocol.DISCOVERY_PORT))
                }
                listenSocket = sock
                val buf = ByteArray(2048)
                while (listening.get()) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        sock.receive(pkt)
                        val senderIp = pkt.address?.hostAddress
                        if (!LanSyncProtocol.isLanIpv4(senderIp)) continue
                        val raw = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8)
                        val msg = runCatching { json.decodeFromString<LanDiscoveryPacket>(raw) }.getOrNull() ?: continue
                        if (msg.magic != LanSyncProtocol.DISCOVERY_MAGIC) continue
                        if (msg.version != LanSyncProtocol.PROTOCOL_VERSION) continue
                        if (msg.instanceId.isBlank() || msg.instanceId == instanceId) continue
                        if (msg.syncPort !in 1..65535) continue

                        val now = clock.nowMs()
                        peersMap[msg.instanceId] = LanPeerInfo(
                            instanceId = msg.instanceId,
                            deviceName = msg.deviceName.take(40).ifBlank { "TuneArk" },
                            host = senderIp!!,
                            port = msg.syncPort,
                            trackCount = msg.trackCount.coerceAtLeast(0),
                            protocolVersion = msg.version,
                            lastSeenMs = now
                        )
                        pruneAndPublish(now)
                    } catch (_: Throwable) {
                        pruneAndPublish(clock.nowMs())
                    }
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { sock?.close() }
                listenSocket = null
                listening.set(false)
            }
        }, "TuneArkLanListen").apply {
            isDaemon = true
            start()
        }
    }

    fun startBroadcast(portProvider: () -> Int, trackCountProvider: () -> Int) {
        if (!broadcasting.compareAndSet(false, true)) return
        broadcastThread = Thread({
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket().apply { broadcast = true }
                while (broadcasting.get()) {
                    val syncPort = portProvider()
                    if (syncPort in 1..65535) {
                        val payload = json.encodeToString(
                            LanDiscoveryPacket(
                                instanceId = instanceId,
                                deviceName = deviceNameProvider().take(40),
                                syncPort = syncPort,
                                trackCount = trackCountProvider().coerceAtLeast(0)
                            )
                        ).toByteArray(Charsets.UTF_8)
                        val targets = resolveBroadcastAddresses()
                        for (addr in targets) {
                            runCatching {
                                sock.send(DatagramPacket(payload, payload.size, addr, LanSyncProtocol.DISCOVERY_PORT))
                            }
                        }
                    }
                    Thread.sleep(2_500L)
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { sock?.close() }
                broadcasting.set(false)
            }
        }, "TuneArkLanBroadcast").apply {
            isDaemon = true
            start()
        }
    }

    fun stopBroadcast() {
        broadcasting.set(false)
        broadcastThread?.interrupt()
        broadcastThread = null
    }

    fun stopAll() {
        stopBroadcast()
        listening.set(false)
        runCatching { listenSocket?.close() }
        listenThread?.interrupt()
        listenThread = null
        peersMap.clear()
        _peers.value = emptyList()
    }

    private fun pruneAndPublish(nowMs: Long) {
        val it = peersMap.entries.iterator()
        while (it.hasNext()) {
            if (nowMs - it.next().value.lastSeenMs > PEER_TTL_MS) {
                it.remove()
            }
        }
        _peers.value = peersMap.values.sortedBy { it.deviceName.lowercase() }
    }

    companion object {
        private const val PEER_TTL_MS = 12_000L

        fun findLocalLanIpv4(): String? = findLanIpv4ForPeer(null)

        fun findLanIpv4ForPeer(peerIp: String?): String? = runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
            val targetPrefix = peerIp?.takeIf { it.count { c -> c == '.' } == 3 }?.substringBeforeLast('.')
            val candidates = mutableListOf<String>()
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val n = nif.name.lowercase()
                if (n.contains("utun") || n.startsWith("tun") || n.startsWith("tap") || n.startsWith("ppp") || n.startsWith("wg")) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (a is Inet4Address && !a.isLoopbackAddress) {
                        val ip = a.hostAddress
                        if (LanSyncProtocol.isLanIpv4(ip)) {
                            if (targetPrefix != null && ip.startsWith("$targetPrefix.")) return@runCatching ip
                            candidates += ip
                        }
                    }
                }
            }
            candidates.firstOrNull { it.startsWith("192.168.") } ?: candidates.firstOrNull()
        }.getOrNull()

        private fun resolveBroadcastAddresses(): List<InetAddress> {
            val out = LinkedHashSet<InetAddress>()
            runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
                while (ifaces.hasMoreElements()) {
                    val nif = ifaces.nextElement()
                    if (!nif.isUp || nif.isLoopback) continue
                    for (ia in nif.interfaceAddresses) {
                        val bc = ia.broadcast ?: continue
                        if (bc is Inet4Address) out += bc
                    }
                }
            }
            runCatching { out += InetAddress.getByName("255.255.255.255") }
            return out.toList()
        }
    }
}
