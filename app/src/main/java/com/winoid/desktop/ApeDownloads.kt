package com.winoid.desktop

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.webkit.WebResourceResponse
import com.linbox.apps.browser.AppDownloader
import com.linbox.apps.browser.BrowserDownloads
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Only completed LinBrowser downloads. The desktop receives opaque IDs, never paths or content URIs. */
internal object ApeDownloads {
    fun records(ctx: Context): SharedPreferences = ctx.getSharedPreferences("ape-downloads", Context.MODE_PRIVATE)

    fun enqueue(url: String, expected: JSONObject?) {
        val suggested = BrowserDownloads.parseFilename(null, url, null)
        val name = if (suggested.endsWith(".ape", true)) suggested else suggested.take(116) + ".ape"
        AppDownloader.enqueue(AppDownloader.Job(url, name, "application/octet-stream", null, null, null, apeListing = expected?.toString()))
    }

    fun completed(ctx: Context, saved: AppDownloader.Saved, size: Long, listing: String? = null) {
        val name = saved.display.substringAfterLast('/')
        if (!name.endsWith(".ape", true) || size <= 0) return
        val id = UUID.randomUUID().toString()
        val record = JSONObject().put("id", id).put("name", name).put("size", size)
            .put("time", System.currentTimeMillis()).put("path", saved.file?.absolutePath)
            .put("uri", saved.uri?.toString())
        if (listing != null) record.put("expected", JSONObject(listing))
        records(ctx).edit().putString(id, record.toString()).apply()
    }

    private fun file(record: JSONObject): File? {
        if (!record.has("path")) return null
        val file = File(record.getString("path"))
        require(file.name == record.getString("name") && file.canonicalFile == file.absoluteFile &&
            file.isFile && file.canRead() && file.length() == record.getLong("size"))
        return file
    }

    // WebView request thread. Only previously recorded downloads can be streamed.
    fun fetch(ctx: Context, id: String): WebResourceResponse? = runCatching {
        val headers = mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff")
        val prefs = records(ctx)
        if (id == "list") {
            val items = prefs.all.values.mapNotNull { raw ->
                runCatching {
                    val item = JSONObject(raw as String)
                    if (file(item) == null) {
                        val uri = Uri.parse(item.getString("uri"))
                        ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use {
                            require(it.length < 0 || it.length == item.getLong("size"))
                        } ?: return@mapNotNull null
                    }
                    item.remove("path")
                    item.remove("uri")
                    item
                }.getOrNull()
            }.sortedByDescending { it.getLong("time") }
            WebResourceResponse("application/json", "UTF-8", 200, "OK", headers, JSONArray(items).toString().byteInputStream())
        } else {
            val item = JSONObject(prefs.getString(id, null) ?: return null)
            val input = file(item)?.inputStream() ?: ctx.contentResolver.openInputStream(Uri.parse(item.getString("uri"))) ?: return null
            WebResourceResponse("application/octet-stream", null, 200, "OK", headers, input)
        }
    }.getOrNull()
}
