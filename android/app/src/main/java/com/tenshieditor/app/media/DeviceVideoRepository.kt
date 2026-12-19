package com.tenshieditor.app.media

import android.content.ComponentCallbacks2
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.inspector.frame.FrameExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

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
 * Off-main-thread MediaStore gallery browser and memory-bounded thumbnail / filmstrip extractor:
 * - Filters out `DURATION <= 0` and `IS_PENDING != 0` items in MediaStore queries.
 * - Caps concurrent decoding with `Semaphore(1)` so rapid scrolling never saturates HW decoders alongside dual preview decoders.
 * - Uses byte-sized `LruCache`s (measured in KB) with `evictMemoryCache()` hooked into `onTrimMemory`.
 * - Extracts timeline & trim filmstrips via Media3 `FrameExtractor` (`media3-inspector-frame:1.10.1`)
 *   with automatic fallback to `MediaMetadataRetriever` when needed.
 */
object DeviceVideoRepository {
    private const val MAX_QUERY_ITEMS = 400
    private const val MAX_THUMB_CACHE_KB = 8 * 1024 // 8 MB
    private const val MAX_URI_THUMB_CACHE_KB = 8 * 1024 // 8 MB
    private const val MAX_STRIP_CACHE_KB = 8 * 1024 // 8 MB
    private const val FRAME_EXTRACT_TIMEOUT_SEC = 4L

    private val extractSemaphore = Semaphore(permits = 1)

    private fun imageBitmapSizeKb(bmp: ImageBitmap): Int =
        ((bmp.width.toLong() * bmp.height.toLong() * 4L) / 1024L).toInt().coerceAtLeast(1)

    private val thumbCache = object : LruCache<Long, ImageBitmap>(MAX_THUMB_CACHE_KB) {
        override fun sizeOf(key: Long, value: ImageBitmap): Int = imageBitmapSizeKb(value)
    }
    private val uriThumbCache = object : LruCache<String, ImageBitmap>(MAX_URI_THUMB_CACHE_KB) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = imageBitmapSizeKb(value)
    }
    private val timelineStripCache = object : LruCache<String, List<ImageBitmap>>(MAX_STRIP_CACHE_KB) {
        override fun sizeOf(key: String, value: List<ImageBitmap>): Int =
            value.sumOf { imageBitmapSizeKb(it) }.coerceAtLeast(1)
    }

    /**
     * Trims or clears in-memory thumbnail caches in response to Android `onTrimMemory` / `onLowMemory`.
     */
    fun evictMemoryCache(level: Int) {
        @Suppress("DEPRECATION")
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                thumbCache.evictAll()
                uriThumbCache.evictAll()
                timelineStripCache.evictAll()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
                level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                thumbCache.trimToSize(MAX_THUMB_CACHE_KB / 2)
                uriThumbCache.trimToSize(MAX_URI_THUMB_CACHE_KB / 2)
                timelineStripCache.trimToSize(MAX_STRIP_CACHE_KB / 2)
            }
        }
    }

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
        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Video.Media.DURATION} > 0 AND ${MediaStore.Video.Media.IS_PENDING} = 0"
        } else {
            "${MediaStore.Video.Media.DURATION} > 0"
        }
        val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC"
        runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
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
        return extractSemaphore.withPermit {
            thumbCache.get(item.id)?.let { return@withPermit it }
            withContext(Dispatchers.IO) {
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
    }

    /**
     * Loads and caches a crisp video thumbnail directly from any allowed URI
     * (used by Project cards, Box Studio 50/50 previews, and the "Importados" quick-reuse region).
     */
    suspend fun loadThumbnailForUri(
        context: Context,
        uriString: String,
        maxEdgePx: Int = 240,
    ): ImageBitmap? {
        if (uriString.isBlank()) return null
        uriThumbCache.get(uriString)?.let { return it }
        return extractSemaphore.withPermit {
            uriThumbCache.get(uriString)?.let { return@withPermit it }
            withContext(Dispatchers.IO) {
                val uri = Uri.parse(uriString)
                var bitmap: Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    runCatching {
                        context.contentResolver.loadThumbnail(uri, Size(maxEdgePx, maxEdgePx), null)
                    }.getOrNull()
                } else {
                    null
                }
                if (bitmap == null) {
                    bitmap = extractSingleFrameWithMedia3(context, uri, maxEdgePx)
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
    }

    /**
     * Loads and caches lightweight (`96px`) filmstrip frames for rendering real video frames
     * directly inside `TimelineCanvas` at 60fps with bounded RAM footprint.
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
    ): List<ImageBitmap> = extractSemaphore.withPermit {
        withContext(Dispatchers.IO) {
            val safeCount = count.coerceIn(4, 12)
            val uri = Uri.parse(uriString)
            val resolvedDurUs = durationUs.takeIf { it > 0L } ?: resolveDurationFallbackUs(context, uri)
            val safeDurUs = resolvedDurUs.coerceAtLeast(100_000L)

            val media3Frames = extractFilmstripWithMedia3(
                context = context,
                uri = uri,
                durationUs = safeDurUs,
                count = safeCount,
                maxEdgePx = maxEdgePx,
            )
            if (media3Frames.isNotEmpty()) {
                return@withContext media3Frames
            }

            // Fallback to MediaMetadataRetriever when Media3 FrameExtractor cannot decode the container.
            val retriever = MediaMetadataRetriever()
            val frames = mutableListOf<ImageBitmap>()
            try {
                retriever.setDataSource(context, uri)
                for (i in 0 until safeCount) {
                    coroutineContext.ensureActive()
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
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort filmstrip; fallback stripes render cleanly when unavailable.
            } finally {
                runCatching { retriever.release() }
            }
            frames
        }
    }

    @OptIn(UnstableApi::class)
    private fun extractSingleFrameWithMedia3(
        context: Context,
        uri: Uri,
        maxEdgePx: Int,
    ): Bitmap? = runCatching {
        val targetHeight = maxEdgePx.coerceIn(64, 360)
        FrameExtractor.Builder(context.applicationContext, MediaItem.fromUri(uri))
            .setSeekParameters(SeekParameters.CLOSEST_SYNC)
            .setEffects(listOf(Presentation.createForHeight(targetHeight)))
            .build()
            .use { extractor ->
                extractor.getFrame(0L).get(FRAME_EXTRACT_TIMEOUT_SEC, TimeUnit.SECONDS).bitmap
            }
    }.getOrNull()

    @OptIn(UnstableApi::class)
    private suspend fun extractFilmstripWithMedia3(
        context: Context,
        uri: Uri,
        durationUs: Long,
        count: Int,
        maxEdgePx: Int,
    ): List<ImageBitmap> = try {
        val targetHeight = maxEdgePx.coerceIn(64, 240)
        val durationMs = (durationUs / 1_000L).coerceAtLeast(100L)
        val out = ArrayList<ImageBitmap>(count)
        FrameExtractor.Builder(context.applicationContext, MediaItem.fromUri(uri))
            .setSeekParameters(SeekParameters.CLOSEST_SYNC)
            .setEffects(listOf(Presentation.createForHeight(targetHeight)))
            .build()
            .use { extractor ->
                for (i in 0 until count) {
                    coroutineContext.ensureActive()
                    val timeMs = ((i.toDouble() + 0.5) / count.toDouble() * durationMs.toDouble())
                        .toLong()
                        .coerceIn(0L, durationMs)
                    val future = extractor.getFrame(timeMs)
                    val frame = try {
                        future.get(FRAME_EXTRACT_TIMEOUT_SEC, TimeUnit.SECONDS)
                    } catch (ce: CancellationException) {
                        future.cancel(true)
                        throw ce
                    } catch (_: Throwable) {
                        future.cancel(true)
                        null
                    }
                    if (frame != null) {
                        out += frame.bitmap.asImageBitmap()
                    }
                }
            }
        out
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        emptyList()
    }

    private fun resolveDurationFallbackUs(context: Context, uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.times(1_000L)
                ?: 1_000_000L
        } catch (_: Throwable) {
            1_000_000L
        } finally {
            runCatching { retriever.release() }
        }
    }
}
