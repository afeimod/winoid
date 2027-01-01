package com.winoid.desktop

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** LinBox's Bionic runtime uses Android's linker and its real private prefix. */
internal object BionicWineEnvironment {
    fun declared(game: File) = File(game, "bionic-runtime.json").isFile

    internal fun isBionicExecutable(file: File): Boolean = runCatching {
        RandomAccessFile(file, "r").use { input ->
            val header = ByteArray(64).also(input::readFully)
            val bytes = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            if (!header.copyOfRange(0, 6).contentEquals(byteArrayOf(127, 69, 76, 70, 2, 1)) || bytes.getShort(18).toInt() != 183) return false
            val offset = bytes.getLong(32)
            val size = bytes.getShort(54).toInt() and 0xffff
            val count = bytes.getShort(56).toInt() and 0xffff
            if (size != 56 || count !in 1..128 || offset < 64 || offset > input.length() - count * 56L) return false
            repeat(count) { index ->
                input.seek(offset + index * size)
                val program = ByteBuffer.wrap(ByteArray(56).also(input::readFully)).order(ByteOrder.LITTLE_ENDIAN)
                if (program.getInt(0) == 3) {
                    val start = program.getLong(8)
                    val length = program.getLong(32)
                    if (length !in 1..128 || start < 0 || start > input.length() - length) return false
                    input.seek(start)
                    return ByteArray(length.toInt()).also(input::readFully).toString(Charsets.UTF_8) == "/system/bin/linker64\u0000"
                }
            }
            false
        }
    }.getOrDefault(false)

    fun identity(game: File): String {
        val manifest = JSONObject(File(game, "bionic-runtime.json").readText())
        require(manifest.getInt("schema") == 1 && manifest.getString("libc") == "bionic" &&
            manifest.getString("arch") == "arm64ec" && manifest.getInt("api") == 28 &&
            manifest.getString("prefix") == "/data/data/com.winoid/files/rootfs/usr") { "wine_bionic_package" }
        return manifest.getString("sha256").also { require(it.matches(Regex("[a-f0-9]{64}"))) { "wine_bionic_package" } }
    }

    @Synchronized fun prepare(context: Context, game: File): File {
        require(Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a") && Build.VERSION.SDK_INT >= 28) { "wine_bionic_android9" }
        val pin = identity(game)
        val manifest = JSONObject(File(game, "bionic-runtime.json").readText())
        val root = File(context.filesDir, "rootfs")
        val previous = File(context.filesDir, "rootfs-bionic-previous")
        if (!root.exists() && previous.exists()) check(previous.renameTo(root))
        val loader = File(root, "usr/opt/lib/wine/aarch64-unix/wine")
        val legacyLoader = File(root, "usr/opt/bin/wine")
        if (File(root, ".winoid-bionic").takeIf { it.isFile }?.readText() != pin ||
            !(isBionicExecutable(loader) || isBionicExecutable(legacyLoader))) {
            val bytes = manifest.getLong("unpackedSize")
            require(bytes in 1..(8L * 1024 * 1024 * 1024) && context.filesDir.usableSpace > bytes + 256L * 1024 * 1024) { "linux_storage" }
            val stage = File(context.filesDir, "rootfs-bionic-stage")
            LinuxRuntimeImage.deleteTree(stage)
            try {
                LinuxRuntimeImage.extract(stage, File(game, "bionic-rootfs.tar.zst"), pin, bytes)
                require(isBionicExecutable(File(stage, "usr/opt/lib/wine/aarch64-unix/wine")) ||
                    isBionicExecutable(File(stage, "usr/opt/bin/wine"))) { "wine_bionic_package" }
                File(stage, ".winoid-bionic").writeText(pin)
                LinuxRuntimeImage.deleteTree(previous)
                if (root.exists()) check(root.renameTo(previous))
                if (!stage.renameTo(root)) {
                    previous.renameTo(root)
                    error("wine_bionic_install")
                }
                LinuxRuntimeImage.deleteTree(previous)
            } finally { LinuxRuntimeImage.deleteTree(stage) }
        }
        File(root, "usr/tmp").mkdirs()
        // NDK path patches refer to prefix/bin/sh; Android owns the shell.
        val shell = File(root, "usr/bin/sh")
        shell.parentFile!!.mkdirs()
        if (!shell.exists()) {
            java.nio.file.Files.deleteIfExists(shell.toPath())
            android.system.Os.symlink("/system/bin/sh", shell.path)
        }
        val machineId = File(Arm64Environment.base(context), "bionic-machine-id")
        machineId.parentFile!!.mkdirs()
        if (!machineId.isFile || !machineId.readText().trim().matches(Regex("[a-f0-9]{32}"))) {
            machineId.writeText(java.util.UUID.randomUUID().toString().replace("-", "") + "\n")
        }
        File(root, "usr/etc/machine-id").apply { parentFile!!.mkdirs(); writeText(machineId.readText()) }
        Arm64Environment.x11SocketDirectory(context).mkdirs()
        return root
    }

    fun environment(context: Context, root: File, game: File, profile: File): Map<String, String> = mapOf(
        "HOME" to profile.path, "TMPDIR" to File(root, "usr/tmp").path,
        "XDG_RUNTIME_DIR" to File(root, "usr/tmp").path,
        "WINOID_LINUX_NATIVE" to context.applicationInfo.nativeLibraryDir,
        "WINOID_BIONIC_ROOT" to root.path, "WINOID_APP_DIR" to game.path,
        "WINOID_RUNTIME_ABI" to "bionic-aarch64", "WINOID_WINE_SHELL" to "/system/bin/sh",
        "WINOID_LINUX_X11_SOCKET_DIR" to Arm64Environment.x11SocketDirectory(context).path,
        "PATH" to "/system/bin", "DISPLAY" to ":13", "LANG" to "zh_CN.UTF-8"
    )
}
