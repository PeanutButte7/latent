package dev.latent.link

import dev.latent.camera.Camera
import dev.latent.camera.CameraInfo
import java.lang.reflect.Proxy

/** For states that need a camera nobody uses, other than to ask what it can do. */
internal fun anyCamera(supportsRemote: Boolean = true): Camera =
    Proxy.newProxyInstance(Camera::class.java.classLoader, arrayOf(Camera::class.java)) { _, method, _ ->
        if (method.name == "getInfo") CameraInfo("X100V", "X100V", supportsRemote, supportsGallery = true) else error("${method.name} is not expected")
    } as Camera
