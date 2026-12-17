package com.tenshieditor.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CacheManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun clearCache_deletes_cache_subdirs_and_never_touches_projects_dir() {
        val cacheRoot = tempFolder.newFolder("cache")
        val projectsDir = tempFolder.newFolder("projects")
        val projectFile = File(projectsDir, "proj-1.json").apply {
            writeText("""{"id":"proj-1"}""")
        }

        val manager = CacheManager(cacheRoot)
        File(manager.waveformsDir, "w1.bin").writeBytes(ByteArray(128))
        File(manager.proxiesDir, "p1.mp4").writeBytes(ByteArray(256))
        File(manager.exportTempDir, "tmp.mp4").writeBytes(ByteArray(512))

        val before = manager.usageBreakdown()
        assertEquals(128L, before.waveformsAndThumbnailsBytes)
        assertEquals(256L, before.previewProxiesBytes)
        assertEquals(512L, before.exportTempsBytes)
        assertEquals(896L, before.totalBytes)

        val after = manager.clearCache()
        assertEquals(0L, after.totalBytes)
        assertTrue("projects file must remain untouched", projectFile.exists())
        assertEquals("""{"id":"proj-1"}""", projectFile.readText())
    }

    @Test
    fun enforceLimit_evicts_oldest_cache_files_until_under_limit() {
        val cacheRoot = tempFolder.newFolder("cache_limit")
        val manager = CacheManager(cacheRoot)
        File(manager.proxiesDir, "old.mp4").apply {
            writeBytes(ByteArray(600))
            setLastModified(1_000L)
        }
        File(manager.waveformsDir, "new.bin").apply {
            writeBytes(ByteArray(300))
            setLastModified(2_000L)
        }

        val after = manager.enforceLimit(limitBytes = 500L)
        assertTrue(after.totalBytes <= 500L)
        assertEquals(300L, after.waveformsAndThumbnailsBytes)
    }
}
