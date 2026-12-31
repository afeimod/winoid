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
