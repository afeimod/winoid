package com.winoid.desktop

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class MinecraftDiagnosticsTest {
    @Test fun worldRenderCrashKeepsThePipelineErrorBeforeTheNullDispatch() {
        val failure = MinecraftDiagnostics.launchFailure("Player joined the game\nConnection reset by peer\n",
            "WINOID_GPU_BACKEND=zink-custom-vulkan\nWINOID_GPU_STAGE=draw_readback_passed\n" +
            "WINOID_GPU_STAGE=virgl_protocol_ready\n" +
            "MESA: error: ZINK: vkCreateGraphicsPipelines failed (VK_ERROR_UNKNOWN)\n" +
            "WINOID_GPU_ERROR=native_signal\nWINOID_GPU_CRASH_PC=0x0\n" +
            "WINOID_GPU_CRASH_LR=0x7955742eb0\nWINOID_GPU_CRASH_MAP_DELTA=0x619eb0\n")!!
        assertEquals("gpu-render", failure.stage)
        assertTrue(failure.message.contains("vkCreateGraphicsPipelines failed (VK_ERROR_UNKNOWN)"))
        assertTrue(failure.message.contains("0x619eb0"))
    }
    @Test fun permanentPipelineFailureHasItsOwnCodeAndKeepsTheDriverResult() {
        val failure = MinecraftDiagnostics.launchFailure("",
            "WINOID_GPU_BACKEND=zink-custom-vulkan\nWINOID_GPU_STAGE=virgl_protocol_ready\n" +
            "WINOID_GPU_PIPELINE_RETRY_RESULT=VK_ERROR_UNKNOWN\n" +
            "MESA: error: ZINK: vkCreateGraphicsPipelines failed (VK_ERROR_UNKNOWN) topology=3 stages=2 flags=0x1\n" +
            "WINOID_GPU_ERROR=zink_graphics_pipeline_unavailable\nWINOID_GPU_ERROR=native_signal\n")!!
        assertEquals("minecraft_gpu_pipeline_failed", failure.code)
        assertEquals("gpu-render", failure.stage)
        assertTrue(failure.message.contains("VK_ERROR_UNKNOWN"))
        assertTrue(failure.message.contains("topology=3"))
    }
    @Test fun recoveredPipelineRetryDoesNotFailTheRun() {
        assertNull(MinecraftDiagnostics.launchFailure("", "WINOID_GPU_BACKEND=zink-custom-vulkan\n" +
            "WINOID_GPU_PIPELINE_RETRY=disable-optimization original=VK_ERROR_UNKNOWN\n" +
            "WINOID_GPU_PIPELINE_RETRY_RESULT=VK_SUCCESS\n"))
    }
    @Test fun newServerInitializationDoesNotInheritPreflightServerReadiness() {
        val failure = MinecraftDiagnostics.launchFailure("", "WINOID_GPU_BACKEND=zink-custom-vulkan\n" +
            "WINOID_GPU_STAGE=virgl_protocol_ready\nWINOID_GPU_STAGE=guest_gl33_draw_passed\n" +
            "WINOID_GPU_STAGE=server_start\nWINOID_GPU_STAGE=zink_create_context\nWINOID_GPU_ERROR=native_signal\n")!!
        assertEquals("gpu-preflight", failure.stage)
        assertTrue(failure.message.contains("zink_create_context"))
    }
    @Test fun nativeCrashRegistersCannotComeFromLaterRuns() {
        val failure = MinecraftDiagnostics.launchFailure("", "WINOID_GPU_BACKEND=zink-custom-vulkan\n" +
            "WINOID_GPU_ERROR=native_signal\nWINOID_GPU_CRASH_PC=0x1111\n" +
            "WINOID_GPU_STAGE=server_start\nWINOID_GPU_ERROR=native_signal\nWINOID_GPU_CRASH_PC=0x2222\n")!!
        assertTrue(failure.message.contains("0x1111"))
        assertFalse(failure.message.contains("0x2222"))
    }
    @Test fun zinkContextCrashDoesNotReuseTheCompletedVulkanDiagnosticStage() {
        val failure = MinecraftDiagnostics.launchFailure("", "WINOID_GPU_BACKEND=zink-custom-vulkan\n" +
            "WINOID_GPU_VULKAN_STAGE=destroy_diagnostic_instance\nWINOID_GPU_VULKAN_STAGE=diagnostic_instance_destroyed\n" +
            "WINOID_GPU_STAGE=zink_create_context\nWINOID_GPU_ERROR=native_signal\nWINOID_GPU_CRASH_PC=0x1234\n" +
            "WINOID_GPU_STAGE=later_run\nWINOID_GPU_ERROR=preflight_exit_139\n")!!
        assertTrue(failure.message.contains("WINOID_GPU_STAGE=zink_create_context"))
        assertFalse(failure.message.contains("diagnostic_instance"))
        assertFalse(failure.message.contains("later_run"))
    }
    @Test fun unavailableZinkScreenKeepsTheUnderlyingMesaError() {
        val failure = MinecraftDiagnostics.launchFailure("", "WINOID_GPU_BACKEND=zink-custom-vulkan\n" +
            "WINOID_GPU_STAGE=zink_create_context\nMESA: error: ZINK: vkCreateInstance failed (VK_ERROR_INCOMPATIBLE_DRIVER)\n" +
            "WINOID_GPU_ERROR=zink_screen_unavailable\nWINOID_GPU_ERROR=zink_initialize\n")!!
        assertTrue(failure.message.startsWith("WINOID_GPU_ERROR=zink_screen_unavailable"))
        assertTrue(failure.message.contains("zink_create_context"))
        assertTrue(failure.message.contains("VK_ERROR_INCOMPATIBLE_DRIVER"))
    }
    @Test fun customDriverCrashKeepsTheFailingStageAndNativeMapping() {
        val failure = MinecraftDiagnostics.launchFailure("", "WINOID_GPU_BACKEND=zink-custom-vulkan\n" +
            "WINOID_GPU_VULKAN_STAGE=create_instance\nWINOID_GPU_VULKAN_INSTANCE_RESULT=0\n" +
            "WINOID_GPU_VULKAN_STAGE=enumerate_device_count\nWINOID_GPU_ERROR=native_signal\n" +
            "WINOID_GPU_CRASH_PC=0x12345678\nWINOID_GPU_CRASH_MAP=12345000-12346000 r-xp 00001000 /driver.so\n" +
            "WINOID_GPU_ERROR=preflight_exit_139\n")!!
        assertEquals("minecraft_gpu_zink_unavailable", failure.code)
        assertTrue(failure.message.contains("enumerate_device_count"))
        assertTrue(failure.message.contains("0x12345678"))
        assertTrue(failure.message.contains("/driver.so"))
    }
    @Test fun shaderDrawFailureKeepsTheColorFormatAndPixels() {
        val failure = MinecraftDiagnostics.launchFailure("", "WINOID_GPU_BACKEND=android-gles\n" +
            "PROBE_GL33_CONTEXT=ok EGL=0x3000\nPROBE_COLOR_BITS=5,6,5,0\n" +
            "PROBE_DRAW_PIXEL=57,125,189,255 GL=0x0\nWINOID_GPU_ERROR=guest_gl33_draw_failed\n")!!
        assertTrue(failure.message.contains("5,6,5,0"))
        assertTrue(failure.message.contains("57,125,189,255"))
    }
    @Test fun systemVulkanNativeCrashIsReportedBeforeJavaStarts() {
        val failure = MinecraftDiagnostics.launchFailure("WINOID_RENDER_MODE=zink-system\n",
            "WINOID_GPU_BACKEND=zink-system-vulkan\nWINOID_GPU_KGSL_DEVICE_ACCESS=1\nWINOID_GPU_ERROR=preflight_exit_139\n")!!
        assertEquals("minecraft_gpu_zink_unavailable", failure.code)
        assertEquals("gpu-preflight", failure.stage)
        assertEquals("WINOID_GPU_ERROR=preflight_exit_139", failure.message)
    }
    @Test fun bionicPreflightFailuresKeepTheSelectedApi() {
        for ((backend, code) in listOf("zink-custom-vulkan" to "minecraft_gpu_zink_unavailable", "android-gles" to "minecraft_gpu_gles_unavailable")) {
            val failure = MinecraftDiagnostics.launchFailure("", "WINOID_GPU_BACKEND=$backend\nWINOID_GPU_ERROR=guest_gl33_draw_failed\n")!!
            assertEquals(code, failure.code)
            assertEquals("gpu-preflight", failure.stage)
        }
    }
    @Test fun directMesaDriverFailureComesFromTheGameProcess() {
        for ((backend, code) in listOf("kgsl" to "minecraft_gpu_unavailable", "zink-turnip" to "minecraft_gpu_zink_unavailable")) {
            val failure = MinecraftDiagnostics.launchFailure("WINOID_GPU_PROCESS=game\nWINOID_GPU_BACKEND=$backend\n" +
                "libEGL warning: egl: failed to create dri2 screen\n")!!
            assertEquals(code, failure.code)
            assertEquals("mesa-driver", failure.stage)
            assertTrue(failure.message.contains("failed to create dri2 screen"))
        }
    }
    @Test fun systemDriverErrorsRemainDistinctFromOptionalZinkErrors() {
        val failure = MinecraftDiagnostics.launchFailure("",
            "WINOID_GPU_BACKEND=android-gles\nWINOID_GPU_ERROR=create_context EGL=0x3009\n")!!
        assertEquals("minecraft_gpu_gles_unavailable", failure.code)
        assertEquals("gpu-preflight", failure.stage)
        assertTrue(failure.message.contains("create_context"))
    }
    @Test fun zinkPreflightFailureKeepsTheActualDriverError() {
        val failure = MinecraftDiagnostics.launchFailure("WINOID_GAME_STAGE=gpu_preflight",
            "WINOID_GPU_BACKEND=zink-system-vulkan\nWINOID_GPU_ERROR=zink_gl33_context\n")!!
        assertEquals("minecraft_gpu_zink_unavailable", failure.code)
        assertEquals("gpu-preflight", failure.stage)
        assertTrue(failure.message.contains("zink_gl33_context"))
        assertEquals("minecraft_gpu_gles_unavailable", MinecraftDiagnostics.launchFailure("", "WINOID_GPU_BACKEND=android-gles\nWINOID_GPU_ERROR=initialize")!!.code)
        assertNull(MinecraftDiagnostics.launchFailure("", "WINOID_GPU_BACKEND=zink-system-vulkan\nWINOID_GPU_STAGE=draw_readback_passed"))
    }
    @Test fun confirmedContextMismatchRemainsThePrimaryFailureAmongUnrelatedWarnings() {
        val log = "AccessDeniedException: /sys/devices/system/cpu UnknownHostException: api.minecraftservices.com" +
            " WINOID_EGL_CONTEXT_ERROR=0x3009 WINOID_EGL_CONTEXT_RETRY_RESULT=0x3009" +
            " WINOID_GLFW_ERROR=65543 EGL: Failed to create context: Arguments are inconsistent"
        val failure = MinecraftDiagnostics.launchFailure(log)!!
        assertEquals("minecraft_context_mismatch", failure.code)
        assertEquals("opengl-context", failure.stage)
        assertTrue(failure.message.contains("EGL_BAD_MATCH (0x3009)"))
    }

    @Test fun unrelatedErrorsAndSuccessfulContextRetryAreNotClassifiedAsMismatch() {
        for (log in listOf("Stream closed", "UnknownHostException", "WINOID_GLFW_ERROR=65543",
            "WINOID_EGL_CONTEXT_RETRY_RESULT=0x3009",
            "WINOID_EGL_CONTEXT_ERROR=0x3009 WINOID_EGL_CONTEXT_RETRY_RESULT=0x3000 WINOID_GLFW_ERROR=65543")) {
            assertNull(MinecraftDiagnostics.launchFailure(log))
        }
    }

    @Test fun oldCrashIsNotAttributedToTheCurrentLaunch() {
        val root = Files.createTempDirectory("minecraft-crash-run").toFile()
        try {
            val crash = File(root, "hs_err_pid1.log").apply { writeText("previous crash"); setLastModified(1000) }
            assertFalse(MinecraftDiagnostics.fromCurrentRun(crash, 2000))
            assertFalse(MinecraftDiagnostics.fromCurrentRun(crash, 0))
            crash.setLastModified(3000)
            assertTrue(MinecraftDiagnostics.fromCurrentRun(crash, 2000))
            assertTrue(MinecraftDiagnostics.fromCurrentRun(crash, 3000))
            assertFalse(MinecraftDiagnostics.fromCurrentRun(File(root, "missing"), 2000))
        } finally { root.deleteRecursively() }
    }

    @Test fun longCrashKeepsNativeFramesAndRegistersBeforeMappingsAsWellAsFooter() {
        val root = Files.createTempDirectory("minecraft-crash").toFile()
        try {
            val file = File(root, "hs_err_pid27419.log")
            val head = "SIGSEGV\nNative frames:\nC [example-native.so+0x1234]\nRegisters:\nR2=0\n"
            file.writeText(head + "mapping\n".repeat(30000) + "END OF CRASH\n")
            val report = MinecraftDiagnostics.crashReport(file)
            assertTrue(report.startsWith(head))
            assertTrue(report.contains("middle of crash report omitted"))
            assertTrue(report.endsWith("END OF CRASH\n"))
            assertTrue(report.length < 132 * 1024)
        } finally { root.deleteRecursively() }
    }

    @Test fun shortCrashIsCompleteAndLatestSelectionIgnoresUnrelatedFilesAndDirectories() {
        val root = Files.createTempDirectory("minecraft-crash").toFile()
        try {
            assertNull(MinecraftDiagnostics.latestCrash(root))
            val old = File(root, "hs_err_pid1.log").apply { writeText("old"); setLastModified(1000) }
            val latest = File(root, "hs_err_pid2.log").apply { writeText("header\n调用栈\nEND\n"); setLastModified(2000) }
            File(root, "latest.log").writeText("unrelated")
            File(root, "hs_err_pid3.log").mkdir()
            assertEquals(latest, MinecraftDiagnostics.latestCrash(root))
            assertEquals(latest.readText(), MinecraftDiagnostics.crashReport(latest))
            assertEquals("old", MinecraftDiagnostics.crashReport(old))
            assertEquals("", MinecraftDiagnostics.crashReport(File(root, "missing.log")))
        } finally { root.deleteRecursively() }
    }
}
