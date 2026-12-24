package dev.rangefinder.ui.remote

import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat

/**
 * Makes both volume keys work the shutter like the on-screen button does, while this is composed
 * and [enabled]. Only this window is affected: with a sheet or menu open, or on any other screen,
 * the keys change the volume.
 *
 * An unhandled-key listener needs neither input focus nor a hook in the activity, and the system
 * asks it before it changes the volume.
 */
@Composable
internal fun VolumeKeyShutter(enabled: Boolean, press: ShutterPress, onPress: () -> Boolean) {
    val view = LocalView.current
    val currentOnPress by rememberUpdatedState(onPress)
    DisposableEffect(view, press, enabled) {
        if (!enabled) return@DisposableEffect onDispose {}
        var heldKey: Int? = null
        val listener = ViewCompat.OnUnhandledKeyEventListenerCompat { _, event ->
            val key = event.keyCode
            if (key != KeyEvent.KEYCODE_VOLUME_UP && key != KeyEvent.KEYCODE_VOLUME_DOWN) {
                return@OnUnhandledKeyEventListenerCompat false
            }
            when (event.action) {
                KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0 && heldKey == null && currentOnPress()) heldKey = key
                KeyEvent.ACTION_UP -> if (heldKey == key) {
                    heldKey = null
                    if (event.isCanceled) press.cancel() else press.up()
                }
            }
            true
        }
        ViewCompat.addOnUnhandledKeyEventListener(view, listener)
        onDispose {
            ViewCompat.removeOnUnhandledKeyEventListener(view, listener)
            if (heldKey != null) press.cancel()
        }
    }
}
