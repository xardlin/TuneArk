package com.savewave.app.recognize

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import com.savewave.app.model.TrackItem
import io.github.hitenpatel.songprint.Pcm
import io.github.hitenpatel.songprint.SignatureGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

data class AudioDuplicateGroup(
    val keep: TrackItem,
    val duplicates: List<TrackItem>,
    val similarity: Double
)

/**
 * Decodes a mid-track audio snippet to 16 kHz mono PCM16 for:
 * 1) Shazam online recognition (METADATA_UNKNOWN auto-tagging)
 * 2) Offline energy-delta acoustic fingerprint for cross-codec duplicate detection
 */
object AudioFingerprintEngine {

    private const val TARGET_RATE = 16_000
    private const val SNIPPET_SEC = 10

    suspend fun decodeMidTrackMono16k(
        context: Context,
        localPath: String,
        snippetSec: Int = SNIPPET_SEC
    ): ShortArray? = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            if (localPath.startsWith("content://")) {
                extractor.setDataSource(context, Uri.parse(localPath), null)
            } else {
                val f = File(localPath)
                if (!f.isFile || f.length() <= 0L) return@withContext null
                extractor.setDataSource(f.absolutePath)
            }
            var audioIdx = -1
            var fmt: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioIdx = i
                    fmt = f
                    break
                }
            }
            if (audioIdx < 0 || fmt == null) return@withContext null
            extractor.selectTrack(audioIdx)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return@withContext null
            val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            val snippetUs = snippetSec * 1_000_000L
            val startUs = if (durUs > snippetUs + 10_000_000L) (durUs - snippetUs) / 2L else 0L
            if (startUs > 0L) {
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }

            var sampleRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44_100
            var channelCount = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(fmt, null, null, 0)
                start()
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching {
                    val outFmt = codec.outputFormat
                    if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    }
                }
            }

            var maxInputSamples = (sampleRate * channelCount * snippetSec).coerceAtLeast(16_000)
            var rawOut = ShortArray(minOf(maxInputSamples, 44_100 * 2 * 12).coerceAtLeast(4096))
            var rawSize = 0
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var loops = 0

            while (!outputDone && loops < 2500 && rawSize < maxInputSamples) {
                currentCoroutineContext().ensureActive()
                loops++
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(buf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                        maxInputSamples = (sampleRate * channelCount * snippetSec).coerceAtLeast(16_000)
                        rawSize = 0
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val slice = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN)
                            val cap = maxInputSamples - rawSize
                            when (pcmEncoding) {
                                AudioFormat.ENCODING_PCM_16BIT -> {
                                    val sb = slice.asShortBuffer()
                                    val toTake = minOf(sb.remaining(), cap)
                                    if (toTake > 0) {
                                        if (rawSize + toTake > rawOut.size) {
                                            rawOut = rawOut.copyOf(maxOf(rawOut.size * 2, rawSize + toTake))
                                        }
                                        sb.get(rawOut, rawSize, toTake)
                                        rawSize += toTake
                                    }
                                }
                                AudioFormat.ENCODING_PCM_FLOAT -> {
                                    val fb = slice.asFloatBuffer()
                                    val toTake = minOf(fb.remaining(), cap)
                                    if (toTake > 0) {
                                        if (rawSize + toTake > rawOut.size) {
                                            rawOut = rawOut.copyOf(maxOf(rawOut.size * 2, rawSize + toTake))
                                        }
                                        for (k in 0 until toTake) {
                                            val v = (fb.get() * 32767f).toInt().coerceIn(-32767, 32767)
                                            rawOut[rawSize++] = v.toShort()
                                        }
                                    }
                                }
                                else -> {
                                    codec.releaseOutputBuffer(outIdx, false)
                                    return@withContext null
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                    }
                }
            }
            if (rawSize < sampleRate * channelCount) return@withContext null
            val interleaved = if (rawSize == rawOut.size) rawOut else rawOut.copyOf(rawSize)
            if (sampleRate == TARGET_RATE && channelCount == 1) interleaved
            else Pcm.resampleToMono16k(interleaved, sampleRate, channelCount.coerceAtLeast(1))
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    suspend fun recognizeLocalFile(
        context: Context,
        recognizer: ShazamRecognizer,
        localPath: String
    ): Result<ShazamMatchResult?> {
        val pcm16k = decodeMidTrackMono16k(context, localPath, snippetSec = 10)
            ?: return Result.failure(IllegalStateException("Не удалось декодировать аудиофайл"))
        val sig = runCatching { SignatureGenerator().generateSignature(pcm16k) }
            .getOrElse { return Result.failure(it) }
        return recognizer.recognizeSignature(RecordedAudioSignature(sig, pcm16k.size))
    }

    /**
     * Lightweight offline acoustic hash (2x64 = 128 bits) derived from temporal & band-energy deltas.
     * Invariant to volume scaling and tolerant to MP3/AAC/FLAC re-encoding.
     */
    fun computeEnergyHash(pcm16k: ShortArray): LongArray {
        val frames = 33
        val bands = 4
        if (pcm16k.size < frames * 64) return LongArray(2)
        val frameLen = pcm16k.size / frames
        val energies = Array(frames) { DoubleArray(bands) }
        for (f in 0 until frames) {
            val start = f * frameLen
            val end = minOf(start + frameLen, pcm16k.size)
            var sumSq = 0.0
            var diff1 = 0.0
            var diff2 = 0.0
            var zcr = 0.0
            var prev = pcm16k[start].toDouble()
            var prev2 = prev
            for (i in start + 1 until end) {
                val cur = pcm16k[i].toDouble()
                sumSq += cur * cur
                val d1 = cur - prev
                diff1 += d1 * d1
                val d2 = cur - 2.0 * prev + prev2
                diff2 += d2 * d2
                if ((cur >= 0.0) != (prev >= 0.0)) zcr += 1.0
                prev2 = prev
                prev = cur
            }
            val n = (end - start).coerceAtLeast(1).toDouble()
            val rms = sqrt(sumSq / n) + 1e-6
            energies[f][0] = rms
            energies[f][1] = sqrt(diff1 / n) / rms
            energies[f][2] = sqrt(diff2 / n) / rms
            energies[f][3] = zcr / n
        }
        val bits = LongArray(2)
        var bitIdx = 0
        for (f in 0 until frames - 1) {
            for (b in 0 until bands) {
                val curVal = energies[f + 1][b] - energies[f][b]
                if (curVal > 0.0) {
                    val word = bitIdx / 64
                    val shift = bitIdx % 64
                    bits[word] = bits[word] or (1L shl shift)
                }
                bitIdx++
            }
        }
        return bits
    }

    fun hammingSimilarity(a: LongArray, b: LongArray): Double {
        if (a.size != b.size || a.isEmpty()) return 0.0
        var diffBits = 0
        for (i in a.indices) {
            diffBits += java.lang.Long.bitCount(a[i] xor b[i])
        }
        val totalBits = a.size * 64.0
        return (1.0 - diffBits / totalBits).coerceIn(0.0, 1.0)
    }

    /** Frame-shift tolerant similarity across +-6 frames (~1.5s) to handle seek/encoder-delay offsets. */
    fun bestAlignedSimilarity(a: LongArray, b: LongArray): Double {
        if (a.size != 2 || b.size != 2) return hammingSimilarity(a, b)
        val totalFrames = 32
        val bands = 4
        var best = hammingSimilarity(a, b)
        for (shift in -6..6) {
            if (shift == 0) continue
            val startF = maxOf(0, -shift)
            val endF = minOf(totalFrames, totalFrames - shift)
            val overlapBits = (endF - startF) * bands
            if (overlapBits <= 0) continue
            var diff = 0
            for (f in startF until endF) {
                val baseA = f * bands
                val baseB = (f + shift) * bands
                for (band in 0 until bands) {
                    val ia = baseA + band
                    val ib = baseB + band
                    val bitA = (a[ia ushr 6] ushr (ia and 63)) and 1L
                    val bitB = (b[ib ushr 6] ushr (ib and 63)) and 1L
                    if (bitA != bitB) diff++
                }
            }
            val sim = (1.0 - diff / overlapBits.toDouble()).coerceIn(0.0, 1.0)
            if (sim > best) best = sim
        }
        return best
    }

    fun formatQualityRank(track: TrackItem): Int {
        val ext = track.localExt?.lowercase().orEmpty()
        val extScore = when (ext) {
            "flac", "alac" -> 50
            "wav" -> 45
            "m4a", "aac", "opus" -> 30
            "mp3" -> 25
            "ogg" -> 20
            else -> 10
        }
        val sizeBonus = track.localPath?.takeIf { !it.startsWith("content://") }?.let { p ->
            (File(p).length() / (1024L * 1024L)).toInt().coerceAtMost(20)
        } ?: 0
        return extScore + sizeBonus
    }

    suspend fun findAudioDuplicates(
        context: Context,
        tracks: List<TrackItem>,
        similarityThreshold: Double = 0.84,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): List<AudioDuplicateGroup> = withContext(Dispatchers.IO) {
        val offline = tracks
            .filter { it.isPlayableOffline && !it.localPath.isNullOrBlank() && !it.isVirtualClip && it.durationSec > 10L }
            .sortedBy { it.durationSec }
        if (offline.size < 2) return@withContext emptyList()

        // O(n log n) duration window pre-filter (±3s)
        val candidates = ArrayList<TrackItem>()
        for (i in offline.indices) {
            val cur = offline[i]
            val hasPrev = i > 0 && abs(cur.durationSec - offline[i - 1].durationSec) <= 3L
            val hasNext = i + 1 < offline.size && abs(offline[i + 1].durationSec - cur.durationSec) <= 3L
            if (hasPrev || hasNext) candidates += cur
        }
        if (candidates.size < 2) return@withContext emptyList()

        val hashes = LinkedHashMap<String, Pair<TrackItem, LongArray>>()
        candidates.forEachIndexed { idx, t ->
            currentCoroutineContext().ensureActive()
            val pcm = decodeMidTrackMono16k(context, t.localPath!!, snippetSec = 8)
            if (pcm != null && pcm.size >= 33 * 64) {
                val h = computeEnergyHash(pcm)
                if (h.any { it != 0L }) {
                    hashes[t.id] = t to h
                }
            }
            onProgress(idx + 1, candidates.size)
        }

        // Sort highest-quality first so every duplicate in a cluster is verified directly against `keep`
        val entries = hashes.values.sortedByDescending { (track, _) -> formatQualityRank(track) }
        val consumed = HashSet<String>()
        val groups = mutableListOf<AudioDuplicateGroup>()
        for (i in entries.indices) {
            val (keepTrack, keepHash) = entries[i]
            if (keepTrack.id in consumed) continue
            val dups = mutableListOf<TrackItem>()
            var minSim = 1.0
            for (j in i + 1 until entries.size) {
                val (candTrack, candHash) = entries[j]
                if (candTrack.id in consumed) continue
                if (abs(keepTrack.durationSec - candTrack.durationSec) > 3L) continue
                val sim = bestAlignedSimilarity(keepHash, candHash)
                if (sim >= similarityThreshold) {
                    dups += candTrack
                    minSim = minOf(minSim, sim)
                }
            }
            if (dups.isNotEmpty()) {
                consumed += keepTrack.id
                dups.forEach { consumed += it.id }
                groups += AudioDuplicateGroup(
                    keep = keepTrack,
                    duplicates = dups,
                    similarity = minSim
                )
            }
        }
        groups
    }
}
