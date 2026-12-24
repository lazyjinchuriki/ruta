package dev.codesurgen.ruta

// Song text for the cluster: romanisation (Translit), upload wording removed and long titles wrapped (MusicText).

private fun eq(actual: Any?, expected: Any?, what: String) = check(actual == expected) { "$what: got '$actual', want '$expected'" }

fun main() {
    kana()
    devanagari()
    otherScripts()
    clean()
    lines()
    meta()
    marquee()
    println("MusicTextTest: all checks passed")
}

private fun kana() {
    eq(Translit.toLatin("Believer"), "Believer", "ASCII unchanged")
    eq(Translit.toLatin("よるにかける"), "Yorunikakeru", "hiragana")
    eq(Translit.toLatin("ラーメン"), "Ramen", "katakana, long mark dropped")
    eq(Translit.toLatin("きゃりーぱみゅぱみゅ"), "Kyaripamyupamyu", "digraphs")
    eq(Translit.toLatin("しゃしん ちゅうい じょうず"), "Shashin Chuui Jouzu", "sh/ch/j digraphs")
    eq(Translit.toLatin("がっこう"), "Gakkou", "doubled consonant")
    eq(Translit.toLatin("マッチ"), "Matchi", "doubled ch")
    eq(Translit.toLatin("ファイト"), "Faito", "small vowel")
    eq(Translit.toLatin("パーティー"), "Pati", "ti")
    eq(Translit.toLatin("ウィンク"), "Winku", "wi")
    eq(Translit.toLatin("ｱｲﾄﾞﾙ"), "Aidoru", "half-width katakana")
    eq(Translit.toLatin("アイドル - YOASOBI"), "Aidoru - YOASOBI", "mixed with ASCII")
    // Kanji needs the reading table (JapaneseTest); without it the kanji stays here and the display field drops it.
    eq(Translit.toLatin("夜に駆ける"), "夜Ni駆Keru", "kanji left alone without the table")
}

private fun devanagari() {
    eq(Translit.toLatin("दिल"), "Dil", "final a dropped")
    eq(Translit.toLatin("तेरा बन जाऊंगा"), "Tera Ban Jaunga", "words")
    eq(Translit.toLatin("करना"), "Karna", "medial a dropped")
    eq(Translit.toLatin("कमल"), "Kamal", "middle a kept")
    eq(Translit.toLatin("दिलवाले"), "Dilvale", "left to right")
    eq(Translit.toLatin("धड़कन"), "Dharkan", "nukta")
    eq(Translit.toLatin("ज़िंदगी"), "Zindgi", "precomposed nukta, anusvara")
    eq(Translit.toLatin("मित्र"), "Mitra", "conjunct keeps its a")
    eq(Translit.toLatin("दोस्त"), "Dost", "conjunct end without a")
    eq(Translit.toLatin("कृष्ण"), "Krishna", "soft conjunct end")
    eq(Translit.toLatin("मोहब्बत"), "Mohabbat", "doubled consonant")
    eq(Translit.toLatin("इश्क़"), "Ishq", "vowel letter, virama")
    eq(Translit.toLatin("मैं हूँ ना"), "Main Hun Na", "nasals, single syllable")
    eq(Translit.toLatin("१२३ गाना"), "123 Gana", "digits")
    eq(Translit.toLatin("राम"), "Ram", "name")
}

private fun otherScripts() {
    eq(Translit.toLatin("Мир"), "Мир", "no platform transliterator: unchanged")
    Translit.fallback = { "<$it>" }
    try {
        eq(Translit.toLatin("Мир 2"), "<Мир> 2", "other scripts go to the platform, by run")
        eq(Translit.toLatin("दिल よる"), "Dil Yoru", "built-in scripts never reach it")
        Translit.fallback = { error("boom") }
        eq(Translit.toLatin("Мир"), "Мир", "a failing transliterator changes nothing")
    } finally {
        Translit.fallback = null
    }
}

private fun clean() {
    eq(MusicText.clean("Kesariya (Official Video) | Brahmastra | Ranbir"), "Kesariya", "group and pipe tail")
    eq(MusicText.clean("Believer [Official Audio]"), "Believer", "square brackets")
    eq(MusicText.clean("Tum Hi Ho (Lyrics)"), "Tum Hi Ho", "lyrics")
    eq(MusicText.clean("Shape of You (feat. Stormzy) [Remix]"), "Shape of You [Remix]", "feat group, remix kept")
    eq(MusicText.clean("Blinding Lights (Remastered 2020)"), "Blinding Lights", "remaster")
    eq(MusicText.clean("Apna Bana Le - Full Video Song"), "Apna Bana Le", "dash tail")
    eq(MusicText.clean("Heat Waves ft. iann dior"), "Heat Waves", "feat tail")
    eq(MusicText.clean("01_track_name.mp3"), "01 track name", "file name")
    eq(MusicText.clean("Hotel California (Live)"), "Hotel California (Live)", "live kept")
    eq(MusicText.clean("Song (From \"Movie\")"), "Song", "from the film")
    eq(MusicText.clean("(Official Video)"), "(Official Video)", "nothing left: unchanged")
    eq(MusicText.clean("  Plain Title  "), "Plain Title", "trimmed")
    eq(MusicText.cleanArtist("Arijit Singh - Topic"), "Arijit Singh", "topic channel")
    eq(MusicText.cleanArtist("ImagineDragonsVEVO"), "ImagineDragons", "vevo")
}

private fun lines() {
    fun lines(title: String, artist: String, wrap: Boolean = true) = MusicText.lines(title, artist, tidy = true, wrap = wrap)
    eq(lines("Believer", "Imagine Dragons"), "Believer" to "Imagine Dragons", "short title keeps the artist")
    eq(lines("Tera Ban Jaunga (Official Video)", "Akhil"), "Tera Ban" to "Jaunga", "wraps at a space")
    eq(lines("Bohemian Rhapsody", "Queen"), "Bohemian" to "Rhapsody", "two words")
    eq(lines("Supercalifragilistic", "X"), "Supercalifragi" to "listic", "one long word")
    eq(lines("Somebody That I Used To Know", "Gotye"), "Somebody That" to "I Used To Know", "second line fits")
    eq(lines("Bohemian Rhapsody", "Queen", wrap = false), "Bohemian Rhapsody" to "Queen", "wrap off: the field cuts it")
    eq(lines("Don't Stop", "Queen"), "Dont Stop" to "Queen", "length counts what the display gets")
    eq(lines("アイドル", "YOASOBI"), "Aidoru" to "YOASOBI", "romanised")
}

private fun meta() {
    eq(MusicMeta.of("Bohemian Rhapsody (Official Video)", "Queen", null), MusicMeta("Bohemian Rhapsody (Official Video)", "Queen"), "default: as before")
    eq(MusicMeta.of("Bohemian Rhapsody (Official Video)", "Queen", null, tidy = true), MusicMeta("Bohemian Rhapsody", "Queen"), "tidy")
    eq(MusicMeta.of("Bohemian Rhapsody (Official Video)", "Queen", null, tidy = true, wrap = true), MusicMeta("Bohemian", "Rhapsody"), "tidy and wrap")
    eq(MusicMeta.of("T", null, "Album", tidy = true, wrap = true), MusicMeta("T", "Album"), "album fallback")
    check(MusicMeta.of("दिल", "अरिजीत", null).encode().contentEquals(MusicMeta("Dil", "Arijit").encode())) { "romanised in the frame" }
}

private fun marquee() {
    val hold = MusicText.HOLD_MS; val step = MusicText.STEP_MS
    eq(MusicText.VISIBLE, 8, "window")
    eq(MusicText.marquee("RADWIMPS", 99_999), "RADWIMPS", "text that fits never moves")
    check(!MusicText.scrolls("RADWIMPS") && !MusicText.scrolls("12345678") && MusicText.scrolls("123456789"))
    val title = "Seputenbasan" // 12 characters, 8 shown
    eq(MusicText.marquee(title, 0), "Seputenb", "starts at the beginning")
    eq(MusicText.marquee(title, hold - 1), "Seputenb", "rests first")
    eq(MusicText.marquee(title, hold), "eputenba", "then moves one character")
    eq(MusicText.marquee(title, hold + step), "putenbas", "per step")
    eq(MusicText.marquee(title, hold + 4 * step), "enbasan ", "the end runs into the gap")
    eq(MusicText.marquee(title, hold + 9 * step), "an   Sep", "and the start follows it")
    val cycle = hold + (title.length + 3) * step
    eq(MusicText.marquee(title, cycle), "Seputenb", "starts over")
    eq(MusicText.marquee(title, hold + 14 * step), "Seputenb", "wraps onto the start as the rest begins")
    for (t in 0..(2 * cycle) step 50) check(MusicText.marquee(title, t).length == MusicText.VISIBLE) { "window size at $t" }
    eq(MusicText.marquee("Don't Stop Me Now", 0), "Dont Sto", "scrolls what the display receives")
    val song = MusicMeta("Seputenbasan", "RADWIMPS")
    eq(MusicText.scrolled(song, hold), MusicMeta("eputenba", "RADWIMPS"), "only the long line moves")
    eq(MusicText.scrolled(MusicMeta("Short", "RADWIMPS"), hold), MusicMeta("Short", "RADWIMPS"), "nothing to scroll")
    eq(RoadNames.whole("Swami Vidyananda Road"), "Swami Vidyananda Rd", "whole road name for scrolling")
}
