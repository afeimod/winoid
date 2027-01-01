package com.winoid.desktop

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File

/** Receives mixed PCM from Wine's private PulseAudio pipe sink. */
internal class WineAudioStream(session: File) {
    @Volatile private var running = true
    @Volatile var bytes = 0L
        private set
    @Volatile var error = ""
        private set
    private val track: AudioTrack
    private val descriptor: java.io.FileDescriptor
    private val thread: Thread

    init {
        val pipe = File(session, "audio.fifo")
        require(!pipe.exists()) { "wine_audio_unavailable" }
        Os.mkfifo(pipe.path, 384)
        // O_CLOEXEC is supported by the Android 8.0 kernel; its SDK field was
        // added in API 27. Keep the open atomic on API 26 too.
        val closeOnExec = if (Build.VERSION.SDK_INT >= 27) OsConstants.O_CLOEXEC else 0x80000
        descriptor = Os.open(pipe.path, OsConstants.O_RDWR or OsConstants.O_NONBLOCK or closeOnExec, 0)
        try {
            val minimum = AudioTrack.getMinBufferSize(48000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            check(minimum > 0)
            track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(48000)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(minimum * 2, 19200))
                .setTransferMode(AudioTrack.MODE_STREAM).build()
            check(track.state == AudioTrack.STATE_INITIALIZED)
        } catch (failure: Exception) {
            Os.close(descriptor)
            throw IllegalArgumentException("wine_audio_unavailable", failure)
        }
        thread = kotlin.concurrent.thread(name = "WineAudio", isDaemon = true) {
            try {
                track.play()
                val buffer = ByteArray(8192)
                while (running) {
                    val count = try { Os.read(descriptor, buffer, 0, buffer.size) }
                    catch (failure: ErrnoException) {
                        if (failure.errno != OsConstants.EAGAIN) throw failure
                        0
                    }
                    if (count == 0) { Thread.sleep(4); continue }
                    var offset = 0
                    while (running && offset < count) {
                        val written = track.write(buffer, offset, count - offset, AudioTrack.WRITE_BLOCKING)
                        check(written > 0) { "AudioTrack write failed: $written" }
                        offset += written
                        bytes += written
                    }
                }
            } catch (_: InterruptedException) {
                // Session stopped.
            } catch (failure: Exception) {
                if (running) error = failure.message ?: failure.javaClass.simpleName
            } finally {
                running = false
                runCatching { Os.close(descriptor) }
                track.release()
            }
        }
    }

    fun stop() {
        running = false
        runCatching { track.pause() }
        thread.interrupt()
        thread.join(1000)
    }
}
