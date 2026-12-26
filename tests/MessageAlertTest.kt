package dev.codesurgen.ruta

// "Show who messaged": sender formatting (names only, never numbers or text) and the alert state machine.

private fun eq(actual: Any?, expected: Any?, what: String) = check(actual == expected) { "$what: got $actual, want $expected" }

private val OK = MessageAlerter.Conditions(enabled = true, ready = true, playing = false, inCall = false)

fun main() {
    names()
    formatting()
    showAndClear()
    rateLimit()
    press()
    conditions()
    inbox()
    paging()
    overMusic()
    messageText()
    println("MessageAlertTest: all checks passed")
}

private fun names() {
    eq(MessageAlerts.appName("com.whatsapp", "WhatsApp Messenger"), "WhatsApp", "WhatsApp")
    eq(MessageAlerts.appName("com.google.android.apps.messaging", "Messages"), "SMS", "Google Messages")
    eq(MessageAlerts.appName("org.telegram.messenger", null), "Telegram", "Telegram")
    eq(MessageAlerts.appName("com.example.sms", "Fancy SMS", defaultSms = true), "SMS", "default SMS app")
    eq(MessageAlerts.appName("com.example.chat", "Chatterbox Messenger Pro"), "Chatterbox Mes", "label cut to 14")
    eq(MessageAlerts.appName("com.example.chat", null), "Message", "no label")

    fun sender(title: String?, conversation: String? = null, group: Boolean = false, app: String = "WhatsApp") =
        MessageAlerts.sender(title, conversation, group, app)
    eq(sender("Alex"), "Alex", "contact")
    eq(sender("Alex (2 messages)"), "Alex", "WhatsApp count suffix")
    eq(sender("Priya Raghunathan Iyer"), "Priya Raghunat", "cut to 14")
    eq(sender("Zoë Müller"), "Zoe Muller", "accents folded")
    // Groups: the conversation title Android provides.
    eq(sender("Alex", "Family", group = true), "Family", "group title")
    eq(sender("Family: Alex", null, group = true), "Family Alex", "group without a conversation title")
    eq(sender("Alex", "Family", group = false), "Alex", "1:1 ignores the conversation title")
    // Never a phone number, a summary or nothing.
    for (title in listOf("+91 98765 43210", "98765 43210", "~ +44 7700 900123", "3 new messages", "5 messages from 2 chats", "New message", "WhatsApp", "", "   ", null, "Мир"))
        eq(sender(title), MessageAlerts.NO_NAME, "no name for '$title'")
    eq(sender("राम"), "Ram", "a name in another script is romanised")
    eq(sender("+91 98765 43210", "+91 98765 43210", group = true), MessageAlerts.NO_NAME, "number as a group title")
    eq(sender("Office 2"), "Office 2", "a short number inside a name is fine")
}

private fun formatting() {
    val notice = MessageAlerts.notice("com.whatsapp", "WhatsApp", false, "Alex Fernandes-Rao 😀", null, false)
    eq(notice, MessageNotice("WhatsApp", "Alex Fernandes"), "notice")
    val bytes = notice.meta.encode()
    eq(bytes.size, 28, "0x0305 length")
    eq(String(bytes, 0, 14, Charsets.US_ASCII).trimEnd('\u0000'), "WhatsApp", "title field = app")
    eq(String(bytes, 14, 14, Charsets.US_ASCII).trimEnd('\u0000'), "Alex Fernandes", "artist field = sender")
    check(bytes.all { it.toInt() in 0..127 }) { "ASCII only" }
    for (text in listOf("Ünïcödé Ñame", "名前 Tanaka", "A\tB\nC", "x".repeat(40))) {
        val fitted = MessageAlerts.fit(text)
        check(fitted.length <= 14 && fitted.all { it.code in 32..126 } && fitted == fitted.trim() && "  " !in fitted) { "'$text' → '$fitted'" }
    }
    eq(MessageAlerts.fit("名前 Tanaka"), "Tanaka", "non-Latin letters dropped, not '?'")
}

private fun showAndClear() {
    val a = MessageAlerter()
    val alex = MessageNotice("WhatsApp", "Alex")
    eq(a.meta, null, "nothing at first")
    eq(a.message(alex, 1_000, OK).outcome, MessageAlerter.Outcome.SHOWN, "shown")
    eq(a.meta, MusicMeta("WhatsApp", "Alex"), "0x0305 carries the alert")
    eq(a.tick(8_999, OK), null, "still showing at 7.999 s")
    val cleared = a.tick(9_000, OK)
    eq(cleared?.outcome, MessageAlerter.Outcome.CLEARED_TIMEOUT, "cleared after 8 s")
    eq(a.meta, null, "back to the music state")
    eq(a.describe(MessageAlerter.Change(MessageAlerter.Outcome.SHOWN, alex)), "Message alert shown (WhatsApp)", "log line")
    check(a.describe(MessageAlerter.Change(MessageAlerter.Outcome.SHOWN, alex))!!.contains("Alex").not()) { "a name in the log" }
}

private fun rateLimit() {
    val a = MessageAlerter()
    val alex = MessageNotice("WhatsApp", "Alex"); val sam = MessageNotice("SMS", "Sam"); val kim = MessageNotice("Telegram", "Kim")
    a.message(alex, 0, OK)
    // A burst while one shows: queued, coalesced to the latest sender.
    eq(a.message(sam, 2_000, OK).outcome, MessageAlerter.Outcome.QUEUED, "queued")
    eq(a.message(kim, 3_000, OK).outcome, MessageAlerter.Outcome.QUEUED, "queued again")
    eq(a.pending, kim, "latest sender wins")
    eq(a.showing, alex, "the first stays until it times out")
    eq(a.tick(8_000, OK)?.outcome, MessageAlerter.Outcome.CLEARED_TIMEOUT, "first cleared")
    eq(a.tick(9_000, OK), null, "not before 10 s since the last alert")
    val next = a.tick(10_000, OK)
    eq(next?.outcome to next?.notice, MessageAlerter.Outcome.SHOWN to kim, "queued one shown at 10 s")
    eq(a.pending, null, "queue empty")
    // A single message 10 s after the last alert shows at once; earlier it waits.
    eq(a.tick(18_000, OK)?.outcome, MessageAlerter.Outcome.CLEARED_TIMEOUT, "kim cleared")
    eq(a.message(alex, 19_000, OK).outcome, MessageAlerter.Outcome.QUEUED, "inside the gap, nothing showing")
    eq(a.tick(19_900, OK), null, "still inside the gap")
    eq(a.tick(20_000, OK)?.outcome, MessageAlerter.Outcome.SHOWN, "alex at 20 s")
    eq(a.message(sam, 30_000, OK).outcome, MessageAlerter.Outcome.QUEUED, "alex still showing at 30 s without a tick")
    a.tick(30_000, OK); eq(a.tick(30_100, OK)?.outcome, MessageAlerter.Outcome.SHOWN, "after the gap: at once")
    // Never more than one SHOWN per 10 s over a long burst.
    val b = MessageAlerter()
    val shownAt = ArrayList<Long>()
    var t = 0L
    while (t < 120_000) {
        if (t % 700 == 0L && b.message(MessageNotice("SMS", "S$t"), t, OK).outcome == MessageAlerter.Outcome.SHOWN) shownAt += t
        if (b.tick(t, OK)?.outcome == MessageAlerter.Outcome.SHOWN) shownAt += t
        t += 100
    }
    check(shownAt.size >= 10 && shownAt.zipWithNext().all { (x, y) -> y - x >= MessageAlerts.MIN_GAP_MS }) { "shown at $shownAt" }
}

private fun press() {
    val a = MessageAlerter()
    eq(a.press(0), false, "no alert: the press plays music")
    a.message(MessageNotice("WhatsApp", "Alex"), 1_000, OK)
    a.message(MessageNotice("SMS", "Sam"), 2_000, OK)
    eq(a.press(3_000), true, "dismissed and consumed")
    eq(a.meta to a.pending, null to null, "cleared, burst dropped")
    eq(a.press(3_500), false, "the next press is music again")
    // Right after a timeout the press still only dismisses.
    val b = MessageAlerter()
    b.message(MessageNotice("WhatsApp", "Alex"), 0, OK)
    b.tick(8_000, OK)
    eq(b.press(9_000), true, "grace after timeout")
    eq(b.press(9_200), false, "grace used once")
    val c = MessageAlerter()
    c.message(MessageNotice("WhatsApp", "Alex"), 0, OK)
    c.tick(8_000, OK)
    eq(c.press(8_000 + MessageAlerts.PRESS_GRACE_MS + 1), false, "grace over")
}

private fun conditions() {
    val alex = MessageNotice("WhatsApp", "Alex")
    for ((what, cond) in listOf("switch off" to OK.copy(enabled = false), "link not ready" to OK.copy(ready = false))) {
        val a = MessageAlerter()
        eq(a.message(alex, 0, cond).outcome, MessageAlerter.Outcome.IGNORED, what)
        eq(a.meta to a.size, null to 0, "$what: nothing shown, nothing kept")
    }
    // Music or a call: not shown, never shown later by itself, but kept for paging.
    for ((what, cond) in listOf("music playing" to OK.copy(playing = true), "in a call" to OK.copy(inCall = true), "a call over music" to OK.copy(inCall = true, overMusic = true))) {
        val a = MessageAlerter()
        eq(a.message(alex, 0, cond).outcome, MessageAlerter.Outcome.KEPT, what)
        eq(a.meta to a.pending, null to null, "$what: nothing shown or queued")
        eq(a.tick(60_000, OK), null, "$what: does not show itself afterwards")
        eq(a.size, 1, "$what: in the inbox")
    }
    // Showing, then music starts / a call rings / the switch goes off: cleared at once, queue dropped.
    for ((cond, want) in listOf(
        OK.copy(playing = true) to MessageAlerter.Outcome.CLEARED_MUSIC,
        OK.copy(inCall = true) to MessageAlerter.Outcome.CLEARED_CALL,
        OK.copy(enabled = false) to MessageAlerter.Outcome.CLEARED_OFF,
        OK.copy(ready = false) to MessageAlerter.Outcome.CLEARED_OFF
    )) {
        val a = MessageAlerter()
        a.message(alex, 0, OK); a.message(MessageNotice("SMS", "Sam"), 1_000, OK)
        eq(a.tick(2_000, cond)?.outcome, want, "cleared: $want")
        eq(a.meta to a.pending, null to null, "$want: nothing left")
        eq(a.press(2_100), false, "$want: no grace, the press is music")
        eq(a.tick(20_000, OK), null, "$want: the dropped burst never shows")
    }
    // A queued alert is dropped when the conditions fail before its turn.
    val a = MessageAlerter()
    a.message(alex, 0, OK); a.tick(8_000, OK)
    a.message(MessageNotice("SMS", "Sam"), 9_000, OK)
    eq(a.tick(9_500, OK.copy(playing = true)), null, "queued, music started")
    eq(a.tick(11_000, OK), null, "and dropped")
    // reset() (link down) forgets everything, including the rate limit.
    a.message(alex, 30_000, OK); a.reset()
    eq(a.message(alex, 30_500, OK).outcome, MessageAlerter.Outcome.SHOWN, "fresh after reset")
    eq(a.size, 1, "reset emptied the inbox")
    // The switch going off (or the link) forgets the inbox, also when nothing is showing.
    val b = MessageAlerter()
    b.message(alex, 0, OK); b.tick(8_000, OK)
    eq(b.size, 1, "kept after the timeout")
    b.tick(9_000, OK.copy(enabled = false))
    eq(b.size, 0, "switch off: forgotten")
    val c = MessageAlerter()
    c.message(alex, 0, OK); c.tick(1_000, OK.copy(enabled = false))
    eq(c.size, 0, "switch off while showing: forgotten")
}

private fun notice(n: Int) = MessageNotice("App$n", "Sender$n")

/** The last five notices, oldest first; the first line carries the position once there is more than one. */
private fun inbox() {
    eq(MessageAlerts.title("WhatsApp", 1, 1), "WhatsApp", "one notice: the app alone")
    eq(MessageAlerts.title("WhatsApp", 2, 3), "2of3 WhatsApp", "position in front")
    // What the display receives keeps the position readable (a '/' would be dropped on the wire).
    eq(MusicText.marquee(MessageAlerts.title("WhatsApp", 2, 3), 0), "2of3 Wha", "first 8 characters at rest")
    val encoded = String(MusicMeta(MessageAlerts.title("WhatsApp", 2, 3), "Alex").encode(), 0, 14, Charsets.US_ASCII).trimEnd('\u0000')
    eq(encoded, "2of3 WhatsApp", "0x0305 title bytes")

    val a = MessageAlerter()
    var t = 0L
    for (n in 1..7) {
        eq(a.message(notice(n), t, OK).outcome, MessageAlerter.Outcome.SHOWN, "notice $n shown")
        eq(a.showing, notice(n), "the new message shows itself")
        eq(a.position to a.size, minOf(n, 5) to minOf(n, 5), "newest is last")
        eq(a.meta, MusicMeta(if (n == 1) "App1" else "${minOf(n, 5)}of${minOf(n, 5)} App$n", "Sender$n"), "lines of notice $n")
        eq(a.tick(t + 8_000, OK)?.outcome, MessageAlerter.Outcome.CLEARED_TIMEOUT, "notice $n timed out")
        eq(a.meta, null, "the song text is back")
        t += 10_000
    }
    eq(a.notices, (3..7).map(::notice), "only the last five, oldest first")
    eq(a.position, 0, "nothing showing")

    // A burst while one shows: all in the inbox at once; only the latest shows itself afterwards.
    val b = MessageAlerter()
    b.message(notice(1), 0, OK)
    eq(b.message(notice(2), 1_000, OK).outcome, MessageAlerter.Outcome.QUEUED, "queued")
    eq(b.message(notice(3), 2_000, OK).outcome, MessageAlerter.Outcome.QUEUED, "queued")
    eq(b.meta, MusicMeta("1of3 App1", "Sender1"), "the first stays, the count follows")
    b.tick(8_000, OK)
    eq(b.tick(10_000, OK)?.notice, notice(3), "then the latest")
    eq(b.meta, MusicMeta("3of3 App3", "Sender3"), "3 of 3")

    // Overflow while the oldest shows: it leaves the inbox and the next one takes its place.
    val c = MessageAlerter()
    c.message(notice(1), 0, OK)
    for (n in 2..5) c.message(notice(n), n * 100L, OK)
    eq(c.showing to c.position, notice(1) to 1, "still the first")
    c.message(notice(6), 600, OK)
    eq(c.showing to c.position, notice(2) to 1, "the oldest fell out")
    eq(c.size, 5, "never more than five")
    // Overflow while a later one shows: the same notice stays up, one place lower.
    c.page(forward = true, now = 700); c.page(forward = true, now = 800)
    eq(c.showing to c.position, notice(4) to 3, "paged to the third")
    c.message(notice(7), 900, OK)
    eq(c.showing to c.position, notice(4) to 2, "same notice, one place down")

    // Notices older than half an hour are forgotten when the next message arrives.
    val d = MessageAlerter()
    d.message(notice(1), 0, OK); d.tick(8_000, OK)
    d.message(notice(2), 20 * 60_000L, OK); d.tick(20 * 60_000L + 8_000, OK)
    eq(d.size, 2, "both recent")
    d.message(notice(3), MessageAlerts.INBOX_MAX_AGE_MS + 1_000, OK)
    eq(d.notices, listOf(notice(2), notice(3)), "the stale one is gone")

    // keep(): in the inbox without showing (the popup showed it); nothing while the switch is off.
    val e = MessageAlerter()
    e.keep(notice(1), 0, OK)
    eq(e.size to e.meta, 1 to null, "kept, not shown")
    eq(e.tick(60_000, OK), null, "never shows by itself")
    e.keep(notice(2), 61_000, OK.copy(enabled = false))
    eq(e.size, 1, "switch off: not kept")
    eq(e.message(notice(3), 62_000, OK).outcome, MessageAlerter.Outcome.SHOWN, "the next message shows")
    eq(e.meta, MusicMeta("2of2 App3", "Sender3"), "and counts the kept one")

    // One entry per conversation: the same sender again moves to the newest place with the newer text.
    val f = MessageAlerter()
    f.message(MessageNotice("WhatsApp", "Alex", "one"), 0, OK)
    f.message(notice(2), 1_000, OK)
    f.message(MessageNotice("WhatsApp", "Alex", "two"), 2_000, OK)
    eq(f.notices, listOf(notice(2), MessageNotice("WhatsApp", "Alex", "two")), "same sender: one entry, newest place, newer text")
    eq(f.showing?.text to f.position, "two" to 2, "the display follows its sender")
    f.message(notice(2).copy(text = "x"), 3_000, OK)
    eq(f.showing?.sender to f.position, "Alex" to 1, "a sender from further back moves up; the display stays on Alex")
    eq(f.size, 2, "still two conversations")
    f.message(MessageNotice("SMS", "Alex"), 4_000, OK)
    eq(f.size, 3, "the same name in another app is another conversation")

    // A notice never prints who or what: only the app.
    val printed = MessageNotice("WhatsApp", "Alex Fernandes", "see you at eight").toString()
    check("Alex" !in printed && "eight" !in printed && "WhatsApp" in printed) { "toString leaks: $printed" }
}

/** Handlebar next/previous while an alert shows: consumed, wraps, restarts the 8 s timer. */
private fun paging() {
    val a = MessageAlerter()
    eq(a.page(forward = true, now = 0), false, "no alert: next skips a track")
    eq(a.page(forward = false, now = 0), false, "no alert: previous too")
    a.message(notice(1), 0, OK); a.tick(8_000, OK)
    a.message(notice(2), 10_000, OK); a.tick(18_000, OK)
    a.message(notice(3), 20_000, OK)
    eq(a.meta, MusicMeta("3of3 App3", "Sender3"), "newest showing")
    eq(a.page(forward = false, now = 21_000), true, "previous consumed")
    eq(a.meta, MusicMeta("2of3 App2", "Sender2"), "one older")
    eq(a.page(forward = false, now = 22_000), true, "previous again")
    eq(a.meta, MusicMeta("1of3 App1", "Sender1"), "oldest")
    eq(a.page(forward = false, now = 23_000), true, "previous at the oldest")
    eq(a.meta, MusicMeta("3of3 App3", "Sender3"), "wraps to the newest")
    eq(a.page(forward = true, now = 24_000), true, "next at the newest")
    eq(a.meta, MusicMeta("1of3 App1", "Sender1"), "wraps to the oldest")
    eq(a.page(forward = true, now = 25_000), true, "next")
    eq(a.meta, MusicMeta("2of3 App2", "Sender2"), "one newer")
    // The timer restarted at the last page: 8 s from 25 s, not from 20 s.
    eq(a.tick(32_999, OK), null, "still showing 7.999 s after the last page")
    eq(a.tick(33_000, OK)?.outcome, MessageAlerter.Outcome.CLEARED_TIMEOUT, "cleared 8 s after the last page")
    eq(a.meta, null, "song text back")
    // Right after the timeout the press is still not a track skip; then it is again.
    eq(a.page(forward = true, now = 33_500), true, "grace after timeout")
    eq(a.meta, null, "the late press shows nothing")
    eq(a.page(forward = true, now = 33_600), false, "grace used once")
    // One notice: paging stays on it and still restarts the timer.
    val b = MessageAlerter()
    b.message(notice(1), 0, OK)
    eq(b.page(forward = true, now = 5_000), true, "consumed")
    eq(b.meta, MusicMeta("App1", "Sender1"), "same notice, no position")
    eq(b.tick(12_999, OK), null, "timer restarted")
    eq(b.tick(13_000, OK)?.outcome, MessageAlerter.Outcome.CLEARED_TIMEOUT, "then cleared")
    // Play/pause still dismisses from any page; nothing is lost from the inbox.
    val c = MessageAlerter()
    c.message(notice(1), 0, OK); c.message(notice(2), 1_000, OK)
    c.page(forward = true, now = 2_000)
    eq(c.showing, notice(2), "paged to the queued one")
    eq(c.pending, null, "seen: it will not show itself again")
    eq(c.press(3_000), true, "dismissed")
    eq(c.meta to c.size, null to 2, "gone from the display, kept in the inbox")
    eq(c.tick(20_000, OK), null, "nothing shows by itself")
    // Paging away from a queued notice without reaching it: it still shows itself afterwards.
    val d = MessageAlerter()
    d.message(notice(1), 0, OK); d.tick(8_000, OK)
    d.message(notice(2), 10_000, OK)
    d.message(notice(3), 11_000, OK)
    d.page(forward = false, now = 12_000)
    eq(d.showing to d.pending, notice(1) to notice(3), "on the oldest, the newest still queued")
    d.tick(20_000, OK)
    eq(d.tick(20_100, OK)?.notice, notice(3), "the queued one shows after the timeout")
    // A call ends paging at once; no grace.
    val e = MessageAlerter()
    e.message(notice(1), 0, OK); e.message(notice(2), 100, OK)
    e.page(forward = true, now = 1_000)
    eq(e.tick(1_100, OK.copy(inCall = true))?.outcome, MessageAlerter.Outcome.CLEARED_CALL, "call wins")
    eq(e.page(forward = true, now = 1_200), false, "the press is no longer ours")
}

/** "Also while music plays": the alert covers the song text and gives it back. */
private fun overMusic() {
    val music = OK.copy(playing = true, overMusic = true)
    val a = MessageAlerter()
    eq(a.message(notice(1), 0, music).outcome, MessageAlerter.Outcome.SHOWN, "shown over music")
    eq(a.tick(4_000, music), null, "stays while the music plays")
    eq(a.tick(8_000, music)?.outcome, MessageAlerter.Outcome.CLEARED_TIMEOUT, "times out as usual")
    eq(a.meta, null, "the song text is back")
    // Still rate limited, still never during a call.
    eq(a.message(notice(2), 9_000, music).outcome, MessageAlerter.Outcome.QUEUED, "inside the gap")
    eq(a.tick(10_000, music)?.outcome, MessageAlerter.Outcome.SHOWN, "after the gap")
    eq(a.tick(11_000, music.copy(inCall = true))?.outcome, MessageAlerter.Outcome.CLEARED_CALL, "call wins")
    eq(a.message(notice(3), 30_000, music.copy(inCall = true)).outcome, MessageAlerter.Outcome.KEPT, "in a call: only kept")
    // The switch going off while an alert covers the song: the song comes back at once.
    val b = MessageAlerter()
    b.message(notice(1), 0, music)
    eq(b.tick(1_000, music.copy(overMusic = false))?.outcome, MessageAlerter.Outcome.CLEARED_MUSIC, "option off: cleared")
    // Without the option, music starting clears as before.
    val c = MessageAlerter()
    c.message(notice(1), 0, OK)
    eq(c.tick(1_000, OK.copy(playing = true))?.outcome, MessageAlerter.Outcome.CLEARED_MUSIC, "default: music clears the alert")
    // Paging and dismissing work the same over music.
    val d = MessageAlerter()
    d.message(notice(1), 0, music); d.message(notice(2), 500, music)
    eq(d.page(forward = true, now = 1_000), true, "next pages instead of skipping the track")
    eq(d.press(2_000), true, "play/pause dismisses instead of pausing")
}

/** "Show the message text": off by default; on, the second line scrolls sender and text. */
private fun messageText() {
    eq(MessageAlerts.body(null), null, "no text")
    eq(MessageAlerts.body("  \n "), null, "blank text")
    eq(MessageAlerts.body(" see\nyou   at 8 "), "see you at 8", "single spaces")
    eq(MessageAlerts.body("x".repeat(1_000))?.length, MessageAlerts.TEXT_KEPT, "kept text is capped")
    val made = MessageAlerts.notice("com.whatsapp", "WhatsApp", false, "Alex", null, false, text = " running late\n")
    eq(made.text, "running late", "the notice carries the tidied text")
    eq(MessageAlerts.notice("com.whatsapp", "WhatsApp", false, "Alex", null, false).text, null, "and none unless it was handed in")
    eq(made.meta, MusicMeta("WhatsApp", "Alex"), "meta is names only")

    val long = MessageNotice("WhatsApp", "Priya Raghunat", "word ".repeat(40).trim())
    eq(MessageAlerts.senderLine(long, withText = false), "Priya Raghunat", "text off: the sender")
    val line = MessageAlerts.senderLine(long, withText = true)
    check(line.startsWith("Priya Raghunat: word word") && line.length <= "Priya Raghunat: ".length + MessageAlerts.TEXT_SHOWN) { "line: $line" }
    eq(MessageAlerts.senderLine(MessageNotice("SMS", "Sam"), withText = true), "Sam", "no text to show")
    eq(MessageAlerts.senderLine(MessageNotice("SMS", "Sam", "ok"), withText = true), "Sam: ok", "short text")

    val a = MessageAlerter()
    val text = OK.copy(showText = true)
    a.message(MessageNotice("SMS", "Sam", "see you at 8"), 0, OK)
    eq(a.meta, MusicMeta("SMS", "Sam"), "names only")
    eq(a.lines(withText = false), MusicMeta("SMS", "Sam"), "switch off: no text on the display")
    eq(a.lines(withText = true), MusicMeta("SMS", "Sam: see you at 8"), "switch on: sender and text")
    // Every window the display gets is at most 8 characters of letters, digits and spaces.
    for (ms in 0..20_000L step 200) {
        val shown = MusicText.scrolled(a.lines(withText = true)!!, ms)
        check(shown.artist.length <= MusicText.VISIBLE && shown.artist.all { it.isLetterOrDigit() || it == ' ' }) { "window '${shown.artist}'" }
    }
    eq(MusicText.marquee("Sam: see you at 8", 0), "Sam see ", "rests at the sender")
    // With text the alert stays for one pass through the line, never longer than the cap; without, 8 s.
    val pass = MusicText.passMs("Sam: see you at 8")
    check(pass > MessageAlerts.SHOW_MS && pass < MessageAlerts.TEXT_SHOW_MAX_MS) { "pass $pass" }
    eq(a.tick(pass - 1, text), null, "still scrolling")
    eq(a.tick(pass, text)?.outcome, MessageAlerter.Outcome.CLEARED_TIMEOUT, "cleared after one pass")
    val b = MessageAlerter()
    b.message(long, 0, text)
    eq(b.tick(MessageAlerts.TEXT_SHOW_MAX_MS - 1, text), null, "a long text scrolls on")
    eq(b.tick(MessageAlerts.TEXT_SHOW_MAX_MS, text)?.outcome, MessageAlerter.Outcome.CLEARED_TIMEOUT, "capped")
    val c = MessageAlerter()
    c.message(long, 0, OK)
    eq(c.tick(8_000, OK)?.outcome, MessageAlerter.Outcome.CLEARED_TIMEOUT, "text off: 8 s whatever the notice carries")
    val d = MessageAlerter()
    d.message(MessageNotice("SMS", "Sam"), 0, text)
    eq(d.tick(8_000, text)?.outcome, MessageAlerter.Outcome.CLEARED_TIMEOUT, "no text in the notice: 8 s")
    eq(MusicText.passMs("Alex"), 0L, "text that fits does not scroll")

    // Read aloud (popup, accept): who, then the text; no "from" for an unnamed sender.
    eq(MessageAlerts.spoken(MessageNotice("WhatsApp", "Alex", "see you at 8")), "WhatsApp message from Alex. see you at 8", "spoken")
    eq(MessageAlerts.spoken(MessageNotice("SMS", "Sam")), "SMS message from Sam", "spoken without text")
    eq(MessageAlerts.spoken(MessageNotice("Telegram", MessageAlerts.NO_NAME, "hello")), "New Telegram message. hello", "spoken, no name")
    eq(MessageAlerts.spoken(MessageNotice("Message", "Kim")), "Message from Kim", "spoken, unknown app")
    // The log lines never carry a sender or a text.
    val alerter = MessageAlerter()
    for (outcome in MessageAlerter.Outcome.entries) {
        val described = alerter.describe(MessageAlerter.Change(outcome, MessageNotice("WhatsApp", "Alex", "secret words"))).orEmpty()
        check("Alex" !in described && "secret" !in described) { "log line leaks: $described" }
    }
}
