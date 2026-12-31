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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Fixed, hash-pinned Java client. Package HTML cannot select executables or JVM arguments. */
internal class MinecraftRuntime(private val context: Context, private val nativeDisplay: MinecraftNativeDisplay) {
    private val worker = Executors.newSingleThreadExecutor()
    private val root by lazy { File(context.noBackupFilesDir, "ape-minecraft") }
    private val pin by lazy { JSONObject(context.assets.open("minecraft-runtime.json").bufferedReader().use { it.readText() }) }
    private val renderers by lazy { JSONObject(context.assets.open("minecraft-renderers.json").bufferedReader().use { it.readText() }) }
    private val game get() = File(root, pin.getString("sha256"))
    private val profile get() = File(root, "profile")
    private val archive get() = File(root, "incoming.zip")
    private val log get() = File(root, "last.log")
    private val gpu by lazy { Arm64GpuService(context, File(root, "gpu-runtime")) }
    private var nativePresentation = true
    private var asyncReadback = true
    private var captureFps = 60
    private var process: Process? = null
    private var reader: Thread? = null
    private var session = ""
    private var mode = "software"
    private var previousGpuLog = ""
    private var previousGameLog = ""
    private var launchStage = "idle"
    private var lastGameExitCode: Int? = null
    private class Frame(val sequence: Long, val width: Int, val height: Int, val bytes: ByteArray)
    private class Stream(val id: String) {
        @Volatile var latest: Frame? = null
        @Volatile var ended = false
        @Volatile var exitCode: Int? = null
        @Volatile var locked = false
        @Volatile var fps = 0.0
        @Volatile var lastFrameAt = 0L
        @Volatile var transferFps = 0.0
        @Volatile var metrics = JSONObject()
        @Volatile var metricsAt = 0L
        var pending: Frame? = null
    }
    @Volatile private var stream: Stream? = null

    fun handle(message: JSONObject, reply: (JSONObject?, String?) -> Unit) {
        worker.execute {
            try { reply(command(message), null) }
            catch (error: Exception) {
                android.util.Log.w("Minecraft", "Game action failed", error)
                LaunchFailure.record(root, message.optString("action"), launchStage, error)
                runCatching { stop() }
                reply(null, (error as? IllegalArgumentException)?.message ?: "minecraft_launch_failed")
            }
        }
    }

    private fun command(m: JSONObject): JSONObject {
        val action = m.getString("action")
        val id = m.optString("session").take(80)
        if (action == "diagnostics") {
            val latest = MinecraftDiagnostics.latestCrash(profile)
            val startedAt = File(root, "last-started-at").readTextOrEmpty().toLongOrNull() ?: 0
            val lastMode = File(root, "last-renderer-mode").readTextOrEmpty().ifBlank { mode }
            val crash = latest?.takeIf { MinecraftDiagnostics.fromCurrentRun(it, startedAt) }
            val gameLog = tail(log, 128 * 1024)
            val failure = MinecraftDiagnostics.launchFailure(gameLog, gpu.logTail())
            return JSONObject()
                .put("hostVersion", BuildConfig.VERSION_NAME).put("mode", if (session.isEmpty()) "idle" else mode)
                .put("runtimePreparation", Arm64Environment.state(context)).put("launchFailure", LaunchFailure.read(root))
                .put("primaryFailure", failure?.let { JSONObject().put("code", it.code).put("stage", it.stage).put("detail", it.message) } ?: JSONObject())
                .put("environment", "linux-arm64").put("linuxImageId", LinuxArm64Environment.manifest(context).getString("imageId"))
                .put("linuxRoot", LinuxArm64Environment.root(context).path)
                .put("graphicsRoot", File(LinuxArm64Environment.root(context), "opt/winoid/graphics").path)
                .put("fps", stream?.takeIf { System.nanoTime() - it.lastFrameAt < 2_000_000_000L }?.fps ?: 0.0)
                .put("lastRendererMode", lastMode).put("launchStartedAt", startedAt)
                .put("gpuBackend", if (MinecraftRendererConfig.usesGpu(lastMode)) MinecraftRendererConfig.hostBackend(lastMode) else "none")
                .put("gpuSystemDriver", if (lastMode == "zink-custom" && gpu.driverState()?.optString("loader") == "wrapper")
                    "bionic-vulkan-wrapper-system" else MinecraftRendererConfig.systemDriver(lastMode))
                .put("kgslDevicePresent", File("/dev/kgsl-3d0").exists())
                .put("kgslDeviceReadable", File("/dev/kgsl-3d0").canRead()).put("kgslDeviceWritable", File("/dev/kgsl-3d0").canWrite())
                .put("mesaProvenance", File(LinuxArm64Environment.root(context), "opt/winoid/graphics/mesa/provenance.json")
                    .takeIf { it.isFile }?.let { JSONObject(it.readText()) } ?: JSONObject())
                .put("glVersionOverride", renderers.getJSONObject("modes").getJSONObject(MinecraftRendererConfig.mode(lastMode)).optString("MESA_GL_VERSION_OVERRIDE").ifEmpty { null } ?: JSONObject.NULL)
                .put("glslVersionOverride", renderers.getJSONObject("modes").getJSONObject(MinecraftRendererConfig.mode(lastMode)).optString("MESA_GLSL_VERSION_OVERRIDE").ifEmpty { null } ?: JSONObject.NULL)
                .put("rendererEnvironment", File(root, "last-renderer-environment.json").takeIf { it.isFile }?.let { JSONObject(it.readText()) } ?: JSONObject())
                .put("gameAlive", process?.isAlive == true)
                .put("gameExitCode", stream?.exitCode ?: lastGameExitCode ?: JSONObject.NULL)
                .put("gpuProcess", if (MinecraftRendererConfig.usesBionic(lastMode)) "bionic-service" else "game").put("gpuAlive", if (MinecraftRendererConfig.usesBionic(lastMode)) gpu.isAlive() else process?.isAlive == true && MinecraftRendererConfig.usesGpu(lastMode))
                .put("gpuReady", MinecraftRendererConfig.usesGpu(lastMode) && stream?.latest != null)
                .put("gpuInitialized", MinecraftRendererConfig.usesGpu(lastMode) && stream?.latest != null).put("gpuExitCode", gpu.exitCode() ?: JSONObject.NULL)
                .put("gameLog", gameLog).put("gpuLog", gpu.logTail()).put("display", if (nativePresentation) "native-texture" else "web-canvas")
                .put("displayMetrics", nativeDisplay.info()).put("frameMetrics", stream?.metrics ?: JSONObject())
                .put("customDriver", GpuDriverStore.state(context))
                .put("activeCustomDriver", gpu.driverState() ?: JSONObject.NULL)
                .put("previousGpuLog", previousGpuLog)
                .put("previousGameLog", previousGameLog)
                .put("previousJvmCrashFile", latest?.takeIf { it != crash }?.name ?: "")
                .put("jvmCrashFile", crash?.name ?: "").put("jvmCrashBytes", crash?.length() ?: 0)
                .put("jvmCrash", crash?.let { MinecraftDiagnostics.crashReport(it) } ?: "")
        }
        if (action == "remove") { stop(); check(root.deleteRecursively()); return JSONObject() }
        if (action == "prepare") {
            stop()
            require(Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a")) { "minecraft_arm64_required" }
            require(id.isNotBlank() && m.optLong("size") == pin.getLong("size")) { "minecraft_wrong_package" }
            root.mkdirs()
            LaunchFailure.clear(root)
            val cached = File(game, ".ready").readTextOrEmpty() == pin.getString("sha256")
            require(cached || root.usableSpace > pin.getLong("size") + pin.getLong("unpackedSize") + 512L * 1024 * 1024) { "minecraft_storage" }
            session = id
            return JSONObject().put("cached", cached)
        }
        if (session.isEmpty() || id != session) return JSONObject().put("cancelled", true)
        when (action) {
            "chunk" -> {
                val data = Base64.decode(m.getString("data"), Base64.NO_WRAP)
                require(process == null && data.size <= 512 * 1024 && archive.length() == m.getLong("offset") &&
                    archive.length() + data.size <= pin.getLong("size")) { "minecraft_wrong_package" }
                archive.appendBytes(data)
            }
            "start" -> {
                check(process == null)
                root.mkdirs()
                mode = MinecraftRendererConfig.mode(m.optString("renderer"))
                File(root, "last-started-at").writeText(System.currentTimeMillis().toString())
                File(root, "last-renderer-mode").writeText(mode)
                File(root, "last-renderer-environment.json").writeText("{}")
                log.writeText("WINOID_RENDER_MODE=$mode\nWINOID_GAME_STAGE=linux-runtime\n")
                gpu.resetLogs()
                launchStage = "linux-runtime"
                val shared = Arm64Environment.prepare(context)
                launchStage = "game-extraction"
                if (File(game, ".ready").readTextOrEmpty() != pin.getString("sha256")) unpack()
                launchStage = "player-profile"
                seedProfile()
                mode = MinecraftRendererConfig.mode(m.optString("renderer"))
                nativePresentation = m.optBoolean("nativeDisplay", true)
                asyncReadback = m.optString("readback", "async") != "sync"
                captureFps = m.optInt("captureFps", -1).let { if (it < 0) nativeDisplay.refreshRate() else if (it == 0) 0 else it.coerceIn(15, 240) }
                if (nativePresentation) nativeDisplay.prepare(id)
                File(root, "last-started-at").writeText(System.currentTimeMillis().toString())
                File(root, "last-renderer-mode").writeText(mode)
                File(root, "last-renderer-environment.json").writeText("{}")
                previousGpuLog = ""
                launchStage = "java"
                start(shared, id, m.optString("username"), m.optInt("memory", 1536),
                    m.optInt("width", 960).coerceIn(640, MinecraftDisplayConfig.MAX_WIDTH),
                    m.optInt("height", 540).coerceIn(360, MinecraftDisplayConfig.MAX_HEIGHT))
                return JSONObject().put("mode", mode).put("display", if (nativePresentation) "native-texture" else "web-canvas")
            }
            "input" -> {
                val op = m.optInt("op")
                if (op in 1..12) process?.let { send(it, op, m.optInt("x"), m.optInt("y")) }
            }
            "frame" -> return bridgeFrame(m)
            "status" -> return status()
            "stop" -> stop()
            else -> throw IllegalArgumentException("invalid_action")
        }
        return JSONObject()
    }

    private fun File.readTextOrEmpty() = if (isFile) readText() else ""
    private fun unpack() {
        val stage = File(root, "stage")
        MinecraftPackage.extract(archive, stage, pin.getString("sha256"), pin.getLong("size"), pin.getLong("unpackedSize"))
        game.deleteRecursively(); check(stage.renameTo(game))
        archive.delete()
    }

    private fun seedProfile() {
        if (File(profile, ".seeded").isFile) return
        profile.mkdirs()
        for (name in listOf("mods", "config", "resourcepacks", "shaderpacks", "saves", "options.txt", "servers.dat")) {
            val source = File(game, "client/$name")
            if (!source.exists()) continue
            if (source.isDirectory) source.walkTopDown().forEach { entry ->
                val target = File(profile, name + "/" + entry.relativeTo(source).path)
                if (entry.isDirectory) target.mkdirs()
                else if (!target.exists()) entry.copyTo(target)
            } else if (!File(profile, name).exists()) source.copyTo(File(profile, name))
        }
        File(profile, ".seeded").writeText("1")
    }

    private fun start(shared: File, id: String, requestedName: String, requestedMemory: Int, width: Int, height: Int) {
        lastGameExitCode = null
        val config = JSONObject(File(game, "launch.json").readText())
        val classpath = config.getJSONArray("classpath").let { array -> (0 until array.length()).joinToString(":") { File(game, array.getString(it)).path } }
        val username = requestedName.takeIf { it.matches(Regex("[A-Za-z0-9_]{1,16}")) } ?: "Player"
        val uuid = java.util.UUID.nameUUIDFromBytes("OfflinePlayer:$username".toByteArray()).toString().replace("-", "")
        val lib = File(game, "lib").path
        val graphics = File(LinuxArm64Environment.root(context), "opt/winoid/graphics")
        val paths = (MinecraftRendererConfig.libraryDirectories(mode, graphics.path) +
            listOf(File(shared, "lib").path, File(game, "lib").path, File(game, "java/lib").path, File(game, "java/lib/server").path)).joinToString(":")
        val loader = File(shared, "lib/ld-linux-aarch64.so.1").path
        val glfw = File(graphics, "minecraft/libglfw.so")
        require(glfw.isFile) { "minecraft_display_runtime_missing" }
        val args = listOf(loader, "--inhibit-cache", "--library-path", paths, File(game, "launcher").path,
            loader, "--inhibit-cache", "--library-path", paths, "--preload", "$lib/winoid-cpu.so", File(game, "java/bin/java").path,
            "-Xms256M", "-Xmx" + requestedMemory.coerceIn(768, 3072) + "M", "-XX:ActiveProcessorCount=4", "-XX:+UseG1GC", "-XX:-UsePerfData",
            "-Dwindow.width=$width", "-Dwindow.height=$height",
            "-Djava.awt.headless=true", "-Dorg.lwjgl.librarypath=$lib", "-Dorg.lwjgl.glfw.libname=" + glfw.path, "-Djava.library.path=$lib",
            "-Dorg.lwjgl.opengl.libname=" + File(graphics, "lib/libGL.so.1").path,
            "-Dorg.lwjgl.openal.libname=$lib/winoid-cpu.so",
            "-Duser.home=" + profile.path, "-Djava.io.tmpdir=" + File(root, "tmp").path,
            "-cp", classpath, config.getString("mainClass"), "--version", config.getString("version"),
            "--gameDir", profile.path, "--assetsDir", File(game, "client/assets").path, "--assetIndex", config.getString("assets"),
            "--username", username, "--uuid", uuid, "--accessToken", "0", "--userType", "msa", "--versionType", "release", "--width", width.toString(), "--height", height.toString())
        MinecraftDisplayConfig.prepare(profile)
        File(root, "tmp").mkdirs()
        val cache = File(root, "cache").apply { mkdirs() }
        val rendererEnvironment = MinecraftRendererConfig.environment(renderers, mode, graphics.path, cache.path).toMutableMap()
        File(root, "last-renderer-environment.json").writeText(JSONObject(rendererEnvironment).toString())
        log.writeText("WINOID_RENDER_MODE=$mode\nWINOID_GPU_BACKEND=" + MinecraftRendererConfig.hostBackend(mode) +
            "\nWINOID_GPU_PROCESS=${if (MinecraftRendererConfig.usesBionic(mode)) "bionic-service" else "game"}\nWINOID_GAME_ABI=glibc-aarch64\nWINOID_GAME_LOADER=$loader\nWINOID_GAME_LIBRARY_PATH=$paths\n" +
            if (rendererEnvironment.containsKey("MESA_GL_VERSION_OVERRIDE"))
                "WINOID_GL_COMPAT=experimental_version_override_3.3_glsl_330; missing_extensions_are_not_emulated\n" else "")
        if (MinecraftRendererConfig.usesBionic(mode)) {
            launchStage = "bionic-gpu-service"
            rendererEnvironment["VTEST_SOCKET_NAME"] = gpu.start(MinecraftRendererConfig.bionicBackend(mode))
            launchStage = "java"
        }
        rendererEnvironment["WINOID_READBACK"] = if (asyncReadback) "async" else "sync"
        rendererEnvironment["WINOID_CAPTURE_FPS"] = captureFps.toString()
        val sharedFrames=if(nativePresentation) MinecraftSharedFrames(File(root,"tmp/frame-"+java.util.UUID.randomUUID())) else null
        if (nativePresentation) rendererEnvironment["WINOID_FRAME_BOTTOM_UP"] = "1"
        if (sharedFrames!=null) rendererEnvironment["WINOID_FRAME_SHARED"] = sharedFrames.file.path
        File(root, "last-renderer-environment.json").writeText(JSONObject(rendererEnvironment).toString())
        File(root, "last-started-at").writeText(System.currentTimeMillis().toString())
        File(root, "last-renderer-mode").writeText(mode)
        val builder = ProcessBuilder(args).directory(profile).redirectError(ProcessBuilder.Redirect.appendTo(log))
        builder.environment().apply {
            clear(); putAll(Arm64Environment.environment(context, shared, game, profile))
            put("TMPDIR", File(root, "tmp").path)
            put("WINOID_WIDTH", width.toString()); put("WINOID_HEIGHT", height.toString())
            put("LOCPATH", File(game, "locale").path)
            putAll(rendererEnvironment)
        }
        val child = try { builder.start() } catch(error: Exception) { sharedFrames?.file?.delete(); throw error }
        process = child
        val output = Stream(id); stream = output
        reader = thread(name = "MinecraftDisplay") {
            val audio = runCatching { AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(44100).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(65536).build().apply { play() } }.getOrNull()
            try {
                DataInputStream(child.inputStream.buffered(256 * 1024)).use { input ->
                    var sequence = 0L
                    var reusableFrame = ByteArray(0)
                    var windowStarted = System.nanoTime(); var windowFrames = 0L
                    while (true) {
                        val w = Integer.reverseBytes(input.readInt()); val h = Integer.reverseBytes(input.readInt()); val size = Integer.reverseBytes(input.readInt())
                        if(w==0 && h==4 && size==16) {
                            val slot=Integer.reverseBytes(input.readInt()); val sw=Integer.reverseBytes(input.readInt())
                            val sh=Integer.reverseBytes(input.readInt()); input.readInt()
                            val frame=checkNotNull(sharedFrames).take(slot,sw,sh)
                            nativeDisplay.submit(sw,sh,frame)
                            output.latest=Frame(++sequence,sw,sh,ByteArray(0))
                            val now=System.nanoTime(); output.lastFrameAt=now; windowFrames++
                            if(now-windowStarted>=1_000_000_000L) {
                                output.transferFps=windowFrames*1e9/(now-windowStarted); windowStarted=now; windowFrames=0
                            }
                            continue
                        }
                        if (w == 0 && h == 2 && size == 4) { output.locked = Integer.reverseBytes(input.readInt()) != 0; continue }
                        if (w == 0 && h == 3 && size in listOf(32, 44, 48)) {
                            val values = LongArray(size / 4) { Integer.reverseBytes(input.readInt()).toLong() and 0xffffffffL }
                            val seconds = values[0] / 1e6
                            if (seconds > 0 && values[1] > 0) {
                                output.fps = values[1] / seconds; output.metricsAt = System.nanoTime()
                                output.metrics = JSONObject().put("renderFps", output.fps).put("readbackFps", values[2] / seconds)
                                    .put("droppedReadbacks", values[3]).put("readbackSubmitMs", values[4] / 1000.0 / values[1])
                                    .put("readbackMapMs", values[5] / 1000.0 / values[1]).put("pipeWriteMs", values[6] / 1000.0 / values[1])
                                    .put("captureCpuMs", values[7] / 1000.0 / values[1])
                                if (values.size >= 11) {
                                    val captures = values[8].coerceAtLeast(1)
                                    output.metrics.put("captureCalls", values[8]).put("readbackSubmissions", values[9])
                                        .put("backpressureDrops", values[10])
                                        .put("readbackSubmitPerCaptureMs", values[4] / 1000.0 / captures)
                                        .put("readbackMapPerCaptureMs", values[5] / 1000.0 / captures)
                                        .put("pipeWritePerFrameMs", values[6] / 1000.0 / values[2].coerceAtLeast(1))
                                }
                                if (values.size >= 12) output.metrics.put("gpuQueueMs", values[11] / 1000.0 / values[1])
                            }
                            continue
                        }
                        if (w == 0 && h == 44100 && size in 1..65536) {
                            val pcm = ByteArray(size); input.readFully(pcm)
                            if (foreground) audio?.write(pcm, 0, size, AudioTrack.WRITE_NON_BLOCKING)
                            continue
                        }
                        check(w in 640..MinecraftDisplayConfig.MAX_WIDTH && h in 360..MinecraftDisplayConfig.MAX_HEIGHT && size == w * h * 4)
                        val bytes = if (nativePresentation) {
                            if (reusableFrame.size != size) reusableFrame = ByteArray(size)
                            reusableFrame
                        } else ByteArray(size)
                        input.readFully(bytes)
                        if (nativePresentation) nativeDisplay.submit(w, h, bytes)
                        output.latest = Frame(++sequence, w, h, if (nativePresentation) ByteArray(0) else bytes)
                        val now = System.nanoTime(); output.lastFrameAt = now; windowFrames++
                        if (now - windowStarted >= 1_000_000_000L) {
                            output.transferFps = windowFrames * 1e9 / (now - windowStarted)
                            if (now - output.metricsAt > 2_000_000_000L) output.fps = output.transferFps
                            windowStarted = now; windowFrames = 0
                        }
                    }
                }
            } catch (_: Exception) {
                // The JVM log preserves details for startup and runtime failures.
            } finally {
                sharedFrames?.file?.delete()
                runCatching { audio?.release() }
                if (!child.waitFor(1000, TimeUnit.MILLISECONDS)) child.destroyForcibly()
                output.exitCode = runCatching { child.exitValue() }.getOrNull(); output.ended = true
            }
        }
    }

    private fun status(): JSONObject {
        val gameLog = tail(log, 128 * 1024)
        val gpuLog = gpu.logTail()
        val failure = MinecraftDiagnostics.launchFailure(gameLog, gpuLog)
        val renderer = gameLog.lineSequence().firstOrNull { "OpenGL Renderer: " in it }?.substringAfter("OpenGL Renderer: ")
            ?: if (MinecraftRendererConfig.usesGpu(mode)) "Mesa · " + MinecraftRendererConfig.hostBackend(mode) else "Mesa llvmpipe · CPU"
        return JSONObject().put("ended", stream?.ended ?: true).put("code", stream?.exitCode ?: lastGameExitCode)
        .put("error", failure?.code ?: "").put("failureStage", failure?.stage ?: "")
        .put("gpuReady", MinecraftRendererConfig.usesGpu(mode) && stream?.latest != null)
        .put("gpuAlive", if (MinecraftRendererConfig.usesBionic(mode)) gpu.isAlive() else MinecraftRendererConfig.usesGpu(mode) && process?.isAlive == true)
        .put("frames", stream?.latest?.sequence ?: 0).put("locked", stream?.locked ?: false).put("mode", mode).put("renderer", renderer)
        .put("fps", stream?.takeIf { System.nanoTime() - it.lastFrameAt < 2_000_000_000L }?.fps ?: 0.0)
        .put("transferFps", stream?.transferFps ?: 0.0).put("frameMetrics", stream?.metrics ?: JSONObject())
        .put("display", if (nativePresentation) "native-texture" else "web-canvas").put("displayMetrics", nativeDisplay.info())
        .put("frameWidth", stream?.latest?.width ?: 0).put("frameHeight", stream?.latest?.height ?: 0)
        .put("log", gameLog.takeLast(6000)).put("gpuLog", gpuLog)
    }

    private fun tail(file: File, size: Int): String = if (file.isFile) java.io.RandomAccessFile(file, "r").use { f ->
        f.seek((f.length() - size).coerceAtLeast(0)); val bytes = ByteArray((f.length() - f.filePointer).toInt()); f.readFully(bytes); String(bytes, Charsets.UTF_8)
    } else ""

    private fun bridgeFrame(m: JSONObject): JSONObject {
        if(nativePresentation)return JSONObject().put("display","native-texture")
        val live = stream ?: return JSONObject().put("cancelled", true)
        if (live.ended) return status()
        val offset = m.optInt("offset")
        if (offset == 0) live.pending = live.latest?.takeIf { it.sequence.toString() != m.optString("last") }
        val frame = live.pending ?: return JSONObject()
        require(offset in frame.bytes.indices)
        val n = minOf(320 * 1024, frame.bytes.size - offset)
        val more = offset + n < frame.bytes.size
        if (!more) live.pending = null
        return JSONObject().put("width", frame.width).put("height", frame.height).put("sequence", frame.sequence).put("more", more).put("data", Base64.encodeToString(frame.bytes, offset, n, Base64.NO_WRAP))
    }
    fun frame(id: String?, last: String?): WebResourceResponse? {
        val live = stream?.takeIf { it.id == id && !it.ended } ?: return null
        val frame = live.latest?.takeIf { it.sequence.toString() != last }
        return WebResourceResponse("application/octet-stream", null, 200, "OK",
            mapOf("Cache-Control" to "no-store", "X-Sequence" to (frame?.sequence?.toString() ?: ""), "X-Width" to (frame?.width?.toString() ?: ""), "X-Height" to (frame?.height?.toString() ?: "")), ByteArrayInputStream(frame?.bytes ?: ByteArray(0)))
    }
    private fun send(child: Process, op: Int, x: Int, y: Int) = MinecraftProcessInput.send(child, op, x, y)
    private fun stop() {
        nativeDisplay.stop()
        lastGameExitCode = stream?.exitCode ?: lastGameExitCode
        session = ""; stream = null
        process?.let { child ->
            runCatching { send(child, 0, 0, 0) }
            if (!child.waitFor(8, TimeUnit.SECONDS)) child.destroy()
            if (!child.waitFor(2, TimeUnit.SECONDS)) child.destroyForcibly()
            lastGameExitCode = runCatching { child.exitValue() }.getOrNull() ?: lastGameExitCode
            runCatching { child.outputStream.close() }
            previousGameLog = (previousGameLog + "\n" + tail(log, 64 * 1024)).takeLast(128 * 1024)
        }
        previousGpuLog = gpu.logTail(); gpu.stop()
        reader?.join(2000); reader=null
        process = null; archive.delete()
    }
    fun reset() = worker.execute { stop() }
    @Volatile var foreground = true
    fun destroy() { reset(); worker.shutdown() }
}
