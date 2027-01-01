package com.winoid.desktop

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BionicWineEnvironmentTest {
    @get:Rule val temp = TemporaryFolder()

    private fun executable(interpreter: String, machine: Int = 183): java.io.File {
        val data = ByteArray(256)
        byteArrayOf(127, 69, 76, 70, 2, 1).copyInto(data)
        val bytes = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        bytes.putShort(18, machine.toShort())
        bytes.putLong(32, 64)
        bytes.putShort(54, 56)
        bytes.putShort(56, 1)
        bytes.putInt(64, 3)
        bytes.putLong(72, 128)
        val path = (interpreter + '\u0000').toByteArray()
        bytes.putLong(96, path.size.toLong())
        path.copyInto(data, 128)
        return temp.newFile().also { it.writeBytes(data) }
    }

    @Test fun loaderMustUseAndroidLinkerAndArm64Elf() {
        assertTrue(BionicWineEnvironment.isBionicExecutable(executable("/system/bin/linker64")))
        assertFalse(BionicWineEnvironment.isBionicExecutable(executable("/lib/ld-linux-aarch64.so.1")))
        assertFalse(BionicWineEnvironment.isBionicExecutable(executable("/system/bin/linker64", 62)))
        assertFalse(BionicWineEnvironment.isBionicExecutable(temp.newFile().apply { writeText("#!/bin/sh\n") }))
    }
}
