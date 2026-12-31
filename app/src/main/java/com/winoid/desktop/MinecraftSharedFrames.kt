package com.winoid.desktop

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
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
    data class Frame(val bytes: ByteBuffer, val done: () -> Unit)
    fun take(slot: Int, width: Int, height: Int): Frame {
        require(slot in 0..2 && width in 640..MinecraftDisplayConfig.MAX_WIDTH && height in 360..MinecraftDisplayConfig.MAX_HEIGHT)
        check(acquire(memory,slot)) { "minecraft_shared_frame_state" }
        val offset=HEADER_SIZE+slot*SLOT_SIZE
        val bytes=memory.duplicate().apply { position(offset); limit(offset+width*height*4) }.slice()
        return Frame(bytes) { release(memory,slot) }
    }
}
