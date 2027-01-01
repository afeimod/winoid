package com.winoid.desktop

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads ELF dynamic metadata without loading user code into the Android app. */
internal object GpuDriverElf {
    data class Info(val needed: List<String>, val exports: Set<String>)

    fun inspect(data: ByteArray, bionicOnly: Boolean = true): Info {
        GpuDriverPackage.validateElf(data, bionicOnly)
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        fun range(offset: Long, size: Long): Int {
            require(offset >= 0 && size >= 0 && offset <= data.size.toLong() - size) { "gpu_driver_elf_invalid" }
            return offset.toInt()
        }
        val offset = b.getLong(40)
        val stride = b.getShort(58).toInt() and 0xffff
        val count = b.getShort(60).toInt() and 0xffff
        if (count == 0) return Info(emptyList(), emptySet())
        require(count <= 4096 && stride >= 64) { "gpu_driver_elf_invalid" }
        range(offset, stride.toLong() * count)
        fun section(index: Int): Int {
            require(index in 0 until count) { "gpu_driver_elf_invalid" }
            return (offset + index.toLong() * stride).toInt()
        }
        fun string(table: Int, index: Long): String {
            val start = b.getLong(table + 24)
            val size = b.getLong(table + 32)
            range(start, size)
            require(index in 0 until size) { "gpu_driver_elf_invalid" }
            val from = range(start + index, 1)
            val limit = minOf(start + size, from.toLong() + 4096).toInt()
            var end = from
            while (end < limit && data[end] != 0.toByte()) end++
            require(end < limit) { "gpu_driver_elf_invalid" }
            return String(data, from, end - from, Charsets.UTF_8)
        }
        val needed = mutableListOf<String>()
        val exports = mutableSetOf<String>()
        for (index in 0 until count) {
            val s = section(index)
            val type = b.getInt(s + 4)
            if (type != 6 && type != 11) continue // SHT_DYNAMIC / SHT_DYNSYM
            val start = b.getLong(s + 24)
            val size = b.getLong(s + 32)
            val entry = b.getLong(s + 56)
            require(entry >= (if (type == 6) 16 else 24) && size % entry == 0L) { "gpu_driver_elf_invalid" }
            range(start, size)
            val table = section(b.getInt(s + 40))
            require(b.getInt(table + 4) == 3) { "gpu_driver_elf_invalid" }
            var current = start
            while (current < start + size) {
                val p = current.toInt()
                if (type == 6 && b.getLong(p) == 1L) needed += string(table, b.getLong(p + 8))
                if (type == 11 && b.getShort(p + 6) != 0.toShort() &&
                    (data[p + 4].toInt() ushr 4 and 15) in 1..2 && (data[p + 5].toInt() and 3) in listOf(0, 3)) {
                    exports += string(table, b.getInt(p).toLong() and 0xffffffffL)
                }
                current += entry
            }
        }
        return Info(needed.distinct(), exports)
    }
}
