package com.winoid.desktop

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

internal fun driverElf(needed: List<String> = emptyList(), exports: List<String> = emptyList()): ByteArray {
    val data = ByteArray(4096)
    byteArrayOf(127,69,76,70,2,1).copyInto(data)
    val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    b.putShort(16,3); b.putShort(18,183); b.putLong(40,64); b.putShort(58,64); b.putShort(60,4)
    var cursor = 321
    val strings = (needed + exports).distinct().associateWith { value ->
        val index = cursor - 320
        (value + 0.toChar()).toByteArray().copyInto(data, cursor)
        cursor += value.toByteArray().size + 1
        index
    }
    b.putInt(128+4,3); b.putLong(128+24,320); b.putLong(128+32,(cursor-320).toLong())
    b.putInt(192+4,11); b.putLong(192+24,cursor.toLong()); b.putLong(192+32,24L*(exports.size+1))
    b.putInt(192+40,1); b.putLong(192+56,24)
    cursor += 24
    for (name in exports) {
        b.putInt(cursor,strings.getValue(name)); data[cursor+4]=0x12; b.putShort(cursor+6,1)
        cursor += 24
    }
    b.putInt(256+4,6); b.putLong(256+24,cursor.toLong()); b.putLong(256+32,16L*(needed.size+1))
    b.putInt(256+40,1); b.putLong(256+56,16)
    for (name in needed) { b.putLong(cursor,1); b.putLong(cursor+8,strings.getValue(name).toLong()); cursor += 16 }
    return data.copyOf(cursor+16)
}

class GpuDriverElfTest {
    @Test fun readsDefinedExportsAndNeededLibraries() {
        val info = GpuDriverElf.inspect(driverElf(listOf("libxcb.so", "libc.so"), listOf("vk_icdGetInstanceProcAddr")))
        assertEquals(listOf("libxcb.so", "libc.so"),info.needed)
        assertEquals(setOf("vk_icdGetInstanceProcAddr"),info.exports)
    }
    @Test fun rejectsOutOfBoundsSectionAndStringTables() {
        for (mutation in listOf<(ByteBuffer)->Unit>(
            { it.putLong(40,Long.MAX_VALUE) }, { it.putInt(192+40,8000) },
            { it.putLong(128+24,Long.MAX_VALUE) }, { it.putLong(256+56,0) },
            { it.putInt(it.getLong(192+24).toInt()+24,9000) }
        )) {
            val data = driverElf(listOf("libc.so"),listOf("vk_icdGetInstanceProcAddr"))
            mutation(ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN))
            assertThrows(IllegalArgumentException::class.java) { GpuDriverElf.inspect(data) }
        }
    }
    @Test fun dependenciesUseConfiguredSearchOrderAndRejectMissingTransitiveLibrary() {
        val root=Files.createTempDirectory("gpu-deps").toFile()
        try {
            val native=File(root,"native").apply { mkdir() }; val user=File(root,"user").apply { mkdir() }
            val main=File(user,"wrapper.so").apply { writeBytes(driverElf(listOf("libadrenotools.so","libc.so"))) }
            File(native,"libadrenotools.so").writeBytes(driverElf(listOf("libm.so")))
            File(user,"libadrenotools.so").writeBytes(driverElf(listOf("libbad.so")))
            GpuDriverDependencies.check(main,listOf(native,user))
            val error=assertThrows(IllegalArgumentException::class.java) {
                GpuDriverDependencies.check(main,listOf(user,native))
            }
            assertTrue(error.message!!.contains("libbad.so"))
            File(user,"libbad.so").writeBytes(driverElf(listOf("wrapper.so")))
            GpuDriverDependencies.check(main,listOf(user,native)) // cycle terminates
        } finally { root.deleteRecursively() }
    }
}
