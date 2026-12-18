package com.savewave.app.ui.coordinators

import android.webkit.CookieManager
import com.savewave.app.SaveWaveApp
import com.savewave.app.data.TrackStore
import com.savewave.app.healer.AudioHealer
import com.savewave.app.healer.CrossSearchResult
import com.savewave.app.healer.HealResolution
import com.savewave.app.healer.HealWorker
import com.savewave.app.healer.YoutubeMediaDownloader
import com.savewave.app.importer.ExtraPlatformImporters
import com.savewave.app.importer.LinkResolver
import com.savewave.app.importer.LocalAudioImporter
import com.savewave.app.importer.MultiPlatformImporter
import com.savewave.app.importer.PlaylistParsers
import com.savewave.app.importer.ResolvedLink
import com.savewave.app.importer.VkPlaylistImporter
import com.savewave.app.importer.YandexMusicImporter
import com.savewave.app.media.AudioTagWriter
import com.savewave.app.model.AudioQualityMode
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.ProxyMode
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.app.ui.ActiveTransferUi
import com.savewave.app.vpn.BuiltInVpnManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Coordinates link/webview/M3U playlist imports and multi-platform cross-search/playback resolution. */
internal class ImportAndSearchCoordinator(
    private val app: SaveWaveApp,
    private val store: TrackStore,
    private val ymImporter: YandexMusicImporter,
    private val vkImporter: VkPlaylistImporter,
    private val multiImporter: MultiPlatformImporter,
    private val searchHealer: AudioHealer,
    private val scope: CoroutineScope,
    private val onBusy: (String?) -> Unit,
    private val onBanner: (String) -> Unit,
    private val onActiveTransfer: (ActiveTransferUi?) -> Unit,
    private val onSelectedPlaylist: (String?) -> Unit,
    private val onReplaceTransferJob: (suspend () -> Unit) -> Unit,
    private val onInspectYoutubeLink: (String) -> Unit,
    private val onScanLocalAudioLibrary: () -> Unit,
    private val onPlayTracks: (List<TrackItem>, String?) -> Unit
) {
    private val extraImporters by lazy { ExtraPlatformImporters(app.httpClient) }

    private val _crossSearchResults = MutableStateFlow<List<CrossSearchResult>>(emptyList())
    val crossSearchResults: StateFlow<List<CrossSearchResult>> = _crossSearchResults.asStateFlow()

    private val _isSearchingCross = MutableStateFlow(false)
    val isSearchingCross: StateFlow<Boolean> = _isSearchingCross.asStateFlow()

    private var searchJob: Job? = null
    private val searchGen = AtomicInteger(0)
    private val vpnSearchBusy = AtomicBoolean(false)

    fun importAnyLink(rawUrl: String, ymToken: String = "") {
        scope.launch {
            if (ymToken.isNotBlank()) store.saveYmToken(ymToken)
            onBusy("Определяем площадку и загружаем треки…")
            val unwrapped = multiImporter.unwrapShortLinkIfNeeded(rawUrl)
            val resolvedRes = LinkResolver.resolve(unwrapped)
            if (resolvedRes.isFailure) {
                onBusy(null)
                onBanner(resolvedRes.exceptionOrNull()?.message ?: "Не удалось распознать ссылку")
                return@launch
            }
            val link = resolvedRes.getOrThrow()
            var res = runResolvedImport(link, ymToken)
            if (res.isFailure && store.state.value.proxy.mode == ProxyMode.BUILTIN_AUTO &&
                !app.vpnManager.isRunning() && BuiltInVpnManager.isNetworkOrBlockError(res.exceptionOrNull())
            ) {
                onBusy("Площадка недоступна — подключаем встроенный VPN…")
                if (app.vpnManager.ensureConnectedForAutoFallback()) {
                    onBusy("Повторяем импорт через VPN…")
                    res = runResolvedImport(link, ymToken)
                }
            }
            onBusy(null)
            res.onSuccess { (playlist, tracks) ->
                val alreadyExists = store.state.value.playlists.any { it.id == playlist.id }
                if (alreadyExists) {
                    val syncRes = store.syncPlaylistIncremental(playlist, tracks)
                    onSelectedPlaylist(playlist.id)
                    onBanner("Обновлён «${playlist.name}»: новых +${syncRes.added}, сохранено ${syncRes.kept}")
                } else {
                    store.upsertPlaylistAndTracks(playlist, tracks)
                    onSelectedPlaylist(playlist.id)
                    val blocked = tracks.count { !it.originalAvailable }
                    val spotifyNote = if (link is ResolvedLink.Spotify && tracks.size >= 100) {
                        " (Spotify embed отдаёт первые ~100 треков)"
                    } else ""
                    val blockedNote = if (blocked > 0) ", из них заблокировано на источнике: $blocked" else ""
                    onBanner("Импортировано ${tracks.size} треков («${playlist.name}»)$blockedNote$spotifyNote")
                }
            }.onFailure { err ->
                onBanner("Ошибка импорта: ${err.message}")
            }
        }
    }

    private suspend fun runResolvedImport(link: ResolvedLink, ymToken: String) = when (link) {
        is ResolvedLink.VkPlaylist -> vkImporter.importPublicUrl(link.canonicalUrl)
        is ResolvedLink.YandexMusic -> ymImporter.importFromUrlOrLikes(link.canonicalUrl, ymToken.ifBlank { store.getYmToken() })
        is ResolvedLink.Spotify -> multiImporter.importSpotify(link)
        is ResolvedLink.Deezer -> multiImporter.importDeezer(link)
        is ResolvedLink.YouTubePlaylist -> multiImporter.importNewPipePlaylist(link.canonicalUrl, SourcePlatform.YOUTUBE)
        is ResolvedLink.YouTubeTrack -> multiImporter.importNewPipeSingleTrack(link.canonicalUrl, SourcePlatform.YOUTUBE)
        is ResolvedLink.SoundCloudSet -> multiImporter.importNewPipePlaylist(link.canonicalUrl, SourcePlatform.SOUNDCLOUD)
        is ResolvedLink.SoundCloudTrack -> multiImporter.importNewPipeSingleTrack(link.canonicalUrl, SourcePlatform.SOUNDCLOUD)
        is ResolvedLink.AppleMusic -> multiImporter.importAppleMusic(link)
        is ResolvedLink.Bandcamp -> multiImporter.importBandcamp(link)
        is ResolvedLink.Zvuk -> extraImporters.importZvuk(link)
        is ResolvedLink.PromoDj -> extraImporters.importPromoDj(link)
        is ResolvedLink.TelegramChannel -> extraImporters.importTelegramChannel(link)
        is ResolvedLink.TikTok -> extraImporters.importTikTok(link)
    }

    fun importYandexPlaylist(urlOrLikes: String, token: String) {
        scope.launch {
            if (token.isNotBlank()) store.saveYmToken(token)
            onBusy("Загружаем плейлист Яндекс Музыки…")
            val res = ymImporter.importFromUrlOrLikes(urlOrLikes, token.ifBlank { store.getYmToken() })
            onBusy(null)
            res.onSuccess { (playlist, tracks) ->
                store.upsertPlaylistAndTracks(playlist, tracks)
                onSelectedPlaylist(playlist.id)
                val blocked = tracks.count { !it.originalAvailable }
                onBanner("Импортировано ${tracks.size} треков («${playlist.name}»), из них заблокировано/удалено: $blocked")
            }.onFailure { err ->
                onBanner("Ошибка ЯМ: ${err.message}")
            }
        }
    }

    fun importVkPublicPlaylist(url: String) {
        scope.launch {
            onBusy("Читаем публичный плейлист ВК…")
            val res = vkImporter.importPublicUrl(url)
            onBusy(null)
            res.onSuccess { (playlist, tracks) ->
                store.upsertPlaylistAndTracks(playlist, tracks)
                onSelectedPlaylist(playlist.id)
                val blocked = tracks.count { !it.originalAvailable }
                onBanner("ВК: загружено ${tracks.size} треков («${playlist.name}»), недоступных: $blocked")
            }.onFailure { err ->
                onBanner("Ошибка ВК: ${err.message}")
            }
        }
    }

    fun importVkFromWebViewJson(rawJson: String, cookieHeader: String = "") {
        scope.launch {
            runCatching {
                val (entry, tracks) = withContext(Dispatchers.IO) {
                    runCatching {
                        val root = org.json.JSONObject(rawJson)
                        val tok = root.optString("vkAccessToken", "")
                        val cid = root.optString("vkClientId", "")
                        val ck = cookieHeader.ifBlank {
                            runCatching { CookieManager.getInstance().getCookie("https://m.vk.ru").orEmpty() }.getOrDefault("")
                        }
                        store.saveVkWebAuth(tok, cid, ck)
                    }
                    val playlistId = "vk_" + UUID.randomUUID().toString().take(8)
                    val (name, parsedTracks) = PlaylistParsers.parseVkScrapedJson(playlistId, rawJson)
                    require(parsedTracks.isNotEmpty()) { "На открытой странице не найдены аудиозаписи. Прокрутите список треков и попробуйте снова." }
                    val playlistEntry = PlaylistEntry(id = playlistId, name = name, sourcePlatform = SourcePlatform.VK, sourceUrl = "webview")
                    store.upsertPlaylistAndTracks(playlistEntry, parsedTracks)
                    playlistEntry to parsedTracks
                }
                onSelectedPlaylist(entry.id)
                val blocked = tracks.count { !it.originalAvailable }
                onBanner("ВК («${entry.name}»): загружено ${tracks.size} треков, недоступно на ВК: $blocked")
            }.onFailure { err ->
                onBanner("Ошибка разбора ВК: ${err.message}")
            }
        }
    }

    fun importYmFromWebViewJson(rawJson: String, cookieHeader: String = "") {
        scope.launch {
            onBusy("Загружаем треки Яндекс Музыки…")
            try {
                val (entry, allTracks) = withContext(Dispatchers.IO) {
                    if (cookieHeader.isNotBlank()) store.saveYmCookieHeader(cookieHeader)
                    val playlistId = "ym_" + UUID.randomUUID().toString().take(8)
                    val (name, parsedTracks) = PlaylistParsers.parseYmWebViewJson(playlistId, rawJson)
                    val pendingIds = runCatching {
                        val arr = org.json.JSONObject(rawJson).optJSONArray("pendingTrackIds")
                        if (arr == null) emptyList()
                        else (0 until arr.length()).mapNotNull { idx -> arr.optString(idx).takeIf { it.isNotBlank() } }
                    }.getOrDefault(emptyList())
                    val existingYmIds = parsedTracks.mapNotNull { it.ymTrackId }.toSet()
                    val missingIds = pendingIds.filterNot { it in existingYmIds }
                    val hydrated = if (missingIds.isNotEmpty()) {
                        ymImporter.hydrateTrackIds(playlistId, missingIds, name)
                    } else {
                        emptyList()
                    }
                    val merged = (parsedTracks + hydrated).distinctBy { it.ymTrackId ?: it.id }
                    require(merged.isNotEmpty()) { "Треки Яндекс Музыки не найдены. Откройте «Мне нравится» или плейлист." }
                    val playlistEntry = PlaylistEntry(
                        id = playlistId,
                        name = name,
                        sourcePlatform = SourcePlatform.YANDEX_MUSIC,
                        sourceUrl = "webview"
                    )
                    store.upsertPlaylistAndTracks(playlistEntry, merged)
                    playlistEntry to merged
                }
                onSelectedPlaylist(entry.id)
                onBanner("ЯМ («${entry.name}»): загружено ${allTracks.size} треков")
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                onBanner("Ошибка разбора ЯМ: ${err.message}")
            } finally {
                onBusy(null)
            }
        }
    }

    fun importSharedUris(uris: List<android.net.Uri>, autoPlayFirst: Boolean) {
        if (uris.isEmpty()) return
        scope.launch {
            onBusy("Импортируем файлы в медиатеку…")
            try {
                val res = LocalAudioImporter.importSharedUris(app, store.audioDir, uris)
                res.onSuccess { imported ->
                    var totalTracks = 0
                    var targetPlaylistId: String? = null
                    var firstAutoPlayCue: List<TrackItem>? = null
                    if (imported.audioTracks.isNotEmpty()) {
                        val entry = PlaylistEntry(
                            id = LocalAudioImporter.SHARED_PLAYLIST_ID,
                            name = "Из файлов и чатов",
                            sourcePlatform = SourcePlatform.LOCAL_FILE
                        )
                        withContext(Dispatchers.IO) {
                            store.syncPlaylistIncremental(entry, imported.audioTracks)
                        }
                        totalTracks += imported.audioTracks.size
                        targetPlaylistId = entry.id
                        if (autoPlayFirst) {
                            onPlayTracks(imported.audioTracks, imported.audioTracks.first().id)
                        }
                    }
                    for (plText in imported.playlists) {
                        if (plText.isCue) {
                            val prelim = com.savewave.app.importer.CueSheetParser.parse(plText.rawText, fallbackName = plText.name)
                            val refName = prelim.referencedAudioFile?.substringAfterLast('/')?.substringAfterLast('\\')?.lowercase()
                            val refStem = refName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
                            val normRefStem = refStem?.let { com.savewave.app.healer.TrackMatcher.normalize(it) }.orEmpty()
                            val matchedImported = if (!refName.isNullOrBlank()) {
                                imported.audioTracks.firstOrNull { t ->
                                    imported.audioDisplayNames[t.id]?.lowercase() == refName ||
                                        t.localPath?.lowercase()?.endsWith(refName) == true
                                }
                            } else null
                            val matchedStore = if (matchedImported == null && !refName.isNullOrBlank()) {
                                store.state.value.tracks.firstOrNull { t ->
                                    if (!t.isPlayableOffline) return@firstOrNull false
                                    val lp = t.localPath?.lowercase().orEmpty()
                                    lp.endsWith(refName) || (normRefStem.length >= 4 && (
                                        com.savewave.app.healer.TrackMatcher.normalize(t.title) == normRefStem ||
                                            com.savewave.app.healer.TrackMatcher.normalize(t.albumName.orEmpty()) == normRefStem
                                        ))
                                }
                            } else null
                            val matchedTrack = matchedImported ?: matchedStore ?: imported.audioTracks.singleOrNull()
                            val cueRes = com.savewave.app.importer.CueSheetParser.parse(
                                rawCueText = plText.rawText,
                                fallbackName = plText.name,
                                resolvedAudioPath = matchedTrack?.localPath,
                                resolvedAudioExt = matchedTrack?.localExt,
                                totalAudioDurationMs = (matchedTrack?.durationSec ?: 0L) * 1000L
                            )
                            if (cueRes.tracks.isNotEmpty()) {
                                withContext(Dispatchers.IO) {
                                    store.upsertPlaylistAndTracks(cueRes.playlist, cueRes.tracks)
                                }
                                totalTracks += cueRes.tracks.size
                                if (targetPlaylistId == null) targetPlaylistId = cueRes.playlist.id
                                if (firstAutoPlayCue == null && cueRes.tracks.any { it.isPlayableOffline }) {
                                    firstAutoPlayCue = cueRes.tracks
                                }
                            }
                        } else {
                            val pid = "txt_" + UUID.randomUUID().toString().take(8)
                            val parsed = PlaylistParsers.parseM3uOrText(pid, plText.rawText, SourcePlatform.M3U)
                            if (parsed.isNotEmpty()) {
                                val entry = PlaylistEntry(pid, plText.name, SourcePlatform.M3U)
                                withContext(Dispatchers.IO) {
                                    store.upsertPlaylistAndTracks(entry, parsed)
                                }
                                totalTracks += parsed.size
                                if (targetPlaylistId == null) targetPlaylistId = pid
                            }
                        }
                    }
                    if (autoPlayFirst && imported.audioTracks.isEmpty() && firstAutoPlayCue != null) {
                        onPlayTracks(firstAutoPlayCue!!, firstAutoPlayCue!!.firstOrNull { it.isPlayableOffline }?.id)
                    }
                    if (targetPlaylistId != null) onSelectedPlaylist(targetPlaylistId)
                    onBanner(
                        if (totalTracks > 0) "Импортировано треков из файлов: $totalTracks"
                        else "Не удалось извлечь аудиотреки из открытых файлов"
                    )
                }.onFailure { err ->
                    onBanner("Ошибка импорта файла: ${err.message}")
                }
            } finally {
                onBusy(null)
            }
        }
    }

    fun importM3uOrText(playlistName: String, rawText: String) {
        scope.launch {
            runCatching {
                val playlistId = "txt_" + UUID.randomUUID().toString().take(8)
                val tracks = PlaylistParsers.parseM3uOrText(playlistId, rawText, SourcePlatform.MANUAL)
                require(tracks.isNotEmpty()) { "Не найдено строк вида «Исполнитель - Название»." }
                val entry = PlaylistEntry(
                    id = playlistId,
                    name = playlistName.trim().ifBlank { "Мой список" },
                    sourcePlatform = SourcePlatform.MANUAL
                )
                store.upsertPlaylistAndTracks(entry, tracks)
                onSelectedPlaylist(playlistId)
                onBanner("Добавлено ${tracks.size} треков в «${entry.name}»")
            }.onFailure { err ->
                onBanner("Ошибка импорта: ${err.message}")
            }
        }
    }

    fun syncPlaylistByUrl(playlistId: String) {
        val pl = store.state.value.playlists.firstOrNull { it.id == playlistId } ?: return
        if (pl.id == LocalAudioImporter.LOCAL_PLAYLIST_ID || pl.sourcePlatform == SourcePlatform.LOCAL_FILE) {
            onScanLocalAudioLibrary()
            return
        }
        if (pl.sourceUrl.isBlank()) {
            onBanner("У этого плейлиста нет ссылки источника для обновления")
            return
        }
        if (!app.isNetworkAllowed()) {
            onBanner("Отключите оффлайн-режим для синхронизации")
            return
        }
        importAnyLink(pl.sourceUrl)
    }

    fun searchAcrossPlatforms(query: String) {
        val clean = query.trim()
        if (clean.isBlank()) return
        if (YoutubeMediaDownloader.isYoutubeVideoUrl(clean)) {
            onInspectYoutubeLink(clean)
            return
        }
        if (!app.isNetworkAllowed()) {
            onBanner("Отключите оффлайн-режим для онлайн-поиска")
            return
        }
        val myGen = searchGen.incrementAndGet()
        if (vpnSearchBusy.compareAndSet(true, false)) onBusy(null)
        searchJob?.cancel()
        searchJob = scope.launch {
            _isSearchingCross.value = true
            try {
                val vkToken = store.getVkWebToken()
                val vkClientId = store.getVkClientId()
                val vkCookie = store.getVkCookieHeader().ifBlank {
                    runCatching { CookieManager.getInstance().getCookie("https://m.vk.ru").orEmpty() }.getOrDefault("")
                }
                val ymHasAuth = store.getYmToken().isNotBlank() || store.getYmCookieHeader().isNotBlank()
                val (vkRes, initialOtherRes) = coroutineScope {
                    val vkDeferred = async {
                        if (vkToken.isNotBlank() || vkCookie.isNotBlank()) {
                            vkImporter.searchVkAudio(clean, vkToken, vkClientId, vkCookie)
                        } else {
                            emptyList()
                        }
                    }
                    val otherDeferred = async { searchHealer.searchAcrossServices(clean, ymHasAuth) }
                    vkDeferred.await() to otherDeferred.await()
                }
                var otherRes = initialOtherRes
                if (otherRes.isEmpty() && store.state.value.proxy.mode == ProxyMode.BUILTIN_AUTO && !app.vpnManager.isRunning()) {
                    if (myGen == searchGen.get()) {
                        vpnSearchBusy.set(true)
                        onBusy("Подключаем встроенный VPN для поиска…")
                    }
                    if (app.vpnManager.ensureConnectedForAutoFallback()) {
                        otherRes = searchHealer.searchAcrossServices(clean, ymHasAuth)
                    }
                    if (myGen == searchGen.get() && vpnSearchBusy.compareAndSet(true, false)) {
                        onBusy(null)
                    }
                }
                ensureActive()
                val combined = AudioHealer.dedupCrossResults(vkRes + otherRes)
                if (myGen == searchGen.get()) {
                    _crossSearchResults.value = combined
                    if (combined.isEmpty()) {
                        onBanner("Ничего не найдено по запросу «$clean»")
                    }
                }
            } finally {
                if (myGen == searchGen.get()) {
                    if (vpnSearchBusy.compareAndSet(true, false)) onBusy(null)
                    _isSearchingCross.value = false
                }
            }
        }
    }

    fun downloadOrPlayCrossResult(item: CrossSearchResult, playImmediately: Boolean) {
        onReplaceTransferJob {
            val playlistId = "search_tuneark"
            val srcPlatform = when (item.source) {
                "ВК" -> SourcePlatform.VK
                "SoundCloud" -> SourcePlatform.SOUNDCLOUD
                "YouTube" -> SourcePlatform.YOUTUBE
                "Deezer" -> SourcePlatform.DEEZER
                "Яндекс" -> SourcePlatform.YANDEX_MUSIC
                else -> SourcePlatform.MANUAL
            }
            val directCandUrl = item.url.takeIf { item.source == "SoundCloud" || item.source == "YouTube" }
            val trackId = PlaylistParsers.stableTrackId(playlistId, item.artist, item.title, item.url.hashCode())
            val incoming = TrackItem(
                id = trackId,
                playlistId = playlistId,
                artist = item.artist,
                title = item.title,
                albumName = item.albumName,
                ymTrackId = item.ymTrackId,
                durationSec = item.durationSec,
                sourcePlatform = srcPlatform,
                originalAvailable = true,
                directStreamUrl = item.directStreamUrl,
                coverUrl = item.coverUrl,
                status = TrackStatus.AVAILABLE_ORIGINAL,
                healedSource = item.source.takeIf { directCandUrl != null || item.directStreamUrl != null },
                healedUrl = directCandUrl,
                matchConfidence = if (directCandUrl != null || item.directStreamUrl != null) 1.0 else 0.0
            )
            val saved = withContext(Dispatchers.IO) {
                store.upsertSingleTrack(
                    PlaylistEntry(playlistId, "Найденное (TuneArk)", SourcePlatform.MANUAL, "search"),
                    incoming
                )
            }
            if (saved.isPlayableOffline && playImmediately) {
                onPlayTracks(listOf(saved), saved.id)
                return@onReplaceTransferJob
            }
            if (!playImmediately) {
                withContext(Dispatchers.IO) { store.setHealQueue(listOf(saved.id)) }
                HealWorker.enqueueQueue(app, playlistId)
                onBanner("Трек «${saved.title}» поставлен в загрузку")
                return@onReplaceTransferJob
            }
            withContext(Dispatchers.IO) {
                store.updateTrackIfPresent(saved.id) { it.copy(status = TrackStatus.HEALING, lastError = null) }
            }
            onActiveTransfer(ActiveTransferUi(saved.id, "${saved.artist} — ${saved.title}", "Получаем поток (${item.source})…"))
            try {
                val qualityMode = store.state.value.qualityMode
                var attempt = attemptCrossDownload(saved, item, qualityMode)
                if (attempt.filePair == null && store.state.value.proxy.mode == ProxyMode.BUILTIN_AUTO && !app.vpnManager.isRunning()) {
                    onActiveTransfer(ActiveTransferUi(saved.id, "${saved.artist} — ${saved.title}", "Подключаем встроенный VPN…"))
                    if (app.vpnManager.ensureConnectedForAutoFallback()) {
                        onActiveTransfer(ActiveTransferUi(saved.id, "${saved.artist} — ${saved.title}", "Повторяем загрузку через VPN…"))
                        attempt = attemptCrossDownload(saved, item, qualityMode)
                    }
                }
                val readyPair = attempt.filePair
                if (readyPair != null) {
                    val (file, ext) = readyPair
                    onActiveTransfer(ActiveTransferUi(saved.id, "${saved.artist} — ${saved.title}", "Записываем теги и обложку…"))
                    withContext(Dispatchers.IO) {
                        AudioTagWriter.writeTagsAndArtIfSupported(app, file, ext, saved, "TuneArk", app.artworkLyricsRepo)
                    }
                    val finalTrack = saved.copy(
                        status = TrackStatus.READY_OFFLINE,
                        healedSource = attempt.usedSource,
                        healedUrl = attempt.usedUrl.ifBlank { null },
                        localPath = file.absolutePath,
                        localExt = ext,
                        lastError = null
                    )
                    withContext(Dispatchers.IO) {
                        store.updateTrackIfPresent(saved.id) { finalTrack }
                        store.flushNow(withBackup = false)
                    }
                    onPlayTracks(listOf(finalTrack), finalTrack.id)
                } else {
                    withContext(Dispatchers.IO) {
                        store.updateTrackIfPresent(saved.id) { it.copy(status = TrackStatus.UNRESOLVED, lastError = attempt.lastErr) }
                    }
                    onBanner("Не удалось воспроизвести: ${attempt.lastErr}")
                }
            } catch (ce: CancellationException) {
                withContext(Dispatchers.IO) {
                    store.updateTrackIfPresent(saved.id) { it.copy(status = TrackStatus.AVAILABLE_ORIGINAL) }
                }
                throw ce
            }
        }
    }

    private data class CrossDownloadAttempt(
        val filePair: Pair<File, String>?,
        val usedUrl: String,
        val usedSource: String,
        val lastErr: String
    )

    private suspend fun attemptCrossDownload(
        saved: TrackItem,
        item: CrossSearchResult,
        qualityMode: AudioQualityMode
    ): CrossDownloadAttempt {
        var downloadedPair: Pair<File, String>? = null
        var usedUrl = saved.healedUrl ?: ""
        var usedSource = saved.healedSource ?: item.source
        var lastErr = "Не удалось получить аудио-поток"

        val savedDirect = saved.directStreamUrl
        if (!savedDirect.isNullOrBlank() && AudioHealer.isAllowedVkStreamUrl(savedDirect)) {
            searchHealer.downloadDirectAudioFile(savedDirect, store.audioDir, saved.id)
                .onSuccess {
                    downloadedPair = it
                    usedUrl = savedDirect
                    usedSource = "VK"
                }
                .onFailure { lastErr = "ВК: ${it.message ?: "ошибка"}" }
        }
        val savedYmId = saved.ymTrackId
        if (downloadedPair == null && !savedYmId.isNullOrBlank()) {
            val ymToken = store.getYmToken()
            val ymCookie = store.getYmCookieHeader()
            if (ymToken.isNotBlank() || ymCookie.isNotBlank()) {
                val ymStream = ymImporter.resolveDirectStream(savedYmId, ymToken, ymCookie, qualityMode)
                if (ymStream != null) {
                    searchHealer.downloadGenericDirectAudio(ymStream.url, store.audioDir, saved.id, ymStream.ext)
                        .onSuccess {
                            downloadedPair = it
                            usedUrl = ymStream.url
                            usedSource = if (it.second == "flac") "YM FLAC" else "YM ${ymStream.bitrateKbps}k"
                        }
                        .onFailure { lastErr = it.message ?: lastErr }
                }
            }
        }
        val savedHealedUrl = saved.healedUrl
        if (downloadedPair == null && !savedHealedUrl.isNullOrBlank()) {
            searchHealer.downloadAudioToFile(savedHealedUrl, store.audioDir, saved.id, qualityMode)
                .onSuccess { downloadedPair = it }
                .onFailure { lastErr = "${item.source}: ${it.message ?: "ошибка"}" }
        }
        if (downloadedPair == null) {
            val candidates = when (val res = searchHealer.findReplacements(saved, preferSoundCloud = true)) {
                is HealResolution.AutoMatched -> listOf(res.candidate) + res.alternatives
                is HealResolution.NeedsConfirmation -> res.candidates
                is HealResolution.Unresolved -> emptyList()
            }.filter { it.url != saved.healedUrl }.distinctBy { it.url }.take(4)
            for (cand in candidates) {
                val resDl = searchHealer.downloadAudioToFile(cand.url, store.audioDir, saved.id, qualityMode)
                if (resDl.isSuccess) {
                    downloadedPair = resDl.getOrNull()
                    usedUrl = cand.url
                    usedSource = cand.source
                    break
                } else {
                    lastErr = "${cand.source}: ${resDl.exceptionOrNull()?.message ?: "ошибка"}"
                }
            }
        }
        return CrossDownloadAttempt(downloadedPair, usedUrl, usedSource, lastErr)
    }

    fun close() {
        searchJob?.cancel()
    }
}
