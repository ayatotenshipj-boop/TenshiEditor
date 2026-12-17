package com.tenshieditor.app.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MediaUriValidatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun allows_content_uris_and_internal_app_dirs_only() {
        val cacheDir = tempFolder.newFolder("cache")
        val projectsDir = tempFolder.newFolder("projects")
        val proxyFile = File(cacheDir, "proxies/px_480p30_abc.mp4").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val audioFile = File(projectsDir, "p1/audio_123456.m4a").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(4, 5, 6))
        }
        val outsideFile = File(tempFolder.root, "secret.txt").apply {
            writeText("secret")
        }

        val roots = listOf(cacheDir, projectsDir)
        assertTrue(MediaUriValidator.isAllowedUri("content://media/external/video/media/42", roots))
        assertTrue(MediaUriValidator.isAllowedUri(proxyFile.toURI().toString(), roots))
        assertTrue(MediaUriValidator.isAllowedUri(audioFile.toURI().toString(), roots))

        assertFalse(MediaUriValidator.isAllowedUri("https://evil.example.com/clip.mp4", roots))
        assertFalse(MediaUriValidator.isAllowedUri("http://127.0.0.1:8080/a.mp4", roots))
        assertFalse(MediaUriValidator.isAllowedUri("javascript:alert(1)", roots))
        assertFalse(MediaUriValidator.isAllowedUri(outsideFile.toURI().toString(), roots))
        assertFalse(MediaUriValidator.isAllowedUri("file://${cacheDir.absolutePath}/../secret.txt", roots))
        assertFalse(MediaUriValidator.isAllowedUri("", roots))
    }
}
