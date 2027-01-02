package com.winoid.desktop

import com.github.luben.zstd.ZstdOutputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.security.MessageDigest

class LinuxRuntimeImageTest {
    @get:Rule val temp = TemporaryFolder()
    private fun archive(entries: List<Pair<TarArchiveEntry, ByteArray>>): Pair<File, String> {
        val file = temp.newFile()
        TarArchiveOutputStream(ZstdOutputStream(file.outputStream())).use { tar ->
            for ((entry, bytes) in entries) { entry.size = if (entry.isFile) bytes.size.toLong() else 0; tar.putArchiveEntry(entry); if (entry.isFile) tar.write(bytes); tar.closeArchiveEntry() }
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        return file to hash
    }
    @Test fun linuxDirectoryAndHardLinksRemainInsideTheRelocatableImage() {
        val binary = TarArchiveEntry("usr/bin/hello").apply { mode = 493 }
        val bin = TarArchiveEntry("bin", TarConstants.LF_SYMLINK).apply { linkName = "usr/bin" }
        val absolute = TarArchiveEntry("hello", TarConstants.LF_SYMLINK).apply { linkName = "/usr/bin/hello" }
        val hard = TarArchiveEntry("usr/bin/hello-again", TarConstants.LF_LINK).apply { linkName = "usr/bin/hello" }
        val (file, hash) = archive(listOf(binary to byteArrayOf(1, 2, 3), bin to byteArrayOf(), absolute to byteArrayOf(), hard to byteArrayOf()))
        val root = File(temp.root, "linux")
        LinuxRuntimeImage.extract(root, file, hash, 3)
        assertArrayEquals(byteArrayOf(1, 2, 3), File(root, "bin/hello").readBytes())
        assertTrue(File(root, "hello").canExecute())
        assertFalse(Files.readSymbolicLink(File(root, "hello").toPath()).isAbsolute)
        assertTrue(Files.isSameFile(File(root, "usr/bin/hello").toPath(), File(root, "usr/bin/hello-again").toPath()))
        LinuxRuntimeImage.deleteTree(root); assertFalse(root.exists())
    }
    @Test fun traversalAndEscapingSymlinksAreRejected() {
        for (entry in listOf(TarArchiveEntry("../outside"),
            TarArchiveEntry("escape", TarConstants.LF_SYMLINK).apply { linkName = "../../outside" })) {
            val (file, hash) = archive(listOf(entry to byteArrayOf()))
            try { LinuxRuntimeImage.extract(File(temp.root, "image"), file, hash, 0); fail() }
            catch (_: IllegalArgumentException) {}
            assertFalse(File(temp.root, "outside").exists())
        }
    }
    @Test fun digestAndExpandedSizeAreChecked() {
        val (file, hash) = archive(listOf(TarArchiveEntry("payload") to byteArrayOf(1, 2, 3)))
        for ((digest, size) in listOf("f".repeat(64) to 3L, hash to 2L, hash to 4L)) {
            val root = File(temp.root, "image")
            try { LinuxRuntimeImage.extract(root, file, digest, size); fail() }
            catch (_: IllegalArgumentException) {}
            LinuxRuntimeImage.deleteTree(root)
        }
    }
    @Test fun replacingAnImageDoesNotFollowDirectorySymlinks() {
        val outside = temp.newFolder("home"); val keep = File(outside, "save.dat").apply { writeText("keep") }
        val image = temp.newFolder("image")
        Files.createSymbolicLink(File(image, "home").toPath(), outside.toPath())
        LinuxRuntimeImage.deleteTree(image)
        assertEquals("keep", keep.readText())
    }

    @Test fun deletingWinePrefixDoesNotFollowDriveMappingsOrToolsLink() {
        val prefix = temp.newFolder("wine-prefix")
        val downloads = temp.newFolder("Download")
        val exagear = temp.newFolder("exagear")
        val tools = temp.newFolder("ape-tools")
        for (directory in listOf(downloads, exagear, tools)) File(directory, "keep.dat").writeText("user data")
        val devices = File(prefix, "dosdevices").apply { mkdirs() }
        Files.createSymbolicLink(File(devices, "d:").toPath(), downloads.toPath())
        Files.createSymbolicLink(File(devices, "e:").toPath(), exagear.toPath())
        Files.createSymbolicLink(File(devices, "z:").toPath(), File("/").toPath())
        Files.createSymbolicLink(File(devices, "f:").toPath(), File(temp.root, "missing-drive").toPath())
        val driveC = File(prefix, "drive_c").apply { mkdirs() }
        Files.createSymbolicLink(File(driveC, "Winoid-Tools").toPath(), tools.toPath())
        LinuxRuntimeImage.deleteTree(prefix)
        assertFalse(prefix.exists())
        for (directory in listOf(downloads, exagear, tools)) assertEquals("user data", File(directory, "keep.dat").readText())
    }

    @Test fun deniedAndUnsupportedHardLinksBecomeExecutableCopies() {
        for (unsupported in listOf(false, true)) {
            val binary = TarArchiveEntry("usr/bin/perl").apply { mode = 493 }
            val hard = TarArchiveEntry("usr/bin/perl5.38.2", TarConstants.LF_LINK).apply { linkName = "usr/bin/perl" }
            val bin = TarArchiveEntry("bin", TarConstants.LF_SYMLINK).apply { linkName = "usr/bin" }
            val (file, hash) = archive(listOf(binary to byteArrayOf(1, 2, 3), bin to byteArrayOf(), hard to byteArrayOf()))
            val root = File(temp.root, "denied-$unsupported")
            var attempts = 0
            var completed = 0L
            LinuxRuntimeImage.extract(root, file, hash, 3, hardLink = { path, source ->
                attempts++
                if (unsupported) throw UnsupportedOperationException("hard links unavailable")
                throw AccessDeniedException(path.toString(), source.toString(), "Operation not permitted")
            }) { completed = it }
            val source = File(root, "usr/bin/perl").toPath()
            val alias = File(root, "bin/perl5.38.2").toPath()
            assertEquals(1, attempts)
            assertEquals(3L, completed)
            assertArrayEquals(Files.readAllBytes(source), Files.readAllBytes(alias))
            assertTrue(alias.toFile().canExecute())
            assertEquals(Files.getPosixFilePermissions(source), Files.getPosixFilePermissions(alias))
            assertFalse(Files.isSameFile(source, alias))
            LinuxRuntimeImage.deleteTree(root)
        }
    }

    @Test fun copiedHardLinksCannotExpandWithoutBound() {
        val hard1 = TarArchiveEntry("alias1", TarConstants.LF_LINK).apply { linkName = "payload" }
        val hard2 = TarArchiveEntry("alias2", TarConstants.LF_LINK).apply { linkName = "payload" }
        val (file, hash) = archive(listOf(TarArchiveEntry("payload") to byteArrayOf(1, 2, 3), hard1 to byteArrayOf(), hard2 to byteArrayOf()))
        val error = assertThrows(IllegalArgumentException::class.java) {
            LinuxRuntimeImage.extract(File(temp.root, "bounded"), file, hash, 3, hardLink = { path, _ ->
                throw AccessDeniedException(path.toString())
            })
        }
        assertEquals("linux_image_size", error.message)
        assertTrue(error.suppressed.single() is AccessDeniedException)
    }

    @Test fun failedCopyRetainsTheOriginalHardLinkDenial() {
        val hard = TarArchiveEntry("alias", TarConstants.LF_LINK).apply { linkName = "payload" }
        val (file, hash) = archive(listOf(TarArchiveEntry("payload") to byteArrayOf(1), hard to byteArrayOf()))
        val error = assertThrows(FileAlreadyExistsException::class.java) {
            LinuxRuntimeImage.extract(File(temp.root, "copy-failure"), file, hash, 1, hardLink = { path, _ ->
                Files.createDirectory(path)
                throw AccessDeniedException(path.toString(), null, "original denial")
            })
        }
        assertTrue(error.suppressed.single().message!!.contains("original denial"))
    }

    @Test fun escapingHardLinkTargetIsRejectedBeforeLinkingOrCopying() {
        val outside = File(temp.root, "outside").apply { writeText("keep") }
        val hard = TarArchiveEntry("alias", TarConstants.LF_LINK).apply { linkName = "../outside" }
        val (file, hash) = archive(listOf(hard to byteArrayOf()))
        var attempted = false
        assertThrows(IllegalArgumentException::class.java) {
            LinuxRuntimeImage.extract(File(temp.root, "escape"), file, hash, 0, hardLink = { _, _ -> attempted = true })
        }
        assertFalse(attempted)
        assertEquals("keep", outside.readText())
        assertFalse(File(temp.root, "escape/alias").exists())
    }
}
