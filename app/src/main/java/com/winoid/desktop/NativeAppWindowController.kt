package com.winoid.desktop

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.InputType
import android.view.KeyCharacterMap
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.webkit.JavaScriptReplyProxy
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.LinkedBlockingQueue
import kotlin.math.min

/** DOM owns XP chrome; a shell-created per-app display feeds the native TextureView aperture. */
internal class NativeAppWindowController(
    private val activity: ComponentActivity,
    private val root: FrameLayout,
    private val desktop: WebView,
    private val wireless: WirelessDebugBridge,
    private val sendEvent: (JSONObject) -> Unit
) {
    private val ui = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>()) { task ->
        Thread(task, "winoid-app-window").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }
    private val inputWorker = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(128))
    private val sessions = LinkedHashMap<String, Session>()
    private var destroyed = false
    private var paused = false
    private var inputSession: String? = null
    private data class KeyId(val code: Int, val device: Int, val scan: Int)
    private val globalKeys = mutableMapOf<KeyId, Pair<Session, KeyEvent>>()

    private inner class Session(val id: String, val packageName: String, val activityName: String) {
        val host = RemoteOverlayHost(activity) { setInputSession(id); emit(this, "focus") }
        val texture = object : TextureView(activity) {
            override fun onCheckIsTextEditor() = true
            override fun onCreateInputConnection(info: EditorInfo): InputConnection {
                info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                info.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
                return object : BaseInputConnection(this, true) {
                    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                        val accepted = inputSession == this@Session.id && commitTextTo(this@Session, text?.toString().orEmpty())
                        editable?.clear()
                        return accepted
                    }
                    override fun finishComposingText(): Boolean {
                        val pending = editable?.toString().orEmpty()
                        if (pending.isNotEmpty() && inputSession == this@Session.id) commitTextTo(this@Session, pending)
                        editable?.clear(); return super.finishComposingText()
                    }
                    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                        if (editable?.isNotEmpty() == true) return super.deleteSurroundingText(beforeLength, afterLength)
                        if (inputSession != this@Session.id || beforeLength !in 0..100 || afterLength !in 0..100) return false
                        repeat(beforeLength) { key(this@Session, KeyEvent.KEYCODE_DEL) }
                        repeat(afterLength) { key(this@Session, KeyEvent.KEYCODE_FORWARD_DEL) }
                        return true
                    }
                    override fun sendKeyEvent(event: KeyEvent): Boolean = dispatchGlobalKey(event)
                    override fun performEditorAction(actionCode: Int): Boolean { key(this@Session, KeyEvent.KEYCODE_ENTER); return true }
                }
            }
        }
        @Volatile var surface: Surface? = null
        @Volatile var closed = false
        @Volatile var starting = false
        @Volatile var started = false
        var status = "waiting_layout"
        var error = ""
        var detail = ""
        var width = 720
        var height = 1280
        var dpi = 240
        var displayId = -1
        var taskId = -1
        var seq = -1L
        var coordinateMap = AppWindowCoordinateMap(1f, 1f, 0f, 0f)
        var shown = false
        var layoutAt = 0L
        @Volatile var generation = 0
        @Volatile var inputEpoch = 0
        @Volatile var scrollEpoch = 0
        var scrollPending = false
        var pendingScrollX = 0f
        var pendingScrollY = 0f
        val scrollAccumulator = AppWindowScrollAccumulator()
        var firstFrame = false
        var rotationLayoutPending = false
        var taskVerified = false
        var checkingTask = false
        var lastTaskCheck = 0L
        val touch = AppWindowTouchState()
        var lastMotion: MotionEvent? = null
    }

    private data class MotionSample(val epoch: Int, val event: MotionEvent)
    private val inputQueue = CoalescingInputQueue<Session, MotionSample>(
        inputWorker, { session, sample -> injectMotion(session, sample) }, { sample -> sample.event.recycle() },
        { previous, latest ->
            val merged = if (previous.epoch == latest.epoch) AppWindowMotionEvents.merge(previous.event, latest.event) else latest.event
            if (merged === latest.event) latest else MotionSample(latest.epoch, merged)
        }
    )

    private val lease = object : Runnable {
        override fun run() {
            if (destroyed) return
            for (s in sessions.values) {
                if (s.shown && SystemClock.uptimeMillis() - s.layoutAt > 4500) {
                    s.shown = false; s.touch.clear(); cancelMotion(s); s.host.invalidateLayout()
                }
                if (s.started && s.error.isEmpty() && !s.checkingTask && SystemClock.uptimeMillis() - s.lastTaskCheck > 10_000) {
                    s.checkingTask = true; s.lastTaskCheck = SystemClock.uptimeMillis()
                    execute(s) {
                        try {
                            val result = AppWindowService.call(bundle("ping", s))
                            ui.post { if (!s.closed) {
                                s.taskVerified = result.getBoolean("taskVerified")
                                s.taskId = result.getInt("taskId", -1)
                                if (!s.taskVerified) fail(s, "task_not_on_display")
                            } }
                        } finally { ui.post { s.checkingTask = false } }
                    }
                }
            }
            ui.postDelayed(this, 1500)
        }
    }

    init {
        AppWindowService.onDeath = {
            ui.post {
                sessions.values.forEach { s ->
                    s.started = false; s.taskVerified = false; s.starting = false; s.firstFrame = false
                    s.texture.alpha = 0.01f; s.host.setPaused(true)
                    fail(s, "window_service_lost")
                }
            }
        }
        ui.postDelayed(lease, 1500)
    }

    fun handle(type: String, m: JSONObject, requestId: String, reply: JavaScriptReplyProxy): Boolean {
        if (type !in setOf("appWindow", "appWindowLayout", "appWindowInput")) return false
        try {
            check(!destroyed) { "window_service_unavailable" }
            if (type == "appWindow" && m.optString("action") == "attach") {
                val packageName = m.optString("packageName")
                require(WirelessDebugScreenPolicy.isPackageName(packageName)) { "invalid_package" }
                require(sessions.size < 4) { "window_limit" }
                val activityName = m.optString("activityName")
                require(activityName.isEmpty() || AndroidAppsPolicy.component(JSONObject()
                    .put("packageName", packageName).put("activityName", activityName)) != null) { "invalid_component" }
                val s = Session(UUID.randomUUID().toString(), packageName, activityName)
                sessions[s.id] = s
                createView(s)
                respond(reply, requestId, type, state(s))
                return true
            }
            val s = sessions[m.optString("sessionId")] ?: throw IllegalArgumentException("stale_session")
            when (type) {
                "appWindowLayout" -> layout(s, m)
                "appWindowInput" -> input(s, m)
                else -> when (m.optString("action")) {
                    "state" -> {}
                    "retry" -> {
                        require(!s.starting) { "window_busy" }
                        s.error = ""; s.detail = ""; s.taskVerified = false; s.started = false; s.firstFrame = false
                        s.texture.alpha = 0.01f; s.host.setPaused(paused); launch(s)
                    }
                    "back" -> key(s, KeyEvent.KEYCODE_BACK)
                    "rotate" -> rotate(s)
                    "detach" -> { respond(reply, requestId, type, state(s)); detach(s); return true }
                    else -> throw IllegalArgumentException("unsupported_action")
                }
            }
            if (requestId.isNotEmpty()) respond(reply, requestId, type, state(s))
        } catch (e: Exception) {
            respond(reply, requestId, type, error = e.message ?: "window_operation_failed")
        }
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createView(s: Session) {
        s.texture.apply {
            // A fully transparent TextureView can skip its first draw and never create a texture.
            alpha = 0.01f
            isFocusable = true
            isFocusableInTouchMode = true
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                    st.setDefaultBufferSize(s.width, s.height)
                    val next = Surface(st)
                    s.surface?.release(); s.surface = next
                    s.firstFrame = false
                    if (s.started) {
                        waitForFrame(s)
                        execute(s) { AppWindowService.call(bundle("surface", s).apply { putParcelable("surface", next) }) }
                    } else launch(s)
                    transform(s)
                }
                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                    st.setDefaultBufferSize(s.width, s.height); transform(s)
                }
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    s.firstFrame = false; s.texture.alpha = 0.01f; s.generation++; s.inputEpoch++
                    clearMotion(s)
                    val previous = s.surface; s.surface = null
                    // Keep SurfaceTexture alive until the shell has disconnected its producer.
                    execute(s) {
                        // A cancelled old launch may never have allocated this window. Missing/dead
                        // producers are already detached; cleanup must not fail the replacement epoch.
                        try { if (AppWindowService.ready()) runCatching { AppWindowService.call(bundle("surface", s)) } }
                        finally { previous?.release(); st.release() }
                    }
                    return false
                }
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                    if (!s.firstFrame && !s.closed) {
                        s.firstFrame = true
                        if (s.started && s.taskVerified) { s.texture.alpha = 1f; s.status = "ready"; emit(s, "state") }
                    }
                }
            }
            setOnTouchListener { _, event ->
                val action = when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> AppWindowTouchState.Action.DOWN
                    MotionEvent.ACTION_MOVE -> AppWindowTouchState.Action.MOVE
                    MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> AppWindowTouchState.Action.POINTER_CHANGE
                    MotionEvent.ACTION_UP -> AppWindowTouchState.Action.UP
                    MotionEvent.ACTION_CANCEL -> AppWindowTouchState.Action.CANCEL
                    else -> return@setOnTouchListener false
                }
                val accepted = s.touch.accept(AppWindowTouchState.Route.NATIVE, action, event.eventTime,
                    !paused && s.started && !s.starting && s.shown && s.error.isEmpty(), nativeDownTime = event.downTime)
                    ?: return@setOnTouchListener false
                if (accepted.replaced != null) cancelMotion(s)
                if (action == AppWindowTouchState.Action.DOWN) cancelScroll(s)
                sendMotion(s, displayMotion(s, event))
                true
            }
            setOnGenericMotionListener { _, event ->
                if (event.actionMasked != MotionEvent.ACTION_SCROLL ||
                    !s.touch.acceptsAtomic(!paused && s.started && !s.starting && s.shown && s.error.isEmpty(), true)) return@setOnGenericMotionListener false
                setInputSession(s.id)
                cancelScroll(s)
                sendMotion(s, displayMotion(s, event)); true
            }
            setOnKeyListener { _, _, event ->
                if (!s.started || s.starting) return@setOnKeyListener false
                setInputSession(s.id); dispatchGlobalKey(event)
            }
        }
        root.addView(s.host, FrameLayout.LayoutParams(-1, -1))
        s.host.setDirectTouchEnabled(true)
        s.host.setPage(s.texture)
        s.host.setPaused(paused)
    }

    private fun activateService(deadline: AppWindowStartupDeadline, stage: (String) -> Unit) {
        if (AppWindowService.ready()) { stage("daemon_ready"); return }
        try { wireless.ensureConnected(deadline.deadlineNanos, stage) }
        catch (first: Exception) {
            // A connected adbd can briefly reject a TLS probe during Wi-Fi handover. Retry
            // discovery once under the same absolute startup deadline; do not strand the UI
            // until a manual Retry click if Wireless debugging is already enabled.
            stage("reconnecting")
            try { wireless.revalidateConnected(deadline.deadlineNanos, stage) }
            catch (second: Exception) { second.addSuppressed(first); throw second }
        }
        if (AppWindowService.ready()) { stage("daemon_ready"); return }
        stage("daemon_starting")
        val activation = AppWindowService.begin()
        try {
            val apk = activity.applicationInfo.sourceDir
            // A Binder can only arrive from this device. No main-display launch fallback is used.
            val logPath = "/data/local/tmp/winoid-window-${android.os.Process.myUid()}.log"
            val command = "umask 077; CLASSPATH=${quote(apk)} nohup /system/bin/app_process / com.winoid.desktop.appwindows.WindowDaemon " +
                "${quote(activity.packageName + ".appwindows")} ${quote(activation.nonce)} ${android.os.Process.myUid()} " +
                ">${quote(logPath)} 2>&1 </dev/null &"
            var bootstrapError: Exception? = null
            try { wireless.runConnectedShell(command, deadline.remainingMillis(8000)) }
            catch (first: Exception) {
                if (AppWindowService.ready()) {
                    AppWindowService.call(Bundle().apply { putString("action", "ping") })
                    stage("daemon_ready")
                } else {
                    // Android may continue to show Wireless debugging as connected after the
                    // per-process TLS transport has gone stale. Revalidate once, then replay
                    // only the idempotent one-time daemon bootstrap (never an app-window open).
                    bootstrapError = first
                    stage("reconnecting")
                    wireless.revalidateConnected(deadline.deadlineNanos, stage)
                    try { wireless.runConnectedShell(command, deadline.remainingMillis(8000)); bootstrapError = null }
                    catch (second: Exception) { second.addSuppressed(first); throw second }
                }
            }
            if (AppWindowService.ready()) { stage("daemon_ready"); return }
            if (bootstrapError != null) throw bootstrapError!!
            AppWindowService.await(activation, deadline.remainingMillis(25_000))
            AppWindowService.call(Bundle().apply { putString("action", "ping") })
            stage("daemon_ready")
        } catch (e: Exception) {
            AppWindowService.cancel(activation)
            if (AppWindowService.ready()) { stage("daemon_ready"); return }
            // Reading a log is optional and uses only the existing transport. It must never
            // add another 20-second discovery cycle after an already failed bootstrap.
            val diagnostic = runCatching {
                wireless.runConnectedShell("tail -c 4096 ${quote("/data/local/tmp/winoid-window-${android.os.Process.myUid()}.log")}",
                    deadline.remainingMillis(2000))
            }.getOrDefault("")
            throw AppWindowFailure(if (e is java.util.concurrent.TimeoutException) "window_service_start_failed" else e.message ?: "window_service_start_failed", diagnostic)
        }
    }

    private fun launch(s: Session) {
        if (s.closed || s.started || s.starting || s.surface?.isValid != true) return
        s.starting = true; s.error = ""; s.status = AppWindowStartupState.initial(AppWindowService.ready()); emit(s, "state")
        val generation = s.generation
        val outputSurface = s.surface
        val deadline = AppWindowStartupDeadline(60_000)
        fun stage(name: String) {
            val status = AppWindowStartupState.fromBridgeStage(name)
            ui.post { if (!s.closed && generation == s.generation && s.starting) { s.status = status; emit(s, "state") } }
        }
        execute(s) {
            try {
                activateService(deadline, ::stage)
                if (s.closed || generation != s.generation) return@execute
                ui.post { if (!s.closed) { s.status = "launching"; emit(s, "state") } }
                val result = AppWindowService.call(bundle("open", s).apply {
                    putString("packageName", s.packageName); putString("activityName", s.activityName)
                    putInt("width", s.width); putInt("height", s.height); putInt("dpi", s.dpi)
                    putParcelable("surface", outputSurface)
                })
                if (s.closed || generation != s.generation) {
                    AppWindowService.call(bundle("close", s)); return@execute
                }
                ui.post {
                    if (s.closed || generation != s.generation || s.surface !== outputSurface) {
                        s.started = false; s.taskVerified = false; s.starting = false
                        execute(s) {
                            runCatching { AppWindowService.call(bundle("close", s)) }
                            ui.post { if (!s.closed) launch(s) }
                        }
                        return@post
                    }
                    s.width = result.getInt("width", s.width); s.height = result.getInt("height", s.height); s.dpi = result.getInt("dpi", s.dpi)
                    s.texture.surfaceTexture?.setDefaultBufferSize(s.width, s.height)
                    s.displayId = result.getInt("displayId", -1); s.taskId = result.getInt("taskId", -1)
                    s.taskVerified = result.getBoolean("taskVerified") && s.displayId > 0 && s.taskId > 0
                    if (!s.taskVerified) { s.starting = false; fail(s, "task_not_on_display"); return@post }
                    s.started = true; s.starting = false; s.host.setPaused(paused)
                    s.status = if (s.firstFrame) "ready" else "waiting_frame"
                    s.texture.alpha = if (s.firstFrame) 1f else 0.01f
                    emit(s, "state")
                    if (!s.firstFrame) waitForFrame(s)
                }
            } catch (e: Exception) {
                s.starting = false
                ui.post { if (!s.closed && generation == s.generation) fail(s, e) }
            } finally {
                ui.post {
                    if (!s.closed && generation != s.generation) {
                        s.starting = false; launch(s)
                    }
                }
            }
        }
    }

    private fun waitForFrame(s: Session) {
        val epoch = s.generation
        s.status = "waiting_frame"; s.texture.alpha = 0.01f; emit(s, "state")
        ui.postDelayed({
            if (!s.closed && s.started && epoch == s.generation && !s.firstFrame) fail(s, "window_no_frame")
        }, 10000)
    }

    private fun layout(s: Session, m: JSONObject) {
        val seq = number(m, "seq").toLong()
        require(seq > s.seq) { "invalid_layout" }
        val viewport = m.optJSONObject("viewport") ?: throw IllegalArgumentException("invalid_layout")
        val vw = number(viewport, "width").toFloat(); val vh = number(viewport, "height").toFloat()
        require(vw in 1f..100000f && vh in 1f..100000f && desktop.width > 0 && desktop.height > 0) { "invalid_layout" }
        val dl = IntArray(2); val hl = IntArray(2)
        desktop.getLocationInWindow(dl); s.host.getLocationInWindow(hl)
        s.coordinateMap = AppWindowCoordinateMap.between(desktop.width, desktop.height, vw, vh,
            dl[0], dl[1], hl[0], hl[1])
        fun rect(o: JSONObject?): RectF {
            require(o != null) { "invalid_layout" }
            val x = number(o, "x").toFloat(); val y = number(o, "y").toFloat()
            val w = number(o, "width").toFloat(); val h = number(o, "height").toFloat()
            require(x in -vw..vw * 2 && y in -vh..vh * 2 && w in 0f..vw * 2 && h in 0f..vh * 2) { "invalid_layout" }
            val topLeft = s.coordinateMap.point(x, y)
            val bottomRight = s.coordinateMap.point(x + w, y + h)
            return RectF(topLeft.first, topLeft.second, bottomRight.first, bottomRight.second)
        }
        val outer = rect(m.optJSONObject("rect"))
        // Fit the app display without distorting it; DOM input is mapped through this same rectangle.
        val scale = min(outer.width() / s.width, outer.height() / s.height)
        val slot = RectF(outer.centerX() - s.width * scale / 2, outer.centerY() - s.height * scale / 2,
            outer.centerX() + s.width * scale / 2, outer.centerY() + s.height * scale / 2)
        fun holes(key: String): List<RectF> {
            val items = m.optJSONArray(key) ?: return emptyList()
            require(items.length() <= 64) { "invalid_layout" }
            return (0 until items.length()).map { rect(items.optJSONObject(it)) }
        }
        val clip = RectF(slot)
        if (!clip.intersect(0f, 0f, s.host.width.toFloat(), s.host.height.toFloat())) clip.setEmpty()
        val cursor = m.optJSONObject("cursor") ?: JSONObject()
        val nextShown = m.optBoolean("visible") && !clip.isEmpty
        if (!nextShown) {
            s.touch.clear()
            cancelMotion(s)
        }
        s.shown = nextShown
        s.seq = seq; s.layoutAt = SystemClock.uptimeMillis()
        val cursorPoint = s.coordinateMap.point(cursor.optDouble("x", 0.0).toFloat(), cursor.optDouble("y", 0.0).toFloat())
        val cancelsContact = s.host.applyLayout(slot, clip, holes("occluders"), s.shown, m.optBoolean("trackpad"),
            cursorPoint.first, cursorPoint.second,
            theme = cursor.optString("theme", "xp"), kind = cursor.optString("kind", "default"), showCursor = cursor.optBoolean("visible", false),
            hotspotX = cursor.optDouble("hotspotX", 0.0).toFloat() * s.coordinateMap.scaleX,
            hotspotY = cursor.optDouble("hotspotY", 0.0).toFloat() * s.coordinateMap.scaleY,
            scale = cursor.optDouble("scale", 1.0).toFloat(),
            width = cursor.optDouble("width", 24.0).toFloat() * s.coordinateMap.scaleX,
            height = cursor.optDouble("height", 24.0).toFloat() * s.coordinateMap.scaleY,
            inputHoles = holes("inputHoles"))
        if (cancelsContact) { s.touch.clear(); cancelMotion(s) }
        if (s.error.isNotEmpty()) s.host.setPaused(true)
        if (s.rotationLayoutPending) {
            s.rotationLayoutPending = false
            s.starting = false
            s.host.setPaused(paused || s.error.isNotEmpty())
            emit(s, "state")
        }
        if (s.shown && !s.starting && !s.started && s.error.isEmpty()) launch(s)
    }

    private fun rotate(s: Session) {
        require(s.started && !s.starting) { "window_busy" }
        val width = s.height; val height = s.width
        s.starting = true; s.inputEpoch++
        val epoch = s.inputEpoch
        clearMotion(s)
        s.host.setPaused(true)
        cancelSessionKeys(s)
        emit(s, "state")
        // The management worker must not resize while an old-coordinate Binder injection is
        // still running. Retire queued old samples, release held keys, then cross this FIFO barrier.
        if (!inputQueue.offerOrdered {
            ui.post barrier@{
                if (s.closed || s.inputEpoch != epoch) return@barrier
                try { s.texture.surfaceTexture?.setDefaultBufferSize(width, height) }
                catch (e: Exception) { fail(s, e); return@barrier }
                execute(s) {
                    try {
                        val result = AppWindowService.call(bundle("resize", s).apply {
                            putInt("width", width); putInt("height", height); putInt("dpi", s.dpi)
                        })
                        ui.post completed@{
                            if (s.closed || s.inputEpoch != epoch) return@completed
                            s.width = result.getInt("width", width); s.height = result.getInt("height", height)
                            try { s.texture.surfaceTexture?.setDefaultBufferSize(s.width, s.height) }
                            catch (e: Exception) { fail(s, e); return@completed }
                            s.starting = true
                            s.rotationLayoutPending = true
                            s.host.setPaused(true)
                            transform(s); emit(s, "state")
                            ui.postDelayed({
                                if (!s.closed && s.inputEpoch == epoch && s.rotationLayoutPending) fail(s, "rotation_layout_timeout")
                            }, 5000)
                        }
                    } catch (e: Exception) {
                        ui.post failed@{
                            if (s.closed || s.inputEpoch != epoch) return@failed
                            runCatching { s.texture.surfaceTexture?.setDefaultBufferSize(s.width, s.height) }
                            s.starting = false; transform(s); fail(s, e)
                        }
                    }
                }
            }
        }) { s.starting = false; fail(s, "window_input_busy") }
    }

    private fun transform(s: Session) {
        // Both the TextureView and SurfaceTexture use the display aspect ratio; resizing XP chrome
        // scales the client texture. The display is resized only for an explicit Rotate action.
        s.texture.setTransform(Matrix())
    }

    private fun input(s: Session, m: JSONObject) {
        val action = m.optString("action")
        val available = !paused && s.started && !s.starting && s.shown && s.error.isEmpty()
        if (action == "key" || action == "text") {
            require(available) { "window_not_ready" }
            setInputSession(s.id)
            if (action == "key") key(s, m.optInt("keyCode", -1))
            else require(commitTextTo(s, m.optString("text"))) { "window_not_ready" }
            return
        }
        val mapped = s.coordinateMap.point(number(m, "x").toFloat(), number(m, "y").toFloat())
        val x = mapped.first
        val y = mapped.second
        val inside = s.host.accepts(x, y)
        val contactAction = when (action) {
            "down" -> AppWindowTouchState.Action.DOWN
            "move" -> AppWindowTouchState.Action.MOVE
            "up" -> AppWindowTouchState.Action.UP
            "cancel" -> AppWindowTouchState.Action.CANCEL
            else -> null
        }
        val now = SystemClock.uptimeMillis()
        val accepted = if (contactAction != null) {
            s.touch.accept(AppWindowTouchState.Route.BRIDGE, contactAction, now, available, inside)
                ?: return // Orphan/foreign tails never become input on another route.
        } else {
            require(available) { "window_not_ready" }
            require(inside) { "input_outside_window" }
            if (action in setOf("click", "scroll") && !s.touch.acceptsAtomic(available, inside)) return
            null
        }
        if (accepted?.replaced != null) cancelMotion(s)
        if (action in setOf("down", "click")) cancelScroll(s)
        if (action in setOf("down", "click", "scroll")) setInputSession(s.id)
        val point = s.host.pagePoint(x, y)
        val px = (point.first * s.width / s.texture.width.coerceAtLeast(1)).coerceIn(0f, s.width - 1f)
        val py = (point.second * s.height / s.texture.height.coerceAtLeast(1)).coerceIn(0f, s.height - 1f)
        val downTime = accepted?.downTime ?: now
        fun motion(kind: Int): MotionEvent = MotionEvent.obtain(downTime, now, kind, px, py, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        when (action) {
            "click" -> AppWindowTapGesture.run(SystemClock::uptimeMillis, SystemClock::sleep) { sample ->
                val kind = if (sample.down) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_UP
                val event = MotionEvent.obtain(sample.downTime, sample.eventTime, kind, px, py, 0)
                    .apply { source = InputDevice.SOURCE_TOUCHSCREEN }
                sendMotion(s, event)
            }
            "down" -> sendMotion(s, motion(MotionEvent.ACTION_DOWN))
            "move" -> sendMotion(s, motion(MotionEvent.ACTION_MOVE))
            "up", "cancel" -> sendMotion(s, motion(if (action == "up") MotionEvent.ACTION_UP else MotionEvent.ACTION_CANCEL))
            "context" -> key(s, KeyEvent.KEYCODE_BACK)
            "scroll" -> {
                // Wheel deltas arrive in CSS pixels. Convert through the same CSS→host→display
                // scale as pointer coordinates so a resized window does not weaken the swipe.
                val delta = (m.optDouble("deltaY", 0.0).coerceIn(-240.0, 240.0).toFloat() *
                    s.coordinateMap.scaleY * s.height / s.texture.height.coerceAtLeast(1))
                    .coerceIn(-(s.height - 1f), s.height - 1f)
                sendScroll(s, px, py, delta)
            }
            else -> throw IllegalArgumentException("unsupported_action")
        }
    }

    private fun displayMotion(s: Session, event: MotionEvent): MotionEvent {
        // Map every historical sample too: velocity tracking needs the original path/timestamps.
        return AppWindowMotionEvents.map(event,
            scaleX = s.width.toFloat() / s.texture.width.coerceAtLeast(1),
            scaleY = s.height.toFloat() / s.texture.height.coerceAtLeast(1),
            maxX = s.width - 1f, maxY = s.height - 1f,
            source = if (event.actionMasked == MotionEvent.ACTION_SCROLL) InputDevice.SOURCE_MOUSE else InputDevice.SOURCE_TOUCHSCREEN)
    }

    private fun sendMotion(s: Session, event: MotionEvent) {
        if (s.closed || !s.started || s.starting) { event.recycle(); return }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                s.lastMotion?.recycle()
                s.lastMotion = MotionEvent.obtainNoHistory(event)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                s.lastMotion?.recycle()
                s.lastMotion = null
            }
        }
        val sample = MotionSample(s.inputEpoch, event)
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            if (!inputQueue.offerMove(s, sample)) fail(s, "window_input_busy")
        } else if (!inputQueue.offerOrdered { injectMotion(s, sample) }) {
            event.recycle(); fail(s, "window_input_busy")
        }
    }

    private fun cancelScroll(s: Session) {
        s.scrollEpoch++; s.scrollPending = false
        s.scrollAccumulator.clear(); s.pendingScrollX = 0f; s.pendingScrollY = 0f
    }

    private fun clearMotion(s: Session) {
        s.touch.clear()
        s.lastMotion?.recycle()
        s.lastMotion = null
        cancelScroll(s)
    }

    private fun cancelMotion(s: Session) {
        cancelScroll(s)
        val event = s.lastMotion ?: return
        s.lastMotion = null
        // Keep every pointer's ID and last mapped position, including after a pointer joins/leaves.
        event.action = MotionEvent.ACTION_CANCEL
        sendMotion(s, event)
    }

    private fun sendScroll(s: Session, x: Float, y: Float, delta: Float) {
        if (!delta.isFinite() || delta == 0f) return
        if (s.scrollPending) {
            s.scrollAccumulator.append(delta, s.height - 1f)
            s.pendingScrollX = x; s.pendingScrollY = y
            return
        }
        val epoch = s.inputEpoch
        val scrollEpoch = ++s.scrollEpoch
        s.scrollPending = true
        if (!inputQueue.offerOrdered {
            try {
                AppWindowScrollGesture.run(SystemClock::uptimeMillis, SystemClock::sleep,
                    { !s.closed && s.started && !s.starting && s.inputEpoch == epoch && s.scrollEpoch == scrollEpoch }) { sample ->
                    val action = when (sample.action) {
                        AppWindowScrollGesture.Action.DOWN -> MotionEvent.ACTION_DOWN
                        AppWindowScrollGesture.Action.MOVE -> MotionEvent.ACTION_MOVE
                        AppWindowScrollGesture.Action.UP -> MotionEvent.ACTION_UP
                        AppWindowScrollGesture.Action.CANCEL -> MotionEvent.ACTION_CANCEL
                    }
                    val event = MotionEvent.obtain(sample.downTime, sample.eventTime, action, x,
                        (y - delta * sample.progress).coerceIn(0f, s.height - 1f), 0)
                        .apply { source = InputDevice.SOURCE_TOUCHSCREEN }
                    injectMotion(s, MotionSample(epoch, event))
                }
            } finally {
                ui.post {
                    if (s.scrollEpoch == scrollEpoch) {
                        s.scrollPending = false
                        val queued = s.scrollAccumulator.take()
                        val queuedX = s.pendingScrollX; val queuedY = s.pendingScrollY
                        if (queued != 0f && !s.closed && s.started && !s.starting && s.inputEpoch == epoch) {
                            sendScroll(s, queuedX, queuedY, queued)
                        }
                    }
                }
            }
        }) { s.scrollPending = false; s.scrollAccumulator.clear(); fail(s, "window_input_busy") }
    }

    private fun injectMotion(s: Session, sample: MotionSample) {
        try {
            if (!s.closed && s.started && sample.epoch == s.inputEpoch) {
                AppWindowService.call(bundle("motion", s).apply { putParcelable("event", sample.event) })
            }
        } catch (e: Exception) { ui.post { if (!s.closed) fail(s, e) } }
        finally { sample.event.recycle() }
    }

    private fun key(s: Session, code: Int) {
        require(code in 1..KeyEvent.getMaxKeyCode()) { "invalid_key" }
        if (s.starting) return
        val now = SystemClock.uptimeMillis()
        sendKey(s, KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        sendKey(s, KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
    }
    private fun sendKey(s: Session, event: KeyEvent) {
        require(s.started) { "window_not_ready" }
        if (s.starting && event.action != KeyEvent.ACTION_UP) return
        if (!inputQueue.offerOrdered {
            try { if (!s.closed) AppWindowService.call(bundle("key", s).apply { putParcelable("event", event) }) }
            catch (e: Exception) { ui.post { if (!s.closed) fail(s, e) } }
        }) fail(s, "window_input_busy")
    }

    fun setInputSession(sessionId: String?) {
        val next = sessionId?.takeIf { sessions[it]?.let { s -> !s.closed } == true }
        if (next == inputSession) return
        cancelGlobalKeys(); hideSystemKeyboard(); inputSession = next
    }
    private fun inputTarget(): Session? = sessions[inputSession]?.takeIf {
        !destroyed && !paused && !it.closed && it.started && !it.starting && it.taskVerified && it.shown && it.error.isEmpty()
    }
    fun hasInputSession(): Boolean = inputSession != null && sessions[inputSession]?.closed == false
    fun dispatchGlobalKey(event: KeyEvent): Boolean {
        val id = KeyId(event.keyCode, event.deviceId, event.scanCode)
        if (event.action == KeyEvent.ACTION_UP) {
            val held = globalKeys.remove(id)
            if (held != null) { if (!held.first.closed) sendKey(held.first, KeyEvent(event)); return true }
        }
        val s = inputTarget() ?: return false
        if (event.action != KeyEvent.ACTION_UP && event.action != KeyEvent.ACTION_DOWN) return false
        if (event.action == KeyEvent.ACTION_DOWN) globalKeys[id] = s to KeyEvent(event)
        sendKey(s, KeyEvent(event)); return true
    }
    private fun cancelSessionKeys(s: Session) {
        val held = globalKeys.entries.filter { it.value.first === s }.map { it.key to it.value.second }
        for ((id, event) in held) {
            globalKeys.remove(id)
            if (!s.closed && s.started) sendKey(s, KeyEvent.changeAction(event, KeyEvent.ACTION_UP))
        }
    }
    fun cancelGlobalKeys() {
        for ((s, held) in globalKeys.values.toList()) if (!s.closed && s.started) {
            sendKey(s, KeyEvent.changeAction(held, KeyEvent.ACTION_UP))
        }
        globalKeys.clear()
    }
    fun commitGlobalText(text: String): Boolean = inputTarget()?.let { commitTextTo(it, text) } ?: false
    private fun commitTextTo(s: Session, text: String): Boolean {
        if (s.closed || !s.started || s.starting || !s.taskVerified || !s.shown || text.length > 4096) return false
        if (text.isEmpty()) return true
        val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray())
        if (events != null && events.size <= 64) events.forEach { sendKey(s, it) }
        else {
            // Unicode composition uses the normal Android paste action on the selected display.
            // It does not install or silently switch the user's input method.
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("WinDroid", text))
            val now = SystemClock.uptimeMillis()
            sendKey(s, KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, 0, KeyEvent.META_CTRL_ON))
            sendKey(s, KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_V, 0, KeyEvent.META_CTRL_ON))
            sendKey(s, KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_V, 0, KeyEvent.META_CTRL_ON))
            sendKey(s, KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0))
        }
        return true
    }
    fun showSystemKeyboard(): Boolean {
        val s = inputTarget() ?: return false
        s.texture.requestFocus()
        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.restartInput(s.texture)
        s.texture.post { if (inputSession == s.id) imm.showSoftInput(s.texture, InputMethodManager.SHOW_IMPLICIT) }
        return true
    }
    fun hideSystemKeyboard() {
        val s = sessions[inputSession] ?: return
        (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(s.texture.windowToken, 0)
    }

    private fun detach(s: Session) {
        if (inputSession == s.id) setInputSession(null)
        s.closed = true; s.starting = false; s.inputEpoch++; s.generation++; clearMotion(s); sessions.remove(s.id)
        s.host.setPage(null); root.removeView(s.host)
        val surface = s.surface; s.surface = null
        try { worker.execute { try { if (AppWindowService.ready()) AppWindowService.call(bundle("close", s)) } catch (_: Exception) {} finally { surface?.release() } } }
        catch (_: java.util.concurrent.RejectedExecutionException) { surface?.release() }
    }
    fun destroySession() { sessions.values.toList().forEach(::detach) }
    fun onPause() {
        cancelGlobalKeys(); hideSystemKeyboard(); paused = true
        sessions.values.forEach { s -> s.touch.clear(); cancelMotion(s); s.host.setPaused(true) }
    }
    fun onResume() { paused = false; sessions.values.forEach { if (it.error.isEmpty()) it.host.setPaused(it.starting) } }
    fun destroy() {
        destroyed = true; ui.removeCallbacksAndMessages(null); AppWindowService.onDeath = null
        destroySession(); inputWorker.shutdown()
        // SurfaceTexture destruction may arrive after View removal. The management executor keeps
        // accepting those ordered cleanup operations, and its idle thread expires in five seconds.
    }
    private fun execute(s: Session, block: () -> Unit) {
        try { worker.execute { try { block() } catch (e: Exception) { ui.post { if (!s.closed) { s.starting = false; fail(s, e) } } } } }
        catch (_: java.util.concurrent.RejectedExecutionException) { s.starting = false; fail(s, "window_busy") }
    }
    private fun fail(s: Session, error: Exception) {
        s.detail = (error as? AppWindowFailure)?.detail.orEmpty()
        fail(s, error.message ?: "window_operation_failed")
    }
    private fun fail(s: Session, code: String) {
        s.error = code.take(200); s.status = "error"; s.starting = false; s.inputEpoch++
        s.touch.clear(); cancelMotion(s)
        s.host.setPaused(true); emit(s, "state")
    }
    private fun emit(s: Session, event: String) {
        if (!destroyed && !s.closed) sendEvent(JSONObject().put("event", event).put("sessionId", s.id).put("state", state(s)))
    }
    private fun state(s: Session) = JSONObject().put("sessionId", s.id).put("packageName", s.packageName)
        .put("status", s.status).put("error", s.error).put("detail", s.detail).put("displayId", s.displayId).put("taskId", s.taskId)
        .put("width", s.width).put("height", s.height).put("taskVerified", s.taskVerified).put("firstFrame", s.firstFrame)
        .put("rotating", s.starting && s.started)
    private fun bundle(action: String, s: Session) = Bundle().apply { putString("action", action); putString("id", s.id) }
    private fun respond(reply: JavaScriptReplyProxy, requestId: String, type: String, data: JSONObject? = null, error: String? = null) {
        if (requestId.isEmpty()) return
        runCatching { reply.postMessage(JSONObject().put("type", type).put("requestId", requestId).put("ok", error == null)
            .apply { if (error != null) put("error", error) else put("data", data) }.toString()) }
    }
    private fun number(m: JSONObject, key: String): Double {
        val value = (m.opt(key) as? Number)?.toDouble() ?: throw IllegalArgumentException("invalid_layout")
        require(value.isFinite()) { "invalid_layout" }; return value
    }
    private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"
}
