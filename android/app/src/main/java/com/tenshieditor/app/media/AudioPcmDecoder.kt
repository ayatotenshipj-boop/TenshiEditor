package com.tenshieditor.app.media

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteOrder
import kotlin.math.roundToInt

data class DecodedMonoAudio(
    val pcmI16Le: ByteArray,
    val sampleRate: Int,
    val durationUs: Long,
    val isAacCompatible: Boolean,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DecodedMonoAudio) return false
        return pcmI16Le.contentEquals(other.pcmI16Le) &&
            sampleRate == other.sampleRate &&
            durationUs == other.durationUs &&
            isAacCompatible == other.isAacCompatible
    }

    override fun hashCode(): Int {
        var result = pcmI16Le.contentHashCode()
        result = 31 * result + sampleRate
        result = 31 * result + durationUs.hashCode()
        result = 31 * result + isAacCompatible.hashCode()
        return result
    }
}

/**
 * Decodes a selected audio track directly into a compact mono PCM16 little-endian [ByteArray]
 * downsampled on the fly to <= 22,050 Hz (max ~7.9 MB for 3 minutes instead of >450 MB boxed floats).
 * Handles [MediaCodec.INFO_OUTPUT_FORMAT_CHANGED] (HE-AAC/SBR 2x sample rate) and PCM float/16-bit formats.
 */
object AudioPcmDecoder {
    private const val MAX_ANALYSIS_SECONDS = 180
    private const val TARGET_MAX_SAMPLE_RATE = 22_050
    private const val TIMEOUT_US = 10_000L

    suspend fun decodeMonoPcm(context: Context, uri: Uri): DecodedMonoAudio =
        withContext(Dispatchers.IO) {
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            try {
                extractor.setDataSource(context, uri, null)
                val audioTrackIndex = (0 until extractor.trackCount).firstOrNull { idx ->
                    val mime = extractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME).orEmpty()
                    mime.startsWith("audio/")
                } ?: error("Nenhuma faixa de áudio encontrada no arquivo")

                extractor.selectTrack(audioTrackIndex)
                val format = extractor.getTrackFormat(audioTrackIndex)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: "audio/mp4a-latm"
                var sourceSampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8_000)
                } else {
                    44_100
                }
                var channelCount = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                } else {
                    2
                }
                var pcmEncoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                    format.getInteger(MediaFormat.KEY_PCM_ENCODING)
                } else {
                    AudioFormat.ENCODING_PCM_16BIT
                }
                val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(100_000L)
                } else {
                    10_000_000L
                }
                val isAac = mime.equals("audio/mp4a-latm", ignoreCase = true)

                var decimation = (sourceSampleRate / TARGET_MAX_SAMPLE_RATE).coerceAtLeast(1)
                var effectiveSampleRate = (sourceSampleRate / decimation).coerceAtLeast(8_000)
                var maxOutputSamples = effectiveSampleRate * MAX_ANALYSIS_SECONDS

                val pcmOut = ByteArrayOutputStream(minOf(maxOutputSamples * 2, 1_024 * 1_024))
                var writtenSamples = 0
                var decimationCounter = 0
                var decimationAcc = 0f

                val decoder = MediaCodec.createDecoderByType(mime)
                codec = decoder
                decoder.configure(format, null, null, 0)
                decoder.start()

                val bufferInfo = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var drainStallCount = 0

                while (!outputDone && writtenSamples < maxOutputSamples) {
                    if (!inputDone) {
                        val inIdx = decoder.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val inBuf = decoder.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                val sampleSize = extractor.readSampleData(inBuf, 0)
                                if (sampleSize < 0) {
                                    decoder.queueInputBuffer(
                                        inIdx,
                                        0,
                                        0,
                                        0L,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                    )
                                    inputDone = true
                                } else {
                                    decoder.queueInputBuffer(
                                        inIdx,
                                        0,
                                        sampleSize,
                                        extractor.sampleTime.coerceAtLeast(0L),
                                        0,
                                    )
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIdx = decoder.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (inputDone) {
                                drainStallCount++
                                if (drainStallCount >= 200) {
                                    outputDone = true
                                }
                            }
                        }

                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            drainStallCount = 0
                            val outFmt = decoder.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sourceSampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                    .coerceAtLeast(8_000)
                                decimation = (sourceSampleRate / TARGET_MAX_SAMPLE_RATE).coerceAtLeast(1)
                                effectiveSampleRate = (sourceSampleRate / decimation).coerceAtLeast(8_000)
                                maxOutputSamples = effectiveSampleRate * MAX_ANALYSIS_SECONDS
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                    .coerceAtLeast(1)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            }
                        }

                        outIdx >= 0 -> {
                            drainStallCount = 0
                            val outBuf = decoder.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                val slice = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN)

                                if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                    val floatBuf = slice.asFloatBuffer()
                                    val frameCount = floatBuf.remaining() / channelCount
                                    for (f in 0 until frameCount) {
                                        if (writtenSamples >= maxOutputSamples) break
                                        var acc = 0f
                                        for (ch in 0 until channelCount) {
                                            val sample = floatBuf.get()
                                            if (sample.isFinite()) {
                                                acc += sample.coerceIn(-1f, 1f)
                                            }
                                        }
                                        decimationAcc += (acc / channelCount.toFloat())
                                        decimationCounter++
                                        if (decimationCounter >= decimation) {
                                            val avg = (decimationAcc / decimation.toFloat()).coerceIn(-1f, 1f)
                                            val quantized = (avg * 32_767f).roundToInt().coerceIn(-32_768, 32_767)
                                            pcmOut.write(quantized and 0xFF)
                                            pcmOut.write((quantized ushr 8) and 0xFF)
                                            writtenSamples++
                                            decimationAcc = 0f
                                            decimationCounter = 0
                                        }
                                    }
                                } else {
                                    val shortBuf = slice.asShortBuffer()
                                    val frameCount = shortBuf.remaining() / channelCount
                                    for (f in 0 until frameCount) {
                                        if (writtenSamples >= maxOutputSamples) break
                                        var acc = 0f
                                        for (ch in 0 until channelCount) {
                                            acc += shortBuf.get().toFloat() / 32_768f
                                        }
                                        decimationAcc += (acc / channelCount.toFloat())
                                        decimationCounter++
                                        if (decimationCounter >= decimation) {
                                            val avg = (decimationAcc / decimation.toFloat()).coerceIn(-1f, 1f)
                                            val quantized = (avg * 32_767f).roundToInt().coerceIn(-32_768, 32_767)
                                            pcmOut.write(quantized and 0xFF)
                                            pcmOut.write((quantized ushr 8) and 0xFF)
                                            writtenSamples++
                                            decimationAcc = 0f
                                            decimationCounter = 0
                                        }
                                    }
                                }
                            }
                            decoder.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }

                DecodedMonoAudio(
                    pcmI16Le = pcmOut.toByteArray(),
                    sampleRate = effectiveSampleRate,
                    durationUs = durationUs,
                    isAacCompatible = isAac,
                )
            } finally {
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { extractor.release() }
            }
        }
}
