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
)

/**
 * Collects what the two searches find, one entry per address. Both run at the same time and report
 * in any order (F39: hits show at once). Not safe for use from several threads at once.
 */
public class FoundCameras {

    private val byHost = LinkedHashMap<String, FoundCamera>()

    /** Devices with a name first, then by address, so that the list does not jump around much. */
    public val list: List<FoundCamera>
        get() = byHost.values.sortedWith(compareBy({ !it.onvif }, { sortKey(it.host) }))

    public fun add(device: OnvifDevice) {
        val known = byHost[device.host] ?: FoundCamera(device.host)
        byHost[device.host] = known.copy(
            name = device.name.ifEmpty { known.name },
            model = device.model.ifEmpty { known.model },
            deviceId = device.deviceId.ifEmpty { known.deviceId },
            onvif = true,
        )
    }

    public fun addRtspPort(host: String, port: Int) {
        val known = byHost[host] ?: FoundCamera(host)
        byHost[host] = known.copy(rtspPorts = (known.rtspPorts + port).distinct().sorted())
    }

    /** Numeric order for IPv4 addresses, so that .9 comes before .10. */
    private fun sortKey(host: String): String =
        host.split('.').takeIf { parts -> parts.size == 4 && parts.all { it.toIntOrNull() != null } }
            ?.joinToString(".") { it.padStart(3, '0') }
            ?: host
}
