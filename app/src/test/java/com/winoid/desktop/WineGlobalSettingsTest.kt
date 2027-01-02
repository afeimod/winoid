package com.winoid.desktop

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import org.json.JSONObject

class WineGlobalSettingsTest {
    @Test fun installedBionicFlavorsReceiveLauncherFixesWithoutReplacingTheirPrefixes() {
        val root = Files.createTempDirectory("wine-bionic-upgrade").toFile()
        try {
            val global = File(root, "global").apply { mkdirs() }
            val scripts = mapOf("bionic-start.sh" to "start.sh", "bionic-graphics.sh" to "bionic-graphics.sh", "wine-launch.sh" to "launch.sh")
            scripts.keys.forEach { File(global, it).writeText("#!/bin/sh\necho updated-$it\n") }
            for (flavor in listOf("wine", "proton10")) {
                val game = File(root, flavor).apply { mkdirs() }
                val registry = File(game, "prefix/system.reg").apply { parentFile!!.mkdirs(); writeText("user registry") }
                scripts.values.forEach { File(game, it).writeText("old script") }
                repeat(2) { WineGlobalSettings.upgradeBionicScripts(game, global) }
                for ((source, target) in scripts) assertEquals(File(global, source).readText(), File(game, target).readText())
                assertEquals("user registry", registry.readText())
            }
        } finally { LinuxRuntimeImage.deleteTree(root) }
    }
    @Test fun androidDriversUseAnX11WrapperAndX11DriversKeepTheirOwnIcd() {
        val android = GpuDriverElf.Info(listOf("libc.so", "liblog.so"), setOf("vkGetInstanceProcAddr"))
        assertTrue(WineVulkanDriver.needsWrapper("adrenotools", android))
        assertFalse(WineVulkanDriver.needsWrapper("wrapper", android))
        assertFalse(WineVulkanDriver.needsWrapper("adrenotools", android.copy(needed = listOf("libxcb.so.1"))))
        assertFalse(WineVulkanDriver.needsWrapper("adrenotools", android.copy(exports = setOf("vkCreateXcbSurfaceKHR"))))
    }
    @Test fun customIcdKeepsItsVersionAndFeaturesWithoutChangingTheDriver() {
        val root = Files.createTempDirectory("wine-vulkan-icd").toFile()
        try {
            val binary = File(root, "vulkan.custom.so").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            File(root, "icd.json").writeText("""{"file_format_version":"1.0.1","ICD":{"library_path":"./vulkan.custom.so","api_version":"1.4.0","is_portability_driver":true}}""")
            val icd = WineVulkanDriver.manifest(root, binary, "/opt/winoid/wine-driver/vulkan.custom.so")
            assertEquals("1.4.0", icd.getJSONObject("ICD").getString("api_version"))
            assertTrue(icd.getJSONObject("ICD").getBoolean("is_portability_driver"))
            assertEquals("/opt/winoid/wine-driver/vulkan.custom.so", icd.getJSONObject("ICD").getString("library_path"))
            assertArrayEquals(byteArrayOf(1, 2, 3), binary.readBytes())
        } finally { root.deleteRecursively() }
    }
    @Test fun vulkanSelectionDoesNotDependOnOpenGlTransport() {
        assertEquals("system", WineVulkanDriver.source("renderer", "gles-system"))
        assertEquals("system", WineVulkanDriver.source("renderer", "zink-system"))
        assertEquals("custom", WineVulkanDriver.source("renderer", "zink-custom"))
        assertEquals("turnip", WineVulkanDriver.source("renderer", "android"))
        for(renderer in listOf("android", "zink", "gles-system", "software")) {
            assertEquals("custom", WineVulkanDriver.source("custom", renderer))
            assertEquals("loader", WineVulkanDriver.source("loader", renderer))
        }
    }
    @Test fun sharedResolutionAcceptsCustomSizesWithinFrameBufferBounds() {
        assertEquals(1343 to 813, WineGlobalSettings.displaySize("1343x813"))
        assertEquals(640 to 360, WineGlobalSettings.displaySize("640x360"))
        assertEquals(2560 to 1600, WineGlobalSettings.displaySize("2560x1600"))
        for (invalid in listOf("auto", "custom", "639x720", "1024x359", "2561x1080", "1920x1601", "01343x813", "1343x813;id", "999999999999x720", "1343×813")) {
            assertNull(invalid, WineGlobalSettings.displaySize(invalid))
        }
    }

    @Test fun oldSettingsGetAutomaticResolutionAndInvalidSavedSizesFallBack() {
        val catalog = JSONObject("""{"defaults":{"resolution":"auto"},"environment":{},"choices":{}}""")
        fun resolved(saved: JSONObject) = WineGlobalSettings.resolve(catalog, saved).getJSONObject("settings").getString("resolution")
        assertEquals("auto", resolved(JSONObject()))
        assertEquals("1343x813", resolved(JSONObject().put("resolution", "1343x813")))
        assertEquals("auto", resolved(JSONObject().put("resolution", "9999x9999")))
        assertEquals("auto", resolved(JSONObject().put("resolution", JSONObject.NULL)))
        assertEquals("auto", catalog.getJSONObject("defaults").getString("resolution"))
    }

    @Test fun savedSettingsKeepFactoryDefaultsAndDiscardRemovedVersions() {
        val catalog = JSONObject("""{"defaults":{"graphics":"dxvk","dxvk":"new","wined3d":"builtin","vkd3d":"builtin","translator":"fexcore","fexcore":"fex","wowbox64":"box","locale":"zh_CN.utf8","fonts":true},"components":{"dxvk":["new"],"wined3d":[],"vkd3d":[],"fexcore":["fex"],"wowbox64":["box"]},"locales":["zh_CN.utf8","C.UTF-8"],"environment":{"BOX64_DYNAREC_BIGBLOCK":"3"},"choices":{"BOX64_DYNAREC_BIGBLOCK":["0","3"]}}""")
        val saved = JSONObject("""{"graphics":"wined3d","dxvk":"removed","locale":"C.UTF-8","fonts":false,"environment":{"BOX64_DYNAREC_BIGBLOCK":"9"}}""")
        val state = WineGlobalSettings.resolve(catalog, saved)
        val settings = state.getJSONObject("settings")
        assertEquals("wined3d", settings.getString("graphics"))
        assertEquals("new", settings.getString("dxvk"))
        assertEquals("C.UTF-8", settings.getString("locale"))
        assertFalse(settings.getBoolean("fonts"))
        assertEquals("3", settings.getJSONObject("environment").getString("BOX64_DYNAREC_BIGBLOCK"))
        assertEquals("dxvk", state.getJSONObject("catalog").getJSONObject("defaults").getString("graphics"))
        assertFalse(state.getJSONObject("catalog").getJSONObject("defaults").has("environment"))
    }

    @Test fun hooksPreserveElfAndRemainStableAcrossLaunches() {
        val game = Files.createTempDirectory("wine-global-hooks").toFile()
        try {
            val binary = byteArrayOf(127, 69, 76, 70, 1, 2, 3)
            val loader = File(game, "wine/lib/wine/aarch64-unix/wine")
            loader.parentFile!!.mkdirs(); loader.writeBytes(binary)
            val launch = File(game, "launch.sh")
            launch.writeText("#!/bin/sh\nwine=\"\$PWD/wine/lib/wine/aarch64-unix/wine\"\nexec \"\$wine\" \"\$@\"\n")
            val start = File(game, "start.sh")
            start.writeText("#!/bin/sh\nexport WINE_DESKTOP=1024x720\nexec ./launch.sh \"\$@\"\n")
            assertTrue(WineGlobalSettings.isWine(game))
            assertEquals("launch.sh", WineGlobalSettings.installLaunchers(game, "launch.sh"))
            assertArrayEquals(binary, loader.readBytes())
            val initial = launch.readText()
            val updatedStart = start.readText()
            assertTrue(updatedStart.contains("WINE_DESKTOP=\"\${WINOID_WINE_DESKTOP:-1024x720}\""))
            assertTrue(initial.contains("\$PWD/.winoid-wine/loader-0"))
            assertTrue(initial.contains("\"\$@\""))
            val wrapper = File(game, ".winoid-wine/loader-0").readText()
            assertTrue(wrapper.contains("'/app/wine/lib/wine/aarch64-unix/wine'"))
            assertEquals(".winoid-wine/loader-0", WineGlobalSettings.installLaunchers(game, "wine/lib/wine/aarch64-unix/wine"))
            assertEquals(initial, launch.readText())
            assertEquals(updatedStart, start.readText())
            assertEquals(wrapper, File(game, ".winoid-wine/loader-0").readText())
            assertEquals(1, File(game, ".winoid-wine").listFiles()!!.count { it.name.startsWith("loader-") })
        } finally { game.deleteRecursively() }
    }

    @Test fun otherLinuxApesAreNotClassifiedAsWine() {
        val game = Files.createTempDirectory("wine-global-other").toFile()
        try {
            File(game, "start.sh").writeText("#!/bin/sh\necho application\n")
            assertFalse(WineGlobalSettings.isWine(game))
            assertEquals("start.sh", WineGlobalSettings.installLaunchers(game, "start.sh"))
            assertEquals("#!/bin/sh\necho application\n", File(game, "start.sh").readText())
        } finally { game.deleteRecursively() }
    }
}
