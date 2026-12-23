package io.github.sanieldous.napreceiver

/**
 * The connection to the ear on the host, plain logic so that [EarConnectionTest] can check it
 * without an emulator. Only the connection is tried again, never a request: until a request is
 * sent nothing is measured, so a further try changes no result.
 *
 * Each further try is logged with [EXTRA_TRY], which e2e/host-ear-report.py counts. When every try
 * fails, the test fails with [EarUnreachable]: nothing was measured, so the failure says nothing
 * about the app, and audible-sound.yml repeats the class on a fresh emulator.
 */
internal object EarConnection {

    const val EXTRA_TRY = "the ear answered the connection only in try"

    fun <T> connect(tries: Int, where: String, log: (String) -> Unit, attempt: () -> T): T {
        var failure: Exception? = null
        for (number in 1..tries) {
            try {
                return attempt().also { if (number > 1) log("$EXTRA_TRY $number") }
            } catch (error: java.io.IOException) {
                log("the ear did not answer the connection in try $number: $error")
                failure = error
            }
        }
        throw EarUnreachable(
            "$EAR_UNREACHABLE: the ear on the host ($where) did not answer a connection in $tries tries; the emulator's " +
                "network to the host failed and nothing was measured; not a finding about the app. Last error: $failure",
        )
    }

    const val EAR_UNREACHABLE = "Harness: ear unreachable"
}

/** The ear could not be reached: see [EarConnection]. The message starts with [EarConnection.EAR_UNREACHABLE]. */
class EarUnreachable(message: String) : AssertionError(message)
