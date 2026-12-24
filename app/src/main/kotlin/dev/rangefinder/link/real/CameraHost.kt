package dev.rangefinder.link.real

import java.net.Inet4Address
import java.net.InetAddress

/** Where every known Fujifilm camera answers. */
internal const val USUAL_CAMERA_HOST = "192.168.0.1"

/**
 * Where to reach the camera on its own network. The usual address if the phone's [addresses] (with
 * their prefix lengths) put it on the same network, else whoever hands out the addresses.
 *
 * An X100V gave the phone 192.168.152.2/16, which includes the usual address, and answered there.
 */
internal fun cameraHost(
    addresses: List<Pair<InetAddress, Int>>,
    server: InetAddress?,
    gateway: InetAddress?,
): String {
    val usual = InetAddress.getByName(USUAL_CAMERA_HOST)
    val local = addresses.filter { (address, _) -> address is Inet4Address }
    if (local.isEmpty() || local.any { (address, prefix) -> sameNetwork(address, usual, prefix) }) return USUAL_CAMERA_HOST
    return listOf(server, gateway).firstOrNull { it is Inet4Address && !it.isAnyLocalAddress }?.hostAddress
        ?: USUAL_CAMERA_HOST
}

private fun sameNetwork(a: InetAddress, b: InetAddress, prefix: Int): Boolean {
    fun bits(address: InetAddress) = address.address.fold(0L) { all, byte -> (all shl 8) or (byte.toLong() and 0xFF) }
    val shift = 32 - prefix.coerceIn(0, 32)
    return bits(a) shr shift == bits(b) shr shift
}
