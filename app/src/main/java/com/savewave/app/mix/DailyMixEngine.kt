package com.savewave.app.mix

import com.savewave.app.healer.AudioHealer
import com.savewave.app.healer.TrackMatcher
import com.savewave.app.model.AppDatabaseState
import com.savewave.app.model.DailyMixItem
import com.savewave.app.model.DailyMixState
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackFeedbackEventType
import com.savewave.app.model.TrackItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.exp
import kotlin.random.Random

data class SeedAnalysis(
    val seedArtists: List<String>,
    val dislikedArtists: Set<String>,
    val artistScores: Map<String, Double>
)

object DailyMixEngine {
    const val LIKED_PLAYLIST_ID = "liked_tuneark"
    const val LIKED_PLAYLIST_NAME = "Мне нравится"
    private const val DECAY_DAYS = 14.0
    private val IGNORED_ARTISTS = setOf("", "неизвестный", "неизвестный исполнитель", "неизвестный артист", "savewave", "tuneark", "яндекс музыка", "youtube", "soundcloud")

    private val json = Json { ignoreUnknownKeys = true }

    fun todayDateKey(nowMs: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMs))

    fun trackKey(artist: String, title: String): String {
        val t = TrackMatcher.normalize(title)
        if (t.isBlank()) return ""
        val a = TrackMatcher.normalize(primaryArtist(artist))
        return "$a|$t"
    }

    private val ARTIST_SPLIT_REGEX = Regex("""\s*,\s*|\s+(?:feat\.?|ft\.?|with)\s+|\s*[&×]\s*""", RegexOption.IGNORE_CASE)

    fun primaryArtist(rawArtist: String): String =
        rawArtist.split(ARTIST_SPLIT_REGEX).firstOrNull()?.trim().orEmpty()

    fun rankSeedArtists(state: AppDatabaseState, nowMs: Long = System.currentTimeMillis()): SeedAnalysis {
        val scores = mutableMapOf<String, Double>()
        val displayNames = mutableMapOf<String, String>()
        val dislikePenalty = mutableMapOf<String, Double>()

        fun addScore(rawArtist: String, delta: Double) {
            val cleanDisplay = primaryArtist(rawArtist)
            val norm = TrackMatcher.normalize(cleanDisplay)
            if (norm.isBlank() || norm in IGNORED_ARTISTS) return
            displayNames.putIfAbsent(norm, cleanDisplay)
            scores[norm] = (scores[norm] ?: 0.0) + delta
        }

        for (t in state.tracks) {
            val bonus = if (t.isPlayableOffline) 0.85 else 0.30
            addScore(t.artist, bonus)
            val key = trackKey(t.artist, t.title)
            if (key.isNotBlank() && key in state.likedTrackKeys) {
                addScore(t.artist, 2.2)
            }
        }
        for (e in state.feedbackEvents) {
            val ageDays = ((nowMs - e.atEpochMs).coerceAtLeast(0L) / 86_400_000.0)
            val decay = exp(-ageDays / DECAY_DAYS)
            val weight = when (e.type) {
                TrackFeedbackEventType.LIKE -> 3.5
                TrackFeedbackEventType.COMPLETE -> 1.4
                TrackFeedbackEventType.PLAY -> 0.6
                TrackFeedbackEventType.SKIP -> -0.6
                TrackFeedbackEventType.DISLIKE -> -3.2
            } * decay
            addScore(e.artist, weight)
            if (e.type == TrackFeedbackEventType.DISLIKE || e.type == TrackFeedbackEventType.SKIP) {
                val norm = TrackMatcher.normalize(primaryArtist(e.artist))
                if (norm.isNotBlank()) dislikePenalty[norm] = (dislikePenalty[norm] ?: 0.0) + weight
            }
        }

        val disliked = (state.dailyMix.dislikedArtists.map { TrackMatcher.normalize(it) } +
            dislikePenalty.filter { it.value <= -1.8 }.keys).filter { it.isNotBlank() }.toSet()

        val ranked = scores.entries
            .filter { it.key !in disliked && it.value > 0.2 }
            .sortedByDescending { it.value }
            .mapNotNull { displayNames[it.key] }
            .take(8)

        return SeedAnalysis(ranked, disliked, scores)
    }

    suspend fun buildDailyMix(
        client: OkHttpClient,
        state: AppDatabaseState,
        dateKey: String = todayDateKey(),
        nowMs: Long = System.currentTimeMillis(),
        allowNetwork: Boolean = true,
        targetSize: Int = 20
    ): DailyMixState = withContext(Dispatchers.IO) {
        val analysis = rankSeedArtists(state, nowMs)
        val rng = Random(dateKey.hashCode())
        val selectedSeeds = if (analysis.seedArtists.size > 5) {
            (analysis.seedArtists.take(3) + analysis.seedArtists.drop(3).shuffled(rng)).take(5)
        } else {
            analysis.seedArtists
        }

        val libraryKeys = state.tracks.map { trackKey(it.artist, it.title) }.filter { it.isNotBlank() }.toSet()
        val recentKeys = state.dailyMix.recentHistoryKeys.entries
            .filter { it.key != dateKey }
            .flatMap { it.value }
            .toSet()

        val freshPool = if (allowNetwork && selectedSeeds.isNotEmpty()) {
            coroutineScope {
                selectedSeeds.map { seed ->
                    async { fetchCandidatesForSeed(client, seed, analysis.dislikedArtists) }
                }.awaitAll().flatten()
            }
        } else emptyList()

        val seenKeys = mutableSetOf<String>()
        val perArtistCap = mutableMapOf<String, Int>()
        val filteredFresh = mutableListOf<DailyMixItem>()
        for (cand in freshPool.shuffled(rng)) {
            val k = trackKey(cand.artist, cand.title)
            val normArt = TrackMatcher.normalize(primaryArtist(cand.artist))
            if (k.isBlank() || k in libraryKeys || k in recentKeys || normArt in analysis.dislikedArtists) continue
            if (!seenKeys.add(k)) continue
            val count = perArtistCap[normArt] ?: 0
            if (count >= 2) continue
            perArtistCap[normArt] = count + 1
            filteredFresh += cand
        }

        val offlineLibrary = state.tracks
            .filter { it.isPlayableOffline }
            .filter { TrackMatcher.normalize(primaryArtist(it.artist)) !in analysis.dislikedArtists }
            .map { tr ->
                val k = trackKey(tr.artist, tr.title)
                val likeBoost = if (k in state.likedTrackKeys) 5.0 else 0.0
                val artScore = analysis.artistScores[TrackMatcher.normalize(primaryArtist(tr.artist))] ?: 0.0
                val recentPenalty = if (k in recentKeys) -4.0 else 0.0
                Triple(tr, likeBoost + artScore + recentPenalty, rng.nextDouble())
            }
            .sortedWith(compareByDescending<Triple<TrackItem, Double, Double>> { it.second }.thenBy { it.third })
            .map { it.first }

        val desiredFresh = if (filteredFresh.isNotEmpty()) ((targetSize * 0.65).toInt()).coerceAtMost(filteredFresh.size) else 0
        val freshPick = filteredFresh.take(desiredFresh)
        val libraryPick = mutableListOf<DailyMixItem>()
        for (tr in offlineLibrary) {
            if (freshPick.size + libraryPick.size >= targetSize) break
            val k = trackKey(tr.artist, tr.title)
            if (k.isBlank() || !seenKeys.add(k)) continue
            val isLiked = k in state.likedTrackKeys
            libraryPick += DailyMixItem(
                id = "mix_" + sha12(k),
                artist = tr.artist,
                title = tr.title,
                albumName = tr.albumName,
                durationSec = tr.durationSec,
                coverUrl = tr.coverUrl,
                reason = if (isLiked) "Из любимых" else "Из вашей аудиотеки",
                fromLibrary = true,
                libraryTrackId = tr.id,
                sourcePlatform = tr.sourcePlatform
            )
        }
        val extraFresh = filteredFresh.drop(freshPick.size).take((targetSize - freshPick.size - libraryPick.size).coerceAtLeast(0))
        val combined = interleaveMix(freshPick + extraFresh, libraryPick)
        val nextHistory = (state.dailyMix.recentHistoryKeys.toMutableMap()).apply {
            put(dateKey, combined.mapNotNull { trackKey(it.artist, it.title).takeIf(String::isNotBlank) }.take(40))
        }.entries.sortedByDescending { it.key }.take(7).associate { it.key to it.value }

        DailyMixState(
            dateKey = dateKey,
            generatedAtEpochMs = nowMs,
            seedArtists = selectedSeeds,
            items = combined,
            dislikedArtists = state.dailyMix.dislikedArtists.takeLast(80),
            recentHistoryKeys = nextHistory
        )
    }

    private fun interleaveMix(fresh: List<DailyMixItem>, lib: List<DailyMixItem>): List<DailyMixItem> {
        val out = mutableListOf<DailyMixItem>()
        var fi = 0
        var li = 0
        while (fi < fresh.size || li < lib.size) {
            repeat(2) { if (fi < fresh.size) out += fresh[fi++] }
            if (li < lib.size) out += lib[li++]
        }
        return out
    }

    private fun fetchCandidatesForSeed(
        client: OkHttpClient,
        seedArtist: String,
        dislikedArtists: Set<String>
    ): List<DailyMixItem> {
        val out = mutableListOf<DailyMixItem>()
        val deezerId = fetchDeezerArtistId(client, seedArtist)
        if (deezerId != null) {
            out += fetchDeezerArtistTop(client, deezerId, reason = "В стиле $seedArtist").take(4)
            val related = fetchDeezerRelatedArtists(client, deezerId)
                .filter { (_, relName) -> TrackMatcher.normalize(relName) !in dislikedArtists }
                .take(2)
            for ((relId, _) in related) {
                out += fetchDeezerArtistTop(client, relId, reason = "Похоже на $seedArtist").take(4)
            }
        }
        if (out.size < 4) {
            out += fetchYandexPublicArtistTracks(client, seedArtist)
        }
        return out
    }

    private fun getJsonBody(client: OkHttpClient, url: String, isYandex: Boolean = false): String? {
        return try {
            val req = Request.Builder().url(url).apply {
                if (isYandex) {
                    header("X-Yandex-Music-Client", "YandexMusicAndroid/24023621")
                    header("User-Agent", "Yandex-Music-API")
                } else {
                    header("User-Agent", "TuneArk/1.0")
                }
            }.build()
            client.newCall(req).execute().use { resp -> if (resp.isSuccessful) resp.body?.string() else null }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private fun fetchDeezerArtistId(client: OkHttpClient, artistName: String): String? {
        val url = "https://api.deezer.com/search/artist".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("q", artistName)
            .addQueryParameter("limit", "2")
            .build().toString()
        val body = getJsonBody(client, url) ?: return null
        val arr = runCatching { json.parseToJsonElement(body).jsonObject["data"]?.jsonArray }.getOrNull() ?: return null
        val first = arr.firstOrNull() as? JsonObject ?: return null
        return first["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    private fun fetchDeezerRelatedArtists(client: OkHttpClient, artistId: String): List<Pair<String, String>> {
        val url = "https://api.deezer.com/artist/${artistId}/related".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("limit", "5")?.build()?.toString() ?: return emptyList()
        val body = getJsonBody(client, url) ?: return emptyList()
        val arr = runCatching { json.parseToJsonElement(body).jsonObject["data"]?.jsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (id.isBlank() || name.isBlank()) null else id to name
        }
    }

    private fun fetchDeezerArtistTop(client: OkHttpClient, artistId: String, reason: String): List<DailyMixItem> {
        val url = "https://api.deezer.com/artist/${artistId}/top".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("limit", "6")?.build()?.toString() ?: return emptyList()
        val body = getJsonBody(client, url) ?: return emptyList()
        return parseDeezerTrackListJson(body, reason)
    }

    fun parseDeezerTrackListJson(rawJson: String, reason: String): List<DailyMixItem> {
        val arr = runCatching { json.parseToJsonElement(rawJson).jsonObject["data"]?.jsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val artist = (obj["artist"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val dur = obj["duration"]?.jsonPrimitive?.longOrNull ?: 0L
            val link = obj["link"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { AudioHealer.isSafePublicHttpsUrl(it, false) }
            val preview = obj["preview"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { AudioHealer.isSafePublicHttpsUrl(it, false) }
            val album = obj["album"] as? JsonObject
            val albumName = album?.get("title")?.jsonPrimitive?.contentOrNull?.trim()
            val cover = (album?.get("cover_big")?.jsonPrimitive?.contentOrNull
                ?: album?.get("cover_medium")?.jsonPrimitive?.contentOrNull)
                ?.trim()?.takeIf { AudioHealer.isSafePublicHttpsUrl(it, false) }
            val k = trackKey(artist, title)
            if (title.isBlank() || artist.isBlank() || k.isBlank()) null
            else DailyMixItem(
                id = "mix_" + sha12(k),
                artist = artist,
                title = title,
                albumName = albumName,
                durationSec = dur,
                coverUrl = cover,
                reason = reason,
                fromLibrary = false,
                sourcePlatform = SourcePlatform.DEEZER,
                sourceUrl = link,
                previewUrl = preview
            )
        }
    }

    private fun fetchYandexPublicArtistTracks(client: OkHttpClient, seedArtist: String): List<DailyMixItem> {
        val url = "https://api.music.yandex.net/search".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("text", seedArtist)
            .addQueryParameter("type", "track")
            .addQueryParameter("page", "0")
            .build().toString()
        val body = getJsonBody(client, url, isYandex = true) ?: return emptyList()
        val arr = runCatching {
            json.parseToJsonElement(body).jsonObject["result"]?.jsonObject?.get("tracks")?.jsonObject?.get("results")?.jsonArray
        }.getOrNull() ?: return emptyList()
        return arr.take(6).mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val avail = obj["available"]?.jsonPrimitive?.booleanOrNull ?: true
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val artist = obj["artists"]?.jsonArray?.mapNotNull { a ->
                (a as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
            }?.joinToString(", ").orEmpty()
            val dur = ((obj["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L) / 1000L).coerceAtLeast(0L)
            val albumObj = obj["albums"]?.jsonArray?.firstOrNull() as? JsonObject
            val cover = obj["coverUri"]?.jsonPrimitive?.contentOrNull?.trim()?.let { raw ->
                val full = if (raw.startsWith("http")) raw else "https://${raw.trimStart('/')}"
                full.replace("%%", "400x400").takeIf { AudioHealer.isSafePublicHttpsUrl(it, false) }
            }
            val k = trackKey(artist, title)
            if (!avail || id.isBlank() || k.isBlank()) null
            else DailyMixItem(
                id = "mix_" + sha12(k),
                artist = artist,
                title = title,
                albumName = albumObj?.get("title")?.jsonPrimitive?.contentOrNull?.trim(),
                durationSec = dur,
                coverUrl = cover,
                reason = "В стиле $seedArtist",
                fromLibrary = false,
                sourcePlatform = SourcePlatform.YANDEX_MUSIC,
                sourceUrl = "https://music.yandex.ru/track/$id",
                ymTrackId = id
            )
        }
    }

    suspend fun buildSimilarTrackQueue(
        seed: TrackItem,
        state: AppDatabaseState,
        client: OkHttpClient,
        allowNetwork: Boolean = true,
        targetSize: Int = 30,
        nowMs: Long = System.currentTimeMillis()
    ): List<TrackItem> = withContext(Dispatchers.IO) {
        val analysis = rankSeedArtists(state, nowMs)
        val seedPrimary = TrackMatcher.normalize(primaryArtist(seed.artist))
        val seedKey = trackKey(seed.artist, seed.title)
        val relatedArtistNorms = if (allowNetwork && seedPrimary.isNotBlank() && seedPrimary !in IGNORED_ARTISTS) {
            try {
                kotlinx.coroutines.withTimeoutOrNull(3_800L) {
                    val netClient = client.newBuilder()
                        .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                        .readTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                        .callTimeout(3500, java.util.concurrent.TimeUnit.MILLISECONDS)
                        .build()
                    val artistId = fetchDeezerArtistId(netClient, primaryArtist(seed.artist))
                    if (artistId != null) {
                        fetchDeezerRelatedArtists(netClient, artistId)
                            .map { (_, name) -> TrackMatcher.normalize(primaryArtist(name)) }
                            .filter { it.isNotBlank() && it !in analysis.dislikedArtists }
                            .toSet()
                    } else emptySet()
                } ?: emptySet()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                emptySet()
            }
        } else emptySet()

        val rng = Random("${seed.id}|${todayDateKey(nowMs)}".hashCode())
        val seenKeys = HashSet<String>()
        if (seedKey.isNotBlank()) seenKeys += seedKey
        val scored = mutableListOf<Triple<TrackItem, Double, Double>>()
        for (t in state.tracks) {
            if (!t.isPlayableOffline || t.id == seed.id) continue
            val k = trackKey(t.artist, t.title)
            if (k.isBlank() || !seenKeys.add(k)) continue
            val tPrimary = TrackMatcher.normalize(primaryArtist(t.artist))
            if (tPrimary in analysis.dislikedArtists && tPrimary != seedPrimary) continue
            var score = 0.0
            if (tPrimary.isNotBlank() && tPrimary == seedPrimary) score += 8.0
            if (tPrimary.isNotBlank() && tPrimary in relatedArtistNorms) score += 5.5
            if (!seed.albumName.isNullOrBlank() && t.albumName.equals(seed.albumName, ignoreCase = true)) score += 3.0
            if (t.playlistId == seed.playlistId) score += 1.8
            if (k in state.likedTrackKeys) score += 2.0
            score += (analysis.artistScores[tPrimary] ?: 0.0).coerceIn(-2.0, 4.0)
            if (seed.durationSec > 0L && t.durationSec > 0L && kotlin.math.abs(seed.durationSec - t.durationSec) <= 60L) {
                score += 0.6
            }
            scored += Triple(t, score, rng.nextDouble())
        }
        val ranked = scored
            .sortedWith(compareByDescending<Triple<TrackItem, Double, Double>> { it.second }.thenBy { it.third })
            .map { it.first }
            .take((targetSize - 1).coerceAtLeast(0))
        if (seed.isPlayableOffline) listOf(seed) + ranked else ranked
    }

    private fun sha12(raw: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return bytes.take(6).joinToString("") { "%02x".format(it) }
    }
}
