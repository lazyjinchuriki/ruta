package dev.codesurgen.ruta

// "Message popup": a message as the cluster's incoming-call popup. When it may show, when it must
// give way, what the handlebar's accept/reject do, and that nothing in the log names a person.

private fun eq(actual: Any?, expected: Any?, what: String) = check(actual == expected) { "$what: got $actual, want $expected" }

private val OK = MessagePopup.Conditions(enabled = true, ready = true, inCall = false, labRunning = false, navigating = false, turnMeters = null)
private val ALEX = MessageNotice("WhatsApp", "Alex Fernandes", "see you at eight")
private val SAM = MessageNotice("SMS", "Sam")

fun main() {
    showAndTimeOut()
    refusals()
    realCallWins()
    turns()
    rateLimit()
    presses()
    logLines()
    println("MessagePopupTest: all checks passed")
}

private fun showAndTimeOut() {
    val p = MessagePopup()
    eq(p.showing to p.caller, null to null, "nothing at first: the real call state goes out")
    eq(p.offer(ALEX, 1_000, OK), MessagePopup.Offer.SHOWN, "shown")
    eq(p.showing, ALEX, "showing")
    // 0x0302 carries the sender alone: 14 bytes, ASCII, never the text.
    val caller = p.caller!!.encode()
    eq(caller.size, CallerInfo.LENGTH, "caller length")
    eq(String(caller, Charsets.US_ASCII).trimEnd('\u0000'), "Alex Fernandes", "caller text = sender")
    eq(p.tick(8_999, OK), null, "still up at 7.999 s")
    eq(p.tick(9_000, OK), MessagePopup.Change(MessagePopup.Cleared.TIMEOUT, ALEX), "down after 8 s")
    eq(p.showing to p.caller, null to null, "call state NONE again")
    eq(p.tick(10_000, OK), null, "nothing more to do")
    // An unnamed sender still gets a popup, with the neutral line.
    val q = MessagePopup()
    q.offer(MessageNotice("SMS", MessageAlerts.NO_NAME), 0, OK)
    eq(String(q.caller!!.encode(), Charsets.US_ASCII).trimEnd('\u0000'), "New message", "no name: neutral caller text")
}

private fun refusals() {
    for ((cond, want) in listOf(
        OK.copy(enabled = false) to MessagePopup.Offer.OFF,
        OK.copy(ready = false) to MessagePopup.Offer.NOT_READY,
        OK.copy(inCall = true) to MessagePopup.Offer.CALL,
        OK.copy(labRunning = true) to MessagePopup.Offer.POPUP_TEST,
        OK.copy(navigating = true, turnMeters = 120) to MessagePopup.Offer.NEAR_TURN,
        // Off wins over everything (no log line then); a call wins over the rest.
        OK.copy(enabled = false, inCall = true) to MessagePopup.Offer.OFF,
        OK.copy(inCall = true, labRunning = true, navigating = true, turnMeters = 0) to MessagePopup.Offer.CALL
    )) {
        val p = MessagePopup()
        eq(p.offer(ALEX, 0, cond), want, "refused: $want")
        eq(p.showing, null, "$want: nothing shown")
        // A refusal does not start the rate limit: the next message can have its popup.
        eq(p.offer(SAM, 1_000, OK), MessagePopup.Offer.SHOWN, "$want: the next one shows")
    }
    // One at a time: a second message while one shows goes to the music line and changes nothing.
    val p = MessagePopup()
    p.offer(ALEX, 0, OK)
    eq(p.offer(SAM, 2_000, OK), MessagePopup.Offer.BUSY, "busy")
    eq(p.showing, ALEX, "the first stays")
    eq(p.tick(8_000, OK)?.notice, ALEX, "and times out on its own clock")
}

private fun realCallWins() {
    // A call in any state takes the popup down at once, whatever else is true, and leaves no grace.
    for (extra in listOf(OK, OK.copy(enabled = false), OK.copy(labRunning = true), OK.copy(navigating = true, turnMeters = 10))) {
        val p = MessagePopup()
        p.offer(ALEX, 0, OK)
        eq(p.tick(500, extra.copy(inCall = true))?.reason, MessagePopup.Cleared.CALL, "cancelled by the call")
        eq(p.showing, null, "gone")
        eq(p.press(accept = true, now = 600).press, MessagePopup.Press.NONE, "accept now answers the real call")
        eq(p.press(accept = false, now = 700).press, MessagePopup.Press.NONE, "reject now rejects the real call")
    }
    // The other reasons to give way.
    for ((cond, want) in listOf(
        OK.copy(enabled = false) to MessagePopup.Cleared.OFF,
        OK.copy(ready = false) to MessagePopup.Cleared.OFF,
        OK.copy(labRunning = true) to MessagePopup.Cleared.POPUP_TEST
    )) {
        val p = MessagePopup()
        p.offer(ALEX, 0, OK)
        eq(p.tick(1_000, cond)?.reason, want, "cleared: $want")
        eq(p.press(accept = true, now = 1_100).press, MessagePopup.Press.NONE, "$want: no grace")
    }
}

private fun turns() {
    fun nav(metres: Int?) = OK.copy(navigating = true, turnMeters = metres)
    eq(nav(299).nearTurn, true, "299 m is close")
    eq(nav(300).nearTurn, false, "300 m is not")
    eq(nav(0).nearTurn, true, "turn now")
    eq(nav(null).nearTurn, true, "navigating with an unknown distance counts as close")
    eq(OK.copy(navigating = false, turnMeters = 50).nearTurn, false, "no route: a stale distance does not matter")
    eq(OK.nearTurn, false, "no route")
    eq(MessagePopup().offer(ALEX, 0, nav(300)), MessagePopup.Offer.SHOWN, "far from the turn: shown")
    eq(MessagePopup().offer(ALEX, 0, nav(2_000)), MessagePopup.Offer.SHOWN, "long straight: shown")
    eq(MessagePopup().offer(ALEX, 0, nav(null)), MessagePopup.Offer.NEAR_TURN, "unknown distance: music line")
    // A popup that is up when the turn comes close is taken down before its 8 s.
    val p = MessagePopup()
    p.offer(ALEX, 0, nav(420))
    eq(p.tick(2_000, nav(340)), null, "still far enough")
    eq(p.tick(3_000, nav(290))?.reason, MessagePopup.Cleared.NEAR_TURN, "taken down for the turn")
    eq(p.press(accept = true, now = 3_500).press, MessagePopup.Press.LATE, "a press just after is swallowed, not a call action")
}

private fun rateLimit() {
    val p = MessagePopup()
    eq(p.offer(ALEX, 0, OK), MessagePopup.Offer.SHOWN, "first")
    p.tick(8_000, OK)
    eq(p.offer(SAM, 60_000, OK), MessagePopup.Offer.TOO_SOON, "one minute later: music line")
    eq(p.offer(SAM, 119_999, OK), MessagePopup.Offer.TOO_SOON, "just under two minutes")
    eq(p.showing, null, "nothing shown meanwhile")
    eq(p.offer(SAM, 120_000, OK), MessagePopup.Offer.SHOWN, "two minutes after the last popup")
    // Dismissing early does not shorten the interval.
    p.press(accept = false, now = 121_000)
    eq(p.offer(ALEX, 200_000, OK), MessagePopup.Offer.TOO_SOON, "counted from when it showed")
    eq(p.offer(ALEX, 240_000, OK), MessagePopup.Offer.SHOWN, "then again")
    // Never more than one popup per two minutes over a long burst.
    val q = MessagePopup()
    val shownAt = ArrayList<Long>()
    var t = 0L
    while (t < 30 * 60_000L) {
        if (t % 7_000 == 0L && q.offer(MessageNotice("SMS", "S$t"), t, OK) == MessagePopup.Offer.SHOWN) shownAt += t
        q.tick(t, OK)
        t += 500
    }
    check(shownAt.size >= 10 && shownAt.zipWithNext().all { (x, y) -> y - x >= MessagePopups.MIN_GAP_MS }) { "shown at $shownAt" }
    // reset() (link down) forgets the popup and the interval.
    val r = MessagePopup()
    r.offer(ALEX, 0, OK); r.reset()
    eq(r.showing, null, "reset clears")
    eq(r.offer(SAM, 1_000, OK), MessagePopup.Offer.SHOWN, "fresh after reset")
}

private fun presses() {
    val p = MessagePopup()
    eq(p.press(accept = true, now = 0), MessagePopup.Pressed(MessagePopup.Press.NONE), "no popup: accept is a call button")
    eq(p.press(accept = false, now = 0), MessagePopup.Pressed(MessagePopup.Press.NONE), "no popup: reject is a call button")
    // Accept: read this message aloud, popup down.
    p.offer(ALEX, 1_000, OK)
    eq(p.press(accept = true, now = 3_000), MessagePopup.Pressed(MessagePopup.Press.READ, ALEX), "accept reads it")
    eq(p.showing, null, "down after accept")
    eq(p.tick(9_000, OK), null, "no timeout left over")
    eq(p.press(accept = true, now = 3_200).press, MessagePopup.Press.NONE, "a second accept is a call button again")
    // Reject: just down.
    val q = MessagePopup()
    q.offer(SAM, 0, OK)
    eq(q.press(accept = false, now = 2_000).press, MessagePopup.Press.DISMISSED, "reject dismisses")
    eq(q.showing, null, "down after reject")
    // Right after a timeout the press is still not passed on; once, and only for a moment.
    val r = MessagePopup()
    r.offer(ALEX, 0, OK); r.tick(8_000, OK)
    eq(r.press(accept = true, now = 9_000), MessagePopup.Pressed(MessagePopup.Press.LATE), "late accept: swallowed, nothing read")
    eq(r.press(accept = true, now = 9_100).press, MessagePopup.Press.NONE, "grace used once")
    val s = MessagePopup()
    s.offer(ALEX, 0, OK); s.tick(8_000, OK)
    eq(s.press(accept = false, now = 8_000 + MessagePopups.PRESS_GRACE_MS + 1).press, MessagePopup.Press.NONE, "grace over")
    // A new popup forgets an old grace.
    val u = MessagePopup(minGapMs = 0)
    u.offer(ALEX, 0, OK); u.tick(8_000, OK)
    u.offer(SAM, 8_500, OK)
    eq(u.press(accept = true, now = 8_600), MessagePopup.Pressed(MessagePopup.Press.READ, SAM), "the press is for the popup that shows")
}

private fun logLines() {
    val lines = MessagePopup.Offer.entries.mapNotNull { MessagePopup.describe(it, ALEX) } +
        MessagePopup.Cleared.entries.map { MessagePopup.describe(MessagePopup.Change(it, ALEX)) }
    for (line in lines) check("Alex" !in line && "Fernandes" !in line && "eight" !in line) { "log line names someone: $line" }
    eq(MessagePopup.describe(MessagePopup.Offer.SHOWN, ALEX), "Message popup shown (WhatsApp)", "shown line: the app only")
    eq(MessagePopup.describe(MessagePopup.Offer.OFF, ALEX), null, "switch off: no line at all")
    check(lines.count { "music line instead" in it } == MessagePopup.Offer.entries.size - 2) { "every refusal says where the message went" }
}
