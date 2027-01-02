package com.winoid.desktop

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LinuxApePackageTest {
    @get:Rule val temp = TemporaryFolder()
    private fun manifest() = JSONObject().put("type", "linux-arm64").put("resource", "linux.zip")
        .put("entry", "bin/start.sh").put("sha256", "a".repeat(64)).put("size", 100).put("unpackedSize", 100)
        .put("args", org.json.JSONArray(listOf("argument with spaces", "; literal")))

    @Test fun linuxDeclarationDefaultsToHardwareAndPreservesArguments() {
        val config = LinuxApeConfig.parse(manifest())
        assertEquals("android", config.renderer); assertEquals("x11", config.display)
        assertEquals(listOf("argument with spaces", "; literal"), config.args)
    }
    @Test fun bionicWineOffersDirectAndVirglWithoutChangingLibcOrDisplay() {
        val value = manifest().put("libc", "bionic").put("display", "x11").put("renderer", "zink")
        val config = LinuxApeConfig.parse(value)
        assertTrue(config.bionic)
        assertTrue(config.directMesa)
        assertFalse(config.nativeTexture)
        for (renderer in listOf("auto", "zink-system", "gles-system", "zink-custom")) {
            assertEquals(renderer, LinuxApeConfig.parse(JSONObject(value.toString()).put("renderer", renderer)).renderer)
        }
        assertThrows(IllegalArgumentException::class.java) { config.selectDisplay("native") }
        val selectable = LinuxApeConfig.parse(JSONObject(value.toString()).put("presentation", "x11-or-native"))
        assertTrue(selectable.selectDisplay("native").nativeTexture)
        assertTrue(selectable.selectDisplay("native").bionic)
        assertEquals("x11", selectable.selectDisplay("x11").display)
        val virgl = LinuxApeConfig.parse(JSONObject(value.toString()).put("renderer", "auto").put("gpuTransport", "virpipe"))
        assertFalse(virgl.directMesa)
        assertTrue(virgl.bionic)
        assertEquals(listOf("gles-system", "zink-system"), virgl.gpuCandidates())
        val gles = LinuxApeConfig.parse(JSONObject(value.toString()).put("renderer", "gles-system").put("gpuTransport", "direct"))
        assertFalse(gles.directMesa)
        for ((key, content) in listOf("libc" to "musl", "display" to "terminal", "presentation" to "native-texture", "gpuTransport" to "invalid")) {
            val invalid = JSONObject(value.toString()).put(key, content)
            assertThrows(IllegalArgumentException::class.java) { LinuxApeConfig.parse(invalid) }
        }
        assertFalse(LinuxApeConfig.parse(manifest()).bionic)
    }
    @Test fun nativeTextureIsOptInAndDoesNotOpenTheDesktopDisplay() {
        val value = manifest().put("display", "terminal")
        assertFalse(LinuxApeConfig.parse(value).nativeTexture)
        assertTrue(LinuxApeConfig.parse(value.put("presentation", "native-texture")).nativeTexture)
        assertThrows(IllegalArgumentException::class.java) { LinuxApeConfig.parse(value.put("display", "x11")) }
        assertThrows(IllegalArgumentException::class.java) { LinuxApeConfig.parse(value.put("display", "terminal").put("presentation", "bad")) }
    }
    @Test fun legacyGpuBridgeKeepsItsRendererOrder() {
        for (mode in listOf("gles-system", "zink-system", "zink-custom", "auto")) {
            val value = manifest().put("renderer", mode).put("display", "terminal")
            assertThrows(IllegalArgumentException::class.java) { LinuxApeConfig.parse(value) }
            val cfg = LinuxApeConfig.parse(value.put("presentation", "native-texture"))
            assertEquals(if (mode == "auto") listOf("gles-system", "zink-system") else listOf(mode), cfg.gpuCandidates())
        }
        assertTrue(LinuxApeConfig.parse(manifest().put("renderer", "software")).gpuCandidates().isEmpty())
    }
    @Test fun selectableDisplayDefaultsToX11AndBothDisplaysUseMinecraftMesa() {
        val value = manifest().put("display", "x11").put("presentation", "x11-or-native").put("renderer", "auto")
        val cfg = LinuxApeConfig.parse(value)
        assertSame(cfg, cfg.selectDisplay(null))
        assertEquals("x11", cfg.selectDisplay("x11").display)
        assertFalse(cfg.nativeTexture)
        val native = cfg.selectDisplay("native")
        assertEquals("terminal", native.display)
        assertTrue(native.nativeTexture)
        for (selected in listOf(cfg, native)) {
            assertEquals(listOf("android", "zink", "gles-system", "zink-system"), selected.gpuCandidates())
            for (mode in listOf("android", "android-compat", "zink", "gles-system", "zink-system", "zink-custom"))
                assertEquals(listOf(mode), selected.copy(renderer = mode).gpuCandidates())
            assertTrue(selected.copy(renderer = "software").gpuCandidates().isEmpty())
        }
        assertThrows(IllegalArgumentException::class.java) { cfg.selectDisplay("terminal") }
        assertThrows(IllegalArgumentException::class.java) { LinuxApeConfig.parse(value.put("display", "terminal")) }
        assertThrows(IllegalArgumentException::class.java) { LinuxApeConfig.parse(manifest()).selectDisplay("native") }
    }
    @Test fun directMesaAndVirglAreIndependentOfDisplay() {
        val value = manifest().put("presentation", "x11-or-native").put("renderer", "auto").put("gpuTransport", "direct")
        for (display in listOf("native", "x11")) {
            val cfg = LinuxApeConfig.parse(value).selectDisplay(display)
            assertTrue(cfg.directMesa)
            assertEquals(listOf("zink", "android"), cfg.gpuCandidates())
            assertTrue(cfg.copy(renderer = "software").gpuCandidates().isEmpty())
        }
        value.put("renderer", "zink-custom")
        assertTrue(LinuxApeConfig.parse(value).directMesa)
        for(mode in listOf("gles-system", "zink-system", "zink-custom")) {
            assertTrue(LinuxApeConfig.parse(value.put("renderer", mode)).directMesa)
        }
        assertFalse(LinuxApeConfig.parse(value.put("gpuTransport", "virpipe")).directMesa)
        assertThrows(IllegalArgumentException::class.java) { LinuxApeConfig.parse(value.put("gpuTransport", "unknown")) }
        assertThrows(IllegalArgumentException::class.java) { LinuxApeConfig.parse(manifest().put("gpuTransport", "direct")) }
    }
    @Test fun invalidLaunchDeclarationsAreRejected() {
        for ((key, value) in listOf("type" to "android", "resource" to "other.zip", "entry" to "../start",
            "entry" to "/bin/sh", "entry" to "a/../b", "entry" to "a\\b", "renderer" to "vulkan",
            "display" to "unknown", "sha256" to "a", "size" to 0, "unpackedSize" to -1)) {
            try { LinuxApeConfig.parse(manifest().put(key, value)); fail("Accepted $key=$value") }
            catch (_: IllegalArgumentException) {}
        }
    }
    private fun archive(name: String, data: String): Pair<File, LinuxApeConfig> {
        val zip = temp.newFile()
        ZipOutputStream(zip.outputStream()).use { out -> out.putNextEntry(ZipEntry(name)); out.write(data.toByteArray()); out.closeEntry() }
        val hash = MessageDigest.getInstance("SHA-256").digest(zip.readBytes()).joinToString("") { "%02x".format(it) }
        return zip to LinuxApeConfig("bin/start.sh", emptyList(), "terminal", "software", hash, zip.length(), data.toByteArray().size.toLong())
    }
    @Test fun executableAndPackageReceiptAreExtractedWithAnIndependentHome() {
        val (zip, config) = archive("bin/start.sh", "#!/bin/sh\nprintf 'hello'\n")
        val stage = File(temp.root, "stage")
        LinuxApePackage.extract(zip, stage, config)
        assertTrue(File(stage, config.entry).canExecute())
        assertEquals(config.sha256, File(stage, ".winoid-package").readText())
        assertFalse(File(stage, "home").exists())
    }
    @Test fun badHashSizeAndMissingEntrypointLeaveNoInstalledImage() {
        val (zip, config) = archive("data.txt", "payload")
        for (bad in listOf(config.copy(sha256 = "b".repeat(64)), config.copy(size = zip.length() + 1),
            config.copy(unpackedSize = 1), config)) {
            val stage = File(temp.root, "stage")
            try { LinuxApePackage.extract(zip, stage, bad); fail("Accepted invalid package") }
            catch (_: IllegalArgumentException) {}
            assertFalse(File(stage, ".winoid-package").exists())
        }
    }
    @Test fun zipTraversalCannotWriteOutsideTheApplication() {
        val (zip, config) = archive("../outside", "payload")
        try { LinuxApePackage.extract(zip, File(temp.root, "stage"), config); fail() }
        catch (_: IllegalArgumentException) {}
        assertFalse(File(temp.root, "outside").exists())
    }
}
