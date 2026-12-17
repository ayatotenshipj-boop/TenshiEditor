package com.tenshieditor.app.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteOrder

data class DecodedMonoAudio(
    val samples: List<Float>,
    val sampleRate: Int,
    val durationUs: Long,
    val isAacCompatible: Boolean,
)

/**
 * Decodes a selected audio track to mono PCM [-1.0, 1.0] using Android's native
 * [MediaExtractor] + [MediaCodec] with a strict memory cap (no largeHeap, zero extra libs).
 */
object AudioPcmDecoder {
    private const val MAX_ANALYSIS_SECONDS = 180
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
                val sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                } else {
                    44_100
                }
                val channelCount = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                } else {
                    2
                }
                val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION)
                } else {
                    10_000_000L
                }
                val isAac = mime.equals("audio/mp4a-latm", ignoreCase = true)

                val maxSamples = sampleRate * MAX_ANALYSIS_SECONDS
                val mono = ArrayList<Float>(minOf(maxSamples, sampleRate * 30))

                val decoder = MediaCodec.createDecoderByType(mime)
                codec = decoder
                decoder.configure(format, null, null, 0)
                decoder.start()

                val bufferInfo = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false

                while (!outputDone && mono.size < maxSamples) {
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
                                        extractor.sampleTime,
                                        0,
                                    )
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIdx = decoder.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                    if (outIdx >= 0) {
                        val outBuf = decoder.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val shortBuf = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val frameCount = shortBuf.remaining() / channelCount
                            for (f in 0 until frameCount) {
                                if (mono.size >= maxSamples) break
                                var acc = 0f
                                for (ch in 0 until channelCount) {
                                    acc += shortBuf.get().toFloat() / 32768f
                                }
                                mono.add((acc / channelCount.toFloat()).coerceIn(-1f, 1f))
                            }
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }

                DecodedMonoAudio(
                    samples = mono,
                    sampleRate = sampleRate,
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
