package com.savewave.app.healer

data class CrossSearchResult(
    val title: String,
    val artist: String,
    val source: String,
    val url: String,
    val durationSec: Long,
    val coverUrl: String? = null,
    val albumName: String? = null,
    val ymTrackId: String? = null,
    val directStreamUrl: String? = null,
    val qualityBadge: String? = null
)
