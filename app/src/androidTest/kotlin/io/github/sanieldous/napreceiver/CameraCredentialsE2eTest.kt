package io.github.sanieldous.napreceiver

import android.util.Base64
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import java.net.URLEncoder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Block 5 of the big run, "camera variety" (issue #264): the names and credentials of real
 * households. The [TrackRelay] plays a camera with an account of its own ([TrackRelay.account]):
 * it asks for the sign-in with Digest or Basic, checks it as a camera does, and passes the stream
 * of the test camera's "cam". (The test camera itself, MediaMTX 1.9.3, takes only a few characters
 * in a password, and its Basic sign-in refuses a password with a colon.) One account's user name
 * and password hold a space, `+ & @ : / ? # %`, a percent sign followed by hex digits (`%41`, which
 * must not be decoded twice) and letters outside ASCII; the other has a password of 64 characters,
 * whose `user:password` is longer than one line of Base64 (57 bytes).
 *
 * Each account is set up on the user's way through the real app with a long camera name full of
 * odd characters: the check passes, the camera is saved with the credentials as typed and the
 * address without them (F4), the home screen shows the name; monitoring connects with the tone,
 * connects again by itself after the connection dropped (F16, a new sign-in), and neither the
 * name (N4, F1a) nor the credentials in any form (F4) are in the diagnostic log, detailed as it is.
 *
 * - [Entry.FIELDS]: the credentials in their own fields (F1, "Anmelden"), Digest as most cameras ask.
 * - [Entry.PASTED]: Basic, the whole address pasted, the credentials percent-encoded in it apart from an `@`
 *   and a `:` of the password: they come into their fields, and a sentence says so; "die Anmeldung
 *   endet am letzten @ vor dem Host (ein Passwort mit @ bleibt ganz)" (F1, F4).
 * - [Entry.LONG_PASSWORD]: Basic, the 64 characters in the field. Media3 1.11.1 encodes the Basic
 *   sign-in with Android's `Base64.DEFAULT`, which breaks a line after 76 characters; the app takes
 *   the break out before it sends the request (spec 16.2). The relay would read over a break, as the
 *   test camera does, but counts such requests, and the test expects none.
 *
 * Without `cameraVariety=all` only [Entry.FIELDS] and [Entry.PASTED] run (the pull request's sample;
 * PASTED is in it since it waited for a tag that does not exist from #299 on, unseen in pull requests).
 */
@RunWith(Parameterized::class)
class CameraCredentialsE2eTest(private val entry: Entry) {

    enum class Entry(val user: String, val password: String, val digest: Boolean) {
        FIELDS(ODD_USER, ODD_PASSWORD, digest = true),
        PASTED(ODD_USER, ODD_PASSWORD, digest = false),
        LONG_PASSWORD(LONG_USER, LONG_PASSWORD_TEXT, digest = false),
    }

    @get:Rule
    val compose = createEmptyComposeRule()

    private val flow = VarietyFlow(compose, entry.name)

    @Before
    fun setUp() {
        flow.prepare(VarietyFlow.SHORT)
    }

    @After
    fun tearDown() {
        flow.finish()
    }

    @Test
    fun oddCredentialsAndALongNameWork() {
        val relay = flow.openRelay()
        val testCamera = flow.cameraUrl(PATH)
        val (upstreamUser, upstreamPassword) = checkNotNull(RtspUrl.credentialsIn(testCamera))
        relay.account = TrackRelay.Account(entry.user, entry.password, entry.digest, upstreamUser, upstreamPassword)
        // The camera's address through the relay, without the credentials of the test camera.
        val address = RtspUrl.redacted(relay.route(testCamera))
        flow.open()
        when (entry) {
            Entry.PASTED -> pasteAddress(address)
            else -> flow.enterCamera(NAME, address, entry.user, entry.password)
        }
        flow.waitForTag("camera_check_passed", CHECK_WAIT_MS)
        assertTrue("the camera asked for the sign-in", relay.refused.get() > 0)
        assertTrue("and the app signed in with this account", relay.signedIn.get() > 0)
        flow.save()

        val saved = CameraStore(flow.context).all().single()
        assertEquals("the name as typed", NAME, saved.settings.name)
        assertTrue("F4: the credentials as typed", saved.credentials == Credentials(entry.user, entry.password))
        assertFalse("F4: the address without credentials: ${RtspUrl.redacted(saved.settings.mainUrl)}", '@' in saved.settings.mainUrl)
        assertTrue("the camera's address: ${saved.settings.mainUrl}", saved.settings.mainUrl.endsWith(":${relay.port}/$PATH"))
        flow.waitUntil("the home screen shows the name", VarietyFlow.UI_MS) {
            runCatching { compose.onAllNodesWithText(NAME, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }

        flow.startMonitoring()
        flow.assertToneArrives()
        assertNothingSecretInTheLog()

        // F16: the connection drops and comes back; the app signs in again by itself.
        val opened = relay.openedConnections.get()
        relay.cut()
        flow.waitUntil("the outage is seen", VarietyFlow.DETECTION_MS + VarietyFlow.TICKS_MS) {
            MonitorMode.state == WatchdogState.INTERRUPTED
        }
        relay.pass()
        flow.waitUntil("connected again", VarietyFlow.RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        assertTrue("a new connection signed in", relay.openedConnections.get() > opened)
        flow.assertToneArrives()
        assertFalse("back within the grace period: no alarm", MonitorMode.alarm)
        assertNothingSecretInTheLog()
        assertEquals("F1: requests with an Authorization broken into lines", 0, relay.brokenAuthorizations.get())
        flow.note("passed")
    }

    /**
     * F1, F4: the whole address pasted into its field; the credentials go to their own fields, and
     * a sentence says so. The fields are not touched by the test.
     */
    private fun pasteAddress(address: String) {
        flow.waitForTag("home_setup_camera")
        compose.onNodeWithTag("home_setup_camera").performClick()
        compose.enterCameraByHand()
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement(NAME)
        val withCredentials = address.replaceFirst("://", "://${pasted(entry.user)}:${pasted(entry.password, keep = "@:")}@")
        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement(withCredentials)
        flow.waitForTag("camera_credentials_moved")
        compose.tapAfterTyping("camera_signin_next") { compose.hasCameraTag("camera_check") }
    }

    /**
     * F4: no form of the credentials in the diagnostic log: as typed, percent-encoded (either case
     * of hex digits), `user:password`, and its Base64, whole and in the lines of 76 characters in
     * which Media3 asks Android for it. N4, F1a: nor the camera's name.
     */
    private fun assertNothingSecretInTheLog() {
        val log = DiagnosticLog.text()
        assertFalse("N4: the camera's name is not in the log", NAME in log)
        assertFalse("N4: no part of the camera's name in the log", NAME_WORD in log)
        val users = forms(entry.user)
        val passwords = forms(entry.password)
        val secrets = buildSet {
            addAll(users)
            addAll(passwords)
            for (user in users) {
                for (password in passwords) {
                    add("$user:$password")
                    val basic = Base64.encodeToString("$user:$password".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                    add(basic.trimEnd('='))
                    addAll(basic.chunked(BASE64_LINE).filter { it.length >= MIN_SECRET_CHARS })
                }
            }
        }
        val found = secrets.filter { it in log }
        assertTrue("F4: no credentials in the log, found ${found.size} form(s) (not shown)", found.isEmpty())
    }

    companion object {
        private const val PATH = "cam"

        /** A long name, of characters a parent might type; none of it may reach the log. */
        private const val NAME_WORD = "Sonnenschein"
        private const val NAME =
            "Zimmer \u00ab$NAME_WORD\u00bb \u2013 Bettchen am Fenster, Nachtlicht \ud83d\udc76 & <Spieluhr> \"Mond\" / 2. OG links \u00e9\u00e8 0123456789"

        /** Only for the relay's camera: space, + & @ : / ? # %41 and non-ASCII letters. */
        private const val ODD_USER = "nap user+\u00e4&1"
        private const val ODD_PASSWORD = "p@ss:w/rd?#%41 \u00fc\u20ac"

        /** Only for the relay's camera: 64 characters; `user:password` is 77 bytes, two lines of Base64. */
        private const val LONG_USER = "camera-admin"
        private const val LONG_PASSWORD_TEXT = "Long:pass/phrase@with?odd#chars%25and-0123456789-ABCDEFGHIJKLMNO"

        private const val CHECK_WAIT_MS = 60_000L
        private const val BASE64_LINE = 76
        private const val MIN_SECRET_CHARS = 6

        /** [text] percent-encoded for an address, every character but the unreserved and [keep]. */
        fun pasted(text: String, keep: String = ""): String = buildString {
            for (char in text) {
                if (char in keep) append(char) else append(URLEncoder.encode(char.toString(), "UTF-8").replace("+", "%20"))
            }
        }.replace("%7E", "~")

        /** [text] as typed and percent-encoded, with upper and lower case hex digits. */
        fun forms(text: String): Set<String> {
            val encoded = pasted(text)
            return setOf(text, encoded, encoded.replace(Regex("%[0-9A-F]{2}")) { it.value.lowercase() })
        }

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun entries(): List<Entry> = if (VarietyFlow.fullSet) Entry.values().toList() else listOf(Entry.FIELDS, Entry.PASTED)
    }
}
