package com.winoid.desktop

import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.FilterInputStream
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Called on WebView's request thread. No arbitrary URLs, forwarded headers or redirects. */
internal object ApeShop {
    private const val RAW = "https://raw.githubusercontent.com/afeimod/winoid/main/apeshop/"
    private val allowed = Regex("(?:[a-z][a-z0-9-]{0,31}/)?[a-z0-9\u3400-\u9fff][a-z0-9\u3400-\u9fff._-]{0,95}\\.ape(?:\\.[1-9][0-9]*)?")

    fun fetch(path: String): WebResourceResponse? {
        val route = path.substringBefore('/')
        val file = path.substringAfter('/', "")
        if (file != "index.json" && !allowed.matches(file)) return null
        val encoded = Uri.encode(file, "/")
        val url = when (route) {
            "raw" -> RAW + encoded
            "api" -> "https://api.github.com/repos/afeimod/winoid/contents/apeshop/$encoded?ref=main"
            "cdn" -> "https://cdn.jsdelivr.net/gh/afeimod/winoid@main/apeshop/$encoded"
            "proxy2" -> "https://ghproxy.net/$RAW$encoded"
            "proxy" -> "https://gh-proxy.com/$RAW$encoded"
            else -> return null
        }
        val catalog = file == "index.json"
        val connection = URL(url).openConnection() as HttpsURLConnection
        var streaming = false
        try {
            if (route == "api") connection.setRequestProperty("Accept", "application/vnd.github.raw+json")
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 3500
            connection.readTimeout = if (file == "index.json") 4500 else 30000
            connection.useCaches = false
            if (connection.responseCode != 200 || (catalog && connection.contentLengthLong > 524288)) return null
            val stream = object : FilterInputStream(connection.inputStream) {
                private var remaining = 524288
                override fun read(): Int = super.read().also {
                    if (catalog && it >= 0 && --remaining < 0) throw IOException("Catalog too large")
                }
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    if (!catalog) return super.read(bytes, offset, length)
                    val count = super.read(bytes, offset, minOf(length, remaining + 1))
                    if (count > 0) remaining -= count
                    if (remaining < 0) throw IOException("Catalog too large")
                    return count
                }
                override fun close() {
                    try { super.close() } finally { connection.disconnect() }
                }
            }
            return WebResourceResponse(if (catalog) "application/json" else "application/octet-stream", if (catalog) "UTF-8" else null, 200, "OK",
                mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"),
                stream).also { streaming = true }
        } catch (_: IOException) {
            return null
        } finally {
            if (!streaming) connection.disconnect()
        }
    }
}
