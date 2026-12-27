package com.winoid.desktop

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.roundToInt

/** Holds a black cover until the local desktop reports its saved theme, then plays once. */
internal class StartupVideoController(
    private val context: Context,
    private val root: FrameLayout,
    private val onFinished: () -> Unit
) : TextureView.SurfaceTextureListener {
    private val overlay = FrameLayout(context).apply {
        setBackgroundColor(Color.BLACK)
        isClickable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "Winoid startup"
        // Desktop input controls can call bringToFront while the page initializes.
        translationZ = 1000f
        setOnClickListener { finish() }
    }
    private val texture = TextureView(context).apply {
        isOpaque = true
    }
    private val poster = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
    }
    private var player: MediaPlayer? = null
    private var outputSurface: Surface? = null
    private var videoAsset: String? = null
    private var finished = false
    private var playbackStarted = false
    private var videoWidth = 1280
    private var videoHeight = 960
    private val timeout = Runnable {
        Log.w(TAG, "Startup video timed out")
        finish()
    }

    var isShowing = false
        private set
    val awaitingTheme get() = isShowing && videoAsset == null

    init {
        overlay.addView(texture, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        overlay.addView(poster, FrameLayout.LayoutParams(-1, -1))
        overlay.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitVideo() }
    }

    fun start() {
        if (isShowing || finished) return
        isShowing = true
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        root.postDelayed(timeout, TIMEOUT_MS)
    }

    fun playForTheme(win12: Boolean) {
        if (!awaitingTheme) return
        videoAsset = if (win12) "boot/win12-startup.mp4" else "boot/xp-startup-remake.mp4"
        videoHeight = if (win12) 720 else 960
        if (!win12) runCatching {
            context.assets.open("boot/xp-startup-remake-poster.png").use { poster.setImageBitmap(BitmapFactory.decodeStream(it)) }
        }.onFailure { Log.w(TAG, "Startup poster unavailable", it) }
        root.removeCallbacks(timeout)
        root.postDelayed(timeout, TIMEOUT_MS)
        texture.surfaceTextureListener = this
        if (texture.isAvailable) texture.surfaceTexture?.let(::prepare)
    }

    /** Used for backgrounding/destruction without launching new UI from a lifecycle teardown. */
    fun finish(notify: Boolean = true) {
        if (finished) return
        finished = true
        val wasShowing = isShowing
        isShowing = false
        root.removeCallbacks(timeout)
        texture.surfaceTextureListener = null
        releasePlayer()
        root.removeView(overlay)
        poster.setImageDrawable(null)
        if (notify && wasShowing) onFinished()
    }

    private fun prepare(surfaceTexture: SurfaceTexture) {
        if (!isShowing || player != null) return
        val assetPath = videoAsset ?: return
        try {
            val media = MediaPlayer()
            player = media
            outputSurface = Surface(surfaceTexture)
            media.setSurface(outputSurface)
            media.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build())
            media.isLooping = false
            media.setOnVideoSizeChangedListener { _, width, height ->
                if (width > 0 && height > 0) {
                    videoWidth = width
                    videoHeight = height
                    fitVideo()
                }
            }
            media.setOnPreparedListener { ready ->
                if (isShowing && player === ready) {
                    fitVideo()
                    try {
                        ready.start()
                        playbackStarted = true
                    }
                    catch (error: RuntimeException) {
                        Log.w(TAG, "Startup video could not start", error)
                        finish()
                    }
                }
            }
            media.setOnInfoListener { _, what, _ ->
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) poster.visibility = View.GONE
                false
            }
            media.setOnCompletionListener { finish() }
            media.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "Startup video decoder error: $what/$extra")
                finish()
                true
            }
            // MP4 is stored uncompressed by AAPT, so this needs no cache copy or storage permission.
            context.assets.openFd(assetPath).use { asset ->
                media.setDataSource(asset.fileDescriptor, asset.startOffset, asset.length)
            }
            media.prepareAsync()
        } catch (error: Exception) {
            Log.w(TAG, "Startup video unavailable", error)
            finish()
        }
    }

    private fun fitVideo() {
        if (overlay.width <= 0 || overlay.height <= 0) return
        val scale = minOf(overlay.width.toFloat() / videoWidth, overlay.height.toFloat() / videoHeight)
        val width = (videoWidth * scale).roundToInt().coerceAtLeast(1)
        val height = (videoHeight * scale).roundToInt().coerceAtLeast(1)
        val current = texture.layoutParams
        if (current.width != width || current.height != height) {
            texture.layoutParams = FrameLayout.LayoutParams(width, height, Gravity.CENTER)
        }
    }

    private fun releasePlayer() {
        val media = player
        player = null
        playbackStarted = false
        media?.setOnPreparedListener(null)
        media?.setOnCompletionListener(null)
        media?.setOnErrorListener(null)
        media?.setOnInfoListener(null)
        media?.setOnVideoSizeChangedListener(null)
        runCatching { media?.release() }
        outputSurface?.release()
        outputSurface = null
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) = prepare(surface)
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        if (isShowing && playbackStarted) poster.visibility = View.GONE
    }
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        finish()
        return true
    }

    companion object {
        private const val TAG = "StartupVideo"
        private const val TIMEOUT_MS = 8000L
    }
}
