package dev.rangefinder.link.real

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Where the phone is, for as little battery as that takes. Looks only when asked, which is when the
 * camera wants a location, and in this order: what the phone knows already, Wi-Fi and cell towers, and
 * the satellites if those cannot place it within [GOOD_ENOUGH].
 *
 * Call it from one thread.
 */
internal class GeotagFixes(
    private val source: LocationSource,
    private val clock: () -> Long,
    private val log: LinkLog,
) {
    private var held: GeoFix? = null

    /** The phone has not been carried off since [held], as far as its motion sensor can tell. */
    private var still = false
    private var movement: Job? = null
    private var looking: Job? = null

    /** Wi-Fi and cell towers were not good enough here, so until then they are not tried first. */
    private var skipCoarseUntil = 0L
    private var preciseFailures = 0
    private var preciseAt = 0L

    /** After finding nothing at all: when it is worth asking again. */
    var retryAt = 0L
        private set

    /** The last known location, unless it is too old to put into a photo. */
    val usable: GeoFix? get() = held?.takeIf { it.isWithin(LIFETIME) }

    fun forget() {
        looking?.cancel()
        movement?.cancel()
        held = null
        retryAt = 0
        skipCoarseUntil = 0
        preciseFailures = 0
        preciseAt = 0
    }

    /**
     * A location to send now, or null if there is none; then ask again at [retryAt]. An older one
     * that will still do is returned after a while if a newer one takes long, and looking goes on in [scope].
     */
    suspend fun next(scope: CoroutineScope): GeoFix? {
        if (held?.isWithin(if (still) FRESH_WHILE_STILL else FRESH) == true) return held
        if (clock() < retryAt) return usable
        val job = looking?.takeIf { it.isActive } ?: scope.launch { look(scope) }.also { looking = it }
        if (usable == null) job.join() else withTimeoutOrNull(PATIENCE) { job.join() }
        return usable
    }

    private suspend fun look(scope: CoroutineScope) {
        source.last()?.takeIf { it.isWithin(FRESH) && it.isGood }?.let { return keep(it, "known already", scope) }

        val started = clock()
        val mayBePrecise = started >= preciseAt
        var best: GeoFix? = null
        if (source.hasCoarse && !(mayBePrecise && started < skipCoarseUntil)) {
            best = find(precise = false)
            if (best?.isGood == true) return keep(best, "from Wi-Fi and cell towers", scope)
            skipCoarseUntil = started + COARSE_SKIPPED.inWholeMilliseconds
        }
        if (mayBePrecise) {
            val precise = find(precise = true)
            if (precise != null) {
                preciseFailures = 0
                return keep(precise, "from satellites", scope)
            }
            preciseAt = clock() + PRECISE_PAUSES[preciseFailures.coerceAtMost(PRECISE_PAUSES.lastIndex)].inWholeMilliseconds
            preciseFailures++
        }
        val before = usable
        // A precise location from a minute or two ago says more than a circle over half the town now.
        if (best != null && (before == null || (before.accuracyMeters ?: 0f) >= (best.accuracyMeters ?: 0f))) {
            return keep(best, "a rough one", scope)
        }
        retryAt = if (source.hasCoarse) clock() + COARSE_PAUSE.inWholeMilliseconds else preciseAt
        log.log(TAG, "No better location found; next try in ${(retryAt - clock()) / 1000} s")
    }

    private suspend fun find(precise: Boolean): GeoFix? {
        val started = clock()
        val fix = withTimeoutOrNull(LONGEST_LOOK) { source.current(precise) }?.takeIf { it.isWithin(LIFETIME) && (it.accuracyMeters ?: 0f) <= USELESS }
        val result = if (fix == null) "nothing of use" else "within ${fix.accuracyMeters?.toInt() ?: "?"} m"
        log.log(TAG, "Looked with ${if (precise) "satellites" else "Wi-Fi and cell towers"} for ${clock() - started} ms: $result")
        return fix
    }

    private fun keep(fix: GeoFix, origin: String, scope: CoroutineScope) {
        log.log(TAG, "New location, $origin")
        held = fix
        retryAt = 0
        movement?.cancel()
        movement = scope.launch {
            still = true
            try {
                source.awaitMovement()
            } finally {
                // Also when nobody watches any more.
                if (held === fix) still = false
            }
        }
    }

    /** Not from the future either: the phone's clock may have been set back. */
    private fun GeoFix.isWithin(limit: Duration) = clock() - measuredMillis in 0 until limit.inWholeMilliseconds

    /** One without a radius comes from a receiver that has nothing better. */
    private val GeoFix.isGood get() = (accuracyMeters ?: 0f) <= GOOD_ENOUGH

    companion object {
        private const val TAG = "geo"

        /** Metres. */
        const val GOOD_ENOUGH = 30f
        const val USELESS = 500f

        /** With a camera that asks every 10 s, no location is then older than a minute when it is sent. */
        val FRESH = 50.seconds

        /** Not for ever, in case the sensor misses that the phone is moved. */
        val FRESH_WHILE_STILL = 3.minutes
        val LIFETIME = 5.minutes

        /** How long the camera waits for a new location if there is an older one. */
        val PATIENCE = 10.seconds

        /** Android itself gives up after 30. */
        val LONGEST_LOOK = 35.seconds
        val COARSE_SKIPPED = 10.minutes
        val COARSE_PAUSE = 30.seconds

        /** Without a view of the sky the satellites are the most expensive way to learn nothing. */
        val PRECISE_PAUSES = listOf(30.seconds, 1.minutes, 2.minutes)
    }
}
