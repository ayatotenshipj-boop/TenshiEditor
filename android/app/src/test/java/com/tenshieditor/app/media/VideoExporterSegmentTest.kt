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
}
