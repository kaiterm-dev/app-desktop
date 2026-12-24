package dev.kaiterm.desktop

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopSyncStateRefreshLockTest {
    @Test
    fun concurrentRefreshesAreSerializedAndBothComplete() = runBlocking {
        val directory = Files.createTempDirectory("kaiterm-refresh-lock-test")
        val state = DesktopSyncState(directory, LocalSettingsSecrets { ByteArray(32) { 7 } })
        val concurrentRunners = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val completed = AtomicInteger(0)

        suspend fun run() = state.withRefreshLock("stale-token") {
            val current = concurrentRunners.incrementAndGet()
            maxConcurrent.updateAndGet { existing -> maxOf(existing, current) }
            delay(50)
            concurrentRunners.decrementAndGet()
            completed.incrementAndGet()
        }

        val first = async { run() }
        val second = async { run() }
        first.await()
        second.await()

        assertEquals(1, maxConcurrent.get(), "both callers ran their block at the same time, so the lock did not serialize them")
        assertEquals(2, completed.get())
    }
}
