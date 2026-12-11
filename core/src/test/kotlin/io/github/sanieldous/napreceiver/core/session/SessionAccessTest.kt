package io.github.sanieldous.napreceiver.core.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SessionAccessTest {

    @Test
    fun `the app itself may do everything`() {
        assertEquals(SessionRight.entries.toSet(), SessionAccess.rights(callerUid = OWN_UID, ownUid = OWN_UID))
    }

    @Test
    fun `another app may neither change the volume nor mute, stop or acknowledge`() {
        for (uid in listOf(SYSTEM_UID, OTHER_APP_UID, UNKNOWN_UID)) {
            val rights = SessionAccess.rights(callerUid = uid, ownUid = OWN_UID)
            assertTrue(rights.isEmpty(), "uid $uid got $rights")
        }
    }

    private companion object {
        const val OWN_UID = 10_123
        const val OTHER_APP_UID = 10_456
        const val SYSTEM_UID = 1_000
        const val UNKNOWN_UID = -1
    }
}
