package com.winoid.desktop

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Versioned shared dependencies for Bionic ICDs, independent of terminal setup. */
internal object GpuDriverSupport {
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    @Synchronized fun prepare(context: Context): File {
        val manifestBytes = context.assets.open("gpu-wrapper/libraries.json").use { it.readBytes() }
        val manifest = JSONObject(String(manifestBytes, Charsets.UTF_8))
        val root = File(Arm64Environment.base(context), "gpu-wrapper-support")
        val destination = File(root, hash(manifestBytes))
        val names = manifest.keys().asSequence().toSet()
        fun valid() = names.all { name ->
            File(destination, name).let { it.isFile && hash(it.readBytes()) == manifest.getString(name) }
        }
        if (destination.isDirectory && valid()) return destination
        check(root.mkdirs() || root.isDirectory)
        val stage = File(root, "stage")
        stage.deleteRecursively()
        check(stage.mkdirs())
        try {
            val written = mutableSetOf<String>()
            ZipInputStream(context.assets.open("gpu-wrapper/libraries.zip")).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    require(name.matches(Regex("[A-Za-z0-9_.+-]+")) && name in names && written.add(name)) {
                        "gpu_driver_support_invalid"
                    }
                    val bytes = zip.readBytes()
                    require(hash(bytes) == manifest.getString(name)) { "gpu_driver_support_invalid" }
                    File(stage, name).writeBytes(bytes)
                }
            }
            require(written == names) { "gpu_driver_support_invalid" }
            destination.deleteRecursively()
            check(stage.renameTo(destination)) { "gpu_driver_support_install_failed" }
            return destination
        } finally { stage.deleteRecursively() }
    }
}
