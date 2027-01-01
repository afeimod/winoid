package com.winoid.desktop

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** Fixed three-slot protocol shared with GLFW; C atomics own slot transitions. */
internal class MinecraftSharedFrames(val file: File) {
    companion object {
        const val SLOT_SIZE = MinecraftDisplayConfig.MAX_WIDTH * MinecraftDisplayConfig.MAX_HEIGHT * 4
        private const val HEADER_SIZE = 4096
        init { System.loadLibrary("winoid_gles") }
        @JvmStatic private external fun acquire(memory: ByteBuffer, slot: Int): Boolean
        @JvmStatic private external fun release(memory: ByteBuffer, slot: Int)
    }
    private val memory = RandomAccessFile(file,"rw").use {
        it.setLength((HEADER_SIZE + SLOT_SIZE * 3).toLong())
        it.channel.map(FileChannel.MapMode.READ_WRITE,0,it.length())
    }
    data class Frame(val bytes: ByteBuffer, val width: Int, val height: Int, val done: () -> Unit)
    fun take(slot: Int, width: Int, height: Int): Frame =
        checkNotNull(tryTake(slot, width, height)) { "minecraft_shared_frame_state" }
    fun tryTake(slot: Int, width: Int, height: Int): Frame? {
        require(slot in 0..2 && width in 640..MinecraftDisplayConfig.MAX_WIDTH && height in 360..MinecraftDisplayConfig.MAX_HEIGHT)
        if (!acquire(memory,slot)) return null
        return slice(slot, width, height)
    }
    fun tryTakeLinux(slot: Int, initialWidth: Int, initialHeight: Int): Frame? {
        if (!acquire(memory,slot)) return null
        // A legacy producer leaves both fields zero. Read only after acquire,
        // so a pending frame always uses the stride it was published with.
        val header = memory.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val w = header.getInt(slot*64+4)
        val h = header.getInt(slot*64+8)
        if (w == 0 && h == 0) return slice(slot, initialWidth, initialHeight)
        if (w !in 640..MinecraftDisplayConfig.MAX_WIDTH || h !in 360..MinecraftDisplayConfig.MAX_HEIGHT) {
            release(memory,slot)
            throw IllegalArgumentException("linux_invalid_frame_size")
        }
        return slice(slot, w, h)
    }
    private fun slice(slot: Int, width: Int, height: Int): Frame {
        val offset=HEADER_SIZE+slot*SLOT_SIZE
        val bytes=memory.duplicate().apply { position(offset); limit(offset+width*height*4) }.slice()
        return Frame(bytes, width, height) { release(memory,slot) }
    }
}
