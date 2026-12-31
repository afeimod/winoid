package com.winoid.desktop

import java.io.File
import java.io.RandomAccessFile

internal object MinecraftDiagnostics {
    private const val HEAD_BYTES = 96 * 1024
    private const val TAIL_BYTES = 32 * 1024
    data class Failure(val code: String, val stage: String, val message: String)

    fun launchFailure(gameLog: String, gpuLog: String = ""): Failure? =
        if ("WINOID_EGL_CONTEXT_RETRY_RESULT=0x3009" in gameLog && "WINOID_GLFW_ERROR=65543" in gameLog)
            Failure("minecraft_context_mismatch", "opengl-context", "OpenGL context creation failed: EGL_BAD_MATCH (0x3009), GLFW 65543")
        else if ("WINOID_GPU_PROCESS=game" in gameLog && gameLog.lineSequence().any { driverError(it) })
            Failure(if ("WINOID_GPU_BACKEND=zink-turnip" in gameLog) "minecraft_gpu_zink_unavailable" else "minecraft_gpu_unavailable",
                "mesa-driver", gameLog.lineSequence().first { driverError(it) }.take(500))
        else if ("WINOID_GPU_ERROR=zink_graphics_pipeline_unavailable" in gpuLog)
            Failure("minecraft_gpu_pipeline_failed", gpuStage(gpuLog), gpuFailure(gpuLog))
        else if (("WINOID_GPU_BACKEND=zink-system-vulkan" in gpuLog || "WINOID_GPU_BACKEND=zink-custom-vulkan" in gpuLog) && "WINOID_GPU_ERROR=" in gpuLog)
            Failure("minecraft_gpu_zink_unavailable", gpuStage(gpuLog),
                gpuFailure(gpuLog))
        else if ("WINOID_GPU_BACKEND=android-gles" in gpuLog && "WINOID_GPU_ERROR=" in gpuLog)
            Failure("minecraft_gpu_gles_unavailable", gpuStage(gpuLog),
                gpuFailure(gpuLog))
        else if ("WINOID_GPU_ERROR=" in gpuLog)
            Failure("minecraft_gpu_unavailable", "gpu-driver",
                gpuFailure(gpuLog))
        else null

    private fun gpuStage(log: String): String =
        if (log.substringBefore("WINOID_GPU_ERROR=").lineSequence()
                .lastOrNull { it.startsWith("WINOID_GPU_STAGE=") } == "WINOID_GPU_STAGE=virgl_protocol_ready")
            "gpu-render" else "gpu-preflight"

    private fun gpuFailure(log: String): String {
        val lines = log.lineSequence().toList()
        val errorIndex = lines.indexOfFirst { "WINOID_GPU_ERROR=" in it }
        val error = lines[errorIndex]
        val beforeError = lines.take(errorIndex)
        val stage = beforeError.lastOrNull { it.startsWith("WINOID_GPU_VULKAN_STAGE=") || it.startsWith("WINOID_GPU_STAGE=") }
        val mesaError = beforeError.lastOrNull { "MESA: error:" in it }
        if ("native_signal" in error || "preflight_exit_139" in error) {
            val crash = lines.drop(errorIndex + 1).takeWhile { !it.startsWith("WINOID_GPU_STAGE=") && !it.startsWith("WINOID_GPU_ERROR=") }
                .filter { it.startsWith("WINOID_GPU_CRASH_") }
            return (listOfNotNull(error, stage, mesaError) + crash).joinToString("\n").take(2000)
        }
        if ("guest_gl33_draw_failed" in error) {
            return (listOf(error) + lines.filter { it.startsWith("PROBE_COLOR_BITS=") ||
                it.startsWith("PROBE_DRAW_PIXEL=") || it.startsWith("PROBE_SHADER_ERROR=") ||
                it.startsWith("PROBE_GL33_CONTEXT=") }).joinToString("\n").take(2000)
        }
        return listOfNotNull(error, stage, mesaError).joinToString("\n").take(2000)
    }

    private fun driverError(line: String) = "failed to create dri2 screen" in line ||
        "MESA: error:" in line || "failed to load driver:" in line ||
        "EGL: Failed to initialize EGL" in line

    fun fromCurrentRun(file: File, startedAt: Long) =
        startedAt > 0 && file.isFile && file.lastModified() >= startedAt

    /** Native frames and registers precede the often very long library mapping list. */
    fun crashReport(file: File): String {
        if (!file.isFile) return ""
        return RandomAccessFile(file, "r").use { input ->
            val length = input.length()
            val head = ByteArray(minOf(length, HEAD_BYTES.toLong()).toInt())
            input.readFully(head)
            if (length <= HEAD_BYTES + TAIL_BYTES) {
                val rest = ByteArray((length - head.size).toInt())
                input.readFully(rest)
                String(head + rest, Charsets.UTF_8)
            } else {
                val tail = ByteArray(TAIL_BYTES)
                input.seek(length - tail.size)
                input.readFully(tail)
                String(head, Charsets.UTF_8) +
                    "\n\n[... middle of crash report omitted; original bytes=$length ...]\n\n" +
                    String(tail, Charsets.UTF_8)
            }
        }
    }

    fun latestCrash(profile: File): File? = profile.listFiles()
        ?.filter { it.isFile && it.name.startsWith("hs_err_pid") && it.name.endsWith(".log") }
        ?.maxByOrNull { it.lastModified() }
}
