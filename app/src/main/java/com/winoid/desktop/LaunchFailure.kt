package com.winoid.desktop

import org.json.JSONObject
import java.io.File

/** Keep the cause of a failed launch even after the process/session is cleaned up. */
internal object LaunchFailure {
    fun record(root: File, action: String, stage: String, error: Throwable) {
        runCatching {
            root.mkdirs()
            File(root, "launch-failure.json").writeText(JSONObject().put("action", action).put("stage", stage)
                .put("time", System.currentTimeMillis()).put("detail", error.stackTraceToString().take(16384)).toString())
        }
    }
    fun read(root: File): JSONObject = runCatching { JSONObject(File(root, "launch-failure.json").readText()) }.getOrDefault(JSONObject())
    fun clear(root: File) { File(root, "launch-failure.json").delete() }
    fun tail(file: File): String = if (file.isFile) java.io.RandomAccessFile(file, "r").use { input ->
        input.seek((input.length() - 65536).coerceAtLeast(0))
        val bytes = ByteArray((input.length() - input.filePointer).toInt()); input.readFully(bytes); String(bytes, Charsets.UTF_8)
    } else ""
}
