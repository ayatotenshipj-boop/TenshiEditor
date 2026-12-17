package com.tenshieditor.app.core

import android.app.ActivityManager
import android.content.Context

enum class DeviceTier(
    val defaultPreviewMaxHeight: Int,
    val waveformBuckets: Int,
    val thumbnailParallelism: Int,
) {
    LOW(defaultPreviewMaxHeight = 540, waveformBuckets = 160, thumbnailParallelism = 1),
    MID(defaultPreviewMaxHeight = 720, waveformBuckets = 240, thumbnailParallelism = 2),
    HIGH(defaultPreviewMaxHeight = 1080, waveformBuckets = 360, thumbnailParallelism = 4),
}

fun classifyDeviceTier(totalRamMb: Long, cpuCores: Int): DeviceTier = when {
    totalRamMb <= 4_096L || cpuCores <= 4 -> DeviceTier.LOW
    totalRamMb <= 7_168L || cpuCores <= 6 -> DeviceTier.MID
    else -> DeviceTier.HIGH
}

fun detectDeviceTier(context: Context): DeviceTier {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val memInfo = ActivityManager.MemoryInfo()
    am?.getMemoryInfo(memInfo)
    val totalRamMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(1024L)
    val cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    return classifyDeviceTier(totalRamMb = totalRamMb, cpuCores = cpuCores)
}
