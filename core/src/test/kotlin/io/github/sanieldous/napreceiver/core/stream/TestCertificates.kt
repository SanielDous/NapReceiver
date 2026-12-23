package io.github.sanieldous.napreceiver.core.stream

import java.io.File
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * Key pairs for the TLS tests, made at run time with the `keytool` of the JDK that runs the tests,
 * so that no private key lives in the repository. Each is made once per test run, in the build
 * folder of core.
 */
internal object TestCertificates {

    private const val PASSWORD = "throwaway"
    private val folder: File by lazy {
        File(System.getProperty("user.dir"), "build/tmp/test-certificates").apply {
            deleteRecursively()
            mkdirs()
        }
    }
    private val keytool: String by lazy {
        val home = File(System.getProperty("java.home"))
        listOf("bin/keytool", "bin/keytool.exe").map { File(home, it) }.first { it.exists() }.path
    }

    /** A camera's own certificate, as cameras make them: signed by itself, for a name that is no address. */
    val camera: TestKeys by lazy { selfSigned("camera", "CN=camera") }

    /** Another one, as after the camera was reset or replaced. */
    val other: TestKeys by lazy { selfSigned("other", "CN=camera") }

    /** A camera's own certificate whose time ran out yesterday. */
    val expired: TestKeys by lazy { selfSigned("expired", "CN=camera", "-startdate", "-3d", "-validity", "1") }

    /** An authority, as the trust store of a system holds them. */
    val authority: TestKeys by lazy { selfSigned("authority", "CN=Test Authority", "-ext", "bc:c") }

    /** A certificate for camera.example, signed by [authority]. */
    val signed: TestKeys by lazy {
        val authorityStore = authority.file
        val file = File(folder, "signed.p12")
        run("-genkeypair", "-alias", "key", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=camera.example",
            "-validity", "30", "-keystore", file.path, "-storetype", "PKCS12", "-storepass", PASSWORD, "-keypass", PASSWORD)
        val request = File(folder, "signed.csr")
        val answer = File(folder, "signed.crt")
        run("-certreq", "-alias", "key", "-keystore", file.path, "-storepass", PASSWORD, "-file", request.path)
        run("-gencert", "-alias", "key", "-keystore", authorityStore.path, "-storepass", PASSWORD, "-infile", request.path,
            "-outfile", answer.path, "-ext", "san=dns:camera.example", "-validity", "30", "-rfc")
        run("-importcert", "-alias", "authority", "-keystore", file.path, "-storepass", PASSWORD, "-noprompt",
            "-file", authority.exported().path)
        run("-importcert", "-alias", "key", "-keystore", file.path, "-storepass", PASSWORD, "-file", answer.path)
        TestKeys(file)
    }

    private fun selfSigned(name: String, subject: String, vararg extra: String): TestKeys {
        val file = File(folder, "$name.p12")
        run("-genkeypair", "-alias", "key", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", subject, "-validity", "30",
            "-keystore", file.path, "-storetype", "PKCS12", "-storepass", PASSWORD, "-keypass", PASSWORD, *extra)
        return TestKeys(file)
    }

    private fun run(vararg args: String) {
        val process = ProcessBuilder(listOf(keytool) + args).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "keytool ${args.first()} failed: $output" }
    }

    class TestKeys(val file: File) {
        private val store: KeyStore by lazy {
            KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, PASSWORD.toCharArray()) } }
        }

        val certificate: X509Certificate get() = store.getCertificate("key") as X509Certificate

        val fingerprint: String get() = CertificateFingerprint.of(certificate)

        /** A TLS context of a server that shows this certificate (and its chain). */
        fun serverContext(protocols: String = "TLS"): SSLContext = SSLContext.getInstance(protocols).apply {
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            keys.init(store, PASSWORD.toCharArray())
            init(keys.keyManagers, null, null)
        }

        /** The certificate alone, in a file, for another keystore. */
        fun exported(): File = File(file.path.removeSuffix(".p12") + ".cer").also { out ->
            if (!out.exists()) out.writeBytes(certificate.encoded)
        }
    }
}
