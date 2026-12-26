package dev.codesurgen.ruta

// "Connect with Ruta closed": pauses between links and letting go of an unused one; auto-reply rules.

private fun eq(actual: Any?, expected: Any?, what: String) = check(actual == expected) { "$what: got $actual, want $expected" }

fun main() {
    pauses()
    idleWatch()
    replies()
    println("AutoLinkTest: all checks passed")
}

private fun pauses() {
    val minute = AutoLinkRules.MINUTE
    eq(AutoLinkRules.pause(LinkEnd.USER, 0), 60 * minute, "a Disconnect is respected for an hour")
    eq((0..5).map { AutoLinkRules.pause(LinkEnd.IDLE, it) / minute }, listOf(10L, 20L, 40L, 60L, 60L, 60L), "unused links wait longer")
    eq((0..5).map { AutoLinkRules.pause(LinkEnd.FAILED, it) / minute }, listOf(2L, 5L, 15L, 30L, 30L, 30L), "failed links wait longer")
    eq(AutoLinkRules.pause(LinkEnd.LOST, 3), minute, "after a ride: soon again")

    // A night next to a parked scooter: at most a handful of links.
    var now = 0L; var repeats = 0; var links = 0
    while (now < 8 * 60 * minute) {
        links++
        now += AutoLinkRules.IDLE_RELEASE_MS + AutoLinkRules.pause(LinkEnd.IDLE, repeats)
        repeats = AutoLinkRules.repeats(LinkEnd.IDLE, repeats, used = false)
    }
    check(links <= 11) { "$links links in 8 hours" }
    eq(AutoLinkRules.repeats(LinkEnd.IDLE, 3, used = true), 0, "a used link starts over")
    eq(AutoLinkRules.repeats(LinkEnd.LOST, 3, used = false), 0, "riding away starts over")
    check(LinkEnd.entries.all { AutoLinkRules.pause(it, 99) <= AutoLinkRules.USER_PAUSE_MS }) { "no pause is longer than the clock check allows" }
    check(!AutoLinkRules.endsPause(LinkEnd.USER) && AutoLinkRules.endsPause(LinkEnd.IDLE) && AutoLinkRules.endsPause(null)) { "earbuds never undo a Disconnect" }
}

private fun idleWatch() {
    val watch = IdleWatch(1_000)
    check(!watch.update(0, null, charging = false, riding = false) && !watch.update(999, false, charging = false, riding = false)) { "not yet" }
    check(watch.update(1_000, false, charging = false, riding = false) && !watch.used) { "unused: let go" }
    watch.reset()
    check(!watch.update(5_000, true, charging = false, riding = false) && watch.used) { "scooter on" }
    check(!watch.update(9_000, false, charging = false, riding = false) && !watch.update(9_999, false, charging = false, riding = false)) { "counts from switching off" }
    check(!watch.update(10_500, false, charging = true, riding = false)) { "charging keeps it" }
    check(!watch.update(11_000, false, charging = false, riding = false) && watch.update(12_000, false, charging = false, riding = false)) { "after charging" }
    check(watch.used) { "still counts as used" }
}

private fun replies() {
    val rules = QuickReply(minGapMs = 1_000, settleMs = 100)
    check(rules.allowed("a", 0) && !rules.settling("a", 0)) { "first" }
    rules.sent("a", 0)
    check(!rules.allowed("a", 999) && rules.allowed("a", 1_000) && rules.allowed("b", 10)) { "one per chat and interval" }
    check(rules.settling("a", 99) && !rules.settling("a", 100) && !rules.settling("b", 50)) { "our own reply is not a new message" }
    check(QuickReply.TEXT.isNotBlank() && QuickReply.TEXT.length < 100)
}
