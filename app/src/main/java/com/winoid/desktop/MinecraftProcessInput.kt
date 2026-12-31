package com.winoid.desktop

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Input is best effort: a JVM may exit between isAlive and the pipe write. */
internal object MinecraftProcessInput {
    fun send(child: Process, op: Int, x: Int, y: Int): Boolean {
        if (!child.isAlive) return false
        return try {
            child.outputStream.apply {
                write(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putInt(op).putInt(x).putInt(y).array())
                flush()
            }
            true
        } catch (_: IOException) { false }
    }
}
