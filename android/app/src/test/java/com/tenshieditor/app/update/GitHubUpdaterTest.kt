package com.tenshieditor.app.update

import com.tenshieditor.app.testing.FakeCoreBridge
import com.tenshieditor.core.UpdateInfo
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubUpdaterTest {

    @Test
    fun updater_checks_latest_release_and_builds_sanitized_github_release_url() = runTest {
        val bridge = FakeCoreBridge()
        var requestedUrl: String? = null
        val updater = GitHubUpdater(
            coreBridge = bridge,
            repoSlug = "ayatotenshipj-boop/TenshiEditor",
            currentVersion = "0.5.0",
            transport = object : HttpTransport {
                override fun getText(url: String): String {
                    requestedUrl = url
                    return "{}"
                }
            },
        )

        val result = updater.checkForUpdate()
        assertTrue(result.isSuccess)
        assertEquals(
            "https://api.github.com/repos/ayatotenshipj-boop/TenshiEditor/releases/latest",
            requestedUrl,
        )

        val url = updater.buildReleasePageUrl(
            UpdateInfo(
                version = "v0.6.0",
                apkUrl = "https://github.com/ayatotenshipj-boop/TenshiEditor/releases/download/v0.6.0/TenshiEditor-v0.6.0-arm64-v8a.apk",
                sha256Url = "https://github.com/ayatotenshipj-boop/TenshiEditor/releases/download/v0.6.0/TenshiEditor-v0.6.0-arm64-v8a.apk.sha256",
                releaseNotes = "Update",
            )
        )
        assertEquals(
            "https://github.com/ayatotenshipj-boop/TenshiEditor/releases/tag/v0.6.0",
            url,
        )
    }
}
