package dev.rangefinder.link

import dev.rangefinder.camera.CameraException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Runs [WifiKeeper.release] even if Android has put the process to sleep by then. */
interface ReleaseAlarm {
    fun set(after: Duration)
    fun cancel()
}

/**
 * Connects the camera's Wi-Fi before anybody asks for it, and lets go of it when nobody has used
 * the app for a while, since it drains the camera's battery. Does neither unless [enabled].
 *
 * @param visible whether the app is on screen.
 * @param busy whether work goes on that needs the camera even without the app on screen.
 * @param permitted whether the app may join a Wi-Fi network.
 */
class WifiKeeper(
    private val link: CameraLink,
    private val visible: StateFlow<Boolean>,
    enabled: Flow<Boolean>,
    private val busy: StateFlow<Boolean>,
    private val permitted: () -> Boolean,
    private val alarm: ReleaseAlarm,
    scope: CoroutineScope,
    private val log: (String) -> Unit = {},
) {
    private val use = combine(visible, enabled, ::Pair).distinctUntilChanged()

    init {
        scope.launch {
            // Leaving does not cut an attempt short: a handover given up halfway costs more than
            // it saves, and most trips to another app are brief.
            use.collectLatest { (visible, enabled) -> if (visible && enabled) connect(scope) }
        }
        scope.launch {
            use.collectLatest { (visible, enabled) ->
                alarm.cancel()
                if (visible || !enabled || !link.state.value.usesWifi) return@collectLatest
                alarm.set(BACKGROUND_STAY + ALARM_SLACK)
                delay(BACKGROUND_STAY)
                busy.first { !it }
                letGo()
            }
        }
    }

    /**
     * Once per stay in the app, so that neither a failure nor a deliberate disconnect starts it all
     * over. Only a camera that worked and then was away for a while is connected again.
     */
    private suspend fun connect(scope: CoroutineScope) {
        if (!recover()) return
        while (true) {
            link.state.first { it is LinkState.Bluetooth || it is LinkState.Wifi }
            if (link.state.value is LinkState.Bluetooth) {
                if (!permitted()) return
                log("Connecting Wi-Fi ahead of use")
                val attempt = scope.launch {
                    try {
                        link.openWifi()
                    } catch (e: LinkException) {
                        log("Connecting ahead of use failed: ${e.error}")
                    } catch (e: CameraException) {
                        log("Connecting ahead of use failed: ${e.message}")
                    }
                }
                attempt.join()
                if (link.state.value !is LinkState.Wifi) return
            }
            awaitAbsence()
        }
    }

    /**
     * Picks up a camera that an earlier life of the app left in Wi-Fi mode. Unlike other attempts
     * this ends with the stay in the app: there is most likely no camera. False if it failed.
     */
    private suspend fun recover(): Boolean {
        if (link.state.value !is LinkState.Searching || !permitted()) return true
        try {
            link.recoverWifi(mayAsk = false)
            return true
        } catch (e: LinkException) {
            log("Picking up the camera failed: ${e.error}")
        } catch (e: CameraException) {
            log("Picking up the camera failed: ${e.message}")
        }
        return false
    }

    /** Bluetooth also drops for a moment whenever the camera's access point stops. */
    private suspend fun awaitAbsence() {
        while (true) {
            link.state.first { it is LinkState.Searching }
            withTimeoutOrNull(ABSENCE) { link.state.first { it !is LinkState.Searching } } ?: return
        }
    }

    /** Called when the alarm goes off. Returns once the camera's Wi-Fi is off, or still needed. */
    suspend fun release() {
        // With work under way the process is awake, and the wait above sees to it.
        if (!visible.value && !busy.value) letGo()
    }

    /** The user has closed the app, as by swiping it away. Best effort: Android may not wait for it. */
    suspend fun appClosed() {
        if (busy.value || !link.state.value.usesWifi) return
        log("Letting go of Wi-Fi: the app was closed")
        link.closeWifi()
    }

    private suspend fun letGo() {
        if (visible.value || !link.state.value.usesWifi) return
        log("Letting go of Wi-Fi: not in use")
        link.closeWifi()
    }

    private val LinkState.usesWifi get() = this is LinkState.Wifi || this is LinkState.WifiStarting

    companion object {
        val BACKGROUND_STAY = 60.seconds
        val ALARM_SLACK = 5.seconds
        val ABSENCE = 15.seconds
    }
}
