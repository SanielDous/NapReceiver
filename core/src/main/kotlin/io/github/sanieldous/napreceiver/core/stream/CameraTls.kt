package io.github.sanieldous.napreceiver.core.stream

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedTrustManager

/**
 * F4b: the encryption of a camera addressed with `rtsps://` (RTSP over TLS), for one attempt.
 *
 * Media3 1.11.1 has no RTSPS of its own: it connects every address, whatever its scheme, through
 * the socket factory it is given, with plain RTSP on top. So the app does the TLS in that factory
 * ([TimedSocketFactory] with a [CameraTls]): the TCP connection is made, bound and checked exactly
 * as for a plain camera (N4a), and only then the TLS handshake runs over that same connection.
 * Nothing of RTSP, credentials included, is sent before the camera's certificate is accepted.
 *
 * Which certificate is accepted (decision of 22.12.2026, issue #261; review of PR #276):
 * - with a certificate remembered for this address ([pin], the SHA-256 of the whole certificate,
 *   see [CertificateFingerprint]), that one alone: its dates and names are not looked at (a camera
 *   at home signs its certificate itself, often for a name that is not its address, and one that
 *   has run out stays the same certificate the user accepted), and any other one is refused with
 *   [CertificateChangedException], even one Android trusts;
 * - with none remembered, one that Android itself trusts for this host, with its dates and its
 *   name ([systemTrust]), as for a web page; no question is needed for it, and nothing is
 *   remembered, so that its regular renewal goes through; anything else is refused with
 *   [CertificateNotConfirmedException].
 * Nothing of RTSP is sent before the decision.
 *
 * Only a real TLS failure is a [CameraTlsException]: a refused certificate, an alert, a protocol
 * the phone does not speak, an answer without TLS. A connection that is reset or closed during the
 * handshake is an ordinary lost connection ([TlsConnectionLostException]), retried like one of a
 * plain camera: a camera that is still starting, or the Wi-Fi that roams. The whole handshake has
 * one time limit; a peer that sends a byte now and then cannot stretch it.
 *
 * TLS 1.2 and 1.3 only. [onSecured] hears of each connection that was accepted.
 */
public class CameraTls(
    /** The fingerprint remembered for this camera (64 hex digits), or empty if none is. */
    pin: String = "",
    private val systemTrust: SystemTrust? = null,
    private val onSecured: (TlsPeer) -> Unit = {},
) {
    public val pin: String = CertificateFingerprint.normalized(pin).orEmpty()

    /**
     * Runs the TLS handshake over [plain], connected and checked for its way, within [timeoutMs].
     * Returns the encrypted socket, which counts what it receives into [traffic] and reads RTP
     * through [guard] (as [TimedSocketFactory] does for a plain camera). On any failure [plain] is
     * closed.
     */
    internal fun secure(
        plain: Socket,
        host: String,
        port: Int,
        timeoutMs: Int,
        traffic: SessionTraffic?,
        guard: RtpWrapGuard?,
    ): Socket {
        val ssl = try {
            val context = SSLContext.getInstance("TLS")
            context.init(null, arrayOf(Recorder()), null)
            context.socketFactory.createSocket(plain, host, port, true) as SSLSocket
        } catch (e: Exception) {
            runCatching { plain.close() }
            throw TlsHandshakeException("TLS could not be set up: ${e.javaClass.simpleName}", plainServer = false, cause = e)
        }
        try {
            val protocols = ssl.supportedProtocols.filter { it in PROTOCOLS }
            if (protocols.isEmpty()) throw TlsHandshakeException("this phone offers neither TLS 1.2 nor 1.3", plainServer = false)
            ssl.enabledProtocols = protocols.toTypedArray()
            // A time limit for each read on the TCP socket, which a TLS socket on top of another one
            // reads through (Conscrypt included), and one for the whole handshake: when it is over,
            // the TCP socket is closed from outside, which ends any read under the handshake.
            plain.soTimeout = timeoutMs
            ssl.soTimeout = timeoutMs
            // Review of PR #276, round 2, n1 and n2: the deadline and the end of the handshake
            // race for one state, so a handshake that has returned is never closed under the
            // player; on the deadline both the TLS and the TCP socket are closed.
            val state = AtomicInteger(HANDSHAKING)
            val deadline = DEADLINES.schedule({
                if (state.compareAndSet(HANDSHAKING, EXPIRED)) {
                    runCatching { ssl.close() }
                    runCatching { plain.close() }
                }
            }, timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            val expired = { state.get() == EXPIRED }
            try {
                ssl.startHandshake()
            } catch (e: IOException) {
                state.compareAndSet(HANDSHAKING, DONE)
                throw when {
                    expired() || e.anyInChain { it is SocketTimeoutException } ->
                        ConnectTimeoutException("no TLS answer within $timeoutMs ms", e)
                    e.saysPlain() -> TlsHandshakeException("TLS handshake failed: ${e.javaClass.simpleName}", plainServer = true, cause = e)
                    e.lostConnection() -> TlsConnectionLostException(e)
                    else -> TlsHandshakeException("TLS handshake failed: ${e.javaClass.simpleName}", plainServer = false, cause = e)
                }
            } finally {
                deadline.cancel(false)
            }
            if (!state.compareAndSet(HANDSHAKING, DONE) && expired()) throw ConnectTimeoutException("no TLS answer within $timeoutMs ms", SocketTimeoutException())
            val session = ssl.session
            val chain = session.peerCertificates.filterIsInstance<X509Certificate>()
            val leaf = chain.firstOrNull() ?: throw TlsHandshakeException("the camera sent no certificate", plainServer = false)
            val seen = CertificateFingerprint.of(leaf)
            // Review of PR #276, S5: a remembered certificate is the only one; Android's trust
            // counts only while none is remembered.
            val system = pin.isEmpty() && systemTrust?.let { trust ->
                runCatching { trust.accepts(chain.toTypedArray(), authType(session), host, session) }.getOrDefault(false)
            } == true
            when {
                pin.isNotEmpty() -> if (pin != seen) throw CertificateChangedException(seen, pin)
                !system -> throw CertificateNotConfirmedException(seen)
            }
            // Media3 reads without a time limit; the watchdog watches the data.
            ssl.soTimeout = 0
            onSecured(TlsPeer(seen, trustedBySystem = system, protocol = session.protocol.orEmpty()))
            return SecuredSocket(ssl, traffic, guard)
        } catch (e: Throwable) {
            runCatching { ssl.close() }
            runCatching { plain.close() }
            throw e
        }
    }

    /** What TLS 1.2 calls the kind of key exchange; TLS 1.3 names none. */
    private fun authType(session: SSLSession): String =
        session.cipherSuite.orEmpty().let { suite ->
            when {
                suite.startsWith("TLS_ECDHE_ECDSA") -> "ECDHE_ECDSA"
                suite.startsWith("TLS_ECDHE_RSA") -> "ECDHE_RSA"
                suite.startsWith("TLS_RSA") -> "RSA"
                else -> "GENERIC"
            }
        }

    /**
     * Takes every certificate during the handshake; the decision follows right after it, from the
     * certificates of the session, before anything is sent ([secure]). The session holds them also
     * when it was resumed, when no check runs at all. An extended trust manager, so that the JDK
     * adds no checks of its own around it.
     */
    private class Recorder : X509ExtendedTrustManager() {
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = Unit

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?): Unit = refuse()
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?): Unit = refuse()
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?): Unit = refuse()

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

        private fun refuse(): Nothing = throw java.security.cert.CertificateException("the app is no server")
    }

    public companion object {
        /** The port of RTSPS when the address names none (RFC 7826). */
        public const val DEFAULT_PORT: Int = 322

        internal val PROTOCOLS = setOf("TLSv1.3", "TLSv1.2")
    }
}

/**
 * F4b: whether Android trusts the certificate [chain] of a camera for [host], with dates, issuer and
 * name, as it would for a web page. Implemented by the app with the trust store of the system.
 */
public fun interface SystemTrust {
    public fun accepts(chain: Array<X509Certificate>, authType: String, host: String, session: SSLSession): Boolean
}

/** F4b: an accepted TLS connection: the certificate's [fingerprint], how it was accepted, the TLS version. */
public data class TlsPeer(val fingerprint: String, val trustedBySystem: Boolean, val protocol: String)

/**
 * F4b: the fingerprint of a camera's certificate: SHA-256 over the whole certificate, as browsers
 * and `openssl x509 -fingerprint -sha256` show it, so that the user can compare it with what the
 * camera's own web page shows. Stored as 64 lower-case hex digits.
 */
public object CertificateFingerprint {

    public fun of(certificate: X509Certificate): String = of(certificate.encoded)

    public fun of(encoded: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(encoded).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /** [text] as stored: 64 hex digits, colons and spaces taken out; null if it is no fingerprint. */
    public fun normalized(text: String): String? {
        val hex = text.filterNot { it == ':' || it.isWhitespace() }.lowercase()
        return hex.takeIf { it.length == HEX_DIGITS && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
    }

    /**
     * For the screen: upper-case pairs with colons, as browsers show them, in [lines] lines of even
     * length (two lines of 16 pairs for a phone). Empty for no fingerprint.
     */
    public fun display(fingerprint: String, lines: Int = 2): String {
        val hex = normalized(fingerprint) ?: return ""
        val pairs = hex.uppercase().chunked(2)
        val perLine = (pairs.size + lines - 1) / lines
        return pairs.chunked(perLine).joinToString("\n") { it.joinToString(":") }
    }

    /** For the diagnostic log: the first four pairs, enough to tell two certificates apart. */
    public fun short(fingerprint: String): String =
        normalized(fingerprint)?.uppercase()?.take(8)?.chunked(2)?.joinToString(":")?.plus("…") ?: "none"

    private const val HEX_DIGITS = 64
}

/** F4b: the TLS of a camera failed; retrying alone does not help. */
public sealed class CameraTlsException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** No certificate is remembered for the camera, and Android does not trust the one it showed. */
public class CertificateNotConfirmedException(public val fingerprint: String) :
    CameraTlsException("the camera's certificate ${CertificateFingerprint.short(fingerprint)} is not confirmed")

/** The camera showed another certificate than the one remembered for it. */
public class CertificateChangedException(public val fingerprint: String, public val remembered: String) :
    CameraTlsException(
        "the camera's certificate changed from ${CertificateFingerprint.short(remembered)} to ${CertificateFingerprint.short(fingerprint)}",
    )

/**
 * F4b: the connection was reset or closed during the TLS handshake, without an alert. That is no
 * TLS problem but a lost connection, as it would be for a plain camera: the attempt is retried.
 */
public class TlsConnectionLostException(cause: Throwable) :
    SocketException("the connection ended during the TLS handshake: ${cause.javaClass.simpleName}") {
    init {
        initCause(cause)
    }
}

/**
 * The TLS handshake failed. [plainServer]: what answered speaks no TLS, most likely plain RTSP at
 * that port (the address should begin with `rtsp://`, or name the camera's RTSPS port).
 */
public class TlsHandshakeException(message: String, public val plainServer: Boolean, cause: Throwable? = null) :
    CameraTlsException(message, cause)

/** F4b: what kept a camera's TLS from working, as the texts tell it. */
public enum class TlsProblem(public val words: String) {
    NOT_CONFIRMED("certificate not confirmed"),
    CHANGED("certificate changed"),
    PLAIN_SERVER("no TLS at this port"),
    HANDSHAKE_FAILED("TLS handshake failed"),
}

/** F4b: the TLS problem in this error or its causes, or null if there is none. */
public fun Throwable.tlsProblem(): TlsProblem? = tlsError()?.let { error ->
    when (error) {
        is CertificateNotConfirmedException -> TlsProblem.NOT_CONFIRMED
        is CertificateChangedException -> TlsProblem.CHANGED
        is TlsHandshakeException -> if (error.plainServer) TlsProblem.PLAIN_SERVER else TlsProblem.HANDSHAKE_FAILED
    }
}

/** F4b: the fingerprint of the certificate the camera showed, if a certificate was the problem. */
public fun Throwable.refusedCertificate(): String? = when (val error = tlsError()) {
    is CertificateNotConfirmedException -> error.fingerprint
    is CertificateChangedException -> error.fingerprint
    else -> null
}

/** F4b: the certificate remembered for the address, if the camera showed another one. */
public fun Throwable.replacedCertificate(): String? = (tlsError() as? CertificateChangedException)?.remembered

private fun Throwable.tlsError(): CameraTlsException? {
    var found: CameraTlsException? = null
    anyInChain { error -> (error as? CameraTlsException)?.also { found = it } != null }
    return found
}

/**
 * Whether a failed handshake met something that speaks no TLS. Conscrypt (BoringSSL) says
 * WRONG_VERSION_NUMBER when the answer is no TLS record (an RTSP answer begins "RTSP/1.0"), the JDK
 * "Unsupported or unrecognized SSL message".
 */
private fun Throwable.saysPlain(): Boolean = anyInChain { error ->
    val message = error.message.orEmpty()
    PLAIN_SIGNS.any { message.contains(it, ignoreCase = true) }
}

/**
 * Whether a failed handshake lost its connection rather than failed as TLS: a reset or an end of
 * the stream below it, without an alert. The JDK and Conscrypt wrap those in an SSL exception.
 */
private fun Throwable.lostConnection(): Boolean = anyInChain { error ->
    if (error is SocketException && error !is TlsConnectionLostException || error is EOFException) return@anyInChain true
    val message = error.message.orEmpty()
    LOST_SIGNS.any { message.contains(it, ignoreCase = true) }
}

private val LOST_SIGNS = listOf(
    "Connection reset",
    "Broken pipe",
    "I/O error during system call",
    "Remote host terminated the handshake",
    "closed by peer",
    "Connection closed",
    "Socket closed",
)

private const val HANDSHAKING = 0
private const val DONE = 1
private const val EXPIRED = 2

private val DEADLINES = ScheduledThreadPoolExecutor(1) { task -> Thread(task, "tls-deadline").apply { isDaemon = true } }
    .apply { removeOnCancelPolicy = true }

private val PLAIN_SIGNS = listOf("WRONG_VERSION_NUMBER", "unrecognized SSL message", "plaintext connection", "HTTP_REQUEST")

/**
 * The encrypted connection as the player sees it: what it reads passes the counting of F19 and the
 * guard of issue #140 after decryption, as the bytes of a plain camera do. Everything else is the
 * TLS socket's.
 */
internal class SecuredSocket(
    private val ssl: SSLSocket,
    traffic: SessionTraffic?,
    guard: RtpWrapGuard?,
) : Socket() {

    @Volatile
    private var closedHere = false
    private val reading = ReadSide(traffic, guard) { closedHere }

    override fun getInputStream(): InputStream = reading.wrap(ssl.inputStream)

    /** F1: each header of a request on one line, as on a plain connection ([OneLineHeaders]). */
    override fun getOutputStream(): OutputStream = OneLineHeaders(ssl.outputStream)

    override fun close() {
        closedHere = true
        ssl.close()
    }

    override fun isClosed(): Boolean = ssl.isClosed
    override fun isConnected(): Boolean = ssl.isConnected
    override fun isBound(): Boolean = ssl.isBound
    override fun isInputShutdown(): Boolean = ssl.isInputShutdown
    override fun isOutputShutdown(): Boolean = ssl.isOutputShutdown
    override fun getInetAddress(): InetAddress? = ssl.inetAddress
    override fun getPort(): Int = ssl.port
    override fun getLocalAddress(): InetAddress? = ssl.localAddress
    override fun getLocalPort(): Int = ssl.localPort
    override fun getRemoteSocketAddress(): SocketAddress? = ssl.remoteSocketAddress
    override fun getLocalSocketAddress(): SocketAddress? = ssl.localSocketAddress
    override fun setSoTimeout(timeout: Int) {
        ssl.soTimeout = timeout
    }
    override fun getSoTimeout(): Int = ssl.soTimeout
    override fun setTcpNoDelay(on: Boolean) {
        ssl.tcpNoDelay = on
    }
    override fun getTcpNoDelay(): Boolean = ssl.tcpNoDelay
    override fun setKeepAlive(on: Boolean) {
        ssl.keepAlive = on
    }
    override fun getKeepAlive(): Boolean = ssl.keepAlive
    override fun toString(): String = "SecuredSocket(${ssl.session?.protocol}, ${ssl.inetAddress}:${ssl.port})"
}
