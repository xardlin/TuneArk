package com.savewave.app.model

import kotlinx.serialization.Serializable

@Serializable
enum class SourcePlatform {
    VK,
    YANDEX_MUSIC,
    SPOTIFY,
    YOUTUBE,
    SOUNDCLOUD,
    DEEZER,
    APPLE_MUSIC,
    BANDCAMP,
    ZVUK,
    PROMODJ,
    TELEGRAM,
    TIKTOK,
    CUE,
    LOCAL_FILE,
    M3U,
    MANUAL,
    OPENSUBSONIC
}

@Serializable
enum class AudioQualityMode(val label: String) {
    MAX_QUALITY("Максимум (FLAC / Opus / 320k)"),
    COMPATIBLE("Совместимое (M4A / MP3 для авто)"),
    DATA_SAVER("Экономия трафика (≤128k)")
}

@Serializable
enum class ExportFolderTemplate(val label: String) {
    BY_PLAYLIST("TuneArk / Плейлист / Артист - Трек"),
    BY_ARTIST("TuneArk / Артист / Трек"),
    FLAT("TuneArk / Артист - Трек")
}

@Serializable
enum class ProxyMode(val label: String) {
    BUILTIN_AUTO("Встроенный VPN (Авто при сбоях)"),
    BUILTIN_ALWAYS("Встроенный VPN (Всегда вкл)"),
    OFF("Выкл (прямое соединение)"),
    SOCKS5("SOCKS5 (Happ / v2rayNG / ByeByeDPI)"),
    HTTP("HTTP-прокси")
}

@Serializable
data class ProxyConfig(
    val mode: ProxyMode = ProxyMode.BUILTIN_AUTO,
    val host: String = "127.0.0.1",
    val port: Int = 10808,
    val foreignOnly: Boolean = true,
    val subscriptionUrl: String = "",
    val selectedNodeIndex: Int = 0
) {
    companion object {
        @Volatile
        var defaultSubscriptionUrl: String = ""
        @Volatile
        var fallbackSubscriptionUrl: String = ""
        val DEFAULT_SUBSCRIPTION_URL: String get() = defaultSubscriptionUrl
        val FALLBACK_SUBSCRIPTION_URL: String get() = fallbackSubscriptionUrl
    }
}

@Serializable
enum class TrackStatus {
    AVAILABLE_ORIGINAL,
    BLOCKED_NEEDS_HEAL,
    NEEDS_CONFIRMATION,
    HEALING,
    READY_OFFLINE,
    UNRESOLVED,
    METADATA_UNKNOWN
}

@Serializable
data class MatchCandidate(
    val source: String,
    val title: String,
    val uploader: String,
    val url: String,
    val durationSec: Long,
    val confidence: Double,
    val reason: String,
    val ymTrackId: String? = null,
    val directStreamUrl: String? = null
)

@Serializable
data class TrackItem(
    val id: String,
    val playlistId: String,
    val artist: String,
    val title: String,
    val albumName: String? = null,
    val ymTrackId: String? = null,
    val durationSec: Long = 0L,
    val sourcePlatform: SourcePlatform,
    val originalAvailable: Boolean = true,
    val directStreamUrl: String? = null,
    val coverUrl: String? = null,
    val status: TrackStatus = TrackStatus.AVAILABLE_ORIGINAL,
    val healedSource: String? = null,
    val healedUrl: String? = null,
    val matchConfidence: Double = 0.0,
    val pendingCandidates: List<MatchCandidate> = emptyList(),
    val localPath: String? = null,
    val localExt: String? = null,
    val cloudUploadedPath: String? = null,
    val lastError: String? = null,
    val lyricsOffsetMs: Int = 0,
    val replayGainDb: Float? = null,
    val replayGainPeak: Float? = null,
    val userEdited: Boolean = false,
    val folderName: String? = null,
    val addedAtEpochMs: Long = 0L,
    val clipStartMs: Long? = null,
    val clipEndMs: Long? = null,
    val playCount: Int = 0,
    val totalListenedMs: Long = 0L,
    val lastPlayedAtMs: Long = 0L,
    val updatedAtMs: Long = 0L
) {
    val isPlayableOffline: Boolean
        get() = status == TrackStatus.READY_OFFLINE && !localPath.isNullOrBlank()

    val isStreamableSubsonic: Boolean
        get() = sourcePlatform == SourcePlatform.OPENSUBSONIC && !directStreamUrl.isNullOrBlank()

    val isVirtualClip: Boolean
        get() = clipStartMs != null || clipEndMs != null
}

@Serializable
data class PlaylistEntry(
    val id: String,
    val name: String,
    val sourcePlatform: SourcePlatform,
    val sourceUrl: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastSyncedMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = 0L
)

@Serializable
data class WebDavConfig(
    val baseUrl: String = "https://webdav.yandex.ru",
    val username: String = "",
    val remoteFolder: String = "TuneArk"
)

@Serializable
data class OpenSubsonicConfig(
    val serverUrl: String = "",
    val username: String = ""
)

@Serializable
enum class CloudSyncTransportMode(val label: String) {
    REST_SERVER("TuneArk Sync API (HTTPS)"),
    WEBDAV_E2EE("WebDAV / Яндекс.Диск (E2EE)")
}

@Serializable
data class CloudAccountConfig(
    val enabled: Boolean = false,
    val transportMode: CloudSyncTransportMode = CloudSyncTransportMode.REST_SERVER,
    val serverUrl: String = "",
    val username: String = "",
    val vaultId: String = "",
    val remoteFolder: String = "TuneArkVault",
    val autoSyncOnWifi: Boolean = true,
    val highestAcceptedRevision: Long = 0L,
    val lastSyncAtMs: Long = 0L,
    val lastEtag: String = ""
)

@Serializable
data class PlaybackSnapshot(
    val schemaVersion: Int = 2,
    val currentTrackId: String? = null,
    val positionMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatAll: Boolean = true,
    val playbackSpeed: Float = 1.0f,
    val playbackPitch: Float = 1.0f,
    val abLoopStartMs: Long? = null,
    val abLoopEndMs: Long? = null,
    val activePlaylistId: String? = null
)

@Serializable
data class EqProfileConfig(
    val enabled: Boolean = false,
    val presetIndex: Int = 0,
    val bassStrength: Int = 0,
    val bandLevelsMb: List<Int> = listOf(0, 0, 0, 0, 0),
    val bandCentersHz: List<Int> = emptyList()
)

@Serializable
data class AppDatabaseState(
    val playlists: List<PlaylistEntry> = emptyList(),
    val tracks: List<TrackItem> = emptyList(),
    val healQueueIds: List<String> = emptyList(),
    val webDav: WebDavConfig = WebDavConfig(),
    val openSubsonic: OpenSubsonicConfig = OpenSubsonicConfig(),
    val cloudAccount: CloudAccountConfig = CloudAccountConfig(),
    val deletedTrackIds: Map<String, Long> = emptyMap(),
    val deletedPlaylistIds: Map<String, Long> = emptyMap(),
    val unlikedTrackKeys: Map<String, Long> = emptyMap(),
    val playback: PlaybackSnapshot = PlaybackSnapshot(),
    val qualityMode: AudioQualityMode = AudioQualityMode.MAX_QUALITY,
    val exportTemplate: ExportFolderTemplate = ExportFolderTemplate.BY_PLAYLIST,
    val autoExportToPhoneMusic: Boolean = false,
    val amoledTheme: Boolean = false,
    val themeId: AppThemeId? = null,
    val customTheme: CustomThemeConfig = CustomThemeConfig(),
    val proxy: ProxyConfig = ProxyConfig(),
    val vpnAutoDefaultMigrated: Boolean = false,
    val skipSilence: Boolean = false,
    val crossfadeSec: Int = 0,
    val replayGainEnabled: Boolean = true,
    val autoResumeBluetooth: Boolean = false,
    val wifiOnlyDownloads: Boolean = false,
    val offlineOnly: Boolean = false,
    val librarySort: LibrarySort = LibrarySort.RECENT,
    val librarySortAscending: Boolean = false,
    val feedbackEvents: List<TrackFeedbackEvent> = emptyList(),
    val dailyMix: DailyMixState = DailyMixState(),
    val likedPlaylistId: String? = null,
    val likedTrackKeys: Set<String> = emptySet(),
    val likedTrackTimestamps: Map<String, Long> = emptyMap(),
    val fogSpeed: Float = 0.35f,
    val fogIntensity: Float = 0.70f,
    val subtleAnimations: Boolean = true,
    val customBgPath: String? = null,
    val customBgDim: Float = 0.45f,
    val customBgBlurDp: Float = 0f,
    val customBgFogOverlay: Boolean = true,
    val perTrackPositionsMs: Map<String, Long> = emptyMap(),
    val scrobble: ScrobbleConfig = ScrobbleConfig(),
    val pendingScrobbles: List<PendingScrobbleEvent> = emptyList(),
    val autoBackup: AutoBackupConfig = AutoBackupConfig(),
    val playlistAutoSync: PlaylistAutoSyncConfig = PlaylistAutoSyncConfig(),
    val defaultEq: EqProfileConfig = EqProfileConfig(),
    val bluetoothEqProfiles: Map<String, EqProfileConfig> = emptyMap(),
    val dynamicCoverFog: Boolean = true,
    @kotlinx.serialization.Transient
    val eqOrderSeq: Long = 0L
) {
    val effectiveTheme: AppThemeId
        get() = themeId ?: if (amoledTheme) AppThemeId.AMOLED else AppThemeId.AURORA

    val effectiveFogSpeed: Float
        get() = if (fogSpeed.isFinite()) fogSpeed.coerceIn(0f, 1.5f) else 0.35f

    val effectiveFogIntensity: Float
        get() = if (fogIntensity.isFinite()) fogIntensity.coerceIn(0f, 1.4f) else 0.70f

    val effectiveCustomBgDim: Float
        get() = if (customBgDim.isFinite()) customBgDim.coerceIn(0f, 0.90f) else 0.45f

    val effectiveCustomBgBlurDp: Float
        get() = if (customBgBlurDp.isFinite()) customBgBlurDp.coerceIn(0f, 28f) else 0f
}

@Serializable
enum class CustomThemeBase(val label: String) {
    DARK("Тёмная"),
    AMOLED("AMOLED"),
    LIGHT("Светлая")
}

@Serializable
data class CustomThemeConfig(
    val base: CustomThemeBase = CustomThemeBase.DARK,
    val backgroundArgb: Int = 0xFF0A1024.toInt(),
    val primaryArgb: Int = 0xFF67E8F9.toInt(),
    val secondaryArgb: Int = 0xFFA78BFA.toInt(),
    val glowArgb: Int = 0xFF7C3AED.toInt(),
    val cardOpacity: Float = 0.54f,
    val glowIntensity: Float = 1.0f
) {
    fun sanitized(): CustomThemeConfig {
        val op = if (cardOpacity.isFinite()) cardOpacity.coerceIn(0.15f, 0.92f) else 0.54f
        val gl = if (glowIntensity.isFinite()) glowIntensity.coerceIn(0f, 1.5f) else 1.0f
        return copy(
            backgroundArgb = backgroundArgb or 0xFF000000.toInt(),
            primaryArgb = primaryArgb or 0xFF000000.toInt(),
            secondaryArgb = secondaryArgb or 0xFF000000.toInt(),
            glowArgb = glowArgb or 0xFF000000.toInt(),
            cardOpacity = op,
            glowIntensity = gl
        )
    }
}

@Serializable
enum class TrackFeedbackEventType {
    PLAY,
    COMPLETE,
    LIKE,
    DISLIKE,
    SKIP
}

@Serializable
data class TrackFeedbackEvent(
    val trackId: String,
    val artist: String,
    val title: String = "",
    val type: TrackFeedbackEventType,
    val atEpochMs: Long = System.currentTimeMillis()
)

@Serializable
data class DailyMixItem(
    val id: String,
    val artist: String,
    val title: String,
    val albumName: String? = null,
    val durationSec: Long = 0L,
    val coverUrl: String? = null,
    val reason: String = "",
    val fromLibrary: Boolean = false,
    val libraryTrackId: String? = null,
    val sourcePlatform: SourcePlatform = SourcePlatform.DEEZER,
    val sourceUrl: String? = null,
    val ymTrackId: String? = null,
    val previewUrl: String? = null
)

@Serializable
data class DailyMixState(
    val dateKey: String = "",
    val generatedAtEpochMs: Long = 0L,
    val seedArtists: List<String> = emptyList(),
    val items: List<DailyMixItem> = emptyList(),
    val dislikedArtists: List<String> = emptyList(),
    val recentHistoryKeys: Map<String, List<String>> = emptyMap()
)

@Serializable
enum class AppThemeId(val label: String) {
    AURORA("Аврора"),
    AMOLED("AMOLED"),
    MIDNIGHT("Синий неон"),
    EMERALD("Изумруд"),
    SUNSET("Закат"),
    DAYLIGHT("Светлая"),
    CUSTOM("Своя")
}

enum class LibrarySort(val label: String) {
    RECENT("Недавние"),
    TITLE("По названию"),
    ARTIST("По артисту"),
    ALBUM("По альбому"),
    DURATION("По длительности"),
    OFFLINE_FIRST("Сначала оффлайн")
}

enum class SmartPlaylistKind(val label: String) {
    RECENT_30_DAYS("Добавлено за 30 дней"),
    MOST_PLAYED("Чаще всего слушаю"),
    HIGH_QUALITY("Lossless / FLAC / M4A"),
    FORGOTTEN("Давно не слушал (>30 дн.)"),
    LONG_MIXES("Сеты и аудиокниги (≥10 мин)")
}

@Serializable
data class ScrobbleConfig(
    val listenBrainzEnabled: Boolean = false,
    val lastFmEnabled: Boolean = false,
    val lastFmUsername: String = ""
)

@Serializable
data class PendingScrobbleEvent(
    val id: String,
    val artist: String,
    val title: String,
    val album: String? = null,
    val durationSec: Long = 0L,
    val listenedAtSec: Long,
    val sentListenBrainz: Boolean = false,
    val sentLastFm: Boolean = false
)

@Serializable
data class AutoBackupConfig(
    val enabled: Boolean = false,
    val intervalDays: Int = 7,
    val uploadToWebDav: Boolean = false,
    val lastAutoBackupMs: Long = 0L
)

@Serializable
data class PlaylistAutoSyncConfig(
    val enabled: Boolean = false,
    val autoDownloadWifiOnly: Boolean = true,
    val intervalHours: Int = 24,
    val lastAutoSyncMs: Long = 0L
)

enum class LibraryGrouping(val label: String) {
    DAILY_MIX("Плейлист дня"),
    SMART("Умные"),
    PLAYLISTS("Плейлисты"),
    FOLDERS("Папки"),
    ARTISTS("Артисты"),
    ALL_TRACKS("Все треки")
}

enum class TrackFilter(val label: String) {
    ALL("Все"),
    NOT_DOWNLOADED("Не скачаны"),
    READY_OFFLINE("Оффлайн"),
    BLOCKED("Удалённые ВК"),
    ERRORS("Ошибки"),
    NEEDS_CONFIRMATION("Подтвердить")
}

data class PlaylistAuditSummary(
    val total: Int,
    val availableOriginal: Int,
    val blockedCount: Int,
    val readyOffline: Int,
    val needsConfirmation: Int,
    val unresolved: Int
)

data class SyncResult(
    val added: Int,
    val kept: Int
)

data class DedupeResult(
    val removedCount: Int,
    val mergedGroups: Int
)

@Serializable
data class BackupTrackDto(
    val id: String,
    val playlistId: String,
    val artist: String,
    val title: String,
    val albumName: String? = null,
    val ymTrackId: String? = null,
    val durationSec: Long = 0L,
    val sourcePlatform: SourcePlatform,
    val originalAvailable: Boolean = true,
    val coverUrl: String? = null,
    val healedSource: String? = null,
    val healedUrl: String? = null,
    val matchConfidence: Double = 0.0,
    val lyricsOffsetMs: Int = 0,
    val replayGainDb: Float? = null,
    val replayGainPeak: Float? = null,
    val userEdited: Boolean = false,
    val folderName: String? = null,
    val addedAtEpochMs: Long = 0L,
    val clipStartMs: Long? = null,
    val clipEndMs: Long? = null,
    val playCount: Int = 0,
    val totalListenedMs: Long = 0L,
    val lastPlayedAtMs: Long = 0L,
    val updatedAtMs: Long = 0L
)

@Serializable
data class TuneArkBackupDto(
    val schemaVersion: Int = 2,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val qualityMode: AudioQualityMode = AudioQualityMode.MAX_QUALITY,
    val exportTemplate: ExportFolderTemplate = ExportFolderTemplate.BY_PLAYLIST,
    val amoledTheme: Boolean = false,
    val themeId: AppThemeId? = null,
    val customTheme: CustomThemeConfig = CustomThemeConfig(),
    val skipSilence: Boolean = false,
    val crossfadeSec: Int = 0,
    val replayGainEnabled: Boolean = true,
    val autoResumeBluetooth: Boolean = false,
    val wifiOnlyDownloads: Boolean = false,
    val likedTrackKeys: Set<String> = emptySet(),
    val playlists: List<PlaylistEntry> = emptyList(),
    val tracks: List<BackupTrackDto> = emptyList(),
    val fogSpeed: Float = 0.35f,
    val fogIntensity: Float = 0.70f,
    val subtleAnimations: Boolean = true,
    val customBgDim: Float = 0.45f,
    val customBgBlurDp: Float = 0f,
    val customBgFogOverlay: Boolean = true,
    val defaultEq: EqProfileConfig? = null,
    val bluetoothEqProfiles: Map<String, EqProfileConfig> = emptyMap(),
    val dynamicCoverFog: Boolean = true,
    val deletedTrackIds: Map<String, Long> = emptyMap(),
    val deletedPlaylistIds: Map<String, Long> = emptyMap(),
    val unlikedTrackKeys: Map<String, Long> = emptyMap(),
    val likedTrackTimestamps: Map<String, Long> = emptyMap()
)
