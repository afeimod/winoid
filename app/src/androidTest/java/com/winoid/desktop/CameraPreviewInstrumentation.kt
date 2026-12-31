package com.winoid.desktop

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView

/**
 * Framework smoke check, without mock Android views or new test-library dependencies.
 * Run: adb shell am instrument -w com.winoid.test/com.winoid.desktop.CameraPreviewInstrumentation
 * Checks rendering, native touch routing and MotionEvent history on the real Android runtime.
 */
class CameraPreviewInstrumentation : Instrumentation() {
    private var pvzGpuOnly = false
    private var linuxArm64Only = false
    private var minecraftDisplayOnly = false

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        pvzGpuOnly = arguments?.getString("check") == "pvzGpu"
        linuxArm64Only = arguments?.getString("check") == "linuxArm64"
        minecraftDisplayOnly = arguments?.getString("check") == "minecraftDisplay"
        start()
    }

    override fun onStart() {
        val results = Bundle()
        try {
            if (minecraftDisplayOnly) {
                verifyMinecraftDisplayRecovery(this)
                results.putString("stream", "Minecraft retained frame, TextureView reattachment and display teardown: PASS\n")
                finish(Activity.RESULT_OK, results)
                return
            }
            if (linuxArm64Only) {
                verifyAndroidLinuxImage(targetContext)
                results.putString("stream", "Android zstd JNI, streamed Linux image extraction and executable shells: PASS\n")
                finish(Activity.RESULT_OK, results)
                return
            }
            if (pvzGpuOnly) {
                verifyPvzGpuStartupWithoutDrawing(this)
                results.putString("stream", "Occluded PvZ surface, Android EGL first frame and restart: PASS\n")
                finish(Activity.RESULT_OK, results)
                return
            }
            runOnMainSync {
                verifyBrowserOverlayRendering(targetContext)
                verifyMotionEventHistoryAndCoordinates()
                verifyNativeTouchBypass(targetContext)
                repeat(2) {
                    // Execute the exact production factory on the real Android UI thread.
                    val preview = createEmbeddedCameraPreview(targetContext)
                    check(preview.background == null) { "TextureView must not have a background drawable" }
                    val parent = FrameLayout(targetContext)
                    parent.addView(preview, FrameLayout.LayoutParams(-1, -1))
                    parent.measure(
                        View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY)
                    )
                    parent.layout(0, 0, 1280, 720)
                    check(preview.width == 1280 && preview.height == 720) { "Preview has no layout area" }
                    parent.removeView(preview)
                }
            }
            results.putString("stream", "Browser overlay, MotionEvent history/scaling, startup touch routing and camera preview: PASS\n")
            finish(Activity.RESULT_OK, results)
        } catch (failure: Throwable) {
            results.putString("stream", "Android input/preview instrumentation: FAIL\n${failure.stackTraceToString()}")
            finish(Activity.RESULT_CANCELED, results)
        }
    }

    private fun verifyMotionEventHistoryAndCoordinates() {
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val coords = MotionEvent.PointerCoords().apply { x = -4f; y = 10f; pressure = 1f; size = 1f }
        val event = MotionEvent.obtain(10L, 10L, MotionEvent.ACTION_MOVE, 1, arrayOf(props), arrayOf(coords),
            0, 0, 1f, 1f, 7, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try {
            event.addBatch(20L, arrayOf(MotionEvent.PointerCoords().apply {
                x = 12f; y = 15f; pressure = 1f; size = 1f
            }), 0)
            val mapped = AppWindowMotionEvents.map(event, scaleX = 2f, scaleY = 3f)
            try {
                check(mapped.historySize == 1) { "Motion history was dropped" }
                check(mapped.getHistoricalX(0, 0) == -8f && mapped.getHistoricalY(0, 0) == 30f) {
                    "Generic mapping clamped a negative root coordinate or lost scaling"
                }
                check(mapped.x == 24f && mapped.y == 45f) { "Latest MotionEvent point was not mapped" }
                val display = AppWindowMotionEvents.map(event, scaleX = 2f, scaleY = 3f, maxX = 20f, maxY = 40f)
                try { check(display.x == 20f && display.y == 40f) { "Display mapping failed to clamp coordinates" } }
                finally { display.recycle() }
            } finally { mapped.recycle() }
        } finally { event.recycle() }
    }

    private fun verifyNativeTouchBypass(context: android.content.Context) {
        val root = DesktopInputRootLayout(context).apply { routeNativeTouches = { true } }
        var clicks = 0
        val button = TextView(context).apply {
            text = "skip"
            isClickable = true
            setOnClickListener { clicks++ }
        }
        root.addView(button, FrameLayout.LayoutParams(200, 100, Gravity.TOP or Gravity.LEFT))
        root.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 200, 100)
        fun send(action: Int, time: Long) {
            val event = MotionEvent.obtain(100L, time, action, 20f, 20f, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            try { check(root.dispatchTouchEvent(event)) { "Startup native touch was not handled" } }
            finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, 100L)
        send(MotionEvent.ACTION_UP, 140L)
        check(clicks == 1) { "Trackpad route swallowed the startup skip click" }
    }
}
