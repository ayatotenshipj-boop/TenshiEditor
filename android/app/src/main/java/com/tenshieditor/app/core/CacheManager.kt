package com.tenshieditor.app.core

import androidx.compose.runtime.Immutable
import java.io.File

@Immutable
data class CacheUsageBreakdown(
    val waveformsAndThumbnailsBytes: Long = 0L,
    val previewProxiesBytes: Long = 0L,
    val exportTempsBytes: Long = 0L,
    val updatesBytes: Long = 0L,
) {
    val totalBytes: Long
        get() = waveformsAndThumbnailsBytes + previewProxiesBytes + exportTempsBytes + updatesBytes
}

/**
 * Keeps disposable cache strictly isolated from user projects and original media.
 * `clearCache()` ONLY deletes inside `cacheRoot` subdirectories (`waveforms/`, `proxies/`, `export_tmp/`).
 */
class CacheManager(private val cacheRoot: File) {

    val waveformsDir: File = File(cacheRoot, "waveforms").apply { mkdirs() }
    val proxiesDir: File = File(cacheRoot, "proxies").apply { mkdirs() }
    val exportTempDir: File = File(cacheRoot, "export_tmp").apply { mkdirs() }
    val updatesDir: File = File(cacheRoot, "updates").apply { mkdirs() }

    fun usageBreakdown(): CacheUsageBreakdown {
        return CacheUsageBreakdown(
            waveformsAndThumbnailsBytes = directorySizeBytes(waveformsDir),
            previewProxiesBytes = directorySizeBytes(proxiesDir),
            exportTempsBytes = directorySizeBytes(exportTempDir),
            updatesBytes = directorySizeBytes(updatesDir),
        )
    }

    fun clearCache(): CacheUsageBreakdown {
        clearDirectoryContents(waveformsDir)
        clearDirectoryContents(proxiesDir)
        clearDirectoryContents(exportTempDir)
        clearDirectoryContents(updatesDir)
        return usageBreakdown()
    }

    fun cleanupOrphanedExportTemps() {
        clearDirectoryContents(exportTempDir)
    }

    fun enforceLimit(
        limitBytes: Long,
        protectedPaths: Set<String> = emptySet(),
    ): CacheUsageBreakdown {
        if (limitBytes <= 0L) return usageBreakdown()
        val breakdown = usageBreakdown()
        if (breakdown.totalBytes <= limitBytes) return breakdown

        // Evict oldest unprotected files across disposable caches until under limit.
        val allFiles = listOf(updatesDir, exportTempDir, proxiesDir, waveformsDir)
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile }.toList() }
            .filterNot { file -> protectedPaths.contains(file.absolutePath) }
            .sortedBy { it.lastModified() }

        var remaining = breakdown.totalBytes
        for (file in allFiles) {
            if (remaining <= limitBytes) break
            val size = file.length()
            if (file.delete()) {
                remaining -= size
            }
        }
        return usageBreakdown()
    }

    private fun directorySizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun clearDirectoryContents(dir: File) {
        if (!dir.exists()) return
        dir.listFiles()?.forEach { child ->
            child.deleteRecursively()
        }
    }
}
