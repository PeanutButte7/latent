package dev.rangefinder.link.real

import android.content.Context
import androidx.core.content.edit

/** The access point a camera had last time. [proven] once a request that names it has worked. */
internal data class KnownAccessPoint(val bssid: String, val frequency: Int, val proven: Boolean)

/** Remembers the camera's access point, so that Android can join it quickly and without asking. */
internal class AccessPointMemory(context: Context, private val log: LinkLog) {
    private val preferences = context.getSharedPreferences("access_point", Context.MODE_PRIVATE)

    fun load(ssid: String): KnownAccessPoint? {
        if (preferences.getBoolean(CHANGES, false) || preferences.getString(SSID, null) != ssid) return null
        return KnownAccessPoint(
            bssid = preferences.getString(BSSID, null) ?: return null,
            frequency = preferences.getInt(FREQUENCY, 0).takeIf { it > 0 } ?: return null,
            proven = preferences.getBoolean(PROVEN, false),
        )
    }

    /** Call with what Android says about the camera's network once it is joined, as often as it does. */
    fun learn(ssid: String?, bssid: String?, frequency: Int) {
        // Without the location permission Android gives a placeholder.
        if (ssid == null || bssid == null || bssid == HIDDEN || frequency <= 0) return
        val known = load(ssid)
        if (known == KnownAccessPoint(bssid, frequency, proven = true)) return
        // A camera that makes up a new address each time is not worth remembering.
        val last = preferences.getString(LAST_BSSID, null)
        val changes = preferences.getString(LAST_SSID, null) == ssid && last != null && last != bssid
        if (changes) log.log("wifi", "The camera's access point has a new address each time")
        preferences.edit {
            putString(SSID, ssid)
            putString(BSSID, bssid)
            putInt(FREQUENCY, frequency)
            putBoolean(PROVEN, known?.bssid == bssid)
            putString(LAST_SSID, ssid)
            putString(LAST_BSSID, bssid)
            putBoolean(CHANGES, changes)
        }
        log.log("wifi", "Access point learned, $frequency MHz")
    }

    /** Keeps the last address, to notice if the next one differs. */
    fun forget() = preferences.edit { remove(SSID) }

    private companion object {
        const val SSID = "ssid"
        const val BSSID = "bssid"
        const val FREQUENCY = "frequency"
        const val PROVEN = "proven"
        const val LAST_SSID = "last_ssid"
        const val LAST_BSSID = "last_bssid"
        const val CHANGES = "changes"
        const val HIDDEN = "02:00:00:00:00:00"
    }
}
