package com.winoid.desktop

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.TextureView
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject

/** Real TextureView detach/reattach and retained-frame regression; requires Android UI/GLES. */
internal fun verifyMinecraftDisplayRecovery(instrumentation: Instrumentation) {
    val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    lateinit var root: FrameLayout
    lateinit var activityRoot: DesktopInputRootLayout
    lateinit var output: MinecraftNativeDisplay
    lateinit var host: RemoteOverlayHost
    lateinit var view: TextureView
    var sequence = 0L
    var visible = true
    fun onUi(action: () -> Unit) = instrumentation.runOnMainSync(action)
    fun sendLayout() {
        output.layout(JSONObject().put("session", "display-regression").put("seq", ++sequence)
            .put("viewport", JSONObject().put("width", root.width).put("height", root.height))
            .put("rect", JSONObject().put("x", 0).put("y", 0).put("width", root.width).put("height", root.height))
            .put("occluders", JSONArray()).put("visible", visible))
    }
    fun layout(shown: Boolean = true) = onUi { visible=shown; sendLayout() }
    val handler=Handler(Looper.getMainLooper())
    val heartbeat=object: Runnable {
        override fun run() { sendLayout(); handler.postDelayed(this,150) }
    }
    fun await(description: String, condition: () -> Boolean) {
        val deadline = android.os.SystemClock.uptimeMillis() + 5000
        while (!condition()) {
            check(android.os.SystemClock.uptimeMillis() < deadline) { description }
            Thread.sleep(20)
        }
    }
    fun frame(r: Int, g: Int, b: Int) = ByteArray(640 * 360 * 4).apply {
        for (i in indices step 4) { this[i]=r.toByte(); this[i+1]=g.toByte(); this[i+2]=b.toByte(); this[i+3]=255.toByte() }
    }
    fun isColor(expected: Int): Boolean {
        var matches = false
        onUi {
            val bitmap = view.bitmap
            if (bitmap != null) {
                matches = bitmap.getPixel(bitmap.width/2, bitmap.height/2) == expected
                bitmap.recycle()
            }
        }
        return matches
    }
    fun onScreenIsColor(expected: Int): Boolean {
        val point=IntArray(2)
        onUi { view.getLocationOnScreen(point); point[0]+=view.width/8; point[1]+=view.height/2 }
        val screenshot=instrumentation.uiAutomation.takeScreenshot() ?: return false
        return try { screenshot.getPixel(point[0],point[1]) == expected } finally { screenshot.recycle() }
    }
    fun ballBounds(node: AccessibilityNodeInfo?, description: String): Rect? {
        if (node == null) return null
        if (node.contentDescription?.toString() == description) return Rect().also { node.getBoundsInScreen(it) }
        for (i in 0 until node.childCount) {
            val child=node.getChild(i) ?: continue
            val result=try { ballBounds(child,description) } finally { child.recycle() }
            if (result != null) return result
        }
        return null
    }
    fun tapBall(description: String) {
        var bounds: Rect? = null
        await("Floating ball was not available: $description") {
            val node=instrumentation.uiAutomation.rootInActiveWindow
            bounds=try { ballBounds(node,description) } finally { node?.recycle() }
            bounds != null
        }
        val rect=checkNotNull(bounds); val down=SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
            val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,rect.exactCenterX(),rect.exactCenterY(),0)
            event.source=android.view.InputDevice.SOURCE_TOUCHSCREEN
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
        instrumentation.waitForIdleSync()
    }
    onUi {
        activityRoot=activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as DesktopInputRootLayout
        root = FrameLayout(activity)
        val desktop = WebView(activity)
        root.addView(desktop, FrameLayout.LayoutParams(-1, -1))
        activityRoot.addView(root, FrameLayout.LayoutParams(-1, -1))
        activityRoot.inputHost?.bringToFront()
        output = MinecraftNativeDisplay(activity, root, desktop)
    }
    try {
        output.prepare("display-regression")
        await("Desktop test view has no size") { root.width > 0 && root.height > 0 }
        layout()
        onUi { handler.post(heartbeat) }
        onUi { host=root.getChildAt(1) as RemoteOverlayHost; view=host.getChildAt(0) as TextureView }
        output.submit(640, 360, frame(0, 255, 0))
        await("Initial frame was not displayed") { isColor(Color.GREEN) }
        repeat(3) {
            tapBall("展开输入控制")
            await("Opening the floating ball blacked out the composed game image") { onScreenIsColor(Color.GREEN) }
            tapBall("收起输入控制")
            await("Closing the floating ball lost the game image") { onScreenIsColor(Color.GREEN) }
        }
        repeat(2) {
            var texture: android.graphics.SurfaceTexture? = null
            onUi { texture=view.surfaceTexture; root.removeView(host) }
            check(!output.info().getBoolean("surfaceAvailable"))
            onUi { root.addView(host, FrameLayout.LayoutParams(-1, -1)) }
            layout()
            await("Surface did not reattach") { output.info().getBoolean("surfaceAvailable") }
            onUi { check(view.surfaceTexture !== texture) { "Reused an abandoned SurfaceTexture consumer" } }
            await("Last frame disappeared after reattachment") { isColor(Color.GREEN) }
            layout(false)
            layout()
            await("Last frame disappeared after visibility recovery") { isColor(Color.GREEN) }
            output.setPaused(true)
            instrumentation.waitForIdleSync()
            output.setPaused(false)
            await("Last frame disappeared after pause/resume") { isColor(Color.GREEN) }
        }
        output.submit(640, 360, frame(0, 0, 255))
        await("New frames stopped after reattachment") { isColor(Color.BLUE) }
        check(output.info().getInt("surfaceAttachments") >= 3)
        check(output.info().getBoolean("uploadRunning"))
        check(output.info().getString("issue").isEmpty())
        onUi { root.removeView(host) }
        // Closing must also unblock a producer with a detached consumer.
        repeat(6) { output.submit(640, 360, frame(255, 0, 0)); Thread.sleep(30) }
        output.stop()
        await("Display thread survived session close") {
            Thread.getAllStackTraces().keys.none { it.isAlive && it.name == "MinecraftNativeDisplay" }
        }
    } finally {
        onUi { handler.removeCallbacks(heartbeat) }
        output.destroy()
        onUi { (root.parent as? ViewGroup)?.removeView(root); activity.finish() }
    }
}
