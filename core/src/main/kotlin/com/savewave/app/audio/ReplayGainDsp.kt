package com.savewave.app.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Pure-JVM ReplayGain DSP kernel: peak-aware linear gain, ~10ms smooth ramp,
 * C1 soft-clip knee above 0.92, and in-place Little-Endian PCM16 / Float32 processing.
 */
class ReplayGainDsp {
    @Volatile
    var targetGain: Float = 1.0f
        private set

    var currentGain: Float = 1.0f
        private set

    @Volatile
    private var rampStepPerSample: Float = 1.0f / 441f

    fun configure(sampleRateHz: Int, channelCount: Int) {
        val sr = sampleRateHz.coerceAtLeast(8_000)
        val ch = channelCount.coerceAtLeast(1)
        val rampFrames = max(1, (sr * 10L / 1000L).toInt())
        rampStepPerSample = 1.0f / (rampFrames * ch).toFloat()
    }

    fun setTrackGain(enabled: Boolean, trackGainDb: Float?, trackPeak: Float?) {
        targetGain = computeTargetGainLinear(enabled, trackGainDb, trackPeak)
    }

    fun snapToTarget() {
        currentGain = targetGain
    }

    fun reset() {
        targetGain = 1.0f
        currentGain = 1.0f
    }

    fun processPcm16(input: ByteBuffer, output: ByteBuffer) {
        input.order(ByteOrder.LITTLE_ENDIAN)
        output.order(ByteOrder.LITTLE_ENDIAN)
        val tg = targetGain
        var cg = currentGain
        if (abs(cg - 1.0f) < 1e-5f && abs(tg - 1.0f) < 1e-5f) {
            output.put(input)
            return
        }
        val stepLimit = rampStepPerSample
        while (input.remaining() >= 2) {
            cg = stepGain(cg, tg, stepLimit)
            val s = input.getShort().toFloat() / 32768.0f
            val y = softClip(s * cg)
            val outSample = (y * 32767.0f).roundToInt().coerceIn(-32768, 32767).toShort()
            output.putShort(outSample)
        }
        if (input.hasRemaining()) {
            output.put(input)
        }
        currentGain = cg
    }

    fun processPcmFloat(input: ByteBuffer, output: ByteBuffer) {
        input.order(ByteOrder.LITTLE_ENDIAN)
        output.order(ByteOrder.LITTLE_ENDIAN)
        val tg = targetGain
        var cg = currentGain
        if (abs(cg - 1.0f) < 1e-5f && abs(tg - 1.0f) < 1e-5f) {
            output.put(input)
            return
        }
        val stepLimit = rampStepPerSample
        while (input.remaining() >= 4) {
            cg = stepGain(cg, tg, stepLimit)
            val s = input.getFloat()
            output.putFloat(softClip(s * cg))
        }
        if (input.hasRemaining()) {
            output.put(input)
        }
        currentGain = cg
    }

    private fun stepGain(current: Float, target: Float, maxStep: Float): Float {
        val diff = target - current
        if (abs(diff) <= maxStep) return target
        return current + sign(diff) * maxStep
    }

    companion object {
        private const val KNEE_START = 0.92f
        private const val KNEE_WIDTH = 0.16f
        private const val KNEE_END = KNEE_START + KNEE_WIDTH // 1.08f

        fun computeTargetGainLinear(
            enabled: Boolean,
            trackGainDb: Float?,
            trackPeak: Float?
        ): Float {
            if (!enabled) return 1.0f
            if (trackGainDb == null || !trackGainDb.isFinite()) return 0.85f
            val adjDb = (trackGainDb - 3.0f).coerceIn(-12.0f, 6.0f)
            var linear = 10.0.pow(adjDb / 20.0).toFloat().coerceIn(0.20f, 2.0f)
            if (trackPeak != null && trackPeak.isFinite() && trackPeak > 0.01f) {
                val safePeakCeiling = 0.99f / trackPeak
                linear = min(linear, safePeakCeiling)
            }
            return linear.coerceIn(0.20f, 2.0f)
        }

        fun softClip(x: Float): Float {
            if (!x.isFinite()) return 0f
            val ax = abs(x)
            if (ax <= KNEE_START) return x
            if (ax >= KNEE_END) return sign(x)
            val u = (ax - KNEE_START) / KNEE_WIDTH
            val shaped = KNEE_START + 0.08f * (2.0f * u - u * u)
            return sign(x) * shaped.coerceIn(0f, 1.0f)
        }
    }
}
