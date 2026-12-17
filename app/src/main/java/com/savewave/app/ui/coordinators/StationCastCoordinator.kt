package com.savewave.app.ui.coordinators

import com.savewave.app.SaveWaveApp
import com.savewave.app.model.TrackItem
import com.savewave.app.station.DiscoveredStation
import com.savewave.app.station.StationCastUiState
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

    fun setVolume(volume01: Double) = app.stationCastManager.sendVolume(volume01)

    fun switchToBluetooth() {
        app.stationCastManager.enableStationBluetooth()
        onBanner("Отправлена команда Bluetooth на Станцию. Выберите Станцию в Bluetooth телефона")
    }
}
