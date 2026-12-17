package com.tenshieditor.app.update

import com.tenshieditor.app.testing.FakeCoreBridge
import com.tenshieditor.core.UpdateInfo
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GitHubUpdaterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun updater_deletes_temp_apk_immediately_when_sha256_verification_fails() = runTest {
        val updatesDir = tempFolder.newFolder("updates")
        val bridge = FakeCoreBridge(sha256ValidResult = false)
        var downloadedPath: File? = null

        val updater = GitHubUpdater(
            coreBridge = bridge,
            repoSlug = "andrey/TenshiEditor",
            currentVersion = "0.1.0",
            updatesDir = updatesDir,
            transport = object : HttpTransport {
                override fun getText(url: String): String =
                    "0".repeat(64) + "  TenshiEditor-0.2.0.apk\n"

                override fun downloadToFile(url: String, destination: File) {
                    destination.writeBytes(byteArrayOf(1, 2, 3, 4))
                    downloadedPath = destination
                }
            },
        )

        val result = updater.downloadAndVerifyApk(
            UpdateInfo(
                version = "0.2.0",
                apkUrl = "https://github.com/andrey/TenshiEditor/releases/download/v0.2.0/TenshiEditor-0.2.0.apk",
                sha256Url = "https://github.com/andrey/TenshiEditor/releases/download/v0.2.0/TenshiEditor-0.2.0.apk.sha256",
                releaseNotes = "Update",
            )
        )

        assertTrue(result.isFailure)
        val file = requireNotNull(downloadedPath)
        assertFalse("tampered APK must be deleted immediately", file.exists())
    }
}
