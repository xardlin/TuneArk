package com.savewave.app.cast

enum class LanCastProtocol(val label: String) {
    DLNA("DLNA / UPnP"),
    GOOGLE_CAST("Google Cast"),
    YANDEX_STATION("Яндекс Станция")
}

data class LanCastDevice(
    val id: String,
    val name: String,
    val protocol: LanCastProtocol,
    val host: String,
    val port: Int,
    val controlUrl: String = "",
    val avTransportServiceType: String = "urn:schemas-upnp-org:service:AVTransport:1",
    val renderingControlUrl: String = "",
    val renderingControlServiceType: String = "urn:schemas-upnp-org:service:RenderingControl:1",
    val modelName: String = ""
)

enum class LanCastConnStatus {
    IDLE,
    DISCOVERING,
    CONNECTING,
    CONNECTED,
    ERROR
}

data class LanCastTrackRef(
    val id: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val durationSec: Long = 0L,
    val mimeType: String = "audio/mpeg",
    val ext: String = "mp3"
)

data class LanCastState(
    val status: LanCastConnStatus = LanCastConnStatus.IDLE,
    val devices: List<LanCastDevice> = emptyList(),
    val connectedDevice: LanCastDevice? = null,
    val currentTitle: String = "",
    val currentArtist: String = "",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume01: Float = 0.7f,
    val lastError: String? = null
)
