package dev.codesurgen.ruta

import kotlin.math.floor

/*
 * Live charging status: what the ongoing notification (ChargeLive.kt) shows for a charging session,
 * and when it is there at all. Pure Kotlin (no platform imports): host-tested by
 * tests/ChargeLiveTextTest.kt. Phone only; nothing here reaches the scooter display.
 */

/**
 * One state of the live charging status. [percent] is the charge rounded down like the scooter
 * display; [goal] is the charge it counts toward (the charge target, or 100 when the session began at
 * or above the target). [title] "Charging · 82 %", [text] "90 % in 25 min · +12 % in 40 min",
 * [chip] "82%" (the status-bar chip of an Android 16 Live Update: under 7 characters, so it is never cut).
 */
data class ChargeLiveView(
    val sessionStart: Long,
    val percent: Int,
    val goal: Int,
    val title: String,
    val text: String,
    val chip: String,
    val etaMinutes: Int?
) {
    /**
     * The 0..100 bar in parts that add up to 100: up to [goal] and, below full, the rest. The join
     * marks the goal on the bar; the bar's progress is [percent].
     */
    val segments: List<Int> get() = if (goal >= 100) listOf(100) else listOf(goal, 100 - goal)
}

object ChargeLiveModel {
    /** Wording alone (the minutes) changes at most this often; a new percent is shown at once. */
    const val MIN_UPDATE_MS = 30_000L

    /**
     * What to show, or null for nothing (remove the notification): the switch is off, the demo runs,
     * the link is not ready, a ride is on, no session is in progress ([session] is the live one,
     * RideState.charging), or the goal is reached. The goal is [target] (Alerts.chargeTarget); a
     * session that began at or above the target counts to 100 instead of showing nothing at all.
     * [socPercent] is the live charge (the session's latest rise when null).
     */
    fun view(
        session: ChargeSession?, socPercent: Double?, linkReady: Boolean, riding: Boolean,
        target: Int, enabled: Boolean, demo: Boolean
    ): ChargeLiveView? {
        if (!enabled || demo || !linkReady || riding || session == null) return null
        val soc = (socPercent?.takeIf { it.isFinite() } ?: session.socEnd).takeIf { it.isFinite() } ?: return null
        val wanted = target.coerceIn(1, 100)
        val goal = if (session.socStart >= wanted) 100 else wanted
        val percent = floor(soc).toInt().coerceIn(0, 100)
        if (percent >= goal) return null
        val eta = ChargeEta.minutesTo(goal, soc, session)?.takeIf { it > 0 }
        val gained = floor(session.socEnd).toInt() - floor(session.socStart).toInt()
        val text = listOfNotNull(
            when {
                eta == null -> if (goal >= 100) "To full" else "To $goal %"
                goal >= 100 -> ChargeEta.phrase(eta)
                else -> "$goal % in ${RideMath.formatDuration(eta * 60L)}"
            },
            if (gained > 0) "+$gained % in ${minutes(session.durationS)}" else null
        ).joinToString(" · ")
        return ChargeLiveView(session.start, percent, goal, "Charging · $percent %", text, "$percent%", eta)
    }

    /**
     * Whether [next] replaces [shown] (posted [sinceShownMs] ago; null = nothing is up): always for
     * another session, percent or goal; a change of wording alone waits [MIN_UPDATE_MS].
     */
    fun shouldPost(shown: ChargeLiveView?, next: ChargeLiveView, sinceShownMs: Long): Boolean = when {
        shown == null -> true
        shown == next -> false
        shown.sessionStart != next.sessionStart || shown.percent != next.percent || shown.goal != next.goal -> true
        else -> sinceShownMs < 0 || sinceShownMs >= MIN_UPDATE_MS
    }

    /** Whole minutes as the ride notification writes them: "<1 min", "45 min", "1 h 05 min". */
    private fun minutes(seconds: Long): String = if (seconds < 60) "<1 min" else RideMath.formatDuration(seconds / 60 * 60)
}
