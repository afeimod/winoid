package com.winoid.desktop

import java.io.File
import java.io.RandomAccessFile

/** The APK owns the Android-compatible loader. The APE and the player's profile stay unchanged. */
internal object PvzAndroidRuntime {
    /** Do not forward paths, profile names or arbitrary stderr to the WebView. */
    fun issue(log: File): String {
        if (!log.isFile) return ""
        val bytes = ByteArray(16384)
        val n = RandomAccessFile(log, "r").use {
            it.seek((it.length() - bytes.size).coerceAtLeast(0)); it.read(bytes)
        }
        if (n <= 0) return ""
        val text = String(bytes, 0, n, Charsets.UTF_8).lowercase()
        return when {
            "resource file not found" in text || "main.pak not found" in text -> "resources"
            "error while loading shared libraries" in text || "symbol lookup error" in text ||
                "cannot be preloaded" in text || "glibc_" in text -> "libraries"
            "permission denied" in text -> "permission"
            "native gles protocol failure" in text || "unsupported native gles" in text || "egl_bad" in text || "failed to create" in text && ("egl" in text || "opengl" in text) -> "graphics"
            else -> ""
        }
    }
}
