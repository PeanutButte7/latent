package dev.rangefinder.link

import dev.rangefinder.R
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Decides when geotagging that does not work is worth a warning. Knows no Android and no clock.
 *
 * A camera that is off, out of range or in Wi-Fi mode, or that has not asked yet, is never a reason. Nor is
 * it proof that something is right again, so a warning stays until its cause is known to be gone.
 */
internal class GeotagWatchdog {
    private var warned: GeotagWait? = null

    /** What to warn about at [now], or null if all is fine. The same answer again is no news. */
    fun check(state: GeotagState, now: Long): GeotagWait? {
        when (state) {
            GeotagState.Off, is GeotagState.Active -> warned = null
            is GeotagState.Waiting -> {
                if (warned?.isOverOnce(state.reason) == true) warned = null
                val patience = state.patience
                if (patience != null && now - state.sinceMillis >= patience.inWholeMilliseconds) warned = state.reason
            }
        }
        return warned
    }

    /** How long after [now] the answer changes if [state] does not; null if it stays the same. */
    fun changesIn(state: GeotagState, now: Long): Long? {
        if (state !is GeotagState.Waiting || state.reason == warned) return null
        val patience = state.patience ?: return null
        return (state.sinceMillis + patience.inWholeMilliseconds - now).coerceAtLeast(0)
    }

    companion object {
        /** Long enough for a first location, and to walk through a building or under a bridge. */
        val WITHOUT_LOCATION = 2.minutes
        const val MISSED_REQUESTS = 6

        /** What cannot work has no need to be watched for long, only for a switch flicked by mistake. */
        val IMPOSSIBLE = 15.seconds

        /** Android may freeze the app soon. A service that is just being restarted takes less than this. */
        val WITHOUT_SERVICE = 5.seconds

        /** Whether [reason] could not be the case if this still were. Otherwise only a location that gets through says so. */
        private fun GeotagWait.isOverOnce(reason: GeotagWait) = when (this) {
            GeotagWait.Service -> reason != GeotagWait.Service && reason != GeotagWait.Wifi
            GeotagWait.LocationPermission, GeotagWait.LocationOff, GeotagWait.Background ->
                reason == GeotagWait.Request || reason == GeotagWait.Fix || reason == GeotagWait.Refused
            else -> false
        }

        /** Null for what is not a problem. */
        private val GeotagState.Waiting.patience: Duration?
            get() = when (reason) {
                GeotagWait.Camera, GeotagWait.Wifi, GeotagWait.Request -> null
                GeotagWait.Fix, GeotagWait.Refused -> maxOf(WITHOUT_LOCATION, interval * MISSED_REQUESTS)
                GeotagWait.LocationPermission, GeotagWait.LocationOff, GeotagWait.Background -> IMPOSSIBLE
                GeotagWait.Service -> WITHOUT_SERVICE
            }
    }
}

/** What to tell the user about it. */
internal val GeotagWait.problem: Int
    get() = when (this) {
        GeotagWait.LocationPermission -> R.string.link_geotag_problem_permission
        GeotagWait.LocationOff -> R.string.link_geotag_problem_off
        GeotagWait.Background -> R.string.link_geotag_problem_background
        GeotagWait.Service -> R.string.link_geotag_problem_service
        GeotagWait.Refused -> R.string.link_geotag_problem_refused
        else -> R.string.link_geotag_problem_fix
    }
