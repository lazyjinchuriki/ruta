package dev.codesurgen.ruta

/**
 * Kanji readings for [Translit], from the table tools/build_jdict.py writes (res/raw/jdict.txt:
 * JMdict words and KANJIDIC2 single-kanji readings, sorted by key). The table stays one String
 * that is searched in place, so it costs its own size and one Int per line.
 *
 * [romanize] reads a run of Japanese text without a grammar, which is enough for song titles and
 * names of things:
 *  - at a kanji, the longest word of the table that starts there ("駆ける" → kakeru, "東京" → toukyou);
 *  - else the kanji alone: beside other kanji its on reading ("前" → zen); standing alone its
 *    reading as a word ("夜" → yoru), or its kun stem when its own ending follows ("行った" → itta);
 *  - kana in between by [Translit.kanaRomaji]; a lone は after a word is the particle "wa".
 * Words are capitalised and separated by spaces ("夜に駆ける" → "Yoru Ni Kakeru"); a kanji read on
 * its own beside other kanji joins them. A kanji missing from the table gives nothing.
 * Readings are the dictionary's first choice, so some names and poetic readings come out differently.
 * Pure Kotlin (host tests).
 */
class JapaneseDict(private val data: String) {
    /** Start of every line of [data]. */
    private val lines: IntArray = run {
        var count = 0
        for (c in data) if (c == '\n') count++
        val starts = IntArray(count)
        var line = 0; var start = 0
        for (i in data.indices) if (data[i] == '\n') { starts[line++] = start; start = i + 1 }
        starts
    }

    val size: Int get() = lines.size

    /** The fields after the key of the line whose key is [text] from [from], [length] long; null without one. */
    private fun find(text: String, from: Int, length: Int): List<String>? {
        var low = 0; var high = lines.size - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val order = compare(lines[mid], text, from, length)
            when {
                order < 0 -> low = mid + 1
                order > 0 -> high = mid - 1
                else -> {
                    val start = lines[mid] + length + 1
                    val end = data.indexOf('\n', start)
                    return data.substring(start, end).split('\t')
                }
            }
        }
        return null
    }

    /** Line key at [line] against the [length] chars of [text] from [from]: negative when the key sorts first. */
    private fun compare(line: Int, text: String, from: Int, length: Int): Int {
        var i = 0
        while (true) {
            val key = data[line + i]
            val keyEnded = key == '\t'
            if (i == length) return if (keyEnded) 0 else 1
            if (keyEnded) return -1
            val diff = key.compareTo(text[from + i])
            if (diff != 0) return diff
            i++
        }
    }

    private enum class Kind { WORD, JOINED, ALONE, STEM, KANA }
    private class Token(val text: String, val kind: Kind)

    fun romanize(run: String): String {
        val tokens = ArrayList<Token>()
        var lastSingle = ""
        var i = 0
        while (i < run.length) {
            val c = run[i]
            when {
                c == ITERATION -> { if (lastSingle.isNotEmpty()) tokens.add(Token(lastSingle, Kind.JOINED)); i++ }
                isKanji(c) -> {
                    var matched = 0
                    var reading: String? = null
                    for (length in minOf(MAX_WORD, run.length - i) downTo 2) {
                        reading = find(run, i, length)?.firstOrNull()?.takeIf { it.isNotEmpty() }
                        if (reading != null) { matched = length; break }
                    }
                    if (reading != null) {
                        tokens.add(Token(Translit.kanaRomaji(reading), Kind.WORD))
                        lastSingle = ""
                        i += matched
                    } else {
                        single(run, i)?.let { tokens.add(it); lastSingle = it.text }
                        i++
                    }
                }
                else -> {
                    var end = i
                    while (end < run.length && !isKanji(run[end]) && run[end] != ITERATION) end++
                    val kana = run.substring(i, end)
                    val particle = kana == "は" && tokens.isNotEmpty()
                    tokens.add(Token(if (particle) "wa" else Translit.kanaRomaji(kana), Kind.KANA))
                    lastSingle = ""
                    i = end
                }
            }
        }
        val out = StringBuilder()
        var previous: Token? = null
        for (token in tokens) {
            if (token.text.isEmpty()) continue
            val joins = previous != null && when {
                previous.kind == Kind.STEM -> token.kind == Kind.KANA
                token.kind == Kind.JOINED -> previous.kind == Kind.JOINED || previous.kind == Kind.WORD
                previous.kind == Kind.JOINED -> token.kind == Kind.WORD
                else -> false
            }
            if (joins) out.append(token.text)
            else { if (out.isNotEmpty()) out.append(' '); out.append(token.text.replaceFirstChar { it.uppercaseChar() }) }
            previous = token
        }
        return out.toString()
    }

    /** One kanji that starts no word of the table. */
    private fun single(run: String, index: Int): Token? {
        val fields = find(run, index, 1) ?: return null
        fun field(n: Int) = fields.getOrNull(n)?.takeIf { it.isNotEmpty() }
        val word = field(0); val on = field(1); val kun = field(2)
        fun beside(i: Int) = i in run.indices && (isKanji(run[i]) || run[i] == ITERATION)
        val next = run.getOrNull(index + 1)
        return when {
            beside(index - 1) || beside(index + 1) -> (on ?: kun ?: word)?.let { Token(Translit.kanaRomaji(it), Kind.JOINED) }
            // Its own ending follows (not a particle): the kun stem carries on into the kana.
            next != null && next in 'ぁ'..'ゖ' && next !in PARTICLES && kun != null -> Token(Translit.kanaRomaji(kun), Kind.STEM)
            else -> (word ?: kun ?: on)?.let { Token(Translit.kanaRomaji(it), Kind.ALONE) }
        }
    }

    companion object {
        /** Longest word in the table (tools/build_jdict.py MAX_WORD). */
        const val MAX_WORD = 8
        /** 々 repeats the kanji before it. */
        const val ITERATION = '々'
        private const val PARTICLES = "のにはをがでともへやか"

        fun isKanji(c: Char) = c in '一'..'鿿' || c in '㐀'..'䶿' || c in '豈'..'﫿'
    }
}
