package dev.latent.link

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** How long the steps of earlier connects took, for each camera. */
interface ConnectHistory {
    fun load(camera: String, step: WifiStep): List<Duration>
    fun save(camera: String, step: WifiStep, durations: List<Duration>)
    fun forget(camera: String)
}

class PreferencesConnectHistory(context: Context) : ConnectHistory {
    private val preferences by lazy { context.getSharedPreferences("connect_times", Context.MODE_PRIVATE) }

    override fun load(camera: String, step: WifiStep): List<Duration> =
        preferences.getString(key(camera, step), null).orEmpty().split(',')
            .mapNotNull { it.toLongOrNull()?.milliseconds }

    override fun save(camera: String, step: WifiStep, durations: List<Duration>) =
        preferences.edit { putString(key(camera, step), durations.joinToString(",") { "${it.inWholeMilliseconds}" }) }

    override fun forget(camera: String) = preferences.edit { WifiStep.entries.forEach { remove(key(camera, it)) } }

    private fun key(camera: String, step: WifiStep) = "$camera ${step.name}"
}

/**
 * How far along connecting is, judged by how long each step took the last few times. Follows
 * [CameraLink.state] from the outside, so it works the same for every link.
 */
class ConnectProgress(
    private val link: CameraLink,
    private val history: ConnectHistory,
    scope: CoroutineScope,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val timing: (String) -> Unit = {},
) {
    private val _estimate = MutableStateFlow<ConnectEstimate?>(null)

    /** Null while not connecting, and when there is no honest way to tell. */
    val estimate: StateFlow<ConnectEstimate?> = _estimate.asStateFlow()

    private class Attempt(val camera: String, var step: WifiStep, var since: TimeMark) {
        val took = LinkedHashMap<WifiStep, Duration>()

        /** Of this step and the ones to come; null if one of them has never been timed. */
        var expected: Map<WifiStep, Duration>? = null

        /** It depends on somebody pressing a button, or had to start over. Says nothing about others. */
        var isOrdinary = true
    }

    private var attempt: Attempt? = null

    init {
        scope.launch { link.state.collect(::follow) }
        scope.launch {
            var last: String? = null
            link.paired.collect { paired ->
                // The camera was forgotten, or another has taken its place.
                last?.takeIf { it != paired?.address }?.let(history::forget)
                last = paired?.address
            }
        }
    }

    private fun follow(state: LinkState) {
        val current = attempt
        if (state is LinkState.WifiStarting) {
            if (current == null) begin(state.step) else advance(current, state.step)
            return
        }
        attempt = null
        _estimate.value = null
        if (current != null && state is LinkState.Wifi) {
            current.took[current.step] = current.since.elapsedNow()
            finish(current)
        }
    }

    private fun begin(step: WifiStep) {
        val camera = link.paired.value?.address ?: return
        val new = Attempt(camera, step, timeSource.markNow())
        attempt = new
        new.isOrdinary = step in TIMED
        val coming = TIMED.filter { it >= step }.associateWith { typical(history.load(camera, it)) }
        if (coming.values.all { it != null }) new.expected = coming.mapValues { it.value!! }
        show(new)
    }

    private fun advance(attempt: Attempt, step: WifiStep) {
        if (step == attempt.step) return
        attempt.took[attempt.step] = attempt.since.elapsedNow()
        if (step !in TIMED || step < attempt.step) attempt.isOrdinary = false
        // Having lost track once, coming back with a number would only be a guess dressed up.
        if (_estimate.value?.fraction() == null) attempt.expected = null
        attempt.step = step
        attempt.since = timeSource.markNow()
        show(attempt)
    }

    private fun show(attempt: Attempt) {
        val expected = attempt.expected.takeIf { attempt.isOrdinary }
        _estimate.value = expected?.let {
            val total = it.values.fold(Duration.ZERO, Duration::plus)
            val before = it.filterKeys { step -> step < attempt.step }.values.fold(Duration.ZERO, Duration::plus)
            val step = it.getValue(attempt.step)
            ConnectEstimate(start = before / total, share = step / total, expected = step, since = attempt.since)
        }
    }

    private fun finish(attempt: Attempt) {
        val steps = attempt.took.entries.joinToString { (step, took) ->
            "$step ${took.inWholeMilliseconds} ms (expected ${attempt.expected?.get(step)?.inWholeMilliseconds ?: "nothing"})"
        }
        timing("connect: $steps")
        if (!attempt.isOrdinary) return
        for ((step, took) in attempt.took) {
            history.save(attempt.camera, step, (history.load(attempt.camera, step) + took).takeLast(REMEMBERED))
        }
    }

    companion object {
        private const val REMEMBERED = 5

        /** Not [WifiStep.WaitingForCameraConfirmation]: that takes as long as it takes to press OK. */
        private val TIMED = listOf(WifiStep.AskingCamera, WifiStep.JoiningNetwork, WifiStep.Configuring)

        /**
         * The median, so that one connect with a dialog in between does not count. Of an even number
         * the longer of the middle two: being early is a nicer surprise than being late.
         */
        internal fun typical(durations: List<Duration>): Duration? =
            durations.sorted().getOrNull(durations.size / 2)?.coerceAtLeast(SHORTEST)

        private val SHORTEST = 50.milliseconds
    }
}

/** Where the indicator is during one step: it fills the [share] after [start] as time goes by. */
class ConnectEstimate(
    private val start: Double,
    private val share: Double,
    private val expected: Duration,
    private val since: TimeMark,
) {
    /**
     * How much is done, from 0 to less than 1; never falls from one call, or one step, to the next.
     * Null once the step has taken so much longer than usual that the past is no guide.
     */
    fun fraction(): Float? {
        val elapsed = since.elapsedNow()
        if (elapsed > expected * 2 + 3.seconds) return null
        return (CEILING * (start + share * within(elapsed / expected))).toFloat()
    }

    /** Keeps time with the step at first, then slows down, as nobody knows when it ends. */
    private fun within(elapsed: Double): Double {
        if (elapsed < STEADY) return elapsed
        val rest = 1 - STEADY
        return 1 - rest * rest / (elapsed - STEADY + rest)
    }

    private companion object {
        const val STEADY = 0.7

        /** A full indicator that is still there looks stuck. */
        const val CEILING = 0.96
    }
}
