package com.winoid.desktop

import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal object NativeGles {
    init { System.loadLibrary("winoid_gles") }
    external fun render(fd: Int, surface: Surface, boost: Boolean): Int
    external fun info(): String
}

/** A fixed GLES2 command renderer, connected only to this app's game process. */
internal class PvzGpuController(private val activity: ComponentActivity, private val root: FrameLayout,
                                  private val desktop: WebView) {
    class Failure(val code: String, cause: Throwable? = null) : IllegalStateException(code, cause)
    private val ui = Handler(Looper.getMainLooper())
    private val host = RemoteOverlayHost(activity) { }
    private var session = ""
    private var surface: PvzGpuSurface? = null
    @Volatile private var server: LocalServerSocket? = null
    @Volatile private var client: LocalSocket? = null
    @Volatile private var renderIssue = ""
    private val connectionLock = Any()
    private var lastLayout = 0L
    private var sequence = -1L
    private var destroyed = false
    private val lease = object : Runnable {
        override fun run() {
            if (destroyed) return
            if (session.isNotEmpty() && SystemClock.uptimeMillis() - lastLayout > 5000) host.invalidateLayout()
            ui.postDelayed(this, 1000)
        }
    }
    init { root.addView(host, FrameLayout.LayoutParams(-1, -1)); ui.post(lease) }

    /** Called on the game worker. No disk or socket waiting happens on the UI thread. */
    fun prepare(id: String, layout: JSONObject, boost: Boolean): String {
        val ready = CompletableFuture<String>()
        ui.post {
            var target: PvzGpuSurface? = null
            var rendering = false
            try {
                closeUi()
                check(!destroyed)
                session = id
                sequence = -1
                renderIssue = ""
                val address = "winoid-gles-" + UUID.randomUUID()
                val listener = LocalServerSocket(address)
                server = listener
                val output = PvzGpuSurface(activity)
                target = output
                val view = output.view
                surface = output
                view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(value: SurfaceTexture, width: Int, height: Int) { }
                    override fun onSurfaceTextureSizeChanged(value: SurfaceTexture, width: Int, height: Int) { value.setDefaultBufferSize(640, 480) }
                    override fun onSurfaceTextureDestroyed(value: SurfaceTexture): Boolean {
                        if (server === listener) disconnect()
                        output.close()
                        return false
                    }
                    override fun onSurfaceTextureUpdated(value: SurfaceTexture) { }
                }
                host.setPage(view)
                applyLayout(layout.put("session", id))
                thread(name = "WinoidGLES") {
                    try {
                        listener.accept().use { peer ->
                            check(peer.peerCredentials.uid == Process.myUid())
                            synchronized(connectionLock) {
                                if (server !== listener) return@thread
                                client = peer
                            }
                            val status = ParcelFileDescriptor.dup(peer.fileDescriptor).use { fd -> NativeGles.render(fd.fd, output.surface, boost) }
                            if (server === listener && status < 0) renderIssue = "graphics"
                        }
                    } catch (error: LinkageError) {
                        if (server === listener) renderIssue = "graphics"
                        android.util.Log.w("PvzGPU", "Native renderer unavailable", error)
                    } catch (error: Exception) {
                        if (server === listener) {
                            renderIssue = "graphics"
                            android.util.Log.w("PvzGPU", "Renderer connection failed", error)
                        }
                    } finally {
                        ui.post {
                            if (surface === output) { host.setPage(null); surface = null }
                            output.close()
                        }
                    }
                }
                rendering = true
                ready.complete("@$address")
            } catch (error: Exception) {
                closeUi()
                if (!rendering) target?.close()
                ready.completeExceptionally(error)
            }
        }
        return try { ready.get(8, TimeUnit.SECONDS) } catch (error: Exception) {
            stop()
            throw Failure("pvz_gpu_unavailable", error)
        }
    }

    fun layout(message: JSONObject) {
        if (message.optString("session") != session || session.isEmpty()) return
        applyLayout(message)
    }

    private fun applyLayout(m: JSONObject) {
        val seq = m.optLong("seq", -1)
        if (seq <= sequence) return
        val viewport = m.getJSONObject("viewport")
        val vw = viewport.getDouble("width"); val vh = viewport.getDouble("height")
        require(vw.isFinite() && vh.isFinite() && vw in 1.0..100000.0 && vh in 1.0..100000.0)
        require(desktop.width > 0)
        val factor = desktop.width / vw
        val dl = IntArray(2); val hl = IntArray(2)
        desktop.getLocationInWindow(dl); host.getLocationInWindow(hl)
        val ox = dl[0] - hl[0]; val oy = dl[1] - hl[1]
        fun rect(o: JSONObject): RectF {
            val x = o.getDouble("x"); val y = o.getDouble("y")
            val w = o.getDouble("width"); val h = o.getDouble("height")
            require(x.isFinite() && y.isFinite() && w.isFinite() && h.isFinite() &&
                x in -vw..vw*2 && y in -vh..vh*2 && w in 0.0..vw*2 && h in 0.0..vh*2)
            return RectF((x*factor+ox).toFloat(), (y*factor+oy).toFloat(), ((x+w)*factor+ox).toFloat(), ((y+h)*factor+oy).toFloat())
        }
        fun rects(key: String): List<RectF> {
            val array = m.optJSONArray(key) ?: return emptyList()
            require(array.length() <= 64)
            return (0 until array.length()).map { rect(array.getJSONObject(it)) }
        }
        val bounds = rect(m.getJSONObject("rect")); val clip = RectF(bounds)
        if (!clip.intersect(ox.toFloat(), oy.toFloat(), (ox+desktop.width).toFloat(), (oy+desktop.height).toFloat())) clip.setEmpty()
        val cursor = m.optJSONObject("cursor") ?: JSONObject()
        sequence = seq; lastLayout = SystemClock.uptimeMillis()
        host.applyLayout(bounds, clip, rects("occluders"), m.optBoolean("visible"), m.optBoolean("trackpad"),
            (cursor.optDouble("x", 0.0)*factor+ox).toFloat(), (cursor.optDouble("y", 0.0)*factor+oy).toFloat(),
            theme=cursor.optString("theme", "xp"), kind=cursor.optString("kind", "default"),
            showCursor=cursor.optBoolean("visible", false), inputHoles=rects("inputHoles"))
    }

    fun info(): JSONObject {
        val values = runCatching { NativeGles.info().split('\t', limit=4) }.getOrDefault(emptyList())
        return JSONObject().put("frames", values.getOrNull(0)?.toLongOrNull() ?: 0)
            .put("fps", values.getOrNull(1)?.toDoubleOrNull() ?: 0.0)
            .put("performanceHint", values.getOrNull(2) == "1")
            .put("issue", renderIssue)
            .put("renderer", values.getOrNull(3) ?: "")
    }
    fun setPaused(paused: Boolean) { ui.post { host.setPaused(paused) } }
    private fun disconnect() = synchronized(connectionLock) {
        runCatching { server?.close() }; server = null
        runCatching { client?.shutdownInput() }; runCatching { client?.shutdownOutput() }; client = null
    }
    private fun closeUi() {
        disconnect()
        session = ""
        host.setPage(null)
        host.invalidateLayout()
        surface?.close()
        surface = null
    }
    fun stop() { ui.post { closeUi() } }
    fun destroy() { ui.post { destroyed = true; closeUi(); ui.removeCallbacks(lease); root.removeView(host) } }
}
