package com.winoid.desktop

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import java.util.concurrent.atomic.AtomicBoolean

internal class PvzGpuSurface(context: Context) : AutoCloseable {
    val texture = SurfaceTexture(false).apply { setDefaultBufferSize(640, 480) }
    val surface = Surface(texture)
    val view = TextureView(context).apply {
        isOpaque = true
        setSurfaceTexture(this@PvzGpuSurface.texture)
    }
    private val closed = AtomicBoolean()

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            surface.release()
            texture.release()
        }
    }
}
