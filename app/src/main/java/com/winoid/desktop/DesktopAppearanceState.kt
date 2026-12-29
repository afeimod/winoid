package com.winoid.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import org.json.JSONObject

/** One observable desktop appearance for every embedded native window; writes run on the UI thread. */
internal object DesktopAppearanceState {
    var current by mutableStateOf<DesktopAppearanceMetrics?>(null)
        private set

    var activation by mutableStateOf(0)
    var modern by mutableStateOf(false)
        private set
    var dark by mutableStateOf(false)
        private set
    var reduceMotion by mutableStateOf(false)
        private set

    fun update(message: JSONObject, desktopWidthPx: Int): JSONObject {
        require(message.optString("action") == "set") { "unsupported_action" }
        val viewport = message.optJSONObject("viewport") ?: throw IllegalArgumentException("invalid_appearance")
        val next = DesktopAppearancePolicy.resolve(
            number(message, "scale"), number(message, "fontScale"),
            number(viewport, "width"), number(viewport, "height"), desktopWidthPx
        )
        modern = message.optString("theme") == "win12"
        dark = modern && message.optString("mode") == "dark"
        reduceMotion = message.optBoolean("reduceMotion")
        current = next
        return JSONObject().put("scale", next.scale.toDouble()).put("fontScale", next.fontScale.toDouble())
            .put("density", next.density.toDouble())
    }

    /** Keep the last trusted logical viewport when Android relays a physical window resize. */
    fun refreshDesktopWidth(desktopWidthPx: Int) {
        val previous = current ?: return
        if (desktopWidthPx <= 0) return
        current = runCatching {
            DesktopAppearancePolicy.resolve(previous.scale.toDouble(), previous.fontScale.toDouble(),
                previous.viewportWidth, previous.viewportHeight, desktopWidthPx)
        }.getOrDefault(previous)
    }

    private fun number(value: JSONObject, key: String): Double =
        (value.opt(key) as? Number)?.toDouble() ?: throw IllegalArgumentException("invalid_appearance")
}

/** System fontScale is deliberately replaced: the desktop owns both UI and text scale. */
@Composable
internal fun DesktopAppearance(content: @Composable () -> Unit) {
    val appearance = DesktopAppearanceState.current
    val systemDensity = LocalDensity.current
    val density = Density(appearance?.density ?: systemDensity.density, appearance?.fontScale ?: 1f)
    CompositionLocalProvider(LocalDensity provides density, content = content)
}
