package com.savewave.app.sync

import kotlinx.serialization.Serializable

@Serializable
data class LanPeerInfo(
    val instanceId: String,
    val deviceName: String,
    val host: String,
    val port: Int,
    val trackCount: Int,
    val protocolVersion: Int = LanSyncProtocol.PROTOCOL_VERSION,
    val lastSeenMs: Long = 0L
)

@Serializable
data class LanSyncManifestMeta(
    val backupJson: String,
    val availableTrackIds: List<String> = emptyList(),
    val trackExts: Map<String, String> = emptyMap(),
    val trackSizes: Map<String, Long> = emptyMap()
)

@Serializable
internal data class LanDiscoveryPacket(
    val magic: String = LanSyncProtocol.DISCOVERY_MAGIC,
    val version: Int = LanSyncProtocol.PROTOCOL_VERSION,
    val instanceId: String,
    val deviceName: String,
    val syncPort: Int,
    val trackCount: Int
)

object LanSyncProtocol {
    const val PROTOCOL_VERSION = 1
    const val DISCOVERY_PORT = 47821
    const val DISCOVERY_MAGIC = "_tuneark_sync_v1"
    const val MAX_MANIFEST_BYTES = 20 * 1024 * 1024
    const val MAX_SYNC_TRACK_BYTES = 150L * 1024L * 1024L
    const val CHUNK_BYTES = 64 * 1024
    val ALLOWED_SYNC_EXTS = setOf("mp3", "m4a", "flac", "ogg", "opus", "wav")

    internal const val REQ_MANIFEST: Byte = 1
    internal const val REQ_TRACK: Byte = 2
    internal const val REQ_BYE: Byte = 3

    internal const val RESP_OK: Byte = 0
    internal const val RESP_ERR: Byte = 1
    internal const val RESP_CHUNK: Byte = 2
    internal const val RESP_END: Byte = 3

    fun isLanIpv4(rawHost: String?): Boolean {
        val host = rawHost?.trim().orEmpty()
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        val b0 = octets[0]
        val b1 = octets[1]
        return b0 == 10 ||
            (b0 == 172 && b1 in 16..31) ||
            (b0 == 192 && b1 == 168)
    }

    fun isValidHostPort(host: String, port: Int): Boolean {
        val clean = host.trim()
        if (clean.isBlank() || port !in 1..65535) return false
        return isLanIpv4(clean) || clean == "127.0.0.1"
    }
}
