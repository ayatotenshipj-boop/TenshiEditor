package com.tenshieditor.app.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.tenshieditor.app.core.CoreBridge
import com.tenshieditor.core.UpdateInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

interface HttpTransport {
    fun getText(url: String): String
    fun downloadToFile(url: String, destination: File)
}

class SecureHttpsTransport : HttpTransport {
    companion object {
        private const val MAX_TEXT_BYTES = 2L * 1024L * 1024L
        private const val MAX_APK_BYTES = 128L * 1024L * 1024L
    }

    override fun getText(url: String): String {
        requireHttpsUrl(url)
        val conn = openConnection(url)
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code ao consultar atualização")
            }
            conn.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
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

    override fun downloadToFile(url: String, destination: File) {
        requireHttpsUrl(url)
        val conn = openConnection(url)
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code ao baixar APK")
            }
            destination.parentFile?.mkdirs()
            conn.inputStream.use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_APK_BYTES) {
                            throw SecurityException("APK excedeu limite máximo permitido (128 MB)")
                        }
                        output.write(buffer, 0, read)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun openConnection(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "TenshiEditor-Android-Updater")
        return conn
    }

    private fun requireHttpsUrl(url: String) {
        if (!url.startsWith("https://")) {
            throw SecurityException("Apenas URLs HTTPS são permitidas: $url")
        }
    }
}

/**
 * Checks GitHub Releases API, downloads the APK and its `.sha256` checksum over HTTPS,
 * and delegates constant-time SHA-256 verification to Rust (`CoreBridge`).
 * Immediately deletes temporary APK files on hash mismatch or any I/O failure.
 */
class GitHubUpdater(
    private val coreBridge: CoreBridge,
    private val repoSlug: String,
    private val currentVersion: String,
    private val updatesDir: File,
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

    suspend fun downloadAndVerifyApk(info: UpdateInfo): Result<File> = withContext(Dispatchers.IO) {
        updatesDir.mkdirs()
        val safeVersion = info.version.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val tempApk = File(updatesDir, "TenshiEditor-$safeVersion.apk")

        try {
            val shaText = transport.getText(info.sha256Url)
            val expectedHex = coreBridge.parseSha256ChecksumFile(shaText)

            transport.downloadToFile(info.apkUrl, tempApk)

            val valid = coreBridge.verifyFileSha256(tempApk.absolutePath, expectedHex)
            if (!valid) {
                tempApk.delete()
                return@withContext Result.failure(
                    SecurityException("Falha na verificação SHA-256. APK temporário removido.")
                )
            }
            Result.success(tempApk)
        } catch (err: Throwable) {
            if (tempApk.exists()) {
                tempApk.delete()
            }
            Result.failure(err)
        }
    }

    fun buildInstallIntent(context: Context, verifiedApk: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            verifiedApk,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
