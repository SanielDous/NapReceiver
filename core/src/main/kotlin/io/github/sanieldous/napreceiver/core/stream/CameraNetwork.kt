package io.github.sanieldous.napreceiver.core.stream

import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketException

/**
 * N4a: the network every connection to the camera goes through: the Wi-Fi or the network cable
 * of the home, never mobile data and never a VPN. The app implements it with an Android network;
 * the default network of the phone is not used, because without Wi-Fi it is mobile data, and a
 * host there could answer at the address of the camera and receive its credentials.
 */
public interface CameraNetwork {
    /** The addresses of [host], looked up in this network. */
    public fun resolve(host: String): List<InetAddress>

    /** Sends [socket], not yet connected, through this network only. */
    public fun bind(socket: Socket)
}

/** How a network reaches the phone, as far as the rule of [HomeNetworkRule] needs to know. */
public enum class Transport { WIFI, ETHERNET, CELLULAR, VPN, OTHER }

/**
 * N4a: which networks may carry a connection to the camera. Only those that can be the home
 * network: Wi-Fi or a network cable, and no VPN, even one that runs over the Wi-Fi. An allow-list,
 * so that a kind of network that is new or rare (Bluetooth, USB, satellite) is never used by
 * accident; a VPN would send the request with the credentials to wherever it leads.
 */
public object HomeNetworkRule {
    public fun reachesCamera(transports: Set<Transport>): Boolean =
        Transport.VPN !in transports &&
            Transport.CELLULAR !in transports &&
            (Transport.WIFI in transports || Transport.ETHERNET in transports)
}

/**
 * N4a: there is no Wi-Fi and no network cable, so the connection to the camera was not even
 * tried. Monitoring tells this as "no network connection" (F21).
 */
public class NoHomeNetworkException : SocketException("no Wi-Fi or Ethernet network to reach the camera through")

/** N4a: whether the connection failed because there was no home network to try it in. */
public fun Throwable.homeNetworkMissing(): Boolean = anyInChain { it is NoHomeNetworkException }

/**
 * F16: whether the camera could not be reached at all: the connect timed out, was refused (no
 * RTSP server at that port) or found no route to the address (no device there, as a camera that
 * is switched off). In this error, one of its causes, or one of the errors attached as
 * suppressed; a camera name with several addresses tries them all.
 */
public fun Throwable.cameraUnreachable(): Boolean =
    !homeNetworkMissing() && anyInChain { it is ConnectTimeoutException || it is ConnectException || it is NoRouteToHostException }

internal fun Throwable.anyInChain(test: (Throwable) -> Boolean): Boolean {
    val seen = mutableSetOf<Throwable>()
    val open = ArrayDeque<Throwable>().apply { add(this@anyInChain) }
    while (open.isNotEmpty()) {
        val error = open.removeFirst()
        if (!seen.add(error)) continue
        if (test(error)) return true
        error.cause?.let(open::add)
        open.addAll(error.suppressed)
    }
    return false
}
