package com.winoid.desktop

import android.content.Context
import com.github.luben.zstd.Zstd
import com.github.luben.zstd.ZstdInputStream
import com.github.luben.zstd.util.Native
import org.json.JSONObject
import java.io.File

/** Device regression for the Android JNI dependency missed by JVM-only tests. */
internal fun verifyAndroidLinuxImage(context: Context) {
    val library = File(context.applicationInfo.nativeLibraryDir, System.mapLibraryName("zstd-jni-1.5.6-3"))
    check(library.isFile) { "Missing packaged Android zstd JNI: $library" }
    Native.load()
    val sample = "Winoid Android zstd JNI".toByteArray()
    ZstdInputStream(Zstd.compress(sample).inputStream()).use {
        check(it.readBytes().contentEquals(sample)) { "Android JNI stream roundtrip failed" }
    }
    val workspace = File(context.cacheDir, "linux-arm64-native-check")
    LinuxRuntimeImage.deleteTree(workspace)
    check(workspace.mkdirs())
    val root = File(workspace, "image")
    val incoming = File(workspace, "archive.tar.zst")
    try {
        val manifest = JSONObject(context.assets.open("linux-arm64/runtime.json").bufferedReader().use { it.readText() })
        val archives = manifest.getJSONArray("archives")
        for (i in 0 until archives.length()) {
            val entry = archives.getJSONObject(i)
            context.assets.open("linux-arm64/" + entry.getString("file")).use { source ->
                incoming.outputStream().use { source.copyTo(it, 256 * 1024) }
            }
            check(incoming.length() == entry.getLong("size"))
            LinuxRuntimeImage.extract(root, incoming, entry.getString("sha256"), entry.getLong("unpackedSize"))
        }
        val core = File(root, manifest.getString("coreDirectory"))
        for (name in listOf("glibc", "support")) {
            Arm64RuntimeFiles.extract(core, context.assets.open("arm64-linux/$name.zip"), manifest.getJSONObject("core").getString(name))
        }
        check(File(root, "bin/bash").canExecute())
        val perl = File(root, "usr/bin/perl")
        val perlAlias = File(root, "usr/bin/perl5.38.2")
        check(perl.canExecute() && perlAlias.canExecute()) { "Perl hard-link alias lost executable permissions" }
        check(perl.readBytes().contentEquals(perlAlias.readBytes())) { "Perl hard-link alias differs from its source" }
        check(File(core, "bin/sh").canExecute())
        check(File(root, manifest.getString("graphicsDirectory") + "/lib/libGL.so.1").isFile)
        check(File(root, manifest.getString("graphicsDirectory") + "/minecraft/libglfw.so").isFile)
        val sharedFile=File(workspace,"shared-frames")
        val shared=MinecraftSharedFrames(sharedFile)
        java.io.RandomAccessFile(sharedFile,"rw").use {
            it.write(byteArrayOf(2,0,0,0))
            it.seek(4096); it.write(byteArrayOf(31,63,95,127))
        }
        val frame=shared.take(0,640,360)
        check(frame.bytes.isDirect && frame.bytes.get(0)==31.toByte() && frame.bytes.get(3)==127.toByte())
        frame.done()
        java.io.RandomAccessFile(sharedFile,"r").use { check(it.readInt()==0) { "Shared frame JNI release failed" } }
    } finally { LinuxRuntimeImage.deleteTree(workspace) }
}
