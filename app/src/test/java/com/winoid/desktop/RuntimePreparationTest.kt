package com.winoid.desktop

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class RuntimePreparationTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun startupAndGameShareOneInstallationWhileProgressRemainsReadable() {
        val executor = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1); val finish = CountDownLatch(1)
        var calls = 0
        val runtime = RuntimePreparation(executor, { it.isDirectory }) { update ->
            calls++; update(RuntimePreparation.Progress("graphics", 42, 100)); entered.countDown()
            check(finish.await(3, TimeUnit.SECONDS)); temp.root
        }
        try {
            val startup = runtime.start()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            assertSame(startup, runtime.start(retry = true))
            assertEquals("preparing", runtime.state.phase)
            assertEquals(42L, runtime.state.progress.completed)
            assertFalse(startup.isDone)
            finish.countDown()
            assertEquals(temp.root, startup.get(2, TimeUnit.SECONDS))
            assertEquals(temp.root, runtime.await())
            assertEquals(1, calls)
            assertEquals("ready", runtime.state.phase)
        } finally { finish.countDown(); executor.shutdownNow() }
    }

    @Test fun failureKeepsItsStageAndCauseUntilAnExplicitRetry() {
        var calls = 0
        val runtime = RuntimePreparation(java.util.concurrent.Executor { it.run() }, { it.isDirectory }) { update ->
            calls++; update(RuntimePreparation.Progress("ubuntu", 11, 100))
            if (calls == 1) throw java.io.IOException("Permission denied while creating link")
            temp.root
        }
        val failed = runtime.start()
        assertTrue(failed.isCompletedExceptionally)
        assertEquals("failed", runtime.state.phase)
        assertEquals("ubuntu", runtime.state.progress.step)
        assertTrue(runtime.state.detail.contains("Permission denied"))
        assertSame(failed, runtime.start())
        assertEquals(1, calls)
        assertEquals(temp.root, runtime.await())
        assertEquals(2, calls)
        assertEquals("ready", runtime.state.phase)
        assertEquals("", runtime.state.error)
    }

    @Test fun decoderLinkageFailureDoesNotLeavePreparationRunningForever() {
        val runtime = RuntimePreparation(java.util.concurrent.Executor { it.run() }, { true }) {
            throw UnsatisfiedLinkError("missing JNI library")
        }
        assertTrue(runtime.start().isCompletedExceptionally)
        assertEquals("failed", runtime.state.phase)
        assertTrue(runtime.state.detail.contains("missing JNI library"))
    }

    @Test fun removedOrIncompleteRuntimeIsPreparedAgain() {
        var valid = true; var calls = 0
        val runtime = RuntimePreparation(java.util.concurrent.Executor { it.run() }, { valid }) {
            calls++; valid = true; temp.root
        }
        runtime.await(); valid = false; runtime.await()
        assertEquals(2, calls)
        assertEquals("ready", runtime.state.phase)
    }
}
