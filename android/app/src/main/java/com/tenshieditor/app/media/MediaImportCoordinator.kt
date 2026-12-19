package com.tenshieditor.app.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.tenshieditor.app.core.CoreBridge
import com.tenshieditor.app.core.MediaUriValidator
import com.tenshieditor.core.ClipRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/**
 * Coordinates safe, off-main-thread media inspection, URI allowlist validation, and bounded
 * file reads for video clips, audio tracks, and beat marker files.
 *
 * Extracted from [com.tenshieditor.app.MainActivity] so Activity code stays focused on
 * navigation and UI bindings while all ContentResolver / MediaMetadataRetriever / Rust MP4
 * inspection I/O lives in one cohesive unit.
 */
class MediaImportCoordinator(
    private val context: Context,
    private val coreBridge: CoreBridge,
    private val allowedRootDirs: List<File>,
) {
    private val contentResolver get() = context.contentResolver

    fun isAllowedMediaUri(uri: Uri): Boolean =
        MediaUriValidator.isAllowedUri(
            uriString = uri.toString(),
            allowedRootDirs = allowedRootDirs,
        )

    suspend fun resolveDisplayName(uri: Uri): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else {
                        null
                    }
                }
            }.getOrNull() ?: uri.lastPathSegment
        }

    suspend fun readBoundedBytes(uri: Uri, maxBytes: Int): ByteArray? =
        withContext(Dispatchers.IO) {
            if (!isAllowedMediaUri(uri)) return@withContext null
            runCatching {
                contentResolver.openInputStream(uri)?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        val allowed = (maxBytes - total).coerceAtLeast(0)
                        if (allowed == 0) break
                        val toWrite = minOf(read, allowed)
                        out.write(buf, 0, toWrite)
                        total += toWrite
                    }
                    out.toByteArray()
                }
            }.getOrNull()
        }

    suspend fun inspectVideoClip(
        uri: Uri,
        explicitName: String? = null,
    ): ClipRef? = withContext(Dispatchers.IO) {
        if (!isAllowedMediaUri(uri)) return@withContext null
        val resolvedName = (explicitName ?: resolveDisplayName(uri))
            ?.substringBeforeLast('.')
            ?.ifBlank { explicitName }
            ?: "Clipe"

        val rustMeta = runCatching {
            contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                coreBridge.inspectMp4File("/proc/self/fd/${pfd.fd}")
            }
        }.getOrNull()

        if (rustMeta != null && rustMeta.durationUs > 0L && rustMeta.width > 0u && rustMeta.height > 0u) {
            return@withContext ClipRef(
                id = UUID.randomUUID().toString().take(8),
                uri = uri.toString(),
                displayName = resolvedName,
                durationUs = rustMeta.durationUs,
                width = rustMeta.width,
                height = rustMeta.height,
                rotationDeg = rustMeta.rotationDeg,
                keyframesUs = rustMeta.keyframesUs.ifEmpty { listOf(0L) },
            )
        }

        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
                if (!hasVideo.equals("yes", ignoreCase = true)) {
                    return@runCatching null
                }
                val durationMs =
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                        ?: return@runCatching null
                val width =
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toUIntOrNull()
                        ?: return@runCatching null
                val height =
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toUIntOrNull()
                        ?: return@runCatching null
                if (durationMs <= 0L || width == 0u || height == 0u) {
                    return@runCatching null
                }
                val rotation =
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toUShortOrNull()
                        ?: 0u.toUShort()
                ClipRef(
                    id = UUID.randomUUID().toString().take(8),
                    uri = uri.toString(),
                    displayName = resolvedName,
                    durationUs = durationMs * 1_000L,
                    width = width,
                    height = height,
                    rotationDeg = rotation,
                    keyframesUs = listOf(0L),
                )
            } finally {
                retriever.release()
            }
        }.getOrNull()
    }

    suspend fun readMediaDurationUs(uri: Uri): Long? =
        withContext(Dispatchers.IO) {
            if (!isAllowedMediaUri(uri)) return@withContext null
            val fromRetriever = runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()
                        ?.takeIf { it > 0L }
                        ?.times(1_000L)
                } finally {
                    retriever.release()
                }
            }.getOrNull()
            if (fromRetriever != null) return@withContext fromRetriever

            // Fallback: probe KEY_DURATION from MediaExtractor.
            runCatching {
                val extractor = android.media.MediaExtractor()
                try {
                    extractor.setDataSource(context, uri, null)
                    var maxDur: Long? = null
                    for (i in 0 until extractor.trackCount) {
                        val fmt = extractor.getTrackFormat(i)
                        if (fmt.containsKey(android.media.MediaFormat.KEY_DURATION)) {
                            val d = fmt.getLong(android.media.MediaFormat.KEY_DURATION)
                            if (d > 0L && (maxDur == null || d > maxDur)) {
                                maxDur = d
                            }
                        }
                    }
                    maxDur
                } finally {
                    extractor.release()
                }
            }.getOrNull()
        }
}
