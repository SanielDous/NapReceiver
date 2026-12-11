package io.github.sanieldous.napreceiver.core.discovery

/** One entry of the list the user picks a camera from (5.8). */
public data class FoundCamera(
    val host: String,
    /** From ONVIF; empty for a camera that only answered on an RTSP port. */
    val name: String = "",
    val model: String = "",
    /** F38: survives a change of address. Empty without ONVIF. */
    val deviceId: String = "",
    /** RTSP ports that answered, smallest first. Empty until the port search has found one. */
    val rtspPorts: List<Int> = emptyList(),
    val onvif: Boolean = false,
    /** F37: where the camera says its ONVIF service is. Only port and path of these are used. */
    val onvifAddresses: List<String> = emptyList(),
)

/**
 * Collects what the two searches find, one entry per address. Both run at the same time and report
 * in any order (F39: hits show at once). Not safe for use from several threads at once.
 */
public class FoundCameras {

    private val byHost = LinkedHashMap<String, FoundCamera>()

    public companion object {
        public const val MAX_ENTRIES: Int = 50
        private const val MAX_ADDRESSES = 4
    }

    /** Devices with a name first, then by address, so that the list does not jump around much. */
    public val list: List<FoundCamera>
        get() = byHost.values.sortedWith(compareBy({ !it.onvif }, { sortKey(it.host) }))

    public fun add(device: OnvifDevice) {
        if (full(device.host)) return
        val known = byHost[device.host] ?: FoundCamera(device.host)
        byHost[device.host] = known.copy(
            name = device.name.ifEmpty { known.name },
            model = device.model.ifEmpty { known.model },
            deviceId = device.deviceId.ifEmpty { known.deviceId },
            onvif = true,
            onvifAddresses = device.serviceAddresses.take(MAX_ADDRESSES),
        )
    }

    public fun addRtspPort(host: String, port: Int) {
        if (full(host)) return
        val known = byHost[host] ?: FoundCamera(host)
        byHost[host] = known.copy(rtspPorts = (known.rtspPorts + port).distinct().sorted())
    }

    /** A home has a handful of cameras; whatever answers by the hundred is not one. */
    private fun full(host: String): Boolean = host !in byHost && byHost.size >= MAX_ENTRIES

    /** Numeric order for IPv4 addresses, so that .9 comes before .10. */
    private fun sortKey(host: String): String =
        host.split('.').takeIf { parts -> parts.size == 4 && parts.all { it.toIntOrNull() != null } }
            ?.joinToString(".") { it.padStart(3, '0') }
            ?: host
}
