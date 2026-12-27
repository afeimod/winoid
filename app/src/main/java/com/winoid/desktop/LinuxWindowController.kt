package com.winoid.desktop

import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.webkit.JavaScriptReplyProxy
import com.winoid.desktop.apps.terminal.*
import com.winoid.desktop.apps.terminal.termux.TermuxBootstrapInstaller
import com.winoid.desktop.apps.x11.WinoidX11Content
import com.winoid.desktop.apps.x11.X11Startup
import com.winoid.desktop.apps.x11.X11WindowController
import com.winoid.desktop.apps.x11.integration.X11Integration
import org.json.JSONObject
import java.util.UUID

/** Trusted main-frame geometry hosts the real PTY and X11 views inside XP window chrome. */
internal class LinuxWindowController(
    private val activity: MainActivity,
    private val root: FrameLayout,
    private val desktop: View,
    private val sendEvent: (JSONObject) -> Unit
) {
    private inner class Session(val kind: String, val english: Boolean) {
        val id = UUID.randomUUID().toString()
        val host = RemoteOverlayHost(activity) { emit(this, "focus") }
        var view: ComposeView? = null
        var settings by mutableStateOf(false)
        var seq = -1L
        var factor = 1f
        var offsetX = 0f
        var offsetY = 0f
        var slot = RectF()
        var active = false
        var visible = false
        var lastLayout = 0L
        var fullscreen = false
        var lastState = ""
        val pointer = MusicPointerStream()
        var pointerTargetsRenderer = false
        val heldKeys = linkedMapOf<Int, KeyEvent>()
        init {
            host.setDirectTouchEnabled(true)
            root.addView(host, FrameLayout.LayoutParams(-1, -1))
            view = ComposeView(activity).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
                setContent {
                    CompositionLocalProvider(LocalLinuxEnglish provides english) { DesktopAppearance {
                        MaterialTheme {
                            Box(Modifier.fillMaxSize()) {
                                if (settings && kind == "terminal") TerminalSettingsScreen(onBack = { settings = false })
                                else if (kind == "terminal") TerminalScreen(onBack = { emit(this@Session, "close") })
                                else WinoidX11Content(onClose = { emit(this@Session, "close") }, onFullscreen = {
                                    fullscreen = it
                                    emit(this@Session, "fullscreen", JSONObject().put("enabled", it))
                                })
                            }
                        }
                    } }
                }
            }
            // Composition starts only once the desktop has supplied real content bounds.
        }
    }
    private val sessions = linkedMapOf<String, Session>()
    private var inputSession: String? = null
    private var paused = false
    private var destroyed = false
    private val ui = Handler(Looper.getMainLooper())
    private val lease = object : Runnable {
        override fun run() {
            if (destroyed) return
            sessions.values.forEach {
                if (it.visible && SystemClock.uptimeMillis() - it.lastLayout > 5000) invalidate(it)
                val next = state(it).toString()
                if (next != it.lastState) { it.lastState = next; emit(it, "state") }
            }
            ui.postDelayed(this, 1000)
        }
    }
    init {
        TerminalHost.initialize(activity.applicationContext)
        TerminalHost.onDesktopCommand = { command, args -> ui.post {
            sendEvent(JSONObject().put("event", "command").put("command", command).put("args", args))
        } }
        X11Integration.initialize(activity.applicationContext)
        X11Integration.onOpenWindow = { ui.post { sendEvent(JSONObject().put("kind", "x11").put("event", "open")) } }
        X11Integration.onFullscreenChanged = { enabled -> sessions.values.firstOrNull { it.kind == "x11" }?.let {
            it.fullscreen = enabled; emit(it, "fullscreen", JSONObject().put("enabled", enabled))
        } }
        val listener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (l != ol || t != ot || r != or || b != ob) sessions.values.forEach(::invalidate)
        }
        root.addOnLayoutChangeListener(listener)
        desktop.addOnLayoutChangeListener(listener)
        ui.post(lease)
    }

    fun handle(type: String, m: JSONObject, requestId: String, reply: JavaScriptReplyProxy): Boolean {
        if (type !in setOf("linux", "linuxLayout", "linuxInput")) return false
        try {
            val data: JSONObject
            if (type == "linux" && m.optString("action") == "attach") {
                val kind = m.optString("kind")
                require(kind in setOf("terminal", "x11")) { "invalid_kind" }
                sessions.values.filter { it.kind == kind }.toList().forEach { detach(it, closeSession = false) }
                val s = Session(kind, m.optString("language") == "en").also { sessions[it.id] = it }
                data = state(s)
            } else {
                val s = sessions[m.optString("sessionId")] ?: error("stale_session")
                require(m.optString("kind", s.kind) == s.kind) { "stale_session" }
                when (type) {
                    "linuxLayout" -> layout(s, m)
                    "linuxInput" -> input(s, m)
                    else -> action(s, m)
                }
                data = state(s)
            }
            respond(reply, requestId, type, data, null)
        } catch (e: Exception) { respond(reply, requestId, type, null, e.message ?: "linux_failed") }
        return true
    }
    private fun action(s: Session, m: JSONObject) {
        val action = m.optString("action")
        when (action) {
            "detach" -> { detach(s); return }
            "state" -> Unit
            "fullscreen" -> {
                s.fullscreen = m.optBoolean("enabled")
                if (s.kind == "x11") X11Integration.setFullscreen(s.fullscreen)
                emit(s, "fullscreen", JSONObject().put("enabled", s.fullscreen))
            }
            "settings", "requestSettings" -> if (s.kind == "terminal") s.settings = true else X11Integration.requestSettings()
            "keyboard" -> { if (s.id == inputSession) showSystemKeyboard() }
            "focusInput" -> s.view?.requestFocus()
            else -> if (s.kind == "terminal") {
                val mapped = when (action) { "recreate" -> "newSession"; "keyboard" -> "toggleKeyboard"; else -> action }
                require(TerminalQuickBus.dispatch(mapped)) { "terminal_not_ready" }
            } else when (action) {
                "startX11" -> X11Startup.start(activity)
                "copy" -> X11Integration.copy()
                "paste" -> X11Integration.paste()
                "rotate" -> X11Integration.rotate()
                "recreate" -> X11Integration.openWindow()
                else -> error("unsupported_action")
            }
        }
    }
    private fun layout(s: Session, m: JSONObject) {
        val seq = number(m, "seq")
        require(seq in 0.0..9007199254740991.0 && seq % 1 == 0.0 && seq.toLong() > s.seq) { "invalid_layout" }
        val vp = m.getJSONObject("viewport")
        val w = number(vp, "width"); val h = number(vp, "height")
        require(w in 1.0..100000.0 && h in 1.0..100000.0 && desktop.width > 0 && s.host.width > 0) { "invalid_layout" }
        s.factor = desktop.width / w.toFloat()
        val dl = IntArray(2); val hl = IntArray(2)
        desktop.getLocationInWindow(dl); s.host.getLocationInWindow(hl)
        s.offsetX = (dl[0] - hl[0]).toFloat(); s.offsetY = (dl[1] - hl[1]).toFloat()
        fun rect(o: JSONObject): RectF {
            val x = number(o, "x"); val y = number(o, "y"); val rw = number(o, "width"); val rh = number(o, "height")
            require(x in -w..w*2 && y in -h..h*2 && rw in 0.0..w*2 && rh in 0.0..h*2) { "invalid_layout" }
            return RectF((x*s.factor+s.offsetX).toFloat(), (y*s.factor+s.offsetY).toFloat(), ((x+rw)*s.factor+s.offsetX).toFloat(), ((y+rh)*s.factor+s.offsetY).toFloat())
        }
        fun rects(key: String): List<RectF> = m.optJSONArray(key)?.let { a ->
            require(a.length() <= 64) { "invalid_layout" }; (0 until a.length()).map { rect(a.getJSONObject(it)) }
        } ?: emptyList()
        val slot = rect(m.getJSONObject("rect")); val clip = RectF(slot)
        if (!clip.intersect(s.offsetX, s.offsetY, s.offsetX + desktop.width, s.offsetY + desktop.height)) clip.setEmpty()
        val visible = m.optBoolean("visible") && !clip.isEmpty
        if (s.slot != slot || !visible || !m.optBoolean("active")) releaseInput(s)
        s.slot = slot; s.active = visible && m.optBoolean("active"); s.visible = visible
        s.seq = seq.toLong(); s.lastLayout = SystemClock.uptimeMillis()
        val cursor = m.optJSONObject("cursor") ?: JSONObject()
        s.host.applyLayout(slot, clip, rects("occluders"), visible, m.optBoolean("trackpad"),
            (cursor.optDouble("x", 0.0)*s.factor+s.offsetX).toFloat(), (cursor.optDouble("y", 0.0)*s.factor+s.offsetY).toFloat(),
            theme = cursor.optString("theme", "xp"), kind = cursor.optString("kind", "default"), showCursor = cursor.optBoolean("visible", true),
            hotspotX = cursor.optDouble("hotspotX", 0.0).toFloat() * s.factor,
            hotspotY = cursor.optDouble("hotspotY", 0.0).toFloat() * s.factor,
            scale = cursor.optDouble("scale", 1.0).toFloat(),
            width = cursor.optDouble("width", 24.0).toFloat() * s.factor,
            height = cursor.optDouble("height", 24.0).toFloat() * s.factor,
            inputHoles = rects("inputHoles"), pulse = cursor.optBoolean("pulse"))
        s.host.setPaused(paused)
        if (visible && s.view?.parent == null) s.host.setPage(s.view)
        if (s.active) inputSession = s.id
    }
    private fun input(s: Session, m: JSONObject) {
        val action = m.optString("action")
        if (action == "focus") { emit(s, "focus"); return }
        val id = m.optInt("pointerId", 0)
        if (action == "cancel") { releaseInput(s); return }
        if (action == "key") { dispatchDomKey(s, m); return }
        val x = (number(m, "x")*s.factor+s.offsetX).toFloat()
        val y = (number(m, "y")*s.factor+s.offsetY).toFloat()
        val owned = s.pointer.owns(id)
        if (action == "up" && !owned) return
        if (action != "up" && action != "move") require(!paused && s.visible && s.host.accepts(x,y)) { "input_outside_viewport" }
        if (action == "move" && !owned && !s.host.accepts(x,y)) return
        emit(s, "focus")
        val p = s.host.pagePoint(x,y)
        // Keep a press on its original target across a connection change.
        val renderer = s.kind == "x11" && X11Integration.connected
        if (owned && (action == "move" || action == "up") && renderer != s.pointerTargetsRenderer) {
            releaseInput(s)
            return
        }
        if (action == "down" || action == "click" || action == "context") {
            if (s.pointer.current != null) releaseInput(s)
            s.pointerTargetsRenderer = renderer
        }
        if (renderer) {
            if (action == "down") s.pointer.begin(id,SystemClock.uptimeMillis(),m.optInt("button",0),p.first,p.second)
            if (owned && action == "move") s.pointer.current?.let { it.x = p.first; it.y = p.second }
            val sent = X11Integration.sendPointer(action,p.first/s.slot.width().coerceAtLeast(1f),p.second/s.slot.height().coerceAtLeast(1f),m.optInt("button",0),m.optDouble("deltaY",0.0).toFloat())
            if (sent && (action == "click" || action == "context")) s.host.pulseAt(x, y)
            if (action == "up") s.pointer.finish(id) { }
            return
        }
        val view = s.view ?: return
        fun dispatch(a: Int, press: MusicPointerStream.Press): Boolean {
            val ev = MotionEvent.obtain(press.downTime,SystemClock.uptimeMillis(),a,press.x,press.y,0)
            ev.source = InputDevice.SOURCE_TOUCHSCREEN
            return try { view.dispatchTouchEvent(ev) } finally { ev.recycle() }
        }
        when (action) {
            "down" -> { val press=s.pointer.begin(id,SystemClock.uptimeMillis(),1,p.first,p.second); dispatch(MotionEvent.ACTION_DOWN,press) }
            "move" -> s.pointer.current?.let { it.x=p.first;it.y=p.second;dispatch(MotionEvent.ACTION_MOVE,it) }
            "up" -> s.pointer.finish(id) { it.x=p.first;it.y=p.second;dispatch(MotionEvent.ACTION_UP,it) }
            "click", "context" -> {
                val press = s.pointer.begin(id, SystemClock.uptimeMillis(), 1, p.first, p.second)
                val accepted = dispatch(MotionEvent.ACTION_DOWN, press)
                s.pointer.finish(id) {
                    if (dispatch(MotionEvent.ACTION_UP, it) && accepted) s.host.pulseAt(x, y)
                }
            }
            "scroll" -> { val target = focusedLeaf(view); target?.scrollBy(0,m.optDouble("deltaY",0.0).toInt()) }
            else -> error("unsupported_action")
        }
    }
    private fun dispatchDomKey(s: Session, m: JSONObject) {
        require(!paused && s.visible && s.active) { "input_unavailable" }
        val key = m.optString("key")
        val code = m.optString("code")
        val named = mapOf("Enter" to KeyEvent.KEYCODE_ENTER, "Backspace" to KeyEvent.KEYCODE_DEL,
            "Delete" to KeyEvent.KEYCODE_FORWARD_DEL, "Tab" to KeyEvent.KEYCODE_TAB,
            "Escape" to KeyEvent.KEYCODE_ESCAPE, "ArrowLeft" to KeyEvent.KEYCODE_DPAD_LEFT,
            "ArrowRight" to KeyEvent.KEYCODE_DPAD_RIGHT, "ArrowUp" to KeyEvent.KEYCODE_DPAD_UP,
            "ArrowDown" to KeyEvent.KEYCODE_DPAD_DOWN, "Home" to KeyEvent.KEYCODE_MOVE_HOME,
            "End" to KeyEvent.KEYCODE_MOVE_END, "PageUp" to KeyEvent.KEYCODE_PAGE_UP,
            "PageDown" to KeyEvent.KEYCODE_PAGE_DOWN, "Control" to KeyEvent.KEYCODE_CTRL_LEFT,
            "Alt" to KeyEvent.KEYCODE_ALT_LEFT, "Shift" to KeyEvent.KEYCODE_SHIFT_LEFT,
            "Meta" to KeyEvent.KEYCODE_META_LEFT, " " to KeyEvent.KEYCODE_SPACE)
        val keyCode = named[key] ?: when {
            code.matches(Regex("Key[A-Z]")) -> KeyEvent.KEYCODE_A + code.last().code - 'A'.code
            code.matches(Regex("Digit[0-9]")) -> KeyEvent.KEYCODE_0 + code.last().code - '0'.code
            code.matches(Regex("F([1-9]|1[0-2])")) -> KeyEvent.KEYCODE_F1 + code.drop(1).toInt() - 1
            else -> KeyEvent.KEYCODE_UNKNOWN
        }
        val down = m.optString("eventType") == "down"
        if (keyCode == KeyEvent.KEYCODE_UNKNOWN) {
            if (down && key.codePointCount(0, key.length) == 1 && !m.optBoolean("ctrlKey") && !m.optBoolean("altKey")) {
                if (s.kind == "x11") X11Integration.sendText(key)
                else focusedLeaf(s.view)?.onCreateInputConnection(android.view.inputmethod.EditorInfo())?.commitText(key, 1)
            }
            return
        }
        var meta = 0
        if (m.optBoolean("ctrlKey")) meta = meta or KeyEvent.META_CTRL_ON
        if (m.optBoolean("altKey")) meta = meta or KeyEvent.META_ALT_ON
        if (m.optBoolean("shiftKey")) meta = meta or KeyEvent.META_SHIFT_ON
        if (m.optBoolean("metaKey")) meta = meta or KeyEvent.META_META_ON
        val now = SystemClock.uptimeMillis()
        val event = KeyEvent(now, now, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, keyCode, if (m.optBoolean("repeat")) 1 else 0, meta)
        if (down) s.heldKeys[keyCode] = event else s.heldKeys.remove(keyCode)
        if (s.kind == "x11") X11Integration.sendKey(event) else s.view?.dispatchKeyEvent(event)
    }
    private fun focusedLeaf(view: View?): View? = view?.findFocus() ?: view
    fun setInputSession(id: String?) {
        val next = id?.takeIf { sessions[it]?.active == true && !paused }
        if (next != inputSession) sessions[inputSession]?.let(::releaseInput)
        inputSession = next
    }
    fun hasInputSession() = sessions[inputSession]?.let { it.active && it.visible && !paused } == true
    fun dispatchGlobalKey(event: KeyEvent): Boolean {
        val s=sessions[inputSession] ?: return false
        if (!s.active || paused) return false
        if (event.action == KeyEvent.ACTION_DOWN) s.heldKeys[event.keyCode]=KeyEvent(event) else s.heldKeys.remove(event.keyCode)
        return if (s.kind=="x11") X11Integration.sendKey(event) else s.view?.dispatchKeyEvent(event) ?: false
    }
    fun commitGlobalText(text: String): Boolean {
        val s=sessions[inputSession] ?: return false
        if (!s.active || paused) return false
        if (s.kind=="x11") return X11Integration.sendText(text)
        val view=focusedLeaf(s.view) ?: return false
        val connection=view.onCreateInputConnection(android.view.inputmethod.EditorInfo()) ?: return false
        return connection.commitText(text,1)
    }
    fun showSystemKeyboard() {
        val s=sessions[inputSession] ?: return
        activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        if (s.kind=="x11") X11Integration.toggleKeyboard()
        else TerminalQuickBus.toggleKeyboard?.invoke()
    }
    fun hideSystemKeyboard() { (activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(root.windowToken,0) }
    private fun releaseInput(s: Session) {
        s.pointer.current?.let { press ->
            s.pointer.finish(press.id) {
                if (s.pointerTargetsRenderer) {
                    X11Integration.sendPointer("cancel", press.x / s.slot.width().coerceAtLeast(1f),
                        press.y / s.slot.height().coerceAtLeast(1f))
                } else {
                    val ev = MotionEvent.obtain(press.downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, press.x, press.y, 0)
                    ev.source = InputDevice.SOURCE_TOUCHSCREEN
                    try { s.view?.dispatchTouchEvent(ev) } finally { ev.recycle() }
                }
            }
        }
        if (s.kind=="x11") {
            s.heldKeys.values.toList().forEach { X11Integration.sendKey(KeyEvent.changeAction(it, KeyEvent.ACTION_UP)) }
        } else {
            s.heldKeys.values.toList().forEach { s.view?.dispatchKeyEvent(KeyEvent.changeAction(it,KeyEvent.ACTION_UP)) }
        }
        s.heldKeys.clear()
    }
    private fun invalidate(s: Session) { releaseInput(s);s.active=false;s.host.invalidateLayout() }
    private fun detach(s: Session, closeSession: Boolean = true) {
        releaseInput(s); if(inputSession==s.id) inputSession=null
        s.host.setPage(null);s.view?.disposeComposition();s.view=null;root.removeView(s.host);sessions.remove(s.id)
        if (s.kind == "x11" && closeSession) {
            X11Startup.reset()
            X11Integration.closeWindow()
        }
    }
    fun destroySession() { sessions.values.toList().forEach { detach(it, closeSession = false) } }
    fun onPause() { paused=true;sessions.values.forEach { releaseInput(it);it.host.setPaused(true) } }
    fun onResume() { paused=false;sessions.values.forEach { it.host.setPaused(false) } }
    fun onWindowFocusChanged(focus: Boolean) { if(!focus) sessions.values.forEach(::releaseInput) }
    fun destroy() { destroyed=true;ui.removeCallbacks(lease);destroySession();TerminalHost.onDesktopCommand=null;X11Integration.onOpenWindow=null;X11Integration.onFullscreenChanged=null }
    private fun state(s: Session): JSONObject {
        var status = "starting"
        var message = ""
        val result = JSONObject()
        if (s.kind == "x11") {
            status = when {
                X11Integration.connected -> "ready"
                X11Startup.failure != null -> "error"
                X11Startup.busy -> X11Startup.phase.status
                X11WindowController.isSessionAlive() -> "connecting"
                else -> "disconnected"
            }
            result.put("canReconnect", status == "connecting" && !X11Startup.busy)
            if (status == "error") message = X11Startup.failure?.message(s.english).orEmpty()
            if (status == "preparing") {
                (TermuxBootstrapInstaller.state.value as? TermuxBootstrapInstaller.InstallState.Installing)?.let {
                    result.put("progress", it.progress.toDouble())
                    if (!s.english) message = it.message
                }
            }
        } else {
            result.put("symbols", TerminalQuickBus.symbolLayerActive)
            when (val install = TermuxBootstrapInstaller.state.value) {
                is TermuxBootstrapInstaller.InstallState.Failed -> { status = "error"; message = install.message }
                is TermuxBootstrapInstaller.InstallState.Installing -> {
                    status = "installing"
                    if (!s.english) message = install.message
                    result.put("progress", install.progress.toDouble())
                }
                else -> status = if (TermuxTerminalHolder.hasLiveSession()) "ready" else if (TermuxTerminalHolder.sessionFinished) "stopped" else "starting"
            }
        }
        return result.put("kind", s.kind).put("sessionId", s.id).put("status", status).put("ready", status == "ready").put("message", message).put("fullscreen", s.fullscreen)
    }
    private fun emit(s:Session,event:String,extra:JSONObject?=null) { sendEvent(JSONObject().put("kind",s.kind).put("sessionId",s.id).put("event",event).put("state",state(s)).apply { extra?.keys()?.forEach { put(it,extra.get(it)) } }) }
    private fun number(m:JSONObject,key:String)=m.optDouble(key,Double.NaN).also { require(it.isFinite()) { "invalid_layout" } }
    private fun respond(reply:JavaScriptReplyProxy,id:String,type:String,data:JSONObject?,error:String?) { runCatching { reply.postMessage(JSONObject().put("requestId",id).put("type",type).put("ok",error==null).apply { if(data!=null)put("data",data);if(error!=null)put("error",error) }.toString()) } }
}
