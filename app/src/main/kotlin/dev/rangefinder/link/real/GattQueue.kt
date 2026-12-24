package dev.rangefinder.link.real

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Runs GATT operations one at a time, because Android drops a second one silently.
 *
 * A started operation is always waited for, even if its caller is cancelled: starting the next one
 * earlier would fail. One that never answers leaves the stack unusable, so [onStuck] must close the
 * connection.
 */
internal class GattQueue(private val onStuck: (operation: String) -> Unit) {
    private class Pending(val operation: String) {
        val reply = CompletableDeferred<ByteArray>()
    }

    private val turn = Mutex()

    @Volatile
    private var pending: Pending? = null

    @Volatile
    private var closed: String? = null

    /** @param start starts the operation; false means the stack was busy. */
    suspend fun execute(operation: String, timeout: Duration, start: () -> Boolean): ByteArray =
        turn.withLock {
            withContext(NonCancellable) {
                val current = Pending(operation)
                pending = current
                try {
                    closed?.let { throw disconnected(it) }
                    startWithRetry(operation, start)
                    withTimeoutOrNull(timeout) { current.reply.await() } ?: run {
                        onStuck(operation)
                        throw BleException(BleException.Kind.Timeout, "$operation timed out")
                    }
                } finally {
                    pending = null
                }
            }
        }

    /** Called from the GATT callback. Replies nobody waits for are ignored. */
    fun complete(operation: String, status: Int, value: ByteArray = ByteArray(0)) {
        val current = pending?.takeIf { it.operation == operation } ?: return
        if (status == 0) {
            current.reply.complete(value)
        } else {
            current.reply.completeExceptionally(
                BleException(BleException.Kind.Rejected, "$operation failed with GATT status $status"),
            )
        }
    }

    /** Fails the running operation and all later ones. */
    fun close(reason: String) {
        closed = reason
        pending?.reply?.completeExceptionally(disconnected(reason))
    }

    private suspend fun startWithRetry(operation: String, start: () -> Boolean) {
        repeat(START_ATTEMPTS) {
            if (start()) return
            delay(100.milliseconds)
            closed?.let { throw disconnected(it) }
        }
        throw BleException(BleException.Kind.Rejected, "$operation could not be started")
    }

    private fun disconnected(reason: String) = BleException(BleException.Kind.Disconnected, reason)

    private companion object {
        const val START_ATTEMPTS = 5
    }
}
