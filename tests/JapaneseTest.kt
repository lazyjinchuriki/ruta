package dev.codesurgen.ruta

import java.io.File

// Kanji readings (JapaneseDict) on a small table in the format of res/raw/jdict.txt, then on the real one.

private fun eq(actual: Any?, expected: Any?, what: String) = check(actual == expected) { "$what: got '$actual', want '$expected'" }

/** Sorted by key in UTF-16 order, as tools/build_jdict.py writes it. */
private val SAMPLE = listOf(
    "世\tよ\tセイ\tよ", "前\tまえ\tゼン\tまえ", "前世\tぜんせ", "前々\tまえまえ", "名\tな\tメイ\tな", "君\tきみ\tクン\tきみ",
    "夜\tよる\tヤ\tよ", "東京\tとうきょう", "東京大学\tとうきょうだいがく", "行\tぎょう\tコウ\tい", "駆\t\tク\tか", "駆ける\tかける",
    "花火\tはなび", "鬱\t\tウツ\t"
).sortedWith(Comparator { a, b -> a.substringBefore('\t').compareTo(b.substringBefore('\t')) }).joinToString("\n", postfix = "\n")

fun main() {
    val dict = JapaneseDict(SAMPLE)
    eq(dict.size, 14, "lines")
    eq(dict.romanize("夜に駆ける"), "Yoru Ni Kakeru", "word, particle, word with its ending")
    eq(dict.romanize("東京大学"), "Toukyoudaigaku", "longest word wins")
    eq(dict.romanize("東京花火"), "Toukyou Hanabi", "two words")
    eq(dict.romanize("前前前世"), "Zenzenzense", "kanji beside kanji: on readings, joined to the word")
    eq(dict.romanize("前々"), "Maemae", "iteration mark inside a word")
    eq(dict.romanize("君の名は"), "Kimi No Na Wa", "kanji alone: word reading; particle wa")
    eq(dict.romanize("行った"), "Itta", "kun stem carries into its ending")
    eq(dict.romanize("駆けた"), "Kaketa", "no word reading: kun stem")
    eq(dict.romanize("アイドル"), "Aidoru", "kana only")
    eq(dict.romanize("は"), "Ha", "a lone kana is no particle")
    eq(dict.romanize("鬱"), "Utsu", "on reading when nothing else")
    eq(dict.romanize("龍"), "", "not in the table: nothing")
    eq(dict.romanize("夜龍"), "Ya", "unknown kanji dropped, neighbour still read")

    Translit.japanese = dict
    try {
        eq(Translit.toLatin("夜に駆ける - YOASOBI"), "Yoru Ni Kakeru - YOASOBI", "through Translit")
        eq(Translit.toLatin("YOASOBI夜"), "YOASOBI Yoru", "spaced from Latin text")
        eq(Translit.toLatin("東京 2020"), "Toukyou 2020", "digits kept")
        eq(IcbtText.sanitize("前前前世", ""), "Zenzenzense", "display text")
        eq(MusicMeta.of("前前前世 (Official Video)", "RADWIMPS", null, tidy = true, wrap = true), MusicMeta("Zenzenzense", "RADWIMPS"), "song")
    } finally {
        Translit.japanese = null
    }
    eq(IcbtText.sanitize("夜に駆ける", ""), "NiKeru", "without the table kanji is dropped, never '?'")

    // The shipped table, when the test runs from the project folder.
    val table = File("res/raw/jdict.txt")
    if (table.isFile) {
        val real = JapaneseDict(table.readText(Charsets.UTF_8))
        check(real.size > 100_000) { "shipped table has ${real.size} lines" }
        eq(real.romanize("夜に駆ける"), "Yoru Ni Kakeru", "shipped: yoru ni kakeru")
        eq(real.romanize("残酷な天使のテーゼ"), "Zankoku Na Tenshi Noteze", "shipped: mixed kana")
        eq(real.romanize("花火"), "Hanabi", "shipped: hanabi")
        eq(real.romanize("群青"), "Gunjou", "shipped: gunjou")
        println("JapaneseTest: shipped table checked (${real.size} lines)")
    } else {
        println("JapaneseTest: res/raw/jdict.txt not found from here, shipped table not checked")
    }
    println("JapaneseTest: all checks passed")
}
