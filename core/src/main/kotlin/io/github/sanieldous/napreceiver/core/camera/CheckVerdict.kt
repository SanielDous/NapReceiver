package io.github.sanieldous.napreceiver.core.camera

/**
 * Issue #114, decision of 13.12.2026: what the check of a camera says about saving it. The app is
 * of no use without sound and of some use without a picture: a camera without sound cannot be
 * saved, one without a picture can. A check that did not get through decides nothing; then the
 * camera can still be saved unchecked, with a clear notice, as before the check existed.
 */
public enum class CheckVerdict {
    /** Picture and decoded sound arrived. */
    PICTURE_AND_SOUND,

    /** Decoded sound arrived, but the stream has no picture. Monitoring works. */
    SOUND_ONLY,

    /** The stream plays, but no sound arrives: no track, or none this phone can decode. */
    NO_SOUND,

    /** The check did not reach the stream; the result of the test says why. */
    NOT_REACHED,
    ;

    /** Whether the camera can be saved as checked. */
    public val passed: Boolean get() = this == PICTURE_AND_SOUND || this == SOUND_ONLY

    /** Whether the camera can be saved without a passed check: everything but a camera found without sound. */
    public val uncheckedSaveAllowed: Boolean get() = this != NO_SOUND

    public companion object {
        /**
         * Whether a check that failed for [reason] may be passed by, saving the camera unchecked:
         * only when the camera or its stream did not answer (it may be off, or busy; also through a
         * VPN app, which may have sent the request into its tunnel), or when the
         * phone had no way to it at that moment (no Wi-Fi, or a VPN app that sends everything over
         * mobile data, N4a): the camera may be fine, and monitoring will start once the phone is
         * back in the Wi-Fi or the VPN lets it through. Not after a
         * refused sign-in, a path the camera does not know, a missing permission or a running
         * monitoring: then saving would store what is known not to work, or nothing was tried.
         *
         * The ways of issue #131 go with their nearest: no answer through the VPN over mobile data
         * as [ConnectionFailure.NO_ANSWER_THROUGH_VPN]; no Wi-Fi and no usable VPN as
         * [ConnectionFailure.NO_WIFI]; a connection that left past the VPN as
         * [ConnectionFailure.VPN_BLOCKS_HOME_NETWORK]; and a camera stored by name behind a VPN
         * without a DNS server as well, because the camera was not asked and its name works at home.
         */
        public fun uncheckedSaveAllowed(reason: ConnectionFailure): Boolean = when (reason) {
            ConnectionFailure.NO_ANSWER, ConnectionFailure.NO_ANSWER_THROUGH_VPN, ConnectionFailure.NO_WIFI,
            ConnectionFailure.VPN_BLOCKS_HOME_NETWORK, ConnectionFailure.STREAM_UNREADABLE,
            ConnectionFailure.NO_ANSWER_THROUGH_VPN_OVER_MOBILE_DATA, ConnectionFailure.NO_WIFI_OR_VPN,
            ConnectionFailure.NOT_IN_VPN, ConnectionFailure.VPN_WITHOUT_NAME_SERVER,
            -> true
            ConnectionFailure.AUTHENTICATION_FAILED, ConnectionFailure.STREAM_NOT_FOUND,
            ConnectionFailure.PERMISSION_MISSING, ConnectionFailure.MONITORING_RUNNING,
            // F4b: a certificate the user has to decide on, or TLS that cannot work at this address.
            ConnectionFailure.CERTIFICATE_NOT_CONFIRMED, ConnectionFailure.CERTIFICATE_CHANGED,
            ConnectionFailure.NO_TLS, ConnectionFailure.TLS_FAILED,
            -> false
        }

        /**
         * F1, issue #132: a background stream of its own is used while the app is not on screen,
         * so it counts only once it played with decoded sound, as the main stream does; without one
         * of its own ([background] null) the main stream runs in the background. A background that
         * did not pass would end in an alarm soon after the screen is locked.
         */
        public fun backgroundPassed(background: StreamTrial?): Boolean = background == null || background.passed

        /** Whether the camera may be saved as checked: its main stream passed, and its background stream of its own if any. */
        public fun savedAsChecked(main: CheckVerdict, background: StreamTrial?): Boolean = main.passed && backgroundPassed(background)

        /**
         * For a background stream of its own that did not pass: whether the camera may still be saved
         * unchecked with it. Not after it played without sound (f2: known not to work), otherwise as
         * for its failure ([uncheckedSaveAllowed]). Saving without a background stream of its own is
         * always possible once the main stream passed.
         */
        public fun backgroundUncheckedSaveAllowed(background: StreamTrial): Boolean =
            !background.passed && background.failure?.let(::uncheckedSaveAllowed) == true

        /**
         * [soundArrived]: decoded sound of the stream reached the level meter in time. A track the
         * stream names is not enough, because the watchdog counts decoded sound (F19).
         */
        public fun of(result: ConnectionTestResult, soundArrived: Boolean): CheckVerdict = when (result) {
            is ConnectionTestResult.Failed -> NOT_REACHED
            is ConnectionTestResult.Reachable -> when {
                !result.hasAudio || !soundArrived -> NO_SOUND
                // Issue #323: a picture track no decoder of the phone takes is no picture. Issue
                // #356: such a stream ([ConnectionTestResult.Reachable.pictureUnplayable]) has the
                // same verdict; only the words of the page differ.
                result.hasPicture -> PICTURE_AND_SOUND
                else -> SOUND_ONLY
            }
        }
    }
}
