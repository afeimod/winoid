package com.winoid.desktop

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MinecraftPackageTest {
    private fun testArchive(entries: List<Pair<String, String>>, run: (File, File, String) -> Unit) {
        val root = Files.createTempDirectory("minecraft-package").toFile()
        try {
            val archive = File(root, "game.zip")
            ZipOutputStream(archive.outputStream()).use { zip -> entries.forEach { (name, text) ->
                zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
            } }
            val sha = MessageDigest.getInstance("SHA-256").digest(archive.readBytes()).joinToString("") { "%02x".format(it) }
            run(archive, File(root, "stage"), sha)
        } finally { root.deleteRecursively() }
    }
    @Test fun validatesArchiveBeforeWritingAndMarksOnlyCompleteExtraction() {
        testArchive(listOf("launcher" to "ELF", "java/bin/java" to "JVM", "client/saves/world/level.dat" to "world")) { archive, stage, sha ->
            MinecraftPackage.extract(archive, stage, sha, archive.length(), 11)
            assertEquals(sha, File(stage, ".ready").readText())
            assertTrue(File(stage, "launcher").canExecute())
            assertTrue(File(stage, "java/bin/java").canExecute())
            assertEquals("world", File(stage, "client/saves/world/level.dat").readText())
        }
    }
    @Test fun rejectsWrongDigestOrTruncatedArchiveBeforeCreatingStage() {
        testArchive(listOf("launcher" to "ELF")) { archive, stage, sha ->
            for ((digest, size) in listOf("0".repeat(64) to archive.length(), sha to archive.length() + 1)) {
                assertThrows(IllegalArgumentException::class.java) { MinecraftPackage.extract(archive, stage, digest, size, 3) }
                assertFalse(stage.exists())
            }
        }
    }
    @Test fun rejectsTraversalAndDeletesIncompleteExtraction() {
        for (path in listOf("../escape", "/absolute", "client/../../escape")) {
            testArchive(listOf("launcher" to "ELF", path to "bad")) { archive, stage, sha ->
                assertThrows(IllegalArgumentException::class.java) { MinecraftPackage.extract(archive, stage, sha, archive.length(), 6) }
                assertFalse(stage.exists())
                assertFalse(File(stage.parentFile, "escape").exists())
            }
        }
    }
    @Test fun rejectsExpandedSizeMismatchAndNeverLeavesReadyMarker() {
        for (size in listOf(2L, 4L)) testArchive(listOf("launcher" to "ELF")) { archive, stage, sha ->
            assertThrows(IllegalArgumentException::class.java) { MinecraftPackage.extract(archive, stage, sha, archive.length(), size) }
            assertFalse(stage.exists())
        }
    }
}
