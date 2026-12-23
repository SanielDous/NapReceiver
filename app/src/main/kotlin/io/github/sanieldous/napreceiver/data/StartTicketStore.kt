package io.github.sanieldous.napreceiver.data

import android.content.Context
import android.content.SharedPreferences
import io.github.sanieldous.napreceiver.core.start.StartTicket

/**
 * 14.3, F41, issue #261 (10): keeps the ticket that the app's notifications put into their tap, so
 * that only such a tap starts monitoring. In the app's private storage, never in a backup (S7) and
 * never in a log.
 *
 * It is no setting: it has a file of its own and is not part of a settings file.
 */
class StartTicketStore(context: Context) {

    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    /**
     * The ticket for the tap of a notification: the one still unused, so that the reminder after
     * a restart and the notice of an end both start, or a new one. A new ticket is on the disk
     * (commit) before any notification carries it, so that no tap holds a ticket the store lost;
     * a ticket that cannot be stored is not handed out (throws).
     */
    fun issue(): String = synchronized(LOCK) {
        preferences.getString(KEY_TICKET, null)?.takeIf(StartTicket::wellFormed)
            ?: StartTicket.create().also {
                check(preferences.edit().putString(KEY_TICKET, it).commit()) { "ticket not stored" }
            }
    }

    /**
     * Judges the request of an intent and uses the ticket up when it is accepted, so that the same
     * intent, handed over again, starts nothing. Removed on the disk (commit) before the start, so
     * that "once" holds even if the process dies during the start and Android hands the intent over
     * again.
     */
    fun redeem(requested: Boolean, carried: String?, fromHistory: Boolean): StartTicket.Verdict = synchronized(LOCK) {
        StartTicket.judge(requested, carried, preferences.getString(KEY_TICKET, null), fromHistory).also {
            if (it == StartTicket.Verdict.ACCEPTED) preferences.edit().remove(KEY_TICKET).commit()
        }
    }

    private companion object {
        /** One ticket for the whole process, whichever instance asks. */
        val LOCK = Any()
        const val PREFERENCES = "start_ticket"
        const val KEY_TICKET = "ticket"
    }
}
