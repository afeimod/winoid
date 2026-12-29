package com.winoid.desktop

import android.webkit.MimeTypeMap
import java.util.Locale

// Chromium may keep just the custom MIME, just the suffix, or both in acceptTypes.
// Resolve the installer filter by filename, independent of Android's Monkey's Audio MIME.
internal fun desktopPickerTypes(types: List<String>, mimePattern: Regex): List<String> {
    val requested = types.flatMap { it.split(',') }.map { it.trim().lowercase(Locale.ROOT) }
    if ("application/x-winoid-ape" in requested) return listOf(".ape")
    return requested.filter { it == ".ape" || mimePattern.matches(it) }.distinct().take(16)
        .ifEmpty { listOf("*/*") }
}

internal fun matchesPickerType(types: List<String>, name: String, mime: () -> String): Boolean =
    types.isEmpty() || types.any { raw ->
        raw.split(',').any { value ->
            val type = value.trim().lowercase(Locale.ROOT)
            when {
                type.isEmpty() || type == "*/*" -> true
                type.startsWith('.') -> name.endsWith(type, ignoreCase = true)
                type.endsWith("/*") -> mime().startsWith(type.substringBefore('/') + "/")
                else -> type == mime()
            }
        }
    }

/** Native MIME normalization only; JS-supplied names/types are never consulted. */
internal fun resolvedStorageMime(name: String, reported: String? = null): String {
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    // Text extensions keep the same Notepad association across storage providers and pickers.
    textExtensionMimes[extension]?.let { return it }
    val audioFallback = when (extension) {
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "m4a" -> "audio/mp4"
        "opus" -> "audio/ogg"
        else -> null
    }
    val normalized = reported.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
    if (audioFallback != null && !normalized.startsWith("audio/")) return audioFallback
    if (normalized.isNotEmpty() && normalized !in genericStorageMimes) return normalized
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        ?.substringBefore(';')?.lowercase(Locale.ROOT)
        ?: "application/octet-stream"
}

private val genericStorageMimes = setOf("application/octet-stream", "binary/octet-stream", "application/unknown")
private val textExtensionMimes = mapOf(
    "txt" to "text/plain", "lrc" to "text/plain", "py" to "text/x-python", "pyw" to "text/x-python",
    "log" to "text/plain", "md" to "text/markdown", "markdown" to "text/markdown",
    "json" to "application/json", "csv" to "text/csv", "tsv" to "text/tab-separated-values",
    "xml" to "application/xml", "html" to "text/html", "htm" to "text/html", "css" to "text/css",
    "js" to "text/javascript", "mjs" to "text/javascript", "cjs" to "text/javascript",
    "yaml" to "text/yaml", "yml" to "text/yaml", "ini" to "text/plain", "cfg" to "text/plain",
    "conf" to "text/plain", "srt" to "text/plain", "vtt" to "text/vtt"
)
