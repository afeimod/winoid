package com.winoid.desktop

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PvzAndroidRuntimeTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun sharedLibrariesAndShellPreserveSeparatePlayerData() {
        val base = folder.newFolder("arm64")
        val root = File(base, "runtime").apply { mkdir() }
        val profile = folder.newFile("users.dat").apply { writeText("player") }
        val pak = folder.newFile("main.pak").apply { writeText("original") }
        for (name in listOf("glibc", "support")) {
            val assets = File("src/main/assets/arm64-linux")
            Arm64RuntimeFiles.extract(root, File(assets, "$name.zip").inputStream(), File(assets, "$name.sha256").readText())
        }
        assertTrue(File(root, "lib/ld-linux-aarch64.so.1").canExecute())
        assertTrue(File(root, "bin/sh").canExecute())
        assertTrue(File(root, "lib/winoid-sdl.so").length() > 0)
        assertTrue(File(root, "lib/gconv/UTF-16.so").length() > 0)
        assertEquals("player", profile.readText())
        assertEquals("original", pak.readText())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsArchiveWithWrongDigest() {
        Arm64RuntimeFiles.extract(folder.newFolder(), byteArrayOf(1, 2).inputStream(), "0".repeat(64))
    }

    @Test fun classifiesEarlyExitWithoutSharingPrivatePaths() {
        val log = folder.newFile("last.log")
        log.writeText("libpng warning: iCCP\nFATAL ERROR\nResource file not found: properties/resources.xml")
        assertEquals("resources", PvzAndroidRuntime.issue(log))
        log.writeText("/private/path/pvz-portable: error while loading shared libraries: missing")
        assertEquals("libraries", PvzAndroidRuntime.issue(log))
        log.writeText("libpng warning: iCCP: known incorrect sRGB profile")
        assertEquals("", PvzAndroidRuntime.issue(log))
        log.writeText("Native GLES protocol failure")
        assertEquals("graphics", PvzAndroidRuntime.issue(log))
        log.writeText("Unsupported native GLES call glReadPixels")
        assertEquals("graphics", PvzAndroidRuntime.issue(log))
    }
}
