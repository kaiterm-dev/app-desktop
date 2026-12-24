package dev.kaiterm.desktop

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SerialWriterTest {
    @Test
    fun chunksArriveInOrderAndNeverOverlap() = runBlocking {
        val received = CopyOnWriteArrayList<String>()
        val active = AtomicInteger()
        val overlaps = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val writer = SerialWriter(scope, { chunk ->
            if (active.incrementAndGet() > 1) overlaps.incrementAndGet()
            // Early chunks are the slowest, so unordered writers would finish them last.
            delay((20 - String(chunk).toInt()).coerceAtLeast(0).toLong())
            received += String(chunk)
            active.decrementAndGet()
        }) { error -> throw error }
        repeat(20) { writer.write(it.toString().toByteArray()) }
        withTimeout(10_000) { while (received.size < 20) delay(10) }
        assertEquals((0 until 20).map(Int::toString), received.toList())
        assertEquals(0, overlaps.get())
        writer.close()
    }

    @Test
    fun reportsSinkFailuresInsteadOfDroppingInput() = runBlocking {
        val failure = AtomicReference<Throwable?>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val writer = SerialWriter(scope, { throw IllegalStateException("SSH channel closed") }) { failure.set(it) }

        writer.write(byteArrayOf(1))

        withTimeout(10_000) { while (failure.get() == null) delay(10) }
        assertTrue(failure.get() is IllegalStateException)
        writer.close()
    }

    @Test
    fun reportsInputBufferOverflow() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val holdSink = CompletableDeferred<Unit>()
        val failure = AtomicReference<Throwable?>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val writer = SerialWriter(scope, {
            started.complete(Unit)
            holdSink.await()
        }) { failure.set(it) }

        writer.write(byteArrayOf(0))
        started.await()
        repeat(257) { writer.write(byteArrayOf(1)) }

        withTimeout(10_000) { while (failure.get() == null) delay(10) }
        assertEquals("Terminal input buffer is full.", failure.get()?.message)
        holdSink.complete(Unit)
        writer.close()
        scope.cancel()
    }
}
