package dev.rangefinder.ui.remote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * One press of the shutter, from the on-screen button or a volume key.
 *
 * A tap shoots. Holding past [holdDelay] half-presses, and then letting go shoots. Sliding off
 * cancels for good: sliding back on does nothing until the next press.
 */
internal class ShutterPress(
    private val scope: CoroutineScope,
    private val holdDelay: Duration = 200.milliseconds,
    private val onHalfPress: () -> Unit,
    private val onShoot: () -> Unit,
    private val onRelease: () -> Unit,
) {
    enum class Phase { Idle, Pressed, Held }

    /** Snapshot state, so the button can draw it. */
    var phase by mutableStateOf(Phase.Idle)
        private set

    private var hold: Job? = null

    /**
     * Starts a press. Returns false, and changes nothing, if another press is under way.
     * Only a caller that got true may go on to call [up] or [cancel].
     */
    fun down(canHalfPress: Boolean): Boolean {
        if (phase != Phase.Idle) return false
        phase = Phase.Pressed
        if (canHalfPress) {
            hold = scope.launch {
                delay(holdDelay)
                phase = Phase.Held
                onHalfPress()
            }
        }
        return true
    }

    fun up() {
        if (end() != Phase.Idle) onShoot()
    }

    fun cancel() {
        if (end() == Phase.Held) onRelease()
    }

    private fun end(): Phase {
        hold?.cancel()
        hold = null
        return phase.also { phase = Phase.Idle }
    }
}
