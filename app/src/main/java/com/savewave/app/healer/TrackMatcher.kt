package com.savewave.app.healer

import com.savewave.app.model.MatchCandidate
import java.text.Normalizer
import kotlin.math.abs

object TrackMatcher {

    private val NOISE_SUFFIX_RE = Regex(
        """\s*[\(\[]\s*(?:official\s*(?:music\s*)?(?:video|audio)|lyric\s*video|lyrics?|audio|explicit|remaster(?:ed)?(?:\s*\d{4})?|single\s*edit|album\s*version|hd|4k)\s*[\)\]]""",
        RegexOption.IGNORE_CASE
    )
    private val DOMAIN_OR_SITE_TAG_RE = Regex(
        """\s*[\(\[\{][^\)\]\}]*?(?:vk\.com|vk\.ru|t\.me|instagram|youtube|\.com\b|\.ru\b|\.net\b|\.org\b|www\.|post-hardcore|amazingmovies)[^\)\]\}]*[\)\]\}]""",
        RegexOption.IGNORE_CASE
    )
    private val PAREN_META_RE = Regex(
        """\s*\([^()]*\b(?:OVA|OST|OP\s*\d*|ED\s*\d*|vol\.?\s*\d+|\d{4})\b[^()]*\)""",
        RegexOption.IGNORE_CASE
    )
    private val SQUARE_META_RE = Regex(
        """\s*\[[^\[\]]*\b(?:OVA|OST|OP\s*\d*|ED\s*\d*|vol\.?\s*\d+|\d{4})\b[^\[\]]*\]""",
        RegexOption.IGNORE_CASE
    )
    private val TOPIC_SUFFIX_RE = Regex("""\s*-\s*Topic\s*$""", RegexOption.IGNORE_CASE)
    private val TRACK_NUM_PREFIX_RE = Regex("""^\s*\d{1,2}\s*[\.\-]\s+""")
    private val FEAT_RE = Regex("""\s*\b(?:feat\.?|ft\.?|featuring)\b\s*""", RegexOption.IGNORE_CASE)
    private val NON_WORD_RE = Regex("""[^\p{L}\p{N}\s]""")
    private val MULTI_SPACE_RE = Regex("""\s+""")

    fun buildSearchQuery(artist: String, title: String): String {
        fun cleanPart(raw: String): String {
            var s = Normalizer.normalize(raw, Normalizer.Form.NFKC)
            s = DOMAIN_OR_SITE_TAG_RE.replace(s, " ")
            s = NOISE_SUFFIX_RE.replace(s, " ")
            s = PAREN_META_RE.replace(s, " ")
            s = SQUARE_META_RE.replace(s, " ")
            s = TOPIC_SUFFIX_RE.replace(s, "")
            s = TRACK_NUM_PREFIX_RE.replace(s, "")
            s = FEAT_RE.replace(s, " ")
            return MULTI_SPACE_RE.replace(s, " ").trim()
        }
        val a = cleanPart(artist)
        val t = cleanPart(title)
        return "$a $t".trim()
    }

    private val VERSION_QUALIFIERS = listOf(
        "live", "cover", "remix", "slowed", "reverb", "nightcore",
        "karaoke", "instrumental", "8d", "sped up", "reaction",
        "teaser", "shorts", "acoustic", "кавер", "ремикс", "минус", "караоке"
    )

    fun normalize(raw: String): String {
        var s = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        s = DOMAIN_OR_SITE_TAG_RE.replace(s, " ")
        s = NOISE_SUFFIX_RE.replace(s, " ")
        s = s.lowercase().replace('ё', 'е')
        s = FEAT_RE.replace(s, " ")
        s = s.replace("&", " and ")
        s = NON_WORD_RE.replace(s, " ")
        return MULTI_SPACE_RE.replace(s, " ").trim()
    }

    fun tokenOverlap(expected: String, candidate: String): Double {
        val expNorm = normalize(expected)
        val candNorm = normalize(candidate)
        if (expNorm.isBlank() || candNorm.isBlank()) return 0.0
        if (candNorm == expNorm) return 1.0
        if (expNorm.length >= 5 && (" $candNorm ").contains(" $expNorm ")) return 0.95

        val expTokens = expNorm.split(" ").filter { it.length >= 2 }.toSet()
        if (expTokens.isEmpty()) return if (candNorm.contains(expNorm)) 1.0 else 0.0
        val candTokens = candNorm.split(" ").toSet()
        val matched = expTokens.count { tok -> tok in candTokens || (tok.length >= 4 && candNorm.contains(tok)) }
        return matched.toDouble() / expTokens.size.toDouble()
    }

    fun findDisallowedQualifier(candidateText: String, originalText: String): String? {
        val candPadded = " ${normalize(candidateText)} "
        val origPadded = " ${normalize(originalText)} "
        return VERSION_QUALIFIERS.firstOrNull { q ->
            candPadded.contains(" $q ") && !origPadded.contains(" $q ")
        }
    }

    fun scoreCandidate(
        source: String,
        candidateTitle: String,
        candidateUploader: String,
        candidateUrl: String,
        candidateDurationSec: Long,
        targetArtist: String,
        targetTitle: String,
        targetDurationSec: Long
    ): MatchCandidate {
        val origCombined = "$targetArtist $targetTitle"
        val candCombined = "$candidateTitle $candidateUploader"
        val badQualifier = findDisallowedQualifier(candCombined, origCombined)
        if (badQualifier != null) {
            return MatchCandidate(
                source = source,
                title = candidateTitle,
                uploader = candidateUploader,
                url = candidateUrl,
                durationSec = candidateDurationSec,
                confidence = 0.0,
                reason = "Несовпадение версии: $badQualifier"
            )
        }

        if (candidateDurationSec in 1..34 || candidateDurationSec > 900) {
            return MatchCandidate(
                source = source,
                title = candidateTitle,
                uploader = candidateUploader,
                url = candidateUrl,
                durationSec = candidateDurationSec,
                confidence = 0.0,
                reason = "Длительность вне нормы (${candidateDurationSec}с)"
            )
        }

        val titleScore = tokenOverlap(targetTitle, candidateTitle)
        val artistScore = maxOf(
            tokenOverlap(targetArtist, candidateUploader),
            tokenOverlap(targetArtist, candidateTitle)
        )

        if (titleScore < 0.6 || artistScore < 0.5) {
            return MatchCandidate(
                source = source,
                title = candidateTitle,
                uploader = candidateUploader,
                url = candidateUrl,
                durationSec = candidateDurationSec,
                confidence = 0.15,
                reason = "Слабое совпадение артиста/названия"
            )
        }

        val durationScore = when {
            targetDurationSec <= 0L || candidateDurationSec <= 0L -> 0.70
            else -> {
                val delta = abs(candidateDurationSec - targetDurationSec)
                val maxAllowed = maxOf(15L, (targetDurationSec * 0.06).toLong())
                when {
                    delta <= 3L -> 1.0
                    delta <= 8L -> 0.85
                    delta <= maxAllowed -> 0.65
                    else -> {
                        return MatchCandidate(
                            source = source,
                            title = candidateTitle,
                            uploader = candidateUploader,
                            url = candidateUrl,
                            durationSec = candidateDurationSec,
                            confidence = 0.1,
                            reason = "Расхождение длительности ${delta}с"
                        )
                    }
                }
            }
        }

        val isTopicOrOfficial = candidateUploader.endsWith(" - Topic", ignoreCase = true) ||
            candidateTitle.contains("official audio", ignoreCase = true)
        val versionScore = if (isTopicOrOfficial) 1.0 else 0.75

        val total = (0.35 * artistScore) + (0.35 * titleScore) + (0.20 * durationScore) + (0.10 * versionScore)
        return MatchCandidate(
            source = source,
            title = candidateTitle,
            uploader = candidateUploader,
            url = candidateUrl,
            durationSec = candidateDurationSec,
            confidence = total.coerceIn(0.0, 1.0),
            reason = if (isTopicOrOfficial) "Студийный канал/Topic" else "Совпадение метаданных"
        )
    }

    const val AUTO_ACCEPT_CONFIDENCE = 0.88
    const val CONFIRM_MIN_CONFIDENCE = 0.70
}
