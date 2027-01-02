package com.winoid.desktop

import android.annotation.SuppressLint
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.linbox.apps.browser.FileChooserBus
import com.linbox.apps.browser.HomeBgManager
import com.linbox.apps.browser.BrowserPermissionBus
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Locale

/** Offline desktop host. No general purpose JavascriptInterface or remote WebView pages. */
class MainActivity : ComponentActivity() {
    private lateinit var pvzSurface: PvzGpuController
    private val pvz by lazy { PvzRuntime(applicationContext, pvzSurface) }
    private lateinit var minecraftDisplay: MinecraftNativeDisplay
    private val minecraft by lazy { MinecraftRuntime(applicationContext, minecraftDisplay) }
    private fun openArm64Display() = openArm64Display(true)
    private fun openArm64Display(showWindow: Boolean) = runOnUiThread {
        com.winoid.desktop.apps.x11.integration.X11Integration.captureOnly = !showWindow
        com.winoid.desktop.apps.x11.X11Startup.start(applicationContext)
        if (showWindow) com.winoid.desktop.apps.x11.integration.X11Integration.openWindow()
    }
    private lateinit var linuxDisplay: MinecraftNativeDisplay
    private val linuxApe by lazy { LinuxApeRuntime(applicationContext, ::openArm64Display, linuxDisplay) }
    private lateinit var desktop: WebView
    private lateinit var root: DesktopInputRootLayout
    private lateinit var desktopFilePicker: DesktopFilePicker
    private lateinit var desktopInput: DesktopInputController
    private lateinit var systemServices: AndroidSystemServices
    private lateinit var phoneServices: PhoneServices
    private val androidApps by lazy { AndroidAppsBridge(this) }
    private val wirelessDebug by lazy { WirelessDebugBridge(this) }
    private lateinit var linuxWindows: LinuxWindowController
    private lateinit var appWindows: NativeAppWindowController
    private lateinit var embeddedCamera: EmbeddedCameraController
    private lateinit var desktopMedia: DesktopMediaBridge
    private lateinit var musicController: MusicController
    private lateinit var videoController: NativeVideoController
    private lateinit var startupVideo: StartupVideoController
    private var pendingPhoneUi = false
    private var pendingDialNumber = ""
    private lateinit var storageBridge: StorageBridge
    private lateinit var browserController: ReferenceBrowserController
    private var desktopAlive = false
    private var documentCallback: ValueCallback<Array<Uri>>? = null
    private var allowMultipleDocuments = false
    private val websitePermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        BrowserPermissionBus.onSystemResult(this)
    }
    private val startupRuntimePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        advanceStartupAfterRuntime()
    }
    private var startupPermissionStage = STARTUP_NEW
    private var startupPermissionAttempted = false
    private var localDesktopPageReady = false
    private var startupStorageLaunched = false
    private var backInFlight = false
    private var systemImeVisible = false
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Preparation belongs to the application context and survives Activity recreation.
        Arm64Environment.startPreparing(applicationContext)
        startupPermissionAttempted = getSharedPreferences(STARTUP_PREFS, MODE_PRIVATE).getBoolean(STARTUP_ATTEMPTED, false)
        val restoredStartupStage = savedInstanceState?.getString(STARTUP_STAGE_STATE)
            ?.takeIf { it in setOf(STARTUP_NEW, STARTUP_RUNTIME, STARTUP_STORAGE, STARTUP_COMPLETE) }
        startupPermissionStage = restoredStartupStage ?: if (startupPermissionAttempted) STARTUP_COMPLETE else STARTUP_NEW
        startupStorageLaunched = savedInstanceState?.getBoolean(STARTUP_STORAGE_LAUNCHED, false) == true
        applyDesktopOrientation(getSharedPreferences("desktop_display", MODE_PRIVATE).getString("orientation", "landscape") ?: "landscape")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        root = DesktopInputRootLayout(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(root)
        configureInsets()
        BrowserPermissionBus.launchSystem = { permissions ->
            if (startupPermissionFlowActive()) throw IllegalStateException("picker_busy")
            websitePermission.launch(permissions)
        }
        storageBridge = StorageBridge(this) { nativeUiBusy() }
        if (restoredStartupStage == null) storageBridge.clearStartupSharedAccessPending()
        if (startupPermissionStage == STARTUP_STORAGE && startupStorageLaunched) {
            requestStartupSharedStorage(allowLaunch = false)
        }
        desktopMedia = DesktopMediaBridge(this, storageBridge)
        systemServices = AndroidSystemServices(this) { nativeUiBusy(includeSystem = false) }
        phoneServices = PhoneServices(this) { nativeUiBusy(includePhone = false) }
        DesktopCallService.onIncomingCall = {
            runOnUiThread {
                pendingPhoneUi = true
                if (::startupVideo.isInitialized) startupVideo.finish()
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) deliverPhoneIntent()
            }
        }
        try {
            desktop = com.linbox.apps.browser.ExposedWebView(this)
        } catch (_: RuntimeException) {
            showFailure(R.string.webview_unavailable)
            return
        }
        root.addView(desktop, FrameLayout.LayoutParams(-1, -1))
        desktop.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) DesktopAppearanceState.refreshDesktopWidth(right - left)
        }
        desktopAlive = true
        ApeDownloads.records(this).registerOnSharedPreferenceChangeListener(apeDownloadListener)
        browserController = ReferenceBrowserController(this, root, desktop, ::dispatchBrowserEvent,
            onFocus = { if (::desktopInput.isInitialized) desktopInput.focusBrowser() },
            onHidden = { if (::desktopInput.isInitialized) desktopInput.focusDesktop() })
        embeddedCamera = EmbeddedCameraController(this, root, desktop, { dispatchDesktopEvent("xp:camera", it) },
            onFocus = { if (::desktopInput.isInitialized) desktopInput.focusDesktop() },
            openPermissionSettings = { runCatching {
                startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                true
            }.getOrDefault(false) })
        // Create video below native music/desktop lyrics; lyric handles must stay on top.
        videoController = NativeVideoController(this, root, desktop, { dispatchDesktopEvent("xp:video", it) },
            resolveVideo = desktopMedia::resolveVideo,
            nativeUiBusy = { nativeUiBusy(includeVideo = false) },
            onFocus = { if (::desktopInput.isInitialized) desktopInput.focusDesktop() },
            onPlaybackStart = {
                com.anwindmusic.music.MusicEngineHolder.peek()?.let { engine ->
                    if (engine.isPlaying) engine.toggle()
                }
            })
        musicController = MusicController(this, root, desktop, { dispatchDesktopEvent("xp:music", it) },
            onFocus = { if (::desktopInput.isInitialized) desktopInput.focusDesktop() },
            resolveAudio = desktopMedia::resolveAudio,
            nativeUiBusy = { nativeUiBusy(includeMusic = false) })
        appWindows = NativeAppWindowController(this, root, desktop, wirelessDebug) { dispatchDesktopEvent("xp:appwindow", it) }
        linuxWindows = LinuxWindowController(this, root, desktop) { dispatchDesktopEvent("xp:linux", it) }
        pvzSurface = PvzGpuController(this, root, desktop)
        minecraftDisplay = MinecraftNativeDisplay(this, root, desktop)
        linuxDisplay = MinecraftNativeDisplay(this, root, desktop)
        desktopInput = DesktopInputController(this, root, desktop, browserController, appWindows, linuxWindows, ::trustedDesktop)
        desktopFilePicker = DesktopFilePicker(this, ::dispatchDesktopEvent)
        configureDesktop()
        // Compose browser/modal callbacks take precedence over the desktop fallback.
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = delegateBack()
        })
        // Always start from bundled code; never restore a possibly untrusted WebView history.
        acceptPhoneIntent(intent)
        startupVideo = StartupVideoController(this, root) {
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) && hasWindowFocus()) {
                desktopInput.resume()
            }
            maybeStartStartupPermissionFlow()
        }
        root.routeNativeTouches = ::startupVideoShowing
        // Do not replay on Activity restoration, or hold a dial/call entry behind an animation.
        if (savedInstanceState == null && !priorityPhoneEntry()) {
            desktopInput.pause()
            startupVideo.start()
        }
        desktop.loadUrl(START_URL)
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    private fun configureDesktop() {
        val assets = WebViewAssetLoader.Builder()
            .setHttpAllowed(false)
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        with(desktop.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            blockNetworkLoads = true
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mediaPlaybackRequiresUserGesture = true
            setGeolocationEnabled(false)
            cacheMode = WebSettings.LOAD_NO_CACHE
            builtInZoomControls = false
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            textZoom = 100
            if (Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
        }
        CookieManager.getInstance().setAcceptCookie(false)
        CookieManager.getInstance().setAcceptThirdPartyCookies(desktop, false)
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        desktop.setBackgroundColor(Color.BLACK)
        desktop.isFocusable = true
        desktop.isFocusableInTouchMode = true
        desktop.overScrollMode = View.OVER_SCROLL_NEVER
        // Leave mouse/secondary-button/wheel and hardware keyboard events to Chromium.
        // The local desktop handles standard pointer, contextmenu and wheel DOM events.
        desktop.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                localDesktopPageReady = false
                pvz.reset()
                minecraft.reset()
                linuxApe.reset()
                // A desktop reload must never inherit remote views or a previous document's session.
                if (::desktopFilePicker.isInitialized) desktopFilePicker.cancel()
                browserController.destroySession()
                if (::linuxWindows.isInitialized) linuxWindows.destroySession()
                if (::appWindows.isInitialized) appWindows.destroySession()
                if (::embeddedCamera.isInitialized) embeddedCamera.destroySession()
                if (::musicController.isInitialized) musicController.destroySession()
                if (::videoController.isInitialized) videoController.destroySession()
                if (::desktopMedia.isInitialized) desktopMedia.resetSession()
                if (::phoneServices.isInitialized) phoneServices.onDesktopReload()
                if (::systemServices.isInitialized) systemServices.cancelPending()
                if (::desktopInput.isInitialized) desktopInput.onDesktopReload()
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (isLocalAsset(Uri.parse(url))) {
                    localDesktopPageReady = true
                    // Older WebView providers may lack WEB_MESSAGE_LISTENER.
                    if (startupVideo.awaitingTheme && trustedDesktop()) {
                        view.evaluateJavascript("window.XP?.win12?.active === true") { value ->
                            startupVideo.playForTheme(value == "true")
                        }
                    }
                    deliverPhoneIntent()
                    maybeStartStartupPermissionFlow()
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return request.url.toString() !in setOf(
                    "$ORIGIN/assets/www/ape-runner.html", "about:blank", "about:srcdoc"
                )
                if (isLocalAsset(request.url)) return false
                if (request.isForMainFrame && request.hasGesture() && isExternalHttps(request.url)) {
                    openExternal(request.url)
                }
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                desktopMedia.intercept(request)?.let { return it }
                if (!isLocalAsset(request.url)) return blockedResponse()
                if (request.url.path == "/assets/www/ape-pvz/frame") {
                    if (request.isForMainFrame || request.method != "GET" ||
                        request.requestHeaders.none { it.key.equals("X-Winoid-APE", true) && it.value == "1" }) return blockedResponse()
                    return pvz.frame(request.url.getQueryParameter("id"), request.url.getQueryParameter("last")) ?: blockedResponse(404)
                }
                if (request.url.path == "/assets/www/ape-minecraft/frame") {
                    if (request.isForMainFrame || request.method != "GET" ||
                        request.requestHeaders.none { it.key.equals("X-Winoid-APE", true) && it.value == "1" }) return blockedResponse()
                    return minecraft.frame(request.url.getQueryParameter("id"), request.url.getQueryParameter("last")) ?: blockedResponse(404)
                }
                if (request.url.path?.startsWith("/assets/www/ape-downloads/") == true) {
                    if (request.isForMainFrame || request.method != "GET" ||
                        request.requestHeaders.none { it.key.equals("X-Winoid-APE", true) && it.value == "1" }) return blockedResponse()
                    return ApeDownloads.fetch(applicationContext, request.url.path!!.removePrefix("/assets/www/ape-downloads/"))
                        ?: blockedResponse(404)
                }
                if (request.url.path?.startsWith("/assets/www/ape-remote/") == true) {
                    if (request.isForMainFrame || request.method != "GET") return blockedResponse()
                    return ApeShop.fetch(request.url.path!!.removePrefix("/assets/www/ape-remote/"))
                        ?: blockedResponse(404)
                }
                val response = assets.shouldInterceptRequest(request.url) ?: return blockedResponse(404)
                // Only the opaque-origin APE frame can run packaged inline scripts.
                if (request.url.toString() == "$ORIGIN/assets/www/ape-runner.html") {
                    if (request.isForMainFrame) return blockedResponse()
                    response.responseHeaders = mapOf("Content-Security-Policy" to
                        "sandbox allow-scripts; default-src 'none'; script-src 'unsafe-inline' 'wasm-unsafe-eval' data:; style-src 'unsafe-inline' data:; img-src data: blob:; media-src data: blob:; font-src data:; frame-src about:; base-uri 'none'; form-action 'none'")
                    return response
                }
                // Defense in depth: scripts must be bundled files; desktop styling uses inline CSS.
                response.responseHeaders = (response.responseHeaders ?: emptyMap()) + mapOf(
                    "Content-Security-Policy" to "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; media-src 'self' blob: data:; font-src 'self' data:; connect-src 'self'; object-src 'none'; frame-src $ORIGIN/assets/www/ape-runner.html; base-uri 'none'; form-action 'none'",
                    "X-Content-Type-Options" to "nosniff",
                    "Referrer-Policy" to "no-referrer"
                )
                return response
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                if (request.isForMainFrame && request.url.toString() == START_URL) {
                    showFailure(R.string.desktop_unavailable)
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                pvz.reset()
                minecraft.reset()
                linuxApe.reset()
                if (::desktopInput.isInitialized) desktopInput.pause()
                if (::systemServices.isInitialized) systemServices.cancelPending()
                if (::embeddedCamera.isInitialized) embeddedCamera.destroySession()
                if (::musicController.isInitialized) musicController.destroySession()
                if (::videoController.isInitialized) videoController.destroySession()
                if (::desktopMedia.isInitialized) desktopMedia.resetSession()
                if (::phoneServices.isInitialized) phoneServices.onDesktopReload()
                if (::desktopFilePicker.isInitialized) desktopFilePicker.cancel()
                desktopAlive = false
                browserController.destroySession()
                if (::appWindows.isInitialized) appWindows.destroySession()
                cancelDocumentSelection()
                root.removeView(view)
                view.destroy()
                showFailure(R.string.webview_unavailable)
                return true
            }
        }
        desktop.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: android.webkit.GeolocationPermissions.Callback) {
                callback.invoke(origin, false, false)
            }

            override fun onShowFileChooser(
                view: WebView, callback: ValueCallback<Array<Uri>>, parameters: FileChooserParams
            ): Boolean {
                cancelDocumentSelection()
                if (nativeUiBusy() || !isLocalAsset(Uri.parse(view.url ?: "")) ||
                    parameters.mode !in setOf(FileChooserParams.MODE_OPEN, FileChooserParams.MODE_OPEN_MULTIPLE)
                ) {
                    callback.onReceiveValue(null)
                    return true
                }
                documentCallback = callback
                allowMultipleDocuments = parameters.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                val types = desktopPickerTypes(parameters.acceptTypes.toList(), MIME_PATTERN)
                val title = if (types == listOf(".ape")) "选择 APE 安装包" else "导入文件"
                DesktopFilePickerBus.open(types.toTypedArray(), allowMultipleDocuments, title) { selected ->
                    val current = documentCallback
                    documentCallback = null
                    current?.onReceiveValue(selected)
                }
                return true
            }
        }
        desktop.setDownloadListener { _, _, _, _, _ ->
            // Deliberately no arbitrary downloads, external storage writes or blob export.
            notice(R.string.unsupported_action)
        }
        installTrustedBridge()
    }

    private fun installTrustedBridge() {
        // Older WebView providers stay usable without a bridge; never fall back to
        // addJavascriptInterface, which cannot restrict calls to the trusted main frame.
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        WebViewCompat.addWebMessageListener(desktop, "WinoidNative", setOf(ORIGIN)) {
                _, message: WebMessageCompat, source: Uri, mainFrame: Boolean, reply: JavaScriptReplyProxy ->
            if (mainFrame && message.type == WebMessageCompat.TYPE_STRING &&
                isTrustedOrigin(source) && trustedDesktop()
            ) {
                handleNativeMessage(message.data, reply)
            }
        }
    }

    private fun handleNativeMessage(raw: String?, reply: JavaScriptReplyProxy) {
        if (raw == null || raw.length > MAX_EXPORT_BASE64 + 4096) return
        var requestId = ""
        var type = ""
        try {
            val message = JSONObject(raw)
            requestId = message.optString("requestId").take(128)
            type = message.optString("type")
            val limit = if ((type == "musicOpen" || type == "video" && message.optString("action") == "open") && message.optString("source") == "virtual") MAX_EXPORT_BASE64 + 4096
                else if (type in setOf("apePvz", "apeMinecraft", "apeLinux") && message.optString("action") == "chunk") 800 * 1024
                else if (type == "apeLinux") 16 * 1024
                else if (type in setOf("apeDownload", "browser", "browserLayout", "cameraLayout", "musicLayout", "videoLayout", "appWindowLayout", "linuxLayout", "apePvzLayout", "apeMinecraftLayout", "apeLinuxLayout", "phone")) 16 * 1024 else 4096
            if (type != "exportFile" && raw.length > limit) {
                respond(reply, requestId, type, false, error = "invalid_request")
                return
            }
            if (startupPermissionFlowActive() && startupRequestLaunchesSystemUi(type, message)) {
                respond(reply, requestId, type, false, error = "picker_busy")
                return
            }
            if (type == "camera" && message.optString("action") == "start" && nativeUiBusy()) {
                respond(reply, requestId, type, false, error = "picker_busy")
                return
            }
            if (desktopFilePicker.handle(type, message, requestId, reply)) return
            if (embeddedCamera.handle(type, message, requestId, reply)) return
            if (musicController.handle(type, message, requestId, reply)) return
            if (videoController.handle(type, message, requestId, reply)) return
            if (desktopMedia.handle(type, message, requestId, reply)) return
            if (phoneServices.handle(type, message, requestId, reply)) return
            if (systemServices.handle(type, message, requestId, reply)) return
            if (linuxWindows.handle(type, message, requestId, reply)) return
            if (appWindows.handle(type, message, requestId, reply)) return
            if (androidApps.handle(type, message, requestId, reply)) return
            if (wirelessDebug.handle(type, message, requestId, reply)) return
            if (storageBridge.handle(type, message, requestId, reply)) return
            when (type) {
                "desktopAppearance" -> {
                    startupVideo.playForTheme(message.optString("theme") == "win12")
                    val orientation = message.optString("orientation", "landscape")
                    require(orientation in setOf("landscape", "reverseLandscape", "portrait", "auto")) { "invalid_appearance" }
                    val data = DesktopAppearanceState.update(message, desktop.width)
                    applyDesktopOrientation(orientation)
                    respond(reply, requestId, type, true, data)
                }
                "desktopInput" -> {
                    val data = desktopInput.handle(message)
                    if (requestId.isNotBlank()) respond(reply, requestId, type, true, data)
                }
                "getDeviceInfo" -> respond(reply, requestId, type, true, JSONObject().apply {
                    put("platform", "Android")
                    put("bundlePvz", BuildConfig.BUNDLE_PVZ)
                    put("trustedPointer", WebViewMouseInput.isSupported())
                    put("sdkInt", Build.VERSION.SDK_INT)
                    put("release", Build.VERSION.RELEASE)
                    put("manufacturer", Build.MANUFACTURER)
                    put("model", Build.MODEL)
                    put("language", Locale.getDefault().toLanguageTag())
                    put("versionName", BuildConfig.VERSION_NAME)
                })
                "browser", "browserLayout", "browserInput" -> {
                    try {
                        if (type == "browser" && message.optString("action") == "attach" &&
                            nativeUiBusy()) {
                            throw ReferenceBrowserController.Failure("picker_busy")
                        }
                        val data = when (type) {
                            "browserLayout" -> browserController.layout(message)
                            "browserInput" -> browserController.input(message)
                            else -> browserController.handle(message)
                        }
                        respond(reply, requestId, type, true, data)
                    } catch (failure: ReferenceBrowserController.Failure) {
                        respond(reply, requestId, type, false, error = failure.code)
                        // Stale callers cannot inject an error into a new session.
                        if (failure.code != "stale_session") browserController.emitError(failure.code)
                    }
                }
                "arm64Runtime" -> if (message.optString("action") == "importDriver") {
                    DesktopFilePickerBus.openHandler?.invoke(arrayOf("*/*"), false, "导入 ARM64 Bionic Vulkan 驱动（ZIP / TZST）") { uris ->
                        if (uris.isNullOrEmpty()) respond(reply, requestId, type, true, Arm64Environment.state(applicationContext).put("cancelled", true))
                        else kotlin.concurrent.thread(name="GpuDriverImport") {
                            val result=runCatching { GpuDriverStore.install(applicationContext,uris[0]); Arm64Environment.state(applicationContext) }
                            runOnUiThread { respond(reply,requestId,type,result.isSuccess,result.getOrNull(),result.exceptionOrNull()?.message) }
                        }
                    } ?: respond(reply,requestId,type,false,error="picker_unavailable")
                } else Arm64Environment.handle(applicationContext, message, ::openArm64Display) { data, error ->
                    runOnUiThread { respond(reply, requestId, type, error == null, data, error) }
                }
                "apePvzLayout" -> {
                    pvzSurface.layout(message)
                    respond(reply, requestId, type, true, JSONObject())
                }
                "apePvz" -> pvz.handle(message) { data, error ->
                    runOnUiThread { respond(reply, requestId, type, error == null, data, error) }
                }
                "apeMinecraftLayout" -> {
                    minecraftDisplay.layout(message)
                    respond(reply, requestId, type, true, JSONObject())
                }
                "apeMinecraft" -> minecraft.handle(message) { data, error ->
                    runOnUiThread { respond(reply, requestId, type, error == null, data, error) }
                }
                "apeLinuxLayout" -> {
                    linuxDisplay.layout(message)
                    respond(reply, requestId, type, true, JSONObject())
                }
                "apeLinux" -> linuxApe.handle(message) { data, error ->
                    runOnUiThread { respond(reply, requestId, type, error == null, data, error) }
                }
                "apeDownload" -> {
                    val url = BrowserUrlPolicy.normalize(message.optString("url"))
                    if (url == null) respond(reply, requestId, type, false, error = "invalid_url")
                    else {
                        ApeDownloads.enqueue(url, message.optJSONObject("expected"))
                        respond(reply, requestId, type, true, JSONObject())
                    }
                }
                "openBrowser" -> respond(reply, requestId, type, false, error = "unsupported_action")
                "openExternal" -> {
                    val uri = Uri.parse(message.optString("url"))
                    val opened = isExternalHttps(uri) && openExternal(uri)
                    respond(reply, requestId, type, opened, error = if (opened) null else "https_link_unavailable")
                }
                "openSystemApp" -> {
                    val intent = systemIntent(message.optString("app"), message.optString("url"))
                    val opened = intent != null && launchIntent(intent)
                    respond(reply, requestId, type, opened, error = if (opened) null else "system_app_unavailable")
                }
                "exportFile" -> beginExport(message, requestId, reply)
                "closeApp" -> {
                    if (!message.optBoolean("confirm", false)) {
                        respond(reply, requestId, type, false, error = "confirmation_required")
                    } else {
                        respond(reply, requestId, type, true)
                        finish()
                    }
                }
                else -> respond(reply, requestId, type, false, error = "unsupported_action")
            }
        } catch (_: Exception) {
            respond(reply, requestId, type, false, error = "invalid_request")
        }
    }

    private fun applyDesktopOrientation(value: String) {
        val orientation = when (value) {
            "reverseLandscape" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            "portrait" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "auto" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        if (requestedOrientation != orientation) requestedOrientation = orientation
        val preferences = getSharedPreferences("desktop_display", MODE_PRIVATE)
        if (preferences.getString("orientation", "landscape") != value) {
            preferences.edit().putString("orientation", value).apply()
        }
    }

    private fun beginExport(message: JSONObject, requestId: String, reply: JavaScriptReplyProxy) {
        if (nativeUiBusy()) {
            respond(reply, requestId, "exportFile", false, error = "picker_busy")
            return
        }
        val name = message.optString("name").trim()
        val mime = message.optString("mime", "application/octet-stream")
        val encoded = message.optString("base64")
        if (name.isBlank() || name.length > 120 || name.any { it == '/' || it == '\\' || it.code < 32 } ||
            name == "." || name == ".." || !MIME_PATTERN.matches(mime) || mime.contains('*') ||
            encoded.length > MAX_EXPORT_BASE64
        ) {
            respond(reply, requestId, "exportFile", false, error = "invalid_export")
            return
        }
        val bytes = try {
            android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
        } catch (_: IllegalArgumentException) {
            respond(reply, requestId, "exportFile", false, error = "invalid_export")
            return
        }
        if (bytes.size > MAX_EXPORT_BYTES) {
            respond(reply, requestId, "exportFile", false, error = "invalid_export")
            return
        }
        DesktopFilePickerBus.save(name, mime, bytes) { uri ->
            respond(reply, requestId, "exportFile", uri != null,
                if (uri != null) JSONObject().put("name", name).put("size", bytes.size) else null,
                if (uri == null) "cancelled" else null)
        }
    }

    private fun respond(
        reply: JavaScriptReplyProxy, requestId: String, type: String, ok: Boolean,
        data: JSONObject? = null, error: String? = null
    ) {
        try {
            reply.postMessage(JSONObject().apply {
                put("requestId", requestId)
                put("type", type)
                put("ok", ok)
                if (data != null) put("data", data)
                if (error != null) put("error", error)
            }.toString())
        } catch (_: RuntimeException) {
            // The document may have been destroyed while a native activity was opening.
        }
    }

    private fun systemIntent(app: String, url: String): Intent? = when (app) {
        "dialer" -> Intent(Intent.ACTION_DIAL, Uri.parse("tel:"))
        "settings" -> Intent(Settings.ACTION_SETTINGS)
        "wifi" -> Intent(Settings.ACTION_WIFI_SETTINGS)
        "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        "display" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
        "sound" -> Intent(Settings.ACTION_SOUND_SETTINGS)
        "browser" -> Uri.parse(url).takeIf(::isExternalHttps)?.let {
            Intent(Intent.ACTION_VIEW, it).addCategory(Intent.CATEGORY_BROWSABLE)
        }
        "camera" -> Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        "calendar" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR)
        "calculator" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR)
        "contacts" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CONTACTS)
        "gallery" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_GALLERY)
        "messages" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING)
        else -> null
    }

    private fun openExternal(uri: Uri): Boolean = isExternalHttps(uri) && launchIntent(
        Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
    )

    private fun launchIntent(intent: Intent): Boolean = try {
        // Direct dispatch avoids broad package visibility queries; no arbitrary URI intent parser.
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        notice(R.string.unsupported_action)
        false
    } catch (_: SecurityException) {
        notice(R.string.unsupported_action)
        false
    }

    private fun trustedDesktop(): Boolean = desktopAlive && ::desktop.isInitialized &&
        desktop.parent === root && desktop.url == START_URL

    private fun dispatchBrowserEvent(detail: JSONObject) {
        if (!trustedDesktop()) return
        // The entire payload is a quoted JSON string; titles/URLs never become executable source.
        val jsonString = JSONObject.quote(detail.toString()).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        desktop.evaluateJavascript(
            "window.dispatchEvent(new CustomEvent('xp:browser',{detail:JSON.parse($jsonString)}));", null
        )
    }

    // androidx.core 1.13.1 restricts its internal ComponentActivity class, which makes
    // Lint flag this inherited public Activity callback and its required super call.
    // Intercept before focused-view dispatch so loading app windows cannot type into
    // the previous desktop editor; leave system keys on the normal Activity path.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (::appWindows.isInitialized && ::desktopInput.isInitialized && appWindows.hasInputSession()) {
            val code = event.keyCode
            if (code == android.view.KeyEvent.KEYCODE_META_LEFT || code == android.view.KeyEvent.KEYCODE_META_RIGHT) {
                desktopInput.key(event); return true
            }
            if (code !in setOf(android.view.KeyEvent.KEYCODE_BACK, android.view.KeyEvent.KEYCODE_VOLUME_UP,
                    android.view.KeyEvent.KEYCODE_VOLUME_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_MUTE,
                    android.view.KeyEvent.KEYCODE_POWER, android.view.KeyEvent.KEYCODE_APP_SWITCH)) {
                appWindows.dispatchGlobalKey(event)
                return true // Loading/failed app windows must not type into a stale desktop editor.
            }
        }
        if (::linuxWindows.isInitialized && linuxWindows.hasInputSession() && event.keyCode !in setOf(
                android.view.KeyEvent.KEYCODE_BACK, android.view.KeyEvent.KEYCODE_VOLUME_UP,
                android.view.KeyEvent.KEYCODE_VOLUME_DOWN, android.view.KeyEvent.KEYCODE_POWER)) {
            linuxWindows.dispatchGlobalKey(event)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun delegateBack() {
        if (startupVideoShowing()) {
            startupVideo.finish()
            return
        }
        if (!trustedDesktop() || backInFlight) return
        backInFlight = true
        desktop.evaluateJavascript(
            "(function(){try{return window.XP?.handleBack?.() !== false && typeof window.XP?.handleBack === 'function';}catch(e){return false;}})();"
        ) { result ->
            backInFlight = false
            if (result != "true") notice(R.string.back_to_desktop)
        }
        desktop.postDelayed({ backInFlight = false }, 1000)
    }

    @Suppress("DEPRECATION")
    private fun configureInsets() {
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val imeType = androidx.core.view.WindowInsetsCompat.Type.ime()
            val imeVisible = insets.isVisible(imeType)
            // Keep the root/WebView viewport fixed while IME and navigation bars
            // appear together. System bars may overlay the desktop; resizing/padding
            // the root here can move browser inputs and trigger a transient focus loss.
            val left = 0
            val right = 0
            val bottom = 0
            if (view.paddingLeft != left || view.paddingRight != right || view.paddingBottom != bottom) {
                view.setPadding(left, view.paddingTop, right, bottom)
            }
            if (systemImeVisible != imeVisible) {
                systemImeVisible = imeVisible
                if (!imeVisible) com.linbox.core.input.VirtualKeyboardController.hide()
                view.post { hideSystemBars() }
            }
            insets
        }
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        hideSystemBars()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let {
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (systemImeVisible) {
                    it.hide(WindowInsets.Type.statusBars())
                    it.show(WindowInsets.Type.navigationBars())
                } else it.hide(WindowInsets.Type.systemBars())
            }
        } else {
            val layout = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            window.decorView.systemUiVisibility = if (systemImeVisible) layout else layout or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        }
    }

    private fun startupPermissionFlowActive(): Boolean =
        startupPermissionStage == STARTUP_RUNTIME || startupPermissionStage == STARTUP_STORAGE

    private fun startupRequestLaunchesSystemUi(type: String, message: JSONObject): Boolean = when (type) {
        "phone" -> message.optString("action") in setOf("permissions", "callRole")
        "camera" -> message.optString("action") in setOf("start", "permissionSettings")
        "music" -> message.optString("action") in setOf("requestAudioPermission", "pickAudio")
        "video" -> message.optString("action") in setOf("pick", "pickDocument", "pickSubtitle")
        "storageAllFiles", "storageConnect", "exportFile", "openExternal", "openSystemApp",
        "systemCamera", "systemDial", "systemSms", "systemEmail", "systemPhotoOpen", "systemAction" -> true
        else -> false
    }

    private fun startupVideoShowing(): Boolean = ::startupVideo.isInitialized && startupVideo.isShowing

    private fun priorityPhoneEntry(): Boolean = pendingPhoneUi || intent?.action == Intent.ACTION_DIAL ||
        intent?.getBooleanExtra("phoneUi", false) == true ||
        (DesktopCallService.snapshot().optJSONArray("calls")?.length() ?: 0) > 0

    private fun maybeStartStartupPermissionFlow() {
        if (startupVideoShowing() || !localDesktopPageReady || !trustedDesktop() ||
            !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        // A call/dial intent must reach the phone UI without unrelated first-run dialogs.
        if (priorityPhoneEntry()) return
        if (startupPermissionStage == STARTUP_STORAGE) {
            requestStartupSharedStorage()
            return
        }
        if (startupPermissionStage != STARTUP_NEW || nativeUiBusy(includeStartup = false)) return
        val preferences = getSharedPreferences(STARTUP_PREFS, MODE_PRIVATE)
        if (startupPermissionAttempted || preferences.getBoolean(STARTUP_ATTEMPTED, false)) {
            startupPermissionAttempted = true
            startupPermissionStage = STARTUP_COMPLETE
            return
        }
        if (!preferences.edit().putBoolean(STARTUP_ATTEMPTED, true).commit()) return
        startupPermissionAttempted = true
        startupPermissionStage = STARTUP_RUNTIME
        val missing = StartupPermissionPolicy.runtimePermissions(Build.VERSION.SDK_INT)
            .filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) {
            advanceStartupAfterRuntime()
            return
        }
        getSharedPreferences("desktop-permission-history", MODE_PRIVATE).edit().apply {
            missing.forEach { putBoolean(it, true) }
        }.apply()
        try { startupRuntimePermissions.launch(missing.toTypedArray()) }
        catch (_: RuntimeException) { advanceStartupAfterRuntime() }
    }

    private fun advanceStartupAfterRuntime() {
        if (startupPermissionStage != STARTUP_RUNTIME) return
        startupPermissionStage = if (StartupPermissionPolicy.needsAllFilesSettings(Build.VERSION.SDK_INT)) {
            STARTUP_STORAGE
        } else STARTUP_COMPLETE
        maybeStartStartupPermissionFlow()
    }

    private fun requestStartupSharedStorage(allowLaunch: Boolean = true) {
        if (startupPermissionStage != STARTUP_STORAGE || !::storageBridge.isInitialized) return
        if (startupStorageLaunched && allowLaunch) return
        if (allowLaunch) startupStorageLaunched = true
        storageBridge.requestStartupSharedAccess({
            runOnUiThread {
                if (startupPermissionStage == STARTUP_STORAGE) startupPermissionStage = STARTUP_COMPLETE
                startupStorageLaunched = false
            }
        }, allowLaunch)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STARTUP_STAGE_STATE, startupPermissionStage)
        outState.putBoolean(STARTUP_STORAGE_LAUNCHED, startupStorageLaunched)
        super.onSaveInstanceState(outState)
    }

    private fun isImeActive(): Boolean = systemImeVisible ||
        androidx.core.view.ViewCompat.getRootWindowInsets(root)
            ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true ||
        (::desktop.isInitialized && (desktop as? com.linbox.apps.browser.ExposedWebView)?.hasExplicitIme() == true)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        val imeActive = isImeActive()
        // Android may transfer window focus while raising the keyboard/navigation
        // bar. Do not pause the desktop or hide its IME in that transient interval.
        if (BrowserImeFocusPolicy.shouldPauseDesktop(hasFocus, imeActive) && ::desktopInput.isInitialized) desktopInput.pause()
        if (hasFocus && ::desktopInput.isInitialized && !startupVideoShowing()) desktopInput.resume()
        if (::browserController.isInitialized) browserController.onWindowFocusChanged(
            hasFocus,
            preserveInput = BrowserImeFocusPolicy.shouldPreserveBrowserInput(hasFocus, imeActive)
        )
        if (::musicController.isInitialized) musicController.onWindowFocusChanged(hasFocus)
        if (::linuxWindows.isInitialized) linuxWindows.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBars()
            maybeStartStartupPermissionFlow()
        }
    }

    override fun onResume() {
        super.onResume()
        pvz.foreground = true
        minecraft.foreground = true
        if (::minecraftDisplay.isInitialized) minecraftDisplay.setPaused(false)
        if (::linuxDisplay.isInitialized) linuxDisplay.setPaused(false)
        DesktopAppearanceState.activation++
        wirelessDebug.onResume()
        if (::desktop.isInitialized && desktop.parent != null) desktop.onResume()
        if (::browserController.isInitialized) browserController.onResume()
        if (::embeddedCamera.isInitialized) embeddedCamera.onResume()
        if (::musicController.isInitialized) musicController.onResume()
        if (::videoController.isInitialized) videoController.onResume()
        if (::appWindows.isInitialized) appWindows.onResume()
        if (::linuxWindows.isInitialized) linuxWindows.onResume()
        maybeStartStartupPermissionFlow()
        deliverPhoneIntent()
        if (::desktopInput.isInitialized && !startupVideoShowing()) desktopInput.resume()
        hideSystemBars()
    }

    override fun onPostResume() {
        super.onPostResume()
        maybeStartStartupPermissionFlow()
    }

    override fun onPause() {
        pvz.foreground = false
        minecraft.foreground = false
        if (::minecraftDisplay.isInitialized) minecraftDisplay.setPaused(true)
        if (::linuxDisplay.isInitialized) linuxDisplay.setPaused(true)
        if (::startupVideo.isInitialized) startupVideo.finish(notify = false)
        wirelessDebug.onPause()
        if (::phoneServices.isInitialized) phoneServices.pause()
        if (::embeddedCamera.isInitialized) embeddedCamera.onPause()
        if (::musicController.isInitialized) musicController.onPause()
        if (::videoController.isInitialized) videoController.onPause()
        if (::appWindows.isInitialized) appWindows.onPause()
        if (::linuxWindows.isInitialized) linuxWindows.onPause()
        if (::desktopInput.isInitialized) desktopInput.pause()
        if (::browserController.isInitialized) browserController.onPause()
        if (::desktop.isInitialized && desktop.parent != null) desktop.onPause()
        super.onPause()
    }

    @Deprecated("Legacy activity result API is intentionally scoped to one document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (::storageBridge.isInitialized && storageBridge.onActivityResult(requestCode, resultCode, data)) return
    }

    private fun cancelDocumentSelection() {
        documentCallback?.onReceiveValue(null)
        documentCallback = null
    }

    private fun showFailure(message: Int) {
        if (::startupVideo.isInitialized) startupVideo.finish(notify = false)
        root.addView(TextView(this).apply {
            setText(message)
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.BLACK)
            textSize = 18f
            gravity = android.view.Gravity.CENTER
            setPadding(32, 32, 32, 32)
        }, FrameLayout.LayoutParams(-1, -1))
    }

    private fun nativeUiBusy(includeSystem: Boolean = true, includePhone: Boolean = true, includeMusic: Boolean = true, includeStartup: Boolean = true, includeVideo: Boolean = true): Boolean =
        (includeStartup && (startupPermissionFlowActive() || startupVideoShowing())) || BrowserPermissionBus.isRequestingSystemPermission ||
        documentCallback != null || FileChooserBus.isPicking ||
            (::desktopFilePicker.isInitialized && desktopFilePicker.isPicking) ||
            (::storageBridge.isInitialized && storageBridge.isPicking) ||
            (includeSystem && ::systemServices.isInitialized && systemServices.isBusy) ||
            (includePhone && ::phoneServices.isInitialized && phoneServices.isBusy) ||
            (::embeddedCamera.isInitialized && embeddedCamera.isBusy) ||
            (includeMusic && ::musicController.isInitialized && musicController.isBusy) ||
            (includeVideo && ::videoController.isInitialized && videoController.isBusy)

    private fun dispatchDesktopEvent(name: String, detail: JSONObject) {
        if (!trustedDesktop()) return
        val encoded = JSONObject.quote(detail.toString()).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        desktop.evaluateJavascript("window.dispatchEvent(new CustomEvent('$name',{detail:JSON.parse($encoded)}));", null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptPhoneIntent(intent)
        com.winoid.desktop.apps.x11.integration.X11Integration.handleIntent(intent)
        deliverPhoneIntent()
    }

    private fun acceptPhoneIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_DIAL || intent?.getBooleanExtra("phoneUi", false) == true) {
            pendingPhoneUi = true
            pendingDialNumber = intent.data?.takeIf { it.scheme == "tel" }?.schemeSpecificPart?.take(64) ?: ""
        }
    }

    private fun deliverPhoneIntent() {
        if (!pendingPhoneUi) return
        if (::startupVideo.isInitialized) startupVideo.finish()
        if (!trustedDesktop()) return
        dispatchDesktopEvent("xp:phone", JSONObject().put("event", "openDialer").put("number", pendingDialNumber))
        pendingPhoneUi = false
        pendingDialNumber = ""
    }

    private fun notice(message: Int) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private val apeDownloadListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        if (trustedDesktop()) dispatchDesktopEvent("xp:ape-downloaded", JSONObject())
    }

    override fun onDestroy() {
        if (::pvzSurface.isInitialized) { pvz.destroy(); pvzSurface.destroy() }
        if (::minecraftDisplay.isInitialized) { minecraft.destroy(); minecraftDisplay.destroy() }
        if (::linuxDisplay.isInitialized) { linuxApe.destroy(); linuxDisplay.destroy() }
        ApeDownloads.records(this).unregisterOnSharedPreferenceChangeListener(apeDownloadListener)
        if (::startupVideo.isInitialized) startupVideo.finish(notify = false)
        BrowserPermissionBus.cancel()
        BrowserPermissionBus.launchSystem = null
        FileChooserBus.cancel()
        FileChooserBus.launcher = null
        HomeBgManager.pickerLauncher = null
        desktopAlive = false
        if (::desktopFilePicker.isInitialized) desktopFilePicker.destroy()
        if (::desktopInput.isInitialized) desktopInput.destroy()
        if (::browserController.isInitialized) browserController.destroy()
        if (::systemServices.isInitialized) systemServices.destroy()
        DesktopCallService.onIncomingCall = null
        if (::phoneServices.isInitialized) phoneServices.destroy()
        if (::embeddedCamera.isInitialized) embeddedCamera.destroy()
        if (::musicController.isInitialized) musicController.destroy()
        if (::videoController.isInitialized) videoController.destroy()
        if (::desktopMedia.isInitialized) desktopMedia.destroy()
        androidApps.destroy()
        if (::appWindows.isInitialized) appWindows.destroy()
        if (::linuxWindows.isInitialized) linuxWindows.destroy()
        wirelessDebug.close()
        if (::storageBridge.isInitialized) storageBridge.destroy()
        cancelDocumentSelection()
        if (::desktop.isInitialized && desktop.parent != null) {
            root.removeView(desktop)
            desktop.stopLoading()
            desktop.destroy()
        }
        super.onDestroy()
    }

    private fun isTrustedOrigin(uri: Uri): Boolean =
        uri.scheme == "https" && uri.host == ASSET_HOST && uri.port == -1 && uri.userInfo == null

    private fun isLocalAsset(uri: Uri): Boolean = isTrustedOrigin(uri) &&
        uri.path?.startsWith("/assets/www/") == true

    private fun isExternalHttps(uri: Uri): Boolean = uri.scheme == "https" &&
        !uri.host.isNullOrBlank() && uri.host != ASSET_HOST && uri.userInfo == null

    private fun blockedResponse(code: Int = 403) = WebResourceResponse(
        "text/plain", "UTF-8", code, if (code == 404) "Not Found" else "Forbidden",
        mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(ByteArray(0))
    )

    companion object {
        private const val STARTUP_PREFS = "startup-permissions"
        private const val STARTUP_ATTEMPTED = "attempted-v1"
        private const val STARTUP_STAGE_STATE = "startup-permission-stage"
        private const val STARTUP_STORAGE_LAUNCHED = "startup-storage-launched"
        private const val STARTUP_NEW = "new"
        private const val STARTUP_RUNTIME = "runtime"
        private const val STARTUP_STORAGE = "storage"
        private const val STARTUP_COMPLETE = "complete"
        private const val ASSET_HOST = "appassets.androidplatform.net"
        private const val ORIGIN = "https://$ASSET_HOST"
        private const val START_URL = "$ORIGIN/assets/www/index.html"
        private const val DOCUMENT_REQUEST = 501
        private const val EXPORT_REQUEST = 502
        private const val MAX_EXPORT_BYTES = 16 * 1024 * 1024
        private const val MAX_EXPORT_BASE64 = ((MAX_EXPORT_BYTES + 2) / 3) * 4
        private const val MAX_DOCUMENTS = 16
        private const val MAX_DOCUMENT_BYTES = 32L * 1024 * 1024
        private val MIME_PATTERN = Regex("(?:[A-Za-z0-9!#$&^_.+-]+|\\*)/(?:[A-Za-z0-9!#$&^_.+-]+|\\*)")
    }
}
