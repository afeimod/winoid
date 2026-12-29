package com.winoid.desktop

import android.app.Instrumentation
import android.graphics.RectF
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.ParcelFileDescriptor
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal fun verifyPvzGpuStartupWithoutDrawing(instrumentation: Instrumentation) {
    repeat(2) {
        lateinit var output: PvzGpuSurface
        lateinit var host: RemoteOverlayHost
        instrumentation.runOnMainSync {
            output = PvzGpuSurface(instrumentation.targetContext)
            host = RemoteOverlayHost(instrumentation.targetContext) { }
            host.setPage(output.view)
            val bounds = RectF(0f, 0f, 640f, 480f)
            host.applyLayout(bounds, bounds, listOf(bounds), visible = true, isTrackpad = false,
                x = 0f, y = 0f, showCursor = false)
            check(!output.view.isAttachedToWindow)
            check(output.view.isAvailable && output.surface.isValid) { "GPU startup waits for an occluded view to draw" }
        }
        val address = "winoid-gpu-test-" + UUID.randomUUID()
        val result = CompletableFuture<Int>()
        LocalServerSocket(address).use { server ->
            val renderer = thread(name = "PvzGpuStartupCheck") {
                try {
                    server.accept().use { peer ->
                        ParcelFileDescriptor.dup(peer.fileDescriptor).use { descriptor ->
                            result.complete(NativeGles.render(descriptor.fd, output.surface, false))
                        }
                    }
                } catch (error: Throwable) { result.completeExceptionally(error) }
            }
            try {
                LocalSocket().use { client ->
                    client.soTimeout = 5000
                    client.connect(LocalSocketAddress(address))
                    client.outputStream.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(10000).putInt(0).array())
                    client.outputStream.flush()
                    val input = DataInputStream(client.inputStream)
                    check(Integer.reverseBytes(input.readInt()) == 4)
                    check(Integer.reverseBytes(input.readInt()) == 1) { "Android EGL did not present its first frame" }
                    client.shutdownOutput()
                }
                check(result.get(5, TimeUnit.SECONDS) == 0)
            } finally {
                server.close()
                renderer.join(5000)
                instrumentation.runOnMainSync { host.setPage(null); output.close() }
            }
        }
    }
}
