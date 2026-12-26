package dev.rangefinder

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import dev.rangefinder.ui.nav.RangefinderNavHost
import dev.rangefinder.ui.theme.RangefinderTheme
import kotlinx.coroutines.channels.Channel

class MainActivity : ComponentActivity() {
    /** To show the settings instead of where the user was. */
    private val settingsRequests = Channel<Unit>(Channel.CONFLATED)

    private fun follow(intent: Intent) {
        if (intent.action == ACTION_GEOTAGGING) settingsRequests.trySend(Unit)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        follow(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Light icons on nothing: the app is dark whatever the system says.
        val bars = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        super.onCreate(savedInstanceState)
        // The intent stays the same when the activity is made anew.
        if (savedInstanceState == null) follow(intent)
        val graph = (application as RangefinderApp).graph
        setContent {
            CompositionLocalProvider(LocalAppGraph provides graph) {
                LaunchedEffect(graph) {
                    withFrameNanos { }
                    graph.logStart("first frame")
                }
                RangefinderTheme {
                    RangefinderNavHost(settingsRequests)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Swiped away or finished, as opposed to rotated or reclaimed by Android.
        if (isFinishing) (application as RangefinderApp).graph.onAppClosed()
    }

    companion object {
        /** Opens the settings, where geotagging says what is wrong and offers what helps. */
        const val ACTION_GEOTAGGING = "dev.rangefinder.GEOTAGGING"
    }
}
