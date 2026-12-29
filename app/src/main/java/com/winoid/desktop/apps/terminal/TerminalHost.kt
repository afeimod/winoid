package com.winoid.desktop.apps.terminal

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.winoid.desktop.apps.terminal.termux.LinBoxShellBridge
import com.winoid.desktop.apps.terminal.termux.TermuxBootstrapInstaller
import com.winoid.desktop.apps.terminal.termux.LinBoxTzstAssets

/** Narrow desktop integration boundary; no Linbox shell or container UI required. */
object TerminalHost {
    lateinit var context: Context
        private set
    @Volatile var onDesktopCommand: ((String, String) -> Unit)? = null

    internal fun attach(context: Context) { this.context = context.applicationContext }

    fun initialize(context: Context, onDesktopCommand: ((String, String) -> Unit)? = null) {
        attach(context)
        this.onDesktopCommand = onDesktopCommand
        Thread({
            runCatching { com.winoid.desktop.Arm64Environment.prepare(this.context) }
            TermuxBootstrapInstaller.migrateIfNeeded(this.context)
            TermuxBootstrapInstaller.refreshX11Env(this.context)
            TermuxBootstrapInstaller.ensureRescueLibs(this.context)
            LinBoxTzstAssets.installAllIfNeeded(this.context)
            if (TermuxBootstrapInstaller.isInstalled(this.context)) LinBoxShellBridge.start(this.context)
        }, "winoid-terminal-init").start()
    }

    /** Make the Android IME able to target the embedded native terminal view. */
    fun showKeyboard(view: View) {
        val activity = activityFor(view.context)
        activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.requestFocus()
        view.post {
            val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.restartInput(view)
            val shown = imm.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
            if (!shown && android.os.Build.VERSION.SDK_INT >= 30) {
                activity?.window?.insetsController?.show(WindowInsets.Type.ime())
            }
        }
    }

    fun toggleKeyboard(view: View) {
        val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true) {
            imm.hideSoftInputFromWindow(view.windowToken, 0)
        } else showKeyboard(view)
    }

    private fun activityFor(context: Context): Activity? {
        var current = context
        while (true) {
            if (current is Activity) return current
            val wrapper = current as? ContextWrapper ?: return null
            if (wrapper.baseContext === current) return null
            current = wrapper.baseContext
        }
    }

    /** UI detachment preserves shell. Call this only for explicit session termination. */
    fun closeSession() { TermuxTerminalHolder.closeSession(context) }
}
