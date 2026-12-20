package com.tenshieditor.app.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoExporterSegmentTest {

    @Test
    fun exact_clip_segments_eliminate_cumulative_drift_across_fast_looped_slots() {
        // Simulate 35 beat slots of 350ms each at 1.75x speed using a short 400ms clip
        // starting at slip 150ms. Total emitted output duration must equal 35 * 350_000us exactly.
        val slotCount = 35
        val slotDurUs = 350_000L
        val clipDurUs = 400_000L
        var totalOutputUs = 0L

        repeat(slotCount) {
            val segments = Media3VideoExporter.computeExactClipSegments(
                startUs = 150_000L,
                targetDurationUs = slotDurUs,
                clipDurationUs = clipDurUs,
                speed = 1.75f,
            )
            val slotSum = segments.sumOf { it.outputDurationUs }
            assertEquals("slot output duration must match target exactly", slotDurUs, slotSum)
            segments.forEach { seg ->
                assertTrue("segment start must be >= 0", seg.startUs >= 0L)
                assertTrue("segment end (${seg.endUs}) must not exceed clip duration ($clipDurUs)", seg.endUs <= clipDurUs)
                assertTrue("segment must have positive span", seg.endUs > seg.startUs)
            }
            totalOutputUs += slotSum
        }

        assertEquals(slotCount * slotDurUs, totalOutputUs)
    }

    @Test
    fun exact_clip_segments_clamps_end_position_on_tiny_clips_and_high_speed() {
        val clipDurUs = 100_000L
        val targetUs = 1_000_000L
        val segments = Media3VideoExporter.computeExactClipSegments(
            startUs = 95_000L,
            targetDurationUs = targetUs,
            clipDurationUs = clipDurUs,
            speed = 4.0f,
        )
        assertEquals(targetUs, segments.sumOf { it.outputDurationUs })
        assertTrue(segments.all { it.startUs >= 0L && it.endUs <= clipDurUs && it.endUs > it.startUs })
    }

    @Test
    fun resolve_effective_segment_volume_uses_premultiplied_plan_value_and_clamps() {
        // Rust build_export_plan already multiplies project.audio_volume * seg.volume.
        assertEquals(0.25f, Media3VideoExporter.resolveEffectiveSegmentVolume(0.25f), 0.0001f)
        assertEquals(0f, Media3VideoExporter.resolveEffectiveSegmentVolume(-0.5f), 0.0001f)
        assertEquals(1.5f, Media3VideoExporter.resolveEffectiveSegmentVolume(2.4f), 0.0001f)
        assertEquals(1.0f, Media3VideoExporter.resolveEffectiveSegmentVolume(Float.NaN), 0.0001f)
    }

    @Test
    fun format_export_error_includes_code_name_and_actionable_root_cause() {
        val securityMsg = Media3VideoExporter.formatExportError(
            errorCodeName = "ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE",
            rawMessage = "Asset loader error",
            causeClassName = "java.lang.SecurityException",
            causeMessage = "Permission Denial: opening provider",
        )
        assertTrue(securityMsg.contains("Permissão", ignoreCase = true) || securityMsg.contains("permissão", ignoreCase = true))
        assertTrue(securityMsg.contains("ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE"))

        val decoderMsg = Media3VideoExporter.formatExportError(
            errorCodeName = "ERROR_CODE_DECODER_INIT_FAILED",
            rawMessage = "Asset loader error",
            causeClassName = "android.media.MediaCodec\$CodecException",
            causeMessage = "No decoders available",
        )
        assertTrue(decoderMsg.contains("decoder", ignoreCase = true) || decoderMsg.contains("decodific", ignoreCase = true))
        assertTrue(decoderMsg.contains("ERROR_CODE_DECODER_INIT_FAILED"))

        val fileMissingMsg = Media3VideoExporter.formatExportError(
            errorCodeName = "ERROR_CODE_IO_FILE_NOT_FOUND",
            rawMessage = "Asset loader error",
            causeClassName = "java.io.FileNotFoundException",
            causeMessage = "No content provider",
        )
        assertTrue(fileMissingMsg.contains("encontrado", ignoreCase = true) || fileMissingMsg.contains("Reimporte", ignoreCase = true))
    }

    @Test
    fun verify_readable_media_uris_rejects_unreadable_uri_with_clear_message() {
        val result = Media3VideoExporter.verifyReadableMediaUris(
            entries = listOf(
                Media3VideoExporter.MediaUriCheckEntry(label = "Áudio base", uri = "content://audio/song.m4a"),
                Media3VideoExporter.MediaUriCheckEntry(label = "Clipe A", uri = "content://video/clipA.mp4"),
            ),
            canReadUri = { uri -> uri != "content://video/clipA.mp4" },
        )
        assertTrue("Expected failure message for unreadable clip", result != null)
        assertTrue(result!!.contains("Clipe A"))
        assertTrue(result.contains("Reimporte", ignoreCase = true) || result.contains("inacess", ignoreCase = true))

        val ok = Media3VideoExporter.verifyReadableMediaUris(
            entries = listOf(Media3VideoExporter.MediaUriCheckEntry("Clipe A", "content://video/ok.mp4")),
            canReadUri = { true },
        )
        assertEquals(null, ok)
    }

    @Test
    fun compute_sequence_audio_policy_forces_audio_track_for_mixed_or_gapped_sequences() {
        val silent = Media3VideoExporter.computeSequenceAudioPolicy(
            hasPrimaryClipAudio = false,
            hasAllPrimaryItemsWithAudio = false,
            hasSecondaryClipAudio = false,
            secondaryHasInitialGap = false,
            hasAudioTrackItems = false,
            audioHasGapsOrMultipleSegments = false,
        )
        assertEquals(false, silent.primaryForceAudioTrack)
        assertEquals(false, silent.secondaryForceAudioTrack)
        assertEquals(false, silent.audioForceAudioTrack)

        val mixed = Media3VideoExporter.computeSequenceAudioPolicy(
            hasPrimaryClipAudio = true,
            hasAllPrimaryItemsWithAudio = false,
            hasSecondaryClipAudio = true,
            secondaryHasInitialGap = true,
            hasAudioTrackItems = true,
            audioHasGapsOrMultipleSegments = true,
        )
        assertEquals(true, mixed.primaryForceAudioTrack)
        assertEquals(true, mixed.secondaryForceAudioTrack)
        assertEquals(true, mixed.audioForceAudioTrack)
    }

    @Test
    fun ramp_speed_provider_shifts_by_clip_start_and_sums_to_exact_target_duration() {
        val clipStartUs = 2_500_000L
        val targetDurUs = 1_000_000L
        val ramp = com.tenshieditor.core.SpeedRamp(
            preset = com.tenshieditor.core.SpeedRampPreset.BULLET,
            points = SpeedRampMath.presetPoints(com.tenshieditor.core.SpeedRampPreset.BULLET),
        )
        val steps = SpeedRampMath.buildSteps(ramp, 1.0f, targetDurUs, stepCount = 24)
        assertEquals(24, steps.size)
        val provider = Media3VideoExporter.buildRampSpeedProvider(
            ramp = ramp,
            fallbackSpeed = 1.0f,
            clipStartUs = clipStartUs,
            targetDurationUs = targetDurUs,
            stepCount = 24,
        )

        var prevChange = -1L
        var timeUs = clipStartUs
        var count = 0
        while (true) {
            val spd = provider.getSpeed(timeUs)
            assertTrue("Speed $spd must stay in [0.25, 4.0]", spd in 0.25f..4.0f)
            val next = provider.getNextSpeedChangeTimeUs(timeUs)
            if (next == androidx.media3.common.C.TIME_UNSET) break
            assertTrue("Next change $next must exceed current $timeUs", next > timeUs)
            assertTrue("Next change $next must exceed prev $prevChange", next > prevChange)
            assertTrue("Timestamp must be shifted by clipStartUs=$clipStartUs", next >= clipStartUs)
            prevChange = next
            timeUs = next
            count++
            assertTrue(count <= 24)
        }
        assertEquals(23, count)

        val sumOutputUs = steps.sumOf { (it.sourceEndUs - it.sourceStartUs).toDouble() / it.speed.toDouble() }
        assertEquals(targetDurUs.toDouble(), sumOutputUs, 2_000.0)
    }

    @Test
    fun build_clipping_configuration_allows_unseekable_media_and_clamps_bounds() {
        val normal = Media3VideoExporter.buildClippingConfiguration(
            startPositionUs = 1_500_000L,
            endPositionUs = 3_000_000L,
        )
        assertTrue(normal.allowUnseekableMedia)
        assertEquals(1_500_000L, normal.startPositionUs)
        assertEquals(3_000_000L, normal.endPositionUs)

        val clamped = Media3VideoExporter.buildClippingConfiguration(
            startPositionUs = -500L,
            endPositionUs = 0L,
        )
        assertTrue(clamped.allowUnseekableMedia)
        assertEquals(0L, clamped.startPositionUs)
        assertEquals(1L, clamped.endPositionUs)

        val openEnded = Media3VideoExporter.buildClippingConfiguration(
            startPositionUs = 250_000L,
            endPositionUs = androidx.media3.common.C.TIME_END_OF_SOURCE,
        )
        assertTrue(openEnded.allowUnseekableMedia)
        assertEquals(250_000L, openEnded.startPositionUs)
        assertEquals(androidx.media3.common.C.TIME_END_OF_SOURCE, openEnded.endPositionUs)
    }

    @Test
    fun format_export_error_handles_illegal_clipping_not_seekable() {
        val msg = Media3VideoExporter.formatExportError(
            errorCodeName = "ERROR_CODE_IO_UNSPECIFIED",
            rawMessage = "Asset loader error",
            causeClassName = "androidx.media3.exoplayer.source.ClippingMediaSource\$IllegalClippingException",
            causeMessage = "Illegal clipping: not seekable to start",
        )
        assertTrue(msg.contains("índice de busca", ignoreCase = true))
        assertTrue(msg.contains("ERROR_CODE_IO_UNSPECIFIED"))
    }
}
