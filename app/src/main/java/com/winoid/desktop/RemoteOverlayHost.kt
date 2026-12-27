package com.winoid.desktop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.View
import android.widget.FrameLayout

/** A transparent sibling above the trusted desktop; input-only holes do not clip rendering. */
internal class RemoteOverlayHost(context: Context, private val onFocus: () -> Unit) : FrameLayout(context) {
    private val CURSOR_KINDS = setOf("default", "move", "ns-resize", "ew-resize", "nwse-resize", "nesw-resize", "text", "pointer", "progress")
    private var slot = RectF()
    private var visibleRect = RectF()
    private var holes: List<RectF> = emptyList()
    private var inputOnlyHoles: List<RectF> = emptyList()
    private var ready = false
    private var requestedVisible = false
    private var trackpad = false
    private var cursorX = Float.NaN
    private var cursorY = Float.NaN
    private var cursorKind = "default"
    private var cursorVisible = true
    private var cursorEnabled = true
    private var cursorHotspotX = 3f
    private var cursorHotspotY = 5f
    private var cursorScale = 1f
    private var cursorWidth = 24f
    private var cursorHeight = 24f
    private var directTouchEnabled = false
    private var ownedTouch = false
    private var lastOwnedTouch: MotionEvent? = null
    private var active: View? = null
    private var paused = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cursorBitmaps = mutableMapOf<String, android.graphics.Bitmap?>()
    private val arrows = mutableMapOf<String, android.view.PointerIcon?>()
    private var cursorTheme = "xp"
    private val accents = mapOf("ink" to 0xFF637698, "glacier" to 0xFF358BFF, "mint" to 0xFF00B494,
        "iris" to 0xFF9D62EF, "amber" to 0xFFED841D, "rose" to 0xFFE74A86,
        "ivory" to 0xFF9F6B13, "ocean" to 0xFF087D98,
        "cherry" to 0xFFD22D43, "citrus" to 0xFF567A12, "copper" to 0xFFAF532E,
        "aurora" to 0xFF8249CE, "graphite" to 0xFF3E4857, "cobalt" to 0xFF315BF1)
    private var pulseEnabled = false
    private var pulseStart = 0L
    private var pulseX = 0f
    private var pulseY = 0f
    private var tapX = 0f
    private var tapY = 0f
    private var tapCandidate = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private fun motionEnabled() = !DesktopAppearanceState.reduceMotion && android.animation.ValueAnimator.areAnimatorsEnabled()

    fun pulseAt(x: Float, y: Float) {
        if (!pulseEnabled || !accepts(x, y) || !motionEnabled()) return
        pulseX = x
        pulseY = y
        pulseStart = SystemClock.uptimeMillis()
        invalidate()
    }

    private fun drawPulse(canvas: Canvas) {
        if (pulseStart == 0L) return
        val t = (SystemClock.uptimeMillis() - pulseStart) / 340f
        if (t >= 1f || !motionEnabled() || !accepts(pulseX, pulseY)) {
            pulseStart = 0L
            return
        }
        val size = cursorWidth * cursorScale / (if (cursorKind == "default") 24f else 32f)
        val radius = size * (4f + 14f * t * (2f - t))
        pulsePaint.strokeWidth = 4f * size
        pulsePaint.color = android.graphics.Color.WHITE
        pulsePaint.alpha = ((1f - t) * 140).toInt()
        canvas.drawCircle(pulseX, pulseY, radius, pulsePaint)
        pulsePaint.strokeWidth = 2f * size
        pulsePaint.color = accents[cursorTheme]?.toInt() ?: 0xFF3178CE.toInt()
        pulsePaint.alpha = ((1f - t) * 255).toInt()
        canvas.drawCircle(pulseX, pulseY, radius, pulsePaint)
        postInvalidateOnAnimation()
    }

    override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): android.view.PointerIcon? {
        if (!accepts(event.getX(pointerIndex), event.getY(pointerIndex))) return null
        val resolved = super.onResolvePointerIcon(event, pointerIndex)
        val defaultArrow = android.view.PointerIcon.getSystemIcon(context, android.view.PointerIcon.TYPE_ARROW)
        if (resolved != null && resolved != defaultArrow) return resolved
        return arrows.getOrPut(cursorTheme) {
            val tip = if (cursorTheme == "xp") 0f else 2f
            cursorBitmap("default")?.let { android.view.PointerIcon.create(it, tip, tip) }
        } ?: resolved
    }

    init {
        setWillNotDraw(false)
        clipChildren = true
        clipToPadding = true
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setDirectTouchEnabled(enabled: Boolean) {
        directTouchEnabled = enabled
    }

    fun acceptsDirectTouchAt(windowX: Float, windowY: Float): Boolean {
        if (!directTouchEnabled || visibility != View.VISIBLE) return false
        val location = IntArray(2)
        getLocationInWindow(location)
        return accepts(windowX - location[0], windowY - location[1])
    }

    fun setPage(view: View?) {
        if (active === view) { invalidate(); return }
        cancelGesture()
        removeAllViews()
        active = view
        if (view != null) {
            (view.parent as? android.view.ViewGroup)?.removeView(view)
            addView(view, pageParameters())
        }
        updateVisibility()
    }

    fun applyLayout(rect: RectF, clip: RectF, occluders: List<RectF>, visible: Boolean,
                    isTrackpad: Boolean, x: Float, y: Float,
                    kind: String = "default", showCursor: Boolean = true,
                    hotspotX: Float = 3f, hotspotY: Float = 5f,
                    scale: Float = 1f, width: Float = 24f, height: Float = 24f,
                    theme: String = "xp", enabled: Boolean = true, inputHoles: List<RectF> = emptyList(),
                    pulse: Boolean = false): Boolean {
        // Hit-test occluders only at DOWN: changing focus/popups must not steal an owned drag.
        // Only changes to the actual child transform, visibility, or routing mode cancel it.
        val cancelsContact = AppWindowTouchLayout.cancelsContact(visible, trackpad, isTrackpad,
            pageBounds(slot), pageBounds(rect))
        if (cancelsContact) cancelGesture()
        pulseEnabled = pulse
        if (!pulse || cancelsContact) pulseStart = 0L
        slot = RectF(rect)
        visibleRect = RectF(clip)
        holes = occluders.map(::RectF)
        inputOnlyHoles = inputHoles.map(::RectF)
        requestedVisible = visible
        trackpad = isTrackpad
        cursorX = x
        cursorY = y
        cursorKind = kind.takeIf { it in CURSOR_KINDS } ?: "default"
        cursorTheme = theme.takeIf { it in accents } ?: "xp"
        cursorVisible = showCursor
        cursorEnabled = enabled
        cursorHotspotX = hotspotX.takeIf(Float::isFinite)?.coerceIn(0f, 256f) ?: 0f
        cursorHotspotY = hotspotY.takeIf(Float::isFinite)?.coerceIn(0f, 256f) ?: 0f
        cursorScale = scale.takeIf(Float::isFinite)?.coerceIn(0.25f, 4f) ?: 1f
        cursorWidth = width.takeIf(Float::isFinite)?.coerceIn(1f, 256f) ?: 24f
        cursorHeight = height.takeIf(Float::isFinite)?.coerceIn(1f, 256f) ?: 24f
        ready = true
        updatePageParameters()
        updateVisibility()
        return cancelsContact
    }

    fun invalidateLayout() {
        cancelGesture()
        ready = false
        updateVisibility()
    }

    fun setPaused(value: Boolean) {
        if (value) cancelGesture()
        paused = value
        updateVisibility()
    }

    fun updateCursor(x: Float, y: Float) {
        cursorX = x
        cursorY = y
        invalidate()
    }

    private fun visibleAt(x: Float, y: Float): Boolean = ready && requestedVisible && !paused && active != null &&
        visibleRect.contains(x, y) && holes.none { it.contains(x, y) }

    fun accepts(x: Float, y: Float): Boolean = visibleAt(x, y) && inputOnlyHoles.none { it.contains(x, y) }

    fun pagePoint(x: Float, y: Float): Pair<Float, Float> = Pair(x - slot.left.toInt(), y - slot.top.toInt())

    private fun pageBounds(rect: RectF) = AppWindowPageBounds.from(rect.left, rect.top, rect.width(), rect.height())

    private fun pageParameters() = pageBounds(slot).let { bounds ->
        LayoutParams(bounds.width, bounds.height).apply {
            leftMargin = bounds.left
            topMargin = bounds.top
        }
    }

    private fun updatePageParameters() {
        val page = active ?: return
        val expected = pageParameters()
        val current = page.layoutParams as? LayoutParams
        if (current == null || current.width != expected.width || current.height != expected.height ||
            current.leftMargin != expected.leftMargin || current.topMargin != expected.topMargin) {
            page.layoutParams = expected
        }
    }

    private fun updateVisibility() {
        visibility = if (ready && requestedVisible && active != null && !paused && !visibleRect.isEmpty) View.VISIBLE else View.INVISIBLE
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (!ready || !requestedVisible || paused) return
        val save = canvas.save()
        canvas.clipRect(visibleRect)
        holes.forEach { canvas.clipOutRect(it) }
        super.dispatchDraw(canvas)
        drawPulse(canvas)
        if (cursorEnabled && cursorVisible && visibleAt(cursorX, cursorY)) drawDesktopCursor(canvas)
        canvas.restoreToCount(save)
    }

    fun setCursorEnabled(enabled: Boolean) {
        if (cursorEnabled == enabled) return
        cursorEnabled = enabled
        invalidate()
    }

    private fun drawDesktopCursor(canvas: Canvas) {
        val bitmap = cursorBitmap(cursorKind)
        if (bitmap == null && cursorKind != "text") return
        val scale = cursorScale
        val width = cursorWidth * scale
        val height = cursorHeight * scale
        val save = canvas.save()
        canvas.translate(cursorX - cursorHotspotX * scale, cursorY - cursorHotspotY * scale)
        if (bitmap != null) {
            paint.style = Paint.Style.FILL
            paint.isFilterBitmap = true
            val arrowWidth = if (cursorKind == "progress") width * .75f else width
            val arrowHeight = if (cursorKind == "progress") height * .75f else height
            canvas.drawBitmap(bitmap, null, RectF(0f, 0f, arrowWidth, arrowHeight), paint)
            if (cursorKind == "progress") {
                val ring = RectF(width * .47f, height * .47f, width * .88f, height * .88f)
                paint.style = Paint.Style.STROKE
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeWidth = 3.5f * scale
                paint.color = android.graphics.Color.WHITE
                canvas.drawOval(ring, paint)
                paint.strokeWidth = 2f * scale
                paint.color = android.graphics.Color.rgb(196, 216, 244)
                canvas.drawOval(ring, paint)
                paint.color = accents[cursorTheme]?.toInt() ?: android.graphics.Color.rgb(21, 86, 172)
                val motion = motionEnabled()
                val rotation = if (motion) (SystemClock.uptimeMillis() % 720L) * .5f else 0f
                canvas.drawArc(ring, rotation, 110f, false, paint)
                // This overlay is above the WebView: its busy animation needs
                // native frame invalidation even while the pointer is still.
                if (motion) postInvalidateOnAnimation()
            }
        } else {
            val cx = width / 2f
            val stroke = (width * .08f).coerceAtLeast(1.5f)
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.SQUARE
            paint.strokeWidth = stroke * 2f
            paint.color = android.graphics.Color.BLACK
            canvas.drawLine(cx, 1f, cx, height - 1f, paint)
            canvas.drawLine(width * .25f, 1f, width * .75f, 1f, paint)
            canvas.drawLine(width * .25f, height - 1f, width * .75f, height - 1f, paint)
            paint.strokeWidth = stroke
            paint.color = android.graphics.Color.WHITE
            canvas.drawLine(cx, 1f, cx, height - 1f, paint)
            canvas.drawLine(width * .25f, 1f, width * .75f, 1f, paint)
            canvas.drawLine(width * .25f, height - 1f, width * .75f, height - 1f, paint)
        }
        canvas.restoreToCount(save)
    }

    private fun cursorBitmap(kind: String): android.graphics.Bitmap? {
        val asset = if (cursorTheme != "xp") {
            val shape = if (kind == "progress") "default" else kind
            "$cursorTheme/$shape.png"
        } else when (kind) {
            "default", "pointer" -> "xp-white-arrow.png"
            "move" -> "xp-move.png"
            "ns-resize" -> "xp-size-ns.png"
            "ew-resize" -> "xp-size-ew.png"
            "nwse-resize" -> "xp-size-nwse.png"
            "nesw-resize" -> "xp-size-nesw.png"
            "text" -> null
            else -> "xp-white-arrow.png"
        } ?: return null
        return cursorBitmaps.getOrPut(asset) {
            runCatching {
                context.assets.open("www/assets/cursors/$asset").use { stream ->
                    android.graphics.BitmapFactory.decodeStream(stream)
                }
            }.getOrNull()
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cancelGesture()
            // Phone app windows always preserve real touchscreen semantics. The desktop's
            // trackpad mode is for cursor gestures; routing fingers through it turns a swipe
            // into a delayed mouse drag that only begins after the desktop hold threshold.
            if (!accepts(event.x, event.y)) return false
            // This is a direct app contact, not a nested scroll belonging to the host desktop.
            // Keep the whole stream on the chosen VirtualDisplay, including long swipe sequences.
            parent?.requestDisallowInterceptTouchEvent(true)
            active?.requestFocus()
            ownedTouch = true
            tapCandidate = pulseEnabled
            tapX = event.x
            tapY = event.y
            rememberTouch(event)
            val accepted = super.dispatchTouchEvent(event)
            if (!accepted) finishGesture()
            else if (ownedTouch) onFocus()
            return accepted
        }
        if (!ownedTouch) return false
        rememberTouch(event)
        if (tapCandidate && (event.pointerCount > 1 || kotlin.math.abs(event.x - tapX) > slop ||
                kotlin.math.abs(event.y - tapY) > slop)) tapCandidate = false
        val accepted = super.dispatchTouchEvent(event)
        if (accepted && ownedTouch && tapCandidate && event.actionMasked == MotionEvent.ACTION_UP &&
            event.eventTime - event.downTime < ViewConfiguration.getLongPressTimeout()) pulseAt(event.x, event.y)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) finishGesture()
        return true
    }

    private fun rememberTouch(event: MotionEvent) {
        lastOwnedTouch?.recycle()
        lastOwnedTouch = MotionEvent.obtainNoHistory(event)
    }

    private fun finishGesture() {
        ownedTouch = false
        lastOwnedTouch?.recycle()
        lastOwnedTouch = null
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (!accepts(event.x, event.y)) return false
        return super.dispatchGenericMotionEvent(event)
    }

    private fun cancelGesture() {
        if (!ownedTouch) return
        // Preserve every pointer ID/tool/coordinate in a multi-touch cancellation. A fabricated
        // single pointer 0 cannot reliably terminate a stream whose active IDs are different.
        val event = lastOwnedTouch?.let(MotionEvent::obtainNoHistory)
        finishGesture() // Clear ownership before dispatch so lifecycle callbacks cannot recurse.
        if (event != null) {
            try { event.action = MotionEvent.ACTION_CANCEL; super.dispatchTouchEvent(event) }
            finally { event.recycle() }
        }
    }
}
