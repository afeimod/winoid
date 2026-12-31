package com.winoid.desktop

import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Streaming verification keeps the full archive out of the Android heap. */
internal object MinecraftPackage {
    fun extract(archive: File, stage: File, expectedHash: String, expectedSize: Long, unpackedSize: Long) {
        require(archive.length() == expectedSize) { "minecraft_wrong_package" }
        val hash = MessageDigest.getInstance("SHA-256")
        archive.inputStream().buffered().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; hash.update(buffer, 0, n) }
        }
        require(hash.digest().joinToString("") { "%02x".format(it) } == expectedHash) { "minecraft_wrong_package" }
        stage.deleteRecursively(); check(stage.mkdirs())
        try {
            var total = 0L
            ZipInputStream(archive.inputStream().buffered(256 * 1024)).use { zip ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    require(!entry.isDirectory && !entry.name.startsWith("/")) { "minecraft_wrong_package" }
                    val target = File(stage, entry.name)
                    require(target.canonicalPath.startsWith(stage.canonicalPath + "/")) { "minecraft_wrong_package" }
                    require(!target.exists()) { "minecraft_wrong_package" }
                    target.parentFile!!.mkdirs()
                    target.outputStream().use { output ->
                        while (true) {
                            val n = zip.read(buffer); if (n < 0) break
                            total += n
                            require(total <= unpackedSize) { "minecraft_wrong_package" }
                            output.write(buffer, 0, n)
                        }
                    }
                    if (entry.name == "launcher" || entry.name.startsWith("java/bin/")) check(target.setExecutable(true, true))
                }
            }
            require(total == unpackedSize) { "minecraft_wrong_package" }
            File(stage, ".ready").writeText(expectedHash)
        } catch (error: Exception) { stage.deleteRecursively(); throw error }
    }
}
