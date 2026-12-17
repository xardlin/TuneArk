package com.savewave.app.model

import com.savewave.app.BuildConfig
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
    LOCAL_FILE,
    M3U,
    MANUAL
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
    val subscriptionUrl: String = DEFAULT_SUBSCRIPTION_URL,
    val selectedNodeIndex: Int = 0
) {
    companion object {
        val DEFAULT_SUBSCRIPTION_URL: String get() = BuildConfig.VPN_SUBSCRIPTION_URL
        val FALLBACK_SUBSCRIPTION_URL: String get() = BuildConfig.VPN_FALLBACK_URL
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
    val reason: String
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
    val userEdited: Boolean = false,
    val folderName: String? = null,
    val addedAtEpochMs: Long = 0L
) {
    val isPlayableOffline: Boolean
        get() = status == TrackStatus.READY_OFFLINE && !localPath.isNullOrBlank()
}

@Serializable
data class PlaylistEntry(
    val id: String,
    val name: String,
    val sourcePlatform: SourcePlatform,
    val sourceUrl: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastSyncedMs: Long = System.currentTimeMillis()
)

@Serializable
data class WebDavConfig(
    val baseUrl: String = "https://webdav.yandex.ru",
    val username: String = "",
    val remoteFolder: String = "SaveWave"
)

@Serializable
data class PlaybackSnapshot(
    val currentTrackId: String? = null,
    val positionMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatAll: Boolean = true,
    val playbackSpeed: Float = 1.0f,
    val activePlaylistId: String? = null
)

@Serializable
data class AppDatabaseState(
    val playlists: List<PlaylistEntry> = emptyList(),
    val tracks: List<TrackItem> = emptyList(),
    val healQueueIds: List<String> = emptyList(),
    val webDav: WebDavConfig = WebDavConfig(),
    val playback: PlaybackSnapshot = PlaybackSnapshot(),
    val qualityMode: AudioQualityMode = AudioQualityMode.MAX_QUALITY,
    val exportTemplate: ExportFolderTemplate = ExportFolderTemplate.BY_PLAYLIST,
    val amoledTheme: Boolean = false,
    val themeId: AppThemeId? = null,
    val proxy: ProxyConfig = ProxyConfig(),
    val vpnAutoDefaultMigrated: Boolean = false,
    val skipSilence: Boolean = false,
    val crossfadeSec: Int = 0,
    val replayGainEnabled: Boolean = true,
    val autoResumeBluetooth: Boolean = false,
    val wifiOnlyDownloads: Boolean = false,
    val offlineOnly: Boolean = false,
    val librarySort: LibrarySort = LibrarySort.RECENT,
    val librarySortAscending: Boolean = false
) {
    val effectiveTheme: AppThemeId
        get() = themeId ?: if (amoledTheme) AppThemeId.AMOLED else AppThemeId.AURORA
}

@Serializable
enum class AppThemeId(val label: String) {
    AURORA("Аврора"),
    AMOLED("AMOLED"),
    MIDNIGHT("Синий неон"),
    EMERALD("Изумруд"),
    SUNSET("Закат"),
    DAYLIGHT("Светлая")
}

enum class LibrarySort(val label: String) {
    RECENT("Недавние"),
    TITLE("По названию"),
    ARTIST("По артисту"),
    ALBUM("По альбому"),
    DURATION("По длительности"),
    OFFLINE_FIRST("Сначала оффлайн")
}

enum class LibraryGrouping(val label: String) {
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
    val userEdited: Boolean = false,
    val folderName: String? = null,
    val addedAtEpochMs: Long = 0L
)

@Serializable
data class TuneArkBackupDto(
    val schemaVersion: Int = 1,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val qualityMode: AudioQualityMode = AudioQualityMode.MAX_QUALITY,
    val exportTemplate: ExportFolderTemplate = ExportFolderTemplate.BY_PLAYLIST,
    val amoledTheme: Boolean = false,
    val themeId: AppThemeId? = null,
    val skipSilence: Boolean = false,
    val crossfadeSec: Int = 0,
    val replayGainEnabled: Boolean = true,
    val autoResumeBluetooth: Boolean = false,
    val wifiOnlyDownloads: Boolean = false,
    val playlists: List<PlaylistEntry> = emptyList(),
    val tracks: List<BackupTrackDto> = emptyList()
)
