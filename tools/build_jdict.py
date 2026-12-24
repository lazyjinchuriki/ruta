#!/usr/bin/env python3
"""Build res/raw/jdict.txt, the kanji reading table behind JapaneseDict (Japanese.kt).

    python3 tools/build_jdict.py <JMdict_e.gz> <kanjidic2.xml.gz> [res/raw/jdict.txt]

Sources (Electronic Dictionary Research and Development Group, CC BY-SA 4.0):
    http://ftp.edrdg.org/pub/Nihongo/JMdict_e.gz
    http://ftp.edrdg.org/pub/Nihongo/kanjidic2.xml.gz

Output: UTF-8 lines sorted by key in UTF-16 code-unit order (what Kotlin's String order is).
    <word>\\t<reading>                 a written form with kanji, 2..MAX_WORD characters (JMdict)
    <kanji>\\t<word>\\t<on>\\t<kun>      one kanji: its reading as a word (JMdict), its first on reading
                                      and its first kun reading's stem (KANJIDIC2); any may be empty
Readings are kana. Only the first, most common reading of each written form is kept.
"""
import gzip
import re
import sys
from pathlib import Path

MAX_WORD = 8
COMMON = ("news1", "ichi1", "spec1", "gai1")


def is_kanji(ch):
    return "一" <= ch <= "鿿" or "㐀" <= ch <= "䶿" or "豈" <= ch <= "﫿" or ch == "々"


def is_kana(ch):
    return "ぁ" <= ch <= "ゖ" or "ァ" <= ch <= "ヺ" or ch == "ー"


def jmdict(path):
    """{written form: (score, reading)}: best-scored entry wins, the first one on a tie."""
    best = {}
    text = gzip.open(path, "rt", encoding="utf-8").read()
    for entry in re.findall(r"<entry>(.*?)</entry>", text, re.S):
        readings = []
        for r_ele in re.findall(r"<r_ele>(.*?)</r_ele>", entry, re.S):
            if "<re_nokanji/>" in r_ele:
                continue
            reb = re.search(r"<reb>(.*?)</reb>", r_ele).group(1)
            readings.append((reb, re.findall(r"<re_restr>(.*?)</re_restr>", r_ele)))
        for k_ele in re.findall(r"<k_ele>(.*?)</k_ele>", entry, re.S):
            keb = re.search(r"<keb>(.*?)</keb>", k_ele).group(1)
            if not (1 <= len(keb) <= MAX_WORD) or not any(is_kanji(c) for c in keb):
                continue
            if not all(is_kanji(c) or is_kana(c) for c in keb):
                continue
            if "<ke_inf>&sK;</ke_inf>" in k_ele or "<ke_inf>&iK;</ke_inf>" in k_ele:   # search-only / irregular forms
                continue
            reading = next((reb for reb, restr in readings if not restr or keb in restr), None)
            if reading is None:
                continue
            pri = re.findall(r"<ke_pri>(.*?)</ke_pri>", k_ele)
            score = 2 if any(p in COMMON for p in pri) else 1 if pri else 0
            if keb not in best or score > best[keb][0]:
                best[keb] = (score, reading)
    return best


def kanjidic(path):
    """{kanji: (on, kun stem)}."""
    out = {}
    text = gzip.open(path, "rt", encoding="utf-8").read()
    for character in re.findall(r"<character>(.*?)</character>", text, re.S):
        literal = re.search(r"<literal>(.*?)</literal>", character).group(1)
        if len(literal) != 1 or not is_kanji(literal):
            continue
        on = re.findall(r'<reading r_type="ja_on">(.*?)</reading>', character)
        kun = [k for k in re.findall(r'<reading r_type="ja_kun">(.*?)</reading>', character)
               if not k.startswith("-") and not k.endswith("-")]
        on_reading = on[0].replace("-", "") if on else ""
        kun_stem = kun[0].split(".")[0] if kun else ""
        if on_reading or kun_stem:
            out[literal] = (on_reading, kun_stem)
    return out


def main(argv):
    if len(argv) < 3:
        sys.exit(__doc__)
    words = jmdict(argv[1])
    kanji = kanjidic(argv[2])
    target = Path(argv[3] if len(argv) > 3 else Path(__file__).resolve().parent.parent / "res/raw/jdict.txt")
    lines = {}
    for keb, (_, reading) in words.items():
        if len(keb) > 1:
            lines[keb] = f"{keb}\t{reading}"
    for literal in set(kanji) | {k for k in words if len(k) == 1}:
        on, kun = kanji.get(literal, ("", ""))
        word = words.get(literal, (0, ""))[1]
        lines[literal] = f"{literal}\t{word}\t{on}\t{kun}"
    ordered = [lines[key] for key in sorted(lines, key=lambda k: k.encode("utf-16-be"))]
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(("\n".join(ordered) + "\n").encode("utf-8"))
    print(f"{target}: {len(ordered)} lines ({sum(1 for k in lines if len(k) > 1)} words, "
          f"{sum(1 for k in lines if len(k) == 1)} kanji), {target.stat().st_size / 1048576:.1f} MB")


if __name__ == "__main__":
    main(sys.argv)
