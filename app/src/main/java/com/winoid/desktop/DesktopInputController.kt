package com.winoid.desktop

import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.ClipboardManager
import com.linbox.LinBoxApp
import com.linbox.core.input.DesktopInputHitRegions
import com.linbox.core.input.KeyboardTarget
import com.linbox.core.input.MouseController
import com.linbox.core.input.TrackpadRouter
import com.linbox.core.input.VirtualKeyboardController
import com.linbox.core.input.gamepad.GamepadController
import com.linbox.core.input.gamepad.GamepadFloatingBall
import com.linbox.core.input.gamepad.GamepadOverlay
import com.linbox.core.input.gamepad.GamepadSettingsWindow
import com.linbox.core.theme.LinBoxMaterialTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** One Activity-owned input surface, independent of browser session/visibility. */
internal class DesktopInputController(
    private val activity: MainActivity,
    private val root: DesktopInputRootLayout,
    private val desktop: WebView,
    private val browser: ReferenceBrowserController,
    private val appWindows: NativeAppWindowController,
    private val linuxWindows: LinuxWindowController,
    private val trustedDesktop: () -> Boolean
) : GamepadController.InputRouter {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var domPointerDown = 0L
    private var domPointerGestureId: Long? = null
    private var domPointerMoved = false
    private val trackpadGestures = TrackpadGestureSession()
    private var domPointerX = 0f
    private var domPointerY = 0f
    private var browserTarget = false
    private var apeTarget = ""
    private val apeKeyRoutes = mutableMapOf<BrowserKeyId, String>()
    private var appWindowSession: String? = null
    private data class BrowserKeyId(val keyCode: Int, val deviceId: Int, val scanCode: Int)
    private val browserKeyRoutes = mutableSetOf<BrowserKeyId>()
    private val appWindowKeyRoutes = mutableMapOf<BrowserKeyId, String>()
    private var viewportWidth = 0f
    private var viewportHeight = 0f
    private var paused = false
    private var settingsInitialized by mutableStateOf(false)
    private var lastJsMode: String? = null
    private var lastJsCursor: Boolean? = null
    private val host = InputComposeHost(activity)
    private val keyboard = object : KeyboardTarget(false) {
        override fun sendKey(keyCode: Int, metaState: Int): Boolean {
            val now = SystemClock.uptimeMillis()
            key(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, metaState))
            key(KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, keyCode, 0, metaState))
            return true
        }
        override fun insertText(text: String) {
            if (paused || !trustedDesktop()) return
            if (linuxWindows.hasInputSession()) { linuxWindows.commitGlobalText(text); return }
            if (appWindowSession != null) {
                appWindows.commitGlobalText(text)
                return
            }
            if (browserTarget && browser.commitGlobalText(text)) return
            emit(JSONObject().put("action", "text").put("text", text))
        }
        override fun backspace(): Boolean = sendKey(KeyEvent.KEYCODE_DEL, 0)
        override fun deleteForward(): Boolean = sendKey(KeyEvent.KEYCODE_FORWARD_DEL, 0)
        override fun moveCursor(delta: Int): Boolean = sendKey(if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT, 0)
        override fun toStart(): Boolean = sendKey(KeyEvent.KEYCODE_MOVE_HOME, 0)
        override fun toEnd(): Boolean = sendKey(KeyEvent.KEYCODE_MOVE_END, 0)
        override fun selectAll(): Boolean = sendKey(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON)
        override fun copy(clipboard: ClipboardManager): Boolean = sendKey(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON)
        override fun cut(clipboard: ClipboardManager): Boolean = sendKey(KeyEvent.KEYCODE_X, KeyEvent.META_CTRL_ON)
        override fun paste(clipboard: ClipboardManager) { clipboard.getText()?.text?.let(::insertText) }
    }

    init {
        activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        VirtualKeyboardController.onSystemImeRequest = { enabled ->
            if (enabled) activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            else activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        }
        if (TrackpadRouter.enabled) TrackpadRouter.onDisabled()
        TrackpadRouter.enabled = false
        host.addView(ComposeView(activity).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                DesktopAppearance {
                    com.linbox.core.theme.XPTheme {
                        com.linbox.core.theme.XPOverlayHost(registerInputHitRegions = true) {
                            Box(Modifier.fillMaxSize()) {
                                GamepadOverlay()
                                GamepadSettingsWindow()
                                GamepadFloatingBall()
                            }
                        }
                    }
                }
            }
        }, FrameLayout.LayoutParams(-1, -1))
        root.addView(host, FrameLayout.LayoutParams(-1, -1))
        root.inputHost = host
        root.onTrackpadTouches = ::dispatchTrackpadTouches
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            MouseController.setBounds(root.width.toFloat(), root.height.toFloat())
            MouseController.initialize(root.width / 2f, root.height / 2f)
        }
        GamepadController.inputRouter = this
        VirtualKeyboardController.setFallbackTarget(
            keyboard,
            showSystemIme = {
                if (linuxWindows.hasInputSession()) linuxWindows.showSystemKeyboard()
                else if (appWindowSession != null) appWindows.showSystemKeyboard()
                else if (browserTarget) browser.showSystemKeyboard()
                else {
                    desktop.requestFocus()
                    if (desktop is com.linbox.apps.browser.ExposedWebView) desktop.showSystemKeyboard()
                    else {
                        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                        imm.showSoftInput(desktop, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                    }
                }
            },
            hideSystemIme = {
                if (linuxWindows.hasInputSession()) linuxWindows.hideSystemKeyboard()
                else if (appWindowSession != null) appWindows.hideSystemKeyboard()
                else if (browserTarget) browser.hideSystemKeyboard()
                else {
                    if (desktop is com.linbox.apps.browser.ExposedWebView) desktop.hideSystemKeyboard()
                    else {
                        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                        imm.hideSoftInputFromWindow(desktop.windowToken, 0)
                    }
                }
            }
        )
        VirtualKeyboardController.onWinKey = { keyboard.sendKey(KeyEvent.KEYCODE_META_LEFT, 0) }
        scope.launch { GamepadController.ensureLoaded(LinBoxApp.get().settingsStore.gamepadConfig.first()) }
    }

    fun focusBrowser() = setTarget(true)
    fun focusDesktop() = setTarget(false)

    private fun setTarget(wantsBrowser: Boolean, wantsAppSession: String? = null) {
        val nextAppSession = wantsAppSession?.takeIf { !wantsBrowser && it.isNotBlank() }
        val next = nextAppSession == null && wantsBrowser && browser.isInputAvailable()
        if (next == browserTarget && nextAppSession == appWindowSession) return
        GamepadController.releaseAllKeys()
        if (browserTarget && !next) browser.cancelGlobalKeys()
        if (appWindowSession != nextAppSession) appWindows.cancelGlobalKeys()
        if (browserTarget || appWindowSession != null) VirtualKeyboardController.hide()
        if (!next) VirtualKeyboardController.clearFocusedTarget()
        browserTarget = next
        appWindowSession = nextAppSession
        appWindows.setInputSession(if (paused) null else nextAppSession)
    }

    /** Called only by the main-frame, origin-restricted desktop bridge. */
    fun handle(message: JSONObject): JSONObject {
        when (message.optString("action")) {
            "domPointer" -> dispatchDesktopPointer(message)
            "state" -> {
                val mode = message.optString("mouseControlMode").takeIf { it == "touch" || it == "trackpad" }
                val cursorEnabled = if (message.has("mouseCursorEnabled") && message.opt("mouseCursorEnabled") is Boolean) message.optBoolean("mouseCursorEnabled") else null
                val modeChanged = mode != null && mode != lastJsMode
                val cursorChanged = cursorEnabled != null && cursorEnabled != lastJsCursor
                if (mode != null) {
                    if (modeChanged) {
                        trackpadGestures.invalidate()
                        cancelDesktopPointer()
                    }
                    lastJsMode = mode
                    root.setTrackpadEnabled(mode == "trackpad")
                }
                if (cursorEnabled != null) lastJsCursor = cursorEnabled
                if (modeChanged || cursorChanged || !settingsInitialized) {
                    scope.launch {
                        val settings = LinBoxApp.get().settingsStore
                        if (modeChanged) settings.setMouseControlMode(mode!!)
                        if (cursorChanged) settings.setMouseCursorEnabled(cursorEnabled!!)
                        settingsInitialized = true
                    }
                }
                browser.setDesktopCursorEnabled(cursorEnabled ?: lastJsCursor ?: true)
                val viewport = message.optJSONObject("viewport")
                viewport?.optDouble("width")?.takeIf { it.isFinite() && it in 1.0..100000.0 }?.let { viewportWidth = it.toFloat() }
                viewport?.optDouble("height")?.takeIf { it.isFinite() && it in 1.0..100000.0 }?.let { viewportHeight = it.toFloat() }
                // Game contacts bypass trackpad tap/hold recognition inside the active frame only.
                root.gameTouch = message.optJSONObject("gameTouch")?.takeIf { viewportWidth > 0 && viewportHeight > 0 }?.let {
                    val start = desktopRootPoint(it.getDouble("left").toFloat(), it.getDouble("top").toFloat())
                    val end = desktopRootPoint(it.getDouble("right").toFloat(), it.getDouble("bottom").toFloat())
                    android.graphics.RectF(start.first, start.second, end.first, end.second)
                }
                val target = message.optString("target")
                val nextApe = if (target == "desktop") message.optString("apeTarget") else ""
                if (nextApe != apeTarget) {
                    GamepadController.releaseAllKeys()
                    apeTarget = nextApe
                }
                setTarget(target == "browser", message.optString("appSessionId").takeIf { target == "appWindow" })
                val linuxSessionId = message.optString("linuxSessionId").takeIf { target == "linux" }
                linuxWindows.setInputSession(linuxSessionId)
                if (linuxSessionId != null) host.bringToFront()
                val cursor = message.optJSONObject("cursor")
                if (cursor != null && viewportWidth > 0f && viewportHeight > 0f) {
                    val x = cursor.optDouble("x")
                    val y = cursor.optDouble("y")
                    if (x.isFinite() && y.isFinite()) {
                        val point = desktopRootPoint(x.toFloat(), y.toFloat())
                        MouseController.update(point.first, point.second)
                    }
                }
            }
            "toggleKeyboard" -> VirtualKeyboardController.toggle()
            "showKeyboard" -> VirtualKeyboardController.show()
            "hideKeyboard" -> VirtualKeyboardController.hide()
            "toggleGamepad" -> {
                GamepadController.releaseAllKeys()
                GamepadController.visible = !GamepadController.visible
                scope.launch {
                    val settings = LinBoxApp.get().settingsStore
                    settings.setGamepadEnabled(true)
                    settings.setGamepadConfig(GamepadController.toJson())
                }
            }
            else -> throw IllegalArgumentException("unsupported_action")
        }
        return JSONObject().put("keyboardVisible", VirtualKeyboardController.visible).put("gamepadVisible", GamepadController.visible)
    }

    /** Trusted DOM has one cursor; inject its actions through Chromium's native input
     * so range controls, selects, file activation and scrollbar defaults work. */
    private fun dispatchDesktopPointer(m: JSONObject) {
        require(trustedDesktop() && !paused) { "input_unavailable" }
        val type = m.optString("eventType")
        require(type in setOf("down", "move", "up", "cancel", "click")) { "invalid_input" }
        val gestureId = if (m.has("gestureId")) m.optLong("gestureId", -1L) else null
        // A tap's click is an atomic DOWN/UP and intentionally arrives after physical UP.
        // Only streaming trackpad events require a still-live physical contact group.
        if (gestureId != null) {
            if (type in setOf("down", "move") && !trackpadGestures.accepts(gestureId)) return
            if (type in setOf("up", "cancel") && gestureId != domPointerGestureId) return
        }
        val x = m.optDouble("x"); val y = m.optDouble("y")
        require(x.isFinite() && y.isFinite() && viewportWidth > 0f && viewportHeight > 0f) { "invalid_input" }
        domPointerX = (x * desktop.width / viewportWidth).toFloat().coerceIn(0f, (desktop.width - 1).coerceAtLeast(0).toFloat())
        domPointerY = (y * desktop.height / viewportHeight).toFloat().coerceIn(0f, (desktop.height - 1).coerceAtLeast(0).toFloat())
        var injected = true
        fun dispatch(action: Int, buttons: Int, time: Long) {
            if (injected) injected = WebViewMouseInput.dispatch(desktop, action, domPointerX, domPointerY, time, buttons)
        }
        when (type) {
            "click" -> {
                if (domPointerDown != 0L) {
                    dispatch(MotionEvent.ACTION_CANCEL, 0, domPointerDown)
                    domPointerDown = 0L
                    domPointerGestureId = null
                }
                val now = SystemClock.uptimeMillis()
                dispatch(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, now)
                dispatch(MotionEvent.ACTION_UP, 0, now)
            }
            "down" -> {
                if (domPointerDown != 0L) dispatch(MotionEvent.ACTION_CANCEL, 0, domPointerDown)
                domPointerDown = SystemClock.uptimeMillis()
                domPointerGestureId = gestureId
                domPointerMoved = false
                dispatch(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, domPointerDown)
            }
            "move" -> {
                dispatch(if (domPointerDown == 0L) MotionEvent.ACTION_HOVER_MOVE else MotionEvent.ACTION_MOVE,
                    if (domPointerDown == 0L) 0 else MotionEvent.BUTTON_PRIMARY, domPointerDown.takeIf { it != 0L } ?: SystemClock.uptimeMillis())
                if (injected && domPointerDown != 0L) domPointerMoved = true
            }
            else -> if (domPointerDown != 0L) {
                dispatch(if (type == "cancel") MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, 0, domPointerDown)
                domPointerDown = 0L
                domPointerGestureId = null
            }
        }
        if (!injected) {
            val held = domPointerDown != 0L
            domPointerDown = 0L
            domPointerGestureId = null
            val fallback = JSONObject().put("action", "pointer").put("type", type).put("fallback", true)
                .put("x", x).put("y", y).put("button", 0)
                .put("buttons", if (type == "down" || type == "move" && held) 1 else 0)
            // A failed click may already have activated. A failed trackpad stream
            // may already be physically over when this callback runs. Neither can
            // safely replay DOWN on a different route; the next gesture can retry.
            val replay = if (gestureId != null || type == "click") "" else "XP.desktopInput?.($fallback);"
            desktop.evaluateJavascript(
                "if(window.XP){XP.deviceInfo=XP.deviceInfo||{};XP.deviceInfo.trustedPointer=false;$replay}", null)
        }
    }

    override fun key(event: KeyEvent) {
        if (paused || !trustedDesktop()) return
        val keyId = BrowserKeyId(event.keyCode, event.deviceId, event.scanCode)
        if (event.action == KeyEvent.ACTION_UP) {
            apeKeyRoutes.remove(keyId)?.let { sendApeKey(event, it); return }
        }
        if (linuxWindows.hasInputSession()) { linuxWindows.dispatchGlobalKey(event); return }
        if (event.action == KeyEvent.ACTION_UP && keyId in browserKeyRoutes) {
            browserKeyRoutes.remove(keyId)
            browser.dispatchGlobalKey(event)
            return
        }
        if (event.action == KeyEvent.ACTION_UP) {
            val appRoute = appWindowKeyRoutes.remove(keyId)
            if (appRoute != null) {
                // A focus change has already released the original app's key.
                // Its late UP must never become input to the newly selected app.
                if (appRoute == appWindowSession) appWindows.dispatchGlobalKey(event)
                return
            }
        }
        val desktopMeta = event.keyCode == KeyEvent.KEYCODE_META_LEFT || event.keyCode == KeyEvent.KEYCODE_META_RIGHT
        if (!desktopMeta && event.action == KeyEvent.ACTION_DOWN) {
            val appSession = appWindowSession
            if (appSession != null) {
                if (appWindows.dispatchGlobalKey(event)) {
                    browserKeyRoutes.remove(keyId)
                    appWindowKeyRoutes[keyId] = appSession
                }
                return
            }
            if (browserTarget && browser.dispatchGlobalKey(event)) {
                appWindowKeyRoutes.remove(keyId)
                browserKeyRoutes.add(keyId)
                return
            }
        }
        // An opaque frame can lose Chromium focus after a taskbar or title-bar click.
        // Keep native editing in focused form controls and route each game key only once.
        if (!desktopMeta && apeTarget.isNotEmpty() && event.action == KeyEvent.ACTION_DOWN) {
            apeKeyRoutes[keyId] = apeTarget
            sendApeKey(event, apeTarget)
            return
        }
        // Real Chromium key events preserve editing, clipboard and game key semantics.
        // Win is interpreted by XP because Android otherwise treats it as an OS key.
        if (!desktopMeta) {
            desktop.dispatchKeyEvent(event)
        } else {
            emit(JSONObject().put("action", "key").put("type", if (event.action == KeyEvent.ACTION_DOWN) "down" else "up")
                .put("key", "Meta").put("code", "MetaLeft").put("keyCode", 91)
                .put("ctrlKey", event.isCtrlPressed).put("altKey", event.isAltPressed)
                .put("shiftKey", event.isShiftPressed).put("metaKey", event.action == KeyEvent.ACTION_DOWN))
        }
    }

    private fun sendApeKey(event: KeyEvent, target: String) {
        val character = event.getUnicodeChar(event.metaState and KeyEvent.META_SHIFT_ON)
        emit(JSONObject().put("action", "key").put("apeTarget", target)
            .put("type", if (event.action == KeyEvent.ACTION_DOWN) "down" else "up")
            .put("androidKey", KeyEvent.keyCodeToString(event.keyCode).removePrefix("KEYCODE_"))
            .put("character", if (character in 32..65535) character.toChar().toString() else "")
            .put("ctrlKey", event.isCtrlPressed).put("shiftKey", event.isShiftPressed)
            .put("altKey", event.isAltPressed).put("metaKey", event.isMetaPressed))
    }

    override fun pointer(type: String, x: Float, y: Float, button: Int, buttons: Int, deltaY: Float) {
        if (paused || !x.isFinite() || !y.isFinite()) return
        val point = desktopClientPoint(x, y)
        emit(JSONObject().put("action", "pointer").put("type", type)
            .put("x", point.first).put("y", point.second).put("button", button)
            .put("buttons", buttons).put("deltaY", deltaY))
    }

    private fun dispatchTrackpadTouches(type: String, points: List<DesktopTouchPoint>, changed: List<DesktopTouchPoint>) {
        // Invalidate before posting the JS terminal event: bridge DOWN/MOVE from
        // its timer may still be queued behind this physical UP/CANCEL.
        val gestureId = trackpadGestures.observe(type, points.isNotEmpty())
        if (!trackpadGestures.accepts(gestureId) && domPointerGestureId == gestureId) {
            // If physical UP overtook the first queued MOVE, do not turn a drag
            // attempt into a stationary long-press activation.
            finishDesktopPointer(cancel = type != "end" || !domPointerMoved)
        }
        if (paused || !trustedDesktop()) return
        fun encode(values: List<DesktopTouchPoint>): JSONArray = JSONArray().apply {
            values.forEach { touch ->
                val point = desktopClientPoint(touch.x, touch.y)
                put(JSONObject().put("id", touch.id).put("x", point.first).put("y", point.second))
            }
        }
        emit(JSONObject().put("action", "touch").put("type", type).put("gestureId", gestureId)
            .put("points", encode(points)).put("changed", encode(changed)))
    }

    override fun toggleDesktopSetting(name: String) {
        if (name !in setOf("mouseControlMode", "mouseCursorEnabled")) return
        emit(JSONObject().put("action", "setting").put("name", name).put("operation", "toggle"))
    }

    private fun desktopClientPoint(x: Float, y: Float): Pair<Float, Float> {
        val location = IntArray(2); val rootLocation = IntArray(2)
        desktop.getLocationInWindow(location); root.getLocationInWindow(rootLocation)
        val width = viewportWidth.takeIf { it > 0f } ?: (desktop.width / activity.resources.displayMetrics.density)
        val height = viewportHeight.takeIf { it > 0f } ?: (desktop.height / activity.resources.displayMetrics.density)
        return ((x + rootLocation[0] - location[0]) * width / desktop.width.coerceAtLeast(1)).coerceIn(0f, width.coerceAtLeast(0f)) to
            ((y + rootLocation[1] - location[1]) * height / desktop.height.coerceAtLeast(1)).coerceIn(0f, height.coerceAtLeast(0f))
    }

    private fun desktopRootPoint(x: Float, y: Float): Pair<Float, Float> {
        val location = IntArray(2); val rootLocation = IntArray(2)
        desktop.getLocationInWindow(location); root.getLocationInWindow(rootLocation)
        return (x * desktop.width / viewportWidth + location[0] - rootLocation[0]).coerceIn(0f, root.width.toFloat()) to
            (y * desktop.height / viewportHeight + location[1] - rootLocation[1]).coerceIn(0f, root.height.toFloat())
    }

    private fun emit(payload: JSONObject) {
        if (!trustedDesktop()) return
        val quoted = JSONObject.quote(payload.toString()).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        desktop.evaluateJavascript("window.XP?.desktopInput?.(JSON.parse($quoted));", null)
    }

    private fun emitEvent(name: String, payload: JSONObject) {
        if (!trustedDesktop()) return
        val quoted = JSONObject.quote(payload.toString()).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        desktop.evaluateJavascript("window.dispatchEvent(new CustomEvent('$name',{detail:JSON.parse($quoted)}));", null)
    }

    fun onDesktopReload() {
        trackpadGestures.invalidate()
        cancelDesktopPointer()
        VirtualKeyboardController.hide()
        GamepadController.releaseAllKeys()
        browser.cancelGlobalKeys()
        appWindows.cancelGlobalKeys()
        apeTarget = ""
        apeKeyRoutes.clear()
        root.gameTouch = null
        root.setTrackpadEnabled(false)
        root.cancelInputTouches()
        focusDesktop()
        VirtualKeyboardController.clearFocusedTarget()
        settingsInitialized = false
        lastJsMode = null
        lastJsCursor = null
    }

    private fun cancelDesktopPointer() = finishDesktopPointer(cancel = true)

    private fun finishDesktopPointer(cancel: Boolean) {
        // Cleanup must remain available after trust/lifecycle or runtime support
        // changes. It uses the original native stream rather than the JS route.
        val downTime = domPointerDown
        domPointerDown = 0L
        domPointerGestureId = null
        domPointerMoved = false
        if (downTime == 0L) return
        if (cancel) WebViewMouseInput.releaseBestEffort(desktop, domPointerX, domPointerY, downTime)
        else if (!WebViewMouseInput.dispatch(desktop, MotionEvent.ACTION_UP, domPointerX, domPointerY, downTime, 0)) {
            WebViewMouseInput.releaseBestEffort(desktop, domPointerX, domPointerY, downTime)
        }
    }

    fun pause() {
        trackpadGestures.invalidate()
        cancelDesktopPointer()
        VirtualKeyboardController.hide()
        GamepadController.releaseAllKeys()
        browser.cancelGlobalKeys()
        appWindows.cancelGlobalKeys()
        appWindows.setInputSession(null)
        root.cancelInputTouches()
        paused = true
    }
    fun resume() {
        paused = false
        appWindows.setInputSession(appWindowSession)
        host.bringToFront()
    }
    fun destroy() {
        pause()
        if (GamepadController.inputRouter === this) GamepadController.inputRouter = null
        VirtualKeyboardController.clearFocusedTarget()
        VirtualKeyboardController.setFallbackTarget(null)
        VirtualKeyboardController.onWinKey = null
        VirtualKeyboardController.onSystemImeRequest = null
        root.inputHost = null
        root.removeView(host)
        DesktopInputHitRegions.clear()
        scope.cancel()
    }
}

/** Never enter the normal root hit path; only explicitly selected pointers reach Compose. */
internal class InputComposeHost(context: Context) : FrameLayout(context) {
    override fun dispatchTouchEvent(event: MotionEvent): Boolean = false
    fun dispatchInput(event: MotionEvent): Boolean = super.dispatchTouchEvent(event)
    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        val location = IntArray(2); getLocationInWindow(location)
        return if (DesktopInputHitRegions.contains(event.x + location[0], event.y + location[1])) super.dispatchHoverEvent(event) else false
    }
    override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): android.view.PointerIcon? {
        val location = IntArray(2); getLocationInWindow(location)
        return if (DesktopInputHitRegions.contains(event.getX(pointerIndex) + location[0], event.getY(pointerIndex) + location[1])) super.onResolvePointerIcon(event, pointerIndex) else null
    }
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val location = IntArray(2); getLocationInWindow(location)
        return if (DesktopInputHitRegions.contains(event.x + location[0], event.y + location[1])) super.dispatchGenericMotionEvent(event) else false
    }
}

/** Coordinates are Activity-root-local pixels, independent of browser CSS scaling. */
internal data class DesktopTouchPoint(val id: Int, val x: Float, val y: Float)

/** Split real contacts at DOWN: overlay contacts stay native, page contacts are routed once. */
internal class DesktopInputRootLayout(context: Context) : FrameLayout(context) {
    var inputHost: InputComposeHost? = null
    var routeNativeTouches: () -> Boolean = { false }
    private var nativeTouchStream = false
    var onTrackpadTouches: ((String, List<DesktopTouchPoint>, List<DesktopTouchPoint>) -> Unit)? = null
    private val inputPointers = mutableSetOf<Int>()
    private val canceledPointers = mutableSetOf<Int>()
    private val directPointers = mutableSetOf<Int>()
    private val trackpadPointers = linkedMapOf<Int, DesktopTouchPoint>()
    private val suppressedPointers = mutableSetOf<Int>()
    var gameTouch: android.graphics.RectF? = null
    private var trackpadEnabled = false
    private var overlayDownTime = 0L
    private var desktopDownTime = 0L
    private var lastInputEvent: MotionEvent? = null
    private var lastDirectEvent: MotionEvent? = null

    fun setTrackpadEnabled(enabled: Boolean) {
        if (trackpadEnabled == enabled) return
        // Contacts are classified once. Cancel the old route and swallow their tails;
        // never let one physical contact become both a JS gesture and a native touch.
        suppressedPointers.addAll(directPointers)
        suppressedPointers.addAll(trackpadPointers.keys)
        cancelDirectStream()
        cancelTrackpadStream()
        directPointers.clear()
        trackpadPointers.clear()
        desktopDownTime = 0L
        trackpadEnabled = enabled
    }

    private fun isDirectNativeTouchTarget(event: MotionEvent): Boolean {
        if (!event.isFromSource(android.view.InputDevice.SOURCE_TOUCHSCREEN) || event.pointerCount == 0) return false
        val index = event.actionIndex.coerceIn(0, event.pointerCount - 1)
        val rootLocation = IntArray(2)
        getLocationInWindow(rootLocation)
        val windowX = rootLocation[0] + event.getX(index)
        val windowY = rootLocation[1] + event.getY(index)
        for (childIndex in childCount - 1 downTo 0) {
            val child = getChildAt(childIndex) as? RemoteOverlayHost ?: continue
            if (child.acceptsDirectTouchAt(windowX, windowY)) return true
        }
        return false
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (nativeTouchStream || (event.actionMasked == MotionEvent.ACTION_DOWN &&
                (routeNativeTouches() || isDirectNativeTouchTarget(event)))) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) nativeTouchStream = true
            val handled = super.dispatchTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) nativeTouchStream = false
            return handled
        }
        val host = inputHost ?: return super.dispatchTouchEvent(event)
        val action = event.actionMasked
        val isCancel = action == MotionEvent.ACTION_CANCEL
        val changedIndex = event.actionIndex.coerceIn(0, (event.pointerCount - 1).coerceAtLeast(0))
        val changedId = if (event.pointerCount > 0 && action in setOf(
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN,
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP
            )) event.getPointerId(changedIndex) else null
        if (action == MotionEvent.ACTION_DOWN) {
            // Recover cleanly if an upstream surface replaced a stream without a terminal event.
            cancelRoutedStreams()
            inputPointers.clear(); canceledPointers.clear(); suppressedPointers.clear()
            desktopDownTime = event.downTime
            overlayDownTime = event.downTime
        }

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            val index = event.actionIndex
            val id = event.getPointerId(index)
            if (id !in suppressedPointers) {
                val location = IntArray(2); getLocationInWindow(location)
                if (DesktopInputHitRegions.contains(event.getX(index) + location[0], event.getY(index) + location[1])) {
                    if (inputPointers.isEmpty()) overlayDownTime = event.eventTime
                    inputPointers.add(id)
                    directPointers.remove(id)
                    trackpadPointers.remove(id)
                } else {
                    DesktopInputHitRegions.outsideTouch()
                    inputPointers.remove(id)
                    if (trackpadEnabled && gameTouch?.contains(event.getX(index), event.getY(index)) != true &&
                        event.isFromSource(android.view.InputDevice.SOURCE_TOUCHSCREEN) && event.getToolType(index) != MotionEvent.TOOL_TYPE_MOUSE) {
                        trackpadPointers[id] = point(event, index)
                    } else {
                        directPointers.add(id)
                        if (directPointers.size == 1) desktopDownTime = event.eventTime
                    }
                }
            }
        }

        if (isCancel) {
            lastInputEvent?.let { last ->
                val cancel = MotionEvent.obtain(last)
                cancel.action = MotionEvent.ACTION_CANCEL
                host.dispatchInput(cancel)
                cancel.recycle()
                last.recycle()
            }
            lastInputEvent = null
            cancelDirectStream()
            val activeTrackpad = trackpadPointers.values.toList()
            if (activeTrackpad.isNotEmpty()) onTrackpadTouches?.invoke("cancel", emptyList(), activeTrackpad)
            trackpadPointers.clear()
            directPointers.clear()
            canceledPointers.addAll(inputPointers)
        } else {
            // Refresh every tracked contact from this MotionEvent before reporting points.
            for (index in 0 until event.pointerCount) {
                val id = event.getPointerId(index)
                if (id in trackpadPointers) trackpadPointers[id] = point(event, index)
            }
            dispatchTrackpadEvent(event, changedId)
        }

        val overlayIndices = mutableListOf<Int>()
        val directIndices = mutableListOf<Int>()
        for (index in 0 until event.pointerCount) {
            val id = event.getPointerId(index)
            if (id in inputPointers && id !in canceledPointers && id !in suppressedPointers) overlayIndices.add(index)
            else if (id in directPointers && id !in suppressedPointers) directIndices.add(index)
        }

        var handled = false
        if (overlayIndices.isNotEmpty()) {
            val split = partition(event, overlayIndices, overlayDownTime)
            lastInputEvent?.recycle()
            lastInputEvent = MotionEvent.obtain(split)
            handled = host.dispatchInput(split)
            split.recycle()
        }
        if (directIndices.isNotEmpty() && !isCancel) {
            // Direct mode preserves the physical event's semantics and delivers it once.
            val split = partition(event, directIndices, desktopDownTime)
            lastDirectEvent?.recycle()
            lastDirectEvent = MotionEvent.obtain(split)
            handled = super.dispatchTouchEvent(split) || handled
            split.recycle()
        } else if (isCancel && directPointers.isNotEmpty()) {
            cancelDirectStream()
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            inputPointers.clear()
            directPointers.clear()
            trackpadPointers.clear()
            suppressedPointers.clear()
            lastInputEvent?.recycle(); lastInputEvent = null
            lastDirectEvent?.recycle(); lastDirectEvent = null
            desktopDownTime = 0L
        } else if (action == MotionEvent.ACTION_POINTER_UP && changedId != null) {
            inputPointers.remove(changedId)
            directPointers.remove(changedId)
            suppressedPointers.remove(changedId)
            if (inputPointers.isEmpty()) { lastInputEvent?.recycle(); lastInputEvent = null }
            if (directPointers.isEmpty()) { lastDirectEvent?.recycle(); lastDirectEvent = null }
        }
        return handled || overlayIndices.isNotEmpty() || directIndices.isNotEmpty() || trackpadEnabled
    }

    private fun point(event: MotionEvent, index: Int) = DesktopTouchPoint(
        event.getPointerId(index), event.getX(index), event.getY(index)
    )

    private fun dispatchTrackpadEvent(event: MotionEvent, changedId: Int?) {
        if (trackpadPointers.isEmpty()) return
        val active = trackpadPointers.values.toList()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val changed = changedId?.let(trackpadPointers::get)?.let(::listOf).orEmpty()
                if (changed.isNotEmpty()) onTrackpadTouches?.invoke("start", active, changed)
                else onTrackpadTouches?.invoke("move", active, active)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val ended = changedId?.let(trackpadPointers::remove)
                val remaining = trackpadPointers.values.toList()
                if (ended != null) onTrackpadTouches?.invoke("end", remaining, listOf(ended))
                else onTrackpadTouches?.invoke("move", active, active)
            }
            MotionEvent.ACTION_MOVE -> onTrackpadTouches?.invoke("move", active, active)
            MotionEvent.ACTION_CANCEL -> Unit // handled by dispatchTouchEvent before this call
        }
    }

    fun cancelInputTouches() {
        cancelRoutedStreams()
        lastInputEvent?.let { event ->
            event.action = MotionEvent.ACTION_CANCEL
            inputHost?.dispatchInput(event)
            event.recycle()
        }
        lastInputEvent = null
        canceledPointers.addAll(inputPointers)
        suppressedPointers.addAll(inputPointers)
        inputPointers.clear()
    }

    private fun cancelRoutedStreams() {
        cancelDirectStream()
        cancelTrackpadStream()
        directPointers.clear()
        trackpadPointers.clear()
    }

    private fun cancelDirectStream() {
        lastDirectEvent?.let { event ->
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
            event.recycle()
        }
        lastDirectEvent = null
    }

    private fun cancelTrackpadStream() {
        val active = trackpadPointers.values.toList()
        if (active.isNotEmpty()) onTrackpadTouches?.invoke("cancel", emptyList(), active)
    }

    private fun partition(event: MotionEvent, indices: List<Int>, downTime: Long): MotionEvent {
        val changed = indices.indexOf(event.actionIndex)
        val action = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> if (changed < 0) MotionEvent.ACTION_MOVE else
                if (indices.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN or (changed shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (changed < 0) MotionEvent.ACTION_MOVE else
                if (indices.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP or (changed shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            else -> event.actionMasked
        }
        return AppWindowMotionEvents.map(event, indices, downTime, action)
    }
}
