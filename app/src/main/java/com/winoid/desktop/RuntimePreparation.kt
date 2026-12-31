package com.winoid.desktop

import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor

/** One preparation shared by startup and launchers; observing it never waits for extraction. */
internal class RuntimePreparation(
    private val executor: Executor,
    private val valid: (File) -> Boolean,
    private val prepare: ((Progress) -> Unit) -> File
) {
    data class Progress(val step: String, val completed: Long = 0, val total: Long = 0)
    data class State(val phase: String = "idle", val progress: Progress = Progress("checking"),
                     val root: File? = null, val error: String = "", val detail: String = "")
    @Volatile var state = State()
        private set
    private var task: CompletableFuture<File>? = null

    @Synchronized fun start(retry: Boolean = false): CompletableFuture<File> {
        task?.let { current ->
            if (!current.isDone || state.phase == "ready" && state.root?.let { runCatching { valid(it) }.getOrDefault(false) } == true ||
                state.phase == "failed" && !retry) return current
        }
        val next = CompletableFuture<File>()
        task = next
        state = State("preparing")
        executor.execute {
            try {
                val root = prepare { state = State("preparing", it) }
                check(valid(root)) { "linux_runtime_incomplete" }
                state = State("ready", Progress("ready"), root)
                next.complete(root)
            } catch (error: Exception) { failed(next, error) }
            catch (error: LinkageError) { failed(next, error) }
        }
        return next
    }

    private fun failed(next: CompletableFuture<File>, error: Throwable) {
        val code = (error as? IllegalArgumentException)?.message?.takeIf { it.startsWith("linux_") || it == "arm64_required" }
            ?: "linux_prepare_failed"
        state = state.copy(phase = "failed", error = code, detail = error.stackTraceToString().take(16384))
        next.completeExceptionally(error)
    }

    fun await(): File = try { start(retry = true).get() }
        catch (error: ExecutionException) {
            throw IllegalArgumentException(state.error.ifBlank { "linux_prepare_failed" }, error.cause)
        }
}
