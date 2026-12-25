package dev.rangefinder.link.real

import android.content.Context
import androidx.core.content.edit

/** The access point a camera had last time. [proven] once a request that names it has worked. */
internal data class KnownAccessPoint(val bssid: String, val frequency: Int, val proven: Boolean)

/** What is remembered of the last access point seen. [changes] if its address was another the time before. */
internal data class RememberedAccessPoint(
    val ssid: String,
    val bssid: String,
    val frequency: Int,
    val proven: Boolean,
    val changes: Boolean = false,
) {
    /** What a request for [ssid] can name. A camera that makes up a new address each time is not worth it. */
    fun known(ssid: String) = KnownAccessPoint(bssid, frequency, proven).takeIf { !changes && this.ssid == ssid }

    companion object {
        /**
         * What to remember after joining. Call once for each time the network was joined, or a new
         * address could not be told from an old one. [named] if the request asked for this address.
         */
        fun after(before: RememberedAccessPoint?, ssid: String, bssid: String, frequency: Int, named: Boolean): RememberedAccessPoint {
            val last = before?.takeIf { it.ssid == ssid }
            val same = last?.bssid == bssid
            return RememberedAccessPoint(
                ssid, bssid, frequency,
                proven = named || (same && last.proven),
                changes = last != null && !same,
            )
        }
    }
}

/** Remembers the camera's access point, so that Android can join it quickly and without asking. */
internal class AccessPointMemory(context: Context, private val log: LinkLog) {
    private val preferences = context.getSharedPreferences("access_point", Context.MODE_PRIVATE)

    fun load(ssid: String): KnownAccessPoint? = stored()?.known(ssid)

    /**
     * Call with what Android says about the camera's network, once each time it is joined. False if that
     * was nothing, as without the location permission, or with location switched off.
     */
    fun learn(ssid: String?, bssid: String?, frequency: Int, named: Boolean): Boolean {
        if (ssid == null || bssid == null || bssid == HIDDEN || frequency <= 0) return false
        val before = stored()
        val now = RememberedAccessPoint.after(before, ssid, bssid, frequency, named)
        if (now.changes) log.log("wifi", "The camera's access point has a new address")
        if (now != before) {
            preferences.edit {
                putString(SSID, now.ssid)
                putString(BSSID, now.bssid)
                putInt(FREQUENCY, now.frequency)
                putBoolean(PROVEN, now.proven)
                putBoolean(CHANGES, now.changes)
            }
        }
        log.log("wifi", "Access point learned, $frequency MHz${if (before?.frequency == frequency) "" else ", was ${before?.frequency}"}")
        return true
    }

    fun forget() = preferences.edit { clear() }

    private fun stored(): RememberedAccessPoint? = RememberedAccessPoint(
        ssid = preferences.getString(SSID, null) ?: return null,
        bssid = preferences.getString(BSSID, null) ?: return null,
        frequency = preferences.getInt(FREQUENCY, 0).takeIf { it > 0 } ?: return null,
        proven = preferences.getBoolean(PROVEN, false),
        changes = preferences.getBoolean(CHANGES, false),
    )

    private companion object {
        const val SSID = "ssid"
        const val BSSID = "bssid"
        const val FREQUENCY = "frequency"
        const val PROVEN = "proven"
        const val CHANGES = "changes"
        const val HIDDEN = "02:00:00:00:00:00"
    }
}
