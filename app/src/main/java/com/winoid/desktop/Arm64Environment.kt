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
    fun base(context: Context) = File(context.noBackupFilesDir, "arm64-linux")
    private fun pin(context: Context, name: String) = context.assets.open("arm64-linux/" + name + ".sha256").bufferedReader().use { it.readText().trim() }
    fun image(context: Context) = File(base(context), "runtime-" + pin(context, "glibc").take(12) + "-" + pin(context, "support").take(12))
    fun home(context: Context) = File(base(context), "home")
    fun modules(context: Context) = File(base(context), "modules")

    @Synchronized fun prepare(context: Context): File {
        require(Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a")) { "arm64_required" }
        val root = image(context)
        if (!File(root, ".ready").isFile || !File(root, "bin/sh").canExecute() || !File(root, "lib/winoid-sdl.so").isFile) {
            val stage = File(base(context), "runtime-stage")
            stage.deleteRecursively(); check(stage.mkdirs())
            try {
                for (name in listOf("glibc", "support")) Arm64RuntimeFiles.extract(stage,
                    context.assets.open("arm64-linux/" + name + ".zip"), pin(context, name))
                File(stage, ".ready").writeText("1\n")
                root.deleteRecursively()
                check(stage.renameTo(root))
            } finally { stage.deleteRecursively() }
        }
        for (name in listOf("home", "tmp", "modules", "modules/fex", "modules/wine", "modules/rootfs-x86_64")) File(base(context), name).mkdirs()
        installTerminalCommand(context)
        return root
    }

    fun environment(context: Context, root: File, appDir: File = home(context), profile: File = home(context)): Map<String, String> = mapOf(
        "HOME" to profile.path, "TMPDIR" to File(base(context), "tmp").path,
        "XDG_RUNTIME_DIR" to File(base(context), "tmp").path,
        "GCONV_PATH" to File(root, "lib/gconv").path, "LANG" to "C.UTF-8",
        "WINOID_ARM64_ROOT" to root.path, "WINOID_ARM64_HOME" to base(context).path,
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

    fun handle(context: Context, message: JSONObject, reply: (JSONObject?, String?) -> Unit) {
        worker.execute {
            try {
                val action = message.optString("action")
                require(action in listOf("state", "prepare", "selfTest"))
                if (action != "state") prepare(context)
                val state = state(context)
                if (action == "selfTest") {
                    val root = image(context)
                    val builder = ProcessBuilder(File(root, "lib/ld-linux-aarch64.so.1").path,
                        "--inhibit-cache", "--library-path", File(root, "lib").path,
                        File(root, "bin/sh").path, "-c", "printf 'ARM64 shell OK\\n'; printf 'DISPLAY=%s\\n' \"\$DISPLAY\"")
                        .directory(home(context)).redirectErrorStream(true)
                    builder.environment().apply { clear(); putAll(environment(context, root)) }
                    val child = builder.start()
                    check(child.waitFor(5, TimeUnit.SECONDS).also { if (!it) child.destroyForcibly() })
                    val output = child.inputStream.readBytes().toString(Charsets.UTF_8).take(4096)
                    state.put("selfTest", output).put("selfTestPassed", child.exitValue() == 0 && "ARM64 shell OK" in output)
                }
                reply(state, null)
            } catch (e: Exception) { reply(null, (e as? IllegalArgumentException)?.message ?: "runtime_unavailable") }
        }
    }
    fun state(context: Context): JSONObject {
        val root = image(context)
        return JSONObject().put("supported", Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a"))
            .put("ready", File(root, ".ready").isFile).put("architecture", "aarch64")
            .put("glibc", "2.44").put("root", root.path).put("home", home(context).path)
            .put("modules", modules(context).path).put("display", ":13")
            .put("fex", File(modules(context), "fex/bin/FEXInterpreter").canExecute())
            .put("wine", File(modules(context), "wine/bin/wine").canExecute())
            .put("x86Rootfs", File(modules(context), "rootfs-x86_64/usr/lib").isDirectory)
    }
}
