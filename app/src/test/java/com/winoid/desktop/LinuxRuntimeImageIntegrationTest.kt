package com.winoid.desktop

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.AccessDeniedException
import java.nio.file.Files

class LinuxRuntimeImageIntegrationTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun shippedLinuxImageExtractsWhenEveryHardLinkIsDenied() {
        val assets = File("src/main/assets")
        val manifest = JSONObject(File(assets, "linux-arm64/runtime.json").readText())
        val root = File(temp.root, "image")
        var denied = 0
        try {
            val archives = manifest.getJSONArray("archives")
            for (i in 0 until archives.length()) {
                val entry = archives.getJSONObject(i)
                var completed = 0L
                LinuxRuntimeImage.extract(root, File(assets, "linux-arm64/" + entry.getString("file")),
                    entry.getString("sha256"), entry.getLong("unpackedSize"), hardLink = { path, source ->
                        denied++
                        throw AccessDeniedException(path.toString(), source.toString(), "simulated Android link denial")
                    }) { completed = it }
                assertEquals(entry.getLong("unpackedSize"), completed)
            }
            assertTrue("The production archives must exercise denied hard links", denied > 0)
            val perl = File(root, "usr/bin/perl")
            val alias = File(root, "usr/bin/perl5.38.2")
            assertArrayEquals(perl.readBytes(), alias.readBytes())
            assertTrue(alias.canExecute())
            assertFalse(Files.isSameFile(perl.toPath(), alias.toPath()))
            val core = File(root, manifest.getString("coreDirectory"))
            for (name in listOf("glibc", "support")) {
                Arm64RuntimeFiles.extract(core, File(assets, "arm64-linux/$name.zip").inputStream(),
                    manifest.getJSONObject("core").getString(name))
            }
            assertTrue(File(root, "bin/bash").canExecute())
            assertTrue(File(core, "bin/sh").canExecute())
            assertTrue(File(core, "lib/ld-linux-aarch64.so.1").canExecute())
            assertTrue(File(root, manifest.getString("graphicsDirectory") + "/lib/libGL.so.1").isFile)
            val mesa = File(root, manifest.getString("graphicsDirectory") + "/mesa")
            assertTrue(File(mesa, "egl-probe").canExecute())
            assertTrue(File(mesa, "lib/dri/kgsl_dri.so").isFile)
            assertTrue(File(mesa, "lib/dri/zink_dri.so").isFile)
            assertTrue(File(mesa, "lib/libvulkan_freedreno.so").isFile)
            assertEquals("24.3.4", JSONObject(File(mesa, "provenance.json").readText()).getString("version"))
            println("PRODUCTION_LINUX_IMAGE_EXTRACTED_WITH_DENIED_HARDLINKS=$denied")
        } finally { LinuxRuntimeImage.deleteTree(root) }
    }
}
