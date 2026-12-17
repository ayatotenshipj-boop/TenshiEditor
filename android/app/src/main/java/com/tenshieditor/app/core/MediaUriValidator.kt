package com.tenshieditor.app.core

import java.io.File
import java.net.URI

/**
 * Strict allowlist validator for media URIs entering ExoPlayer, Media3 Transformer,
 * AudioPcmDecoder, and VideoAudioExtractor.
 *
 * - Allows `content://` (Android MediaStore / SAF document URIs).
 * - Allows `file://` ONLY when the canonical path lies strictly inside the app's own
 *   `cacheDir` (preview proxies) or `filesDir/projects/` (project-extracted audio `.m4a`).
 * - Rejects remote schemes (`http://`, `https://`), `javascript:`, path traversal (`..`),
 *   and arbitrary filesystem paths (`/etc/...`, `/data/data/.../shared_prefs`).
 */
object MediaUriValidator {

    fun isAllowedUri(
        uriString: String,
        allowedRootDirs: List<File>,
    ): Boolean {
        val trimmed = uriString.trim()
        if (trimmed.isEmpty() || trimmed.contains('\u0000')) return false

        val scheme = trimmed.substringBefore(':', missingDelimiterValue = "").lowercase()
        return when (scheme) {
            "content" -> {
                val authority = trimmed.removePrefix("content://").substringBefore('/')
                authority.isNotBlank() && !trimmed.contains("/../")
            }

            "file" -> {
                val parsedPath = runCatching { URI(trimmed).path }.getOrNull() ?: return false
                if (parsedPath.isBlank()) return false
                val targetCanonical = runCatching { File(parsedPath).canonicalFile }.getOrNull()
                    ?: return false
                allowedRootDirs.any { root ->
                    val rootCanonical = runCatching { root.canonicalFile }.getOrNull() ?: return@any false
                    val rootPath = rootCanonical.path.trimEnd(File.separatorChar) + File.separatorChar
                    targetCanonical.path.startsWith(rootPath)
                }
            }

            else -> false
        }
    }
}
