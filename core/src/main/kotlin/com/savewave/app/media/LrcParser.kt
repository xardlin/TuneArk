package com.savewave.app.media

data class LyricLine(
    val timeMs: Long,
    val text: String
)

/**
 * Pure-JVM LRC parser and binary-search line matcher shared across Android and Desktop.
 */
object LrcParser {
    val TIME_RE = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val OFFSET_RE = Regex("""\[offset:([+-]?\d+)]""", RegexOption.IGNORE_CASE)

    fun isSynced(raw: String): Boolean = raw.contains('[') && TIME_RE.containsMatchIn(raw)

    fun parse(lrc: String): List<LyricLine> {
        val offsetMs = OFFSET_RE.find(lrc)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
        val rawEntries = mutableListOf<LyricLine>()
        for (rawLine in lrc.lines()) {
            val matches = TIME_RE.findAll(rawLine).toList()
            if (matches.isEmpty()) continue
            val text = TIME_RE.replace(rawLine, "").trim()
            if (text.isBlank()) continue
            for (m in matches) {
                val min = m.groupValues[1].toLongOrNull() ?: continue
                val sec = m.groupValues[2].toLongOrNull() ?: continue
                if (sec !in 0L..59L) continue
                val fracStr = m.groupValues[3]
                val msPart = when (fracStr.length) {
                    0 -> 0L
                    1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                    else -> fracStr.take(3).toLongOrNull() ?: 0L
                }
                val totalMs = ((min * 60_000L) + (sec * 1000L) + msPart + offsetMs).coerceAtLeast(0L)
                rawEntries += LyricLine(totalMs, text)
            }
        }
        if (rawEntries.isEmpty()) return emptyList()
        val sorted = rawEntries.sortedBy { it.timeMs }
        val deduped = ArrayList<LyricLine>(sorted.size)
        for (entry in sorted) {
            val lastIdx = deduped.lastIndex
            if (lastIdx >= 0 && deduped[lastIdx].timeMs == entry.timeMs) {
                deduped[lastIdx] = LyricLine(entry.timeMs, "${deduped[lastIdx].text}\n${entry.text}")
            } else {
                deduped += entry
            }
        }
        return deduped
    }

    /** Binary-searches the active lyric line for [positionMs], or -1 if empty or before first line. */
    fun activeLineIndex(lines: List<LyricLine>, positionMs: Long): Int {
        if (lines.isEmpty() || positionMs < lines[0].timeMs) return -1
        var lo = 0
        var hi = lines.lastIndex
        var ans = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].timeMs <= positionMs) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }
}
