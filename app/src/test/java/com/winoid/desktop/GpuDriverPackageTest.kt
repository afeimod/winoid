package com.winoid.desktop

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import com.github.luben.zstd.ZstdOutputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants

class GpuDriverPackageTest {
    private fun elf(glibc: Boolean = false): ByteArray {
        val bytes=ByteArray(256)
        bytes[0]=0x7f; bytes[1]=69; bytes[2]=76; bytes[3]=70; bytes[4]=2; bytes[5]=1
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply { putShort(16,3); putShort(18,183) }
        if(glibc) "libc.so.6\u0000".toByteArray().copyInto(bytes,100)
        return bytes
    }
    private fun archive(vararg entries: Pair<String,ByteArray>): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { zip -> entries.forEach { (name,data) -> zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry() } }
    }.toByteArray()
    private fun metadata(minApi: Int = 26) = """{"libraryName":"vulkan.custom.so","name":"Test","minApi":$minApi}""".toByteArray()
    private fun tarArchive(vararg entries: Pair<String,ByteArray>, link: Byte? = null): ByteArray =
        ByteArrayOutputStream().also { output ->
            TarArchiveOutputStream(ZstdOutputStream(output)).use { tar ->
                entries.forEach { (name,data) ->
                    tar.putArchiveEntry(TarArchiveEntry(name).apply { size=data.size.toLong() })
                    tar.write(data); tar.closeArchiveEntry()
                }
                if (link != null) {
                    tar.putArchiveEntry(TarArchiveEntry("linked.so",link).apply { linkName="../outside.so" })
                    tar.closeArchiveEntry()
                }
            }
        }.toByteArray()
    private fun withDestination(action: (java.io.File) -> Unit) {
        val parent=Files.createTempDirectory("gpu-driver-test").toFile()
        try { action(java.io.File(parent,"driver")) } finally { parent.deleteRecursively() }
    }
    @Test fun extractsAndroidArm64DriverAndMetadata() = withDestination { dest ->
        val result=GpuDriverPackage.extract(ByteArrayInputStream(archive("meta.json" to metadata(),"vulkan.custom.so" to elf())),dest,30)
        assertEquals("vulkan.custom.so",result.library); assertEquals("Test",result.name)
        assertTrue(java.io.File(dest,result.library).readBytes().contentEquals(elf()))
    }
    @Test fun detectsTarZstdFromContentAndAcceptsDotSlashPaths() = withDestination { dest ->
        val bytes=tarArchive("./meta.json" to metadata(),"./vulkan.custom.so" to elf())
        val result=GpuDriverPackage.extract(ByteArrayInputStream(bytes),dest,30)
        assertEquals("vulkan.custom.so",result.library)
        assertArrayEquals(elf(),java.io.File(dest,result.library).readBytes())
    }
    @Test fun tarZstdRejectsTraversalAndLinksAndCleansUp() {
        val cases=listOf(
            tarArchive("../outside.so" to elf()) to "gpu_driver_invalid_path",
            tarArchive(link=TarConstants.LF_SYMLINK) to "gpu_driver_invalid_entry",
            tarArchive(link=TarConstants.LF_LINK) to "gpu_driver_invalid_entry",
            tarArchive("./meta.json" to metadata(),"meta.json" to metadata()) to "gpu_driver_invalid_path"
        )
        for ((bytes,message) in cases) withDestination { dest ->
            val error=assertThrows(IllegalArgumentException::class.java) {
                GpuDriverPackage.extract(ByteArrayInputStream(bytes),dest,30)
            }
            assertEquals(message,error.message)
            assertFalse(dest.exists())
            assertFalse(java.io.File(dest.parentFile,"outside.so").exists())
        }
    }
    @Test fun rejectsOversizedTarEntryBeforeWritingIt() = withDestination { dest ->
        val bytes=ByteArrayOutputStream().also { output ->
            ZstdOutputStream(output).use { zstd ->
                zstd.write(TarArchiveEntry("huge.so").apply { size=65L*1024*1024 }.let { entry ->
                    ByteArray(512).also { entry.writeEntryHeader(it) }
                })
            }
        }.toByteArray()
        val error=assertThrows(IllegalArgumentException::class.java) {
            GpuDriverPackage.extract(ByteArrayInputStream(bytes),dest,30)
        }
        assertEquals("gpu_driver_too_large",error.message)
        assertFalse(dest.exists())
    }
    @Test fun truncatedTarZstdDoesNotLeaveAPartialInstall() = withDestination { dest ->
        val bytes=tarArchive("meta.json" to metadata(),"vulkan.custom.so" to elf())
        assertThrows(Exception::class.java) {
            GpuDriverPackage.extract(ByteArrayInputStream(bytes.copyOf(bytes.size/2)),dest,30)
        }
        assertFalse(dest.exists())
    }
    @Test fun rejectsTraversalAndRemovesStagingFiles() = withDestination { dest ->
        try { GpuDriverPackage.extract(ByteArrayInputStream(archive("../escape.so" to elf())),dest,30); fail() }
        catch(e: IllegalArgumentException) { assertEquals("gpu_driver_invalid_path",e.message) }
        assertFalse(dest.exists()); assertFalse(java.io.File(dest.parentFile,"escape.so").exists())
    }
    @Test fun preservesGlibcDriverForDirectWineWithoutLoadingItIntoBionic() = withDestination { dest ->
        val original=elf(true)
        val result=GpuDriverPackage.extract(ByteArrayInputStream(archive("meta.json" to metadata(),"vulkan.custom.so" to original)),dest,30)
        assertEquals("glibc",result.loader)
        assertArrayEquals(original,File(dest,"vulkan.custom.so").readBytes())
        assertThrows(IllegalArgumentException::class.java) { GpuDriverPackage.validateElf(original) }
    }
    @Test fun rejectsDriverRequiringNewerAndroid() = withDestination { dest ->
        try { GpuDriverPackage.extract(ByteArrayInputStream(archive("meta.json" to metadata(35),"vulkan.custom.so" to elf())),dest,30); fail() }
        catch(e: IllegalArgumentException) { assertEquals("gpu_driver_android_version",e.message) }
    }
    @Test fun rejectsWrongArchitecture() {
        val bytes=elf(); ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putShort(18,62)
        try { GpuDriverPackage.validateElf(bytes); fail() }
        catch(e: IllegalArgumentException) { assertEquals("gpu_driver_arm64_required",e.message) }
    }
    @Test fun infersWrapperWithoutMetadataAndIgnoresSpoofedLoaderMetadata() {
        val wrapper=driverElf(listOf("libxcb.so"),listOf("vk_icdGetInstanceProcAddr"))
        for (library in listOf("libvulkan_wrapper.so","usr/lib/libvulkan_wrapper.so")) withDestination { dest ->
            val result=GpuDriverPackage.extract(ByteArrayInputStream(tarArchive(library to wrapper)),dest,30)
            assertEquals("wrapper",result.loader)
            assertEquals(library,result.library)
            val meta=org.json.JSONObject(java.io.File(dest,"meta.json").readText())
            assertEquals(64,meta.getString("sha256").length)
            assertEquals("libxcb.so",meta.getJSONArray("needed").getString(0))
        }
        withDestination { dest ->
            val fake="""{"libraryName":"vulkan.custom.so","loader":"wrapper"}""".toByteArray()
            val result=GpuDriverPackage.extract(ByteArrayInputStream(archive("meta.json" to fake,"vulkan.custom.so" to elf())),dest,30)
            assertEquals("adrenotools",result.loader)
        }
    }
    @Test fun wrapperNameAloneDoesNotMakeANonIcdLoadable() = withDestination { dest ->
        val error=assertThrows(IllegalArgumentException::class.java) {
            GpuDriverPackage.extract(ByteArrayInputStream(tarArchive("libvulkan_wrapper.so" to elf())),dest,30)
        }
        assertEquals("gpu_driver_wrapper_entry_missing",error.message)
        assertFalse(dest.exists())
    }
}
