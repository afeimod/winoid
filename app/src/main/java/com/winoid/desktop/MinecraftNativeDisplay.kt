package com.winoid.desktop

import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.GLES20
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.TextureView
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Bounded latest-frame upload. Input still belongs to the desktop's canvas. */
internal class MinecraftNativeDisplay(private val activity: ComponentActivity, private val root: FrameLayout,
                                      private val desktop: WebView) {
    private val ui = Handler(Looper.getMainLooper())
    private val host = RemoteOverlayHost(activity) { }
    @Volatile private var renderer: Upload? = null
    private var session = ""
    private var sequence = -1L
    private var lastLayout = 0L
    private var destroyed = false
    private var visible = false
    private var paused = false
    private val lease = object : Runnable {
        override fun run() {
            if (destroyed) return
            if (session.isNotEmpty() && SystemClock.uptimeMillis() - lastLayout > 2000) {
                host.invalidateLayout(); visible=false; renderer?.setVisible(false)
            }
            ui.postDelayed(this, 500)
        }
    }
    init { root.addView(host, FrameLayout.LayoutParams(-1, -1)); ui.post(lease) }

    fun prepare(id: String) {
        val ready = CompletableFuture<Unit>()
        ui.post {
            try {
                check(!destroyed)
                closeUi(); session = id; sequence = -1
                val upload = Upload(); renderer = upload
                val view = TextureView(activity).apply {
                    isOpaque = true
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                            upload.attach(texture, width, height)
                        }
                        override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
                            upload.resize(texture, width, height)
                        }
                        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                            upload.detach(texture)
                            // The consumer belongs to TextureView. Recreate only the
                            // EGL window on reattachment, retaining the GL image/context.
                            // Releasing this consumer also unblocks a queued swap.
                            return true
                        }
                        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) { upload.onSurfaceUpdated() }
                    }
                }
                host.setPage(view)
                ready.complete(Unit)
            } catch (error: Exception) { closeUi(); ready.completeExceptionally(error) }
        }
        ready.get(5, TimeUnit.SECONDS)
    }

    fun submit(width: Int, height: Int, bytes: ByteArray) { renderer?.submit(width, height, bytes) }
    fun submit(width: Int, height: Int, frame: MinecraftSharedFrames.Frame) {
        val target=renderer
        if(target==null)frame.done() else target.submit(width,height,frame)
    }
    fun info(): JSONObject = renderer?.info() ?: JSONObject()
    fun refreshRate(): Int = (desktop.display?.refreshRate ?: 60f).let {
        if (it.isFinite() && it > 0) (it + 0.5f).toInt().coerceIn(30, 240) else 60
    }
    fun layout(m: JSONObject) {
        if (m.optString("session") != session || session.isEmpty() || m.optLong("seq", -1) <= sequence) return
        val viewport = m.getJSONObject("viewport")
        val vw = viewport.getDouble("width"); val vh = viewport.getDouble("height")
        require(vw.isFinite() && vh.isFinite() && vw in 1.0..100000.0 && vh in 1.0..100000.0)
        if (desktop.width <= 0) return
        val factor = desktop.width / vw
        val dl = IntArray(2); val hl = IntArray(2)
        desktop.getLocationInWindow(dl); host.getLocationInWindow(hl)
        val ox = dl[0] - hl[0]; val oy = dl[1] - hl[1]
        fun rect(o: JSONObject): RectF {
            val x=o.getDouble("x"); val y=o.getDouble("y")
            val w=o.getDouble("width"); val h=o.getDouble("height")
            require(x.isFinite() && y.isFinite() && w.isFinite() && h.isFinite() &&
                x in -vw..vw*2 && y in -vh..vh*2 && w in 0.0..vw*2 && h in 0.0..vh*2)
            return RectF((x*factor+ox).toFloat(), (y*factor+oy).toFloat(), ((x+w)*factor+ox).toFloat(), ((y+h)*factor+oy).toFloat())
        }
        val bounds = rect(m.getJSONObject("rect")); val clip = RectF(bounds)
        if (!clip.intersect(ox.toFloat(), oy.toFloat(), (ox+desktop.width).toFloat(), (oy+desktop.height).toFloat())) clip.setEmpty()
        val a = m.optJSONArray("occluders"); require(a == null || a.length() <= 64)
        val holes = if (a == null) emptyList() else (0 until a.length()).map { rect(a.getJSONObject(it)) }
        sequence = m.getLong("seq"); lastLayout = SystemClock.uptimeMillis()
        visible=m.optBoolean("visible") && !clip.isEmpty
        host.applyLayout(bounds, clip, holes, visible, false, 0f, 0f, showCursor=false)
        renderer?.setVisible(visible && !paused)
    }
    fun setPaused(value: Boolean) { ui.post { paused=value; host.setPaused(value); renderer?.setVisible(visible && !paused) } }
    fun stop() { ui.post { closeUi() } }
    private fun closeUi() {
        renderer?.close(); renderer = null; session = ""; visible=false
        host.setPage(null); host.invalidateLayout()
    }
    fun destroy() { ui.post { destroyed=true; closeUi(); ui.removeCallbacks(lease); root.removeView(host) } }

    private class Upload {
        private val monitor = Object()
        private var pending: ByteBuffer? = null
        private var spare: ByteBuffer? = null
        private var shared: MinecraftSharedFrames.Frame? = null
        private var dirty = false
        private var width = 0
        private var height = 0
        @Volatile private var stopped = false
        @Volatile private var running = false
        @Volatile private var visible = false
        private data class Target(val texture: SurfaceTexture)
        private var target: Target? = null
        private var redraw = false
        @Volatile private var frames = 0L
        @Volatile private var dropped = 0L
        @Volatile private var fps = 0.0
        @Volatile private var lastPresent = 0L
        @Volatile private var uploadMs = 0.0
        @Volatile private var swapMs = 0.0
        @Volatile private var surfaceFrames = 0L
        @Volatile private var surfaceFps = 0.0
        @Volatile private var lastSurfaceUpdate = 0L
        private var surfaceWindow = 0L
        private var surfaceTicks = 0
        @Volatile private var issue = ""
        @Volatile private var surfaceAvailable = false
        @Volatile private var surfaceAttachments = 0
        @Volatile private var surfaceRecoveries = 0
        fun info() = JSONObject().put("frames", frames).put("dropped", dropped)
            .put("fps", if (System.nanoTime()-lastSurfaceUpdate < 2_000_000_000L) surfaceFps else 0.0)
            .put("submitFps", if (System.nanoTime()-lastPresent < 2_000_000_000L) fps else 0.0)
            .put("surfaceFrames", surfaceFrames).put("pacing", "egl-vsync-latest")
            .put("surfaceAvailable", surfaceAvailable).put("surfaceAttachments", surfaceAttachments)
            .put("surfaceRecoveries", surfaceRecoveries)
            .put("uploadRunning", running && !stopped).put("visible", visible)
            .put("uploadMs", uploadMs).put("swapMs", swapMs).put("issue", issue)
        fun attach(texture: SurfaceTexture, width: Int, height: Int) {
            val launch = synchronized(monitor) {
                if (stopped) return
                texture.setDefaultBufferSize(width, height)
                target = Target(texture); redraw = true
                surfaceAvailable = true; surfaceAttachments++
                monitor.notifyAll()
                if (running) false else { running = true; true }
            }
            if (launch) thread(name="MinecraftNativeDisplay") { render() }
        }
        fun resize(texture: SurfaceTexture, width: Int, height: Int) = synchronized(monitor) {
            if (target?.texture === texture) {
                texture.setDefaultBufferSize(width, height)
                target = Target(texture); redraw = true; monitor.notifyAll()
            }
        }
        fun detach(texture: SurfaceTexture) = synchronized(monitor) {
            if (target?.texture === texture) { target = null; surfaceAvailable = false; monitor.notifyAll() }
        }
        fun setVisible(value: Boolean) = synchronized(monitor) {
            if (visible != value) {
                visible=value
                if (value) { redraw=true; target=target?.copy() }
                monitor.notifyAll()
            }
        }
        fun onSurfaceUpdated() {
            val now = System.nanoTime()
            if (surfaceWindow == 0L) surfaceWindow = now
            surfaceFrames++; surfaceTicks++; lastSurfaceUpdate = now
            if (now-surfaceWindow >= 1_000_000_000L) {
                surfaceFps=surfaceTicks*1e9/(now-surfaceWindow); surfaceTicks=0; surfaceWindow=now
            }
        }
        fun submit(w: Int, h: Int, bytes: ByteArray) = synchronized(monitor) {
            if (stopped) return@synchronized
            if (dirty) dropped++
            shared?.done(); shared=null
            var buffer = pending
            if (buffer == null || buffer.capacity() != bytes.size) { buffer=ByteBuffer.allocateDirect(bytes.size); pending=buffer }
            buffer.clear(); buffer.put(bytes); buffer.flip()
            width=w; height=h; dirty=true; monitor.notifyAll()
        }
        fun submit(w: Int, h: Int, frame: MinecraftSharedFrames.Frame) = synchronized(monitor) {
            if(stopped) { frame.done(); return@synchronized }
            if(dirty)dropped++
            shared?.done(); shared=frame
            width=w; height=h; dirty=true; monitor.notifyAll()
        }
        fun close() {
            synchronized(monitor) { stopped=true; shared?.done(); shared=null; monitor.notifyAll() }
        }
        private fun render() {
            val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            var context = EGL14.EGL_NO_CONTEXT
            var surface = EGL14.EGL_NO_SURFACE
            var parking = EGL14.EGL_NO_SURFACE
            try {
                check(EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 0))
                val configs = arrayOfNulls<android.opengl.EGLConfig>(1); val count=IntArray(1)
                check(EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RENDERABLE_TYPE,4,EGL14.EGL_SURFACE_TYPE,EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_ALPHA_SIZE,8,EGL14.EGL_NONE),0,configs,0,1,count,0) && count[0]>0)
                context=EGL14.eglCreateContext(display,configs[0],EGL14.EGL_NO_CONTEXT,intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE),0)
                check(context != EGL14.EGL_NO_CONTEXT)
                parking=EGL14.eglCreatePbufferSurface(display,configs[0],intArrayOf(EGL14.EGL_WIDTH,1,EGL14.EGL_HEIGHT,1,EGL14.EGL_NONE),0)
                check(parking != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display,parking,parking,context))
                fun shader(type: Int, code: String): Int {
                    val s=GLES20.glCreateShader(type); GLES20.glShaderSource(s,code); GLES20.glCompileShader(s)
                    val ok=IntArray(1); GLES20.glGetShaderiv(s,GLES20.GL_COMPILE_STATUS,ok,0)
                    check(ok[0]!=0) { GLES20.glGetShaderInfoLog(s) }; return s
                }
                val vs=shader(GLES20.GL_VERTEX_SHADER,"attribute vec2 p; varying vec2 uv; void main(){ gl_Position=vec4(p,0.,1.); uv=(p+1.)*.5; }")
                val fs=shader(GLES20.GL_FRAGMENT_SHADER,"precision highp float; varying vec2 uv; uniform sampler2D frame; void main(){ gl_FragColor=texture2D(frame,uv); }")
                val program=GLES20.glCreateProgram(); GLES20.glAttachShader(program,vs); GLES20.glAttachShader(program,fs); GLES20.glLinkProgram(program)
                val linked=IntArray(1); GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,linked,0); check(linked[0]!=0)
                GLES20.glDeleteShader(vs); GLES20.glDeleteShader(fs); GLES20.glUseProgram(program)
                val vertices=ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().put(floatArrayOf(-1f,-1f,1f,-1f,-1f,1f,1f,1f)).apply { flip() }
                // Keep the quad on the GPU. Client-side pointers would outlive
                // the local direct buffer across GC and surface reattachments.
                val quad=IntArray(1)
                GLES20.glGenBuffers(1,quad,0)
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER,quad[0])
                GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER,32,vertices,GLES20.GL_STATIC_DRAW)
                val p=GLES20.glGetAttribLocation(program,"p")
                GLES20.glEnableVertexAttribArray(p)
                GLES20.glVertexAttribPointer(p,2,GLES20.GL_FLOAT,false,0,0)
                val names=IntArray(1); GLES20.glGenTextures(1,names,0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,names[0])
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE)
                var tw=0; var th=0; var window=System.nanoTime(); var ticks=0
                var attached: SurfaceTexture? = null
                var failed: Target? = null
                var failures=0
                fun releaseWindow() {
                    check(EGL14.eglMakeCurrent(display,parking,parking,context))
                    if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display,surface)
                    surface=EGL14.EGL_NO_SURFACE; attached=null
                }
                while (true) {
                    val data: ByteBuffer?; val w: Int; val h: Int; val release: (() -> Unit)?; val next: Target
                    synchronized(monitor) {
                        while ((!visible || target == null || target === failed || (!dirty && !redraw)) && !stopped) monitor.wait()
                        if (stopped) return
                        next=target!!
                        val frame=shared; shared=null; release=frame?.done
                        data=if (dirty) frame?.bytes ?: pending!! else null
                        if(dirty && frame==null) { pending=spare; spare=null }
                        w=width; h=height; dirty=false; redraw=false
                    }
                    val started=System.nanoTime()
                    try {
                        if (data != null && (tw!=w || th!=h)) {
                            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D,0,GLES20.GL_RGBA,w,h,0,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,data); tw=w; th=h
                        } else if (data != null) GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D,0,0,0,w,h,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,data)
                    } finally { if(release!=null)release() else if (data != null) synchronized(monitor) { spare=data } }
                    if (tw == 0) continue
                    if (attached !== next.texture) {
                        releaseWindow()
                        surface=EGL14.eglCreateWindowSurface(display,configs[0],next.texture,intArrayOf(EGL14.EGL_NONE),0)
                        if (surface != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display,surface,surface,context)) {
                            attached=next.texture
                            // BufferQueue provides the display pacing; do not also
                            // wait for a UI-thread Choreographer tick before upload.
                            EGL14.eglSwapInterval(display,1)
                        }
                    }
                    val sw=IntArray(1); val sh=IntArray(1)
                    val valid=attached === next.texture &&
                        EGL14.eglQuerySurface(display,surface,EGL14.EGL_WIDTH,sw,0) && EGL14.eglQuerySurface(display,surface,EGL14.EGL_HEIGHT,sh,0)
                    if (!valid) {
                        val error=EGL14.eglGetError()
                        releaseWindow()
                        synchronized(monitor) {
                            if (target === next && ++failures >= 3) { failed=next; issue="native_display_surface_error:0x${error.toString(16)}" }
                            else { redraw=true; surfaceRecoveries++ }
                        }
                        continue
                    }
                    GLES20.glViewport(0,0,sw[0],sh[0]); GLES20.glClearColor(0f,0f,0f,1f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                    val scale=minOf(sw[0].toFloat()/tw,sh[0].toFloat()/th); val vw=(tw*scale).toInt(); val vh=(th*scale).toInt()
                    GLES20.glViewport((sw[0]-vw)/2,(sh[0]-vh)/2,vw,vh); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4)
                    check(GLES20.glGetError()==GLES20.GL_NO_ERROR) { "native_display_gl_error" }
                    uploadMs=(System.nanoTime()-started)/1e6
                    val swapStarted=System.nanoTime()
                    val swapped=EGL14.eglSwapBuffers(display,surface)
                    swapMs=(System.nanoTime()-swapStarted)/1e6
                    if (!swapped) {
                        val error=EGL14.eglGetError()
                        releaseWindow()
                        synchronized(monitor) {
                            if (target === next && ++failures >= 3) { failed=next; issue="native_display_swap_error:0x${error.toString(16)}" }
                            else { redraw=true; surfaceRecoveries++ }
                        }
                        continue
                    }
                    failures=0; failed=null; issue=""
                    frames++; ticks++; lastPresent=System.nanoTime()
                    if (lastPresent-window>=1_000_000_000L) { fps=ticks*1e9/(lastPresent-window); ticks=0; window=lastPresent }
                }
            } catch (error: Exception) { issue=error.message ?: error.javaClass.simpleName }
            finally {
                synchronized(monitor) { stopped=true; shared?.done(); shared=null; pending=null; spare=null }
                EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT)
                if (surface!=EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display,surface)
                if (parking!=EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display,parking)
                if (context!=EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display,context)
                EGL14.eglTerminate(display); EGL14.eglReleaseThread()
            }
        }
    }
}
