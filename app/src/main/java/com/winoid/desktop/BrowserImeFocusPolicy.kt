package com.winoid.desktop

/** Keeps the desktop input session alive during the system keyboard's focus handoff. */
internal object BrowserImeFocusPolicy {
    fun shouldPauseDesktop(windowHasFocus: Boolean, imeVisibleOrRequested: Boolean): Boolean =
        !windowHasFocus && !imeVisibleOrRequested

    fun shouldPreserveBrowserInput(windowHasFocus: Boolean, imeVisibleOrRequested: Boolean): Boolean =
        !windowHasFocus && imeVisibleOrRequested
}
