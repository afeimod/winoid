package com.winoid.desktop

import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

internal data class LinuxApeConfig(val entry: String, val args: List<String>, val display: String,
    val renderer: String, val sha256: String, val size: Long, val unpackedSize: Long, val nativeTexture: Boolean = false,
    val displayChoice: Boolean = false, val directMesa: Boolean = false, val bionic: Boolean = false) {
    companion object {
        fun parse(value: JSONObject): LinuxApeConfig {
            require(value.optString("type") == "linux-arm64" && value.optString("resource") == "linux.zip") { "linux_wrong_package" }
            val entry = value.getString("entry")
            require(safePath(entry) && entry.length <= 1024) { "linux_wrong_package" }
            val args = value.optJSONArray("args")?.let { a ->
                require(a.length() <= 128)
                (0 until a.length()).map { a.getString(it).also { s -> require(s.length <= 2048 && !s.contains('\u0000')) } }
            } ?: emptyList()
            require(args.sumOf { it.length } <= 8192)
            val display = value.optString("display", "x11")
            val libc = value.optString("libc", "glibc")
            require(libc in listOf("glibc", "bionic")) { "linux_wrong_package" }
            val bionic = libc == "bionic"
            require(!bionic || display == "x11") { "linux_wrong_package" }
            val renderer = value.optString("renderer", "android")
            val presentation = value.optString("presentation")
            val nativeTexture = presentation == "native-texture" && display == "terminal"
            val displayChoice = presentation == "x11-or-native" && display == "x11"
            val transport = value.optString("gpuTransport")
            require(!value.has("gpuTransport") || (bionic || displayChoice) && transport in listOf("direct", "virpipe")) { "linux_wrong_package" }
            require(display in listOf("x11", "terminal"))
            require(!value.has("presentation") || nativeTexture || displayChoice) { "linux_wrong_package" }
            require(renderer in listOf("android", "android-compat", "zink", "software") ||
                ((bionic || nativeTexture || displayChoice) && (renderer == "auto" || MinecraftRendererConfig.usesBionic(renderer))))
            val hash = value.getString("sha256")
            val size = value.getLong("size"); val unpacked = value.getLong("unpackedSize")
            require(hash.matches(Regex("[a-f0-9]{64}")) && size in 1..9007199254740991L && unpacked in 1..9007199254740991L)
            return LinuxApeConfig(entry, args, display, renderer, hash, size, unpacked, nativeTexture, displayChoice,
                (transport == "direct" || bionic && transport.isEmpty()) && !(bionic && renderer == "gles-system"), bionic)
        }
        fun safePath(path: String) = path.isNotEmpty() && !path.startsWith('/') && !path.contains('\\') &&
            !path.contains('\u0000') && path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }

    fun selectDisplay(mode: String?): LinuxApeConfig {
        require(mode == null || (displayChoice && mode in listOf("x11", "native"))) { "linux_invalid_display" }
        return if (mode == "native") copy(display = "terminal", nativeTexture = true) else this
    }

    fun gpuCandidates(): List<String> = when {
        bionic && !directMesa && renderer == "auto" -> listOf("gles-system", "zink-system")
        directMesa && renderer == "auto" -> listOf("zink", "android")
        displayChoice && renderer == "auto" -> listOf("android", "zink", "gles-system", "zink-system")
        renderer == "auto" -> listOf("gles-system", "zink-system")
        displayChoice && MinecraftRendererConfig.usesGpu(renderer) -> listOf(renderer)
        MinecraftRendererConfig.usesBionic(renderer) -> listOf(renderer)
        else -> emptyList()
    }
}

internal object LinuxApePackage {
    fun extract(archive: File, stage: File, config: LinuxApeConfig) {
        require(archive.length() == config.size) { "linux_wrong_package" }
        val hash = MessageDigest.getInstance("SHA-256")
        archive.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; hash.update(buffer, 0, n) }
        }
        require(hash.digest().joinToString("") { "%02x".format(it) } == config.sha256) { "linux_wrong_package" }
        LinuxRuntimeImage.deleteTree(stage); check(stage.mkdirs())
        try {
            var total = 0L
            ZipInputStream(archive.inputStream().buffered(256 * 1024)).use { zip ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name.removeSuffix("/")
                    require(LinuxApeConfig.safePath(name)) { "linux_wrong_package" }
                    val target = File(stage, name)
                    require(target.canonicalPath.startsWith(stage.canonicalPath + "/"))
                    if (entry.isDirectory) { target.mkdirs(); continue }
                    require(!target.exists()) { "linux_wrong_package" }
                    target.parentFile!!.mkdirs()
                    target.outputStream().use { output ->
                        while (true) {
                            val n = zip.read(buffer); if (n < 0) break
                            total += n; require(total <= config.unpackedSize) { "linux_wrong_package" }
                            output.write(buffer, 0, n)
                        }
                    }
                    check(target.setExecutable(true, true))
                }
            }
            require(total == config.unpackedSize && File(stage, config.entry).isFile) { "linux_wrong_package" }
            File(stage, ".winoid-package").writeText(config.sha256)
        } catch (error: Exception) { LinuxRuntimeImage.deleteTree(stage); throw error }
    }
}
