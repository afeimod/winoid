package com.winoid.desktop

import android.graphics.RectF
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.webkit.WebView
import com.linbox.apps.browser.BrowserHoverPoint
import com.linbox.apps.browser.BrowserHoverReplay
import com.linbox.apps.browser.BrowserHoverSample
import com.linbox.apps.browser.ExposedWebView
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.linbox.apps.browser.BrowserSessions
import com.linbox.apps.browser.BrowserHostVisibilityBus
import com.linbox.apps.browser.DownloadPromptBus
import com.linbox.apps.browser.FileChooserBus
import com.linbox.apps.browser.BrowserPermissionBus
import com.linbox.apps.browser.BrowserJavaScriptDialogBus
import com.linbox.apps.browser.ResourceSnifferPanelBus
import com.linbox.apps.browser.BrowserTab
import com.linbox.apps.browser.TabManager
import com.linbox.apps.browser.goBack
import com.linbox.apps.browser.goForward
import com.linbox.apps.browser.loadUrl
import com.linbox.apps.browser.refresh
import com.linbox.shellui.BrowserShell
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.ceil

/** Hosts the reference browser Compose tree inside the existing clipped desktop overlay. */
internal class ReferenceBrowserController(
    private val activity: MainActivity,
    private val root: android.widget.FrameLayout,
    private val desktop: WebView,
    private val sendEvent: (JSONObject) -> Unit,
    private val onFocus: () -> Unit = {},
    private val onHidden: () -> Unit = {}
) {
    class Failure(val code: String) : IllegalArgumentException(code)

    private data class ScrollbarPointerTarget(
        val webView: ExposedWebView,
        val handler: (String, Float, Float, Int) -> Boolean
    )

    private data class PointerState(
        val downTime: Long,
        val domPointerId: Int,
        var lastPoint: Pair<Float, Float>,
        var scrollbar: ScrollbarPointerTarget? = null
    )

    private val host = RemoteOverlayHost(activity) { onFocus(); emit("focus") }
    private var composeRoot: ComposeView? = null
    private var sessionId: String? = null
    private var manager: TabManager? = null
    private var seq = -1L
    private var scale = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private var viewportWidth = 0.0
    private var viewportHeight = 0.0
    private var paused = false
    private var stateQueued = false
    private var layoutValid = false
    private var hostHoverPosition: Pair<Float, Float>? = null
    private var hostHoverEnabled = false
    private val hoverReplay = BrowserHoverReplay()
    private var lastHoverWebView: ExposedWebView? = null
    private val hoverPreDrawListener = ViewTreeObserver.OnPreDrawListener {
        refreshHostHover()
        true
    }
    private var rootWidth = 0
    private var rootHeight = 0
    private var desktopWidth = 0
    private var desktopHeight = 0
    private var desktopLeft = 0
    private var desktopTop = 0
    private var lastVisible = false
    private var lastActive = false
    private var lastFullscreen = false
    private var windowFocused = activity.hasWindowFocus()
    private var lastSlot: RectF? = null
    private var lastOccluders: List<RectF> = emptyList()
    private var lastInputHoles: List<RectF> = emptyList()
    private var lastTrackpad = false
    private val pointers = mutableMapOf<Int, PointerState>()
    private data class GlobalKeyId(val keyCode: Int, val deviceId: Int, val scanCode: Int)
    private data class HeldGlobalKey(val target: View, val down: KeyEvent)
    private val heldGlobalKeys = linkedMapOf<GlobalKeyId, HeldGlobalKey>()
    private val releasedGlobalKeyTails = mutableSetOf<GlobalKeyId>()
    private var desktopCursorEnabled = true

    init {
        root.addView(host, android.widget.FrameLayout.LayoutParams(-1, -1))
        root.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) invalidateLayout()
        }
        desktop.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom) invalidateLayout()
        }
    }

    fun handle(message: JSONObject): JSONObject {
        val action = message.optString("action")
        if (action == "attach") {
            destroySession()
            val id = UUID.randomUUID().toString()
            sessionId = id
            manager = BrowserSessions.getOrCreate(id).also {
                it.beforeTabSwitch = {
                    clearHostHover()
                    cancelAllPointers()
                    cancelGlobalKeys()
                    FileChooserBus.cancel()
                    BrowserPermissionBus.cancel()
                    BrowserJavaScriptDialogBus.cancel()
                    manager?.tabs?.forEach { tab -> tab.webView?.let(com.linbox.apps.browser.BrowserDownloads::cancelBridge) }
                }
                it.embeddedCustomViews = true
            }
            val rawUrl = message.optString("url").takeIf { it.isNotBlank() }
            if (rawUrl != null && BrowserUrlPolicy.normalize(rawUrl) == null) {
                sessionId = null
                manager = null
                throw Failure("invalid_url")
            }
            val view = ComposeView(activity).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
                setContent {
                    DesktopAppearance {
                        BrowserShell(
                            sharedText = rawUrl,
                            sessionId = id,
                            onExit = { emit("close") },
                            onStateChanged = { queueState() },
                            onDesktopFullscreenChanged = { emit("fullscreen", it.toString()) }
                        )
                    }
                }
            }
            // setContent stays dormant while this view is detached. The DOM slot is not
            // known at attach time; composing into the host's 1×1 fallback can invalidate
            // size-dependent overlays before the first browserLayout message arrives.
            composeRoot = view
            view.viewTreeObserver.addOnPreDrawListener(hoverPreDrawListener)
            queueState()
            return state()
        }
        requireSession(message)
        val tabs = manager ?: throw Failure("stale_session")
        when (action) {
            "detach" -> {
                val result = state().put("tabs", JSONArray()).put("activeTabId", JSONObject.NULL)
                destroySession()
                return result
            }
            "newTab" -> {
                val url = message.optString("url").takeIf { it.isNotBlank() }?.let(::validUrl) ?: "linbox://home"
                tabs.hideCustomView()
                tabs.openTab(url)
            }
            "selectTab" -> {
                val id = message.optString("tabId")
                if (tabs.getTab(id) == null) throw Failure("invalid_tab")
                tabs.hideCustomView()
                tabs.switchTo(id)
            }
            "closeTab" -> {
                val tab = requireTab(message)
                tabs.hideCustomView()
                tabs.closeTab(tab.id)
            }
            "navigate" -> {
                val url = validUrl(message.optString("url"))
                tabs.hideCustomView()
                // The desktop can navigate before Compose creates its initial home tab.
                if (tabs.tabs.isEmpty() && !message.has("tabId")) tabs.openTab(url)
                else requireTab(message).loadUrl(url)
                tabs.addressInput = url
            }
            "back" -> {
                val tab = requireTab(message)
                if (tab.webView?.canGoBack() == true) tab.goBack()
                else if (tabs.tabs.size > 1) tabs.closeTab(tab.id)
                else tab.loadUrl("linbox://home")
            }
            "forward" -> requireTab(message).goForward()
            "reload" -> requireTab(message).refresh()
            "stop" -> requireTab(message).webView?.stopLoading()
            "home" -> requireTab(message).loadUrl("linbox://home")
            "bookmark" -> com.linbox.apps.browser.BrowserQuickBus.bookmarkCurrent?.invoke()
            "setFullscreen" -> {
                require(message.opt("fullscreen") is Boolean) { "invalid_fullscreen" }
                if (message.optBoolean("fullscreen") && (!lastVisible || !lastActive || paused || !windowFocused)) throw Failure("browser_not_active")
                if (com.linbox.apps.browser.BrowserQuickBus.setFullscreen?.invoke(message.optBoolean("fullscreen")) != true) {
                    throw Failure("browser_not_visible")
                }
            }
            "saved", "clearSaved" -> return JSONObject().put("pages", JSONArray())
            else -> throw Failure("unsupported_action")
        }
        queueState()
        return state()
    }

    fun layout(message: JSONObject): JSONObject {
        requireSession(message)
        val nextSeq = finite(message, "seq")
        if (nextSeq < 0 || nextSeq > 9007199254740991.0 || nextSeq % 1.0 != 0.0 || nextSeq.toLong() <= seq) {
            throw Failure("invalid_layout")
        }
        val viewport = message.optJSONObject("viewport") ?: throw Failure("invalid_layout")
        val width = finite(viewport, "width")
        val height = finite(viewport, "height")
        if (width !in 1.0..100000.0 || height !in 1.0..100000.0 || desktop.width <= 0 || desktop.height <= 0 || host.width <= 0) {
            throw Failure("invalid_layout")
        }
        val factor = desktop.width.toDouble() / width
        val desktopLocation = IntArray(2)
        val hostLocation = IntArray(2)
        desktop.getLocationInWindow(desktopLocation)
        host.getLocationInWindow(hostLocation)
        val xOffset = (desktopLocation[0] - hostLocation[0]).toDouble()
        val yOffset = (desktopLocation[1] - hostLocation[1]).toDouble()
        val rect = parseRect(message.optJSONObject("rect") ?: throw Failure("invalid_layout"), width, height, factor, xOffset, yOffset)
        val values = message.optJSONArray("occluders") ?: throw Failure("invalid_layout")
        if (values.length() > 64) throw Failure("invalid_layout")
        val holes = (0 until values.length()).map { index ->
            parseRect(values.optJSONObject(index) ?: throw Failure("invalid_layout"), width, height, factor, xOffset, yOffset)
        }
        // Older local hosts omit inputHoles; present-but-malformed values still fail closed.
        val inputValues = if (message.has("inputHoles")) {
            message.optJSONArray("inputHoles") ?: throw Failure("invalid_layout")
        } else JSONArray()
        if (inputValues.length() > 64) throw Failure("invalid_layout")
        val inputHoles = (0 until inputValues.length()).map { index ->
            parseRect(inputValues.optJSONObject(index) ?: throw Failure("invalid_layout"), width, height, factor, xOffset, yOffset)
        }
        val visible = boolean(message, "visible")
        val active = boolean(message, "active")
        val fullscreen = boolean(message, "fullscreen")
        val trackpad = boolean(message, "trackpad")
        val cursor = message.optJSONObject("cursor") ?: throw Failure("invalid_layout")
        val cursorX = coordinate(cursor, "x", width)
        val cursorY = coordinate(cursor, "y", height)
        val clip = RectF(rect)
        val desktopClip = RectF(
            xOffset.toFloat(), yOffset.toFloat(),
            (xOffset + desktop.width).toFloat(), (yOffset + desktop.height).toFloat()
        )
        if (!clip.intersect(desktopClip)) clip.setEmpty()
        if (!clip.intersect(0f, 0f, host.width.toFloat(), host.height.toFloat())) clip.setEmpty()

        val geometryChanged = lastSlot != null && (lastSlot != rect || lastOccluders != holes || lastInputHoles != inputHoles || lastTrackpad != trackpad)
        if (geometryChanged) cancelAllPointers()
        if ((!visible || clip.isEmpty) && lastVisible) {
            cancelAllPointers()
            manager?.hideCustomView()
            closeTransientPopups()
        }
        if (!visible || clip.isEmpty) {
            cancelAllPointers()
            cancelGlobalKeys()
            manager?.hideCustomView()
        }
        seq = nextSeq.toLong()
        scale = factor.toFloat()
        offsetX = xOffset.toFloat()
        offsetY = yOffset.toFloat()
        viewportWidth = width
        viewportHeight = height
        rootWidth = root.width
        rootHeight = root.height
        desktopWidth = desktop.width
        desktopHeight = desktop.height
        desktopLeft = desktop.left
        desktopTop = desktop.top
        layoutValid = true
        lastVisible = visible && !clip.isEmpty
        lastActive = lastVisible && active
        lastFullscreen = fullscreen
        manager?.hostVisible = lastVisible
        if (!lastVisible) {
            onHidden()
            BrowserPermissionBus.cancel()
            BrowserJavaScriptDialogBus.cancel()
            FileChooserBus.cancel()
            manager?.tabs?.forEach { it.webView?.let(com.linbox.apps.browser.BrowserDownloads::cancelBridge) }
        }
        sessionId?.let {
            BrowserHostVisibilityBus.setVisible(it, lastVisible && !paused)
            BrowserHostVisibilityBus.setActive(it, lastActive && !paused && windowFocused)
            BrowserHostVisibilityBus.setFullscreen(it, lastFullscreen)
        }
        lastSlot = RectF(rect)
        lastOccluders = holes.map(::RectF)
        lastInputHoles = inputHoles.map(::RectF)
        lastTrackpad = trackpad
        host.applyLayout(
            rect, clip, holes, visible, trackpad,
            (cursorX * factor + xOffset).toFloat(),
            (cursorY * factor + yOffset).toFloat(),
            theme = cursor.optString("theme", "xp"), kind = cursor.optString("kind", "default"),
            showCursor = cursor.optBoolean("visible", true),
            hotspotX = (cursor.optDouble("hotspotX", 3.0).takeIf { it.isFinite() } ?: 3.0).toFloat() * factor.toFloat(),
            hotspotY = (cursor.optDouble("hotspotY", 5.0).takeIf { it.isFinite() } ?: 5.0).toFloat() * factor.toFloat(),
            scale = cursor.optDouble("scale", 1.0).takeIf { it.isFinite() }?.toFloat() ?: 1f,
            width = (cursor.optDouble("width", 24.0).takeIf { it.isFinite() } ?: 24.0).toFloat() * factor.toFloat(),
            height = (cursor.optDouble("height", 24.0).takeIf { it.isFinite() } ?: 24.0).toFloat() * factor.toFloat(),
            enabled = desktopCursorEnabled,
            inputHoles = inputHoles
        )
        // Install the measured slot before attaching Compose, so first composition sees
        // the actual browser viewport and inherits ComponentActivity's view-tree owners.
        if (lastVisible && !paused) composeRoot?.let(host::setPage)
        // Keep the host point, then sample the actual WebView geometry again at
        // pre-draw: applying slot LayoutParams does not synchronously lay it out.
        // Direct physical-mouse hover comes from the native View, not a stale,
        // hidden desktop cursor. A stationary visible virtual cursor is replayed
        // only when its local position, viewport or acceptance really changes.
        hostHoverPosition = (cursorX * factor + xOffset).toFloat() to (cursorY * factor + yOffset).toFloat()
        hostHoverEnabled = trackpad || cursor.optBoolean("visible", true)
        refreshHostHover()
        return state()
    }

    fun input(message: JSONObject): JSONObject {
        requireSession(message)
        val action = message.optString("action")
        if (action !in setOf("down", "move", "up", "cancel", "click", "context", "scroll")) throw Failure("unsupported_action")
        if (!geometryCurrent()) throw Failure("input_outside")
        val x = finite(message, "x")
        val y = finite(message, "y")
        val captured = action in setOf("move", "up", "cancel") && pointers.containsKey(pointerId(message))
        if (!captured && action != "cancel" && (x < 0 || y < 0 || x >= viewportWidth || y >= viewportHeight)) throw Failure("input_outside")
        val hostX = x.toFloat() * scale + offsetX
        val hostY = y.toFloat() * scale + offsetY
        val view = composeRoot ?: throw Failure("input_outside")
        if (action != "cancel" && !captured && !host.accepts(hostX, hostY)) throw Failure("input_outside")
        val point = host.pagePoint(hostX, hostY)
        host.updateCursor(hostX, hostY)
        when (action) {
            "down" -> {
                val pointerId = pointerId(message)
                pointers.remove(pointerId)?.let { dispatchCancel(view, point, it) }
                val state = PointerState(SystemClock.uptimeMillis(), pointerId, point)
                pointers[pointerId] = state
                val buttons = domButtonsToAndroid(message.optInt("buttons", 1))
                state.scrollbar = claimScrollbar(view, point, "down", buttons)
                if (state.scrollbar == null) {
                    dispatchMouse(view, MotionEvent.ACTION_DOWN, point, state.downTime, buttons)
                }
            }
            "move" -> {
                val pointerId = pointerId(message)
                val buttons = domButtonsToAndroid(message.optInt("buttons", 0))
                val pointer = pointers[pointerId]
                if (pointer != null) {
                    pointer.lastPoint = point
                    val scrollbar = pointer.scrollbar
                    if (scrollbar != null) dispatchScrollbar(view, point, scrollbar, "move", buttons)
                    else dispatchMouse(view, MotionEvent.ACTION_MOVE, point, pointer.downTime, buttons)
                } else {
                    reportBrowserHover(view, point)
                    dispatchHover(view, point)
                }
            }
            "up" -> {
                val pointerId = pointerId(message)
                val pointer = pointers.remove(pointerId)
                if (pointer != null) {
                    pointer.lastPoint = point
                    val scrollbar = pointer.scrollbar
                    if (scrollbar != null) dispatchScrollbar(view, point, scrollbar, "up", 0)
                    else dispatchMouse(view, MotionEvent.ACTION_UP, point, pointer.downTime, 0)
                }
            }
            "cancel" -> {
                val pointerId = pointerId(message)
                pointers.remove(pointerId)?.let { pointer ->
                    pointer.lastPoint = point
                    dispatchCancel(view, point, pointer)
                }
            }
            "click" -> if (claimScrollbar(view, point, "click", MotionEvent.BUTTON_PRIMARY) == null) {
                dispatchTap(view, point)
            }
            "context" -> dispatchContext(view, point)
            "scroll" -> dispatchScroll(view, point, finite(message, "deltaY").toFloat())
        }
        return state()
    }

    private fun claimScrollbar(view: View, point: Pair<Float, Float>, action: String, buttons: Int): ScrollbarPointerTarget? {
        val webView = manager?.activeTab()?.webView as? ExposedWebView ?: return null
        val handler = webView.browserScrollbarInputHandler ?: return null
        val target = ScrollbarPointerTarget(webView, handler)
        return target.takeIf { dispatchScrollbar(view, point, it, action, buttons) }
    }

    private fun dispatchScrollbar(view: View, point: Pair<Float, Float>, target: ScrollbarPointerTarget,
                                  action: String, buttons: Int): Boolean {
        val local = localHoverSample(view, target.webView, point, allowed = true).point
        // A captured scrollbar owns its stream even after the callback is disposed.
        // Callers must never replay its move/release into Compose or the page.
        return target.handler(action, local.x, local.y, buttons)
    }

    private fun localHoverSample(view: View, webView: ExposedWebView, point: Pair<Float, Float>, allowed: Boolean): BrowserHoverSample {
        val rootLocation = IntArray(2)
        val webLocation = IntArray(2)
        view.getLocationInWindow(rootLocation)
        webView.getLocationInWindow(webLocation)
        val x = point.first - (webLocation[0] - rootLocation[0])
        val y = point.second - (webLocation[1] - rootLocation[1])
        val inside = allowed && webView.isShown && x >= 0f && y >= 0f && x < webView.width && y < webView.height
        return BrowserHoverSample(BrowserHoverPoint(x, y, inside), webView.width, webView.height)
    }

    private fun reportBrowserHover(view: View, point: Pair<Float, Float>, allowed: Boolean = true) {
        val webView = manager?.activeTab()?.webView as? ExposedWebView ?: return
        val sample = localHoverSample(view, webView, point, allowed)
        webView.reportBrowserHover(sample.point.x, sample.point.y, sample.point.inside)
    }

    private fun clearHostHover() {
        lastHoverWebView?.clearBrowserHover()
        lastHoverWebView = null
        hoverReplay.reset()
    }

    private fun refreshHostHover() {
        if (!layoutValid || !lastVisible || paused) {
            clearHostHover()
            return
        }
        // A hidden cursor in direct mode carries no current native mouse location.
        // Release the previous host-owned hover once; clearHostHover drops its
        // target, so later pre-draws cannot overwrite physical-mouse samples.
        if (!hostHoverEnabled) {
            clearHostHover()
            return
        }
        val position = hostHoverPosition ?: return
        val view = composeRoot ?: return
        val webView = manager?.activeTab()?.webView as? ExposedWebView
        if (lastHoverWebView !== webView) {
            clearHostHover()
            lastHoverWebView = webView
        }
        if (webView == null) return
        val sample = localHoverSample(view, webView, host.pagePoint(position.first, position.second),
            host.accepts(position.first, position.second))
        if (!hoverReplay.shouldReport(sample)) return
        webView.reportBrowserHover(sample.point.x, sample.point.y, sample.point.inside)
    }

    fun emitError(message: String) = emit("error", message)

    fun isInputAvailable(): Boolean = sessionId != null && lastVisible && !paused && layoutValid

    /** Global overlays do not take focus away from the browser's editor or HTML game. */
    fun dispatchGlobalKey(event: KeyEvent): Boolean {
        val id = GlobalKeyId(event.keyCode, event.deviceId, event.scanCode)
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (!isInputAvailable()) return false
                val target = composeRoot?.findFocus() ?: manager?.activeTab()?.webView ?: composeRoot ?: return false
                target.dispatchKeyEvent(event)
                if (id !in heldGlobalKeys) heldGlobalKeys[id] = HeldGlobalKey(target, KeyEvent(event))
                releasedGlobalKeyTails.remove(id)
                return true
            }
            KeyEvent.ACTION_UP -> {
                if (releasedGlobalKeyTails.remove(id)) return true
                val held = heldGlobalKeys.remove(id) ?: return false
                held.target.dispatchKeyEvent(event)
                return true
            }
            else -> return false
        }
    }

    /** Release keys to the exact view that received DOWN, then consume any late UP. */
    fun cancelGlobalKeys() {
        val now = SystemClock.uptimeMillis()
        heldGlobalKeys.forEach { (id, held) ->
            val down = held.down
            val up = KeyEvent(down.downTime, now, KeyEvent.ACTION_UP, down.keyCode, 0,
                down.metaState, down.deviceId, down.scanCode, down.flags, down.source)
            held.target.dispatchKeyEvent(up)
            releasedGlobalKeyTails.add(id)
        }
        heldGlobalKeys.clear()
    }

    fun setDesktopCursorEnabled(enabled: Boolean) {
        desktopCursorEnabled = enabled
        host.setCursorEnabled(enabled)
    }


    fun showSystemKeyboard(): Boolean {
        if (!isInputAvailable()) return false
        val target = (composeRoot?.findFocus() as? WebView) ?: manager?.activeTab()?.webView ?: return false
        target.requestFocus()
        return if (target is com.linbox.apps.browser.ExposedWebView) target.showSystemKeyboard()
        else {
            val imm = activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(target, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    fun hideSystemKeyboard() {
        val target = (composeRoot?.findFocus() as? WebView) ?: manager?.activeTab()?.webView ?: desktop
        if (target is com.linbox.apps.browser.ExposedWebView) target.hideSystemKeyboard()
        else {
            val imm = activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.hideSoftInputFromWindow(target.windowToken, 0)
        }
    }

    fun commitGlobalText(text: String): Boolean {
        if (!isInputAvailable()) return false
        val target = (composeRoot?.findFocus() as? WebView) ?: manager?.activeTab()?.webView
        target?.onCreateInputConnection(android.view.inputmethod.EditorInfo())?.commitText(text, 1)
        return true
    }

    fun destroySession() {
        clearHostHover()
        hostHoverPosition = null
        hostHoverEnabled = false
        composeRoot?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(hoverPreDrawListener)
        onHidden()
        cancelAllPointers()
        cancelGlobalKeys()
        val id = sessionId
        FileChooserBus.cancel()
        BrowserPermissionBus.cancel()
        BrowserJavaScriptDialogBus.cancel()
        id?.let {
            BrowserHostVisibilityBus.setVisible(it, false)
            BrowserHostVisibilityBus.setActive(it, false)
            BrowserHostVisibilityBus.setFullscreen(it, false)
        }
        DownloadPromptBus.cancel()
        ResourceSnifferPanelBus.close()
        manager?.hideCustomView()
        host.setPage(null)
        composeRoot?.disposeComposition()
        composeRoot = null
        manager = null
        sessionId = null
        id?.let(BrowserSessions::destroy)
        stateQueued = false
        seq = -1L
        lastVisible = false
        lastActive = false
        lastFullscreen = false
        invalidateLayout()
    }

    fun destroy() {
        destroySession()
        root.removeView(host)
    }

    fun onPause() {
        paused = true
        clearHostHover()
        if (!BrowserPermissionBus.awaitingSystem && !FileChooserBus.isPicking) {
            manager?.hostVisible = false
            FileChooserBus.cancel()
            BrowserPermissionBus.cancel()
            BrowserJavaScriptDialogBus.cancel()
            sessionId?.let { BrowserHostVisibilityBus.setVisible(it, false) }
        }
        sessionId?.let { BrowserHostVisibilityBus.setActive(it, false) }
        DownloadPromptBus.cancel()
        ResourceSnifferPanelBus.close()
        cancelAllPointers()
        cancelGlobalKeys()
        manager?.hideCustomView()
        if (!FileChooserBus.isPicking && !BrowserPermissionBus.awaitingSystem) closeTransientPopups()
        manager?.tabs?.forEach { it.webView?.let(com.linbox.apps.browser.BrowserDownloads::cancelBridge) }
        host.setPaused(true)
        manager?.tabs?.forEach { it.webView?.onPause() }
    }

    fun onWindowFocusChanged(hasFocus: Boolean, preserveInput: Boolean = false) {
        // An IME/navigation-bar focus transfer is not a browser blur: retain the
        // active WebView target until the system keyboard closes.
        windowFocused = hasFocus || preserveInput
        if (!hasFocus) {
            cancelAllPointers()
            cancelGlobalKeys()
            manager?.hideCustomView()
        }
        sessionId?.let { BrowserHostVisibilityBus.setActive(it, (hasFocus || preserveInput) && lastVisible && lastActive && !paused) }
    }

    fun onResume() {
        paused = false
        manager?.hostVisible = lastVisible
        sessionId?.let {
            BrowserHostVisibilityBus.setVisible(it, lastVisible)
            BrowserHostVisibilityBus.setActive(it, lastActive && lastVisible && windowFocused)
            BrowserHostVisibilityBus.setFullscreen(it, lastFullscreen)
        }
        host.setPaused(false)
        if (layoutValid && lastVisible) composeRoot?.let(host::setPage)
        manager?.activeTab()?.webView?.onResume()
        refreshHostHover()
    }

    private fun closeTransientPopups() {
        val current = manager ?: return
        current.tabs.filter { it.isPopup }.map { it.id }.forEach(current::closeTab)
    }

    private fun invalidateLayout() {
        clearHostHover()
        cancelAllPointers()
        layoutValid = false
        sessionId?.let { BrowserHostVisibilityBus.setActive(it, false) }
        host.invalidateLayout()
    }

    private fun geometryCurrent(): Boolean {
        if (!layoutValid || paused) return false
        val valid = root.width == rootWidth && root.height == rootHeight && desktop.width == desktopWidth &&
            desktop.height == desktopHeight && desktop.left == desktopLeft && desktop.top == desktopTop
        if (!valid) invalidateLayout()
        return valid
    }

    private fun requireSession(message: JSONObject) {
        if (sessionId == null || message.optString("sessionId") != sessionId) throw Failure("stale_session")
    }

    private fun requireTab(message: JSONObject): BrowserTab {
        val id = message.optString("tabId").takeIf { it.isNotBlank() } ?: manager?.activeTabId
        return manager?.getTab(id) ?: throw Failure("invalid_tab")
    }

    private fun validUrl(raw: String): String = BrowserUrlPolicy.normalize(raw) ?: throw Failure("invalid_url")

    private fun state(): JSONObject {
        val id = sessionId
        val current = manager
        val allTabs = JSONArray()
        current?.tabs?.forEach { tab ->
            val isHome = tab.url.isBlank() || tab.url == "linbox://home"
            val web = tab.webView
            allTabs.put(
                JSONObject()
                    .put("id", tab.id)
                    .put("title", tab.title.ifBlank { "新标签" })
                    .put("url", if (isHome) "" else tab.url)
                    .put("loading", !isHome && web?.progress?.let { it < 100 } == true)
                    .put("progress", if (isHome) 0 else web?.progress?.coerceIn(0, 100) ?: 0)
                    .put("canGoBack", web?.canGoBack() == true)
                    .put("canGoForward", web?.canGoForward() == true)
                    .put("home", isHome)
                    .put("bookmarked", false)
            )
        }
        val active = current?.activeTab()
        return JSONObject()
            .put("mode", "reference")
            .put("sessionId", id ?: JSONObject.NULL)
            .put("tabs", allTabs)
            .put("activeTabId", current?.activeTabId ?: JSONObject.NULL)
            .put("url", active?.url?.takeUnless { it == "linbox://home" } ?: "")
            .put("title", active?.title ?: "")
            .put("home", active?.let { it.url.isBlank() || it.url == "linbox://home" } ?: true)
    }

    private fun queueState() {
        val id = sessionId ?: return
        if (stateQueued) return
        stateQueued = true
        root.post {
            if (sessionId == id) {
                stateQueued = false
                emit("state")
            }
        }
    }

    private fun emit(event: String, message: String? = null) {
        val id = sessionId ?: return
        val detail = JSONObject().put("event", event).put("sessionId", id)
        if (event != "error") detail.put("state", state())
        if (message != null) detail.put("message", message.take(1024))
        sendEvent(detail)
    }

    private fun pointerId(message: JSONObject): Int {
        val value = message.optInt("pointerId", 0)
        if (value !in 0..65535) throw Failure("invalid_input")
        return value
    }

    private fun domButtonsToAndroid(dom: Int): Int {
        var result = 0
        if (dom and 1 != 0) result = result or MotionEvent.BUTTON_PRIMARY
        if (dom and 2 != 0) result = result or MotionEvent.BUTTON_SECONDARY
        if (dom and 4 != 0) result = result or MotionEvent.BUTTON_TERTIARY
        return result
    }

    private fun dispatchMouse(view: View, action: Int, point: Pair<Float, Float>, downTime: Long, buttons: Int) {
        val now = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            x = point.first; y = point.second; pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f; size = 1f
        })
        val event = MotionEvent.obtain(
            downTime, now, action, 1, props, coords, 0, buttons,
            1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0
        )
        try { view.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun dispatchCancel(view: View, point: Pair<Float, Float>, pointer: PointerState) {
        val scrollbar = pointer.scrollbar
        if (scrollbar != null) dispatchScrollbar(view, point, scrollbar, "cancel", 0)
        else dispatchMouse(view, MotionEvent.ACTION_CANCEL, point, pointer.downTime, 0)
    }

    private fun dispatchHover(view: View, point: Pair<Float, Float>) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_MOVE, point.first, point.second, 0).apply {
            source = InputDevice.SOURCE_MOUSE
        }
        try { view.dispatchGenericMotionEvent(event) } finally { event.recycle() }
    }

    private fun dispatchTap(view: View, point: Pair<Float, Float>) {
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, point.first, point.second, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        try { view.dispatchTouchEvent(down) } finally { down.recycle() }
        val up = MotionEvent.obtain(now, now + 1, MotionEvent.ACTION_UP, point.first, point.second, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        try { view.dispatchTouchEvent(up) } finally { up.recycle() }
    }

    private fun dispatchContext(view: View, point: Pair<Float, Float>) {
        val now = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { x = point.first; y = point.second; pressure = 1f; size = 1f })
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(
                now, now + if (action == MotionEvent.ACTION_UP) 1 else 0, action,
                1, props, coords, 0,
                if (action == MotionEvent.ACTION_DOWN) MotionEvent.BUTTON_SECONDARY else 0,
                1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0
            )
            try { view.dispatchTouchEvent(event) } finally { event.recycle() }
        }
    }

    private fun dispatchScroll(view: View, point: Pair<Float, Float>, deltaY: Float) {
        if (!deltaY.isFinite() || kotlin.math.abs(deltaY) > 10000f) throw Failure("invalid_input")
        val now = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            x = point.first; y = point.second; setAxisValue(MotionEvent.AXIS_VSCROLL, -deltaY / 48f)
        })
        val event = MotionEvent.obtain(
            now, now, MotionEvent.ACTION_SCROLL, 1, props, coords, 0, 0,
            1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0
        )
        try { view.dispatchGenericMotionEvent(event) } finally { event.recycle() }
    }

    private fun cancelAllPointers() {
        val view = composeRoot
        if (view != null) {
            pointers.values.toList().forEach { dispatchCancel(view, it.lastPoint, it) }
        }
        pointers.clear()
    }

    private fun finite(value: JSONObject, key: String): Double {
        val number = value.opt(key)
        if (number !is Number || !number.toDouble().isFinite()) throw Failure("invalid_input")
        return number.toDouble()
    }

    private fun boolean(value: JSONObject, key: String): Boolean = value.opt(key) as? Boolean ?: throw Failure("invalid_layout")

    private fun coordinate(value: JSONObject, key: String, dimension: Double): Double {
        val number = finite(value, key)
        if (number < -dimension * 2 || number > dimension * 3) throw Failure("invalid_layout")
        return number
    }

    private fun parseRect(value: JSONObject, width: Double, height: Double, factor: Double, x: Double, y: Double): RectF {
        val left = coordinate(value, "x", width)
        val top = coordinate(value, "y", height)
        val w = finite(value, "width")
        val h = finite(value, "height")
        if (w < 0 || h < 0 || w > width * 3 || h > height * 3 || w * factor > 16384 || h * factor > 16384) {
            throw Failure("invalid_layout")
        }
        return RectF(
            (left * factor + x).toFloat(), (top * factor + y).toFloat(),
            ((left + w) * factor + x).toFloat(), ((top + h) * factor + y).toFloat()
        )
    }
}
