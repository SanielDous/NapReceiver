package io.github.sanieldous.napreceiver.core.discovery

/** A device that answered the ONVIF search (F34). */
public data class OnvifDevice(
    /** Survives a change of address (F38), for example `urn:uuid:…`. Empty if the device sent none. */
    val deviceId: String,
    /** IPv4 address or host name taken from the first usable service address. */
    val host: String,
    /** Addresses of the ONVIF device service, as the device announced them. */
    val serviceAddresses: List<String>,
    val name: String,
    val model: String,
)

/**
 * F34: the search for ONVIF devices with WS-Discovery. The question goes as one UDP packet to
 * [MULTICAST_ADDRESS]:[PORT]; every device answers with a packet of its own. No sign-in is needed
 * and none is sent (F40).
 *
 * The answers come from whatever is in the network. They are read with plain text search and never
 * handed to an XML parser, so nothing in them can make the app load or expand anything.
 */
public object WsDiscovery {

    public const val MULTICAST_ADDRESS: String = "239.255.255.250"
    public const val PORT: Int = 3702

    /** Longer answers are not read; a real one has a few hundred bytes. */
    public const val MAX_ANSWER_CHARS: Int = 16_384

    /** The question "which video devices are there". [messageId] is a fresh UUID for each search. */
    public fun probe(messageId: String): String =
        """<?xml version="1.0" encoding="UTF-8"?>""" +
            """<e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope" """ +
            """xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing" """ +
            """xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" """ +
            """xmlns:dn="http://www.onvif.org/ver10/network/wsdl">""" +
            """<e:Header>""" +
            """<w:MessageID>uuid:$messageId</w:MessageID>""" +
            """<w:To e:mustUnderstand="true">urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>""" +
            """<w:Action e:mustUnderstand="true">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action>""" +
            """</e:Header>""" +
            """<e:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></e:Body>""" +
            """</e:Envelope>"""

    /**
     * Reads one answer. Returns null if it is no answer to a search or names no address the app
     * can use. [sender] is the address the packet came from; it is used when the device announces
     * only addresses that are no IPv4 address or host name.
     */
    public fun parseAnswer(answer: String, sender: String = ""): OnvifDevice? {
        if (answer.length > MAX_ANSWER_CHARS || !answer.contains("ProbeMatch")) return null
        val addresses = element(answer, "XAddrs").split(WHITESPACE).filter { it.startsWith("http://") || it.startsWith("https://") }
        val host = addresses.firstNotNullOfOrNull(::hostOf) ?: sender.takeIf { it.isNotEmpty() && addresses.isNotEmpty() }
        if (host == null) return null
        val scopes = element(answer, "Scopes").split(WHITESPACE)
        // The first Address of a match is the endpoint reference of the device.
        val match = answer.substring(answer.indexOf("ProbeMatch"))
        return OnvifDevice(
            deviceId = element(match, "Address").trim(),
            host = host,
            serviceAddresses = addresses,
            name = scope(scopes, "name"),
            model = scope(scopes, "hardware"),
        )
    }

    private fun element(text: String, name: String): String =
        Regex("<(?:[A-Za-z0-9_.-]+:)?$name(?:\\s[^>]*)?>([^<]*)</").find(text)?.groupValues?.get(1)?.let(::unescape).orEmpty()

    private fun scope(scopes: List<String>, kind: String): String {
        val prefix = "onvif://www.onvif.org/$kind/"
        return scopes.firstOrNull { it.startsWith(prefix, ignoreCase = true) }
            ?.substring(prefix.length)
            ?.let(::percentDecoded)
            ?.filter { it >= ' ' }
            ?.trim()
            ?.take(MAX_NAME_CHARS)
            .orEmpty()
    }

    /** Host of an `http://host:port/path` address; null for IPv6 literals, which the app does not use. */
    private fun hostOf(address: String): String? {
        val rest = address.substringAfter("://")
        if (rest.startsWith("[")) return null
        val host = rest.substringBefore('/').substringBefore(':')
        return host.takeIf { it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() || c == '.' || c == '-' } }
    }

    private fun unescape(text: String): String =
        text.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    private fun percentDecoded(text: String): String {
        val bytes = ArrayList<Byte>(text.length)
        var i = 0
        while (i < text.length) {
            val code = if (text[i] == '%' && i + 2 < text.length) {
                text.substring(i + 1, i + 3).toIntOrNull(16)
            } else {
                null
            }
            if (code != null) {
                bytes.add(code.toByte())
                i += 3
            } else {
                text[i].toString().toByteArray(Charsets.UTF_8).forEach(bytes::add)
                i++
            }
        }
        return bytes.toByteArray().toString(Charsets.UTF_8)
    }

    private val WHITESPACE = Regex("\\s+")
    private const val MAX_NAME_CHARS = 60
}
