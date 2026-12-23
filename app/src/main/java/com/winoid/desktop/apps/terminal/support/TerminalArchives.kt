package com.winoid.desktop.apps.terminal.support

import android.content.Context
import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.CompressorStreamFactory
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption

object TerminalFileOps {
    fun deleteTree(file: File) {
        if (!Files.isSymbolicLink(file.toPath()) && file.isDirectory) file.listFiles()?.forEach(::deleteTree)
        Files.deleteIfExists(file.toPath())
    }
}

/** Archive-only adapter; retains optional rootfs/DXVK deployment without container UI. */
object TerminalArchives {
    enum class Type { GZIP, XZ, ZSTD, PLAIN }

    fun extract(type: Type, context: Context, asset: String, destinationDir: File,
                mapper: ((File, Long) -> File?)? = null): Boolean =
        context.assets.open(asset).use { extractStream(type, it, destinationDir, mapper); true }

    fun extractTarTo(path: String, destination: File, log: (String) -> Unit = {}): String? = try {
        File(path).inputStream().buffered().use { input ->
            input.mark(8)
            val bytes = ByteArray(6); val n = input.read(bytes); input.reset()
            val type = when {
                n >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte() -> Type.GZIP
                n >= 6 && bytes[0] == 0xfd.toByte() && bytes[1] == 0x37.toByte() -> Type.XZ
                n >= 4 && bytes[0] == 0x28.toByte() && bytes[1] == 0xb5.toByte() -> Type.ZSTD
                else -> Type.PLAIN
            }
            extractStream(type, input, destination, null)
        }
        log("Extracted ${File(path).name}")
        null
    } catch (e: Exception) { e.message ?: e.javaClass.simpleName }

    private fun extractStream(type: Type, input: InputStream, root: File,
                              mapper: ((File, Long) -> File?)?) {
        root.mkdirs()
        val rootPath = root.canonicalFile.toPath()
        val buffered = BufferedInputStream(input)
        val decoded = when (type) {
            Type.PLAIN -> buffered
            Type.GZIP -> CompressorStreamFactory().createCompressorInputStream(CompressorStreamFactory.GZIP, buffered)
            Type.XZ -> CompressorStreamFactory().createCompressorInputStream(CompressorStreamFactory.XZ, buffered)
            Type.ZSTD -> CompressorStreamFactory().createCompressorInputStream(CompressorStreamFactory.ZSTANDARD, buffered)
        }
        TarArchiveInputStream(decoded).use { tar ->
            while (true) {
                val entry = tar.nextTarEntry ?: break
                require(!entry.name.startsWith("/") && entry.name.split('/').none { it == ".." }) { "Unsafe tar path: ${entry.name}" }
                val proposed = File(root, entry.name)
                val out = if (mapper != null) mapper(proposed, entry.size) ?: continue else proposed
                require(out.canonicalFile.toPath().startsWith(rootPath)) { "Tar member escapes destination: ${entry.name}" }
                if (entry.isDirectory) { out.mkdirs(); continue }
                out.parentFile?.mkdirs()
                if (entry.isSymbolicLink || entry.isLink) {
                    // Rewriting full paths also preserves absolute links inside relocated rootfs.
                    val target = com.winoid.desktop.apps.terminal.termux.PrefixRewriter.rewrite(entry.linkName.toByteArray()).first.decodeToString()
                    Files.deleteIfExists(out.toPath())
                    if (entry.isSymbolicLink) Os.symlink(target, out.absolutePath)
                    else {
                        val original = File(root, target).canonicalFile
                        require(original.toPath().startsWith(rootPath)) { "Hard link escapes destination" }
                        Files.createLink(out.toPath(), original.toPath())
                    }
                } else if (entry.isFile) {
                    require(!Files.isSymbolicLink(out.toPath())) { "Tar write through symbolic link" }
                    out.outputStream().use { tar.copyTo(it) }
                    Os.chmod(out.absolutePath, entry.mode and 511)
                }
            }
        }
    }
}
