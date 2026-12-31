package com.winoid.desktop

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** Uses the same glibc loader, supplied Mesa, and environment as Minecraft. */
internal object LinuxMesaProbe {
    fun probe(context: Context, backend: String, socket: String? = null): Pair<Boolean, String> {
        require(backend in listOf("kgsl", "zink", "android-compat", "gles-system", "zink-system", "zink-custom"))
        require(MinecraftRendererConfig.usesBionic(backend) == (socket != null))
        val shared = Arm64Environment.prepare(context)
        val mode = if (backend == "kgsl") "android" else backend
        val graphics = File(LinuxArm64Environment.root(context), "opt/winoid/graphics")
        val root = File(Arm64Environment.base(context), "mesa-probe-$backend").apply { mkdirs() }
        val cache = File(root, "cache").apply { mkdirs() }
        val config = JSONObject(context.assets.open("minecraft-renderers.json").bufferedReader().use { it.readText() })
        val libraries = (MinecraftRendererConfig.libraryDirectories(mode, graphics.path) + File(shared, "lib").path).joinToString(":")
        val log = File(root, "last.log")
        val child = ProcessBuilder(File(shared, "lib/ld-linux-aarch64.so.1").path, "--inhibit-cache", "--library-path", libraries,
            File(graphics, "mesa/egl-probe").path).directory(root).redirectErrorStream(true).redirectOutput(log).apply {
            environment().apply {
                clear()
                put("PATH", "/system/bin"); put("HOME", root.path); put("TMPDIR", root.path)
                putAll(MinecraftRendererConfig.environment(config, mode, graphics.path, cache.path))
                if (socket != null) put("VTEST_SOCKET_NAME", socket)
            }
        }.start()
        try {
            val finished = child.waitFor(30, TimeUnit.SECONDS)
            if (!finished) { child.destroyForcibly(); child.waitFor(1, TimeUnit.SECONDS) }
            val output = log.takeIf { it.isFile }?.readText()?.takeLast(32768) ?: ""
            val passed = finished && child.exitValue() == 0 && "PROBE_GL33_CONTEXT=ok" in output &&
                "PROBE_GLSL330=passed" in output && "PROBE_DRAW=passed" in output
            return passed to ("WINOID_GPU_BACKEND=" + MinecraftRendererConfig.hostBackend(mode) +
                "\nWINOID_GPU_ABI=glibc-aarch64\nWINOID_GPU_LIBRARY_PATH=$libraries\n" + output + if (finished) "" else "\nGPU probe timed out")
        } finally { if (child.isAlive) child.destroyForcibly() }
    }
}
