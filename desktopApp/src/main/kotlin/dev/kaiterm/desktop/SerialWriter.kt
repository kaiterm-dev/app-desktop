package dev.kaiterm.desktop

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sends byte chunks to [sink] one at a time, in the order they were written. Terminal input (a paste arrives as several
 * writes) must reach the SSH channel in order and never overlap, which separate coroutines per write do not guarantee.
 */
internal class SerialWriter(
    scope: CoroutineScope,
    private val sink: suspend (ByteArray) -> Unit,
    private val onFailure: (Throwable) -> Unit
) {
    private val queue = Channel<ByteArray>(256)
    private val stopped = AtomicBoolean(false)

    init {
        scope.launch {
            for (chunk in queue) {
                try {
                    sink(chunk)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    fail(error)
                    return@launch
                }
            }
        }
    }

    fun write(bytes: ByteArray) {
        if (stopped.get()) return
        if (!queue.trySend(bytes.copyOf()).isSuccess) fail(IllegalStateException("Terminal input buffer is full."))
    }

    fun close() {
        stopped.set(true)
        queue.close()
    }

    private fun fail(error: Throwable) {
        if (!stopped.compareAndSet(false, true)) return
        queue.close(error)
        onFailure(error)
    }
}
