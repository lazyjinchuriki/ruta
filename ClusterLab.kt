package dev.codesurgen.ruta

/**
 * "Popup test" (More › Diagnostics): a fixed script that shows what the cluster does with frames
 * Ruta normally sends only for a real call, song or route. It answers, on a parked scooter:
 *  - does song text (0x0305) show without a media session, paused, playing; how many characters;
 *  - what each call state of 0x0301 looks like with no real call, with and without caller text
 *    (0x0302), and whether the buzzer sounds;
 *  - whether the handlebar accept / reject send 0x0306 while a popup shows and while nothing shows;
 *  - what each voice-assistant state (0x0307) draws;
 *  - whether the roundabout-exit and speed-limit bytes of 0x0303 are drawn.
 * Every step names itself on the display ("S5 INCOMING") and in the log, next to the handlebar
 * frames the scooter sends meanwhile. Only display slots are written, with the same frames and
 * rates as normal use; a real call ends the test. Pure Kotlin (host tests).
 */
data class LabStep(
    val seconds: Int,
    /** Log line: what is on the wire and what the rider should try. */
    val label: String,
    val call: TcuCallState = TcuCallState.NONE,
    val caller: String? = null,
    /** Second half of the two-part caller form (7 + 7 bytes); null = one 14-byte field. */
    val caller2: String? = null,
    /** Unread-message and missed-call counts of 0x0301 during the step; null = the phone's real ones. */
    val unread: Int? = null,
    val missed: Int? = null,
    /** Song text; null clears it. */
    val song: MusicMeta? = null,
    /** 0x0304: media session flag and playing flag while this step runs. */
    val session: Boolean = false,
    val playing: Boolean = false,
    val voice: VoiceAssistState? = null,
    /** Turn-by-turn frame for the step: roundabout exit and speed limit bytes; null = no navigation. */
    val navExit: Int? = null,
    val navLimit: Int = 0
)

object ClusterLab {
    val STEPS: List<LabStep> = listOf(
        LabStep(6, "song text, no media session", song = MusicMeta("S1 NO SESSION", "HELLO VIDA")),
        LabStep(6, "song text, session paused; count the characters shown", song = MusicMeta("S2 PAUSED 1234", "12345678901234"), session = true),
        LabStep(6, "song text, session playing", song = MusicMeta("S3 PLAYING", "ABCDEFGHIJKLMN"), session = true, playing = true),
        LabStep(3, "song cleared"),
        LabStep(8, "incoming call with caller text; press ACCEPT", call = TcuCallState.INCOMING, caller = "S5 INCOMING"),
        LabStep(6, "active call, timer counting", call = TcuCallState.ACTIVE, caller = "S6 ACTIVE"),
        LabStep(4, "call ended", call = TcuCallState.ENDED),
        LabStep(5, "outgoing call", call = TcuCallState.OUTGOING, caller = "S8 OUTGOING"),
        LabStep(5, "conference call", call = TcuCallState.CONFERENCE),
        LabStep(3, "no call"),
        LabStep(8, "incoming call; press REJECT", call = TcuCallState.INCOMING, caller = "S11 REJECT ME"),
        LabStep(10, "no call, nothing showing; press ACCEPT, then REJECT, then the voice button", song = MusicMeta("S12 PRESS BTNS", "NO POPUP")),
        LabStep(6, "incoming call, 14-character caller; how much of 12345678901234 shows", call = TcuCallState.INCOMING, caller = "12345678901234"),
        LabStep(3, "no call"),
        LabStep(6, "incoming call, two-part caller ABCDEFG + 1234567; one line or two", call = TcuCallState.INCOMING, caller = "ABCDEFG", caller2 = "1234567"),
        LabStep(3, "no call"),
        LabStep(5, "call ended with caller text and no call before it; does a text banner show", call = TcuCallState.ENDED, caller = "S MSG BANNER"),
        LabStep(3, "no call"),
        LabStep(5, "7 unread messages; look at the envelope icon", unread = 7, missed = 0, song = MusicMeta("UNREAD 7", "NO MISSED")),
        LabStep(5, "3 missed calls, no unread; look at the top icons", unread = 0, missed = 3, song = MusicMeta("MISSED 3", "NO UNREAD")),
        LabStep(4, "no unread, no missed", unread = 0, missed = 0, song = MusicMeta("ICONS OFF", "NONE")),
        LabStep(3, "voice: listening", voice = VoiceAssistState.LISTENING, song = MusicMeta("S13 VOICE", "LISTENING")),
        LabStep(3, "voice: processing", voice = VoiceAssistState.PROCESSING, song = MusicMeta("S14 VOICE", "PROCESSING")),
        LabStep(3, "voice: responding", voice = VoiceAssistState.RESPONDING, song = MusicMeta("S15 VOICE", "RESPONDING")),
        LabStep(3, "voice: cancelled", voice = VoiceAssistState.CANCEL, song = MusicMeta("S16 VOICE", "CANCEL")),
        LabStep(3, "voice: negative response", voice = VoiceAssistState.NEGATIVE_RESPONSE, song = MusicMeta("S17 VOICE", "NEGATIVE")),
        LabStep(3, "voice: idle", voice = VoiceAssistState.NO_ACTION),
        LabStep(4, "roundabout, exit byte 1", navExit = 1),
        LabStep(4, "roundabout, exit byte 2", navExit = 2),
        LabStep(4, "roundabout, exit byte 3", navExit = 3),
        LabStep(4, "straight, speed-limit byte 40", navExit = 0, navLimit = 40),
        LabStep(4, "straight, speed-limit byte 60", navExit = 0, navLimit = 60)
    )

    val durationMs: Long = STEPS.sumOf { it.seconds } * 1_000L

    /** Index of the step running [elapsedMs] after the start; null before it and once the script is over. */
    fun indexAt(elapsedMs: Long): Int? {
        if (elapsedMs < 0) return null
        var end = 0L
        for ((index, step) in STEPS.withIndex()) {
            end += step.seconds * 1_000L
            if (elapsedMs < end) return index
        }
        return null
    }

    /** Milliseconds into its own step (the call timer of an ACTIVE step). */
    fun intoStep(elapsedMs: Long): Long {
        val index = indexAt(elapsedMs) ?: return 0
        return elapsedMs - STEPS.take(index).sumOf { it.seconds } * 1_000L
    }

    /** "Popup test 5/23: incoming call with caller text; press ACCEPT". */
    fun describe(index: Int): String = "Popup test ${index + 1}/${STEPS.size}: ${STEPS[index].label}"

    /** The turn-by-turn frame of a navigation step: its road names the byte under test. */
    fun navFrame(step: LabStep, hour: Int, minute: Int): NavFrame? {
        val exit = step.navExit ?: return null
        val roundabout = exit > 0
        return NavFrame(
            active = true, turn = if (roundabout) NavTurn.ROUNDABOUT_LEFT else NavTurn.STRAIGHT, distanceMeters = 200,
            nextTurn = NavTurn.STRAIGHT, arrivalHour24 = hour, arrivalMinute = minute, remainingMeters = 2400, remainingMinutes = 9,
            road = if (roundabout) "EXIT BYTE $exit" else "LIMIT ${step.navLimit}", roundaboutExit = exit, speedLimit = step.navLimit
        )
    }
}
