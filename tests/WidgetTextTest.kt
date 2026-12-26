package dev.codesurgen.ruta

import java.util.Calendar
import java.util.TimeZone

// Home-screen widget: the snapshot it keeps, when it is redrawn and its words.

private fun eq(actual: Any?, expected: Any?, what: String) = check(actual == expected) { "$what: got $actual, want $expected" }

private val UTC: TimeZone = TimeZone.getTimeZone("UTC")

/** A wall-clock time in UTC (month 1..12). */
private fun at(day: Int, hour: Int, minute: Int, month: Int = 12, year: Int = 2026): Long =
    Calendar.getInstance(UTC).apply { clear(); set(year, month - 1, day, hour, minute, 0) }.timeInMillis

private fun next(
    previous: WidgetSnapshot?, now: Long, soc: Double? = 57.8, range: Double? = 64.0, linkReady: Boolean = true,
    riding: Boolean = false, charging: Boolean = false, estimated: Boolean = true
) = WidgetModel.next(previous, linkReady, riding, charging, soc, range, estimated, now)

fun main() {
    states()
    values()
    throttle()
    resting()
    words()
    times()
    println("WidgetTextTest: all checks passed")
}

private fun states() {
    val t = at(24, 21, 5)
    eq(next(null, t).state, WidgetState.PARKED, "connected, standing")
    eq(next(null, t, riding = true).state, WidgetState.RIDING, "riding")
    eq(next(null, t, charging = true).state, WidgetState.CHARGING, "charging")
    eq(next(null, t, riding = true, charging = true).state, WidgetState.RIDING, "a ride wins over charging")
    eq(next(null, t, linkReady = false, riding = true).state, WidgetState.OFFLINE, "no link")
    eq(WidgetState.OFFLINE.label, "Not connected", "label")
    eq(WidgetState.entries.map { it.label }, listOf("Riding", "Parked", "Charging", "Not connected"), "labels")
}

private fun values() {
    val t = at(24, 21, 5)
    val first = next(null, t)
    eq(first, WidgetSnapshot(57, 64, true, WidgetState.PARKED, t), "first reading: rounded down, whole km")
    eq(next(null, t, soc = 99.99).socPercent, 99, "never rounded up")
    eq(next(null, t, soc = 104.0).socPercent, 100, "clamped")
    eq(next(null, t, range = 63.6).rangeKm, 64, "range rounded")
    eq(next(null, t, range = null).rangeKm, null, "no range")
    eq(next(null, t, range = Double.NaN).rangeKm, null, "unusable range")
    eq(next(null, t, estimated = false).rangeEstimated, false, "decoded range")
    // No fresh reading: the last values and their time stay; only the state moves.
    val later = t + 10 * 60_000L
    eq(next(first, later, soc = null), first, "stale charge: unchanged")
    eq(next(first, later, soc = null, charging = true), first.copy(state = WidgetState.CHARGING), "state moves, values stay")
    eq(next(first, later, soc = 12.0, range = 3.0, linkReady = false), first.copy(state = WidgetState.OFFLINE), "nothing is taken without the link")
    eq(next(first, later, soc = Double.NaN), first, "unusable charge")
    // Nothing known and nothing read: empty, never invented.
    eq(next(null, t, soc = null), WidgetSnapshot.EMPTY.copy(state = WidgetState.PARKED), "no reading yet")
    eq(next(null, t, soc = null, linkReady = false), WidgetSnapshot.EMPTY, "no reading, no link")
}

private fun throttle() {
    val t = at(24, 21, 5)
    val shown = next(null, t)
    check(WidgetModel.shouldPush(null, shown)) { "first draw" }
    check(!WidgetModel.shouldPush(shown, shown)) { "same" }
    check(!WidgetModel.shouldPush(shown, next(shown, t + 20_000, soc = 56.0))) { "new value within the minute waits" }
    check(!WidgetModel.shouldPush(shown, next(shown, t + 59_999, soc = 56.0))) { "59.999 s" }
    check(WidgetModel.shouldPush(shown, next(shown, t + 60_000, soc = 56.0))) { "a minute later" }
    check(WidgetModel.shouldPush(shown, next(shown, t + 60_000))) { "same values, newer time: the time moves" }
    check(WidgetModel.shouldPush(shown, next(shown, t + 1_000, riding = true))) { "state change at once" }
    check(WidgetModel.shouldPush(shown, next(shown, t + 1_000, soc = null, linkReady = false))) { "link drop at once" }
    check(!WidgetModel.shouldPush(shown, next(shown, t + 5 * 60_000, soc = null))) { "no fresh reading: nothing to draw" }
    // First values after an empty widget, and after hours away: at once.
    val empty = next(null, t, soc = null)
    check(WidgetModel.shouldPush(empty, next(empty, t + 2_000))) { "first values" }
    val away = shown.copy(state = WidgetState.OFFLINE)
    val back = next(away, t + 3 * 3_600_000L, soc = null)
    check(WidgetModel.shouldPush(away, back)) { "reconnected" }
    check(WidgetModel.shouldPush(back, next(back, t + 3 * 3_600_000L + 3_000, soc = 41.0))) { "values after hours" }
    check(WidgetModel.shouldPush(shown, next(shown, t - 3_600_000L))) { "clock went backwards" }
    // When to look again while the link is up.
    eq(WidgetModel.recheckInMs(shown, t), 60_000L, "right after a draw")
    eq(WidgetModel.recheckInMs(shown, t + 45_000), 15_000L, "the rest of the minute")
    eq(WidgetModel.recheckInMs(shown, t + 59_800), 1_000L, "never a busy loop")
    eq(WidgetModel.recheckInMs(shown, t + 10 * 60_000), 60_000L, "overdue: once a minute")
    eq(WidgetModel.recheckInMs(shown, t - 10 * 60_000), 60_000L, "clock went backwards")
}

private fun resting() {
    val t = at(24, 21, 5)
    val charging = next(null, t, charging = true)
    eq(WidgetModel.resting(charging, linkAlive = true), charging, "link alive: as stored")
    eq(WidgetModel.resting(charging, linkAlive = false), charging.copy(state = WidgetState.OFFLINE), "app gone: not connected, values kept")
    eq(WidgetModel.resting(null, linkAlive = false), WidgetSnapshot.EMPTY, "nothing stored")
    eq(WidgetModel.resting(null, linkAlive = true), WidgetSnapshot.EMPTY, "nothing stored, link alive")
}

private fun words() {
    val t = at(24, 21, 5)
    val parked = WidgetModel.texts(next(null, t), t + 60_000, UTC)
    eq(parked.percent, "57%", "percent")
    eq(parked.range, "64 km est.", "range")
    eq(parked.state, "Parked", "state")
    eq(parked.updated, "updated 21:05", "updated")
    eq(parked.line, "Parked · 21:05", "compact line")
    eq(parked.description, "Scooter charge 57 percent, range 64 kilometres estimated. Parked. Updated 21:05", "spoken")
    eq(WidgetModel.texts(next(null, t, estimated = false), t, UTC).range, "64 km", "decoded range has no est.")
    val noRange = WidgetModel.texts(next(null, t, range = null), t, UTC)
    eq(noRange.range, "", "no range")
    eq(noRange.description, "Scooter charge 57 percent. Parked. Updated 21:05", "spoken without a range")
    // The last known values with their time when the link is gone, the next day too.
    val offline = WidgetModel.texts(next(null, t).copy(state = WidgetState.OFFLINE), at(25, 8, 30), UTC)
    eq(offline.percent, "57%", "last known charge")
    eq(offline.state, "Not connected", "state")
    eq(offline.updated, "updated 24 Dec, 21:05", "yesterday's reading says its day")
    eq(offline.line, "Not connected · 24 Dec, 21:05", "compact line")
    // Never read anything: no numbers at all.
    val empty = WidgetModel.texts(WidgetSnapshot.EMPTY, t, UTC)
    eq(empty.percent, "—", "no charge")
    eq(empty.range, "", "no range")
    eq(empty.updated, "No reading yet", "no time")
    eq(empty.line, "Not connected", "compact line")
    check(empty.description.none { it.isDigit() }) { "no numbers before the first reading" }
    eq(WidgetModel.texts(WidgetSnapshot(0, 0, true, WidgetState.PARKED, t), t, UTC).percent, "0%", "an empty pack is a reading")
}

private fun times() {
    val ist = TimeZone.getTimeZone("Asia/Kolkata")
    eq(WidgetModel.time(at(24, 9, 5), at(24, 23, 0), UTC), "09:05", "same day, leading zeros")
    eq(WidgetModel.time(at(24, 0, 0), at(24, 0, 1), UTC), "00:00", "midnight")
    eq(WidgetModel.time(at(24, 23, 59), at(25, 0, 0), UTC), "24 Dec, 23:59", "a minute ago, yesterday")
    eq(WidgetModel.time(at(3, 7, 40, month = 1), at(24, 12, 0), UTC), "3 Jan, 07:40", "months ago")
    eq(WidgetModel.time(at(24, 12, 0, year = 2025), at(24, 12, 0), UTC), "24 Dec, 12:00", "same date last year")
    // The phone's zone decides the clock and the day: 20:00 UTC is 01:30 the next day in India.
    eq(WidgetModel.time(at(24, 20, 0), at(24, 20, 30), ist), "01:30", "zone")
    eq(WidgetModel.time(at(24, 17, 0), at(24, 20, 30), ist), "24 Dec, 22:30", "other day in that zone")
}
