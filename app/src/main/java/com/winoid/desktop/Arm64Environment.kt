package com.winoid.desktop

import android.content.Context
import android.os.Build
import android.system.Os
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The embedded ARM64 userspace is shared by the game, terminal and future modules. */
internal object Arm64Environment {
    private val worker = Executors.newSingleThreadExecutor()
    private val installer = Executors.newSingleThreadExecutor()
    private val coreLock = Any()
    @Volatile private var preparation: RuntimePreparation? = null
    fun base(context: Context) = File(context.noBackupFilesDir, "arm64-linux")
    fun image(context: Context) = LinuxArm64Environment.core(context)
    fun home(context: Context) = File(base(context), "home")
    fun modules(context: Context) = File(base(context), "modules")
    fun x11SocketDirectory(context: Context) = File(context.filesDir, "usr/tmp/.X11-unix")

    @Synchronized private fun preparation(context: Context): RuntimePreparation {
        preparation?.let { return it }
        val app = context.applicationContext
        return RuntimePreparation(installer, { LinuxArm64Environment.isReady(app) }) { progress ->
            require(Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a")) { "arm64_required" }
            LinuxArm64Environment.prepare(app, progress)
            directories(app)
            progress(RuntimePreparation.Progress("execution"))
            verifyExecution(app, image(app))
            image(app)
        }.also { preparation = it }
    }

    fun startPreparing(context: Context, retry: Boolean = false) { preparation(context).start(retry) }

    fun prepare(context: Context): File = preparation(context).await()

    private fun directories(context: Context) {
        for (name in listOf("home", "tmp", "modules", "modules/fex", "modules/wine", "modules/rootfs-x86_64")) File(base(context), name).mkdirs()
        x11SocketDirectory(context).mkdirs()
        installTerminalCommand(context)
    }

    /** PvZ's existing runtime does not depend on Ubuntu, apt, X11 or its extraction. */
    fun preparePvz(context: Context): File = synchronized(coreLock) {
        require(Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a")) { "arm64_required" }
        val pins = listOf("glibc", "support").associateWith { name ->
            context.assets.open("arm64-linux/$name.sha256").bufferedReader().use { it.readText().trim() }
        }
        val root = File(base(context), "runtime-" + pins.getValue("glibc").take(12) + "-" + pins.getValue("support").take(12))
        if (!File(root, ".ready").isFile || !File(root, "bin/sh").canExecute() ||
            !File(root, "lib/ld-linux-aarch64.so.1").canExecute() || !File(root, "lib/winoid-sdl.so").isFile) {
            val stage = File(base(context), "pvz-runtime-stage")
            LinuxRuntimeImage.deleteTree(stage); check(stage.mkdirs())
            try {
                for ((name, pin) in pins) Arm64RuntimeFiles.extract(stage, context.assets.open("arm64-linux/$name.zip"), pin)
                File(stage, ".ready").writeText("1")
                LinuxRuntimeImage.deleteTree(root); check(stage.renameTo(root))
            } finally { LinuxRuntimeImage.deleteTree(stage) }
        }
        directories(context)
        root
    }

    private fun verifyExecution(context: Context, root: File) {
        val output = File(base(context), "prepare-execution.log")
        val child = ProcessBuilder(File(root, "lib/ld-linux-aarch64.so.1").path, "--inhibit-cache",
            "--library-path", File(root, "lib").path, File(root, "bin/sh").path,
            "-c", "printf WINOID_ARM64_READY").directory(home(context)).redirectErrorStream(true).redirectOutput(output).apply {
            environment().apply { clear(); putAll(environment(context, root)) }
        }.start()
        try {
            val finished = child.waitFor(15, TimeUnit.SECONDS)
            require(finished && child.exitValue() == 0 && output.readText().contains("WINOID_ARM64_READY")) { "linux_execution_failed" }
        } finally { if (child.isAlive) { child.destroy(); if (!child.waitFor(1, TimeUnit.SECONDS)) child.destroyForcibly() } }
    }

    fun environment(context: Context, root: File, appDir: File = home(context), profile: File = home(context)): Map<String, String> = mapOf(
        "HOME" to profile.path, "TMPDIR" to File(base(context), "tmp").path,
        "XDG_RUNTIME_DIR" to File(base(context), "tmp").path,
        "GCONV_PATH" to File(root, "lib/gconv").path, "LANG" to "C.UTF-8",
        "WINOID_ARM64_ROOT" to root.path, "WINOID_ARM64_HOME" to base(context).path,
        "WINOID_LINUX_ROOTFS" to LinuxArm64Environment.root(context).path,
        "WINOID_LINUX_NATIVE" to context.applicationInfo.nativeLibraryDir,
        "WINOID_BIONIC_PREFIX" to File(context.filesDir, "usr").path,
        "WINOID_LINUX_X11_SOCKET_DIR" to x11SocketDirectory(context).path,
        "WINOID_APP_DIR" to appDir.path,
        "PATH" to (File(context.filesDir, "usr/bin").path + ":/system/bin"),
        "DISPLAY" to ":13", "PULSE_SERVER" to "127.0.0.1:4713"
    )

    fun installTerminalCommand(context: Context) {
        val bin = File(context.filesDir, "usr/bin")
        if (!bin.isDirectory) return
        val runner = File(context.applicationInfo.nativeLibraryDir, "libwinoid_arm64_runner.so")
        if (!runner.isFile) return
        val command = File(bin, "winoid-arm64")
        if (command.canonicalPath != runner.canonicalPath) {
            command.delete()
            runCatching { Os.symlink(runner.path, command.path) }
        }
    }

    fun handle(context: Context, message: JSONObject, openDisplay: () -> Unit, reply: (JSONObject?, String?) -> Unit) {
        // These replies must remain available while a different worker extracts the image.
        if (message.optString("action") in listOf("state", "prepare")) {
            try {
                if (message.optString("action") == "prepare") startPreparing(context, retry = true)
                reply(state(context), null)
            } catch (error: Exception) { reply(null, error.message ?: "linux_prepare_failed") }
            return
        }
        worker.execute {
            try {
                val action = message.optString("action")
                require(action in listOf("state", "prepare", "selfTest", "gpuTest", "openDisplay", "selectDriver"))
                if (action == "selectDriver") GpuDriverStore.select(context, message.getString("driverId"))
                if (action == "prepare" || action == "selfTest") prepare(context)
                if (action == "openDisplay") openDisplay()
                val state = state(context)
                if (action == "gpuTest") {
                    val backend = message.optString("backend", "kgsl")
                    val (passed, output) = if (backend in listOf("gles-system", "zink-system", "zink-custom"))
                        Arm64GpuService.probe(context, MinecraftRendererConfig.bionicBackend(backend))
                    else LinuxMesaProbe.probe(context, backend)
                    state.put("gpuTest", output).put("gpuTestPassed", passed).put("gpuTestBackend", backend)
                }
                if (action == "selfTest") {
                    val root = image(context)
                    val testLog = File(base(context), "linux-self-test.log")
                    val builder = ProcessBuilder(File(context.applicationInfo.nativeLibraryDir, "libwinoid_arm64_runner.so").path,
                        "shell", "-c", "printf 'Ubuntu ARM64 shell OK\\n'; . /etc/os-release; printf 'DISTRO=%s\\nDISPLAY=%s\\n' \"\$PRETTY_NAME\" \"\$DISPLAY\"; command -v apt dpkg")
                        .directory(home(context)).redirectErrorStream(true).redirectOutput(testLog)
                    builder.environment().apply { clear(); putAll(environment(context, root)); put("WINOID_LINUX_RENDERER", "software") }
                    val child = builder.start()
                    val finished = child.waitFor(20, TimeUnit.SECONDS)
                    if (!finished) { child.destroy(); if (!child.waitFor(2, TimeUnit.SECONDS)) child.destroyForcibly() }
                    val output = testLog.readText().take(16384) + if (finished) "" else "\nLinux self-test timed out"
                    state.put("selfTest", output).put("selfTestPassed", finished && child.exitValue() == 0 && "Ubuntu ARM64 shell OK" in output)
                }
                reply(state, null)
            } catch (e: Exception) { reply(null, (e as? IllegalArgumentException)?.message ?: "runtime_unavailable") }
        }
    }
    fun state(context: Context): JSONObject {
        val root = image(context)
        val prep = preparation?.state ?: RuntimePreparation.State()
        val progress = prep.progress
        return JSONObject().put("supported", Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a"))
            .put("ready", prep.phase == "ready" && LinuxArm64Environment.isReady(context)).put("architecture", "aarch64")
            .put("phase", prep.phase).put("step", progress.step).put("completedBytes", progress.completed).put("totalBytes", progress.total)
            .put("error", prep.error).put("detail", prep.detail)
            .put("executionLog", File(base(context), "prepare-execution.log").takeIf { it.isFile }?.readText()?.takeLast(16384) ?: "")
            .put("distribution", LinuxArm64Environment.manifest(context).getString("distribution"))
            .put("linuxRoot", LinuxArm64Environment.root(context).path)
            .put("glibc", "2.44").put("root", root.path).put("home", home(context).path)
            .put("modules", modules(context).path).put("display", ":13")
            .put("x11Connected", com.winoid.desktop.apps.x11.integration.X11Integration.connected)
            .put("x11Socket", File(x11SocketDirectory(context), "X13").path)
            .put("x11SocketPresent", File(x11SocketDirectory(context), "X13").exists())
            .put("gpuDriver", GpuDriverStore.state(context))
            .put("fex", File(modules(context), "fex/bin/FEXInterpreter").canExecute())
            .put("wine", File(modules(context), "wine/bin/wine").canExecute())
            .put("x86Rootfs", File(modules(context), "rootfs-x86_64/usr/lib").isDirectory)
    }
}
