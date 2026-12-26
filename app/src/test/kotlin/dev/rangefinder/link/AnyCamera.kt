package dev.rangefinder.link

import dev.rangefinder.camera.Camera
import java.lang.reflect.Proxy

/** For states that need a camera nobody uses. */
internal fun anyCamera(): Camera =
    Proxy.newProxyInstance(Camera::class.java.classLoader, arrayOf(Camera::class.java)) { _, method, _ -> error("${method.name} is not expected") } as Camera
