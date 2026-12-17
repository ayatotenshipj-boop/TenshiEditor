package com.tenshieditor.app.core

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import com.tenshieditor.core.DeviceCapabilities

interface HardwareCodecDetector {
    fun detectCapabilities(): DeviceCapabilities
    fun diagnosticSummary(): String
    fun supportsSizeAndRate(mimeType: String, width: Int, height: Int, fps: Double): Boolean = true
}

class AndroidHardwareCodecDetector : HardwareCodecDetector {

    @Volatile
    private var cachedCapabilities: DeviceCapabilities? = null

    override fun detectCapabilities(): DeviceCapabilities {
        cachedCapabilities?.let { return it }
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        val caps = DeviceCapabilities(
            hasHwH264 = hasHardwareEncoder(codecs, "video/avc"),
            hasHwHevc = hasHardwareEncoder(codecs, "video/hevc"),
            hasHwAv1 = hasHardwareEncoder(codecs, "video/av01"),
        )
        cachedCapabilities = caps
        return caps
    }

    override fun supportsSizeAndRate(
        mimeType: String,
        width: Int,
        height: Int,
        fps: Double,
    ): Boolean {
        val codecs = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        }.getOrNull() ?: return true
        return codecs.any { info ->
            if (!info.isEncoder) return@any false
            val matchedType = info.supportedTypes.firstOrNull { it.equals(mimeType, ignoreCase = true) }
                ?: return@any false
            if (!isHardwareAcceleratedCompat(info)) return@any false
            runCatching {
                info.getCapabilitiesForType(matchedType)
                    .videoCapabilities
                    ?.areSizeAndRateSupported(width, height, fps) == true
            }.getOrDefault(false)
        }
    }

    override fun diagnosticSummary(): String {
        val caps = detectCapabilities()
        return buildString {
            append("Android ").append(Build.VERSION.RELEASE)
            append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
            append("HW H.264: ").append(caps.hasHwH264).append('\n')
            append("HW HEVC: ").append(caps.hasHwHevc).append('\n')
            append("HW AV1: ").append(caps.hasHwAv1)
        }
    }

    private fun hasHardwareEncoder(codecs: Array<MediaCodecInfo>, mimeType: String): Boolean {
        return codecs.any { info ->
            if (!info.isEncoder) return@any false
            val supportsMime = info.supportedTypes.any { it.equals(mimeType, ignoreCase = true) }
            if (!supportsMime) return@any false
            isHardwareAcceleratedCompat(info)
        }
    }

    private fun isHardwareAcceleratedCompat(info: MediaCodecInfo): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated && !info.isSoftwareOnly
        } else {
            val name = info.name.lowercase()
            !name.startsWith("omx.google.") && !name.startsWith("c2.android.")
        }
    }
}
