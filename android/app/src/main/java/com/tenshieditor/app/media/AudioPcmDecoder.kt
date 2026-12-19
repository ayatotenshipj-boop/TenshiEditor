package com.tenshieditor.app.media

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class DecodedMonoAudio(
    val pcmI16Le: ByteArray,
    val sampleRate: Int,
    val durationUs: Long,
    val isAacCompatible: Boolean,
    val firstPtsUs: Long = 0L,
    val waveformPeaks: List<Float> = emptyList(),
    val truncatedByWatchdog: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DecodedMonoAudio) return false
        return pcmI16Le.contentEquals(other.pcmI16Le) &&
            sampleRate == other.sampleRate &&
            durationUs == other.durationUs &&
            isAacCompatible == other.isAacCompatible &&
            firstPtsUs == other.firstPtsUs &&
            waveformPeaks == other.waveformPeaks
    }

    override fun hashCode(): Int {
        var result = pcmI16Le.contentHashCode()
        result = 31 * result + sampleRate
        result = 31 * result + durationUs.hashCode()
        result = 31 * result + isAacCompatible.hashCode()
        result = 31 * result + firstPtsUs.hashCode()
        result = 31 * result + waveformPeaks.hashCode()
        return result
    }
}

/**
 * 2nd-order Butterworth Low-Pass biquad filter used for anti-aliasing before integer decimation
 * so high-frequency hi-hats / cymbals never fold down into the 40–140 Hz kick detection band.
 */
private class AntiAliasLowPass(sampleRate: Double, cutoffHz: Double) {
    private val b0: Double
    private val b1: Double
    private val b2: Double
    private val a1: Double
    private val a2: Double
    private var z1: Double = 0.0
    private var z2: Double = 0.0

    init {
        val fc = cutoffHz.coerceIn(100.0, sampleRate * 0.45)
        val w0 = 2.0 * PI * fc / sampleRate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / sqrt(2.0)
        val a0 = 1.0 + alpha
        b0 = ((1.0 - cosW0) * 0.5) / a0
        b1 = (1.0 - cosW0) / a0
        b2 = ((1.0 - cosW0) * 0.5) / a0
        a1 = (-2.0 * cosW0) / a0
        a2 = (1.0 - alpha) / a0
    }

    fun process(sample: Float): Float {
        val x = sample.toDouble()
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y.toFloat()
    }
}

/**
 * Decodes a selected audio track directly into a compact mono PCM16 little-endian [ByteArray]
 * downsampled cleanly (with Butterworth anti-aliasing) to <= 22,050 Hz, while:
 * - Capturing exact `firstPtsUs` so AAC/MP3 encoder priming delay (23–48 ms) is compensated.
 * - Supporting PCM 8-bit, 16-bit, 24-bit packed, 32-bit int, and 32-bit float formats.
 * - Streaming full-track waveform peaks across the ENTIRE song (no 180 s stretch/desync).
 * - Computing true decoded duration when `KEY_DURATION` is missing or inaccurate (VBR MP3/WAV).
 * - Checking coroutine cancellation and enforcing a stall/wall-clock watchdog.
 */
object AudioPcmDecoder {
    private const val MAX_ANALYSIS_SECONDS = 480 // Up to 8 min (~10.5M samples @ 22.05 kHz < 16M Rust cap)
    private const val TARGET_MAX_SAMPLE_RATE = 22_050
    private const val TIMEOUT_US = 10_000L
    private const val MAX_DECODE_WALL_MS = 45_000L
    private const val MAX_STALL_TRIES = 400
    private const val ENCODING_PCM_24BIT_PACKED_COMPAT = 21
    private const val ENCODING_PCM_32BIT_COMPAT = 22

    suspend fun decodeMonoPcm(
        context: Context,
        uri: Uri,
        waveformBucketCount: Int = 240,
    ): DecodedMonoAudio = withContext(Dispatchers.IO) {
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
            val declaredDurationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION).takeIf { it > 0L }
            } else {
                null
            }
            val isAac = mime.equals("audio/mp4a-latm", ignoreCase = true)

            var decimation = (sourceSampleRate / TARGET_MAX_SAMPLE_RATE).coerceAtLeast(1)
            var effectiveSampleRate = (sourceSampleRate / decimation).coerceAtLeast(8_000)
            var maxOutputSamples = effectiveSampleRate * MAX_ANALYSIS_SECONDS
            var antiAliasFilter = if (decimation > 1) {
                AntiAliasLowPass(sourceSampleRate.toDouble(), effectiveSampleRate * 0.42)
            } else {
                null
            }

            val pcmOut = ByteArrayOutputStream(minOf(maxOutputSamples * 2, 1_024 * 1_024))
            var writtenSamples = 0
            var decimationCounter = 0
            var firstPtsUs: Long? = null
            var totalDecodedSourceFrames = 0L

            // Streaming full-track waveform peaks: store coarse chunks (~20 ms each) and resample
            // cleanly to `waveformBucketCount` at EOF once true duration is known.
            val safeBuckets = waveformBucketCount.coerceIn(0, 4_096)
            var coarseChunkFrames = (sourceSampleRate / 50).coerceAtLeast(128)
            val coarsePeaks = ArrayList<Float>(1024)
            var chunkFrameCounter = 0
            var chunkMaxAbs = 0f

            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var truncatedByWatchdog = false
            var stallCount = 0
            val decodeStartMs = SystemClock.elapsedRealtime()

            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (SystemClock.elapsedRealtime() - decodeStartMs > MAX_DECODE_WALL_MS) {
                    truncatedByWatchdog = true
                    break
                }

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
                        stallCount++
                        if (inputDone && stallCount >= 200) {
                            outputDone = true
                        } else if (stallCount >= MAX_STALL_TRIES) {
                            outputDone = true
                        }
                    }

                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        stallCount = 0
                        val outFmt = decoder.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sourceSampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                .coerceAtLeast(8_000)
                            decimation = (sourceSampleRate / TARGET_MAX_SAMPLE_RATE).coerceAtLeast(1)
                            effectiveSampleRate = (sourceSampleRate / decimation).coerceAtLeast(8_000)
                            maxOutputSamples = effectiveSampleRate * MAX_ANALYSIS_SECONDS
                            antiAliasFilter = if (decimation > 1) {
                                AntiAliasLowPass(sourceSampleRate.toDouble(), effectiveSampleRate * 0.42)
                            } else {
                                null
                            }
                            coarseChunkFrames = (sourceSampleRate / 50).coerceAtLeast(128)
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
                        stallCount = 0
                        val outBuf = decoder.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            if (firstPtsUs == null) {
                                firstPtsUs = bufferInfo.presentationTimeUs.coerceAtLeast(0L)
                            }
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val slice = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN)

                            decodeFramesFromBuffer(
                                slice = slice,
                                channelCount = channelCount,
                                pcmEncoding = pcmEncoding,
                            ) { monoSample ->
                                totalDecodedSourceFrames++
                                val clamped = monoSample.coerceIn(-1f, 1f)

                                // Full-track streaming waveform peaks (never stops at MAX_ANALYSIS_SECONDS)
                                if (safeBuckets > 0) {
                                    chunkMaxAbs = max(chunkMaxAbs, abs(clamped))
                                    chunkFrameCounter++
                                    if (chunkFrameCounter >= coarseChunkFrames) {
                                        coarsePeaks.add(chunkMaxAbs)
                                        chunkMaxAbs = 0f
                                        chunkFrameCounter = 0
                                    }
                                }

                                // Anti-aliased decimated PCM16 stream for Rust beat detector
                                if (writtenSamples < maxOutputSamples) {
                                    val filtered = antiAliasFilter?.process(clamped) ?: clamped
                                    decimationCounter++
                                    if (decimationCounter >= decimation) {
                                        decimationCounter = 0
                                        val quantized = (filtered.coerceIn(-1f, 1f) * 32_767f)
                                            .roundToInt()
                                            .coerceIn(-32_768, 32_767)
                                        pcmOut.write(quantized and 0xFF)
                                        pcmOut.write((quantized ushr 8) and 0xFF)
                                        writtenSamples++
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

            if (safeBuckets > 0 && chunkFrameCounter > 0) {
                coarsePeaks.add(chunkMaxAbs)
            }

            val decodedDurationUs = if (totalDecodedSourceFrames > 0L) {
                (totalDecodedSourceFrames * 1_000_000L) / sourceSampleRate.toLong() + (firstPtsUs ?: 0L)
            } else {
                0L
            }
            val finalDurationUs = when {
                declaredDurationUs != null && decodedDurationUs > 0L ->
                    max(declaredDurationUs, decodedDurationUs)
                declaredDurationUs != null -> declaredDurationUs
                decodedDurationUs > 0L -> decodedDurationUs
                else -> 10_000_000L
            }.coerceAtLeast(100_000L)

            val peaks = resamplePeaks(coarsePeaks, safeBuckets)

            DecodedMonoAudio(
                pcmI16Le = pcmOut.toByteArray(),
                sampleRate = effectiveSampleRate,
                durationUs = finalDurationUs,
                isAacCompatible = isAac,
                firstPtsUs = firstPtsUs ?: 0L,
                waveformPeaks = peaks,
                truncatedByWatchdog = truncatedByWatchdog,
            )
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private inline fun decodeFramesFromBuffer(
        slice: ByteBuffer,
        channelCount: Int,
        pcmEncoding: Int,
        onMonoSample: (Float) -> Unit,
    ) {
        val invChannels = 1f / channelCount.coerceAtLeast(1).toFloat()
        when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val floatBuf = slice.asFloatBuffer()
                val frameCount = floatBuf.remaining() / channelCount
                for (f in 0 until frameCount) {
                    var acc = 0f
                    for (ch in 0 until channelCount) {
                        val s = floatBuf.get()
                        if (s.isFinite()) acc += s.coerceIn(-1f, 1f)
                    }
                    onMonoSample(acc * invChannels)
                }
            }

            AudioFormat.ENCODING_PCM_8BIT -> {
                val frameCount = slice.remaining() / channelCount
                for (f in 0 until frameCount) {
                    var acc = 0f
                    for (ch in 0 until channelCount) {
                        val unsigned = slice.get().toInt() and 0xFF
                        acc += (unsigned - 128) / 128f
                    }
                    onMonoSample(acc * invChannels)
                }
            }

            ENCODING_PCM_24BIT_PACKED_COMPAT -> {
                val bytesPerFrame = channelCount * 3
                val frameCount = slice.remaining() / bytesPerFrame
                for (f in 0 until frameCount) {
                    var acc = 0f
                    for (ch in 0 until channelCount) {
                        val b0 = slice.get().toInt() and 0xFF
                        val b1 = slice.get().toInt() and 0xFF
                        val b2 = slice.get().toInt() // signed MSB
                        val sample24 = (b2 shl 16) or (b1 shl 8) or b0
                        acc += sample24 / 8_388_608f
                    }
                    onMonoSample(acc * invChannels)
                }
            }

            ENCODING_PCM_32BIT_COMPAT -> {
                val intBuf = slice.asIntBuffer()
                val frameCount = intBuf.remaining() / channelCount
                for (f in 0 until frameCount) {
                    var acc = 0f
                    for (ch in 0 until channelCount) {
                        acc += (intBuf.get().toDouble() / 2_147_483_648.0).toFloat()
                    }
                    onMonoSample(acc * invChannels)
                }
            }

            else -> {
                // Default ENCODING_PCM_16BIT
                val shortBuf = slice.asShortBuffer()
                val frameCount = shortBuf.remaining() / channelCount
                for (f in 0 until frameCount) {
                    var acc = 0f
                    for (ch in 0 until channelCount) {
                        acc += shortBuf.get().toFloat() / 32_768f
                    }
                    onMonoSample(acc * invChannels)
                }
            }
        }
    }

    private fun resamplePeaks(coarse: List<Float>, targetBuckets: Int): List<Float> {
        if (targetBuckets <= 0) return emptyList()
        if (coarse.isEmpty()) return List(targetBuckets) { 0f }
        val n = coarse.size
        return List(targetBuckets) { b ->
            val start = (b * n) / targetBuckets
            val end = (((b + 1) * n) / targetBuckets).coerceAtLeast(start + 1).coerceAtMost(n)
            var peak = 0f
            for (i in start until end) {
                val v = coarse[i]
                if (v > peak) peak = v
            }
            peak.coerceIn(0f, 1f)
        }
    }
}
