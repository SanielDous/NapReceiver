package io.github.sanieldous.napreceiver.core.session

import kotlin.test.Test
import kotlin.test.assertEquals

class SessionAccessTest {

    @Test
    fun `the app itself may do everything`() {
        assertEquals(SessionRight.entries.toSet(), SessionAccess.rights(callerUid = OWN_UID, ownUid = OWN_UID))
    }

    @Test
    fun `another app may only acknowledge the alarm`() {
        for (uid in listOf(SYSTEM_UID, OTHER_APP_UID, UNKNOWN_UID)) {
            assertEquals(setOf(SessionRight.ACKNOWLEDGE_ALARM), SessionAccess.rights(callerUid = uid, ownUid = OWN_UID), "uid $uid")
        }
    }

    private companion object {
        const val OWN_UID = 10_123
        const val OTHER_APP_UID = 10_456
        const val SYSTEM_UID = 1_000
        const val UNKNOWN_UID = -1
    }
}
