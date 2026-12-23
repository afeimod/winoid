package com.winoid.desktop

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserImeFocusPolicyTest {
    @Test fun losingWindowFocusWithoutImePausesDesktop() {
        assertTrue(BrowserImeFocusPolicy.shouldPauseDesktop(false, false))
        assertFalse(BrowserImeFocusPolicy.shouldPreserveBrowserInput(false, false))
    }

    @Test fun imeFocusHandoffDoesNotPauseOrBlurBrowserInput() {
        assertFalse(BrowserImeFocusPolicy.shouldPauseDesktop(false, true))
        assertTrue(BrowserImeFocusPolicy.shouldPreserveBrowserInput(false, true))
    }

    @Test fun focusedWindowRemainsNormalRegardlessOfImeState() {
        assertFalse(BrowserImeFocusPolicy.shouldPauseDesktop(true, false))
        assertFalse(BrowserImeFocusPolicy.shouldPauseDesktop(true, true))
        assertFalse(BrowserImeFocusPolicy.shouldPreserveBrowserInput(true, true))
    }
}
