package com.savewave.app.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.savewave.app.audio.ReplayGainDsp
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Media3 [BaseAudioProcessor] applying peak-aware ReplayGain normalization
 * and soft-clipping in the PCM domain (16-bit and 32-bit float).
 */
@UnstableApi
class ReplayGainAudioProcessor(
    private val dsp: ReplayGainDsp = ReplayGainDsp()
) : BaseAudioProcessor() {

    fun setTrackGain(enabled: Boolean, trackGainDb: Float?, trackPeak: Float?) {
        dsp.setTrackGain(enabled, trackGainDb, trackPeak)
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        if (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        dsp.configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return
        val out = replaceOutputBuffer(remaining)
        out.order(ByteOrder.LITTLE_ENDIAN)
        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> dsp.processPcm16(inputBuffer, out)
            C.ENCODING_PCM_FLOAT -> dsp.processPcmFloat(inputBuffer, out)
            else -> out.put(inputBuffer)
        }
        out.flip()
    }

    override fun onFlush() {
        dsp.snapToTarget()
    }

    override fun onReset() {
        dsp.reset()
    }
}
