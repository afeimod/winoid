package com.winoid.desktop

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File

/** Clean Ubuntu userspace; persistent homes, packages and Wine modules live beside it. */
internal object LinuxArm64Environment {
    fun manifest(context: Context) = JSONObject(context.assets.open("linux-arm64/runtime.json").bufferedReader().use { it.readText() })
    fun root(context: Context) = File(Arm64Environment.base(context), "ubuntu-" + manifest(context).getString("imageId"))
    fun core(context: Context) = File(root(context), manifest(context).getString("coreDirectory"))

    fun isReady(context: Context): Boolean {
        val config = manifest(context)
        val root = root(context)
        return File(root, ".winoid-ready").takeIf { it.isFile }?.readText()?.trim() == config.getString("imageId") &&
            File(root, "bin/bash").canExecute() && File(core(context), "bin/sh").canExecute() &&
            File(core(context), "lib/ld-linux-aarch64.so.1").canExecute() &&
            File(core(context), "lib/winoid-sdl.so").isFile &&
            File(root, config.getString("graphicsDirectory") + "/lib/libGL.so.1").isFile &&
            File(root, config.getString("graphicsDirectory") + "/mesa/lib/dri/kgsl_dri.so").isFile &&
            File(root, config.getString("graphicsDirectory") + "/mesa/lib/libvulkan_freedreno.so").isFile &&
            File(root, config.getString("graphicsDirectory") + "/mesa/egl-probe").canExecute() &&
            File(root, config.getString("graphicsDirectory") + "/minecraft/libglfw.so").isFile
    }

    @Synchronized fun prepare(context: Context, progress: (RuntimePreparation.Progress) -> Unit = {}): File {
        require(Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a")) { "arm64_required" }
        val config = manifest(context)
        val root = root(context)
        val id = config.getString("imageId")
        if (isReady(context)) return root
        val base = Arm64Environment.base(context).apply { mkdirs() }
        val archives = config.getJSONArray("archives")
        val unpacked = (0 until archives.length()).sumOf { archives.getJSONObject(it).getLong("unpackedSize") }
        require(base.usableSpace > unpacked + 512L * 1024 * 1024) { "linux_storage" }
        val stage = File(base, "ubuntu-stage")
        val incoming = File(base, "ubuntu-archive.tmp")
        LinuxRuntimeImage.deleteTree(stage); check(stage.mkdirs())
        try {
            var completed = 0L
            for (i in 0 until archives.length()) {
                val archive = archives.getJSONObject(i)
                progress(RuntimePreparation.Progress("copying", completed, unpacked))
                context.assets.open("linux-arm64/" + archive.getString("file")).use { input ->
                    incoming.outputStream().use { output -> input.copyTo(output, 256 * 1024) }
                }
                require(incoming.length() == archive.getLong("size")) { "linux_integrity" }
                val previous = completed
                val step = if (i == 0) "ubuntu" else "graphics"
                progress(RuntimePreparation.Progress(step, completed, unpacked))
                LinuxRuntimeImage.extract(stage, incoming, archive.getString("sha256"), archive.getLong("unpackedSize")) {
                    progress(RuntimePreparation.Progress(step, previous + it, unpacked))
                }
                completed += archive.getLong("unpackedSize")
                incoming.delete()
            }
            val core = File(stage, config.getString("coreDirectory"))
            for (name in listOf("glibc", "support")) {
                progress(RuntimePreparation.Progress(name, completed, unpacked))
                Arm64RuntimeFiles.extract(core, context.assets.open("arm64-linux/$name.zip"), config.getJSONObject("core").getString(name))
            }
            File(stage, ".winoid-ready").writeText(id + "\n")
            LinuxRuntimeImage.deleteTree(root); check(stage.renameTo(root))
        } finally { incoming.delete(); LinuxRuntimeImage.deleteTree(stage) }
        return root
    }
}
