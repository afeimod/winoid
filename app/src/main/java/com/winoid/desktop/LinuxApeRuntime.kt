package com.winoid.desktop

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Generic, explicitly installed Linux APEs. HTML APEs never enter this launcher. */
internal class LinuxApeRuntime(private val context: Context, private val openDisplay: () -> Unit) {
    private val worker = Executors.newSingleThreadExecutor()
    private val root get() = File(context.noBackupFilesDir, "ape-linux")
    private class Session(val id: String, val appId: String, val config: LinuxApeConfig, val root: File, val nativeSession: File) {
        val archive get() = File(root, "incoming.zip")
        val game get() = File(root, "packages/" + config.sha256)
        val profile get() = File(root, "home")
        val log get() = File(root, "last.log")
        var process: Process? = null
    }
    private val sessions = linkedMapOf<String, Session>()

    fun handle(message: JSONObject, reply: (JSONObject?, String?) -> Unit) = worker.execute {
        try { reply(command(message), null) }
        catch (error: Exception) {
            android.util.Log.w("LinuxAPE", "Linux action failed", error)
            sessions[message.optString("session")]?.let(::stop)
            reply(null, (error as? IllegalArgumentException)?.message?.takeIf { it.startsWith("linux_") } ?: "linux_launch_failed")
        }
    }

    private fun command(m: JSONObject): JSONObject {
        val action = m.getString("action")
        val id = m.optString("session")
        if (action == "remove") {
            val appId = m.getString("appId"); require(validId(appId))
            sessions.values.filter { it.appId == appId }.forEach(::stop)
            sessions.entries.removeAll { it.value.appId == appId }
            LinuxRuntimeImage.deleteTree(File(root, appId)); return JSONObject()
        }
        if (action == "prepare") {
            val appId = m.getString("appId")
            require(validId(appId) && id.matches(Regex("[a-zA-Z0-9-]{1,80}")))
            sessions.values.filter { it.appId == appId }.forEach(::stop)
            sessions.entries.removeAll { it.value.appId == appId }
            val config = LinuxApeConfig.parse(m.getJSONObject("launcher"))
            val folder = File(root, appId).apply { mkdirs() }
            val nativeSession = File(Arm64Environment.base(context), "tmp/ape-" + java.security.MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).take(10).joinToString("") { "%02x".format(it) })
            val s = Session(id, appId, config, folder, nativeSession)
            s.archive.delete()
            val cached = File(s.game, ".winoid-package").takeIf { it.isFile }?.readText() == config.sha256
            require(cached || folder.usableSpace > config.size + config.unpackedSize + 512L * 1024 * 1024) { "linux_storage" }
            sessions[id] = s
            return JSONObject().put("cached", cached).put("environment", "linux-arm64")
        }
        val s = sessions[id] ?: return JSONObject().put("cancelled", true)
        when (action) {
            "chunk" -> {
                val bytes = Base64.decode(m.getString("data"), Base64.NO_WRAP)
                require(s.process == null && bytes.size <= 512 * 1024 && m.getLong("offset") == s.archive.length() &&
                    s.archive.length() + bytes.size <= s.config.size) { "linux_wrong_package" }
                s.archive.appendBytes(bytes)
            }
            "start" -> {
                require(s.process == null)
                if (File(s.game, ".winoid-package").takeIf { it.isFile }?.readText() != s.config.sha256) {
                    val stage = File(s.root, "stage")
                    LinuxApePackage.extract(s.archive, stage, s.config)
                    LinuxRuntimeImage.deleteTree(s.game); s.game.parentFile!!.mkdirs(); check(stage.renameTo(s.game)); s.archive.delete()
                }
                val core = Arm64Environment.prepare(context)
                s.profile.mkdirs(); s.nativeSession.mkdirs()
                val x11 = Arm64Environment.x11SocketDirectory(context).apply { mkdirs() }
                if (s.config.display == "x11") {
                    openDisplay()
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
                    while (!File(x11, "X13").exists() && System.nanoTime() < deadline) Thread.sleep(100)
                    require(File(x11, "X13").exists()) { "linux_x11_unavailable" }
                }
                val runner = File(context.applicationInfo.nativeLibraryDir, "libwinoid_arm64_runner.so")
                val builder = ProcessBuilder(listOf(runner.path, "run", File(s.game, s.config.entry).path) + s.config.args)
                    .directory(s.game).redirectErrorStream(true).redirectOutput(s.log)
                builder.environment().apply {
                    clear(); putAll(Arm64Environment.environment(context, core, s.game, s.profile))
                    put("WINOID_LINUX_PROFILE", s.profile.path)
                    put("WINOID_LINUX_RENDERER", s.config.renderer)
                    put("WINOID_LINUX_SESSION_DIR", s.nativeSession.path)
                    put("WINOID_LINUX_X11_SOCKET_DIR", x11.path)
                }
                s.process = builder.start()
            }
            "input" -> s.process?.takeIf { it.isAlive }?.outputStream?.apply {
                val text = m.getString("text"); require(text.length <= 4096); write(text.toByteArray()); flush()
            }
            "stop" -> stop(s)
            "status", "diagnostics" -> Unit
            else -> throw IllegalArgumentException("linux_invalid_action")
        }
        return status(s)
    }

    private fun status(s: Session): JSONObject {
        val child = s.process
        return JSONObject().put("environment", "linux-arm64").put("distribution", LinuxArm64Environment.manifest(context).getString("distribution"))
            .put("renderer", s.config.renderer).put("gpuReady", JSONObject.NULL).put("gpuProcess", "application")
            .put("gpuRenderer", MinecraftRendererConfig.hostBackend(s.config.renderer))
            .put("ended", child?.isAlive != true).put("code", child?.takeIf { !it.isAlive }?.exitValue() ?: JSONObject.NULL)
            .put("log", tail(s.log)).put("gpuLog", "").put("home", s.profile.path)
    }
    private fun tail(file: File): String = if (file.isFile) java.io.RandomAccessFile(file, "r").use { input ->
        input.seek((input.length() - 32768).coerceAtLeast(0)); val bytes = ByteArray((input.length() - input.filePointer).toInt()); input.readFully(bytes); String(bytes, Charsets.UTF_8)
    } else ""
    private fun validId(id: String) = id.matches(Regex("[a-z][a-z0-9.-]{1,62}"))
    private fun stop(s: Session) {
        s.process?.let { child ->
            if (child.isAlive) child.destroy()
            if (!child.waitFor(4, TimeUnit.SECONDS)) child.destroyForcibly()
        }
        s.archive.delete()
    }
    fun reset() = worker.execute { sessions.values.forEach(::stop); sessions.clear() }
    fun destroy() { reset(); worker.shutdown() }
}
