package dev.codesurgen.ruta

/**
 * "Show who messaged" (More › Alerts, on by default in this fork): while the scooter is linked and no
 * media plays, a new message from a messaging app puts the app and the sender on the cluster's
 * music line (0x0305 [MusicMeta]: title = app, artist = sender) for [MessageAlerts.SHOW_MS].
 * The last [MessageAlerts.INBOX_SIZE] notices are kept as an inbox the handlebar pages through
 * while an alert shows. Only names: a sender that is only a phone number shows as
 * [MessageAlerts.NO_NAME], and the message text is read only while "Show the message text" or
 * "Message popup" is on ([text] is null otherwise). Pure Kotlin (host tests); PhoneBridge extracts
 * the notice and ScooterConnection drives [MessageAlerter] and [MessagePopup].
 */
data class MessageNotice(
    val app: String, val sender: String, val text: String? = null,
    /** Token of the message to answer with [QuickReply]; null when it cannot be answered (a group, no reply action, switch off). */
    val replyKey: String? = null
) {
    /** What 0x0305 carries for the names alone: both fields ASCII-folded and cut to 14 characters. */
    val meta: MusicMeta get() = MusicMeta(app, sender)

    /** Never the sender or the text: a notice that ends up in a log line or an exception names only the app. */
    override fun toString(): String = "MessageNotice($app)"
}

/**
 * "Reply when I reject" (More › Alerts, opt-in, default off): rejecting a message popup answers that
 * chat with [TEXT] through the messenger's own reply action. Only ever after that press, only
 * one-to-one chats, at most once per chat and [minGapMs]. Pure Kotlin (host tests).
 */
class QuickReply(private val minGapMs: Long = 30 * 60_000L, private val settleMs: Long = 10_000L) {
    private val sentAt = LinkedHashMap<String, Long>()

    fun allowed(key: String, now: Long): Boolean = sentAt[key]?.let { now - it >= minGapMs } ?: true

    fun sent(key: String, now: Long) {
        sentAt.remove(key); sentAt[key] = now
        if (sentAt.size > 50) sentAt.remove(sentAt.keys.first())
    }

    /** The messenger re-posts its notification with our own reply in it: not a new message. */
    fun settling(key: String, now: Long): Boolean = sentAt[key]?.let { now - it < settleMs } ?: false

    companion object { const val TEXT = "I'm riding right now, I'll reply later." }
}

object MessageAlerts {
    /** How long one alert stays on the music line. */
    const val SHOW_MS = 8_000L
    /** With the message text on the second line an alert stays for one scroll through it, at most this long. */
    const val TEXT_SHOW_MAX_MS = 30_000L
    /** Notices the inbox keeps (newest last); older ones fall out. */
    const val INBOX_SIZE = 5
    /** A notice this old is forgotten when the next message arrives: paging shows this ride's messages, not yesterday's. */
    const val INBOX_MAX_AGE_MS = 30 * 60_000L
    /** Characters of the message text the second line scrolls through. */
    const val TEXT_SHOWN = 60
    /** Characters of the message text kept at all (read aloud from the popup). */
    const val TEXT_KEPT = 300
    /** At most one alert per this interval; messages in between coalesce to the latest sender. */
    const val MIN_GAP_MS = 10_000L
    /** A handlebar play/pause this soon after an alert timed out still only dismisses (the rider saw it). */
    const val PRESS_GRACE_MS = 1_500L
    /** Size of each 0x0305 field. */
    const val FIELD = 14
    /** Sender line when Android gives no usable name (a bare number, a summary, non-Latin script). */
    const val NO_NAME = "New message"

    private val APPS = mapOf(
        "com.whatsapp" to "WhatsApp", "com.whatsapp.w4b" to "WA Business",
        "com.google.android.apps.messaging" to "SMS", "com.android.mms" to "SMS", "com.samsung.android.messaging" to "SMS",
        "org.telegram.messenger" to "Telegram", "org.thoughtcrime.securesms" to "Signal", "com.facebook.orca" to "Messenger"
    )

    /** ≥ 6 digits: a phone number, not a name ("+91 98765 43210", "~ 98765 43210"). */
    private val NUMBER = Regex("""(?:\D*\d){6}""")
    /** "Alex (2 messages)" → "Alex". */
    private val COUNT_SUFFIX = Regex("""\s*\(\d+\s+[^)]*\)\s*$""")
    /** Summaries instead of a sender: "3 new messages", "5 messages from 2 chats", "New message". */
    private val SUMMARY = Regex("""^(?:\d+\s+)?(?:new\s+)?messages?\b""", RegexOption.IGNORE_CASE)

    /**
     * Title field: a known messenger's short name, "SMS" for the default SMS app, else the app's
     * [label] (Android's), else "Message". ASCII, at most [FIELD] characters.
     */
    fun appName(packageName: String, label: String?, defaultSms: Boolean = false): String =
        fit(APPS[packageName] ?: (if (defaultSms) "SMS" else null) ?: label.orEmpty()).ifEmpty { "Message" }

    /**
     * Artist field: in a group chat the conversation title (what Android gives as the group's
     * name), else the notification title (the sender). A phone number, a message-count summary or
     * the app's own name gives [NO_NAME]; "Alex (2 messages)" gives "Alex". ASCII, at most [FIELD].
     */
    fun sender(title: String?, conversationTitle: String?, group: Boolean, app: String): String {
        val raw = (if (group) conversationTitle?.takeIf { it.isNotBlank() } ?: title else title)?.trim().orEmpty()
        val name = raw.replace(COUNT_SUFFIX, "").trim()
        if (name.isEmpty() || NUMBER.containsMatchIn(name) || SUMMARY.containsMatchIn(name)) return NO_NAME
        if (name.equals(app, ignoreCase = true)) return NO_NAME
        val fitted = fit(name)
        return if (fitted.any { it.isLetterOrDigit() }) fitted else NO_NAME
    }

    /** [text]: the message itself, only when the rider turned its display or the popup on; null otherwise. */
    fun notice(
        packageName: String, label: String?, defaultSms: Boolean, title: String?, conversationTitle: String?, group: Boolean,
        text: String? = null
    ): MessageNotice {
        val app = appName(packageName, label, defaultSms)
        return MessageNotice(app, sender(title, conversationTitle, group, app), body(text))
    }

    /** Message text as kept: single spaces, at most [TEXT_KEPT] characters; null when there is none. */
    fun body(text: String?): String? =
        text?.replace(Regex("""\s+"""), " ")?.trim()?.take(TEXT_KEPT)?.trimEnd()?.takeIf { it.isNotEmpty() }

    /**
     * First line of an alert: the app, with the inbox position in front when the inbox holds more
     * than one notice ("2of3 WhatsApp"). Written "2of3", not "2/3": the song fields carry only
     * letters, digits, '+' and spaces ([IcbtText]), so a '/' would arrive as "23".
     */
    fun title(app: String, position: Int, count: Int): String = if (count > 1) "${position}of$count $app" else app

    /**
     * Second line: the sender; with [withText] and a text, "Sender: first [TEXT_SHOWN] characters"
     * (the ':' is dropped on the wire, the line scrolls through [MusicText.marquee]).
     */
    fun senderLine(notice: MessageNotice, withText: Boolean): String {
        val text = if (withText) notice.text?.take(TEXT_SHOWN)?.trim().orEmpty() else ""
        return if (text.isEmpty()) notice.sender else "${notice.sender}: $text"
    }

    /** What the phone reads aloud for [notice] (popup, handlebar accept): who, then the text when there is one. */
    fun spoken(notice: MessageNotice): String {
        val app = if (notice.app == "Message") "" else "${notice.app} "
        val who = if (notice.sender == NO_NAME) "New ${app}message" else "${app}message from ${notice.sender}".replaceFirstChar { it.uppercase() }
        return if (notice.text.isNullOrBlank()) who else "$who. ${notice.text}"
    }

    /**
     * ASCII as the music field carries it (accents folded, other characters dropped, see
     * [IcbtText]), single spaces, cut to [FIELD] without a trailing space. Non-Latin letters
     * become nothing rather than '?'.
     */
    fun fit(text: String): String =
        IcbtText.sanitize(text, "").replace('?', ' ').replace(Regex("""\s+"""), " ").trim().take(FIELD).trimEnd()
}

/**
 * The message inbox and when one of its notices shows on the music line. Inputs are a monotonic
 * clock in ms and the current [Conditions]; [lines] is what 0x0305 should carry instead of the
 * music (null = the normal music state: the song, or empty). Not thread-safe: call from one thread.
 *
 *  - [message]: kept in the inbox (the last [MessageAlerts.INBOX_SIZE]) while the switch is on and
 *    the link is up. Shown at once when allowed and no alert was shown in the last
 *    [MessageAlerts.MIN_GAP_MS]; otherwise queued (a burst shows only its latest) or, when not
 *    allowed (a call, or music without "also while music plays"), only kept for paging later.
 *  - [tick] (1 Hz and on every phone change): clears after [MessageAlerts.SHOW_MS], at once when a
 *    call rings, music starts (unless alerts may cover it), the switch goes off or the link goes;
 *    shows a queued alert once the gap allows. The song text comes back when [lines] is null again.
 *  - [press] (handlebar play/pause): dismisses a showing alert and reports the press consumed, so it
 *    does not start or pause music; also right after a timeout ([MessageAlerts.PRESS_GRACE_MS]).
 *  - [page] (handlebar next/previous): while an alert shows, moves to the newer/older notice
 *    (wrapping around), restarts the timer and reports the press consumed, so no track is skipped.
 */
class MessageAlerter(
    private val showMs: Long = MessageAlerts.SHOW_MS,
    private val minGapMs: Long = MessageAlerts.MIN_GAP_MS,
    private val graceMs: Long = MessageAlerts.PRESS_GRACE_MS,
    private val inboxSize: Int = MessageAlerts.INBOX_SIZE,
    private val maxAgeMs: Long = MessageAlerts.INBOX_MAX_AGE_MS
) {
    /**
     * [enabled]: the switch is on (and no demo); [ready]: the link is READY with 0x0305;
     * [overMusic]: "Also while music plays" is on; [showText]: "Show the message text" is on.
     */
    data class Conditions(
        val enabled: Boolean, val ready: Boolean, val playing: Boolean, val inCall: Boolean,
        val overMusic: Boolean = false, val showText: Boolean = false
    ) {
        /** Notices are kept for paging. */
        val listening: Boolean get() = enabled && ready
        /** An alert may show now. */
        val allowed: Boolean get() = listening && !inCall && (!playing || overMusic)
    }

    /** [KEPT]: in the inbox, not shown (a call is up, or music plays); [IGNORED]: not even kept. */
    enum class Outcome { SHOWN, QUEUED, KEPT, IGNORED, CLEARED_TIMEOUT, CLEARED_MUSIC, CLEARED_CALL, CLEARED_OFF }

    /** What [message]/[tick] did; [notice] is the alert shown or cleared. */
    data class Change(val outcome: Outcome, val notice: MessageNotice?)

    private class Entry(val notice: MessageNotice, val at: Long)

    /** Oldest first. */
    private val inbox = ArrayList<Entry>()
    /** Inbox index of the notice on the display; -1 when none shows. */
    private var index = -1
    var pending: MessageNotice? = null; private set
    private var shownAt = 0L
    private var lastShownAt: Long? = null
    private var timedOutAt: Long? = null

    val showing: MessageNotice? get() = inbox.getOrNull(index)?.notice
    /** The inbox, oldest first. */
    val notices: List<MessageNotice> get() = inbox.map { it.notice }
    val size: Int get() = inbox.size
    /** 1-based inbox position of the showing notice; 0 when none shows. */
    val position: Int get() = index + 1

    /** The names-only alert lines, or null for the normal music state. */
    val meta: MusicMeta? get() = lines(withText = false)

    /**
     * What 0x0305 should carry now, or null for the normal music state: "2of3 WhatsApp" over the
     * sender, with the message text behind the sender when [withText] and the notice has one.
     * Uncut: the caller scrolls lines longer than the display shows ([MusicText.scrolled]).
     */
    fun lines(withText: Boolean): MusicMeta? {
        val current = showing ?: return null
        return MusicMeta(MessageAlerts.title(current.app, index + 1, inbox.size), MessageAlerts.senderLine(current, withText))
    }

    fun message(notice: MessageNotice, now: Long, conditions: Conditions): Change {
        if (!conditions.listening) return Change(Outcome.IGNORED, notice)
        store(notice, now)
        if (!conditions.allowed) return Change(Outcome.KEPT, notice)
        val last = lastShownAt
        if (index >= 0 || (last != null && now - last < minGapMs)) {
            pending = notice
            return Change(Outcome.QUEUED, notice)
        }
        return show(now)
    }

    /** Keeps [notice] in the inbox without showing it here (it showed as a popup instead). */
    fun keep(notice: MessageNotice, now: Long, conditions: Conditions) {
        if (conditions.listening) store(notice, now)
    }

    /** Null when nothing changed. */
    fun tick(now: Long, conditions: Conditions): Change? {
        val current = showing
        if (current != null) {
            val reason = when {
                !conditions.listening -> Outcome.CLEARED_OFF
                conditions.inCall -> Outcome.CLEARED_CALL
                conditions.playing && !conditions.overMusic -> Outcome.CLEARED_MUSIC
                now - shownAt >= duration(current, conditions) -> Outcome.CLEARED_TIMEOUT
                else -> return null
            }
            index = -1
            if (reason == Outcome.CLEARED_TIMEOUT) timedOutAt = now else { pending = null; timedOutAt = null }
            if (reason == Outcome.CLEARED_OFF) inbox.clear()
            return Change(reason, current)
        }
        // Switched off or unlinked: nothing is remembered.
        if (!conditions.listening) inbox.clear()
        if (pending == null) return null
        if (!conditions.allowed || inbox.isEmpty()) { pending = null; return null }
        val last = lastShownAt
        if (last != null && now - last < minGapMs) return null
        return show(now)
    }

    /** True when the press was for the alert (dismissed, or it just timed out): do not pass it on. */
    fun press(now: Long): Boolean {
        if (index < 0) return grace(now)
        index = -1; pending = null; timedOutAt = null
        return true
    }

    /**
     * Handlebar next ([forward]: the newer notice) / previous (the older one), wrapping around.
     * True when the press was for the alert (paged, or it just timed out): do not skip a track.
     */
    fun page(forward: Boolean, now: Long): Boolean {
        if (index < 0) return grace(now)
        val count = inbox.size
        index = (index + if (forward) 1 else count - 1) % count
        shownAt = now; timedOutAt = null
        // The rider has reached the newest notice: it does not need to show itself again.
        if (index == count - 1) pending = null
        return true
    }

    fun reset() {
        inbox.clear(); index = -1; pending = null; lastShownAt = null; timedOutAt = null; shownAt = 0L
    }

    /** A press right after a timeout was meant for the alert the rider just saw; used once. */
    private fun grace(now: Long): Boolean {
        val timedOut = timedOutAt
        timedOutAt = null
        return timedOut != null && now - timedOut in 0..graceMs
    }

    /** How long [current] stays: [showMs]; with its text on the display, one scroll through it (capped). */
    private fun duration(current: MessageNotice, conditions: Conditions): Long {
        if (!conditions.showText || current.text == null) return showMs
        val pass = MusicText.passMs(MessageAlerts.senderLine(current, withText = true))
        return pass.coerceIn(showMs, maxOf(showMs, MessageAlerts.TEXT_SHOW_MAX_MS))
    }

    /**
     * Adds [notice] as the newest; forgets stale notices (not while one shows) and the oldest beyond
     * [inboxSize]. One entry per conversation: a sender already in the inbox moves to the newest place
     * with its newer text, so five messages from one chat do not push everyone else out.
     */
    private fun store(notice: MessageNotice, now: Long) {
        if (index < 0) inbox.removeAll { now - it.at > maxAgeMs }
        val same = inbox.indexOfFirst { it.notice.app == notice.app && it.notice.sender == notice.sender }
        if (same >= 0) inbox.removeAt(same)
        inbox += Entry(notice, now)
        // The display stays on the notice it shows: it follows its own sender, or moves down past the gap.
        if (same >= 0 && same == index) index = inbox.lastIndex else if (same in 0 until index) index--
        while (inbox.size > inboxSize) {
            inbox.removeAt(0)
            // The showing notice moved one place down; when it was the oldest itself, the next one takes its place.
            if (index > 0) index--
        }
    }

    /** Shows the newest notice. */
    private fun show(now: Long): Change {
        index = inbox.lastIndex; pending = null; shownAt = now; lastShownAt = now; timedOutAt = null
        return Change(Outcome.SHOWN, showing)
    }

    /** Log line for [change], without any name: "Message alert shown (WhatsApp)". Null when not worth a line. */
    fun describe(change: Change): String? {
        val app = change.notice?.app.orEmpty()
        return when (change.outcome) {
            Outcome.SHOWN -> "Message alert shown ($app)"
            Outcome.CLEARED_MUSIC -> "Message alert cleared (music started)"
            Outcome.CLEARED_CALL -> "Message alert cleared (call)"
            Outcome.CLEARED_OFF -> "Message alert cleared"
            Outcome.CLEARED_TIMEOUT, Outcome.QUEUED, Outcome.KEPT, Outcome.IGNORED -> null
        }
    }
}
