package com.winoid.desktop

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MinecraftProcessInputTest {
    private class Child(val output: OutputStream, var alive: Boolean = true) : Process() {
        var outputRequests = 0
        var destroyed = false
        override fun getOutputStream(): OutputStream { outputRequests++; return output }
        override fun getInputStream() = ByteArrayInputStream(byteArrayOf())
        override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
        override fun isAlive() = alive
        override fun waitFor() = 1
        override fun exitValue(): Int { check(!alive); return 1 }
        override fun destroy() { destroyed = true; alive = false }
    }

    @Test fun liveProcessReceivesTheLittleEndianInputPacket() {
        val bytes = ByteArrayOutputStream()
        val child = Child(bytes)
        assertTrue(MinecraftProcessInput.send(child, 12, 960, 540))
        val packet = ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(12, packet.int); assertEquals(960, packet.int); assertEquals(540, packet.int)
        assertFalse(packet.hasRemaining())
        assertFalse(child.destroyed)
    }

    @Test fun exitedProcessIsIgnoredWithoutOpeningItsClosedPipe() {
        val child = Child(ByteArrayOutputStream(), false)
        assertFalse(MinecraftProcessInput.send(child, 11, 0, 0))
        assertEquals(0, child.outputRequests)
        assertEquals(1, child.exitValue())
        assertFalse(child.destroyed)
    }

    @Test fun exitDuringAWriteOrFlushDoesNotDestroyTheProcessOrHideItsExit() {
        for (onFlush in listOf(false, true)) {
            lateinit var child: Child
            val pipe = object : OutputStream() {
                override fun write(value: Int) {
                    if (!onFlush) { child.alive = false; throw IOException("Stream closed") }
                }
                override fun flush() { child.alive = false; throw IOException("Broken pipe") }
            }
            child = Child(pipe)
            assertFalse(MinecraftProcessInput.send(child, 12, 960, 540))
            assertEquals(1, child.exitValue())
            assertFalse(child.destroyed)
        }
    }

    @Test fun programmingErrorsAreNotTreatedAsClosedPipes() {
        val pipe = object : OutputStream() {
            override fun write(value: Int) { throw IllegalStateException("unexpected error") }
        }
        assertThrows(IllegalStateException::class.java) { MinecraftProcessInput.send(Child(pipe), 1, 2, 3) }
    }
}
