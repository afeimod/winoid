package com.winoid.desktop

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.http.SslError
import android.os.Build
import android.os.Message
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.PermissionRequest
import android.webkit.SafeBrowsingResponse
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

/** Owns remote WebViews, never the trusted desktop bridge. All public entry points run on UI thread. */
internal class EmbeddedBrowserController(
    private val activity: MainActivity,
    private val root: FrameLayout,
    private val desktop: WebView,
    private val sendEvent: (JSONObject) -> Unit
) {
    class Failure(val code: String) : IllegalArgumentException(code)
    private data class Tab(
        val id: String = UUID.randomUUID().toString(), var title: String,
        var view: WebView? = null, var home: Boolean = true, var url: String = "",
        var failed: Boolean = false, var loading: Boolean = false, var progress: Int = 0
    )
    private data class SavedPage(val title: String, val url: String, val time: Long) {
        fun json() = JSONObject().put("title", title).put("url", url).put("time", time)
    }
    private val host = RemoteOverlayHost(activity) { emit("focus") }
    private val tabs = mutableListOf<Tab>()
    private val bookmarks = mutableListOf<SavedPage>()
    private val history = mutableListOf<SavedPage>()
    private val preferences = activity.getSharedPreferences("browser-pages", android.content.Context.MODE_PRIVATE)
    private var browserText = activity.resources
    private var sessionId: String? = null
    private var current: Tab? = null
    private var seq = -1L
    private var scale = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private var viewportWidth = 0.0
    private var viewportHeight = 0.0
    private var paused = false
    private var stateQueued = false
    private var layoutValid = false
    private var rootWidth = 0
    private var rootHeight = 0
    private var desktopWidth = 0
    private var desktopHeight = 0
    private var desktopLeft = 0
    private var desktopTop = 0

    init {
        root.addView(host, FrameLayout.LayoutParams(-1, -1))
        root.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right-left != oldRight-oldLeft || bottom-top != oldBottom-oldTop) invalidateLayout()
        }
        desktop.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom) invalidateLayout()
        }
        restore("bookmarks", bookmarks, MAX_BOOKMARKS)
        restore("history", history, MAX_HISTORY)
    }

    fun handle(message: JSONObject): JSONObject {
        val action = message.optString("action")
        if (action == "attach") {
            destroySession()
            val language = if (message.optString("language") == "en") "en" else "zh-CN"
            browserText = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
                setLocale(Locale.forLanguageTag(language))
            }).resources
            sessionId = UUID.randomUUID().toString()
            val tab = addTab()
            val initial = message.optString("url")
            if (initial.isNotBlank()) navigate(tab, initial)
            queueState()
            return state()
        }
        requireSession(message)
        when (action) {
            "detach" -> {
                val result = state().put("tabs", JSONArray()).put("activeTabId", JSONObject.NULL)
                destroySession()
                return result
            }
            "saved" -> return JSONObject().put("pages", JSONArray().also { array -> saved(message).forEach { array.put(it.json()) } })
            "clearSaved" -> {
                val pages = saved(message)
                pages.clear()
                persist(message.optString("kind"), pages)
            }
            "newTab" -> { val tab = addTab(); message.optString("url").takeIf { it.isNotBlank() }?.let { navigate(tab, it) } }
            "selectTab" -> select(requireTab(message))
            "closeTab" -> removeTab(requireTab(message))
            "navigate" -> navigate(requireTab(message), message.optString("url"))
            "back" -> {
                val tab = requireTab(message)
                if (tab.home) return state().put("handled", false)
                if (tab.view?.canGoBack() == true) { tab.view?.goBack() }
                else home(tab)
            }
            "forward" -> {
                val tab = requireTab(message)
                if (tab.home && tab.view?.url?.let(BrowserUrlPolicy::normalize) != null) {
                    tab.home = false; if (current === tab) displayCurrent()
                } else if (tab.view?.canGoForward() == true) tab.view?.goForward()
            }
            "reload" -> requireTab(message).takeUnless { it.home }?.view?.reload()
            "stop" -> requireTab(message).let { it.view?.stopLoading(); it.loading = false }
            "home" -> home(requireTab(message))
            "bookmark" -> toggleBookmark(requireTab(message))
            else -> throw Failure("unsupported_action")
        }
        queueState()
        return state()
    }

    fun layout(message: JSONObject): JSONObject {
        requireSession(message)
        val nextSeq = finite(message, "seq")
        if (nextSeq < 0 || nextSeq > 9007199254740991.0 || nextSeq % 1.0 != 0.0) throw Failure("invalid_layout")
        if (nextSeq.toLong() <= seq) throw Failure("stale_layout")
        val viewport = message.optJSONObject("viewport") ?: throw Failure("invalid_layout")
        val width = finite(viewport, "width"); val height = finite(viewport, "height")
        if (width !in 1.0..100000.0 || height !in 1.0..100000.0 || desktop.width <= 0 || desktop.height <= 0 || host.width <= 0) throw Failure("invalid_layout")
        val factor = desktop.width.toDouble() / width
        val desktopLocation = IntArray(2); val hostLocation = IntArray(2)
        desktop.getLocationInWindow(desktopLocation); host.getLocationInWindow(hostLocation)
        val xOffset = (desktopLocation[0] - hostLocation[0]).toDouble()
        val yOffset = (desktopLocation[1] - hostLocation[1]).toDouble()
        val rect = parseRect(message.optJSONObject("rect") ?: throw Failure("invalid_layout"), width, height, factor, xOffset, yOffset)
        val values = message.optJSONArray("occluders") ?: throw Failure("invalid_layout")
        if (values.length() > 64) throw Failure("invalid_layout")
        val holes = (0 until values.length()).map { parseRect(values.optJSONObject(it) ?: throw Failure("invalid_layout"), width, height, factor, xOffset, yOffset) }
        val visible = boolean(message, "visible"); val trackpad = boolean(message, "trackpad")
        val cursor = message.optJSONObject("cursor") ?: throw Failure("invalid_layout")
        val cursorX = coordinate(cursor, "x", width); val cursorY = coordinate(cursor, "y", height)
        val clip = RectF(rect)
        val desktopClip = RectF(xOffset.toFloat(), yOffset.toFloat(), (xOffset + desktop.width).toFloat(), (yOffset + desktop.height).toFloat())
        if (!clip.intersect(desktopClip)) clip.setEmpty()
        if (!clip.intersect(0f, 0f, host.width.toFloat(), host.height.toFloat())) clip.setEmpty()
        seq = nextSeq.toLong()
        scale = factor.toFloat(); offsetX = xOffset.toFloat(); offsetY = yOffset.toFloat()
        viewportWidth = width; viewportHeight = height
        rootWidth = root.width; rootHeight = root.height
        desktopWidth = desktop.width; desktopHeight = desktop.height; desktopLeft = desktop.left; desktopTop = desktop.top
        layoutValid = true
        host.applyLayout(rect, clip, holes, visible, trackpad,
            (cursorX*factor+xOffset).toFloat(), (cursorY*factor+yOffset).toFloat(),
            theme = cursor.optString("theme", "xp"), kind = cursor.optString("kind", "default"), showCursor = cursor.optBoolean("visible", true),
            hotspotX = cursor.optDouble("hotspotX", 0.0).toFloat() * scale,
            hotspotY = cursor.optDouble("hotspotY", 0.0).toFloat() * scale,
            scale = cursor.optDouble("scale", 1.0).toFloat(),
            width = cursor.optDouble("width", 24.0).toFloat() * scale,
            height = cursor.optDouble("height", 24.0).toFloat() * scale)
        return state()
    }

    fun input(message: JSONObject): JSONObject {
        requireSession(message)
        val action = message.optString("action")
        if (action !in setOf("click", "context", "move", "scroll")) throw Failure("unsupported_action")
        val x = finite(message, "x"); val y = finite(message, "y")
        if (!geometryCurrent() || x < 0 || y < 0 || x >= viewportWidth || y >= viewportHeight) throw Failure("input_outside")
        val hostX = x.toFloat()*scale+offsetX; val hostY = y.toFloat()*scale+offsetY
        if (!host.accepts(hostX, hostY)) throw Failure("input_outside")
        val view = current?.takeUnless { it.home }?.view ?: throw Failure("input_outside")
        val point = host.pagePoint(hostX, hostY)
        val now = SystemClock.uptimeMillis()
        host.updateCursor(hostX, hostY)
        if (action == "click" || action == "context") {
            view.requestFocus()
            emit("focus")
            if (action == "click") {
                val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, point.first, point.second, 0)
                down.source = InputDevice.SOURCE_TOUCHSCREEN
                view.dispatchTouchEvent(down); down.recycle()
                val up = MotionEvent.obtain(now, now+1, MotionEvent.ACTION_UP, point.first, point.second, 0)
                up.source = InputDevice.SOURCE_TOUCHSCREEN
                view.dispatchTouchEvent(up); up.recycle()
            } else {
                // Chromium sees a real secondary mouse button sequence, never injected page JS.
                val properties = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
                val coordinates = arrayOf(MotionEvent.PointerCoords().apply { this.x = point.first; this.y = point.second; pressure = 1f })
                for (eventAction in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(now, now + if (eventAction == MotionEvent.ACTION_UP) 1 else 0,
                        eventAction, 1, properties, coordinates, 0,
                        if (eventAction == MotionEvent.ACTION_DOWN) MotionEvent.BUTTON_SECONDARY else 0,
                        1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
                    view.dispatchTouchEvent(event); event.recycle()
                }
            }
        } else {
            val properties = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
            val coordinates = arrayOf(MotionEvent.PointerCoords().apply {
                this.x = point.first; this.y = point.second
                if (action == "scroll") {
                    val delta = finite(message, "deltaY")
                    if (abs(delta) > 10000) throw Failure("invalid_input")
                    setAxisValue(MotionEvent.AXIS_VSCROLL, (-delta/48.0).toFloat())
                }
            })
            val event = MotionEvent.obtain(now, now, if (action == "move") MotionEvent.ACTION_HOVER_MOVE else MotionEvent.ACTION_SCROLL,
                1, properties, coordinates, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
            view.dispatchGenericMotionEvent(event); event.recycle()
        }
        return state()
    }

    fun emitError(message: String) { emit("error", message) }

    fun destroySession() {
        val old = tabs.toList()
        sessionId = null
        current = null
        tabs.clear()
        stateQueued = false
        seq = -1L
        invalidateLayout()
        host.setPage(null)
        old.forEach { tab -> tab.view?.let { it.stopLoading(); it.destroy() }; tab.view = null }
    }

    fun destroy() { destroySession(); root.removeView(host) }
    fun onPause() { paused = true; host.setPaused(true); tabs.forEach { it.view?.onPause() } }
    fun onResume() { paused = false; host.setPaused(false); current?.takeUnless { it.home }?.view?.onResume() }

    private fun invalidateLayout() { layoutValid = false; host.invalidateLayout() }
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
    private fun requireTab(message: JSONObject): Tab {
        val id = message.optString("tabId")
        return if (id.isEmpty()) current ?: throw Failure("invalid_tab") else tabs.firstOrNull { it.id == id } ?: throw Failure("invalid_tab")
    }
    private fun saved(message: JSONObject): MutableList<SavedPage> = when (message.optString("kind")) {
        "bookmarks" -> bookmarks
        "history" -> history
        else -> throw Failure("invalid_kind")
    }
    private fun addTab(): Tab {
        if (tabs.size >= MAX_TABS) throw Failure("tab_limit")
        return Tab(title = text(R.string.browser_new_tab)).also { tabs += it; select(it) }
    }
    private fun select(tab: Tab) {
        current?.view?.onPause()
        current = tab
        displayCurrent()
        queueState()
    }
    private fun displayCurrent() {
        val tab = current
        host.setPage(tab?.takeUnless { it.home }?.view)
        if (!paused) tab?.takeUnless { it.home }?.view?.onResume()
        if (tab?.home != false) desktop.requestFocus()
    }
    private fun home(tab: Tab) {
        tab.view?.stopLoading(); tab.view?.onPause()
        tab.loading = false; tab.home = true
        if (current === tab) displayCurrent()
    }
    private fun removeTab(tab: Tab) {
        val index = tabs.indexOf(tab)
        val active = current === tab
        if (active) { current = null; host.setPage(null) }
        tabs.remove(tab)
        tab.view?.let { it.stopLoading(); it.destroy() }; tab.view = null
        if (tabs.isEmpty()) addTab() else if (active) select(tabs[minOf(index, tabs.lastIndex)])
    }
    private fun navigate(tab: Tab, address: String) {
        val url = BrowserUrlPolicy.normalize(address) ?: throw Failure("invalid_url")
        val web = tab.view ?: createView(tab).also { tab.view = it }
        tab.home = false; tab.url = url; tab.failed = false; tab.loading = true; tab.progress = 0
        if (current === tab) displayCurrent()
        web.loadUrl(url)
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    private fun createView(tab: Tab): WebView {
        val id = sessionId
        val web = try { WebView(activity) } catch (_: RuntimeException) { throw Failure("browser_unavailable") }
        fun alive() = sessionId == id && tabs.contains(tab) && tab.view === web
        with(web.settings) {
            javaScriptEnabled = true; domStorageEnabled = true; databaseEnabled = false
            allowFileAccess = false; allowContentAccess = false
            allowFileAccessFromFileURLs = false; allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true; setGeolocationEnabled(false)
            javaScriptCanOpenWindowsAutomatically = false; setSupportMultipleWindows(true)
            mediaPlaybackRequiresUserGesture = true; builtInZoomControls = true; displayZoomControls = false
            useWideViewPort = true; loadWithOverviewMode = true; textZoom = 100; blockNetworkLoads = false
        }
        CookieManager.getInstance().setAcceptCookie(false)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!alive()) return true
                if (BrowserUrlPolicy.normalize(request.url.toString()) != null) return false
                if (request.isForMainFrame) emitError(text(R.string.browser_blocked_link))
                return true
            }
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (BrowserUrlPolicy.normalize(request.url.toString()) != null) null else blockedResponse()
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (!alive()) return
                if (BrowserUrlPolicy.normalize(url) == null) {
                    view.stopLoading(); tab.failed = true; tab.loading = false
                    emitError(text(R.string.browser_blocked_address)); queueState(); return
                }
                tab.url = BrowserUrlPolicy.normalize(url).orEmpty()
                tab.failed = false; tab.loading = true; tab.progress = 0; queueState()
            }
            override fun onPageFinished(view: WebView, url: String) {
                if (!alive()) return
                tab.loading = false
                val valid = BrowserUrlPolicy.normalize(url)
                if (valid != null) tab.url = valid
                if (valid != null && !tab.failed) recordHistory(view.title.orEmpty(), valid)
                queueState()
            }
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                if (alive()) { BrowserUrlPolicy.normalize(url)?.let { tab.url = it }; queueState() }
            }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!alive() || !request.isForMainFrame) return
                tab.failed = true; tab.loading = false; emitError(text(R.string.browser_load_error)); queueState()
            }
            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                if (!alive() || !request.isForMainFrame || error.statusCode < 400) return
                tab.failed = true; emitError(text(R.string.browser_http_error, error.statusCode)); queueState()
            }
            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                if (!alive()) return
                tab.failed = true; tab.loading = false; emitError(text(R.string.browser_ssl_error)); queueState()
            }
            override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String, realm: String) {
                handler.cancel(); if (alive()) emitError(text(R.string.browser_auth_denied))
            }
            override fun onSafeBrowsingHit(view: WebView, request: WebResourceRequest, threatType: Int, response: SafeBrowsingResponse) {
                if (Build.VERSION.SDK_INT >= 27) response.backToSafety(false)
                if (!alive()) return
                tab.failed = true; tab.loading = false; emitError(text(R.string.browser_unsafe)); queueState()
            }
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                if (alive()) { removeTab(tab); emitError(text(R.string.browser_renderer_gone)); queueState() }
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, value: Int) { if (alive()) { tab.progress = value.coerceIn(0,100); queueState() } }
            override fun onReceivedTitle(view: WebView, title: String?) {
                if (alive()) { tab.title = title?.take(160)?.takeIf { it.isNotBlank() } ?: text(R.string.browser_new_tab); queueState() }
            }
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) = callback.invoke(origin, false, false)
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<android.net.Uri>>, parameters: FileChooserParams): Boolean {
                callback.onReceiveValue(null); if (alive()) emitError(text(R.string.browser_upload_unsupported)); return true
            }
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                if (!alive() || !isUserGesture || tabs.size >= MAX_TABS) return false
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                val popup = addTab()
                popup.view = createView(popup); popup.home = false
                displayCurrent()
                transport.webView = popup.view; resultMsg.sendToTarget(); queueState(); return true
            }
            override fun onCloseWindow(window: WebView) { if (alive()) { removeTab(tab); queueState() } }
        }
        web.setDownloadListener { _, _, _, _, _ -> if (alive()) emitError(text(R.string.browser_download_unsupported)) }
        if (paused || current !== tab) web.onPause()
        // No JS/native bridge, injected scripts, local asset handler or document grants are installed here.
        return web
    }

    private fun state(): JSONObject = JSONObject().put("sessionId", sessionId ?: JSONObject.NULL)
        .put("tabs", JSONArray().also { array -> tabs.forEach { tab ->
            val url = if (tab.home) "" else tab.url
            val remote = BrowserUrlPolicy.normalize(tab.url) != null
            array.put(JSONObject().put("id", tab.id).put("title", if (tab.home) text(R.string.browser_new_tab) else tab.title)
                .put("url", url).put("loading", !tab.home && tab.loading).put("progress", if (tab.home) 0 else tab.progress)
                .put("canGoBack", !tab.home)
                .put("canGoForward", if (tab.home) remote else tab.view?.canGoForward() == true)
                .put("home", tab.home).put("bookmarked", url.isNotEmpty() && bookmarks.any { it.url == url }))
        } }).put("activeTabId", current?.id ?: JSONObject.NULL)

    private fun queueState() {
        if (sessionId == null || stateQueued) return
        stateQueued = true
        val id = sessionId
        root.post {
            if (sessionId == id) { stateQueued = false; emit("state") }
        }
    }
    private fun emit(event: String, message: String? = null) {
        val id = sessionId ?: return
        val detail = JSONObject().put("event", event).put("sessionId", id)
        if (event != "error") detail.put("state", state())
        if (message != null) detail.put("message", message.take(1024))
        sendEvent(detail)
    }
    private fun toggleBookmark(tab: Tab) {
        val url = tab.takeUnless { it.home }?.url?.let(BrowserUrlPolicy::normalize) ?: throw Failure("invalid_url")
        val index = bookmarks.indexOfFirst { it.url == url }
        if (index >= 0) bookmarks.removeAt(index) else {
            if (bookmarks.size >= MAX_BOOKMARKS) throw Failure("bookmark_limit")
            bookmarks.add(0, SavedPage(tab.title.take(160), url, System.currentTimeMillis()))
        }
        persist("bookmarks", bookmarks)
    }
    private fun recordHistory(title: String, url: String) {
        history.removeAll { it.url == url }
        history.add(0, SavedPage(title.take(160).ifBlank { url }, url, System.currentTimeMillis()))
        while (history.size > MAX_HISTORY) history.removeAt(history.lastIndex)
        persist("history", history)
    }
    private fun restore(key: String, target: MutableList<SavedPage>, limit: Int) {
        try {
            val array = JSONArray(preferences.getString(key, "[]"))
            for (index in 0 until minOf(array.length(), limit)) {
                val page = array.optJSONObject(index) ?: continue
                val url = BrowserUrlPolicy.normalize(page.optString("url")) ?: continue
                if (target.any { it.url == url }) continue
                target += SavedPage(page.optString("title").take(160).ifBlank { url }, url, page.optLong("time"))
            }
        } catch (_: Exception) { /* Corrupt private metadata must not prevent a new session. */ }
    }
    private fun persist(key: String, source: List<SavedPage>) = preferences.edit().putString(key, JSONArray().also { array -> source.forEach { array.put(it.json()) } }.toString()).apply()
    private fun text(id: Int, vararg arguments: Any): String = browserText.getString(id, *arguments)
    private fun finite(objectValue: JSONObject, key: String): Double {
        val value = objectValue.opt(key)
        if (value !is Number || !value.toDouble().isFinite()) throw Failure("invalid_layout")
        return value.toDouble()
    }
    private fun boolean(objectValue: JSONObject, key: String): Boolean = objectValue.opt(key) as? Boolean ?: throw Failure("invalid_layout")
    private fun coordinate(value: JSONObject, key: String, dimension: Double): Double {
        val number = finite(value, key)
        if (number < -dimension*2 || number > dimension*3) throw Failure("invalid_layout")
        return number
    }
    private fun parseRect(value: JSONObject, width: Double, height: Double, factor: Double, x: Double, y: Double): RectF {
        val left = coordinate(value, "x", width); val top = coordinate(value, "y", height)
        val w = finite(value, "width"); val h = finite(value, "height")
        if (w < 0 || h < 0 || w > width*3 || h > height*3 || w*factor > 16384 || h*factor > 16384) throw Failure("invalid_layout")
        return RectF((left*factor+x).toFloat(), (top*factor+y).toFloat(), ((left+w)*factor+x).toFloat(), ((top+h)*factor+y).toFloat())
    }
    private fun blockedResponse() = WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    companion object { private const val MAX_TABS = 8; private const val MAX_BOOKMARKS = 100; private const val MAX_HISTORY = 300 }
}
