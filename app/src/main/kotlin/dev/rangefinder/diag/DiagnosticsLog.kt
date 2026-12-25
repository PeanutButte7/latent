package dev.rangefinder.diag

import android.util.Log
import dev.rangefinder.BuildConfig
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * In-memory ring buffer of link and protocol events, for troubleshooting against the real camera.
 * Thread-safe. Holds the most recent [capacity] lines; nothing is written to disk.
 */
class DiagnosticsLog(private val capacity: Int = 4000) {
    private val lines = ArrayDeque<String>(capacity)
    private val time = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault())

    /** [tag] names the area, e.g. "ble", "wifi", "ptp". */
    fun log(tag: String, message: String) {
        val line = "${time.format(Instant.now())} [$tag] $message"
        // Debug and benchmark builds mirror to logcat so a session can be watched live over USB.
        if (BuildConfig.DEV_SWITCHES) {
            try {
                Log.d("RF", "[$tag] $message")
            } catch (_: RuntimeException) {
                // android.util.Log is a stub in JVM unit tests.
            }
        }
        synchronized(lines) {
            if (lines.size == capacity) lines.removeFirst()
            lines.addLast(line)
        }
    }

    /** The whole buffer as text, oldest line first. */
    fun dump(): String = synchronized(lines) { lines.joinToString("\n") }

    fun clear() = synchronized(lines) { lines.clear() }
}
