package com.winoid.desktop

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Versioned userspace libraries. Home and optional modules live outside this directory. */
internal object Arm64RuntimeFiles {
    fun extract(root: File, archive: InputStream, expectedSha256: String) {
        val data = archive.use { it.readBytes() }
        val actual = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        require(actual == expectedSha256.trim()) { "runtime_integrity" }
        ZipInputStream(data.inputStream()).use { zip ->
            var total = 0L
            while (true) {
                val entry = zip.nextEntry ?: break
                require(!entry.isDirectory && entry.name.isNotEmpty() && !entry.name.startsWith("/"))
                val target = File(root, entry.name)
                require(target.canonicalPath.startsWith(root.canonicalPath + "/"))
                target.parentFile!!.mkdirs()
                val temp = File(target.parentFile, "." + target.name + ".tmp")
                try {
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            total += n
                            require(total <= 192L * 1024 * 1024) { "runtime_size" }
                            output.write(buffer, 0, n)
                        }
                    }
                    check(temp.setWritable(false, false))
                    if (entry.name == "bin/sh" || entry.name.endsWith("/ld-linux-aarch64.so.1")) check(temp.setExecutable(true, true))
                    check(temp.renameTo(target))
                } finally { temp.delete() }
            }
        }
    }
}
