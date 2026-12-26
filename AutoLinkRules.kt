package dev.codesurgen.ruta

/** How a link ended, for "Connect with Ruta closed" ([AutoLink]). */
enum class LinkEnd {
    /** The rider pressed Disconnect. */
    USER,
    /** Ruta let go: nobody was using the scooter ([IdleWatch]). */
    IDLE,
    /** It never became ready. */
    FAILED,
    /** It was up and the scooter went away (off, out of range). */
    LOST,
    /** Ruta was swiped away while linked. */
    CLOSED
}

/**
 * When Ruta may look for the scooter by itself while it is closed. The scooter answers over Bluetooth
 * even when it is switched off, so one parked near the phone would otherwise be connected all night:
 * a link nobody uses is dropped ([IdleWatch]) and every end is followed by a pause. Repeated idle or
 * failed links wait longer and longer; a link that was really used starts over. Pure Kotlin (host tests).
 */
object AutoLinkRules {
    const val MINUTE = 60_000L
    /** A link with the scooter off, not charging and no ride is let go after this. */
    const val IDLE_RELEASE_MS = 5 * MINUTE
    const val USER_PAUSE_MS = 60 * MINUTE
    private val IDLE_PAUSES = longArrayOf(10 * MINUTE, 20 * MINUTE, 40 * MINUTE, 60 * MINUTE)
    private val FAILED_PAUSES = longArrayOf(2 * MINUTE, 5 * MINUTE, 15 * MINUTE, 30 * MINUTE)

    /** Pause after a link that ended with [end]; [repeats] = how many times in a row it ended unused before this one. */
    fun pause(end: LinkEnd, repeats: Int): Long = when (end) {
        LinkEnd.USER -> USER_PAUSE_MS
        LinkEnd.IDLE -> IDLE_PAUSES[repeats.coerceIn(0, IDLE_PAUSES.lastIndex)]
        LinkEnd.FAILED -> FAILED_PAUSES[repeats.coerceIn(0, FAILED_PAUSES.lastIndex)]
        LinkEnd.LOST -> MINUTE
        LinkEnd.CLOSED -> MINUTE / 2
    }

    /** The next [repeats]: counts unused links ([LinkEnd.IDLE], [LinkEnd.FAILED]) unless this one was [used]. */
    fun repeats(end: LinkEnd, before: Int, used: Boolean): Int =
        if (used || (end != LinkEnd.IDLE && end != LinkEnd.FAILED)) 0 else (before + 1).coerceAtMost(IDLE_PAUSES.size)

    /** Earbuds connected: the rider may be about to leave, so the pause ends early, except after a Disconnect. */
    fun endsPause(paused: LinkEnd?): Boolean = paused != LinkEnd.USER
}

/** Whether a link Ruta made by itself is in use; [update] at 1 Hz. Pure Kotlin (host tests). */
class IdleWatch(private val releaseMs: Long = AutoLinkRules.IDLE_RELEASE_MS) {
    private var idleSince: Long? = null
    /** The scooter was on, charging or ridden at some point of this link. */
    var used = false; private set

    /** True when the link should be let go. [ignitionOn] null = not known yet, counts as off. */
    fun update(now: Long, ignitionOn: Boolean?, charging: Boolean, riding: Boolean): Boolean {
        if (ignitionOn == true || charging || riding) { used = true; idleSince = null; return false }
        val since = idleSince ?: now.also { idleSince = it }
        return now - since >= releaseMs
    }

    fun reset() { idleSince = null; used = false }
}
