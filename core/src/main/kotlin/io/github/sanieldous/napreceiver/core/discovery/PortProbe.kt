package io.github.sanieldous.napreceiver.core.discovery

/**
 * F35: the search for cameras without ONVIF. Every address of the own network is asked on the
 * usual RTSP ports whether an RTSP server answers. No sign-in is sent (F40).
 */
public object PortProbe {

    /** The ports cameras and go2rtc usually listen on. */
    public val PORTS: List<Int> = listOf(554, 8554)

    /**
     * The addresses to ask, without the phone's own. Networks larger than /24 are cut down to the
     * /24 around the phone (F35). Returns nothing for an address that is no IPv4 address and for
     * networks without other hosts.
     */
    public fun hosts(ownAddress: String, prefixLength: Int): List<String> {
        val own = toInt(ownAddress) ?: return emptyList()
        val prefix = prefixLength.coerceAtLeast(MIN_PREFIX)
        if (prefix > MAX_PREFIX) return emptyList()
        val size = 1 shl (32 - prefix)
        val network = own and (size - 1).inv()
        // The first address names the network, the last one reaches everybody.
        return (1 until size - 1).map { network + it }.filter { it != own }.map(::toText)
    }

    /**
     * Whether [address] is one of the addresses [hosts] would ask. With [wholeNetwork] a network
     * larger than /24 counts as a whole, not only the part around the phone.
     */
    public fun inOwnNetwork(ownAddress: String, prefixLength: Int, address: String, wholeNetwork: Boolean = false): Boolean {
        val own = toInt(ownAddress) ?: return false
        val other = toInt(address) ?: return false
        val prefix = prefixLength.coerceIn(if (wholeNetwork) WIDEST_PREFIX else MIN_PREFIX, 32)
        val mask = if (prefix == 32) -1 else ((1 shl (32 - prefix)) - 1).inv()
        return other != own && (own and mask) == (other and mask)
    }

    /** The harmless question every RTSP server answers, also one that wants a sign-in for more. */
    public fun optionsRequest(host: String, port: Int): String =
        "OPTIONS rtsp://$host:$port/ RTSP/1.0\r\nCSeq: 1\r\n\r\n"

    /** Whether the first line of an answer comes from an RTSP server. "Not allowed" counts too. */
    public fun isRtspAnswer(firstLine: String): Boolean = firstLine.startsWith("RTSP/1.")

    private fun toInt(address: String): Int? {
        val parts = address.split('.')
        if (parts.size != 4) return null
        var value = 0
        for (part in parts) {
            val number = part.takeIf { it.length in 1..3 && it.all(Char::isDigit) }?.toInt() ?: return null
            if (number > 255) return null
            value = (value shl 8) or number
        }
        return value
    }

    private fun toText(value: Int): String =
        listOf(value ushr 24, value ushr 16, value ushr 8, value).joinToString(".") { (it and 0xFF).toString() }

    private const val MIN_PREFIX = 24

    /** A home network is not wider than this; a wider prefix is somebody's mistake. */
    private const val WIDEST_PREFIX = 16
    private const val MAX_PREFIX = 30
}
