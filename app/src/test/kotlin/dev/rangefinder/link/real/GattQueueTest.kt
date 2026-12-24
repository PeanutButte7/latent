package dev.rangefinder.link.real

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class GattQueueTest {
    private val stuck = mutableListOf<String>()
    private val started = mutableListOf<String>()
    private val queue = GattQueue(onStuck = { stuck += it })

    private suspend fun run(operation: String) =
        queue.execute(operation, 10.seconds) { started.add(operation) }

    private suspend fun failure(block: suspend () -> Unit): BleException.Kind? = try {
        block()
        null
    } catch (e: BleException) {
        e.kind
    }

    @Test
    fun `operations run one at a time in order`() = runTest {
        val first = async { run("a") }
        val second = async { run("b") }
        runCurrent()
        assertEquals(listOf("a"), started)
        queue.complete("b", 0) // Not its turn: ignored.
        queue.complete("a", 0, byteArrayOf(1))
        assertArrayEquals(byteArrayOf(1), first.await())
        runCurrent()
        assertEquals(listOf("a", "b"), started)
        assertTrue(second.isActive)
        queue.complete("b", 0)
        second.await()
    }

    @Test
    fun `cancelling a caller does not let the next operation overtake`() = runTest {
        val first = launch { run("a") }
        runCurrent()
        val second = async { run("b") }
        first.cancel()
        runCurrent()
        assertEquals(listOf("a"), started)
        queue.complete("a", 0)
        runCurrent()
        assertEquals(listOf("a", "b"), started)
        queue.complete("b", 0)
        second.await()
    }

    @Test
    fun `an operation without an answer times out and reports the connection stuck`() = runTest {
        assertEquals(BleException.Kind.Timeout, failure { run("a") })
        assertEquals(listOf("a"), stuck)
    }

    @Test
    fun `gatt errors, a busy stack and disconnects are told apart`() = runTest {
        val rejected = async { failure { run("a") } }
        runCurrent()
        queue.complete("a", 5)
        assertEquals(BleException.Kind.Rejected, rejected.await())
        assertEquals(BleException.Kind.Rejected, failure { queue.execute("b", 1.seconds) { false } })

        val interrupted = async { failure { run("c") } }
        runCurrent()
        queue.close("gone")
        assertEquals(BleException.Kind.Disconnected, interrupted.await())
        assertEquals(BleException.Kind.Disconnected, failure { run("d") })
        assertFalse("d" in started)
    }

    @Test
    fun `a briefly busy stack is retried`() = runTest {
        var tries = 0
        val result = async { queue.execute("a", 1.seconds) { ++tries == 3 } }
        advanceTimeBy(500)
        queue.complete("a", 0)
        result.await()
        assertEquals(3, tries)
    }
}
