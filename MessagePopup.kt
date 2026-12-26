package dev.codesurgen.ruta

/**
 * "Message popup" (More › Alerts, opt-in, default off): a new message shows as the cluster's
 * incoming-call popup instead of on the music line. While [MessagePopup.showing] is set the link
 * sends call state INCOMING in 0x0301 and the sender as caller text in 0x0302, exactly the frames of
 * a real incoming call, for at most [MessagePopups.SHOW_MS]; then call state NONE again. The
 * handlebar's accept reads the message aloud on the phone, reject dismisses; neither reaches the
 * telephony code. Rules, all checked here:
 *  - a real call always wins: none may be up to show a popup, and one cancels it at once;
 *  - never while the Popup test ([ClusterLab]) runs;
 *  - never while Maps navigates and the next turn is closer than [MessagePopups.NEAR_TURN_M]
 *    (an unknown distance counts as close), and a popup is taken down when a turn comes that close;
 *  - at most one popup per [MessagePopups.MIN_GAP_MS].
 * A message that gets no popup goes to the music line instead ([MessageAlerter]). Like the Popup
 * test's steps this is an override source for the call state in ScooterConnection.sendPhoneStatus,
 * kept as its own state machine. Pure Kotlin (host tests).
 */
object MessagePopups {
    /** How long a popup stays without a press. */
    const val SHOW_MS = 8_000L
    /** At most one popup per this interval; other messages show on the music line. */
    const val MIN_GAP_MS = 120_000L
    /** No popup while the next turn is closer than this. */
    const val NEAR_TURN_M = 300
    /** An accept/reject this soon after a popup timed out is still the popup's (it must not reach telephony). */
    const val PRESS_GRACE_MS = 1_500L
}

class MessagePopup(
    private val showMs: Long = MessagePopups.SHOW_MS,
    private val minGapMs: Long = MessagePopups.MIN_GAP_MS,
    private val graceMs: Long = MessagePopups.PRESS_GRACE_MS
) {
    /**
     * [enabled]: both switches are on (and no demo); [ready]: the link is READY with 0x0301 and
     * 0x0302; [inCall]: the phone has a call in any state, ringing and just-ended included;
     * [labRunning]: the Popup test runs; [navigating]: Maps has a route; [turnMeters]: counted-down
     * distance to the next turn, null when unknown.
     */
    data class Conditions(
        val enabled: Boolean, val ready: Boolean, val inCall: Boolean, val labRunning: Boolean,
        val navigating: Boolean, val turnMeters: Int?
    ) {
        val nearTurn: Boolean get() = navigating && (turnMeters ?: 0) < MessagePopups.NEAR_TURN_M
    }

    /** What [offer] decided; everything but [SHOWN] means: use the music line. */
    enum class Offer { SHOWN, OFF, NOT_READY, CALL, POPUP_TEST, NEAR_TURN, BUSY, TOO_SOON }

    enum class Cleared { TIMEOUT, CALL, POPUP_TEST, NEAR_TURN, OFF }

    /** A popup [tick] took down. */
    data class Change(val reason: Cleared, val notice: MessageNotice)

    enum class Press {
        /** No popup: the press is an ordinary call button. */
        NONE,
        /** Accept on a popup: read [Pressed.notice] aloud. */
        READ,
        /** Reject on a popup. */
        DISMISSED,
        /** The popup just timed out: consume the press, do nothing. */
        LATE
    }

    data class Pressed(val press: Press, val notice: MessageNotice? = null)

    /** The message on the display as a call popup; null = no override, the real call state goes out. */
    var showing: MessageNotice? = null; private set
    private var shownAt = 0L
    private var lastShownAt: Long? = null
    private var closedAt: Long? = null

    /** Caller text (0x0302) of the popup: the sender (a name, a group or "New message"; never a number or the text). */
    val caller: CallerInfo? get() = showing?.let { CallerInfo(it.sender) }

    /** A new message: [Offer.SHOWN] when it now shows as a popup. */
    fun offer(notice: MessageNotice, now: Long, conditions: Conditions): Offer {
        val last = lastShownAt
        val verdict = when {
            !conditions.enabled -> Offer.OFF
            !conditions.ready -> Offer.NOT_READY
            conditions.inCall -> Offer.CALL
            conditions.labRunning -> Offer.POPUP_TEST
            conditions.nearTurn -> Offer.NEAR_TURN
            showing != null -> Offer.BUSY
            last != null && now - last < minGapMs -> Offer.TOO_SOON
            else -> Offer.SHOWN
        }
        if (verdict == Offer.SHOWN) { showing = notice; shownAt = now; lastShownAt = now; closedAt = null }
        return verdict
    }

    /** 1 Hz, on every phone change and when the time is up. Null when nothing changed. */
    fun tick(now: Long, conditions: Conditions): Change? {
        val current = showing ?: return null
        val reason = when {
            conditions.inCall -> Cleared.CALL
            !conditions.enabled || !conditions.ready -> Cleared.OFF
            conditions.labRunning -> Cleared.POPUP_TEST
            conditions.nearTurn -> Cleared.NEAR_TURN
            now - shownAt >= showMs -> Cleared.TIMEOUT
            else -> return null
        }
        showing = null
        // Only a popup that went by itself leaves a grace period; after a real call every press is the call's.
        closedAt = if (reason == Cleared.TIMEOUT || reason == Cleared.NEAR_TURN) now else null
        return Change(reason, current)
    }

    /** Handlebar accept ([accept]) or reject. Anything but [Press.NONE] is consumed: it never reaches telephony. */
    fun press(accept: Boolean, now: Long): Pressed {
        val current = showing
        val closed = closedAt
        closedAt = null
        if (current != null) {
            showing = null
            return if (accept) Pressed(Press.READ, current) else Pressed(Press.DISMISSED, current)
        }
        return Pressed(if (closed != null && now - closed in 0..graceMs) Press.LATE else Press.NONE)
    }

    /** Link down: forgets everything, including the rate limit. */
    fun reset() {
        showing = null; shownAt = 0L; lastShownAt = null; closedAt = null
    }

    companion object {
        /** Log line for a new message's [offer], without any name; null when not worth a line (the switch is off). */
        fun describe(offer: Offer, notice: MessageNotice): String? = when (offer) {
            Offer.SHOWN -> "Message popup shown (${notice.app})"
            Offer.OFF -> null
            Offer.NOT_READY -> "Message popup not shown (no call display); music line instead"
            Offer.CALL -> "Message popup not shown (call); music line instead"
            Offer.POPUP_TEST -> "Message popup not shown (popup test); music line instead"
            Offer.NEAR_TURN -> "Message popup not shown (turn ahead); music line instead"
            Offer.BUSY -> "Message popup not shown (one is showing); music line instead"
            Offer.TOO_SOON -> "Message popup not shown (one in the last ${MessagePopups.MIN_GAP_MS / 60_000} min); music line instead"
        }

        fun describe(change: Change): String = when (change.reason) {
            Cleared.TIMEOUT -> "Message popup closed"
            Cleared.CALL -> "Message popup closed (call)"
            Cleared.POPUP_TEST -> "Message popup closed (popup test)"
            Cleared.NEAR_TURN -> "Message popup closed (turn ahead)"
            Cleared.OFF -> "Message popup closed (off)"
        }
    }
}
