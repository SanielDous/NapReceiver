package io.github.sanieldous.napreceiver.playback

import android.net.http.X509TrustManagerExtensions
import io.github.sanieldous.napreceiver.core.stream.SystemTrust
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSession
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * F4b: whether Android trusts a camera's certificate for its host as it would for a web page: the
 * trust store of the system (as the app's network rules allow it, without certificates the user
 * installed), the dates, and the host name. Such a certificate needs no question.
 */
object AndroidTrust : SystemTrust {

    private val trust: X509TrustManager by lazy {
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(null as KeyStore?) }
            .trustManagers
            .filterIsInstance<X509TrustManager>()
            .first()
    }

    override fun accepts(chain: Array<X509Certificate>, authType: String, host: String, session: SSLSession): Boolean =
        try {
            X509TrustManagerExtensions(trust).checkServerTrusted(chain, authType, host)
            HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session)
        } catch (_: Exception) {
            false
        }
}
