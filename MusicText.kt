package dev.codesurgen.ruta

/**
 * Song text for the cluster's two 14-character music lines (0x0305), which otherwise cut a title
 * such as "Kesariya (Official Video) | Brahmastra" after "Kesariya Offic":
 *  - [clean] drops what is not the song's name: "(Official Video)", "[Lyrics]", "(feat. X)",
 *    "| Movie | Singer" tails, a file extension, "- Topic" on artist names;
 *  - non-Latin scripts become letters instead of '?' ([Translit], applied by [IcbtText]);
 *  - [marquee] scrolls a line that is longer than the display shows (titles, artists, message alerts);
 *  - [lines] can instead continue a long title on the second line, in place of the artist.
 * Pure Kotlin (host tests).
 */
object MusicText {
    /** Size of each 0x0305 field. Confirm on the scooter how many of them the music screen shows. */
    const val FIELD = 14

    private val JUNK_WORDS = "official|video|audio|lyrics?|lyrical|visuali[sz]er|hd|hq|4k|8k|full song|full video|" +
        "music video|mv|m/v|remaster(?:ed)?|explicit|clean version|from|feat|ft|featuring|with|prod|free download|out now"
    /** A (…), […] or 【…】 group that starts with, or is only made of, upload wording. */
    private val JUNK_GROUP = Regex(
        """\s*[(\[【]\s*(?:(?:$JUNK_WORDS)\b[^)\]】]*|[^)\]】]*\b(?:official|video|audio|lyrics?|lyrical|visuali[sz]er|remaster(?:ed)?)\b[^)\]】]*)[)\]】]""",
        RegexOption.IGNORE_CASE
    )
    /** "Song | Movie | Singer", "Song || Singer": the song comes first. */
    private val PIPE_TAIL = Regex("""\s*[|｜].*$""")
    private val FEAT_TAIL = Regex("""\s+(?:feat\.?|ft\.?|featuring)\s.*$""", RegexOption.IGNORE_CASE)
    private val DASH_JUNK_TAIL = Regex(
        """\s+[-–—:]\s+(?:official|full|lyrics?|lyrical|audio|video|hd|hq|4k)\b.*$""", RegexOption.IGNORE_CASE
    )
    private val EXTENSION = Regex("""\.(?:mp3|m4a|flac|wav|ogg|opus|aac|wma|mp4|mkv|webm)$""", RegexOption.IGNORE_CASE)
    private val TOPIC = Regex("""\s+-\s+Topic$|VEVO$""")
    private val SPACES = Regex("""\s+""")

    /** The song's name without upload wording; the trimmed [title] itself when nothing else is left. */
    fun clean(title: String): String {
        var text = title.trim().replace(EXTENSION, "")
        text = text.replace(PIPE_TAIL, "")
        text = text.replace(JUNK_GROUP, "")
        text = text.replace(DASH_JUNK_TAIL, "").replace(FEAT_TAIL, "")
        text = text.replace('_', ' ').replace(SPACES, " ").trim().trimEnd('-', '–', '—', ':', ',').trim()
        return text.ifEmpty { title.trim() }
    }

    /** "Arijit Singh - Topic" (YouTube Music channels) → "Arijit Singh"; "ArtistVEVO" → "Artist". */
    fun cleanArtist(artist: String): String = artist.trim().replace(TOPIC, "").trim().ifEmpty { artist.trim() }

    /**
     * The two lines to send; [tidy] applies [clean] / [cleanArtist] first. A title that fits [width] keeps [artist] below it. A longer one
     * continues on the second line when [wrap] is on: split at the last space that keeps the first
     * line within [width] (mid-word only when one word is longer than the line), the rest cut to
     * [width]. Lengths count what the display receives ([IcbtText.sanitize]).
     */
    fun lines(title: String, artist: String, tidy: Boolean, wrap: Boolean, width: Int = FIELD): Pair<String, String> {
        val name = displayed(if (tidy) clean(title) else title)
        val by = displayed(if (tidy) cleanArtist(artist) else artist)
        if (!wrap || name.length <= width) return name to by
        val space = name.lastIndexOf(' ', width)
        val cut = if (space > 0) space else width
        return name.substring(0, cut).trim() to name.substring(cut).trim()
    }

    /**
     * Characters of a text line the VX2 Plus shows whole. One more and it cuts the text to this many
     * plus its own "…" (seen: "Seputenb…" on the music line, "12345678…" for a 9-digit road name).
     */
    const val VISIBLE = 8
    /** Scrolling: the start of the text rests for [HOLD_MS], then the window moves one character every [STEP_MS]. */
    const val HOLD_MS = 1_600L
    const val STEP_MS = 400L
    private const val GAP = "   "

    /** True when [text], as displayed, is longer than the line shows. */
    fun scrolls(text: String, visible: Int = VISIBLE): Boolean = displayed(text).length > visible

    /**
     * The [visible]-character window of [text] to show [elapsedMs] after it first appeared: text that
     * fits is returned whole; longer text rests at its start, then runs through like a ticker and
     * starts over after a short gap. Never longer than [visible], so the display adds no "…".
     */
    fun marquee(text: String, elapsedMs: Long, visible: Int = VISIBLE): String {
        val shown = displayed(text)
        if (shown.length <= visible) return shown
        val loop = shown + GAP
        val cycle = HOLD_MS + loop.length * STEP_MS
        val into = (elapsedMs.coerceAtLeast(0) % cycle) - HOLD_MS
        val offset = if (into < 0) 0 else ((into / STEP_MS).toInt() + 1) % loop.length
        return (loop + loop).substring(offset, offset + visible)
    }

    /** How long one pass of [marquee] through [text] takes (rest, run, gap); 0 for text that fits. */
    fun passMs(text: String, visible: Int = VISIBLE): Long {
        val shown = displayed(text)
        return if (shown.length <= visible) 0 else HOLD_MS + (shown.length + GAP.length) * STEP_MS
    }

    /** Both lines of [meta] at [elapsedMs] ([marquee]); each scrolls on its own when it is too long. */
    fun scrolled(meta: MusicMeta, elapsedMs: Long): MusicMeta =
        if (!scrolls(meta.title) && !scrolls(meta.artist)) meta
        else MusicMeta(marquee(meta.title, elapsedMs), marquee(meta.artist, elapsedMs))

    /** What the cluster receives for [text]: ASCII, symbols removed, single spaces. */
    private fun displayed(text: String): String = IcbtText.sanitize(text, "").replace(SPACES, " ").trim()
}
