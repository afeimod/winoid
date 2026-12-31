package com.winoid.desktop

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MinecraftRendererConfigTest {
    @Test fun nonBionicSelectionsCannotSilentlyBecomeZink() {
        for (mode in listOf("android", "software", "freedreno", "", "unknown")) {
            assertThrows(IllegalArgumentException::class.java) { MinecraftRendererConfig.bionicBackend(mode) }
        }
    }
    private val config = JSONObject(File("src/main/assets/minecraft-renderers.json").readText())
    private fun environment(mode: String) =
        MinecraftRendererConfig.environment(config, mode, "/private/shared graphics", "/private/cache")

    @Test fun directKgslIsDefaultAndZinkSelectsTurnip() {
        assertEquals("kgsl", MinecraftRendererConfig.hostBackend("android"))
        assertEquals("kgsl", MinecraftRendererConfig.hostBackend("android-compat"))
        assertEquals("zink-turnip", MinecraftRendererConfig.hostBackend("zink"))
        assertEquals("mesa-freedreno-kgsl", MinecraftRendererConfig.systemDriver("android"))
        assertEquals("mesa-zink-turnip-kgsl", MinecraftRendererConfig.systemDriver("zink"))
        assertEquals("none", MinecraftRendererConfig.systemDriver("software"))
        assertEquals("kgsl", environment("android")["MESA_LOADER_DRIVER_OVERRIDE"])
        assertEquals("zink", environment("zink")["MESA_LOADER_DRIVER_OVERRIDE"])
        assertEquals("zink", environment("zink")["GALLIUM_DRIVER"])
    }

    @Test fun versionOverridesArePairedForAndroidGpuAndBionicModes() {
        for (mode in listOf("android", "android-compat", "gles-system", "zink-system", "zink-custom", "auto", "")) {
            assertEquals("3.3", environment(mode)["MESA_GL_VERSION_OVERRIDE"])
            assertEquals("330", environment(mode)["MESA_GLSL_VERSION_OVERRIDE"])
        }
        for (mode in listOf("zink", "software")) {
            assertFalse(environment(mode).containsKey("MESA_GL_VERSION_OVERRIDE"))
            assertFalse(environment(mode).containsKey("MESA_GLSL_VERSION_OVERRIDE"))
        }
    }

    @Test fun gpuUsesProvidedMesaWithoutSoftwareOrSocketTransport() {
        for (mode in listOf("android", "android-compat", "zink")) {
            assertEquals(mode, MinecraftRendererConfig.mode(mode))
            assertTrue(MinecraftRendererConfig.usesGpu(mode))
            val env = environment(mode)
            assertFalse(env.containsKey("LIBGL_ALWAYS_SOFTWARE"))
            assertFalse(env.containsKey("VTEST_SOCKET_NAME"))
            assertFalse(env.values.contains("virpipe"))
            assertFalse(env.values.contains("llvmpipe"))
            assertEquals("/private/shared graphics/mesa/lib/dri", env["LIBGL_DRIVERS_PATH"])
            assertEquals("/private/shared graphics/mesa/egl.json", env["__EGL_VENDOR_LIBRARY_FILENAMES"])
            assertEquals("/private/shared graphics/mesa/freedreno_icd.aarch64.json", env["VK_ICD_FILENAMES"])
            assertEquals(env["VK_ICD_FILENAMES"], env["VK_DRIVER_FILES"])
            assertEquals("noconform", env["TU_DEBUG"])
            assertFalse(env.values.any { it.contains('$' + "{") })
        }
    }

    @Test fun onlyExplicitSoftwareModeSelectsCpu() {
        for (mode in listOf("software")) {
            assertEquals("software", MinecraftRendererConfig.mode(mode))
            assertFalse(MinecraftRendererConfig.usesGpu(mode))
            val env = environment(mode)
            assertEquals("llvmpipe", env["GALLIUM_DRIVER"])
            assertEquals("1", env["LIBGL_ALWAYS_SOFTWARE"])
            assertFalse(env.containsKey("MESA_LOADER_DRIVER_OVERRIDE"))
            assertFalse(env.containsKey("VK_ICD_FILENAMES"))
            assertFalse(env.containsKey("MESA_GL_VERSION_OVERRIDE"))
        }
        for (mode in listOf("auto", "", "4.6")) {
            assertEquals("android", MinecraftRendererConfig.mode(mode))
            assertEquals("kgsl", environment(mode)["MESA_LOADER_DRIVER_OVERRIDE"])
            assertFalse(environment(mode).containsKey("LIBGL_ALWAYS_SOFTWARE"))
        }
    }

    @Test fun suppliedMesaLibrariesTakePriorityOnlyForGpu() {
        assertEquals(listOf("/graphics/mesa/lib", "/graphics/lib"),
            MinecraftRendererConfig.libraryDirectories("android", "/graphics"))
        assertEquals(listOf("/graphics/mesa/lib", "/graphics/lib"),
            MinecraftRendererConfig.libraryDirectories("zink", "/graphics"))
        assertEquals(listOf("/graphics/lib"), MinecraftRendererConfig.libraryDirectories("software", "/graphics"))
    }

    @Test fun persistentShaderCacheIsOutsideThePinnedGameDirectory() {
        val env = environment("android")
        assertEquals("/private/cache/mesa", env["MESA_SHADER_CACHE_DIR"])
        assertEquals("256M", env["MESA_SHADER_CACHE_MAX_SIZE"])
        assertFalse(env.containsKey("MESA_SHADER_CACHE_DISABLE"))
    }

    @Test fun bionicDriverModesKeepAndroidLibrariesOutsideGlibc() {
        for (mode in listOf("gles-system", "zink-system", "zink-custom")) {
            assertEquals(mode, MinecraftRendererConfig.mode(mode))
            assertTrue(MinecraftRendererConfig.usesBionic(mode))
            assertTrue(MinecraftRendererConfig.usesGpu(mode))
            assertEquals(listOf("/graphics/lib"), MinecraftRendererConfig.libraryDirectories(mode,"/graphics"))
            val env=environment(mode)
            assertEquals("virpipe",env["GALLIUM_DRIVER"])
            assertFalse(env.containsKey("VK_DRIVER_FILES"))
            assertFalse(env.containsKey("LIBGL_ALWAYS_SOFTWARE"))
            assertEquals("3.3", env["MESA_GL_VERSION_OVERRIDE"])
            assertEquals("330", env["MESA_GLSL_VERSION_OVERRIDE"])
        }
        assertEquals("gles",MinecraftRendererConfig.bionicBackend("gles-system"))
        assertEquals("zink",MinecraftRendererConfig.bionicBackend("zink-system"))
        assertEquals("zink-custom",MinecraftRendererConfig.bionicBackend("zink-custom"))
    }
}
