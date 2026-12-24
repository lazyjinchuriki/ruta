package dev.codesurgen.ruta

import java.text.Normalizer

/**
 * Non-Latin text → ASCII letters for the cluster's text fields, which carry US-ASCII only
 * ([IcbtText] would send every other letter as '?'). Built in, host-tested:
 *  - Japanese kana → Hepburn romaji without macrons ("よるにかける" → "Yorunikakeru", "ラーメン" →
 *    "Ramen"). Kana runs have no word breaks, so a run becomes one capitalised word.
 *  - Devanagari (Hindi, Marathi, …) → the plain spelling song titles use ("तेरा" → "Tera", "दिल" → "Dil"): no diacritics, with the usual dropping of the unwritten final/medial "a".
 *  - Kanji through [japanese] once the platform has loaded its table ("夜に駆ける" → "Yoru Ni
 *    Kakeru"); every kanji is read as Japanese. Without the table kanji is left alone, and
 *    [IcbtText] drops it.
 * Everything else non-ASCII (Tamil, Bengali, Cyrillic, Hangul, …) goes to [fallback] when the
 * platform sets one (Android: ICU "Any-Latin; Latin-ASCII", see Platform.kt).
 * Pure Kotlin. ASCII-only input is returned unchanged.
 */
object Translit {
    /** Platform transliterator for scripts not built in; null on the host (those letters stay as they are). */
    @Volatile var fallback: ((String) -> String)? = null
    /** Kanji readings ([JapaneseDict]); null until the platform has loaded the table (kanji then stays as it is). */
    @Volatile var japanese: JapaneseDict? = null

    fun toLatin(text: String): String {
        if (text.all { it.code < 0x80 }) return text
        // NFKC: half-width katakana and full-width Latin become their normal forms.
        val input = Normalizer.normalize(text, Normalizer.Form.NFKC)
        val dictionary = japanese
        val out = StringBuilder(input.length + 8)
        var i = 0
        while (i < input.length) {
            val c = input[i]
            val end: Int
            when {
                dictionary != null && isJapanese(c) -> {
                    end = runEnd(input, i, ::isJapanese)
                    // A word after Latin text or another script starts apart from it ("YOASOBI夜" → "YOASOBI Yoru").
                    if (out.isNotEmpty() && out.last().isLetterOrDigit()) out.append(' ')
                    out.append(dictionary.romanize(input.substring(i, end)))
                    if (end < input.length && input[end].isLetterOrDigit()) out.append(' ')
                }
                isKana(c) -> { end = runEnd(input, i, ::isKana); out.append(kanaRomaji(input.substring(i, end)).replaceFirstChar { it.uppercaseChar() }) }
                isDevanagari(c) -> { end = runEnd(input, i, ::isDevanagari); out.append(devanagari(input.substring(i, end))) }
                isOther(input, i) -> {
                    end = otherEnd(input, i)
                    val run = input.substring(i, end)
                    out.append(fallback?.let { runCatching { it(run) }.getOrNull() } ?: run)
                }
                else -> { end = i + 1; out.append(c) }
            }
            i = end
        }
        return out.toString()
    }

    private inline fun runEnd(text: String, from: Int, inRun: (Char) -> Boolean): Int {
        var end = from
        while (end < text.length && inRun(text[end])) end++
        return end
    }

    // ------------------------------------------------------------------ other scripts

    private fun isHan(cp: Int) = Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN

    /** A non-ASCII letter that is neither kana, Devanagari nor kanji. */
    private fun isOther(text: String, index: Int): Boolean {
        val cp = text.codePointAt(index)
        if (cp < 0x80 || isKana(text[index]) || isDevanagari(text[index])) return false
        if (!Character.isLetter(cp) && Character.getType(cp) != Character.NON_SPACING_MARK.toInt() &&
            Character.getType(cp) != Character.COMBINING_SPACING_MARK.toInt()) return false
        return !isHan(cp)
    }

    private fun otherEnd(text: String, from: Int): Int {
        var end = from
        while (end < text.length && isOther(text, end)) end += Character.charCount(text.codePointAt(end))
        return end
    }

    private fun isJapanese(c: Char) = isKana(c) || JapaneseDict.isKanji(c) || c == JapaneseDict.ITERATION

    // ------------------------------------------------------------------ kana

    private const val SOKUON = 'っ'
    private const val LONG_MARK = 'ー'

    private fun isKana(c: Char) = c in 'ぁ'..'ゖ' || c in 'ァ'..'ヺ' || c == LONG_MARK

    private val KANA: Map<Char, String> = run {
        val table = "あa いi うu えe おo かka きki くku けke こko さsa しshi すsu せse そso たta ちchi つtsu てte とto " +
            "なna にni ぬnu ねne のno はha ひhi ふfu へhe ほho まma みmi むmu めme もmo やya ゆyu よyo " +
            "らra りri るru れre ろro わwa ゐi ゑe をo んn がga ぎgi ぐgu げge ごgo ざza じji ずzu ぜze ぞzo " +
            "だda ぢji づzu でde どdo ばba びbi ぶbu べbe ぼbo ぱpa ぴpi ぷpu ぺpe ぽpo ゔvu ゎwa ゕka ゖke"
        table.split(' ').associate { it[0] to it.substring(1) }
    }
    private val SMALL_VOWELS = mapOf('ぁ' to 'a', 'ぃ' to 'i', 'ぅ' to 'u', 'ぇ' to 'e', 'ぉ' to 'o')
    private val SMALL_Y = mapOf('ゃ' to 'a', 'ゅ' to 'u', 'ょ' to 'o')

    /** Katakana → hiragana (same table); the long mark and anything else stays. */
    private fun hiragana(c: Char): Char = when (c) {
        in 'ァ'..'ヶ' -> c - 0x60
        'ヷ' -> 'わ'; 'ヸ' -> 'ゐ'; 'ヹ' -> 'ゑ'; 'ヺ' -> 'を'
        else -> c
    }

    /** Hepburn romaji of a kana run, lower case, no macrons. */
    fun kanaRomaji(run: String): String {
        val out = StringBuilder(run.length * 2)
        var double = false
        for (raw in run) {
            val c = hiragana(raw)
            val smallVowel = SMALL_VOWELS[c]
            val smallY = SMALL_Y[c]
            val piece: String = when {
                c == SOKUON -> { double = true; continue }
                c == LONG_MARK -> continue
                // ファ → fa, ティ → ti, シェ → she, ウィ → wi: the small vowel replaces the last one.
                smallVowel != null && out.isNotEmpty() && out.last() in "aiueo" -> {
                    if (out.length == 1 || out[out.length - 2] in "aiueo") {
                        if (out.last() == 'u') { out.setLength(out.length - 1); "w$smallVowel" } else smallVowel.toString()
                    } else { out.setLength(out.length - 1); smallVowel.toString() }
                }
                smallVowel != null -> smallVowel.toString()
                // きゃ → kya, しゃ → sha, ちゅ → chu, じょ → jo.
                smallY != null && out.endsWith("i") && out.length >= 2 && out[out.length - 2] !in "aiueo" -> {
                    out.setLength(out.length - 1)
                    if (out.endsWith("sh") || out.endsWith("ch") || out.endsWith("j")) smallY.toString() else "y$smallY"
                }
                smallY != null -> "y$smallY"
                else -> KANA[c] ?: continue
            }
            if (double) {
                double = false
                if (piece[0] !in "aiueo") out.append(if (piece.startsWith("ch")) 't' else piece[0])
            }
            out.append(piece)
        }
        return out.toString()
    }

    // ------------------------------------------------------------------ Devanagari

    private fun isDevanagari(c: Char) = c in 'ऀ'..'ॿ'

    private const val VIRAMA = '्'
    private const val NUKTA = '़'

    private val CONSONANTS: Map<Char, String> = run {
        val table = "कk खkh गg घgh ङn चch छchh जj झjh ञn टt ठth डd ढdh णn तt थth दd धdh नn पp फph बb भbh मm " +
            "यy रr लl वv शsh षsh सs हh ळl"
        table.split(' ').associate { it[0] to it.substring(1) }
    }
    /** Base consonant + nukta (NFKC splits the precomposed forms). */
    private val NUKTA_FORMS = mapOf('क' to "q", 'ख' to "kh", 'ग' to "g", 'ज' to "z", 'ड' to "r", 'ढ' to "rh", 'फ' to "f")
    private const val SOFT = "यरलवण"
    private val VOWELS = mapOf(
        'अ' to "a", 'आ' to "a", 'इ' to "i", 'ई' to "i", 'उ' to "u", 'ऊ' to "u", 'ऋ' to "ri", 'ए' to "e", 'ऐ' to "ai",
        'ओ' to "o", 'औ' to "au", 'ऍ' to "e", 'ऑ' to "o", 'ऎ' to "e", 'ऒ' to "o"
    )
    private val MATRAS = mapOf(
        'ा' to "a", 'ि' to "i", 'ी' to "i", 'ु' to "u", 'ू' to "u", 'ृ' to "ri", 'े' to "e", 'ै' to "ai", 'ो' to "o",
        'ौ' to "au", 'ॅ' to "e", 'ॉ' to "o", 'ॆ' to "e", 'ॊ' to "o"
    )

    /**
     * One written syllable: [consonant] ("" for a vowel letter), its [vowel] ("" after a virama),
     * [inherent] when the vowel is the unwritten "a", [tail] for anusvara / visarga, [soft] for
     * y, r, l, v and retroflex n, and [joined]
     * when a virama ties it to the syllable before (a conjunct such as "tr" in मित्र).
     */
    private class Syllable(var consonant: String, var vowel: String, var inherent: Boolean, var tail: String = "", val joined: Boolean = false, val soft: Boolean = false)

    private fun devanagari(run: String): String {
        val out = StringBuilder(run.length * 2)
        val word = ArrayList<Syllable>()
        fun flush() {
            if (word.isEmpty()) return
            dropSchwas(word)
            val text = StringBuilder()
            for (s in word) text.append(s.consonant).append(s.vowel).append(s.tail)
            out.append(text.toString().replaceFirstChar { it.uppercaseChar() })
            word.clear()
        }
        var afterVirama = false
        for ((index, c) in run.withIndex()) {
            val consonant = CONSONANTS[c]
            val last = word.lastOrNull()
            when {
                consonant != null -> { word.add(Syllable(consonant, "a", true, joined = afterVirama, soft = c in SOFT)); afterVirama = false }
                c == NUKTA -> if (last != null && last.inherent) NUKTA_FORMS[run[index - 1]]?.let { last.consonant = it }
                c == VIRAMA -> if (last != null && last.inherent) { last.vowel = ""; last.inherent = false; afterVirama = true }
                c in MATRAS -> if (last != null) { last.vowel = MATRAS.getValue(c); last.inherent = false }
                c in VOWELS -> { word.add(Syllable("", VOWELS.getValue(c), false)); afterVirama = false }
                c == 'ं' || c == 'ँ' -> if (last != null) last.tail += "n"
                c == 'ः' -> if (last != null) last.tail += "h"
                c in '०'..'९' -> { flush(); out.append('0' + (c - '०')) }
                c == 'ॐ' -> { flush(); out.append("Om") }
                else -> { flush(); if (c == '।' || c == '॥') out.append(' '); afterVirama = false }
            }
        }
        flush()
        return out.toString()
    }

    /**
     * Hindi leaves the inherent "a" unspoken at the end of a word (दिल → dil, but not after a
     * conjunct: मित्र → mitra) and between two sounded syllables (करना → karna, सपना → sapna).
     * The final one goes first, then left to right, so कमल → kamal and दिलवाले → dilvale. A
     * heuristic: a few words keep an "a" this drops (केसरिया → kesriya).
     */
    private fun dropSchwas(word: List<Syllable>) {
        fun sounded(s: Syllable) = s.vowel.isNotEmpty()
        if (word.count(::sounded) < 2) return
        fun droppable(s: Syllable) = s.inherent && s.tail.isEmpty() && !s.joined
        fun drop(s: Syllable) { s.vowel = ""; s.inherent = false }
        val lastIndex = word.lastIndex
        // After a conjunct the final "a" stays only on a soft consonant (mitra, satya, krishna; but ishq, dost).
        val last = word[lastIndex]
        if (last.inherent && last.tail.isEmpty() && !(last.joined && last.soft)) drop(last)
        for (i in 1 until lastIndex) {
            val s = word[i]; val next = word[i + 1]
            if (droppable(s) && sounded(word[i - 1]) && next.consonant.isNotEmpty() && sounded(next) && !next.joined) drop(s)
        }
    }
}
