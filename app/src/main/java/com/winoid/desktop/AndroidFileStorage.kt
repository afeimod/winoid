package com.winoid.desktop

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.net.Uri
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.webkit.JavaScriptReplyProxy
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Shared-storage access is explicit and revocable; all operations use previously issued IDs. */
internal class AndroidFileStorage(
    private val activity: ComponentActivity,
    private val otherBusy: () -> Boolean
) {
    private class Failure(val code: String) : Exception(code)
    private data class Pending(
        val requestId: String,
        val reply: JavaScriptReplyProxy?,
        val startupCompletion: ((Boolean) -> Unit)? = null
    )
    private data class Scope(val kind: String, val paths: AndroidStoragePaths, val session: String)
    private val worker = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(16))
    private val preferences = activity.getSharedPreferences("native-file-storage", Activity.MODE_PRIVATE)
    // Scope and opaque IDs are owned exclusively by the serial worker.
    private var scope: Scope? = null
    private val entries = HashMap<String, File>()
    private val ids = HashMap<String, String>()
    private var pending: Pending? = null
    @Volatile private var destroyed = false
    val isPicking: Boolean get() = pending != null

    private val settingsLauncher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        finishPermission()
    }
    private val permissionLauncher = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        finishPermission()
    }

    fun handle(type: String, message: JSONObject, requestId: String, reply: JavaScriptReplyProxy): Boolean {
        when (type) {
            "storageAllFiles" -> requestPermission(requestId, reply)
            "storageLocal" -> schedule(type, requestId, reply) {
                val requested = message.optString("scope", "app")
                if (requested !in setOf("app", "shared")) throw Failure("invalid_request")
                val granted = hasSharedAccess()
                if (requested == "shared" && !granted) throw Failure("permission_denied")
                status(select(requested)).put("granted", granted).put("requestedScope", requested)
            }
            "storageStatus" -> schedule(type, requestId, reply) { status(current()) }
            "storageList" -> schedule(type, requestId, reply) { list(message) }
            "storageRead" -> schedule(type, requestId, reply) { read(message) }
            "storagePeIcon" -> schedule(type, requestId, reply) {
                val selected = requireScope(message)
                val file = selected.paths.checked(entry(selected, message))
                checkActive(selected)
                val icon = PeIconExtractor.extract(file)
                JSONObject().put("available", icon != null).apply { if (icon != null) {
                    put("mime", icon.mime); put("encoding", "base64"); put("base64", Base64.encodeToString(icon.bytes, Base64.NO_WRAP)); put("source", icon.source)
                } }
            }
            "storageArchive" -> schedule(type, requestId, reply) { archive(message) }
            "storageOpen" -> schedule(type, requestId, reply) { open(message) }
            "storageCreate" -> schedule(type, requestId, reply) { create(message) }
            "storageRename" -> schedule(type, requestId, reply) { rename(message) }
            "storageCopy", "storageMove" -> schedule(type, requestId, reply) { transfer(message, type == "storageMove") }
            "storageDelete" -> schedule(type, requestId, reply) { delete(message) }
            else -> return false
        }
        return true
    }

    /** Resolve an opaque entry while the existing serial owner validates scope/session and IDs. */
    fun resolveMedia(session: String, id: String, callback: (Result<DesktopMediaSource>) -> Unit) {
        try {
            worker.execute {
                val result = try {
                    if (destroyed) throw MediaFailure("cancelled")
                    val request = JSONObject().put("session", session).put("id", id)
                    val selected = requireScope(request)
                    val file = entry(selected, request)
                    if (!file.isFile) throw MediaFailure("is_directory")
                    val safe = selected.paths.checked(file)
                    checkActive(selected)
                    val mime = resolvedMediaMime(safe)
                    val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.systemfiles", safe)
                    Result.success(DesktopMediaSource(safe.name, mime, safe.length(), uri) { offset, length ->
                        checkActive(selected)
                        val checked = selected.paths.checked(file)
                        if (!checked.isFile || checked.length() < offset + length) throw java.io.IOException("source_changed")
                        FileInputStream(checked).apply { channel.position(offset) }.let { boundedMediaInput(it, length) }
                    })
                } catch (failure: Failure) {
                    Result.failure(MediaFailure(failure.code))
                } catch (failure: SecurityException) {
                    Result.failure(MediaFailure("permission_denied"))
                } catch (failure: MediaFailure) {
                    Result.failure(failure)
                } catch (_: Exception) {
                    Result.failure(MediaFailure("storage_unavailable"))
                }
                runCatching { callback(result) }
            }
        } catch (_: RejectedExecutionException) {
            callback(Result.failure(MediaFailure("storage_busy")))
        }
    }

    private fun resolvedMediaMime(file: File): String = resolvedStorageMime(file.name)

    private fun boundedMediaInput(input: java.io.InputStream, length: Long): java.io.InputStream = object : java.io.FilterInputStream(input) {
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

    private fun hasSharedAccess(): Boolean = if (Build.VERSION.SDK_INT >= 30) {
        Environment.isExternalStorageManager()
    } else {
        activity.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
            activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestPermission(requestId: String, reply: JavaScriptReplyProxy) {
        if (isPicking || otherBusy()) {
            send(reply, requestId, "storageAllFiles", error = "picker_busy")
            return
        }
        pending = Pending(requestId, reply)
        launchPermission()
    }

    /** Drop a stale startup marker after a cold launch with no restorable in-flight Activity state. */
    fun clearStartupSharedAccessPending() {
        if (pending?.startupCompletion == null) {
            preferences.edit().putBoolean(KEY_STARTUP_PERMISSION_PENDING, false)
                .remove(KEY_STARTUP_PERMISSION_RESULT).commit()
        }
    }

    /** First-run access check reuses this Activity's launchers without selecting a storage scope. */
    fun requestStartupSharedAccess(callback: (Boolean) -> Unit, allowLaunch: Boolean = true) {
        if (destroyed || pending?.startupCompletion == null && pending != null) {
            callback(false)
            return
        }
        val completedResult = preferences.getInt(KEY_STARTUP_PERMISSION_RESULT, RESULT_UNKNOWN)
        if (completedResult != RESULT_UNKNOWN) {
            preferences.edit().remove(KEY_STARTUP_PERMISSION_RESULT)
                .putBoolean(KEY_STARTUP_PERMISSION_PENDING, false).commit()
            callback(completedResult == RESULT_GRANTED)
            return
        }
        if (hasSharedAccess()) {
            preferences.edit().putBoolean(KEY_STARTUP_PERMISSION_PENDING, false).commit()
            callback(true)
            return
        }
        if (pending?.startupCompletion != null) {
            pending = Pending("startup", null, callback)
            return
        }
        if (preferences.getBoolean(KEY_STARTUP_PERMISSION_PENDING, false)) {
            pending = Pending("startup", null, callback)
            return
        }
        if (!allowLaunch) return
        pending = Pending("startup", null, callback)
        if (!preferences.edit().putBoolean(KEY_STARTUP_PERMISSION_PENDING, true).commit()) {
            pending = null
            callback(false)
            return
        }
        launchPermission()
    }

    private fun launchPermission() {
        if (hasSharedAccess()) {
            finishPermission()
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${activity.packageName}"))
                try {
                    settingsLauncher.launch(intent)
                } catch (_: android.content.ActivityNotFoundException) {
                    settingsLauncher.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            } else {
                permissionLauncher.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
            }
        } catch (_: RuntimeException) {
            finishPermission("settings_unavailable")
        }
    }

    private fun finishPermission(notice: String? = null) {
        val request = pending
        val granted = hasSharedAccess()
        if (request == null) {
            if (preferences.getBoolean(KEY_STARTUP_PERMISSION_PENDING, false)) {
                preferences.edit().putBoolean(KEY_STARTUP_PERMISSION_PENDING, false)
                    .putInt(KEY_STARTUP_PERMISSION_RESULT, if (granted) RESULT_GRANTED else RESULT_DENIED).commit()
            }
            return
        }
        pending = null
        if (destroyed) return
        request.startupCompletion?.let { completion ->
            preferences.edit().putBoolean(KEY_STARTUP_PERMISSION_PENDING, false)
                .remove(KEY_STARTUP_PERMISSION_RESULT).commit()
            completion(granted)
            return
        }
        val reply = request.reply ?: return
        schedule("storageAllFiles", request.requestId, reply) {
            status(select(if (granted) "shared" else "app")).apply {
                put("granted", granted)
                put("permission", if (Build.VERSION.SDK_INT >= 30) "manage_external_storage" else "external_storage")
                if (!granted) put("notice", notice ?: "permission_denied")
            }
        }
    }

    private fun select(kind: String): Scope {
        scope?.takeIf { it.kind == kind }?.let { return it }
        val root = if (kind == "shared") {
            @Suppress("DEPRECATION")
            Environment.getExternalStorageDirectory()
        } else {
            activity.getExternalFilesDir(null) ?: File(activity.filesDir, "DesktopFiles")
        }
        if (kind == "app" && !root.isDirectory && !root.mkdirs()) throw Failure("storage_unavailable")
        if (!root.isDirectory) throw Failure("storage_unavailable")
        entries.clear()
        ids.clear()
        return Scope(kind, AndroidStoragePaths(root, kind == "shared"), UUID.randomUUID().toString()).also {
            scope = it
            preferences.edit().putString("scope", kind).apply()
            register(it.paths.root)
        }
    }

    private fun current(): Scope {
        val selected = scope?.kind ?: preferences.getString("scope", "app") ?: "app"
        return select(if (selected == "shared" && hasSharedAccess()) "shared" else "app")
    }

    private fun status(selected: Scope): JSONObject = JSONObject().apply {
        put("connected", true)
        put("scope", selected.kind)
        put("readOnly", false)
        put("session", selected.session)
        put("root", json(selected, selected.paths.root))
        put("allFilesGranted", hasSharedAccess())
        put("requiresSettings", Build.VERSION.SDK_INT >= 30)
        put("limits", JSONObject().put("readBytes", MAX_READ_BYTES).put("listEntries", MAX_LIST_ENTRIES)
            .put("copyBytes", MAX_COPY_BYTES).put("operationEntries", MAX_OPERATION_ENTRIES))
        put("capabilities", JSONObject().put("open", true).put("create", true).put("rename", true)
            .put("copy", true).put("move", true).put("delete", true))
    }

    private fun requireScope(message: JSONObject): Scope {
        val selected = current()
        if (message.optString("session") != selected.session) throw Failure("stale_session")
        if (selected.kind == "shared" && !hasSharedAccess()) throw Failure("permission_denied")
        return selected
    }

    private fun entry(selected: Scope, message: JSONObject, key: String = "id"): File {
        val file = entries[message.optString(key)] ?: throw Failure("invalid_id")
        val safe = selected.paths.checked(file)
        if (!safe.exists()) throw Failure("not_found")
        return safe
    }

    private fun register(file: File): String = ids[file.absolutePath] ?: run {
        if (entries.size >= MAX_NODES) throw Failure("storage_limit")
        UUID.randomUUID().toString().also { id -> ids[file.absolutePath] = id; entries[id] = file }
    }

    private fun json(selected: Scope, file: File): JSONObject {
        val safe = selected.paths.checked(file)
        return JSONObject().apply {
            put("id", register(safe))
            put("name", if (safe == selected.paths.root) { if (selected.kind == "app") "winoid" else "共享存储" } else safe.name)
            put("kind", if (safe.isDirectory) "directory" else "file")
            put("mime", mime(safe))
            put("size", if (safe.isDirectory) JSONObject.NULL else safe.length())
            put("modified", safe.lastModified())
            put("readOnly", !safe.canWrite())
            put("root", safe == selected.paths.root)
        }
    }

    private fun list(message: JSONObject): JSONObject {
        val selected = requireScope(message)
        val parent = entry(selected, message)
        if (!parent.isDirectory) throw Failure("not_directory")
        val offset = integer(message, "offset", 0, 0, MAX_NODES)
        val limit = integer(message, "limit", 200, 1, MAX_LIST_ENTRIES)
        // Exclude symlinks and protected Android/data and Android/obb descendants.
        val children = (parent.listFiles() ?: throw Failure("storage_unavailable")).filter {
            try { selected.paths.checked(it); true } catch (_: IllegalArgumentException) { false }
        }.sortedWith(compareBy<File> { !it.isDirectory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        val result = JSONArray()
        children.drop(offset).take(limit).forEach { result.put(json(selected, it)) }
        val next = offset + result.length()
        return JSONObject().put("session", selected.session).put("parent", json(selected, parent)).put("entries", result)
            .put("offset", offset).put("nextOffset", if (next < children.size) next else JSONObject.NULL)
            .put("truncated", next < children.size)
    }

    private fun read(message: JSONObject): JSONObject {
        val selected = requireScope(message)
        val file = entry(selected, message)
        if (!file.isFile) throw Failure("is_directory")
        val maximum = integer(message, "maxBytes", MAX_READ_BYTES, 1, MAX_READ_BYTES)
        val chunked = message.has("apeOffset") && file.extension.equals("ape", ignoreCase = true)
        val offset = if (chunked) {
            val value = message.opt("apeOffset") as? Number ?: throw Failure("invalid_request")
            value.toLong().also {
                if (it !in 0L..file.length() || value.toDouble() != it.toDouble()) throw Failure("invalid_request")
            }
        } else 0L
        if (!chunked && file.length() > maximum) throw Failure("file_too_large")
        val output = ByteArrayOutputStream()
        FileInputStream(selected.paths.checked(file)).use { input ->
            if (chunked) input.channel.position(offset)
            val buffer = ByteArray(8192)
            while (true) {
                checkActive(selected)
                if (chunked && output.size() == maximum) break
                val count = input.read(buffer, 0, if (chunked) minOf(buffer.size, maximum - output.size()) else buffer.size)
                if (count < 0) break
                if (output.size() + count > maximum) throw Failure("file_too_large")
                output.write(buffer, 0, count)
            }
        }
        return JSONObject().put("session", selected.session).put("entry", json(selected, file)).put("encoding", "base64")
            .put("totalBytes", file.length())
            .put("parentId", register(selected.paths.checked(file.parentFile ?: throw Failure("path_denied"))))
            .put("base64", Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)).put("bytes", output.size())
    }

    private fun archive(message: JSONObject): JSONObject {
        val selected = requireScope(message)
        val check = selected.paths::checked
        val active = { checkActive(selected) }
        try {
            return when (message.optString("action")) {
                "list" -> {
                    val summary = ArchiveEngine.list(entry(selected, message), check, active)
                    JSONObject().put("session", selected.session).put("format", summary.format)
                        .put("items", JSONArray().apply { summary.items.forEach { put(JSONObject().put("name", it.name).put("size", it.size).put("directory", it.directory)) } })
                }
                "extract" -> {
                    val parent = directory(selected, message, "parentId")
                    val result = ArchiveEngine.extract(entry(selected, message), parent, message.optString("name"), check, active)
                    JSONObject().put("session", selected.session).put("entry", json(selected, result))
                }
                "create" -> {
                    val parent = directory(selected, message, "parentId")
                    val raw = message.optJSONArray("ids") ?: throw Failure("invalid_request")
                    if (raw.length() !in 1..256) throw Failure("invalid_request")
                    val sources = (0 until raw.length()).map { i -> entry(selected, JSONObject().put("id", raw.getString(i))) }
                    val result = ArchiveEngine.create(sources, parent, message.optString("name"), message.optString("format"), check, active)
                    JSONObject().put("session", selected.session).put("entry", json(selected, result))
                }
                else -> throw Failure("invalid_request")
            }
        } catch (failure: ArchiveEngine.Failure) { throw Failure(failure.code) }
    }

    private fun open(message: JSONObject): JSONObject {
        val selected = requireScope(message)
        val file = entry(selected, message)
        if (!file.isFile) throw Failure("is_directory")
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.systemfiles", selected.paths.checked(file))
        // Exact-file read grants only; never grant a directory, prefix, or write access.
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime(file)).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri(file.name, uri)
        }
        val result = JSONObject().put("session", selected.session).put("entry", json(selected, file)).put("opened", true)
        // Launch synchronously on the UI looper without blocking that looper on the file worker.
        throw OpenRequest(intent, result)
    }

    private class OpenRequest(val intent: Intent, val result: JSONObject) : Exception()

    private fun directory(selected: Scope, message: JSONObject, key: String): File = entry(selected, message, key).also {
        if (!it.isDirectory) throw Failure("not_directory")
        if (!it.canWrite()) throw Failure("read_only")
    }

    private fun mutable(selected: Scope, file: File) {
        selected.paths.mutable(file)
        if (!file.canWrite() || file.parentFile?.canWrite() != true) throw Failure("read_only")
    }

    private fun create(message: JSONObject): JSONObject {
        val selected = requireScope(message)
        val parent = directory(selected, message, "parentId")
        val target = selected.paths.child(parent, message.optString("name"))
        if (target.exists()) throw Failure("already_exists")
        val kind = message.optString("kind", "directory")
        when (kind) {
            "directory" -> if (!target.mkdir()) throw Failure("create_failed")
            "file" -> {
                val text = message.optString("text", "")
                val bytes = text.toByteArray(Charsets.UTF_8)
                if (bytes.size > MAX_NEW_TEXT_BYTES) throw Failure("file_too_large")
                if (!target.createNewFile()) throw Failure("already_exists")
                try { FileOutputStream(selected.paths.checked(target)).use { it.write(bytes) } }
                catch (failure: Exception) { target.delete(); throw failure }
            }
            else -> throw Failure("invalid_request")
        }
        return JSONObject().put("session", selected.session).put("entry", json(selected, target))
    }

    private fun rename(message: JSONObject): JSONObject {
        val selected = requireScope(message)
        val source = entry(selected, message)
        mutable(selected, source)
        val target = selected.paths.child(source.parentFile ?: throw Failure("path_denied"), message.optString("name"))
        if (target.exists()) throw Failure("already_exists")
        checkActive(selected)
        if (!source.renameTo(target)) throw Failure("move_failed")
        forget(source)
        return JSONObject().put("session", selected.session).put("entry", json(selected, target))
    }

    private fun transfer(message: JSONObject, move: Boolean): JSONObject {
        val selected = requireScope(message)
        val source = entry(selected, message)
        if (source == selected.paths.root) throw Failure("root_immutable")
        val parent = directory(selected, message, "destinationId")
        val target = selected.paths.transferTarget(source, parent, message.optString("name", source.name))
        checkActive(selected)
        if (move) {
            mutable(selected, source)
            // Avoid copy/delete fallbacks, which could silently leave a partly moved directory.
            if (!source.renameTo(target)) throw Failure("move_failed")
            forget(source)
        } else {
            val temporary = selected.paths.child(parent, ".winoid-copy-${UUID.randomUUID()}")
            try {
                copyTree(selected, source, temporary, Budget(), 0)
                checkActive(selected)
                if (target.exists()) throw Failure("already_exists")
                if (!temporary.renameTo(target)) throw Failure("copy_failed")
            } catch (failure: Exception) {
                // Only remove this operation's newly allocated staging path.
                cleanupStaging(selected, temporary)
                throw failure
            }
        }
        return JSONObject().put("session", selected.session).put("entry", json(selected, target)).put("moved", move)
    }

    private data class Budget(var count: Int = 0, var bytes: Long = 0)
    private fun copyTree(selected: Scope, source: File, target: File, budget: Budget, depth: Int) {
        checkActive(selected)
        selected.paths.checked(source)
        selected.paths.checked(target)
        if (++budget.count > MAX_OPERATION_ENTRIES || depth > 64) throw Failure("operation_limit")
        if (source.isDirectory) {
            if (!target.mkdir()) throw Failure("copy_failed")
            (source.listFiles() ?: throw Failure("storage_unavailable")).forEach { child ->
                copyTree(selected, child, selected.paths.child(target, child.name), budget, depth + 1)
            }
        } else if (source.isFile) {
            if (!target.createNewFile()) throw Failure("already_exists")
            FileInputStream(selected.paths.checked(source)).use { input ->
                FileOutputStream(selected.paths.checked(target)).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        checkActive(selected)
                        val count = input.read(buffer)
                        if (count < 0) break
                        budget.bytes += count
                        if (budget.bytes > MAX_COPY_BYTES) throw Failure("operation_limit")
                        output.write(buffer, 0, count)
                    }
                }
            }
        } else throw Failure("unsupported_file")
    }

    private fun cleanupStaging(selected: Scope, target: File) {
        try {
            selected.paths.checked(target)
            if (target.isDirectory) target.listFiles()?.forEach { cleanupStaging(selected, it) }
            target.delete()
        } catch (_: Exception) { /* A concurrent symlink/path change must never widen cleanup. */ }
    }

    private fun delete(message: JSONObject): JSONObject {
        val selected = requireScope(message)
        val source = entry(selected, message)
        mutable(selected, source)
        if (!message.optBoolean("confirm", false)) throw Failure("confirmation_required")
        val recursive = message.optBoolean("recursive", false)
        if (source.isDirectory && !recursive && source.listFiles()?.isNotEmpty() == true) throw Failure("directory_not_empty")
        // Validate the entire subtree before deleting anything. Never follow symbolic links.
        val plan = ArrayList<File>()
        fun collect(file: File, depth: Int) {
            checkActive(selected)
            selected.paths.checked(file)
            if (plan.size >= MAX_OPERATION_ENTRIES || depth > 64) throw Failure("operation_limit")
            plan.add(file)
            if (file.isDirectory) (file.listFiles() ?: throw Failure("storage_unavailable")).forEach { collect(it, depth + 1) }
        }
        collect(source, 0)
        var deleted = 0
        for (file in plan.asReversed()) {
            checkActive(selected)
            if (!selected.paths.checked(file).delete()) {
                return JSONObject().put("session", selected.session).put("deleted", false).put("deletedEntries", deleted)
                    .put("partial", deleted > 0).put("notice", "delete_failed")
            }
            deleted++
        }
        forget(source)
        return JSONObject().put("session", selected.session).put("deleted", true).put("deletedEntries", deleted)
    }

    private fun forget(file: File) {
        val remove = entries.filterValues { it == file || it.toPath().startsWith(file.toPath()) }.keys.toList()
        remove.forEach { id -> entries.remove(id)?.let { ids.remove(it.absolutePath) } }
    }

    private fun checkActive(selected: Scope) {
        if (destroyed || Thread.currentThread().isInterrupted) throw Failure("cancelled")
        if (selected.kind == "shared" && !hasSharedAccess()) throw Failure("permission_denied")
    }

    private fun integer(message: JSONObject, key: String, default: Int, minimum: Int, maximum: Int): Int {
        if (!message.has(key)) return default
        val raw = message.opt(key)
        if (raw !is Number || raw.toDouble() != raw.toInt().toDouble() || raw.toInt() !in minimum..maximum) throw Failure("invalid_request")
        return raw.toInt()
    }

    private fun mime(file: File): String = if (file.isDirectory) "vnd.android.document/directory" else
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase(java.util.Locale.ROOT)) ?: "application/octet-stream"

    private fun schedule(type: String, requestId: String, reply: JavaScriptReplyProxy, work: () -> JSONObject) {
        try {
            worker.execute {
                try {
                    if (destroyed) throw Failure("cancelled")
                    send(reply, requestId, type, work())
                } catch (open: OpenRequest) {
                    activity.runOnUiThread {
                        try {
                            if (destroyed) throw Failure("cancelled")
                            if (scope?.kind == "shared" && !hasSharedAccess()) throw Failure("permission_denied")
                            activity.startActivity(open.intent)
                            send(reply, requestId, type, open.result)
                        } catch (failure: Failure) { send(reply, requestId, type, error = failure.code) }
                        catch (_: Exception) { send(reply, requestId, type, error = "system_app_unavailable") }
                    }
                } catch (failure: Failure) { send(reply, requestId, type, error = failure.code) }
                catch (failure: IllegalArgumentException) {
                    val code = failure.message?.takeIf { it in setOf("invalid_name", "invalid_destination", "already_exists", "root_immutable") } ?: "path_denied"
                    send(reply, requestId, type, error = code)
                }
                catch (_: SecurityException) { send(reply, requestId, type, error = "permission_denied") }
                catch (_: Exception) { send(reply, requestId, type, error = "storage_unavailable") }
            }
        } catch (_: RejectedExecutionException) { send(reply, requestId, type, error = "storage_busy") }
    }

    private fun send(reply: JavaScriptReplyProxy, requestId: String, type: String, data: JSONObject? = null, error: String? = null) {
        activity.runOnUiThread {
            if (activity.isDestroyed || destroyed) return@runOnUiThread
            try {
                reply.postMessage(JSONObject().put("type", type).put("requestId", requestId).put("ok", error == null).apply {
                    if (data != null) put("data", data)
                    if (error != null) put("error", error)
                }.toString())
            } catch (_: RuntimeException) { /* The originating document has closed. */ }
        }
    }

    fun destroy() {
        destroyed = true
        pending = null
        worker.shutdownNow()
    }

    companion object {
        private const val KEY_STARTUP_PERMISSION_PENDING = "startup-shared-permission-pending"
        private const val KEY_STARTUP_PERMISSION_RESULT = "startup-shared-permission-result"
        private const val RESULT_UNKNOWN = -1
        private const val RESULT_DENIED = 0
        private const val RESULT_GRANTED = 1
        private const val MAX_READ_BYTES = 16 * 1024 * 1024
        private const val MAX_NEW_TEXT_BYTES = 2048
        private const val MAX_LIST_ENTRIES = 500
        private const val MAX_NODES = 20000
        private const val MAX_OPERATION_ENTRIES = 10000
        private const val MAX_COPY_BYTES = 512L * 1024 * 1024
    }
}
