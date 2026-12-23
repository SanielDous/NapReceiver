package io.github.sanieldous.napreceiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** The tries of [EarConnection]. Plain logic, no emulator needed. */
class EarConnectionTest {

    private val log = mutableListOf<String>()

    private fun failingTimes(failures: Int): () -> String {
        var calls = 0
        return { if (calls++ < failures) throw IOException("timed out") else "connected" }
    }

    @Test
    fun aFirstTryThatAnswersLogsNoExtraTry() {
        assertEquals("connected", EarConnection.connect(3, "ear", { log += it }, failingTimes(0)))
        assertTrue(log.none { EarConnection.EXTRA_TRY in it })
    }

    @Test
    fun aLaterTryThatAnswersIsLoggedAsAnExtraTry() {
        assertEquals("connected", EarConnection.connect(3, "ear", { log += it }, failingTimes(2)))
        assertEquals(listOf("${EarConnection.EXTRA_TRY} 3"), log.filter { EarConnection.EXTRA_TRY in it })
    }

    @Test
    fun noAnswerInAnyTryIsTheHarnessNotTheApp() {
        val failure = runCatching { EarConnection.connect(3, "ear", { log += it }, failingTimes(3)) }.exceptionOrNull()
        assertTrue("$failure", failure is EarUnreachable)
        assertTrue(failure!!.message!!.startsWith(EarConnection.EAR_UNREACHABLE))
        assertEquals(3, log.count { "did not answer" in it })
    }

    @Test
    fun aFailureOtherThanTheConnectionIsNotRetried() {
        var calls = 0
        val failure = runCatching {
            EarConnection.connect<String>(3, "ear", { log += it }) { calls++; error("not a connection failure") }
        }.exceptionOrNull()
        assertTrue("$failure", failure is IllegalStateException)
        assertEquals(1, calls)
    }
}
