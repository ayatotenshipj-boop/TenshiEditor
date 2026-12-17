package com.tenshieditor.app.media

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Immutable
data class DeviceVideoItem(
    val id: Long,
    val uri: String,
    val displayName: String,
    val albumName: String,
    val durationMs: Long,
    val width: Int,
    val height: Int,
) {
    val resolutionLabel: String
        get() {
            val shortSide = minOf(width, height)
            return when {
                shortSide >= 2160 -> "4K"
                shortSide >= 1080 -> "1080p"
                shortSide >= 720 -> "720p"
                shortSide > 0 -> "${shortSide}p"
                else -> "MP4"
            }
        }

    val durationLabel: String
        get() {
            val secs = (durationMs / 1000.0).coerceAtLeast(0.0)
            return if (secs >= 60.0) {
                val m = (secs / 60).toInt()
                val s = (secs % 60).toInt()
                "%d:%02d".format(m, s)
            } else {
                "%.1fs".format(secs)
            }
        }
}

/**
 * Off-main-thread MediaStore gallery browser and bounded thumbnail / filmstrip extractor.
 */
object DeviceVideoRepository {
    private const val MAX_QUERY_ITEMS = 400
    private val thumbCache = LruCache<Long, ImageBitmap>(64)
    private val uriThumbCache = LruCache<String, ImageBitmap>(96)
    private val timelineStripCache = LruCache<String, List<ImageBitmap>>(24)

    suspend fun queryDeviceVideos(context: Context): List<DeviceVideoItem> = withContext(Dispatchers.IO) {
        val out = mutableListOf<DeviceVideoItem>()
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
        )
        val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC"
        runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                sortOrder,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                val bucketCol = cursor.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                val durCol = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)
                val wCol = cursor.getColumnIndex(MediaStore.Video.Media.WIDTH)
                val hCol = cursor.getColumnIndex(MediaStore.Video.Media.HEIGHT)

                while (cursor.moveToNext() && out.size < MAX_QUERY_ITEMS) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        id,
                    ).toString()
                    val rawName = if (nameCol >= 0) cursor.getString(nameCol) else null
                    val cleanName = rawName
                        ?.substringBeforeLast('.')
                        ?.ifBlank { rawName }
                        ?: "Vídeo #$id"
                    val album = if (bucketCol >= 0) {
                        cursor.getString(bucketCol)?.ifBlank { "Galeria" } ?: "Galeria"
                    } else {
                        "Galeria"
                    }
                    val durationMs = if (durCol >= 0) cursor.getLong(durCol).coerceAtLeast(0L) else 0L
                    val width = if (wCol >= 0) cursor.getInt(wCol).coerceAtLeast(0) else 0
                    val height = if (hCol >= 0) cursor.getInt(hCol).coerceAtLeast(0) else 0

                    out += DeviceVideoItem(
                        id = id,
                        uri = uri,
                        displayName = cleanName,
                        albumName = album,
                        durationMs = durationMs,
                        width = width,
                        height = height,
                    )
                }
            }
        }
        out
    }

    suspend fun loadThumbnail(context: Context, item: DeviceVideoItem): ImageBitmap? {
        thumbCache.get(item.id)?.let { return it }
        return withContext(Dispatchers.IO) {
            val bitmap: Bitmap? = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    context.contentResolver.loadThumbnail(
                        Uri.parse(item.uri),
                        Size(240, 320),
                        null,
                    )
                } else {
                    @Suppress("DEPRECATION")
                    MediaStore.Video.Thumbnails.getThumbnail(
                        context.contentResolver,
                        item.id,
                        MediaStore.Video.Thumbnails.MINI_KIND,
                        null,
                    )
                }
            }.getOrNull()
            bitmap?.asImageBitmap()?.also { thumbCache.put(item.id, it) }
        }
    }

    /**
     * Loads and caches a crisp video thumbnail directly from any `content://` URI
     * (used by Project cards and the "Importados" quick-reuse region).
     */
    suspend fun loadThumbnailForUri(
        context: Context,
        uriString: String,
        maxEdgePx: Int = 240,
    ): ImageBitmap? {
        if (uriString.isBlank()) return null
        uriThumbCache.get(uriString)?.let { return it }
        return withContext(Dispatchers.IO) {
            val uri = Uri.parse(uriString)
            var bitmap: Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching {
                    context.contentResolver.loadThumbnail(uri, Size(maxEdgePx, maxEdgePx), null)
                }.getOrNull()
            } else {
                null
            }
            if (bitmap == null) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                        retriever.getScaledFrameAtTime(
                            0L,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            maxEdgePx,
                            maxEdgePx,
                        )
                    } else {
                        retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }
                } catch (_: Throwable) {
                    bitmap = null
                } finally {
                    runCatching { retriever.release() }
                }
            }
            bitmap?.asImageBitmap()?.also { uriThumbCache.put(uriString, it) }
        }
    }

    /**
     * Loads and caches lightweight (`96x96`) filmstrip frames for rendering real video frames
     * directly inside `TimelineCanvas` at 60fps with minimal RAM footprint.
     */
    suspend fun loadTimelineFilmstrip(
        context: Context,
        uriString: String,
        durationUs: Long,
        count: Int = 8,
    ): List<ImageBitmap> {
        if (uriString.isBlank()) return emptyList()
        val safeCount = count.coerceIn(4, 12)
        val cacheKey = "$uriString|$safeCount"
        timelineStripCache.get(cacheKey)?.let { return it }
        val frames = extractFilmstripFrames(
            context = context,
            uriString = uriString,
            durationUs = durationUs,
            count = safeCount,
            maxEdgePx = 96,
        )
        if (frames.isNotEmpty()) {
            timelineStripCache.put(cacheKey, frames)
        }
        return frames
    }

    suspend fun extractFilmstripFrames(
        context: Context,
        uriString: String,
        durationUs: Long,
        count: Int = 8,
        maxEdgePx: Int = 140,
    ): List<ImageBitmap> = withContext(Dispatchers.IO) {
        val safeCount = count.coerceIn(4, 12)
        val retriever = MediaMetadataRetriever()
        val frames = mutableListOf<ImageBitmap>()
        try {
            retriever.setDataSource(context, Uri.parse(uriString))
            val resolvedDurUs = durationUs.takeIf { it > 0L }
                ?: (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.times(1_000L)
                    ?: 1_000_000L)
            val safeDurUs = resolvedDurUs.coerceAtLeast(100_000L)
            for (i in 0 until safeCount) {
                val timeUs = ((i.toDouble() + 0.5) / safeCount.toDouble() * safeDurUs).toLong()
                    .coerceIn(0L, safeDurUs)
                val bmp = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                        retriever.getScaledFrameAtTime(
                            timeUs,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            maxEdgePx,
                            maxEdgePx,
                        )
                    } else {
                        retriever.getFrameAtTime(
                            timeUs,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        )
                    }
                }.getOrNull()
                if (bmp != null) {
                    frames += bmp.asImageBitmap()
                }
            }
        } catch (_: Throwable) {
            // Best-effort filmstrip; fallback stripes render cleanly when unavailable.
        } finally {
            runCatching { retriever.release() }
        }
        frames
    }
}
