package com.winoid.desktop

import android.content.Context
import android.util.Base64
import android.os.Environment
import com.winoid.desktop.apps.x11.X11ResolutionLink
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Generic, explicitly installed Linux APEs. HTML APEs never enter this launcher. */
internal class LinuxApeRuntime(private val context: Context, private val openDisplay: (Boolean) -> Unit,
                               private val display: MinecraftNativeDisplay) {
    private val worker = Executors.newSingleThreadExecutor()
    private val root get() = File(context.noBackupFilesDir, "ape-linux")
    private class Session(val id: String, val appId: String, val config: LinuxApeConfig, val root: File, val nativeSession: File) {
        val archive get() = File(root, "incoming.zip")
        val game get() = File(root, "packages/" + config.sha256)
        val profile get() = File(root, "home")
        val log get() = File(root, "last.log")
        var process: Process? = null
        var pump: Thread? = null
        var gpu: Arm64GpuService? = null
        var gpuLog = ""
        var gpuRenderer = ""
        var renderer = config.renderer
        var features: JSONObject? = null
        var compositing: String? = null
        var wineGL: String? = null
        var wineVulkan: String? = null
        var vulkanDevice: String? = null
        var fixedResolution = false
        var wineStage = ""
        var wineGraphics = ""
        var wineResolution = ""
        var wineDriver: WineVulkanDriver.Prepared? = null
        var d3d9 = ""
        var d3d9Adapter = ""
        var d3d9Driver = ""
        var dxvkLog = ""
        var audio: WineAudioStream? = null
        var audioBytes = 0L
        var audioError = ""
        var audioPort = 0
        @Volatile var frameSize = 0 to 0
        @Volatile var frames = 0L
    }
    private val sessions = linkedMapOf<String, Session>()
    private var active: Session? = null

    fun handle(message: JSONObject, reply: (JSONObject?, String?) -> Unit) = worker.execute {
        try { reply(command(message), null) }
        catch (error: Exception) {
            android.util.Log.w("LinuxAPE", "Linux action failed", error)
            sessions[message.optString("session")]?.let(::stop)
            reply(null, (error as? IllegalArgumentException)?.message?.takeIf { it.startsWith("linux_") || it.startsWith("wine_") } ?: "linux_launch_failed")
        }
    }

    private fun command(m: JSONObject): JSONObject {
        val action = m.getString("action")
        val id = m.optString("session")
        if (action == "wineSettingsGet") return WineGlobalSettings.state(context)
        if (action == "wineSettingsSave") {
            require(sessions.values.none { it.process?.isAlive == true && WineGlobalSettings.isWine(it.game) }) { "wine_settings_running" }
            return WineGlobalSettings.save(context, m.getJSONObject("settings"))
        }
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
                .selectDisplay(m.optString("displayMode").takeIf { m.has("displayMode") })
            val folder = File(root, appId).apply { mkdirs() }
            val nativeSession = File(Arm64Environment.base(context), "tmp/ape-" + java.security.MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).take(10).joinToString("") { "%02x".format(it) })
            val s = Session(id, appId, config, folder, nativeSession)
            s.archive.delete()
            val cached = File(s.game, ".winoid-package").takeIf { it.isFile }?.readText() == config.sha256
            require(cached || folder.usableSpace > config.size + config.unpackedSize + 512L * 1024 * 1024) { "linux_storage" }
            sessions[id] = s
            return JSONObject().put("cached", cached).put("environment", if (config.bionic) "bionic-arm64" else "linux-arm64").put("display", presentation(s))
        }
        val s = sessions[id] ?: return JSONObject().put("cancelled", true)
        when (action) {
            "chunk" -> {
                val bytes = Base64.decode(m.getString("data"), Base64.NO_WRAP)
                require(s.process == null && bytes.size <= 512 * 1024 && m.getLong("offset") == s.archive.length() &&
                    s.archive.length() + bytes.size <= s.config.size) { "linux_wrong_package" }
                s.archive.appendBytes(bytes)
                return JSONObject()
            }
            "start" -> {
                require(s.process == null)
                if (File(s.game, ".winoid-package").takeIf { it.isFile }?.readText() != s.config.sha256) {
                    val stage = File(s.root, "stage")
                    LinuxApePackage.extract(s.archive, stage, s.config)
                    LinuxRuntimeImage.deleteTree(s.game); s.game.parentFile!!.mkdirs(); check(stage.renameTo(s.game)); s.archive.delete()
                }
                // The Bionic prefix is fixed at build time. Do not replace its
                // libraries while another Wine process is using them.
                if (s.config.bionic) require(sessions.values.none { it !== s && it.process?.isAlive == true && it.config.bionic }) { "wine_settings_running" }
                val core = if (s.config.bionic) BionicWineEnvironment.prepare(context, s.game) else Arm64Environment.prepare(context)
                s.profile.mkdirs(); s.nativeSession.mkdirs()
                val wineGlobal = WineGlobalSettings.prepare(context, s.game, s.nativeSession, s.config.entry)
                s.fixedResolution = wineGlobal?.size != null
                s.wineGraphics = wineGlobal?.graphics.orEmpty()
                s.wineResolution = if (wineGlobal == null) "" else wineGlobal.size?.let { "${it.first}x${it.second}" } ?: "auto"
                if (wineGlobal != null && File(s.game, "audio.sh").isFile) {
                    s.audioPort = java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { it.localPort }
                    s.audio = WineAudioStream(s.nativeSession)
                }
                val x11 = Arm64Environment.x11SocketDirectory(context).apply { mkdirs() }
                s.log.delete()
                startGpu(s, core, wineGlobal)
                if (wineGlobal != null) s.wineDriver = WineVulkanDriver.prepare(context, s.game, s.nativeSession, s.renderer, s.config.bionic)
                if (s.config.display == "x11" || s.config.bionic && s.config.nativeTexture) {
                    openDisplay(s.config.display == "x11")
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
                    while (!File(x11, "X13").exists() && System.nanoTime() < deadline) Thread.sleep(100)
                    require(File(x11, "X13").exists()) { "linux_x11_unavailable" }
                    if (wineGlobal != null) {
                        val size = wineGlobal.size ?: if (s.config.bionic && s.config.nativeTexture)
                            m.optInt("width", 1024).coerceIn(640, MinecraftDisplayConfig.MAX_WIDTH) to
                                m.optInt("height", 720).coerceIn(360, MinecraftDisplayConfig.MAX_HEIGHT) else null
                        s.frameSize = X11ResolutionLink.configureWine(size)
                    }
                }
                val runner = File(context.applicationInfo.nativeLibraryDir, "libwinoid_arm64_runner.so")
                val args = s.config.args.toMutableList()
                val shared = if (s.config.nativeTexture) {
                    active?.let(::stop)
                    val width = wineGlobal?.size?.first ?: m.optInt("width", 1024).coerceIn(640, MinecraftDisplayConfig.MAX_WIDTH)
                    val height = wineGlobal?.size?.second ?: m.optInt("height", 720).coerceIn(360, MinecraftDisplayConfig.MAX_HEIGHT)
                    s.frameSize = width to height
                    args.addAll(listOf(width.toString(), height.toString()))
                    val file = File(s.nativeSession, "frames")
                    check(file.createNewFile())
                    active = s
                    display.prepare(s.id)
                    MinecraftSharedFrames(file)
                } else null
                val builder = ProcessBuilder(listOf(runner.path, if (s.config.bionic) "bionic-run" else "run", File(s.game, wineGlobal?.entry ?: s.config.entry).path) + args)
                    .directory(s.game).redirectErrorStream(true).redirectOutput(s.log)
                builder.environment().apply {
                    clear(); putAll(if (s.config.bionic) BionicWineEnvironment.environment(context, core, s.game, s.profile)
                        else Arm64Environment.environment(context, core, s.game, s.profile))
                    put("WINOID_LINUX_PROFILE", s.profile.path)
                    put("WINOID_LINUX_RENDERER", s.renderer)
                    put("WINOID_LINUX_SESSION_DIR", s.nativeSession.path)
                    if (wineGlobal != null) put("WINOID_WINE_GLOBAL_HOST", wineGlobal.root.path)
                    s.wineDriver?.let { driver ->
                        driver.directory?.let { put("WINOID_WINE_DRIVER_HOST", it.path) }
                    }
                    if (s.audioPort > 0) put("WINOID_WINE_AUDIO_PORT", s.audioPort.toString())
                    if (wineGlobal != null) {
                        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                        val exagear = File(Environment.getExternalStorageDirectory(), "exagear")
                        require((downloads.isDirectory || downloads.mkdirs()) && downloads.canRead() &&
                            (exagear.isDirectory || exagear.mkdirs()) && exagear.canRead()) { "wine_storage_permission" }
                        put("WINOID_WINE_DOWNLOAD_HOST", downloads.path)
                        put("WINOID_WINE_EXAGEAR_HOST", exagear.path)
                    }
                    if (wineGlobal != null && s.config.display == "x11") {
                        put("WINOID_WINE_DESKTOP", "${s.frameSize.first}x${s.frameSize.second}")
                    }
                    if (s.config.nativeTexture) {
                        put("WINOID_LINUX_PRESENTATION", "native")
                        if (!s.config.bionic) remove("WINOID_LINUX_X11_SOCKET_DIR")
                    } else if (s.config.display == "x11") {
                        put("WINOID_LINUX_PRESENTATION", "x11")
                        put("WINOID_LINUX_X11_SOCKET_DIR", x11.path)
                    }
                    put("WINOID_LINUX_GPU_TRANSPORT", if (s.config.directMesa) "direct" else if (s.gpu != null || wineGlobal != null && s.config.gpuCandidates().isNotEmpty()) "virpipe" else "direct")
                }
                val process = builder.start()
                s.process = process
                if (shared != null) s.pump = kotlin.concurrent.thread(name = "LinuxApeFrames") {
                    var slot = 0
                    val initial = s.frameSize
                    try {
                        while (!Thread.currentThread().isInterrupted && process.isAlive) {
                            val frame = shared.tryTakeLinux(slot, initial.first, initial.second)
                            if (frame == null) { Thread.sleep(6); continue }
                            display.submit(frame.width, frame.height, frame)
                            if (frame.width != s.frameSize.first || frame.height != s.frameSize.second)
                                s.frameSize = frame.width to frame.height
                            slot = (slot + 1) % 3
                            s.frames++
                        }
                    } catch (_: InterruptedException) { /* session stopped */ }
                    catch (_: IllegalArgumentException) { process.destroy() }
                }
                kotlin.concurrent.thread(name = "LinuxApeExit", isDaemon = true) {
                    process.waitFor()
                    runCatching { worker.execute { if (s.process === process) releaseSession(s) } }
                }
            }
            "input" -> {
                s.process?.takeIf { it.isAlive }?.outputStream?.apply {
                    val text = m.getString("text"); require(text.length <= 4096); write(text.toByteArray()); flush()
                }
                if (s.config.nativeTexture) return JSONObject()
            }
            "stop" -> stop(s)
            "status", "diagnostics" -> Unit
            else -> throw IllegalArgumentException("linux_invalid_action")
        }
        return status(s)
    }

    private fun startGpu(s: Session, core: File, wine: WineGlobalSettings.Prepared?) {
        if (s.config.bionic && s.config.directMesa) {
            s.gpuLog += "WINOID_RUNTIME_ABI=bionic-aarch64\nWINOID_GPU_TRANSPORT=direct\n"
            return
        }
        val candidates = s.config.gpuCandidates()
        if (candidates.isEmpty()) return
        if (s.config.directMesa) {
            if (wine != null) {
                // Wine validates its own WGL/Vulkan paths. An EGL preflight
                // must not gate GDI, DXVK, or an explicitly selected driver.
                if (s.renderer == "auto") s.renderer = "zink"
                s.gpuLog += "WINOID_GPU_VALIDATION=wine\n"
                return
            }
            // Manual selection goes straight to Wine. Auto only probes glibc Mesa.
            if (s.renderer != "auto") return
            for (mode in candidates) {
                try {
                    val (passed, log) = LinuxMesaProbe.probe(context, if (mode == "android") "kgsl" else mode)
                    s.gpuLog += log + "\n"
                    if (passed) { s.renderer = mode; return }
                } catch (error: java.io.IOException) {
                    s.gpuLog += "LINUX_GPU_FAILED=$mode " + error.message + "\n"
                }
            }
            throw IllegalArgumentException("linux_gpu_unavailable")
        }
        // The socket and frames are per launch. Shader caches survive stop.
        val service = Arm64GpuService(context, s.nativeSession, File(s.root, "gpu-cache"))
        for (mode in candidates) {
            service.resetLogs()
            try {
                if (MinecraftRendererConfig.usesBionic(mode))
                    service.start(MinecraftRendererConfig.bionicBackend(mode), checkDesktopGL = false)
                else service.startMesa(mode, if (s.config.bionic) Arm64Environment.prepare(context) else core)
                s.renderer = mode
                s.gpu = service
                return
            } catch (error: Exception) {
                service.stop()
                s.gpuLog += "LINUX_GPU_FAILED=$mode " + error.message + "\n" + service.logTail() + "\n"
            }
        }
        if (wine == null) throw IllegalArgumentException("linux_gpu_unavailable")
        s.gpuLog += "WINOID_WINE_GL_SERVICE=unavailable; continuing with the selected Vulkan driver\n"
    }

    private fun status(s: Session): JSONObject {
        val child = s.process
        val (width, height) = s.frameSize
        val gpu = s.gpu
        val direct = s.config.directMesa && s.renderer != "software"
        val bridged = !direct && s.config.gpuCandidates().isNotEmpty()
        val log = tail(s.log)
        // Retain feature reports when verbose Chromium logs roll out of the tail.
        log.lineSequence().lastOrNull { it.startsWith("LINBOX_GPU_FEATURES=") }?.let { line ->
            runCatching { JSONObject(line.substringAfter('=')) }.getOrNull()?.let { s.features = it }
        }
        log.lineSequence().lastOrNull { it.startsWith("LINBOX_COMPOSITING=") }?.let {
            s.compositing = it.substringAfter('=').substringBefore(' ')
        }
        // Wine reports the result of its WGL pixel readback independently of Chromium.
        for (line in log.lineSequence()) when {
            line.startsWith("WINOID_WINE_STAGE=") -> s.wineStage = line.substringAfter('=').trim()
            line.startsWith("WINOID_D3D9=") -> s.d3d9 = line.substringAfter('=').trim()
            line.startsWith("WINOID_D3D9_ADAPTER=") -> s.d3d9Adapter = line.substringAfter('=').trim()
            line.startsWith("WINOID_D3D9_DRIVER=") -> s.d3d9Driver = line.substringAfter('=').trim()
            line.startsWith("WINOID_WGL=") -> s.wineGL = line.substringAfter('=')
            direct && line.startsWith("WINOID_WGL_RENDERER=") -> s.gpuRenderer = line.substringAfter('=')
            line.startsWith("WINOID_VULKAN=") -> s.wineVulkan = line.substringAfter('=')
            line.startsWith("WINOID_VULKAN_DEVICE=") -> s.vulkanDevice = line.substringAfter('=')
        }
        File(s.nativeSession, "wine-stage").takeIf { it.isFile }?.readText()?.trim()?.takeIf {
            it in setOf("prefix", "components", "registry", "fonts", "opengl", "vulkan", "d3d", "ready", "failed")
        }?.let { s.wineStage = it }
        val connected = gpu?.isAlive() == true && gpu.ready()
        val ready = connected && (s.wineGL == "virgl_passed" || s.compositing?.startsWith("enabled") == true)
        val dxvkFiles = File(s.nativeSession, "dxvk").listFiles().orEmpty().filter { it.isFile && it.extension == "log" }.sortedByDescending { it.lastModified() }.take(4)
        if (dxvkFiles.isNotEmpty()) s.dxvkLog = dxvkFiles.joinToString("\n") { it.name + "\n" + tail(it) }.takeLast(32768)
        val hardwareD3D = s.d3d9 == "pixel_passed" && s.d3d9Adapter.isNotBlank() &&
            !Regex("llvmpipe|lavapipe|softpipe|software", RegexOption.IGNORE_CASE).containsMatchIn(s.d3d9Adapter)
        return JSONObject().put("display", presentation(s))
            .put("frames", s.frames).put("frameWidth", width).put("frameHeight", height)
            .put("fixedResolution", s.fixedResolution)
            .put("wineResolution", s.wineResolution)
            .put("wineStage", s.wineStage)
            .put("wineGraphics", s.wineGraphics).put("d3d9", s.d3d9)
            .put("audioBytes", s.audio?.bytes ?: s.audioBytes).put("audioError", s.audio?.error ?: s.audioError)
            .put("d3d9Adapter", s.d3d9Adapter).put("d3d9Driver", s.d3d9Driver).put("dxvkLog", s.dxvkLog)
            .put("displayMetrics", if (active === s) display.info() else JSONObject())
            .put("environment", if (s.config.bionic) "bionic-arm64" else "linux-arm64")
            .put("distribution", if (s.config.bionic) "Android Bionic" else LinuxArm64Environment.manifest(context).getString("distribution"))
            .put("renderer", s.renderer).put("requestedRenderer", s.config.renderer)
            .put("gpuBackend", s.renderer).put("chromiumFeatures", s.features)
            .put("wineGL", s.wineGL).put("driver", s.wineDriver?.state ?: gpu?.driverState())
            .put("wineVulkan", s.wineVulkan).put("vulkanDevice", s.vulkanDevice)
            .put("gpuReady", when { s.wineGraphics == "dxvk" && s.d3d9.isNotEmpty() -> hardwareD3D; direct -> s.wineGL == "direct_passed"; bridged -> ready; else -> JSONObject.NULL })
            .put("gpuProcess", when {
                s.config.bionic && direct -> "bionic-direct"
                direct -> "glibc-direct"
                !bridged -> "application"
                MinecraftRendererConfig.usesBionic(s.renderer) -> "bionic-virpipe"
                MinecraftRendererConfig.usesGpu(s.renderer) -> "glibc-virpipe"
                else -> "virpipe"
            })
            .put("gpuRenderer", if (s.wineGraphics == "dxvk" && s.d3d9Adapter.isNotBlank()) s.d3d9Adapter else if (bridged || direct) gpu?.renderer() ?: s.gpuRenderer else
                if (s.renderer == "software") "CPU" else MinecraftRendererConfig.hostBackend(s.renderer))
            .put("ended", child?.isAlive != true).put("code", child?.takeIf { !it.isAlive }?.exitValue() ?: JSONObject.NULL)
            .put("log", log).put("gpuLog", s.gpuLog + gpu?.logTail().orEmpty()).put("home", s.profile.path)
    }
    private fun tail(file: File): String = if (file.isFile) java.io.RandomAccessFile(file, "r").use { input ->
        input.seek((input.length() - 32768).coerceAtLeast(0)); val bytes = ByteArray((input.length() - input.filePointer).toInt()); input.readFully(bytes); String(bytes, Charsets.UTF_8)
    } else ""
    private fun validId(id: String) = id.matches(Regex("[a-z][a-z0-9.-]{1,62}"))
    private fun presentation(s: Session) = if (s.config.nativeTexture) "native-texture" else s.config.display
    private fun releaseSession(s: Session) {
        if (s.config.bionic && s.config.nativeTexture) com.winoid.desktop.apps.x11.integration.X11Integration.stopCapture()
        // Preserve the final initialization stage and DXVK evidence before
        // removing transient files, including processes that exit between polls.
        status(s)
        s.audio?.let { audio ->
            audio.stop()
            s.audioBytes = audio.bytes
            s.audioError = audio.error
            s.audio = null
        }
        s.pump?.let { it.interrupt(); it.join(1000) }
        s.pump = null
        s.gpu?.let { gpu ->
            s.gpuRenderer = gpu.renderer()
            gpu.stop()
            s.gpuLog += gpu.logTail()
            s.gpu = null
        }
        if (active === s) { active = null; display.stop() }
        LinuxRuntimeImage.deleteTree(s.nativeSession)
    }
    private fun stop(s: Session) {
        s.process?.let { child ->
            if (child.isAlive) child.destroy()
            if (!child.waitFor(4, TimeUnit.SECONDS)) child.destroyForcibly().waitFor(2, TimeUnit.SECONDS)
        }
        releaseSession(s)
        s.archive.delete()
    }
    fun reset() = worker.execute { sessions.values.forEach(::stop); sessions.clear() }
    fun destroy() { reset(); worker.shutdown() }
}
