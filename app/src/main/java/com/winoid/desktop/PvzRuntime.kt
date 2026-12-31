package com.winoid.desktop

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.util.Base64
import android.webkit.WebResourceResponse
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

/** Only the exact archive pinned in the APK may use this fixed SDL frontend. */
internal class PvzRuntime(private val context: Context, private val gpu: PvzGpuController? = null) {
    private val worker = Executors.newSingleThreadExecutor()
    private val root by lazy { File(context.noBackupFilesDir, "ape-pvz") }
    private val pin by lazy { context.assets.open("pvz.sha256").bufferedReader().use { it.readText().trim().split(' ') } }
    private val game get() = File(root, pin.first())
    private val archive get() = File(root, "incoming.zip")
    private val home get() = File(root, "profile")
    private val log get() = File(root, "last.log")
    private var process: Process? = null
    private var session = ""
    private var renderer = "software"
    private var speed = 1000
    private var sharedRoot: File? = null
    private var launchStage = "idle"
    @Volatile private var receivedAt = 0L
    @Volatile private var receivedFrames = 0L
    private var reportAt = 0L
    private var reportFrames = 0L
    @Volatile private var measuredFps = 0.0
    private class Frame(val sequence: Long, val data: ByteArray)
    private class Stream(val id: String) {
        @Volatile var latest: Frame? = null
        @Volatile var ended = false
        var exitCode: Int? = null
        var issue = ""
        // Held only while the trusted bridge reads a frame in bounded chunks.
        var pending: Frame? = null
    }
    @Volatile private var stream: Stream? = null
    @Volatile var foreground = true
        set(value) { field = value; gpu?.setPaused(!value) }

    fun handle(message: JSONObject, reply: (JSONObject?, String?) -> Unit) {
        worker.execute {
            try {
                val data = command(message)
                if (data != null) reply(data, null)
            } catch (error: Exception) {
                android.util.Log.w("PvzRuntime", "Game action failed", error)
                if (message.optString("action") != "input") {
                    LaunchFailure.record(root, message.optString("action"), launchStage, error)
                    runCatching { stop() }
                    reply(null, when (error) {
                        is PvzGpuController.Failure -> error.code
                        is IllegalArgumentException -> error.message
                        else -> "pvz_launch_failed"
                    })
                }
            }
        }
    }

    private fun command(msg: JSONObject): JSONObject? {
        val id = msg.optString("session").take(80)
        val action = msg.getString("action")
        if (action == "diagnostics") return JSONObject().put("hostVersion", BuildConfig.VERSION_NAME)
            .put("launchFailure", LaunchFailure.read(root)).put("gameLog", LaunchFailure.tail(log))
            .put("runtimeRoot", sharedRoot?.path ?: "").put("runtimePreparation", Arm64Environment.state(context))
        if (action == "remove") {
            stop()
            check(root.deleteRecursively())
            return JSONObject()
        }
        if (action == "prepare") {
            stop()
            require(Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a")) { "pvz_arm64_required" }
            require(id.isNotEmpty() && msg.optLong("size") == pin.last().toLong()) { "pvz_wrong_package" }
            session = id
            home.mkdirs()
            LaunchFailure.clear(root)
            val cached = game.isDirectory && listOf("pvz-portable", "main.pak", "lib/display.so", "egl.json")
                .all { File(game, it).length() > 0 }
            if (!cached) {
                if (game.exists()) check(game.deleteRecursively())
                File(root, "stage").deleteRecursively()
                require(root.usableSpace > pin.last().toLong() + 480L * 1024 * 1024) { "pvz_storage" }
            }
            return JSONObject().put("cached", cached)
        }
        if (session.isEmpty() || id != session) {
            if (action !in listOf("input", "stop")) return JSONObject().put("cancelled", true)
            return null
        }
        when (action) {
            "chunk" -> {
                val data = Base64.decode(msg.getString("data"), Base64.NO_WRAP)
                require(process == null && archive.length() == msg.getLong("offset") &&
                    archive.length() + data.size <= pin.last().toLong()) { "pvz_wrong_package" }
                archive.appendBytes(data)
            }
            "start" -> {
                check(process == null)
                launchStage = "game-extraction"
                if (!game.isDirectory) unpack()
                launchStage = "pvz-runtime"
                sharedRoot = Arm64Environment.preparePvz(context)
                speed = msg.optInt("speed", 1000).coerceIn(1000, 3000)
                val native = msg.optString("renderer") == "android" && gpu != null
                launchStage = "gpu"
                val socket = if (native) gpu!!.prepare(id, msg.getJSONObject("layout"), msg.optBoolean("performance", true)) else null
                renderer = if (socket != null) "android" else "software"
                launchStage = "game-process"
                start(id, socket)
                process?.let { send(it, 8, speed, 0) }
                return JSONObject().put("renderer", renderer).put("speed", speed)
            }
            "frame" -> return bridgeFrame(msg)
            "status" -> return status()
            "configure" -> {
                val next = msg.optInt("speed", speed)
                require(next in 1000..3000)
                process?.let { send(it, 8, next, 0) }
                speed = next
                return status()
            }
            "input" -> {
                val op = msg.optInt("op")
                if (op in 1..7) process?.let { send(it, op, msg.optInt("x"), msg.optInt("y")) }
                return null
            }
            "stop" -> stop()
            else -> throw IllegalArgumentException("invalid_action")
        }
        return JSONObject()
    }

    private fun unpack() {
        val hash = MessageDigest.getInstance("SHA-256")
        archive.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                hash.update(buf, 0, n)
            }
        }
        require(hash.digest().joinToString("") { "%02x".format(it) } == pin.first()) { "pvz_wrong_package" }
        val stage = File(root, "stage")
        check(stage.mkdir())
        ZipInputStream(archive.inputStream().buffered(128 * 1024)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val file = File(stage, entry.name)
                check(file.canonicalPath.startsWith(stage.canonicalPath + "/"))
                if (!entry.isDirectory) {
                    file.parentFile!!.mkdirs()
                    file.outputStream().use { zip.copyTo(it, 128 * 1024) }
                    check(file.setWritable(false, false))
                }
            }
        }
        check(stage.renameTo(game))
        archive.delete()
        root.listFiles()?.filter { it != game && it.name.matches(Regex("[a-f0-9]{64}")) }?.forEach { it.deleteRecursively() }
    }

    private fun start(id: String, socket: String?) {
        val runtime = checkNotNull(sharedRoot)
        val lib = File(game, "lib").path
        val runtimeLib = File(runtime, "lib").path
        val builder = ProcessBuilder(File(runtime, "lib/ld-linux-aarch64.so.1").path, "--inhibit-cache",
            "--library-path", "$runtimeLib:$lib", "--preload", "$runtimeLib/winoid-sdl.so", File(game, "pvz-portable").path)
            .directory(game).redirectError(log)
        builder.environment().apply {
            clear()
            putAll(Arm64Environment.environment(context, runtime, game, home))
            if (socket != null) put("WINOID_GLES_SOCKET", socket)
            put("SDL_VIDEODRIVER", "offscreen")
            put("SDL_AUDIODRIVER", "dummy")
            if (socket == null) {
                put("GALLIUM_DRIVER", "softpipe")
                put("LIBGL_ALWAYS_SOFTWARE", "1")
            }
            put("MESA_SHADER_CACHE_DISABLE", "true")
            put("LIBGL_DRIVERS_PATH", lib)
            put("__EGL_VENDOR_LIBRARY_FILENAMES", File(game, "egl.json").path)
        }
        measuredFps = 0.0; reportAt = 0L; reportFrames = 0L
        val child = builder.start()
        process = child
        val output = Stream(id)
        stream = output
        thread(name = "PvzDisplay") { readPackets(child, output) }
    }

    private fun readPackets(child: Process, output: Stream) {
        val audio = runCatching {
            AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(44100).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(65536).build().apply { play() }
        }.getOrNull()
        try {
            DataInputStream(child.inputStream.buffered(65536)).use { input ->
                val pcm = ByteArray(65536)
                var sequence = 0L
                while (true) {
                    val width = Integer.reverseBytes(input.readInt())
                    val height = Integer.reverseBytes(input.readInt())
                    val size = Integer.reverseBytes(input.readInt())
                    if (width == 0 && height == 1 && size == 8 && renderer == "android") {
                        input.readLong()
                        recordFrame()
                    } else if (width == 0 && height == 44100 && size in 1..pcm.size) {
                        input.readFully(pcm, 0, size)
                        if (foreground) audio?.write(pcm, 0, size, AudioTrack.WRITE_NON_BLOCKING)
                    } else {
                        check(width == 640 && height == 480 && size == width * height * 4)
                        val data = ByteArray(size)
                        input.readFully(data)
                        output.latest = Frame(++sequence, data)
                        recordFrame()
                    }
                }
            }
        } catch (_: java.io.EOFException) {
            // EOF also occurs when the Android process dies before sending a frame.
        } catch (error: Exception) {
            output.issue = "stream"
            android.util.Log.w("PvzRuntime", "Display closed", error)
        } finally {
            runCatching { audio?.release() }
            if (!child.waitFor(500, TimeUnit.MILLISECONDS)) child.destroyForcibly()
            output.exitCode = runCatching { child.exitValue() }.getOrNull()
            if (output.issue.isEmpty() && stream === output) {
                output.issue = runCatching { PvzAndroidRuntime.issue(log) }.getOrDefault("")
            }
            output.ended = true
        }
    }

    private fun recordFrame() {
        receivedFrames++
        reportFrames++
        val now = System.nanoTime()
        receivedAt = now
        if (reportAt == 0L) reportAt = now
        else if (now - reportAt >= 1000000000L) {
            measuredFps = reportFrames * 1e9 / (now - reportAt)
            reportFrames = 0L; reportAt = now
        }
    }

    private fun status(): JSONObject {
        val live = stream
        val result = if (renderer == "android") gpu?.info() ?: JSONObject() else JSONObject().put("renderer", "Mesa softpipe (CPU)")
        val issue = live?.issue?.takeIf { it.isNotEmpty() } ?: result.optString("issue")
        return result.put("mode", renderer).put("speed", speed).put("fps", if (System.nanoTime() - receivedAt > 2000000000L) 0.0 else measuredFps)
            .put("ended", live?.ended ?: true).put("code", live?.exitCode).put("issue", issue)
            .put("frames", receivedFrames)
    }

    // Some WebViews drop the custom header on intercepted requests. Keep the same
    // session check and transfer one immutable frame via the main-frame-only bridge.
    private fun bridgeFrame(msg: JSONObject): JSONObject {
        val live = stream ?: return JSONObject().put("cancelled", true)
        if (live.ended) return JSONObject().put("ended", true).put("code", live.exitCode)
            .put("issue", live.issue).put("frames", live.latest?.sequence ?: 0L)
        val offset = msg.optInt("offset")
        if (offset == 0) live.pending = live.latest?.takeIf { it.sequence.toString() != msg.optString("last") }
        val frame = live.pending ?: return JSONObject()
        require(offset in frame.data.indices)
        val length = minOf(320 * 1024, frame.data.size - offset)
        val more = offset + length < frame.data.size
        if (!more) live.pending = null
        return JSONObject().put("sequence", frame.sequence).put("more", more)
            .put("data", Base64.encodeToString(frame.data, offset, length, Base64.NO_WRAP))
    }

    fun frame(id: String?, last: String?): WebResourceResponse? {
        val live = stream?.takeIf { it.id == id && !it.ended } ?: return null
        val frame = live.latest?.takeIf { it.sequence.toString() != last }
        return WebResourceResponse("application/octet-stream", null, 200, "OK",
            mapOf("Cache-Control" to "no-store", "X-Sequence" to (frame?.sequence?.toString() ?: "")),
            ByteArrayInputStream(frame?.data ?: ByteArray(0)))
    }

    private fun send(child: Process, op: Int, x: Int, y: Int) {
        child.outputStream.apply {
            write(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putInt(op).putInt(x).putInt(y).array())
            flush()
        }
    }

    private fun stop() {
        session = ""
        stream = null
        receivedAt = 0L
        receivedFrames = 0L
        process?.let { child ->
            runCatching { send(child, 0, 0, 0) }
            if (!child.waitFor(1500, TimeUnit.MILLISECONDS)) child.destroyForcibly()
            runCatching { child.outputStream.close() }
        }
        process = null
        gpu?.stop()
        archive.delete()
    }

    fun reset() = worker.execute { stop() }
    fun destroy() { reset(); worker.shutdown() }
}
