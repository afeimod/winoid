package com.linbox.core.input.gamepad

/**
 * Viewport shape decisions and pixel placement math for the floating-ball menu.
 *
 * The menu is measured after composition (especially when browser shortcuts are
 * present), so callers must use the measured panel height rather than a content
 * estimate when clamping it to the viewport.
 */
internal object GamepadFloatingBallLayoutPolicy {
    data class Inset(val x: Float, val y: Float)

    fun cornerInset(freeWidthPx: Float, freeHeightPx: Float, marginPx: Float): Inset =
        Inset(marginPx.coerceAtMost(freeWidthPx), marginPx.coerceAtMost(freeHeightPx))

    fun shouldSplitPanels(viewportWidth: Float, viewportHeight: Float, hasBrowserItems: Boolean): Boolean =
        hasBrowserItems && viewportWidth >= 480f && viewportWidth >= viewportHeight * 1.25f

    fun leftForBall(
        ballLeft: Float,
        ballSize: Float,
        menuWidth: Float,
        viewportWidth: Float
    ): Float {
        val maxLeft = (viewportWidth - menuWidth).coerceAtLeast(0f)
        val preferred = if (ballLeft + ballSize / 2f < viewportWidth / 2f) {
            ballLeft
        } else {
            ballLeft + ballSize - menuWidth
        }
        return preferred.coerceIn(0f, maxLeft)
    }

    /** Clamp a candidate top while retaining a small viewport inset. */
    fun clampTop(
        candidateTop: Float,
        menuHeight: Float,
        viewportHeight: Float,
        inset: Float
    ): Float {
        val height = viewportHeight.coerceAtLeast(0f)
        val safeInset = inset.coerceIn(0f, height / 2f)
        val maxHeight = (height - 2f * safeInset).coerceAtLeast(0f)
        val boundedHeight = menuHeight.coerceIn(0f, maxHeight)
        val maxTop = (height - boundedHeight - safeInset).coerceAtLeast(safeInset)
        return candidateTop.coerceIn(safeInset, maxTop)
    }
}
