package com.velox.ai.service

import android.content.Context
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import java.io.File

/** Clips any regular (non-SurfaceView) view to a circle using its outline. */
fun View.clipToCircle() {
    outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setOval(0, 0, view.width, view.height)
        }
    }
    clipToOutline = true
}

/**
 * A looping, muted video shown as a circle: TextureView + MediaPlayer, clipped through the view
 * outline (SurfaceView / VideoView cannot be clipped this way). Used for the video mascot.
 */
class CircleVideoView(context: Context) : TextureView(context) {
    private var player: MediaPlayer? = null
    private var surfaceReady = false
    private var prepared = false
    private var pendingPath: String? = null
    private var onError: (() -> Unit)? = null

    init {
        clipToCircle()
        isOpaque = false
        surfaceTextureListener = object : SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                surfaceReady = true
                pendingPath?.let { open(it) }
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                surfaceReady = false
                releasePlayer()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
    }

    /** Starts looping [path] muted as soon as the surface is ready. */
    fun setVideoPath(path: String) {
        pendingPath = path
        if (surfaceReady) open(path)
    }

    fun setOnVideoError(block: () -> Unit) { onError = block }

    private fun open(path: String) {
        releasePlayer()
        if (path.isBlank() || !File(path).exists()) { onError?.invoke(); return }
        val texture = surfaceTexture ?: return
        runCatching {
            MediaPlayer().also { mp ->
                player = mp
                mp.setSurface(Surface(texture))
                mp.setDataSource(context, Uri.fromFile(File(path)))
                mp.setVolume(0f, 0f)
                mp.isLooping = true
                mp.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING)
                mp.setOnPreparedListener { prepared = true; runCatching { it.start() } }
                mp.setOnErrorListener { _, _, _ -> onError?.invoke(); true }
                mp.prepareAsync()
            }
        }.onFailure { releasePlayer(); onError?.invoke() }
    }

    /** Starts playback again after the overlay window was re-attached. */
    fun resume() { if (prepared) runCatching { player?.start() } }

    fun pause() { if (prepared) runCatching { player?.pause() } }

    fun releasePlayer() {
        prepared = false
        player?.let { p ->
            runCatching { p.stop() }
            runCatching { p.reset() }
            runCatching { p.release() }
        }
        player = null
    }

    override fun onDetachedFromWindow() {
        releasePlayer()
        super.onDetachedFromWindow()
    }
}
