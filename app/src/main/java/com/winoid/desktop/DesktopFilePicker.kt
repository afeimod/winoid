package com.winoid.desktop

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.FileProvider
import androidx.webkit.JavaScriptReplyProxy
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.util.UUID
import java.util.concurrent.Executors

/** Rooted, opaque, one-shot picker sessions. No caller supplied path or URI is accepted. */
internal class DesktopFilePicker(private val activity: Activity, private val event: (String, JSONObject) -> Unit) {
    private data class Session(val token: String, val types: List<String>, val multiple: Boolean,
        val title: String, val name: String?, val bytes: ByteArray?, val callback: (Array<Uri>?) -> Unit,
        val roots: Map<String, AndroidStoragePaths>, val entries: MutableMap<String, Pair<String, File>> = java.util.Collections.synchronizedMap(linkedMapOf()),
        val directoryCallback: ((File?) -> Unit)? = null) { @Volatile var canceled = false; @Volatile var savedFile: File? = null; var selecting = false }
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var pending: Session? = null
    @Volatile private var alive = true
    val isPicking get() = pending != null
    init {
        DesktopFilePickerBus.directoryHandler = { title, callback -> begin(emptyList(), false, title, null, null, {}, callback) }
        DesktopFilePickerBus.openHandler = { types, multiple, title, callback -> begin(types.toList(), multiple, title, null, null, callback) }
        DesktopFilePickerBus.saveHandler = { name, mime, bytes, callback -> begin(listOf(mime), false, "保存文件", name, bytes, { callback(it?.firstOrNull()) }) }
    }
    private fun begin(types: List<String>, multiple: Boolean, title: String, name: String?, bytes: ByteArray?, callback: (Array<Uri>?) -> Unit, directory: ((File?) -> Unit)? = null) {
        if (!alive || pending != null || (bytes?.size ?: 0) > 64 * 1024 * 1024) { callback(null); directory?.invoke(null); return }
        val roots = linkedMapOf<String, AndroidStoragePaths>()
        val app = activity.getExternalFilesDir(null) ?: File(activity.filesDir, "DesktopFiles")
        app.mkdirs(); roots["app"] = AndroidStoragePaths(app, false)
        val granted = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else activity.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        if (granted) { @Suppress("DEPRECATION") val shared = Environment.getExternalStorageDirectory(); roots["shared"] = AndroidStoragePaths(shared, true) }
        val s = Session(UUID.randomUUID().toString(), types.take(16), multiple, title.take(160), name?.take(120), bytes, callback, roots, directoryCallback=directory)
        pending = s
        val rootArray = JSONArray()
        roots.forEach { (scope, paths) -> rootArray.put(entry(s, scope, paths.root).put("scope", scope)) }
        event("xp:file-picker", JSONObject().put("event", "open").put("token", s.token).put("title", s.title)
            .put("multiple", multiple).put("mode", if (directory != null) "directory" else if (bytes == null) "open" else "save").put("name", name ?: "")
            .put("types", JSONArray(types)).put("roots", rootArray).put("sharedGranted", granted))
    }
    private fun entry(s: Session, scope: String, file: File): JSONObject {
        val id = synchronized(s.entries) { s.entries.entries.firstOrNull { it.value.first == scope && it.value.second == file }?.key ?: UUID.randomUUID().toString().also {
            require(s.entries.size < 10000) { "storage_limit" }; s.entries[it] = scope to file
        } }
        return JSONObject().put("id", id).put("name", if (file == s.roots[scope]?.root) { if (scope == "shared") "手机共享存储 (D:)" else "winoid 文件夹" } else file.name)
            .put("kind", if (file.isDirectory) "directory" else "file").put("size", if(file.isFile) file.length() else 0).put("mime", mime(file)).put("modified", file.lastModified())
    }
    private fun mime(file: File) = resolvedStorageMime(file.name)
    private fun accepts(s: Session, file: File): Boolean = matchesPickerType(s.types, file.name) { mime(file) }
    fun handle(type: String, message: JSONObject, requestId: String, reply: JavaScriptReplyProxy): Boolean {
        if(type != "desktopPicker") return false
        val s = pending
        if(s == null || message.optString("token") != s.token) { respond(reply, requestId, false, error="stale_session"); return true }
        if(message.optString("action")=="cancel") { cancel(); respond(reply,requestId,true); return true }
        if (message.optString("action")=="select") { if(s.selecting) { respond(reply,requestId,false,error="picker_busy"); return true }; s.selecting=true }
        worker.execute {
            if(s.canceled) return@execute
            try {
                fun safe(id: String): Pair<String,File> { val pair=s.entries[id] ?: error("invalid_id"); return pair.first to (s.roots[pair.first] ?: error("invalid_scope")).checked(pair.second) }
                val action=message.optString("action")
                if(action=="list") {
                    val (scope,dir)=safe(message.optString("id")); require(dir.isDirectory) { "not_directory" }
                    val offset=message.optInt("offset",0); require(offset in 0..10000) { "invalid_offset" }
                    val files=(dir.listFiles() ?: error("read_failed")).filter { runCatching { s.roots.getValue(scope).checked(it); it.isDirectory || accepts(s,it) }.getOrDefault(false) }.sortedWith(compareBy<File>{!it.isDirectory}.thenBy(String.CASE_INSENSITIVE_ORDER){it.name})
                    val result=JSONArray(); files.drop(offset).take(200).forEach { result.put(entry(s,scope,it)) }
                    val data=JSONObject().put("entries",result).put("nextOffset",if(offset+200<files.size) offset+200 else JSONObject.NULL)
                    activity.runOnUiThread { if(pending===s) respond(reply,requestId,true,data) }
                } else if(action=="thumbnail") {
                    val (scope, file) = safe(message.optString("id"))
                    require(file.isFile) { "is_directory" }
                    val maxEdge = if (message.has("maxEdge")) {
                        MediaThumbnailPolicy.maxEdge(message.opt("maxEdge")) ?: error("invalid_request")
                    } else MediaThumbnailPolicy.DEFAULT_MAX_EDGE
                    val data = MediaThumbnailRenderer.render(activity, thumbnailSource(s, scope, file), maxEdge) {
                        alive && !s.canceled && pending === s
                    }
                    activity.runOnUiThread { if (pending === s && !s.canceled) respond(reply, requestId, true, data) }
                } else if(action=="select") {
                    var selectedDirectory: File? = null
                    val selected = if(s.directoryCallback!=null) {
                        val (_,dir)=safe(message.optString("id")); require(dir.isDirectory) { "not_directory" }; selectedDirectory=dir; emptyArray<Uri>()
                    } else if(s.bytes!=null) {
                        val (scope,dir)=safe(message.optString("id"))
                        require(dir.isDirectory) { "not_directory" }
                        val target=s.roots.getValue(scope).child(dir,message.optString("name"))
                        require(!target.exists()) { "already_exists" }
                        check(!s.canceled) { "cancelled" }
                        require(target.createNewFile()) { "already_exists" }
                        s.savedFile = target
                        try {
                            target.outputStream().use {
                                check(!s.canceled) { "cancelled" }
                                it.write(s.bytes)
                                check(!s.canceled) { "cancelled" }
                            }
                        } catch(e:Exception) {
                            target.delete()
                            throw e
                        }
                        arrayOf(FileProvider.getUriForFile(activity,activity.packageName+".systemfiles",target))
                    } else {
                        val ids=message.optJSONArray("ids") ?: error("invalid_selection"); require(ids.length() in 1..(if(s.multiple) 32 else 1)) { "invalid_selection" }
                        (0 until ids.length()).map { safe(ids.getString(it)).second }.distinct().map { file ->
                            require(file.isFile && accepts(s,file)) { "file_not_allowed" }
                            FileProvider.getUriForFile(activity,activity.packageName+".systemfiles",file)
                        }.toTypedArray()
                    }
                    activity.runOnUiThread { if(pending===s) { pending=null; respond(reply,requestId,true); s.callback(selected); s.directoryCallback?.invoke(selectedDirectory); event("xp:file-picker",JSONObject().put("event","closed").put("token",s.token)) } }
                } else error("unsupported_action")
            } catch(e:Exception) { activity.runOnUiThread { s.selecting=false; respond(reply,requestId,false,error=e.message?.take(120) ?: "picker_failed") } }
        }
        return true
    }
    /** The picker token and entry ID authorize previews; paths and URIs never enter JS. */
    private fun thumbnailSource(s: Session, scope: String, file: File): DesktopMediaSource {
        val size = file.length()
        val uri = FileProvider.getUriForFile(activity, activity.packageName + ".systemfiles", file)
        return DesktopMediaSource(file.name, mime(file), size, uri) { offset, length ->
            check(alive && !s.canceled && pending === s) { "cancelled" }
            val checked = s.roots.getValue(scope).checked(file)
            check(checked.isFile && checked.length() == size) { "source_changed" }
            val input = FileInputStream(checked)
            try { input.channel.position(offset) } catch (failure: Exception) { input.close(); throw failure }
            object : FilterInputStream(input) {
                private var remaining = length
                override fun read(): Int {
                    if (remaining <= 0L) return -1
                    val value = super.read()
                    if (value >= 0) remaining--
                    return value
                }
                override fun read(bytes: ByteArray, start: Int, count: Int): Int {
                    if (remaining <= 0L) return -1
                    val read = super.read(bytes, start, minOf(count.toLong(), remaining).toInt())
                    if (read > 0) remaining -= read
                    return read
                }
            }
        }
    }
    private fun respond(reply: JavaScriptReplyProxy,id:String,ok:Boolean,data:JSONObject=JSONObject(),error:String?=null) {
        runCatching { reply.postMessage(JSONObject().put("type","desktopPicker").put("requestId",id).put("ok",ok).put("data",data).apply { if(error!=null)put("error",error) }.toString()) }
    }
    fun cancel() {
        val s=pending ?: return
        pending=null
        s.canceled=true
        worker.execute { s.savedFile?.let { file -> runCatching { file.delete() } } }
        s.callback(null)
        s.directoryCallback?.invoke(null)
        event("xp:file-picker",JSONObject().put("event","closed").put("token",s.token))
    }
    fun destroy() { alive=false; cancel(); DesktopFilePickerBus.directoryHandler=null; DesktopFilePickerBus.openHandler=null; DesktopFilePickerBus.saveHandler=null; worker.shutdown() }
}
