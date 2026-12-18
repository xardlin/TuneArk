package com.savewave.app.healer

import android.media.MediaExtractor
import android.media.MediaFormat
import com.savewave.app.model.AudioQualityMode
import com.savewave.app.network.UrlSafety
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.File
import java.net.InetAddress

/**
 * Android AudioHealer delegating all pure-JVM search/download/matching to [CoreAudioHealer]
 * while keeping Android [MediaExtractor]-based integrity verification.
 */
class AudioHealer(client: OkHttpClient) : CoreAudioHealer(client) {

    companion object {
        fun safeTrackFileId(rawId: String): String = CoreAudioHealer.safeTrackFileId(rawId)

        fun parseContentRange(header: String?): ContentRangeInfo? = CoreAudioHealer.parseContentRange(header)

        fun verifyAudioIntegrity(file: File, minBytes: Long = 4096L): Result<Unit> = runCatching {
            require(file.isFile && file.length() >= minBytes) { "Повреждённый или пустой файл" }
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(file.absolutePath)
                require(extractor.trackCount > 0) { "В файле нет аудиодорожек" }
                var foundAudio = false
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("audio/", ignoreCase = true)) {
                        val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else -1L
                        if (durUs in 1L..999_999L) error("Слишком короткая дорожка (<1с)")
                        foundAudio = true
                        break
                    }
                }
                require(foundAudio) { "Формат файла не распознан как аудио" }
            } finally {
                runCatching { extractor.release() }
            }
        }

        fun resolveRelativeUrl(baseUrl: String, target: String): String? =
            CoreAudioHealer.resolveRelativeUrl(baseUrl, target)

        fun parseHlsMediaPlaylist(baseUrl: String, m3u8Text: String): HlsPlaylistData =
            CoreAudioHealer.parseHlsMediaPlaylist(baseUrl, m3u8Text)

        fun scoreAudioStreamFormat(
            suffix: String,
            averageBitrateKbps: Int,
            qualityMode: AudioQualityMode
        ): Double = CoreAudioHealer.scoreAudioStreamFormat(suffix, averageBitrateKbps, qualityMode)

        fun dedupCrossResults(items: List<CrossSearchResult>): List<CrossSearchResult> =
            CoreAudioHealer.dedupCrossResults(items)

        internal val publicOnlyDns: Dns get() = UrlSafety.publicOnlyDns

        fun isAllowedVkStreamUrl(raw: String): Boolean = UrlSafety.isAllowedVkStreamUrl(raw)

        fun isSafePublicHttpsUrl(raw: String, vkHostsOnly: Boolean): Boolean =
            UrlSafety.isSafePublicHttpsUrl(raw, vkHostsOnly)

        fun isPublicRoutableAddress(addr: InetAddress): Boolean =
            UrlSafety.isPublicRoutableAddress(addr)
    }
}
