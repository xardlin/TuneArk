package com.savewave.app.ui.coordinators

import android.net.Uri
import com.savewave.app.SaveWaveApp
import com.savewave.app.data.TrackStore
import com.savewave.app.healer.DownloadedYoutubeMedia
import com.savewave.app.healer.YoutubeFormatOption
import com.savewave.app.healer.YoutubeMediaDownloader
import com.savewave.app.healer.YoutubeMediaOptions
import com.savewave.app.importer.PlaylistParsers
import com.savewave.app.media.AudioTagWriter
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.ProxyMode
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.app.recognize.ShazamRecognizer
import com.savewave.app.ui.ActiveTransferUi
import com.savewave.app.ui.ShazamUiStage
import com.savewave.app.ui.ShazamUiState
import com.savewave.app.vpn.BuiltInVpnManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Coordinates Shazam microphone recognition and YouTube link inspection/download flows. */
internal class ShazamYoutubeCoordinator(
    private val app: SaveWaveApp,
    private val store: TrackStore,
    private val ytDownloader: YoutubeMediaDownloader,
    private val shazamRecognizer: ShazamRecognizer,
    private val scope: CoroutineScope,
    private val onBusy: (String?) -> Unit,
    private val onBanner: (String) -> Unit,
    private val onActiveTransfer: (ActiveTransferUi?) -> Unit,
    private val onReplaceTransferJob: (suspend () -> Unit) -> Unit,
    private val onSearchAcrossPlatforms: (String) -> Unit,
    private val onPlayTracks: (List<TrackItem>, String) -> Unit
) {
    private val _shazamState = MutableStateFlow(ShazamUiState())
    val shazamState: StateFlow<ShazamUiState> = _shazamState.asStateFlow()

    private val _youtubeOptions = MutableStateFlow<YoutubeMediaOptions?>(null)
    val youtubeOptions: StateFlow<YoutubeMediaOptions?> = _youtubeOptions.asStateFlow()

    private val _lastSavedVideo = MutableStateFlow<Pair<Uri, String>?>(null)
    val lastSavedVideo: StateFlow<Pair<Uri, String>?> = _lastSavedVideo.asStateFlow()

    private var shazamJob: Job? = null

    fun startShazamRecognition(onRecognizedQuery: (String) -> Unit) {
        shazamJob?.cancel()
        shazamJob = scope.launch {
            try {
                _shazamState.value = ShazamUiState(stage = ShazamUiStage.LISTENING, micProgress = 0f)
                val sig = shazamRecognizer.captureSignatureFromMic(app, durationSec = 8) { p ->
                    _shazamState.value = ShazamUiState(stage = ShazamUiStage.LISTENING, micProgress = p)
                }
                _shazamState.value = ShazamUiState(stage = ShazamUiStage.RECOGNIZING, micProgress = 1f)
                var res = shazamRecognizer.recognizeSignature(sig)
                if (res.isFailure && store.state.value.proxy.mode == ProxyMode.BUILTIN_AUTO &&
                    !app.vpnManager.isRunning() && BuiltInVpnManager.isNetworkOrBlockError(res.exceptionOrNull())
                ) {
                    onBusy("Подключаем встроенный VPN для распознавания…")
                    if (app.vpnManager.ensureConnectedForAutoFallback()) {
                        res = shazamRecognizer.recognizeSignature(sig)
                    }
                    onBusy(null)
                }
                res.onSuccess { match ->
                    if (match != null) {
                        _shazamState.value = ShazamUiState(stage = ShazamUiStage.MATCHED, match = match)
                        val q = "${match.artist} - ${match.title}"
                        onRecognizedQuery(q)
                        onSearchAcrossPlatforms(q)
                    } else {
                        _shazamState.value = ShazamUiState()
                        onBanner("Трек не распознан — поднесите телефон ближе к звуку")
                    }
                }.onFailure { err ->
                    _shazamState.value = ShazamUiState()
                    onBanner("Ошибка распознавания: ${err.message}")
                }
            } catch (ce: CancellationException) {
                _shazamState.value = ShazamUiState()
                throw ce
            } catch (t: Throwable) {
                _shazamState.value = ShazamUiState()
                onBanner(t.message ?: "Ошибка записи микрофона")
            }
        }
    }

    fun cancelShazamRecognition() {
        shazamJob?.cancel()
        shazamJob = null
        _shazamState.value = ShazamUiState()
    }

    fun clearShazamMatch() {
        _shazamState.value = ShazamUiState()
    }

    fun inspectYoutubeLink(rawUrl: String) {
        scope.launch {
            onBusy("Читаем доступные форматы YouTube…")
            var res = ytDownloader.inspectYoutubeUrl(rawUrl)
            if (res.isFailure && store.state.value.proxy.mode == ProxyMode.BUILTIN_AUTO &&
                !app.vpnManager.isRunning() && BuiltInVpnManager.isNetworkOrBlockError(res.exceptionOrNull())
            ) {
                onBusy("Подключаем встроенный VPN для YouTube…")
                if (app.vpnManager.ensureConnectedForAutoFallback()) {
                    res = ytDownloader.inspectYoutubeUrl(rawUrl)
                }
            }
            onBusy(null)
            res.onSuccess { opts -> _youtubeOptions.value = opts }
                .onFailure { err -> onBanner("YouTube: ${err.message ?: "не удалось получить форматы"}") }
        }
    }

    fun dismissYoutubeOptions() {
        _youtubeOptions.value = null
    }

    fun clearLastSavedVideo() {
        _lastSavedVideo.value = null
    }

    fun downloadYoutubeOption(media: YoutubeMediaOptions, option: YoutubeFormatOption) {
        _youtubeOptions.value = null
        onReplaceTransferJob {
            val playlistId = "search_tuneark"
            val trackId = PlaylistParsers.stableTrackId(playlistId, media.author, media.title, media.pageUrl.hashCode())
            val transferKey = if (option.isVideo) "yt_vid_${media.pageUrl.hashCode()}" else trackId
            onActiveTransfer(ActiveTransferUi(transferKey, media.title, "Подготовка (${option.title})…", 0L, 0L))
            var res = ytDownloader.downloadOption(app, media, option, store.audioDir, trackId) { stage, r, tot ->
                onActiveTransfer(ActiveTransferUi(transferKey, media.title, stage, r, tot))
            }
            if (res.isFailure && store.state.value.proxy.mode == ProxyMode.BUILTIN_AUTO &&
                !app.vpnManager.isRunning() && BuiltInVpnManager.isNetworkOrBlockError(res.exceptionOrNull())
            ) {
                onActiveTransfer(ActiveTransferUi(transferKey, media.title, "Подключаем встроенный VPN и обновляем поток…", 0L, 0L))
                if (app.vpnManager.ensureConnectedForAutoFallback()) {
                    val freshMedia = ytDownloader.inspectYoutubeUrl(media.pageUrl).getOrNull()
                    val freshOption = freshMedia?.let { ytDownloader.findMatchingOption(it, option) } ?: option
                    val effectiveMedia = freshMedia ?: media
                    res = ytDownloader.downloadOption(app, effectiveMedia, freshOption, store.audioDir, trackId) { stage, r, tot ->
                        onActiveTransfer(ActiveTransferUi(transferKey, effectiveMedia.title, stage, r, tot))
                    }
                }
            }
            res.onSuccess { downloaded ->
                when (downloaded) {
                    is DownloadedYoutubeMedia.Audio -> {
                        val item = TrackItem(
                            id = trackId,
                            playlistId = playlistId,
                            artist = media.author,
                            title = media.title,
                            durationSec = media.durationSec,
                            sourcePlatform = SourcePlatform.YOUTUBE,
                            originalAvailable = true,
                            coverUrl = media.coverUrl,
                            status = TrackStatus.READY_OFFLINE,
                            healedSource = "YouTube (${downloaded.ext.uppercase()})",
                            healedUrl = media.pageUrl,
                            matchConfidence = 1.0,
                            localPath = downloaded.file.absolutePath,
                            localExt = downloaded.ext
                        )
                        withContext(Dispatchers.IO) {
                            AudioTagWriter.writeTagsAndArtIfSupported(app, downloaded.file, downloaded.ext, item, "TuneArk", app.artworkLyricsRepo)
                            store.upsertSingleTrack(
                                PlaylistEntry(playlistId, "Найденное (TuneArk)", SourcePlatform.MANUAL, "search"),
                                item
                            )
                        }
                        onPlayTracks(listOf(item), item.id)
                        onBanner("Аудио скачано (${option.title}) и добавлено в плеер")
                    }
                    is DownloadedYoutubeMedia.Video -> {
                        _lastSavedVideo.value = downloaded.contentUri to downloaded.displayName
                        onBanner("Видео сохранено в Фильмы/TuneArk: ${downloaded.displayName}")
                    }
                }
            }.onFailure { err ->
                onBanner("Ошибка YouTube: ${err.message ?: "сбой загрузки"}")
            }
        }
    }

    fun close() {
        shazamJob?.cancel()
    }
}
