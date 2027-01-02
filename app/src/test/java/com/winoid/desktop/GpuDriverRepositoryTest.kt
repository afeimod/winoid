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

class GpuDriverRepositoryTest {
    private fun archive(name: String): ByteArrayInputStream {
        val elf = ByteArray(256)
        byteArrayOf(127,69,76,70,2,1).copyInto(elf)
        ByteBuffer.wrap(elf).order(ByteOrder.LITTLE_ENDIAN).apply { putShort(16,3); putShort(18,183) }
        return ByteArrayInputStream(ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                for ((path, bytes) in listOf("meta.json" to """{"libraryName":"vulkan.test.so","name":"$name"}""".toByteArray(), "vulkan.test.so" to elf)) {
                    zip.putNextEntry(ZipEntry(path)); zip.write(bytes); zip.closeEntry()
                }
            }
        }.toByteArray())
    }
    private fun withRepository(test: (GpuDriverRepository, File) -> Unit) {
        val root = Files.createTempDirectory("gpu-store-").toFile()
        try { test(GpuDriverRepository(root, 30), root) } finally { root.deleteRecursively() }
    }
    @Test fun installedDriversCanBeSelectedWithoutDeletingAnInUseLibrary() = withRepository { repo, _ ->
        assertNull(repo.customDriver())
        val first = repo.install(archive("First")); val old = repo.customDriver()!!
        val second = repo.install(archive("Second"))
        assertEquals(2, second.getJSONArray("drivers").length())
        assertNotEquals(first.getString("selectedId"), second.getString("selectedId"))
        assertTrue(old.isFile)
        repo.select(first.getString("selectedId"))
        assertEquals(old, repo.customDriver())
        assertEquals("First", repo.state().getString("name"))
    }
    @Test fun invalidInstallOrSelectionPreservesTheWorkingDriver() = withRepository { repo, root ->
        repo.install(archive("Working")); val before = repo.customDriver()
        assertThrows(Exception::class.java) { repo.install(ByteArrayInputStream(byteArrayOf(1,2,3))) }
        assertEquals(before, repo.customDriver())
        assertThrows(Exception::class.java) { repo.select("../../outside") }
        assertEquals(before, repo.customDriver())
        assertFalse(root.listFiles()!!.any { it.name.startsWith("stage-") })
    }
    @Test fun selectingAndroidSystemPreservesInstalledDriversAndClearsTheCustomSelection() = withRepository { repo, root ->
        val installed = repo.install(archive("Custom"))
        val library = repo.customDriver()!!
        repo.select("system")
        assertNull(repo.selection())
        assertNull(GpuDriverRepository(root, 30).customDriver())
        assertTrue(library.isFile)
        repo.select(installed.getString("selectedId"))
        assertEquals(library, repo.customDriver())
    }
    @Test fun brokenSelectionDoesNotBreakRuntimeStatus() = withRepository { repo, root ->
        File(root,"selected.json").writeText("corrupt")
        assertNull(repo.customDriver())
        assertTrue(repo.state().isNull("selectedId"))
        assertEquals(0, repo.state().getJSONArray("drivers").length())
    }
    @Test fun installsProvidedTurnipTarZstdThroughTheRepository() = withRepository { repo, root ->
        val reference=File("../adrenotools-Turnip_Gen8_V37.tzst")
        org.junit.Assume.assumeTrue("Local user-provided reference archive",reference.isFile)
        val state=reference.inputStream().use { repo.install(it) }
        assertEquals("Turnip Gen8 V37",state.getString("name"))
        val selected=repo.customDriver()!!
        assertEquals("libvulkan_freedreno.so",selected.name)
        assertEquals(13896584L,selected.length())
        GpuDriverPackage.validateElf(selected.readBytes())
        assertEquals(selected,GpuDriverRepository(root,30).customDriver())
        repo.install(archive("Another driver"))
        repo.select(state.getString("selectedId"))
        assertEquals(selected,repo.customDriver())
    }
    @Test fun bundledWrapperIsRegisteredOnceWithoutChangingExistingSelection() = withRepository { repo, root ->
        val source = File("../third_party/wrapper-deps/wrapper-v2.tzst")
        val manifest = org.json.JSONObject(File("../third_party/wrapper-deps/builtin-wrapper.json").readText())
        val hash = manifest.getString("archiveSha256")
        val libraryHash = manifest.getString("librarySha256")
        repo.install(archive("User selection"))
        val selected = repo.selection()
        repo.ensureBundled(hash, libraryHash, "Vulkan Wrapper") { source.inputStream() }
        assertEquals(selected, repo.selection())
        assertEquals(2, repo.state().getJSONArray("drivers").length())
        val id = hash.take(32)
        assertEquals("wrapper", repo.installedSelection(id).loader)
        assertEquals(selected, repo.selection())
        val wrapper = repo.installedSelection(id)
        assertEquals("1.3.289", WineVulkanDriver.manifest(wrapper.packageDirectory, wrapper.file, wrapper.file.path)
            .getJSONObject("ICD").getString("api_version"))
        val data = org.json.JSONObject(File(root, "$id/meta.json").readText())
        assertTrue(data.getBoolean("builtIn"))
        GpuDriverRepository(root, 30).ensureBundled(hash, libraryHash, "Vulkan Wrapper") { error("Must reuse the installed driver") }
        repo.select(id)
        assertEquals("wrapper", repo.selection()!!.loader)
        assertEquals(libraryHash, repo.selection()!!.sha256)
        assertEquals("Vulkan Wrapper", repo.state().getString("name"))
        assertTrue(selected!!.file.isFile)
    }
    @Test fun bundledArchiveIntegrityFailurePreservesSelectionAndLeavesNoInstall() = withRepository { repo, root ->
        repo.install(archive("Working"))
        val before = repo.selection()
        assertThrows(IllegalArgumentException::class.java) {
            repo.ensureBundled("a".repeat(64), "b".repeat(64), "Broken") { archive("Wrong bytes") }
        }
        assertEquals(before, repo.selection())
        assertEquals(1, repo.state().getJSONArray("drivers").length())
        assertFalse(root.listFiles()!!.any { it.name.startsWith("stage-") })
    }
    @Test fun freshRepositoryListsBundledWrapperWithoutImportOrImplicitSelection() = withRepository { repo, _ ->
        val source = File("../third_party/wrapper-deps/wrapper-v2.tzst")
        val manifest = org.json.JSONObject(File("../third_party/wrapper-deps/builtin-wrapper.json").readText())
        val hash = manifest.getString("archiveSha256")
        assertThrows(IllegalArgumentException::class.java) {
            repo.ensureBundled(hash, "b".repeat(64), "Broken library pin") { source.inputStream() }
        }
        assertEquals(0, repo.state().getJSONArray("drivers").length())
        repo.ensureBundled(hash, manifest.getString("librarySha256"), "Vulkan Wrapper") { source.inputStream() }
        assertNull(repo.selection())
        val entry = repo.state().getJSONArray("drivers").getJSONObject(0)
        assertTrue(entry.getBoolean("builtIn"))
        assertEquals("wrapper", entry.getString("loader"))
        assertEquals(hash.take(32), entry.getString("id"))
    }
    @Test fun importsAllFourProvidedWrapperArchivesAndKeepsSelectionSnapshots() = withRepository { repo, root ->
        val inputs=listOf("wrapper.tzst","wrapper-v2.tzst","wrapper-original.tzst","libvulkan_wrapper.tzst").map { File("../$it") }
        org.junit.Assume.assumeTrue("Local user-provided wrapper archives",inputs.all { it.isFile })
        val hashes=mutableListOf<String>()
        val selections=inputs.map { input ->
            input.inputStream().use { repo.install(it) }
            repo.selection()!!.also { selected ->
                assertEquals("wrapper",selected.loader)
                hashes += selected.sha256
                assertEquals("libvulkan_wrapper.so",selected.file.name)
                assertTrue(GpuDriverElf.inspect(selected.file.readBytes()).needed.contains("libxcb.so"))
                assertEquals(selected,GpuDriverRepository(root,30).selection())
            }
        }
        assertEquals(4,repo.state().getJSONArray("drivers").length())
        assertEquals(3,hashes.toSet().size)
        assertEquals(hashes[1],hashes[3])
        assertEquals("wrapper",repo.state().getString("loader"))
        for (selected in selections) {
            repo.select(selected.id)
            assertEquals(selected,repo.selection())
            assertTrue(selections.all { it.file.isFile })
        }
    }
}
