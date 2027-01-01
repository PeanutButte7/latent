package dev.latent

import android.app.Application
import android.os.SystemClock

class LatentApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        val before = SystemClock.elapsedRealtime()
        graph = AppGraph(this)
        graph.logStart("dependencies, made in ${SystemClock.elapsedRealtime() - before} ms,")
    }
}
