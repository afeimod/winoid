package com.winoid.desktop

import org.json.JSONObject
import com.github.luben.zstd.ZstdInputStream
import com.github.luben.zstd.util.Native
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream

/** Bound driver extraction and record ARM64 libc compatibility without rewriting code. */
internal object GpuDriverPackage {
    private const val MAX_FILE_BYTES = 64L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 128L * 1024 * 1024
    // Includes tar headers and padding; also bounds hidden PAX/GNU metadata.
    private const val MAX_ARCHIVE_BYTES = MAX_TOTAL_BYTES + 1024 * 1024
    private fun bounded(input: InputStream) = object : FilterInputStream(input) {
        private var remaining = MAX_ARCHIVE_BYTES
        override fun read(): Int {
            val value = super.read()
            if (value >= 0) require(remaining-- > 0) { "gpu_driver_too_large" }
            return value
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = `in`.read(buffer, offset, minOf(length.toLong(), remaining + 1).toInt())
            if (count > 0) { remaining -= count; require(remaining >= 0) { "gpu_driver_too_large" } }
            return count
        }
        override fun skip(count: Long): Long {
            // TarArchiveInputStream skips padding through this method. Count it too.
            var skipped = 0L
            val buffer = ByteArray(8192)
            while (skipped < count) {
                val n = read(buffer, 0, minOf(buffer.size.toLong(), count - skipped).toInt())
                if (n < 0) break
                skipped += n
            }
            return skipped
        }
    }
    data class Driver(val library: String, val name: String, val minApi: Int, val loader: String)
    fun libraryFile(destination: File, name: String): File {
        require(name.matches(Regex("(?:usr/lib/)?[A-Za-z0-9_.+-]+\\.so"))) { "gpu_driver_library_missing" }
        return File(destination, name).also { require(it.isFile) { "gpu_driver_library_missing" } }
    }
    fun extract(input: InputStream, destination: File, api: Int): Driver {
        check(!destination.exists())
        check(destination.mkdirs())
        try {
            var total=0L; var count=0
            val names=mutableSetOf<String>()
            fun extractEntry(rawName: String, directory: Boolean, source: InputStream) {
                require(++count<=128) { "gpu_driver_too_large" }
                val name=rawName.removePrefix("./").trimEnd('/')
                if (directory && (name.isEmpty() || name == ".")) {
                    require(rawName == "./") { "gpu_driver_invalid_path" }
                    return
                }
                require(name.isNotBlank() && !name.startsWith(47.toChar()) && 92.toChar() !in name && 0.toChar() !in name &&
                    name.split('/').none { it==".." || it=="." } && names.add(name)) { "gpu_driver_invalid_path" }
                val target=File(destination,name)
                require(target.canonicalPath.startsWith(destination.canonicalPath+File.separator)) { "gpu_driver_invalid_path" }
                if (directory) { check(target.mkdirs() || target.isDirectory); return }
                check(target.parentFile!!.mkdirs() || target.parentFile!!.isDirectory)
                var bytes=0L
                target.outputStream().use { output ->
                    val buffer=ByteArray(65536)
                    while (true) {
                        val n=source.read(buffer); if(n<0)break
                        bytes+=n; total+=n
                        require(bytes<=MAX_FILE_BYTES && total<=MAX_TOTAL_BYTES) { "gpu_driver_too_large" }
                        output.write(buffer,0,n)
                    }
                }
                target.setReadable(true,true); target.setWritable(true,true)
            }
            bounded(input).buffered().use { archive ->
                archive.mark(4)
                val magic=ByteArray(4)
                var size=0
                while (size<magic.size) {
                    val value=archive.read(); if (value<0) break
                    magic[size++]=value.toByte()
                }
                archive.reset()
                when {
                    size==4 && magic.contentEquals(byteArrayOf(0x50,0x4b,3,4)) -> ZipInputStream(archive).use { zip ->
                        while (true) {
                            val entry=zip.nextEntry ?: break
                            extractEntry(entry.name,entry.isDirectory,zip)
                        }
                    }
                    size==4 && magic.contentEquals(byteArrayOf(0x28,0xb5.toByte(),0x2f,0xfd.toByte())) -> {
                        try { Native.load() }
                        catch (error: LinkageError) { throw IllegalArgumentException("gpu_driver_decoder_unavailable",error) }
                        TarArchiveInputStream(bounded(ZstdInputStream(archive))).use { tar ->
                            while (true) {
                                val entry=tar.nextTarEntry ?: break
                                require((entry.isFile || entry.isDirectory) && !entry.isSymbolicLink && !entry.isLink &&
                                    !entry.isSparse && tar.canReadEntryData(entry)) { "gpu_driver_invalid_entry" }
                                require(entry.size in 0..MAX_FILE_BYTES) { "gpu_driver_too_large" }
                                extractEntry(entry.name,entry.isDirectory,tar)
                            }
                        }
                    }
                    else -> throw IllegalArgumentException("gpu_driver_archive_unsupported")
                }
            }
            val metadata=File(destination,"meta.json")
            val inferred = !metadata.exists()
            val json = if (inferred) {
                val candidates = listOf("libvulkan_wrapper.so", "usr/lib/libvulkan_wrapper.so")
                    .filter { File(destination, it).isFile }
                require(candidates.size == 1) { "gpu_driver_metadata_missing" }
                JSONObject().put("libraryName", candidates.single()).put("name", "Vulkan Wrapper").put("minApi", 28)
            } else {
                require(metadata.isFile && metadata.length()<=65536) { "gpu_driver_metadata_missing" }
                JSONObject(metadata.readText())
            }
            val library=json.getString("libraryName")
            val primary = libraryFile(destination, library)
            val primaryBytes = primary.readBytes()
            val minApi=maxOf(28,json.optInt("minApi",28))
            require(isGlibc(primaryBytes) || api>=minApi) { "gpu_driver_android_version" }
            val libraries=destination.walkTopDown().filter { it.isFile && ".so" in it.name }.toList()
            require(libraries.isNotEmpty()) { "gpu_driver_library_missing" }
            libraries.filter { it != primary }.forEach { validateElf(it.readBytes(), bionicOnly = false) }
            val info = GpuDriverElf.inspect(primaryBytes, bionicOnly = false)
            val wrapper = "vk_icdGetInstanceProcAddr" in info.exports && "vkGetInstanceProcAddr" !in info.exports
            require(!inferred || wrapper) { "gpu_driver_wrapper_entry_missing" }
            val loader = if (isGlibc(primaryBytes)) "glibc" else if (wrapper) "wrapper" else "adrenotools"
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(primaryBytes)
                .joinToString("") { "%02x".format(it) }
            if (inferred) json.put("name", "Vulkan Wrapper · " + hash.take(12))
            // These fields are derived from the actual ELF, never trusted from the archive.
            json.put("loader", loader).put("sha256", hash).put("needed", org.json.JSONArray(info.needed))
            metadata.writeText(json.toString())
            return Driver(library,json.optString("name",library).take(160),minApi,loader)
        } catch(error: Exception) { destination.deleteRecursively(); throw error }
    }

    private fun isGlibc(data: ByteArray): Boolean {
        val text = String(data, Charsets.ISO_8859_1)
        return text.contains("libc.so.6\u0000") || text.contains("ld-linux-aarch64.so.1\u0000") || text.contains("GLIBC_2.")
    }

    fun validateElf(data: ByteArray, bionicOnly: Boolean = true) {
        require(data.size>=64 && data[0]==0x7f.toByte() && data[1]=='E'.code.toByte() &&
            data[2]=='L'.code.toByte() && data[3]=='F'.code.toByte() && data[4]==2.toByte() && data[5]==1.toByte()) { "gpu_driver_elf64_required" }
        val b=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        require(b.getShort(18).toInt()==183 && b.getShort(16).toInt()==3) { "gpu_driver_arm64_required" }
        require(!bionicOnly || !isGlibc(data)) { "gpu_driver_bionic_required" }
    }
}
