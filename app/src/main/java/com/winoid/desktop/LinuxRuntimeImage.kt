package com.winoid.desktop

import com.github.luben.zstd.ZstdInputStream
import com.github.luben.zstd.util.Native
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.FileVisitResult
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest

/** Streaming, bounded extraction of the fixed Linux image, including relocatable links. */
internal object LinuxRuntimeImage {
    @JvmOverloads fun extract(root: File, archive: File, expectedHash: String, expectedBytes: Long,
                             hardLink: (Path, Path) -> Unit = { path, source -> Files.createLink(path, source) },
                             progress: (Long) -> Unit = {}) {
        val digest = MessageDigest.getInstance("SHA-256")
        archive.inputStream().buffered().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        require(digest.digest().joinToString("") { "%02x".format(it) } == expectedHash) { "linux_integrity" }
        // Load explicitly before ZstdInputStream's static initializer. Report a
        // missing JNI dependency through the normal reply instead of killing
        // the worker and poisoning the stream class for subsequent attempts.
        try { Native.load() }
        catch (error: LinkageError) { throw IllegalArgumentException("linux_decoder_unavailable", error) }
        root.mkdirs()
        val base = root.canonicalFile.toPath()
        fun target(name: String): Path {
            require(!name.startsWith('/') && !name.contains('\u0000') && name.split('/').none { it == ".." }) { "linux_image_path" }
            val path = base.resolve(name).normalize()
            require(path.startsWith(base) && path.toFile().canonicalFile.toPath().startsWith(base)) { "linux_image_path" }
            return path
        }
        val links = mutableListOf<Triple<Path, String, Boolean>>()
        var bytes = 0L
        var reported = 0L
        ZstdInputStream(archive.inputStream().buffered(256 * 1024)).use { decoded ->
            TarArchiveInputStream(decoded).use { tar ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val entry = tar.nextTarEntry ?: break
                    val path = target(entry.name)
                    when {
                        entry.isDirectory -> Files.createDirectories(path)
                        entry.isSymbolicLink || entry.isLink -> links.add(Triple(path, entry.linkName, entry.isSymbolicLink))
                        entry.isFile -> {
                            require(!Files.isSymbolicLink(path)) { "linux_image_path" }
                            Files.createDirectories(path.parent)
                            Files.newOutputStream(path).use { output ->
                                while (true) {
                                    val n = tar.read(buffer); if (n < 0) break
                                    bytes += n; require(bytes <= expectedBytes) { "linux_image_size" }
                                    output.write(buffer, 0, n)
                                    if (bytes - reported >= 1024 * 1024) { progress(bytes); reported = bytes }
                                }
                            }
                            val permissions = PosixFilePermission.values().filterIndexed { index, _ ->
                                (entry.mode or 0x180) and (1 shl (8 - index)) != 0
                            }.toSet()
                            Files.setPosixFilePermissions(path, permissions)
                        }
                        else -> throw IllegalArgumentException("linux_image_type")
                    }
                }
            }
        }
        require(bytes == expectedBytes) { "linux_image_size" }
        var copiedLinkBytes = 0L
        for ((path, value, symbolic) in links) {
            require(path != base && !value.contains('\u0000')) { "linux_image_path" }
            val link = if (symbolic && !value.startsWith('/')) path.parent.resolve(value).normalize()
                else base.resolve(value.removePrefix("/")).normalize()
            require(link.startsWith(base) && link.toFile().canonicalFile.toPath().startsWith(base)) { "linux_image_path" }
            // Earlier directory symlinks may have changed this path since the tar was read.
            require(path.toFile().canonicalFile.toPath().startsWith(base)) { "linux_image_path" }
            Files.createDirectories(path.parent)
            Files.deleteIfExists(path)
            if (symbolic) Files.createSymbolicLink(path, path.parent.relativize(link))
            else {
                require(Files.isRegularFile(link)) { "linux_image_path" }
                try { hardLink(path, link) }
                catch (error: Exception) {
                    if (error !is IOException && error !is UnsupportedOperationException) throw error
                    // Some Android app sandboxes deny link(2) even within private storage.
                    // Materialize the alias while retaining executable permissions.
                    try {
                        val size = Files.size(link)
                        require(size <= expectedBytes - copiedLinkBytes) { "linux_image_size" }
                        Files.copy(link, path)
                        Files.setPosixFilePermissions(path, Files.getPosixFilePermissions(link))
                        copiedLinkBytes += size
                    } catch (copyError: Exception) {
                        copyError.addSuppressed(error)
                        throw copyError
                    }
                }
            }
        }
        progress(bytes)
    }

    /** Do not follow /bin, /lib or other rootfs directory links when replacing an image. */
    fun deleteTree(root: File) {
        if (!Files.exists(root.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
        Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file); return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, error: java.io.IOException?): FileVisitResult {
                if (error != null) throw error
                Files.delete(dir); return FileVisitResult.CONTINUE
            }
        })
    }
}
