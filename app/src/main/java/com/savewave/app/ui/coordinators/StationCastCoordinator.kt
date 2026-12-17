package com.savewave.app.ui.coordinators

import com.savewave.app.SaveWaveApp
import com.savewave.app.healer.TrackMatcher
import com.savewave.app.model.TrackItem
import com.savewave.app.station.DiscoveredStation
import com.savewave.app.station.StationCastUiState
import com.savewave.app.station.StationConnStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Coordinates Yandex Station discovery, cast connection, and playback handoff for SaveWaveViewModel. */
internal class StationCastCoordinator(
    private val app: SaveWaveApp,
    private val scope: CoroutineScope,
    private val onBanner: (String) -> Unit
) {
    val state: StateFlow<StationCastUiState> = app.stationCastManager.state

    fun discover() {
        if (!app.isNetworkAllowed()) {
            onBanner("Отключите оффлайн-режим для поиска Станций")
            return
        }
        scope.launch {
            val res = app.stationCastManager.discoverStations()
            res.onFailure { err -> onBanner(err.message ?: "Станции не найдены") }
        }
    }

    fun connect(
        station: DiscoveredStation,
        tracks: List<TrackItem>,
        currentTrackId: String?,
        selectedPlaylistId: String?,
        onPauseLocalPlayer: () -> Unit
    ) {
        onPauseLocalPlayer()
        val curTrack = currentTrackId?.let { id -> tracks.firstOrNull { it.id == id && it.isPlayableOffline } }
        val pid = curTrack?.playlistId ?: selectedPlaylistId
        val queue = tracks.filter { (pid == null || it.playlistId == pid) && it.isPlayableOffline }
        if (queue.isNotEmpty()) {
            val idx = curTrack?.let { ct -> queue.indexOfFirst { it.id == ct.id }.coerceAtLeast(0) } ?: 0
            app.stationCastManager.playQueue(queue, idx)
        }
        app.stationCastManager.connect(station)
    }

    fun resetPinAndConnect(station: DiscoveredStation, onPauseLocalPlayer: () -> Unit) {
        onPauseLocalPlayer()
        app.stationCastManager.resetPinAndConnect(station)
    }

    fun disconnect() = app.stationCastManager.disconnect()

    fun handoffToStation(
        tracks: List<TrackItem>,
        currentTrackId: String?,
        positionMs: Long,
        selectedPlaylistId: String?,
        onPauseLocalPlayer: () -> Unit
    ) {
        if (state.value.status != StationConnStatus.CONNECTED) {
            onBanner("Сначала подключитесь к Станции")
            return
        }
        val curTrack = currentTrackId?.let { id -> tracks.firstOrNull { it.id == id && it.isPlayableOffline } }
        if (curTrack == null) {
            onBanner("На телефоне сейчас нет активного оффлайн-трека")
            return
        }
        val queue = tracks.filter { it.playlistId == curTrack.playlistId && it.isPlayableOffline }
            .ifEmpty { tracks.filter { (selectedPlaylistId == null || it.playlistId == selectedPlaylistId) && it.isPlayableOffline } }
            .ifEmpty { listOf(curTrack) }
        val idx = queue.indexOfFirst { it.id == curTrack.id }.coerceAtLeast(0)
        onPauseLocalPlayer()
        app.stationCastManager.playQueue(queue, idx, initialSeekSec = (positionMs / 1000L).coerceAtLeast(0L))
        onBanner("Передано на Станцию: ${curTrack.title}")
    }

    fun handoffFromStation(
        tracks: List<TrackItem>,
        onStartLocalQueue: (queue: List<TrackItem>, startTrackId: String, positionMs: Long) -> Unit
    ) {
        val st = state.value
        if (st.status != StationConnStatus.CONNECTED) {
            onBanner("Станция не подключена")
            return
        }
        val posMs = (st.playerState.progressSec * 1000.0).toLong().coerceAtLeast(0L)
        val castQueue = st.activeQueue.filter { it.isPlayableOffline }
        if (castQueue.isNotEmpty()) {
            val activeRaw = st.activeQueue.getOrNull(st.activeIndex)
            val target = (activeRaw?.id?.let { id -> castQueue.firstOrNull { it.id == id } })
                ?: castQueue[st.activeIndex.coerceIn(0, castQueue.lastIndex)]
            app.stationCastManager.sendPause()
            onStartLocalQueue(castQueue, target.id, posMs)
            onBanner("Продолжаем на телефоне: ${target.title}")
            return
        }
        val titleNorm = TrackMatcher.normalize(st.playerState.title)
        val artistNorm = TrackMatcher.normalize(st.playerState.artist)
        val matched = if (titleNorm.isNotBlank()) {
            tracks.firstOrNull { t ->
                t.isPlayableOffline &&
                    TrackMatcher.normalize(t.title) == titleNorm &&
                    (artistNorm.isBlank() || TrackMatcher.normalize(t.artist).contains(artistNorm) || artistNorm.contains(TrackMatcher.normalize(t.artist)))
            }
        } else null
        if (matched == null) {
            onBanner("На Станции играет внешний поток — трек не найден в локальной библиотеке")
            return
        }
        val queue = tracks.filter { it.playlistId == matched.playlistId && it.isPlayableOffline }.ifEmpty { listOf(matched) }
        app.stationCastManager.sendPause()
        onStartLocalQueue(queue, matched.id, posMs)
        onBanner("Забрали на телефон: ${matched.title}")
    }

    fun setVolume(volume01: Double) = app.stationCastManager.sendVolume(volume01)

    fun switchToBluetooth() {
        app.stationCastManager.enableStationBluetooth()
        onBanner("Отправлена команда Bluetooth на Станцию. Выберите Станцию в Bluetooth телефона")
    }
}
