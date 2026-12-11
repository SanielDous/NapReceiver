package io.github.sanieldous.napreceiver.core.discovery

/** A device that answered the ONVIF search (F34). */
public data class OnvifDevice(
    /** Survives a change of address (F38), for example `urn:uuid:…`. Empty if the device sent none. */
    val deviceId: String,
    /** The address the answer came from. */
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
     * Reads one answer. Returns null if it is no answer to a search. [sender] is the address the
     * packet came from and becomes the address of the device: what a device says about its own
     * address is not believed, or any device in the network could send the user and the password
     * of the camera somewhere else.
     */
    public fun parseAnswer(answer: String, sender: String): OnvifDevice? {
        if (sender.isEmpty() || answer.length > MAX_ANSWER_CHARS) return null
        // The header of every answer names "ProbeMatches" too; the device starts at the element.
        val start = MATCH.find(answer)?.range?.first ?: return null
        val match = answer.substring(start)
        val addresses = element(match, XADDRS).split(WHITESPACE).filter { it.startsWith("http://") || it.startsWith("https://") }
        if (addresses.isEmpty()) return null
        val scopes = element(match, SCOPES).split(WHITESPACE)
        return OnvifDevice(
            // The first Address of a match is the endpoint reference of the device.
            deviceId = element(match, ADDRESS).trim().take(MAX_ID_CHARS),
            host = sender,
            serviceAddresses = addresses,
            name = scope(scopes, "name"),
            model = scope(scopes, "hardware"),
        )
    }

    private fun element(text: String, pattern: Regex): String =
        pattern.find(text)?.groupValues?.get(1)?.let(::unescape).orEmpty()

    private fun elementPattern(name: String) = Regex("<(?:[A-Za-z0-9_.-]+:)?$name(?:\\s[^>]*)?>([^<]*)</")

    private fun scope(scopes: List<String>, kind: String): String {
        val prefix = "onvif://www.onvif.org/$kind/"
        return scopes.firstOrNull { it.startsWith(prefix, ignoreCase = true) }
            ?.substring(prefix.length)
            ?.let(::percentDecoded)
            // Nothing invisible and nothing that turns the direction of the text around.
            ?.filter { it >= ' ' && it.category != CharCategory.FORMAT && it.category != CharCategory.CONTROL }
            ?.trim()
            ?.take(MAX_NAME_CHARS)
            .orEmpty()
    }

    private fun unescape(text: String): String =
        text.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    private fun percentDecoded(text: String): String {
        val bytes = ArrayList<Byte>(text.length)
        var i = 0
        while (i < text.length) {
            val code = if (text[i] == '%' && i + 2 < text.length) {
                text.substring(i + 1, i + 3).takeIf { hex -> hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' } }?.toInt(16)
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
    private val MATCH = Regex("<(?:[A-Za-z0-9_.-]+:)?ProbeMatch[\\s>]")
    private val XADDRS = elementPattern("XAddrs")
    private val SCOPES = elementPattern("Scopes")
    private val ADDRESS = elementPattern("Address")
    private const val MAX_ID_CHARS = 100
    private const val MAX_NAME_CHARS = 60
}
