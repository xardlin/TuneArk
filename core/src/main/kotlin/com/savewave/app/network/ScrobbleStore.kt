package com.savewave.app.network

import com.savewave.app.model.AppDatabaseState
import com.savewave.app.model.PendingScrobbleEvent
import kotlinx.coroutines.flow.StateFlow

/** Pure-JVM storage contract required by [ScrobbleManager]. */
interface ScrobbleStore {
    val state: StateFlow<AppDatabaseState>
    fun enqueuePendingScrobble(event: PendingScrobbleEvent)
    fun getListenBrainzToken(): String
    fun getLastFmApiKey(): String
    fun getLastFmApiSecret(): String
    fun getLastFmSessionKey(): String
    fun applyScrobbleFlushResults(
        lbSentIds: Set<String>,
        lfmSentIds: Set<String>,
        lbTtlCutoffSec: Long,
        listenBrainzEnabled: Boolean,
        lastFmEnabled: Boolean
    ): Int
}
