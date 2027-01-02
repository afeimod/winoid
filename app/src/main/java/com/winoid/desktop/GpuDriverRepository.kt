package com.winoid.desktop

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.UUID

/** Immutable installs keep an in-use driver valid when the selection changes. */
internal class GpuDriverRepository(private val root: File, private val api: Int) {
    data class Selection(val id: String, val file: File, val loader: String, val sha256: String) {
        val packageDirectory: File get() = if (file.parentFile!!.name == "lib" && file.parentFile!!.parentFile!!.name == "usr")
            file.parentFile!!.parentFile!!.parentFile!! else file.parentFile!!
        fun state() = JSONObject().put("id", id).put("library", file.path).put("loader", loader).put("sha256", sha256)
    }
    private val idPattern = Regex("[a-f0-9]{32}")
    private fun metadata(id: String): JSONObject {
        require(idPattern.matches(id)) { "gpu_driver_invalid_selection" }
        val json = JSONObject(File(root, "$id/meta.json").readText())
        val library = json.getString("libraryName")
        GpuDriverPackage.libraryFile(File(root, id), library)
        require(json.optString("loader") == "glibc" || api >= maxOf(28, json.optInt("minApi", 28))) { "gpu_driver_android_version" }
        return json.put("id", id).put("library", library)
            .put("name", json.optString("name", library).take(160))
    }
    fun selectedId(): String? = runCatching {
        val id = JSONObject(File(root, "selected.json").readText()).getString("id")
        metadata(id); id
    }.getOrNull()
    fun customDriver(): File? = selectedId()?.let { id -> File(root, "$id/" + metadata(id).getString("library")) }
    fun selection(): Selection? = selectedId()?.let(::installedSelection)
    fun installedSelection(id: String): Selection {
        val data = metadata(id)
        return Selection(id, File(root, "$id/" + data.getString("library")), data.optString("loader", "adrenotools"),
            data.optString("sha256", ""))
    }
    fun state(): JSONObject {
        val selected = selectedId()
        val entries = root.listFiles().orEmpty().filter { it.isDirectory && idPattern.matches(it.name) }
            .mapNotNull { runCatching { metadata(it.name) }.getOrNull() }.sortedBy { it.getString("name") }
        return JSONObject().put("directory", root.path).put("abi", "arm64-v8a")
            .put("selectedId", selected ?: JSONObject.NULL).put("drivers", JSONArray(entries))
            .put("customDriver", customDriver()?.path ?: JSONObject.NULL)
            .put("loader", entries.firstOrNull { it.getString("id") == selected }?.optString("loader", "adrenotools") ?: "")
            .put("name", entries.firstOrNull { it.getString("id") == selected }?.getString("name") ?: "")
    }
    fun select(id: String): JSONObject {
        if (id == "system") {
            val selected = File(root, "selected.json")
            check(!selected.exists() || selected.delete()) { "gpu_driver_selection_failed" }
            return state()
        }
        val data = metadata(id)
        val temporary = File(root, "selected.tmp")
        temporary.writeText(JSONObject().put("id", id).put("library", data.getString("library")).toString())
        check(temporary.renameTo(File(root, "selected.json"))) { "gpu_driver_selection_failed" }
        return state()
    }
    /** Register a versioned bundled driver without changing the user's selection. */
    fun ensureBundled(archiveSha256: String, librarySha256: String, name: String, input: () -> InputStream) {
        require(archiveSha256.matches(Regex("[a-f0-9]{64}")) && librarySha256.matches(Regex("[a-f0-9]{64}")))
        val id = archiveSha256.take(32)
        val current = runCatching { metadata(id) }.getOrNull()
        if (current?.optString("bundledArchiveSha256") == archiveSha256 &&
            current.optString("sha256") == librarySha256 && current.optBoolean("builtIn")) return
        check(root.mkdirs() || root.isDirectory)
        val stage = File(root, "stage-" + UUID.randomUUID().toString())
        val dest = File(root, id)
        try {
            val bytes = input().use { it.readBytes() }
            val actual = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
            require(actual == archiveSha256) { "gpu_driver_bundled_integrity" }
            GpuDriverPackage.extract(bytes.inputStream(), stage, api)
            val meta = File(stage, "meta.json")
            val data = JSONObject(meta.readText())
            require(data.getString("sha256") == librarySha256 && data.getString("loader") == "wrapper") {
                "gpu_driver_bundled_integrity"
            }
            data.put("builtIn", true).put("name", name).put("bundledArchiveSha256", archiveSha256)
            meta.writeText(data.toString())
            if (dest.exists()) check(dest.deleteRecursively())
            check(stage.renameTo(dest)) { "gpu_driver_install_failed" }
        } finally { stage.deleteRecursively() }
    }
    fun install(input: InputStream): JSONObject {
        check(root.mkdirs() || root.isDirectory)
        val id = UUID.randomUUID().toString().replace("-", "")
        val stage = File(root, "stage-$id"); val dest = File(root, id)
        try {
            GpuDriverPackage.extract(input, stage, api)
            check(stage.renameTo(dest)) { "gpu_driver_install_failed" }
            return select(id)
        } catch (error: Exception) {
            dest.deleteRecursively(); throw error
        } finally { stage.deleteRecursively() }
    }
}
