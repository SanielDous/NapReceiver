package io.github.sanieldous.napreceiver.discovery

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import io.github.sanieldous.napreceiver.core.discovery.FoundCamera
import io.github.sanieldous.napreceiver.core.discovery.FoundCameras
import io.github.sanieldous.napreceiver.core.discovery.OnvifDevice
import io.github.sanieldous.napreceiver.core.discovery.PortProbe
import io.github.sanieldous.napreceiver.core.discovery.WsDiscovery
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** Why a search could not run. */
enum class SearchProblem { NO_WIFI, PERMISSION_MISSING }

/** What the search knows so far. The last state has [finished] set. */
data class SearchState(
    val cameras: List<FoundCamera> = emptyList(),
    val finished: Boolean = false,
    val problem: SearchProblem? = null,
)

/**
 * 5.8: finds cameras in the home network without knowing their address. Two searches run at the
 * same time: the ONVIF question to all devices (F34) and a look at the RTSP ports of every address
 * of the own network (F35). Both go through the Wi-Fi network only (F36), run only when the user
 * asks (F40) and send no sign-in. Hits are reported at once; after ten seconds it is over (F39).
 */
class CameraSearch(context: Context) {

    private val context = context.applicationContext

    fun search(): Flow<SearchState> = channelFlow {
        if (!localNetworkAllowed()) {
            send(SearchState(finished = true, problem = SearchProblem.PERMISSION_MISSING))
            return@channelFlow
        }
        val network = wifiNetwork()
        val own = network?.let(::ownAddress)
        if (network == null || own == null) {
            send(SearchState(finished = true, problem = SearchProblem.NO_WIFI))
            return@channelFlow
        }
        val found = FoundCameras()
        val lock = Mutex()
        suspend fun report(change: FoundCameras.() -> Unit) {
            val list = lock.withLock {
                found.change()
                found.list
            }
            send(SearchState(list))
        }
        send(SearchState())
        withTimeoutOrNull(SEARCH_MS) {
            coroutineScope {
                launch { askOnvif(network, own.first) { device -> report { add(device) } } }
                launch { askPorts(network, own) { host, port -> report { addRtspPort(host, port) } } }
            }
        }
        send(SearchState(lock.withLock { found.list }, finished = true))
    }.flowOn(Dispatchers.IO)

    private fun localNetworkAllowed(): Boolean =
        Build.VERSION.SDK_INT < ANDROID_17 ||
            ContextCompat.checkSelfPermission(context, PERMISSION_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    /** F36: the Wi-Fi network, also when Android prefers another one for the internet. */
    private suspend fun wifiNetwork(): Network? {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            // A phone on a network cable is in the home network too.
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        var registered: ConnectivityManager.NetworkCallback? = null
        return try {
            withTimeoutOrNull(NETWORK_WAIT_MS) {
                suspendCancellableCoroutine { continuation ->
                    val answered = AtomicBoolean(false)
                    val callback = object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            if (answered.compareAndSet(false, true)) continuation.resume(network)
                        }
                    }
                    registered = callback
                    connectivity.registerNetworkCallback(request, callback)
                }
            }
        } finally {
            registered?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        }
    }

    /** The phone's IPv4 address in that network and the length of the network prefix. */
    private fun ownAddress(network: Network): Pair<Inet4Address, Int>? {
        val properties = context.getSystemService(ConnectivityManager::class.java).getLinkProperties(network) ?: return null
        return properties.linkAddresses.firstNotNullOfOrNull { link ->
            (link.address as? Inet4Address)?.let { it to link.prefixLength }
        }
    }

    /** F34: one question to all devices, sent twice because UDP may lose it; then listen. */
    private suspend fun askOnvif(
        network: Network,
        own: Inet4Address,
        onFound: suspend (OnvifDevice) -> Unit,
    ) = coroutineScope {
        // Some phones drop answers to a multicast question while the screen is the only thing awake.
        val multicast = context.getSystemService(WifiManager::class.java)
            ?.createMulticastLock("camera-search")
            ?.apply { setReferenceCounted(false) }
        runCatching { multicast?.acquire() }
        try {
            DatagramSocket(null).use { socket ->
                socket.bind(InetSocketAddress(own, 0))
                network.bindSocket(socket)
                socket.soTimeout = RECEIVE_SLICE_MS
                val target = InetSocketAddress(InetAddress.getByName(WsDiscovery.MULTICAST_ADDRESS), WsDiscovery.PORT)
                val probe = WsDiscovery.probe(UUID.randomUUID().toString()).toByteArray(Charsets.UTF_8)
                launch {
                    repeat(PROBE_REPEATS) {
                        runCatching { socket.send(DatagramPacket(probe, probe.size, target)) }
                        delay(PROBE_GAP_MS)
                    }
                }
                val buffer = ByteArray(WsDiscovery.MAX_ANSWER_CHARS)
                while (isActive) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    WsDiscovery.parseAnswer(text, packet.address?.hostAddress.orEmpty())?.let { onFound(it) }
                }
            }
        } catch (_: java.io.IOException) {
            // No multicast in this network: the port search still runs.
        } catch (_: SecurityException) {
        } finally {
            runCatching { multicast?.release() }
        }
    }

    /** F35: every address of the own network, a limited number at a time. */
    private suspend fun askPorts(
        network: Network,
        own: Pair<Inet4Address, Int>,
        onFound: suspend (String, Int) -> Unit,
    ) = coroutineScope {
        val gate = Semaphore(PARALLEL_PROBES)
        for (host in PortProbe.hosts(own.first.hostAddress.orEmpty(), own.second)) {
            for (port in PortProbe.PORTS) {
                launch {
                    gate.withPermit {
                        if (answersRtsp(network, host, port)) onFound(host, port)
                    }
                }
            }
        }
    }

    private fun answersRtsp(network: Network, host: String, port: Int): Boolean = runCatching {
        network.socketFactory.createSocket().use { socket ->
            socket.connect(InetSocketAddress(InetAddress.getByName(host), port), CONNECT_MS)
            socket.soTimeout = ANSWER_MS
            socket.getOutputStream().apply {
                write(PortProbe.optionsRequest(host, port).toByteArray(Charsets.US_ASCII))
                flush()
            }
            val input = socket.getInputStream()
            val line = StringBuilder()
            while (line.length < MAX_STATUS_LINE) {
                val byte = input.read()
                if (byte < 0 || byte == '\n'.code) break
                line.append(byte.toChar())
            }
            PortProbe.isRtspAnswer(line.toString())
        }
    }.getOrDefault(false)

    private companion object {
        const val SEARCH_MS = 10_000L
        const val NETWORK_WAIT_MS = 1_000L
        const val RECEIVE_SLICE_MS = 250
        const val PROBE_REPEATS = 2
        const val PROBE_GAP_MS = 1_000L
        const val PARALLEL_PROBES = 64
        const val CONNECT_MS = 500
        const val ANSWER_MS = 1_000
        const val MAX_STATUS_LINE = 64
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
