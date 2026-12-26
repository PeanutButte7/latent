package dev.rangefinder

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

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Light icons on nothing: the app is dark whatever the system says.
        val bars = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        super.onCreate(savedInstanceState)
        val graph = (application as RangefinderApp).graph
        setContent {
            CompositionLocalProvider(LocalAppGraph provides graph) {
                LaunchedEffect(graph) {
                    withFrameNanos { }
                    graph.logStart("first frame")
                }
                RangefinderTheme {
                    RangefinderNavHost()
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Swiped away or finished, as opposed to rotated or reclaimed by Android.
        if (isFinishing) (application as RangefinderApp).graph.onAppClosed()
    }
}
