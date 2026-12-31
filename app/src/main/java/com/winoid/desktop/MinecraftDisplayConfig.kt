package com.winoid.desktop

import java.io.File

internal object MinecraftDisplayConfig {
    const val MAX_WIDTH = 2560
    const val MAX_HEIGHT = 1600

    /** Reset the old forced GUI scale once. Later player choices survive every launch. */
    fun prepare(profile: File) {
        val options = File(profile, "options.txt")
        val marker = File(profile, ".native-display-v1")
        val values = linkedMapOf("overrideWidth" to "0", "overrideHeight" to "0", "fullscreen" to "false")
        if (!marker.exists()) values["guiScale"] = "0"
        val lines = if (options.isFile) options.readLines().filter { it.substringBefore(':') !in values } else emptyList()
        options.writeText((lines + values.map { (key, value) -> "$key:$value" }).joinToString("\n", postfix = "\n"))
        marker.writeText("1")
    }
}
