package dev.codesurgen.ruta

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.floor
import kotlin.math.roundToInt

/*
 * Home-screen widget: what it remembers, when it is redrawn and its words. Pure Kotlin (no platform
 * imports): host-tested by tests/WidgetTextTest.kt. Widget.kt stores the snapshot and draws it.
 * The widget only ever shows values Ruta read from the scooter, with the time it read them.
 */

/** The state word on the widget. */
enum class WidgetState(val label: String) {
    RIDING("Riding"), PARKED("Parked"), CHARGING("Charging"), OFFLINE("Not connected")
}

/**
 * What the widget shows: the last charge Ruta read (scooter total, rounded down like the scooter
 * display; null = none yet), the range that went with it in whole km (null = none), whether that
 * range is Ruta's estimate, the state now, and [updatedAt], the wall-clock time of that reading
 * (0 = never).
 */
data class WidgetSnapshot(
    val socPercent: Int?,
    val rangeKm: Int?,
    val rangeEstimated: Boolean,
    val state: WidgetState,
    val updatedAt: Long
) {
    companion object {
        /** Nothing read yet. */
        val EMPTY = WidgetSnapshot(null, null, true, WidgetState.OFFLINE, 0L)
    }
}

/**
 * The widget's words. [line] is the compact layout's second row ("Parked · 21:05"); [description]
 * is what a screen reader says for the whole widget.
 */
data class WidgetTexts(
    val percent: String,
    val range: String,
    val state: String,
    val updated: String,
    val line: String,
    val description: String
)

object WidgetModel {
    /** Fresh values redraw the widget at most this often; a change of state redraws at once. */
    const val MIN_INTERVAL_MS = 60_000L
    /** Shown instead of a charge before the first reading. */
    const val NO_VALUE = "—"

    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /**
     * The snapshot after a live update at [now]. The state follows the link ([linkReady]; a ride
     * wins over charging). Values are replaced only by a fresh reading ([socPercent] is the tracker's
     * fresh scooter-total charge, null when there is none); otherwise the last known values and their
     * time stay ([previous]).
     */
    fun next(
        previous: WidgetSnapshot?, linkReady: Boolean, riding: Boolean, charging: Boolean,
        socPercent: Double?, rangeKm: Double?, rangeEstimated: Boolean, now: Long
    ): WidgetSnapshot {
        val state = when {
            !linkReady -> WidgetState.OFFLINE
            riding -> WidgetState.RIDING
            charging -> WidgetState.CHARGING
            else -> WidgetState.PARKED
        }
        if (!linkReady || socPercent == null || !socPercent.isFinite()) return (previous ?: WidgetSnapshot.EMPTY).copy(state = state)
        val range = rangeKm?.takeIf { it.isFinite() && it >= 0 }?.roundToInt()
        return WidgetSnapshot(floor(socPercent).toInt().coerceIn(0, 100), range, rangeEstimated, state, now)
    }

    /**
     * Whether [next] is drawn (and stored) over [shown], the snapshot last drawn: always the first
     * time, on a change of state and for the first values; newer values only [MIN_INTERVAL_MS] after
     * the ones shown (or when the clock went backwards). Without a newer reading there is nothing to draw.
     */
    fun shouldPush(shown: WidgetSnapshot?, next: WidgetSnapshot): Boolean = when {
        shown == null -> true
        shown.state != next.state -> true
        next.updatedAt == shown.updatedAt -> false
        shown.socPercent == null -> true
        next.updatedAt < shown.updatedAt -> true
        else -> next.updatedAt - shown.updatedAt >= MIN_INTERVAL_MS
    }

    /**
     * How long after [now] a live link is looked at again: when [shown]'s values may be replaced (at
     * least 1 s), else a full minute (values already overdue arrive as a change by themselves; the
     * clock went backwards).
     */
    fun recheckInMs(shown: WidgetSnapshot, now: Long): Long {
        val wait = shown.updatedAt + MIN_INTERVAL_MS - now
        return if (wait in 1..MIN_INTERVAL_MS) wait.coerceAtLeast(1_000L) else MIN_INTERVAL_MS
    }

    /**
     * The snapshot to draw when the widget is redrawn without a live update (added, resized, after a
     * reboot, every half hour): without a running link ([linkAlive] false) it is not connected,
     * whatever was stored when the app last ran. Values and their time are kept.
     */
    fun resting(stored: WidgetSnapshot?, linkAlive: Boolean): WidgetSnapshot {
        val snapshot = stored ?: WidgetSnapshot.EMPTY
        return if (linkAlive || snapshot.state == WidgetState.OFFLINE) snapshot else snapshot.copy(state = WidgetState.OFFLINE)
    }

    /**
     * Words for [snapshot] at [now] in [zone]: "57%", "64 km est.", "Parked", "updated 21:05"
     * (with the day, "updated 24 Dec, 21:05", when the reading is not from today). Before the first
     * reading: "—", no range, "No reading yet".
     */
    fun texts(snapshot: WidgetSnapshot, now: Long, zone: TimeZone): WidgetTexts {
        val soc = snapshot.socPercent
        val state = snapshot.state.label
        if (soc == null || snapshot.updatedAt <= 0L) {
            return WidgetTexts(NO_VALUE, "", state, "No reading yet", state, "Scooter: $state. No reading yet")
        }
        val range = snapshot.rangeKm?.let { "$it km" + if (snapshot.rangeEstimated) " est." else "" }.orEmpty()
        val time = time(snapshot.updatedAt, now, zone)
        val spokenRange = snapshot.rangeKm?.let { ", range $it kilometres" + if (snapshot.rangeEstimated) " estimated" else "" }.orEmpty()
        return WidgetTexts(
            percent = "$soc%", range = range, state = state, updated = "updated $time", line = "$state · $time",
            description = "Scooter charge $soc percent$spokenRange. $state. Updated $time"
        )
    }

    /** "21:05" for a time on the same day as [now] in [zone], else "24 Dec, 21:05". 24-hour clock. */
    fun time(at: Long, now: Long, zone: TimeZone): String {
        val then = Calendar.getInstance(zone).apply { timeInMillis = at }
        val today = Calendar.getInstance(zone).apply { timeInMillis = now }
        val clock = two(then.get(Calendar.HOUR_OF_DAY)) + ":" + two(then.get(Calendar.MINUTE))
        val sameDay = then.get(Calendar.YEAR) == today.get(Calendar.YEAR) && then.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR)
        return if (sameDay) clock else "${then.get(Calendar.DAY_OF_MONTH)} ${MONTHS[then.get(Calendar.MONTH).coerceIn(0, 11)]}, $clock"
    }

    private fun two(value: Int): String = value.toString().padStart(2, '0')
}
