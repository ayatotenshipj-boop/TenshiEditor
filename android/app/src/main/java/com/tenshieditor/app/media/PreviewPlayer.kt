package com.tenshieditor.app.media

import android.content.Context
import android.net.Uri
import android.view.SurfaceView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/**
 * Lifecycle-aware ExoPlayer holder dedicated strictly to timeline preview playback.
 * Never shares ownership with Media3 Transformer export pipelines.
 * Prefers [SurfaceView] for frame timing accuracy and lower power consumption.
 */
class PreviewPlayer(private val context: Context) : DefaultLifecycleObserver {

    private var exoPlayer: ExoPlayer? = null
    private var attachedSurfaceView: SurfaceView? = null
    private var currentMediaUri: String? = null

    fun attachSurface(surfaceView: SurfaceView) {
        attachedSurfaceView = surfaceView
        exoPlayer?.setVideoSurfaceView(surfaceView)
    }

    fun prepareMedia(uriString: String, positionMs: Long = 0L) {
        val player = ensurePlayer()
        if (currentMediaUri != uriString) {
            currentMediaUri = uriString
            player.setMediaItem(MediaItem.fromUri(Uri.parse(uriString)))
            player.prepare()
        }
        player.seekTo(positionMs.coerceAtLeast(0L))
    }

    fun setPlaying(play: Boolean) {
        val player = exoPlayer ?: return
        player.playWhenReady = play
    }

    fun seekToMs(positionMs: Long) {
        exoPlayer?.seekTo(positionMs.coerceAtLeast(0L))
    }

    fun currentPositionMs(): Long = exoPlayer?.currentPosition ?: 0L

    override fun onPause(owner: LifecycleOwner) {
        exoPlayer?.pause()
    }

    override fun onStop(owner: LifecycleOwner) {
        release()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        release()
    }

    fun release() {
        exoPlayer?.let { player ->
            attachedSurfaceView?.let { player.clearVideoSurfaceView(it) }
            player.release()
        }
        exoPlayer = null
        currentMediaUri = null
    }

    private fun ensurePlayer(): ExoPlayer {
        val existing = exoPlayer
        if (existing != null) return existing
        return ExoPlayer.Builder(context.applicationContext)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_OFF
                attachedSurfaceView?.let { setVideoSurfaceView(it) }
                exoPlayer = this
            }
    }
}
