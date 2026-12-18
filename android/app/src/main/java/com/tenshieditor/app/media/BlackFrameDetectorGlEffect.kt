package com.tenshieditor.app.media

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.tenshieditor.core.BoxSide
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight OpenGL ES 2.0 Media3 [GlEffect] that renders frames 1:1 passthrough and inspects
 * a tiny `16x16` downscaled FBO ONLY at 2–3 scheduled checkpoint timestamps per timeline slot.
 *
 * - Zero per-frame heap allocations (`IntArray`, `ByteBuffer`, `ByteArray` preallocated once).
 * - All GPU inspection logic is wrapped in `runCatching` so driver quirks can never crash export.
 * - Fires [onIncident] at most once per export run as soon as all checkpoints of a slot/side
 *   read completely black, enabling immediate cancellation and `b -> a` auto-recovery.
 */
@UnstableApi
class BlackFrameDetectorGlEffect(
    private val schedules: List<SlotInspectionSchedule>,
    private val onIncident: (BlackClipIncident) -> Unit,
) : GlEffect {

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        BlackFrameDetectorShaderProgram(
            useHdr = useHdr,
            schedules = schedules,
            onIncident = onIncident,
        )

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = schedules.isEmpty()
}

@UnstableApi
private class BlackFrameDetectorShaderProgram(
    useHdr: Boolean,
    private val schedules: List<SlotInspectionSchedule>,
    private val onIncident: (BlackClipIncident) -> Unit,
) : BaseGlShaderProgram(useHdr, /* texturePoolCapacity = */ 1) {

    private val incidentFired = AtomicBoolean(false)

    private var programId: Int = 0
    private var aPosLoc: Int = -1
    private var aTexLoc: Int = -1
    private var uTexLoc: Int = -1

    private var sampleFboId: Int = 0
    private var sampleTexId: Int = 0
    private var sampleReady: Boolean = false
    private var sampleFboFailed: Boolean = false

    private val savedFbo = IntArray(1)
    private val savedViewport = IntArray(4)
    private val readBuffer: ByteBuffer = ByteBuffer
        .allocateDirect(ExportBlackFrameGuard.SAMPLE_BYTE_COUNT)
        .order(ByteOrder.nativeOrder())
    private val readBytes = ByteArray(ExportBlackFrameGuard.SAMPLE_BYTE_COUNT)

    private val quadVertices: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_COORDS.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_COORDS)
            position(0)
        }

    // Per-slot checkpoint progress (no per-frame allocations)
    private var activeScheduleIdx: Int = 0
    private var nextCheckpointIdx: Int = 0
    private var sampledCount: Int = 0
    private var blackFullCount: Int = 0
    private var blackACount: Int = 0
    private var blackBCount: Int = 0

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        ensurePassthroughProgram()
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        ensurePassthroughProgram()
        drawQuad(inputTexId)

        if (!incidentFired.get() && schedules.isNotEmpty()) {
            runCatching { inspectIfAtCheckpoint(inputTexId, presentationTimeUs) }
        }
    }

    override fun release() {
        super.release()
        if (sampleFboId != 0) {
            GLES20.glDeleteFramebuffers(1, intArrayOf(sampleFboId), 0)
            sampleFboId = 0
        }
        if (sampleTexId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(sampleTexId), 0)
            sampleTexId = 0
        }
        sampleReady = false
        if (programId != 0) {
            GLES20.glDeleteProgram(programId)
            programId = 0
        }
    }

    private fun inspectIfAtCheckpoint(inputTexId: Int, presentationTimeUs: Long) {
        // Advance past any schedules that ended before presentationTimeUs, evaluating them first.
        while (activeScheduleIdx < schedules.size && presentationTimeUs >= schedules[activeScheduleIdx].endUs) {
            evaluateCurrentScheduleIfNeeded(schedules[activeScheduleIdx])
            if (incidentFired.get()) return
            activeScheduleIdx++
            resetSlotCounters()
        }
        if (activeScheduleIdx >= schedules.size) return

        val schedule = schedules[activeScheduleIdx]
        if (presentationTimeUs < schedule.startUs) return
        if (nextCheckpointIdx >= schedule.checkpointTimestampsUs.size) return

        val targetTs = schedule.checkpointTimestampsUs[nextCheckpointIdx]
        if (presentationTimeUs < targetTs) return

        // Advance checkpoint pointer past any already-passed checkpoints for this timestamp
        while (nextCheckpointIdx < schedule.checkpointTimestampsUs.size &&
            presentationTimeUs >= schedule.checkpointTimestampsUs[nextCheckpointIdx]
        ) {
            nextCheckpointIdx++
        }

        if (!ensureSampleFbo()) return

        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, savedFbo, 0)
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, savedViewport, 0)
        val wasBlendEnabled = GLES20.glIsEnabled(GLES20.GL_BLEND)

        try {
            if (wasBlendEnabled) GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sampleFboId)
            GLES20.glViewport(0, 0, ExportBlackFrameGuard.SAMPLE_SIZE, ExportBlackFrameGuard.SAMPLE_SIZE)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            drawQuad(inputTexId)
            readBuffer.position(0)
            GLES20.glReadPixels(
                0,
                0,
                ExportBlackFrameGuard.SAMPLE_SIZE,
                ExportBlackFrameGuard.SAMPLE_SIZE,
                GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE,
                readBuffer,
            )
            readBuffer.position(0)
            readBuffer.get(readBytes)
        } finally {
            if (wasBlendEnabled) GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, savedFbo[0])
            GLES20.glViewport(savedViewport[0], savedViewport[1], savedViewport[2], savedViewport[3])
        }

        sampledCount++
        if (schedule.isBoxSplit) {
            if (ExportBlackFrameGuard.isRegionBlack(readBytes, InspectionRegion.TOP_HALF_GL)) {
                blackACount++
            }
            if (ExportBlackFrameGuard.isRegionBlack(readBytes, InspectionRegion.BOTTOM_HALF_GL)) {
                blackBCount++
            }
        } else {
            if (ExportBlackFrameGuard.isRegionBlack(readBytes, InspectionRegion.FULL)) {
                blackFullCount++
            }
        }

        // If we just sampled the last checkpoint of this slot, evaluate immediately!
        if (nextCheckpointIdx >= schedule.checkpointTimestampsUs.size) {
            evaluateCurrentScheduleIfNeeded(schedule)
        }
    }

    private fun evaluateCurrentScheduleIfNeeded(schedule: SlotInspectionSchedule) {
        if (sampledCount <= 0 || incidentFired.get()) return
        val incidentTs = schedule.checkpointTimestampsUs.firstOrNull() ?: schedule.startUs
        if (schedule.isBoxSplit) {
            if (blackACount == sampledCount) {
                fireOnce(BlackClipIncident(schedule.slotIndex, schedule.slotId, BoxSide.A, incidentTs))
            } else if (blackBCount == sampledCount) {
                fireOnce(BlackClipIncident(schedule.slotIndex, schedule.slotId, BoxSide.B, incidentTs))
            }
        } else if (blackFullCount == sampledCount) {
            fireOnce(BlackClipIncident(schedule.slotIndex, schedule.slotId, null, incidentTs))
        }
    }

    private fun fireOnce(incident: BlackClipIncident) {
        if (incidentFired.compareAndSet(false, true)) {
            onIncident(incident)
        }
    }

    private fun resetSlotCounters() {
        nextCheckpointIdx = 0
        sampledCount = 0
        blackFullCount = 0
        blackACount = 0
        blackBCount = 0
    }

    private fun ensurePassthroughProgram() {
        if (programId != 0) return
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)

        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(prog)
            GLES20.glDeleteProgram(prog)
            throw VideoFrameProcessingException("BlackFrameDetector shader link failed: $log")
        }
        programId = prog
        aPosLoc = GLES20.glGetAttribLocation(prog, "aPosition")
        aTexLoc = GLES20.glGetAttribLocation(prog, "aTexCoord")
        uTexLoc = GLES20.glGetUniformLocation(prog, "uTexSampler")
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw VideoFrameProcessingException("BlackFrameDetector shader compile failed: $log")
        }
        return shader
    }

    private fun ensureSampleFbo(): Boolean {
        if (sampleReady) return true
        if (sampleFboFailed) return false
        val texIds = IntArray(1)
        val fboIds = IntArray(1)
        GLES20.glGenTextures(1, texIds, 0)
        GLES20.glGenFramebuffers(1, fboIds, 0)
        sampleTexId = texIds[0]
        sampleFboId = fboIds[0]

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sampleTexId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GLES20.GL_RGBA,
            ExportBlackFrameGuard.SAMPLE_SIZE,
            ExportBlackFrameGuard.SAMPLE_SIZE,
            0,
            GLES20.GL_RGBA,
            GLES20.GL_UNSIGNED_BYTE,
            null,
        )

        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, savedFbo, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sampleFboId)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER,
            GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D,
            sampleTexId,
            0,
        )
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, savedFbo[0])
        if (status == GLES20.GL_FRAMEBUFFER_COMPLETE) {
            sampleReady = true
            return true
        }
        GLES20.glDeleteFramebuffers(1, intArrayOf(sampleFboId), 0)
        GLES20.glDeleteTextures(1, intArrayOf(sampleTexId), 0)
        sampleFboId = 0
        sampleTexId = 0
        sampleFboFailed = true
        return false
    }

    private fun drawQuad(inputTexId: Int) {
        GLES20.glUseProgram(programId)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexId)
        GLES20.glUniform1i(uTexLoc, 0)

        quadVertices.position(0)
        GLES20.glEnableVertexAttribArray(aPosLoc)
        GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 16, quadVertices)

        quadVertices.position(2)
        GLES20.glEnableVertexAttribArray(aTexLoc)
        GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 16, quadVertices)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPosLoc)
        GLES20.glDisableVertexAttribArray(aTexLoc)
    }

    companion object {
        private val QUAD_COORDS = floatArrayOf(
            // x, y, u, v
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f,
        )

        private const val VERTEX_SHADER = """
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = vec4(aPosition, 0.0, 1.0);
                vTexCoord = aTexCoord;
            }
        """

        private const val FRAGMENT_SHADER = """
            precision mediump float;
            uniform sampler2D uTexSampler;
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = texture2D(uTexSampler, vTexCoord);
            }
        """
    }
}
