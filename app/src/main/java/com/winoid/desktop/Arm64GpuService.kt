package com.winoid.desktop

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.util.concurrent.TimeUnit

/** Separate Bionic process owns device drivers; the game remains a glibc ARM64 process. */
internal class Arm64GpuService(private val context: Context, private val root: File) {
    companion object {
        private fun builder(context: Context, root: File, args: List<String>, backend: String,
                            selection: GpuDriverRepository.Selection?): ProcessBuilder {
            require(backend in listOf("gles", "zink", "zink-custom"))
            root.mkdirs()
            val native = File(context.applicationInfo.nativeLibraryDir)
            val server = File(native, "libwinoid_linux_gpu.so")
            require(server.canExecute()) { "minecraft_gpu_unavailable" }
            return ProcessBuilder(listOf(server.path) + args).directory(root).redirectErrorStream(true).apply {
                environment().apply {
                    clear()
                    put("PATH", "/system/bin"); put("ANDROID_ROOT", "/system"); put("ANDROID_DATA", "/data")
                    put("HOME", root.path); put("TMPDIR", root.path); put("LD_LIBRARY_PATH", native.path)
                    put("WINOID_GPU_BACKEND", if (backend == "gles") "gles" else "zink")
                    put("WINOID_NATIVE_LIBRARY_DIR", native.path)
                    if (backend == "zink-custom") {
                        val selected = selection ?: throw IllegalArgumentException("gpu_driver_not_installed")
                        val driver = selected.file
                        put("WINOID_CUSTOM_DRIVER_DIR", driver.parentFile!!.path + "/")
                        put("WINOID_CUSTOM_DRIVER_NAME", driver.name)
                        put("WINOID_CUSTOM_DRIVER_LOADER", selected.loader)
                        put("WINOID_CUSTOM_DRIVER_ID", selected.id)
                        put("WINOID_CUSTOM_DRIVER_SHA256", selected.sha256)
                        if (selected.loader == "wrapper") {
                            val support = GpuDriverSupport.prepare(context)
                            val directories = listOf(native, support, driver.parentFile!!)
                            GpuDriverDependencies.check(driver, directories)
                            put("LD_LIBRARY_PATH", directories.joinToString(":") { it.path })
                            put("ADRENOTOOLS_HOOKS_PATH", native.path + "/")
                            put("WRAPPER_CACHE_PATH", File(root, "cache/wrapper-"+selected.sha256).apply { mkdirs() }.path)
                        }
                    }
                    put("MESA_SHADER_CACHE_DIR", File(root, "cache/mesa-host-$backend").apply { mkdirs() }.path)
                    put("MESA_SHADER_CACHE_MAX_SIZE", "256M")
                }
            }
        }

        /** Isolated from a running game's socket and logs. */
        @Synchronized fun probe(context: Context, backend: String = "gles"): Pair<Boolean, String> {
            val selected = if (backend == "zink-custom") GpuDriverStore.selection(context) else null
            return probeSelected(context, backend, selected)
        }
        @Synchronized private fun probeSelected(context: Context, backend: String, selection: GpuDriverRepository.Selection?): Pair<Boolean, String> {
            require(backend in listOf("gles", "zink", "zink-custom"))
            val root = File(Arm64Environment.base(context), "gpu-probe-$backend")
            val log = File(root, "last.log")
            val child = builder(context, root, listOf("--probe"), backend, selection).redirectOutput(log).start()
            try {
                val finished = child.waitFor(30, TimeUnit.SECONDS)
                if (!finished) { child.destroyForcibly(); child.waitFor(1, TimeUnit.SECONDS) }
                val output = log.takeIf { it.isFile }?.readText()?.takeLast(16384) ?: ""
                val hostPassed = finished && child.exitValue() == 0 && "WINOID_GPU_STAGE=draw_readback_passed" in output &&
                    (if (backend != "gles") "WINOID_GPU_STAGE=zink_gl33_ready" else "WINOID_GPU_STAGE=gles_context_ready") in output
                if (!hostPassed) return false to (output + if (finished)
                    "\nWINOID_GPU_ERROR=preflight_exit_" + child.exitValue() + "\n" else "\nWINOID_GPU_ERROR=preflight_timeout\n")
                val transport = Arm64GpuService(context, File(root, "transport"))
                try {
                    val socket = transport.startServer(backend, selection)
                    val mode = when (backend) { "gles" -> "gles-system"; "zink-custom" -> "zink-custom"; else -> "zink-system" }
                    val (passed, guest) = LinuxMesaProbe.probe(context, mode, socket)
                    return passed to (output + "\nWINOID_GPU_STAGE=guest_gl33_preflight\n" + guest + "\n" +
                        transport.logTail() + if (passed) "\nWINOID_GPU_STAGE=guest_gl33_draw_passed\n" else "\nWINOID_GPU_ERROR=guest_gl33_draw_failed\n")
                } catch (error: Exception) {
                    return false to (output + "\n" + transport.logTail() + "\nWINOID_GPU_ERROR=guest_preflight " +
                        error.javaClass.simpleName + ": " + error.message + "\n")
                } finally { transport.stop() }
            } finally { if (child.isAlive) child.destroyForcibly() }
        }
    }
    private var process: Process? = null
    private var activeDriver: GpuDriverRepository.Selection? = null
    fun driverState() = activeDriver?.state()
    private var preflightExitCode: Int? = null
    private val socket get() = File(root, "gpu.sock")
    private val log get() = File(root, "gpu.log")
    private val preflightLog get() = File(root, "gpu-preflight.log")
    fun resetLogs() { stop(); activeDriver=null; preflightExitCode=null; log.delete(); preflightLog.delete() }
    fun start(backend: String = "gles"): String {
        stop()
        root.mkdirs()
        val selected = if (backend == "zink-custom") GpuDriverStore.selection(context) else null
        activeDriver = selected
        val (passed, output) = probeSelected(context, backend, selected)
        preflightExitCode = Regex("WINOID_GPU_ERROR=preflight_exit_([0-9]+)").find(output)?.groupValues?.get(1)?.toIntOrNull()
        preflightLog.writeText(output)
        require(passed) { if (backend == "gles") "minecraft_gpu_gles_unavailable" else "minecraft_gpu_zink_unavailable" }
        return startServer(backend, selected)
    }
    private fun startServer(backend: String, selection: GpuDriverRepository.Selection?): String {
        stop()
        activeDriver = selection
        val args = listOf("--no-fork", "--no-loop-or-fork", "--use-egl-surfaceless") +
            if (backend == "gles") listOf("--use-gles") else emptyList()
        val builder = builder(context, root, args, backend, selection).redirectOutput(log)
        builder.environment()["VTEST_SOCKET_NAME"] = socket.path
        val child = builder.start()
        process = child
        val deadline = SystemClock.elapsedRealtime() + 8000
        while (!socket.exists() && child.isAlive && SystemClock.elapsedRealtime() < deadline) Thread.sleep(25)
        if (!child.isAlive || !socket.exists()) {
            stop()
            throw IllegalArgumentException("minecraft_gpu_unavailable")
        }
        return socket.path
    }
    fun isAlive() = process?.isAlive == true
    fun exitCode(): Int? = process?.takeIf { !it.isAlive }?.exitValue() ?: preflightExitCode
    fun ready() = log.isFile && log.useLines { it.any { line -> line == "WINOID_GPU_STAGE=virgl_protocol_ready" } }
    fun renderer(): String = if (log.isFile) log.useLines { lines ->
        lines.firstOrNull { it.startsWith("WINOID_GPU_RENDERER=") }?.substringAfter('=')?.take(240) ?: "Android GLES"
    } else "Android GLES"
    fun logTail(): String = listOf(preflightLog, log).filter { it.isFile }.joinToString("\n") { file ->
        java.io.RandomAccessFile(file, "r").use { f ->
            f.seek((f.length()-16384).coerceAtLeast(0)); val bytes=ByteArray((f.length()-f.filePointer).toInt())
            f.readFully(bytes); String(bytes, Charsets.UTF_8)
        }
    }
    fun stop() {
        process?.let { child ->
            child.destroy()
            if (!child.waitFor(1, TimeUnit.SECONDS)) child.destroyForcibly()
        }
        process = null
        socket.delete()
    }
}
