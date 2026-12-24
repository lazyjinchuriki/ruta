package dev.codesurgen.ruta

/**
 * Song text for the cluster's two 14-character music lines (0x0305), which otherwise cut a title
 * such as "Kesariya (Official Video) | Brahmastra" after "Kesariya Offic":
 *  - [clean] drops what is not the song's name: "(Official Video)", "[Lyrics]", "(feat. X)",
 *    "| Movie | Singer" tails, a file extension, "- Topic" on artist names;
 *  - non-Latin scripts become letters instead of '?' ([Translit], applied by [IcbtText]);
 *  - [lines] continues a title that is still too long on the second line, in place of the artist.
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

    /** What the cluster receives for [text]: ASCII, symbols removed, single spaces. */
    private fun displayed(text: String): String = IcbtText.sanitize(text, "").replace(SPACES, " ").trim()
}
