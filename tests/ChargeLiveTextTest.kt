package dev.codesurgen.ruta

// Live charging status: when the ongoing notification is there, its words, bar and update rate.

private fun eq(actual: Any?, expected: Any?, what: String) = check(actual == expected) { "$what: got $actual, want $expected" }

private const val MIN = 60_000L

/** A session from minute [startMin] to [endMin] rising [from] → [to]. */
private fun session(startMin: Long, endMin: Long, from: Double, to: Double) = ChargeSession(startMin * MIN, endMin * MIN, from, to)

private fun view(
    session: ChargeSession?, soc: Double?, target: Int = 80, linkReady: Boolean = true, riding: Boolean = false,
    enabled: Boolean = true, demo: Boolean = false
) = ChargeLiveModel.view(session, soc, linkReady, riding, target, enabled, demo)

fun main() {
    etaToTarget()
    shownOrNot()
    words()
    goal()
    bar()
    updates()
    println("ChargeLiveTextTest: all checks passed")
}

private fun etaToTarget() {
    // The same maths as "Full in", to another line.
    eq(ChargeEta.minutesTo(80, 60.0, 20.0), 60, "20 points at 20 %/h")
    eq(ChargeEta.minutesTo(100, 55.0, 20.0), ChargeEta.minutesToFull(55.0, 20.0), "to 100 = to full")
    eq(ChargeEta.minutesTo(80, 79.9, 20.0), 1, "rounded up")
    eq(ChargeEta.minutesTo(80, 80.0, 20.0), 0, "at the target")
    eq(ChargeEta.minutesTo(80, 91.0, 20.0), 0, "above the target")
    eq(ChargeEta.minutesTo(80, 60.0, 0.5), null, "not really charging")
    eq(ChargeEta.minutesTo(80, null, 20.0), null, "no charge")
    eq(ChargeEta.minutesTo(80, 60.0, null as Double?), null, "no rate")
    // A session's rate counts after 10 min.
    eq(ChargeEta.minutesTo(80, 58.0, session(0, 9, 55.0, 58.0)), null, "9 min: rate not trusted yet")
    eq(ChargeEta.minutesTo(80, 60.0, session(0, 30, 50.0, 60.0)), 60, "20 %/h, 20 points")
    eq(ChargeEta.minutesTo(80, null, session(0, 30, 50.0, 60.0)), 60, "no live charge: the latest rise")
}

private fun shownOrNot() {
    val s = session(0, 30, 50.0, 60.0)
    check(view(s, 60.0) != null) { "charging below the target shows" }
    eq(view(null, 60.0), null, "no session")
    eq(view(s, 60.0, linkReady = false), null, "link down")
    eq(view(s, 60.0, riding = true), null, "riding")
    eq(view(s, 60.0, enabled = false), null, "switch off")
    eq(view(s, 60.0, demo = true), null, "demo mode")
    // Target reached: gone (the charge alert speaks then).
    eq(view(session(0, 60, 50.0, 80.0), 80.0), null, "at the target")
    eq(view(session(0, 60, 50.0, 80.4), 80.4), null, "past the target")
    check(view(session(0, 60, 50.0, 79.9), 79.9) != null) { "79.9 % is still below 80" }
    eq(view(session(0, 60, 80.0, 100.0), 100.0, target = 100), null, "full")
    eq(view(s, Double.NaN)?.percent, 60, "an unusable live charge falls back to the session")
    eq(view(s, null)?.percent, 60, "no live charge: the session's latest rise")
}

private fun words() {
    val v = view(session(0, 30, 50.0, 60.0), 60.5)!!
    eq(v.title, "Charging · 60 %", "title")
    eq(v.chip, "60%", "chip")
    eq(v.percent, 60, "rounded down")
    eq(v.goal, 80, "goal")
    eq(v.etaMinutes, 59, "19.5 points at 20 %/h")
    eq(v.text, "80 % in 59 min · +10 % in 30 min", "text")
    check(v.chip.length < 7) { "the chip must fit the status bar" }
    eq(view(session(0, 30, 50.0, 60.0), 60.0, target = 100)!!.text, "Full in 2 h 00 min · +10 % in 30 min", "to full")
    // Before the rate is known: words, never an empty line.
    val early = view(session(0, 5, 55.0, 56.2), 56.2)!!
    eq(early.etaMinutes, null, "no time in the first 10 min")
    eq(early.text, "To 80 % · +1 % in 5 min", "early text")
    eq(view(session(0, 0, 55.0, 55.4), 55.4)!!.text, "To 80 %", "nothing gained yet")
    eq(view(session(0, 0, 55.0, 55.4), 55.4, target = 100)!!.text, "To full", "nothing gained yet, to full")
    eq(view(session(0, 20, 99.0, 99.5), 99.5, target = 100)!!.chip, "99%", "two digits at most below full")
}

private fun goal() {
    // Plugged in at or above the target: count to full instead of showing nothing.
    val above = view(session(0, 30, 85.0, 90.0), 90.0, target = 80)!!
    eq(above.goal, 100, "session began above the target")
    eq(above.text, "Full in 1 h 00 min · +5 % in 30 min", "to full")
    eq(view(session(0, 30, 80.0, 85.0), 85.0, target = 80)!!.goal, 100, "session began at the target")
    eq(view(session(0, 30, 60.0, 70.0), 70.0, target = 90)!!.goal, 90, "target 90")
    // A session that crossed the target stays gone; a higher target brings it back.
    val crossed = session(0, 60, 70.0, 82.0)
    eq(view(crossed, 82.0, target = 80), null, "crossed 80")
    eq(view(crossed, 82.0, target = 90)?.goal, 90, "target moved to 90")
}

private fun bar() {
    eq(view(session(0, 30, 50.0, 60.0), 60.0)!!.segments, listOf(80, 20), "target 80")
    eq(view(session(0, 30, 50.0, 60.0), 60.0, target = 90)!!.segments, listOf(90, 10), "target 90")
    eq(view(session(0, 30, 50.0, 60.0), 60.0, target = 100)!!.segments, listOf(100), "to full: one part")
    for (target in Alerts_TARGETS) eq(view(session(0, 30, 10.0, 20.0), 20.0, target = target)!!.segments.sum(), 100, "parts add up ($target)")
}

/** Alerts.TARGETS lives in a file with platform imports; the same values. */
private val Alerts_TARGETS = listOf(80, 90, 100)

private fun updates() {
    val a = view(session(0, 30, 50.0, 60.0), 60.2)!!
    check(ChargeLiveModel.shouldPost(null, a, 0)) { "first" }
    check(!ChargeLiveModel.shouldPost(a, a, 10 * MIN)) { "same view: nothing to post" }
    // Same percent, other minutes: waits.
    val b = view(session(0, 31, 50.0, 60.6), 60.6)!!
    check(a.percent == b.percent && a != b) { "test data: b differs only in wording" }
    check(!ChargeLiveModel.shouldPost(a, b, 5_000)) { "wording alone waits" }
    check(ChargeLiveModel.shouldPost(a, b, ChargeLiveModel.MIN_UPDATE_MS)) { "wording after the wait" }
    // A new percent, goal or session: at once.
    check(ChargeLiveModel.shouldPost(a, view(session(0, 33, 50.0, 61.0), 61.0)!!, 1_000)) { "percent" }
    check(ChargeLiveModel.shouldPost(a, view(session(0, 30, 50.0, 60.0), 60.2, target = 90)!!, 1_000)) { "goal" }
    check(ChargeLiveModel.shouldPost(a, view(session(1, 30, 50.0, 60.0), 60.2)!!, 1_000)) { "session" }
}
