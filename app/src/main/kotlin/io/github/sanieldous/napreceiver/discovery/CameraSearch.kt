package io.github.sanieldous.napreceiver.discovery

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.wifi.WifiManager
import androidx.annotation.VisibleForTesting
import io.github.sanieldous.napreceiver.core.discovery.FoundCamera
import io.github.sanieldous.napreceiver.core.discovery.FoundCameras
import io.github.sanieldous.napreceiver.core.discovery.OnvifDevice
import io.github.sanieldous.napreceiver.core.discovery.PortProbe
import io.github.sanieldous.napreceiver.core.discovery.WsDiscovery
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/** Why a search could not run. [THROUGH_VPN]: the camera is reached only through a VPN app, where the search does not go. */
enum class SearchProblem {
    NO_WIFI,
    THROUGH_VPN,
    PERMISSION_MISSING,

    /** The phone's own hotspot is all there is to search, and a VPN app refuses it. */
    HOTSPOT_BEHIND_VPN,
}

/** What the search knows so far. The last state has [finished] set. */
data class SearchState(
    val cameras: List<FoundCamera> = emptyList(),
    val finished: Boolean = false,
    val problem: SearchProblem? = null,
    /** F36: the phone's own hotspot is searched too, so that the texts name it only then. */
    val inHotspot: Boolean = false,
    /** F36: the hotspot is left out beside a Wi-Fi, because a VPN app refuses it. */
    val hotspotBehindVpn: Boolean = false,
)

/**
 * 5.8: finds cameras in the home network and the phone's own hotspot without knowing their
 * address. Two searches run at the same time: the ONVIF question to all devices (F34) and a look at
 * the RTSP ports of every address of the own network (F35). Both go into the Wi-Fi and the phone's
 * own hotspot only (F36), run only when the user asks (F40) and send no sign-in. Hits are reported
 * at once; after ten seconds it is over (F39).
 */
class CameraSearch(context: Context, private val homeNetwork: HomeNetwork) {

    private val context = context.applicationContext
    private val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    fun search(): Flow<SearchState> {
        // Only a debug build listens to the tests; a release always searches the network.
        if (debuggable) resultsForTests?.let { return it }
        return searchNetwork()
    }

    private fun searchNetwork(): Flow<SearchState> = channelFlow {
        if (!homeNetwork.localNetworkAllowed()) {
            send(SearchState(finished = true, problem = SearchProblem.PERMISSION_MISSING))
            return@channelFlow
        }
        val where = homeNetwork.forSearch()
        if (where.networks.isEmpty()) {
            val problem = when {
                where.hotspotBehindVpn -> SearchProblem.HOTSPOT_BEHIND_VPN
                // With a hotspot the search cannot look in, the camera may be there and not behind the VPN.
                homeNetwork.onlyThroughVpn() && !homeNetwork.hasHotspot() -> SearchProblem.THROUGH_VPN
                else -> SearchProblem.NO_WIFI
            }
            send(SearchState(finished = true, problem = problem))
            return@channelFlow
        }
        val begun = SearchState(inHotspot = where.hotspot, hotspotBehindVpn = where.hotspotBehindVpn)
        val found = FoundCameras()
        val lock = Mutex()
        suspend fun report(change: FoundCameras.() -> Unit) {
            val list = lock.withLock {
                found.change()
                found.list
            }
            send(begun.copy(cameras = list))
        }
        send(begun)
        val sockets = OpenSockets()
        coroutineScope {
            val work = launch {
                for (network in where.networks) {
                    // Each network has threads of its own beside the shared ones: a Wi-Fi and a
                    // hotspot are searched at the same time, each as fast as if it were alone;
                    // one after the other would not be through within the ten seconds.
                    launch(Dispatchers.IO.limitedParallelism(PARALLEL_PROBES + 2)) {
                        launch {
                            askOnvif(network, sockets) { device ->
                                // Only devices of this network; see WsDiscovery.parseAnswer.
                                network.range.believed(device)?.let { report { add(it) } }
                            }
                        }
                        launch { askPorts(network, sockets) { host, port -> report { addRtspPort(host, port) } } }
                    }
                }
            }
            // F39: after ten seconds it is over. Waiting calls only end when their socket closes,
            // also when the user closes the list before that.
            val limit = launch {
                try {
                    delay(SEARCH_MS)
                    work.cancel()
                } finally {
                    sockets.closeAll()
                }
            }
            work.join()
            limit.cancel()
        }
        send(begun.copy(cameras = lock.withLock { found.list }, finished = true))
    }.flowOn(Dispatchers.IO)

    /** The sockets in use, so that all of them can be closed from outside. */
    private class OpenSockets {
        private val open = ConcurrentHashMap.newKeySet<Closeable>()
        private val closed = AtomicBoolean(false)

        fun <T : Closeable> track(socket: T): T {
            open.add(socket)
            if (closed.get()) runCatching { socket.close() }
            return socket
        }

        fun done(socket: Closeable) {
            open.remove(socket)
        }

        fun closeAll() {
            closed.set(true)
            open.forEach { runCatching { it.close() } }
            open.clear()
        }
    }

    /** F34: one question to all devices, sent twice because UDP may lose it; then listen. */
    private suspend fun askOnvif(
        home: HomeNetwork.Found,
        sockets: OpenSockets,
        onFound: suspend (OnvifDevice) -> Unit,
    ) = coroutineScope {
        // Some phones drop answers to a multicast question while the screen is the only thing awake.
        val multicast = context.getSystemService(WifiManager::class.java)
            ?.createMulticastLock("camera-search")
            ?.apply { setReferenceCounted(false) }
        runCatching { multicast?.acquire() }
        try {
            sockets.track(home.datagramSocket()).use { socket ->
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
        home: HomeNetwork.Found,
        sockets: OpenSockets,
        onFound: suspend (String, Int) -> Unit,
    ) = coroutineScope {
        val gate = Semaphore(PARALLEL_PROBES)
        for (host in home.range.hosts()) {
            for (port in PortProbe.PORTS) {
                launch {
                    gate.withPermit {
                        if (answersRtsp(home, host, port, sockets)) onFound(host, port)
                    }
                }
            }
        }
    }

    private fun answersRtsp(home: HomeNetwork.Found, host: String, port: Int, sockets: OpenSockets): Boolean = runCatching {
        val socket = sockets.track(home.socket())
        try {
            val deadline = System.nanoTime() + (CONNECT_MS + ANSWER_MS) * 1_000_000L
            socket.connect(InetSocketAddress(InetAddress.getByName(host), port), CONNECT_MS)
            home.check(socket)
            socket.soTimeout = ANSWER_MS
            socket.getOutputStream().apply {
                write(PortProbe.optionsRequest(host, port).toByteArray(Charsets.US_ASCII))
                flush()
            }
            val input = socket.getInputStream()
            val line = StringBuilder()
            // A device that sends its answer drop by drop does not hold the search up.
            while (line.length < MAX_STATUS_LINE && System.nanoTime() < deadline) {
                val byte = input.read()
                if (byte < 0 || byte == '\n'.code) break
                line.append(byte.toChar())
            }
            PortProbe.isRtspAnswer(line.toString())
        } finally {
            sockets.done(socket)
            runCatching { socket.close() }
        }
    }.getOrDefault(false)

    companion object {
        /**
         * Issue #161: what the search reports instead of searching, for the store screenshots,
         * whose emulator would find the test camera under an address of its own; null searches.
         */
        @Volatile
        @VisibleForTesting
        var resultsForTests: Flow<SearchState>? = null

        private const val SEARCH_MS = 10_000L
        private const val RECEIVE_SLICE_MS = 250
        private const val PROBE_REPEATS = 2
        private const val PROBE_GAP_MS = 1_000L
        // Fewer than the threads for blocking work, so that saving and loading are not held up.
        private const val PARALLEL_PROBES = 48
        private const val CONNECT_MS = 400
        private const val ANSWER_MS = 1_000
        private const val MAX_STATUS_LINE = 64
    }
}
