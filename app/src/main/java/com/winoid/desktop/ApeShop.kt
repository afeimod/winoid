package com.winoid.desktop

import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Called on WebView's request thread. No arbitrary URLs, forwarded headers or redirects. */
internal object ApeShop {
    private const val ROOT = "https://raw.githubusercontent.com/afeimod/winoid/main/apeshop/"
    private val allowed = Regex("[a-z0-9][a-z0-9._-]{0,95}\\.ape")

    fun fetch(file: String): WebResourceResponse? {
        if (file != "index.json" && !allowed.matches(file)) return null
        val limit = if (file == "index.json") 512 * 1024 else 3 * 1024 * 1024
        val connection = URL(ROOT + file).openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5000
            connection.readTimeout = 8000
            connection.useCaches = false
            if (connection.responseCode != 200 || connection.contentLengthLong > limit) return null
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > limit) return null
                    output.write(buffer, 0, count)
                }
            }
            return WebResourceResponse("application/json", "UTF-8", 200, "OK",
                mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"),
                ByteArrayInputStream(output.toByteArray()))
        } catch (_: IOException) {
            return null
        } finally {
            connection.disconnect()
        }
    }
}
