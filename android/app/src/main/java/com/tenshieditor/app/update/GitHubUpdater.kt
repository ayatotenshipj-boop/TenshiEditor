package com.tenshieditor.app.update

import com.tenshieditor.app.core.CoreBridge
import com.tenshieditor.core.UpdateInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

interface HttpTransport {
    fun getText(url: String): String
}

class SecureHttpsTransport : HttpTransport {
    companion object {
        private const val MAX_TEXT_BYTES = 2L * 1024L * 1024L
        private const val MAX_REDIRECTS = 5
    }

    override fun getText(url: String): String {
        val conn = openValidatedConnection(url)
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code ao consultar atualização")
            }
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_TEXT_BYTES) {
                        throw SecurityException("Resposta HTTP excedeu limite de 2 MB")
                    }
                    out.write(buffer, 0, read)
                }
                out.toString(Charsets.UTF_8.name())
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun openValidatedConnection(initialUrl: String): HttpURLConnection {
        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            validateAllowedHttpsUrl(currentUrl)
            val parsed = URL(currentUrl)
            val conn = parsed.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "TenshiEditor-Android-Updater")
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("Redirecionamento HTTP $code sem cabeçalho Location")
                }
                currentUrl = URL(parsed, location).toString()
                continue
            }
            return conn
        }
        throw SecurityException("Número máximo de redirecionamentos HTTPS excedido")
    }

    private fun validateAllowedHttpsUrl(url: String) {
        val parsed = URL(url)
        if (!parsed.protocol.equals("https", ignoreCase = true)) {
            throw SecurityException("Apenas URLs HTTPS são permitidas: $url")
        }
        val host = parsed.host.lowercase()
        val allowed = host == "github.com" ||
            host == "api.github.com" ||
            host.endsWith(".githubusercontent.com") ||
            host.endsWith(".github.com")
        if (!allowed) {
            throw SecurityException("Host de atualização não confiável: $host")
        }
    }
}

/**
 * Checks GitHub Releases API over HTTPS (with strict host allowlist) and delegates release JSON
 * parsing to Rust (`CoreBridge`). Updates are opened in the user's browser on GitHub Releases —
 * no in-app APK downloading or `FileProvider`/`REQUEST_INSTALL_PACKAGES` surface exists.
 */
class GitHubUpdater(
    private val coreBridge: CoreBridge,
    private val repoSlug: String,
    private val currentVersion: String,
    private val transport: HttpTransport = SecureHttpsTransport(),
) {
    suspend fun checkForUpdate(): Result<UpdateInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val apiUrl = "https://api.github.com/repos/$repoSlug/releases/latest"
            val json = transport.getText(apiUrl)
            coreBridge.parseGitHubRelease(
                json = json,
                currentVersion = currentVersion,
                expectedRepo = repoSlug,
            )
        }
    }

    fun buildReleasePageUrl(info: UpdateInfo): String {
        val cleanTag = info.version.removePrefix("v").replace(Regex("[^a-zA-Z0-9._-]"), "")
        return "https://github.com/$repoSlug/releases/tag/v$cleanTag"
    }
}
