package com.winoid.desktop

import android.app.Activity
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** User-selected SAF tree, read-only. Web content sees opaque session/node IDs, never URIs. */
internal class StorageBridge(
    private val activity: ComponentActivity,
    private val otherPickerBusy: () -> Boolean
) {
    private data class Entry(
        val id: String, val uri: Uri, val name: String, val mime: String,
        val size: Long?, val modified: Long?
    ) {
        val directory: Boolean get() = mime == Document.MIME_TYPE_DIR
        fun json(): JSONObject = JSONObject().apply {
            put("id", id)
            put("name", name)
            put("kind", if (directory) "directory" else "file")
            put("mime", mime)
            put("size", size ?: JSONObject.NULL)
            put("modified", modified ?: JSONObject.NULL)
            put("readOnly", true)
        }
    }
    private data class Connection(val tree: Uri, val session: String, val root: Entry)
    private data class Pending(val requestId: String, val reply: JavaScriptReplyProxy)
    private class Failure(val error: String) : Exception(error)

    private val preferences = activity.getSharedPreferences("authorized-storage", Activity.MODE_PRIVATE)
    @Volatile private var useLocal = preferences.getBoolean("local", preferences.getString("tree", null) == null)
    private val local = AndroidFileStorage(activity) { pending != null || otherPickerBusy() }
    private val worker = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(16))
    // Connection, entries and IDs are accessed only by the serial worker.
    private var connection: Connection? = null
    private val entries = HashMap<String, Entry>()
    private val ids = HashMap<Uri, String>()
    private var pending: Pending? = null
    val isPicking: Boolean get() = pending != null || local.isPicking

    fun clearStartupSharedAccessPending() = local.clearStartupSharedAccessPending()

    fun requestStartupSharedAccess(callback: (Boolean) -> Unit, allowLaunch: Boolean = true) {
        if (pending != null) {
            callback(false)
            return
        }
        // Do not set useLocal or touch the user's selected SAF/local scope.
        local.requestStartupSharedAccess(callback, allowLaunch)
    }

    fun handle(type: String, message: JSONObject, requestId: String, reply: JavaScriptReplyProxy): Boolean {
        if (type == "storageLocal" || type == "storageAllFiles") {
            useLocal = true
            preferences.edit().putBoolean("local", true).apply()
            return local.handle(type, message, requestId, reply)
        }
        if (useLocal && type != "storageConnect" && type != "storageDisconnect" &&
            local.handle(type, message, requestId, reply)) return true
        when (type) {
            "storageConnect" -> connect(requestId, reply)
            "storageStatus" -> schedule(type, requestId, reply) { status(restore()) }
            "storageDisconnect" -> schedule(type, requestId, reply) {
                val previous = preferences.getString("tree", null)?.let(Uri::parse)
                clearConnection()
                if (previous != null) release(previous)
                status(null)
            }
            "storageList" -> schedule(type, requestId, reply) { list(message) }
            "storageRead" -> schedule(type, requestId, reply) { read(message) }
            "storageArchive", "storagePeIcon" -> schedule(type, requestId, reply) {
                if (type == "storageArchive" && message.optString("action") != "list") throw Failure("read_only")
                requireConnection(message)
                val source = requireEntry(message)
                if (source.directory) throw Failure("is_directory")
                val extension = source.name.substringAfterLast('.', "bin").takeIf { it.matches(Regex("[A-Za-z0-9]{1,8}")) } ?: "bin"
                val temporary = java.io.File.createTempFile("archive-preview-", ".$extension", activity.cacheDir)
                try {
                    activity.contentResolver.openInputStream(source.uri)?.use { input -> temporary.outputStream().use { output ->
                        val buffer = ByteArray(65536); var total = 0L; val started = System.nanoTime()
                        while (true) {
                            requireConnection(message)
                            if (Thread.currentThread().isInterrupted || (System.nanoTime() - started) / 1000000 > 120000) throw Failure("archive_limit")
                            val count = input.read(buffer); if (count < 0) break
                            total += count; if (total > 512L * 1024 * 1024) throw Failure("archive_limit")
                            output.write(buffer, 0, count)
                        }
                    } } ?: throw Failure("storage_unavailable")
                    if (type == "storagePeIcon") {
                        val icon = PeIconExtractor.extract(temporary)
                        JSONObject().put("available", icon != null).apply { if (icon != null) {
                            put("mime", icon.mime); put("encoding", "base64"); put("base64", Base64.encodeToString(icon.bytes, Base64.NO_WRAP)); put("source", icon.source)
                        } }
                    } else {
                        val summary = ArchiveEngine.list(temporary, active = { requireConnection(message); Unit })
                        JSONObject().put("format", summary.format).put("session", message.getString("session"))
                            .put("items", JSONArray().apply { summary.items.forEach { put(JSONObject().put("name", it.name).put("size", it.size).put("directory", it.directory)) } })
                    }
                } catch (failure: ArchiveEngine.Failure) { throw Failure(failure.code) }
                finally { temporary.delete() }
            }
            "storageCreate", "storageRename", "storageCopy", "storageMove", "storageDelete", "storageOpen" ->
                send(reply, requestId, type, error = "read_only")
            else -> return false
        }
        return true
    }

    /** Resolve one active opaque entry for the native media bridge without exporting its Uri. */
    fun resolveMedia(session: String, id: String, allowUnknownSize: Boolean = false, callback: (Result<DesktopMediaSource>) -> Unit) {
        if (useLocal) {
            local.resolveMedia(session, id, callback)
            return
        }
        try {
            worker.execute {
                val result = try {
                    requireConnection(JSONObject().put("session", session))
                    val selected = requireEntry(JSONObject().put("id", id))
                    if (selected.directory) throw Failure("is_directory")
                    val fresh = queryEntry(selected.uri, selected.id)
                    if (fresh.directory) throw Failure("is_directory")
                    val size = fresh.size ?: activity.contentResolver.openAssetFileDescriptor(fresh.uri, "r")?.use { it.length }
                        ?: if (allowUnknownSize) -1L else throw Failure("storage_unavailable")
                    if (size < 0L && !allowUnknownSize) throw Failure("size_unknown")
                    val mime = resolvedMediaMime(fresh.name, fresh.mime)
                    Result.success(DesktopMediaSource(fresh.name, mime, size, fresh.uri) { offset, length ->
                        val descriptor = activity.contentResolver.openAssetFileDescriptor(fresh.uri, "r")
                            ?: throw java.io.IOException("storage_unavailable")
                        val input = descriptor.createInputStream()
                        skipFully(input, offset)
                        bounded(input, length)
                    })
                } catch (failure: Failure) {
                    Result.failure(MediaFailure(failure.error))
                } catch (failure: SecurityException) {
                    Result.failure(MediaFailure("permission_denied"))
                } catch (_: Exception) {
                    Result.failure(MediaFailure("storage_unavailable"))
                }
                callback(result)
            }
        } catch (_: RejectedExecutionException) {
            callback(Result.failure(MediaFailure("storage_busy")))
        }
    }

    private fun skipFully(input: java.io.InputStream, offset: Long) {
        var remaining = offset
        val buffer = ByteArray(8192)
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) remaining -= skipped else {
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (count <= 0) {
                    input.close()
                    throw java.io.IOException("source_changed")
                }
                remaining -= count.toLong()
            }
        }
    }

    private fun bounded(input: java.io.InputStream, length: Long): java.io.InputStream = object : java.io.FilterInputStream(input) {
        private var remaining = length
        override fun read(): Int {
            if (remaining <= 0L) return -1
            val value = super.read()
            if (value >= 0) remaining--
            return value
        }
        override fun read(buffer: ByteArray, offset: Int, requested: Int): Int {
            if (remaining <= 0L) return -1
            val count = super.read(buffer, offset, minOf(requested.toLong(), remaining).toInt())
            if (count > 0) remaining -= count
            return count
        }
    }

    private fun resolvedMediaMime(name: String, reported: String): String = resolvedStorageMime(name, reported)

    private fun connect(requestId: String, reply: JavaScriptReplyProxy) {
        if (isPicking || otherPickerBusy()) {
            send(reply, requestId, "storageConnect", error = "picker_busy")
            return
        }
        val picker = if (Build.VERSION.SDK_INT >= 29) {
            activity.getSystemService(StorageManager::class.java).primaryStorageVolume.createOpenDocumentTreeIntent()
        } else Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        // Android's picker may reject whole-storage roots. Never bypass that restriction.
        pending = Pending(requestId, reply)
        try {
            @Suppress("DEPRECATION")
            activity.startActivityForResult(picker, REQUEST_TREE)
        } catch (_: Exception) {
            pending = null
            send(reply, requestId, "storageConnect", error = "storage_unavailable")
        }
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQUEST_TREE) return false
        val request = pending ?: return true
        pending = null
        val tree = data?.data
        if (resultCode != Activity.RESULT_OK || tree == null) {
            send(request.reply, request.requestId, "storageConnect", error = "cancelled")
            return true
        }
        schedule("storageConnect", request.requestId, request.reply) {
            if (!validTree(tree) || data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) {
                throw Failure("storage_unavailable")
            }
            val previous = preferences.getString("tree", null)?.let(Uri::parse)
            activity.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                val rootUri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                val freshRoot = queryEntry(rootUri, UUID.randomUUID().toString())
                if (!freshRoot.directory) throw Failure("not_directory")
                entries.clear()
                ids.clear()
                entries[freshRoot.id] = freshRoot
                ids[rootUri] = freshRoot.id
                val fresh = Connection(tree, UUID.randomUUID().toString(), freshRoot)
                connection = fresh
                useLocal = false
                preferences.edit().putString("tree", tree.toString()).putBoolean("local", false).apply()
                if (previous != null && previous != tree) release(previous)
                status(fresh)
            } catch (failure: Exception) {
                if (previous != tree) release(tree)
                throw failure
            }
        }
        return true
    }

    private fun validTree(tree: Uri): Boolean = tree.scheme == "content" &&
        !tree.authority.isNullOrBlank() && tree.authority != activity.packageName &&
        tree.authority?.startsWith("${activity.packageName}.") != true && DocumentsContract.isTreeUri(tree)

    private fun restore(): Connection? {
        val stored = preferences.getString("tree", null)?.let(Uri::parse) ?: return null
        if (!validTree(stored) || activity.contentResolver.persistedUriPermissions.none {
                it.uri == stored && it.isReadPermission
            }) {
            clearConnection()
            return null
        }
        connection?.takeIf { it.tree == stored }?.let { return it }
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(stored, DocumentsContract.getTreeDocumentId(stored))
        val root = queryEntry(rootUri, UUID.randomUUID().toString())
        if (!root.directory) throw Failure("not_directory")
        entries.clear()
        ids.clear()
        entries[root.id] = root
        ids[root.uri] = root.id
        return Connection(stored, UUID.randomUUID().toString(), root).also { connection = it }
    }

    private fun status(current: Connection?): JSONObject = JSONObject().apply {
        put("connected", current != null)
        put("readOnly", true)
        put("limits", JSONObject().put("readBytes", MAX_READ_BYTES).put("listEntries", MAX_LIST_ENTRIES))
        if (current != null) {
            put("session", current.session)
            put("root", current.root.json())
        }
    }

    private fun requireConnection(message: JSONObject): Connection {
        val current = restore() ?: throw Failure("not_connected")
        if (message.optString("session") != current.session) throw Failure("stale_session")
        return current
    }

    private fun requireEntry(message: JSONObject): Entry =
        entries[message.optString("id")] ?: throw Failure("invalid_id")

    private fun integer(message: JSONObject, key: String, default: Int, minimum: Int, maximum: Int): Int {
        if (!message.has(key)) return default
        val raw = message.opt(key)
        if (raw !is Number || raw.toDouble() != raw.toInt().toDouble() || raw.toInt() !in minimum..maximum) {
            throw Failure("invalid_request")
        }
        return raw.toInt()
    }

    private fun list(message: JSONObject): JSONObject {
        val current = requireConnection(message)
        val directory = requireEntry(message)
        if (!directory.directory) throw Failure("not_directory")
        val offset = integer(message, "offset", 0, 0, MAX_NODES)
        val limit = integer(message, "limit", 200, 1, MAX_LIST_ENTRIES)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(current.tree, DocumentsContract.getDocumentId(directory.uri))
        val result = JSONArray()
        var more = false
        activity.contentResolver.query(children, PROJECTION, null, null, null)?.use { cursor ->
            var skipped = 0
            while (skipped < offset && cursor.moveToNext()) skipped++
            while (cursor.moveToNext()) {
                if (result.length() >= limit) {
                    more = true
                    break
                }
                val documentId = cursor.getString(cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID))
                val uri = DocumentsContract.buildDocumentUriUsingTree(current.tree, documentId)
                val id = ids[uri] ?: run {
                    if (entries.size >= MAX_NODES) throw Failure("storage_limit")
                    UUID.randomUUID().toString().also { ids[uri] = it }
                }
                val entry = fromCursor(cursor, uri, id)
                entries[id] = entry
                result.put(entry.json())
            }
        } ?: throw Failure("storage_unavailable")
        return JSONObject().apply {
            put("session", current.session)
            put("parent", directory.json())
            put("entries", result)
            put("offset", offset)
            put("nextOffset", if (more) offset + result.length() else JSONObject.NULL)
            put("truncated", more)
        }
    }

    private fun read(message: JSONObject): JSONObject {
        val current = requireConnection(message)
        val selected = requireEntry(message)
        val entry = queryEntry(selected.uri, selected.id)
        if (entry.directory) throw Failure("is_directory")
        val maximum = integer(message, "maxBytes", MAX_READ_BYTES, 1, MAX_READ_BYTES)
        val chunked = message.has("apeOffset") && entry.name.endsWith(".ape", ignoreCase = true)
        val offset = if (chunked) {
            val value = message.opt("apeOffset") as? Number ?: throw Failure("invalid_request")
            value.toLong().also {
                if (it < 0 || value.toDouble() != it.toDouble() || (entry.size != null && it > entry.size)) throw Failure("invalid_request")
            }
        } else 0L
        if (!chunked && entry.size != null && entry.size > maximum) throw Failure("file_too_large")
        var more = false
        val bytes = activity.contentResolver.openInputStream(entry.uri)?.use { input ->
            if (chunked) skipFully(input, offset)
            val output = ByteArrayOutputStream(minOf(entry.size ?: 8192L, maximum.toLong()).toInt())
            val buffer = ByteArray(8192)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw Failure("storage_unavailable")
                if (chunked && output.size() == maximum) {
                    // Providers may omit the file size. Probe one byte before closing this stream.
                    if (entry.size == null) more = input.read() != -1
                    break
                }
                val count = input.read(buffer, 0, if (chunked) minOf(buffer.size, maximum - output.size()) else buffer.size)
                if (count < 0) break
                if (output.size() + count > maximum) throw Failure("file_too_large")
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        } ?: throw Failure("storage_unavailable")
        return JSONObject().apply {
            put("session", current.session)
            put("entry", entry.json())
            if (chunked) {
                if (entry.size != null) put("totalBytes", entry.size) else put("more", more)
            }
            put("encoding", "base64")
            put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
            put("bytes", bytes.size)
        }
    }

    private fun queryEntry(uri: Uri, id: String): Entry =
        activity.contentResolver.query(uri, PROJECTION, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) throw Failure("storage_unavailable")
            fromCursor(cursor, uri, id)
        } ?: throw Failure("storage_unavailable")

    private fun fromCursor(cursor: Cursor, uri: Uri, id: String): Entry {
        fun text(column: String): String? = cursor.getColumnIndex(column).takeIf { it >= 0 }
            ?.let { if (cursor.isNull(it)) null else cursor.getString(it) }
        fun number(column: String): Long? = cursor.getColumnIndex(column).takeIf { it >= 0 }
            ?.let { if (cursor.isNull(it)) null else cursor.getLong(it).takeIf { value -> value >= 0 } }
        return Entry(id, uri, text(Document.COLUMN_DISPLAY_NAME).orEmpty().take(512),
            text(Document.COLUMN_MIME_TYPE) ?: "application/octet-stream",
            number(Document.COLUMN_SIZE), number(Document.COLUMN_LAST_MODIFIED))
    }

    private fun clearConnection() {
        connection = null
        useLocal = true
        entries.clear()
        ids.clear()
        preferences.edit().remove("tree").putBoolean("local", true).apply()
    }

    private fun release(tree: Uri) {
        try {
            activity.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // Android may already have revoked the user's grant.
        }
    }

    private fun schedule(type: String, requestId: String, reply: JavaScriptReplyProxy, work: () -> JSONObject) {
        try {
            worker.execute {
                try {
                    val result = work()
                    send(reply, requestId, type, result)
                } catch (failure: Failure) {
                    send(reply, requestId, type, error = failure.error)
                } catch (_: Exception) {
                    send(reply, requestId, type, error = "storage_unavailable")
                }
            }
        } catch (_: RejectedExecutionException) {
            send(reply, requestId, type, error = "storage_busy")
        }
    }

    private fun send(
        reply: JavaScriptReplyProxy, requestId: String, type: String,
        data: JSONObject? = null, error: String? = null
    ) {
        activity.runOnUiThread {
            if (activity.isDestroyed || !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return@runOnUiThread
            try {
                reply.postMessage(JSONObject().apply {
                    put("type", type)
                    put("requestId", requestId)
                    put("ok", error == null)
                    if (data != null) put("data", data)
                    if (error != null) put("error", error)
                }.toString())
            } catch (_: RuntimeException) {
                // The desktop was closed or reloaded before the provider replied.
            }
        }
    }

    fun destroy() {
        pending?.let { send(it.reply, it.requestId, "storageConnect", error = "cancelled") }
        pending = null
        local.destroy()
        worker.shutdownNow()
    }

    companion object {
        private const val REQUEST_TREE = 503
        private const val MAX_READ_BYTES = 16 * 1024 * 1024
        private const val MAX_LIST_ENTRIES = 500
        private const val MAX_NODES = 20000
        private val PROJECTION = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
    }
}
