package com.winoid.desktop.apps.x11.integration

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Build
import android.view.KeyEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.preference.PreferenceManager
import com.termux.x11.CmdEntryPoint
import com.termux.x11.LoriePreferences
import com.termux.x11.LorieView
import com.termux.x11.Prefs
import com.winoid.desktop.apps.x11.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Application-scoped connection receiver. Host callbacks must be cleared when its Activity stops. */
object X11Integration {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var onOpenWindow: (() -> Unit)? = null
    @Volatile var captureOnly = false
    var onFullscreenChanged: ((Boolean) -> Unit)? = null
    private var application: Context? = null
    private var receiver: BroadcastReceiver? = null
    var isOpen by mutableStateOf(false)
        private set

    @Synchronized
    fun initialize(context: Context) {
        if (receiver != null) return
        val app = context.applicationContext
        application = app
        LoriePreferences.prefs = Prefs(app)
        LoriePreferences.hostAction = java.util.function.Consumer { action ->
            when (action) {
                "keyboard" -> toggleKeyboard()
                "processes" -> openControllerEditor()
            }
        }
        val store = PreferenceManager.getDefaultSharedPreferences(app)
        if (!store.contains("winoidX11Defaults")) store.edit()
            .putBoolean("winoidX11Defaults", true)
            .putBoolean("fullscreen", false)
            .putBoolean("hideCutout", true)
            .putBoolean("showAdditionalKbd", false)
            .putBoolean("clipboardEnable", true).apply()
        X11FloatWindow.initIfNeed(app)
        X11ResolutionLink.start(app)
        val listener = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == CmdEntryPoint.ACTION_START)
                    X11WindowController.onBroadcastReceived(context, intent)
                else if (intent.action == "com.termux.x11.ACTION_PREFERENCES_CHANGED") {
                    X11ResolutionLink.pokeActiveView()
                    SmartTouchBridge.applyTouchPrefs()
                }
            }
        }
        val filter = IntentFilter(CmdEntryPoint.ACTION_START).apply {
            addAction("com.termux.x11.ACTION_PREFERENCES_CHANGED")
        }
        // app_process runs with this app's UID; do not expose the binder receiver to other apps.
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(listener, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") app.registerReceiver(listener, filter)
        receiver = listener
    }

    fun stopCapture() {
        if (!captureOnly) return
        X11WindowController.suppressAutoOpen()
        captureOnly = false
    }

    fun openWindow() {
        captureOnly = false
        isOpen = true
        X11HostNavigation.showX11()
        onOpenWindow?.invoke()
    }

    /** Closing explicitly ends the Wine session; hiding/minimizing only detaches the renderer. */
    fun detachWindow() {
        X11WindowController.detachView(userClosed = false)
        X11FitClient.stop()
        isOpen = false
    }
    fun closeWindow() {
        X11WindowController.closeSession()
        X11Session.killWine()
        X11FitClient.stop()
        isOpen = false
        X11HostNavigation.showHome()
    }

    fun handleIntent(intent: Intent?) {
        when (intent?.action) {
            X11KeepAliveService.ACTION_OPEN_SETTINGS -> { openWindow(); requestSettings() }
            X11KeepAliveService.ACTION_OPEN_WINDOW -> openWindow()
        }
    }

    val connected: Boolean get() = LorieView.connected()
    fun requestSettings() = X11SettingsBridge.requestShow()
    fun openAdvancedSettings() {
        application?.let { it.startActivity(Intent(it, com.termux.x11.PreferencesActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    fun openControllerEditor() {
        application?.let { it.startActivity(Intent(it, com.termux.x11.controller.InputControllerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    fun toggleKeyboard() {
        val view = X11ResolutionLink.currentView() ?: return
        view.requestFocus()
        val ime = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        @Suppress("DEPRECATION") ime.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0)
    }
    fun copy() = chord(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_C)
    fun paste() = chord(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_V)
    fun toggleFullscreen() = setFullscreen(!X11UiPrefs.fullscreen)
    fun setFullscreen(enabled: Boolean) {
        X11UiPrefs.fullscreen = enabled
        LoriePreferences.prefs?.fullscreen?.put(X11UiPrefs.fullscreen)
        onFullscreenChanged?.invoke(X11UiPrefs.fullscreen)
    }
    fun rotate() {
        X11UiPrefs.orientation = if (X11UiPrefs.orientation == "portrait") "landscape" else "portrait"
        LoriePreferences.prefs?.forceOrientation?.put(X11UiPrefs.orientation)
    }
    fun sendKey(event: KeyEvent): Boolean {
        if (X11SettingsBridge.show.value || !connected) return false
        return SmartTouchBridge.activeBridge?.sendKey(event) ?: false
    }
    fun sendText(text: String): Boolean {
        val view = X11ResolutionLink.currentView() ?: return false
        if (!LorieView.connected() || X11SettingsBridge.show.value) return false
        SmartTouchBridge.postX11Input { view.sendTextEvent(text.toByteArray(Charsets.UTF_8)) }
        return true
    }
    fun chord(modifier: Int, key: Int): Boolean {
        if (!LorieView.connected()) return false
        SmartTouchBridge.postX11Input {
            com.termux.x11.X11InputHub.forwardKey(modifier, true)
            com.termux.x11.X11InputHub.forwardKey(key, true)
            com.termux.x11.X11InputHub.forwardKey(key, false)
            com.termux.x11.X11InputHub.forwardKey(modifier, false)
        }
        return true
    }

    /** Coordinates are normalized inside the visible content; DOM buttons use 0=left,1=middle,2=right. */
    fun sendPointer(type: String, x: Float, y: Float, button: Int = 0, deltaY: Float = 0f): Boolean {
        val view = X11ResolutionLink.currentView() ?: return false
        if (!LorieView.connected()) return false
        val px = x.coerceIn(0f, 1f) * X11FitClient.screenW.coerceAtLeast(1)
        val py = y.coerceIn(0f, 1f) * X11FitClient.screenH.coerceAtLeast(1)
        val nativeButton = when (button) { 1 -> 2; 2 -> 3; else -> 1 }
        SmartTouchBridge.postX11Input {
            when (type) {
                "scroll" -> view.sendMouseWheelEvent(0f, deltaY)
                "cancel" -> (1..3).forEach { view.sendMouseEvent(px, py, it, false, false) }
                "down" -> view.sendMouseEvent(px, py, nativeButton, true, false)
                "up" -> view.sendMouseEvent(px, py, nativeButton, false, false)
                "click", "context" -> {
                    val b = if (type == "context") 3 else nativeButton
                    view.sendMouseEvent(px, py, b, true, false)
                    view.sendMouseEvent(px, py, b, false, false)
                }
                else -> view.sendMouseEvent(px, py, 0, false, false)
            }
        }
        return true
    }

    fun socketReady(): Boolean = (13..15).any { number ->
        val paths = listOf("/data/data/com.winoid/files/usr/tmp/.X11-unix/X$number", "/tmp/.X11-unix/X$number")
        paths.any { path -> runCatching {
            LocalSocket().use { it.connect(LocalSocketAddress(path, LocalSocketAddress.Namespace.FILESYSTEM)) }
            true
        }.getOrDefault(false) }
    }
}

/** A real host navigation adapter: no dependency on the removed Linbox shell/window stubs. */
object X11HostNavigation {
    enum class Screen { HOME, X11 }
    var screen by mutableStateOf(Screen.HOME)
        private set
    fun showX11() { screen = Screen.X11 }
    fun showHome() { screen = Screen.HOME }
}
