package com.medram.aurelserver.services

import java.text.Collator
import java.util.Locale

/**
 * The languages offered for Jellyfin's metadata, audio and subtitles. Jellyfin names languages by their
 * ISO 639-2/B code ("fre", "ger", "chi"), the code its users' preferences and subtitle streams use, so that is
 * the stored form; the two-letter code names a subtitle file ("Movie.ar.srt") and the metadata language.
 */
object MediaLanguages {
    /** One language: [code] is ISO 639-2/B, [tag] the BCP 47 tag used for its name and Jellyfin's metadata. */
    class Lang(val code: String, val tag: String) {
        fun name(ui: Locale): String {
            val n = Locale.forLanguageTag(tag).getDisplayName(ui)
            return if (n.isEmpty() || n.equals(tag, true)) code else n.substring(0, 1).uppercase(ui) + n.substring(1)
        }
    }

    private val ALL = listOf(
        "afr" to "af", "alb" to "sq", "amh" to "am", "ara" to "ar", "arm" to "hy", "aze" to "az", "baq" to "eu",
        "bel" to "be", "ben" to "bn", "bos" to "bs", "bul" to "bg", "bur" to "my", "cat" to "ca", "chi" to "zh",
        "cze" to "cs", "dan" to "da", "dut" to "nl", "eng" to "en", "est" to "et", "fil" to "fil", "fin" to "fi",
        "fre" to "fr", "geo" to "ka", "ger" to "de", "gle" to "ga", "glg" to "gl", "gre" to "el", "guj" to "gu",
        "heb" to "he", "hin" to "hi", "hrv" to "hr", "hun" to "hu", "ice" to "is", "ind" to "id", "ita" to "it",
        "jpn" to "ja", "kan" to "kn", "kaz" to "kk", "khm" to "km", "kor" to "ko", "kur" to "ku", "lao" to "lo",
        "lav" to "lv", "lit" to "lt", "mac" to "mk", "mal" to "ml", "mar" to "mr", "may" to "ms", "mlt" to "mt",
        "mon" to "mn", "nep" to "ne", "nor" to "no", "pan" to "pa", "per" to "fa", "pol" to "pl", "por" to "pt",
        "pus" to "ps", "rum" to "ro", "rus" to "ru", "sin" to "si", "slo" to "sk", "slv" to "sl", "som" to "so",
        "spa" to "es", "srp" to "sr", "swa" to "sw", "swe" to "sv", "tam" to "ta", "tel" to "te", "tgl" to "tl",
        "tha" to "th", "tur" to "tr", "ukr" to "uk", "urd" to "ur", "uzb" to "uz", "vie" to "vi", "wel" to "cy",
    ).map { Lang(it.first, it.second) }

    /** Metadata has two regional forms TMDB keeps apart; they share the subtitle code of their language. */
    private val METADATA_EXTRA = listOf(Lang("por", "pt-BR"), Lang("chi", "zh-TW"))

    /** ISO 639-2/T and other spellings Jellyfin or a file may carry, to the B code. */
    private val ALIASES = mapOf(
        "sqi" to "alb", "hye" to "arm", "eus" to "baq", "mya" to "bur", "zho" to "chi", "ces" to "cze",
        "nld" to "dut", "fra" to "fre", "kat" to "geo", "deu" to "ger", "ell" to "gre", "isl" to "ice",
        "mkd" to "mac", "msa" to "may", "fas" to "per", "ron" to "rum", "slk" to "slo", "cym" to "wel",
        "nob" to "nor", "nno" to "nor", "iw" to "heb", "in" to "ind", "pob" to "por", "zht" to "chi", "zhs" to "chi",
    )

    private val BY_CODE: Map<String, Lang> = ALL.associateBy { it.code }

    /** The B code of any spelling ("fr", "fra", "fre", "pt-BR"), or null when it is not offered. */
    @JvmStatic
    fun normalize(any: String?): String? {
        val s = any?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        BY_CODE[s]?.let { return it.code }
        ALIASES[s]?.let { return it }
        val base = s.substringBefore('-').substringBefore('_')
        BY_CODE[base]?.let { return it.code }
        ALIASES[base]?.let { return it }
        return ALL.firstOrNull { it.tag == base }?.code
    }

    @JvmStatic
    fun byCode(code: String?): Lang? = normalize(code)?.let { BY_CODE[it] }

    /** Two-letter code for a subtitle file name, or the B code when the language has none. */
    @JvmStatic
    fun fileCode(code: String): String = BY_CODE[code]?.tag?.takeIf { it.length == 2 } ?: code

    /** Every subtitle / audio language, sorted by its full name in [ui]. */
    @JvmStatic
    fun sorted(ui: Locale): List<Lang> = sort(ALL, ui)

    /** Every metadata language (with the Brazilian Portuguese and Traditional Chinese forms), sorted by name. */
    @JvmStatic
    fun sortedForMetadata(ui: Locale): List<Lang> = sort(ALL + METADATA_EXTRA, ui)

    /** The metadata entry for a Jellyfin PreferredMetadataLanguage value ("ar", "pt-BR"). */
    @JvmStatic
    fun metadataByTag(tag: String?): Lang? {
        val t = tag?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return (METADATA_EXTRA + ALL).firstOrNull { it.tag.equals(t, true) } ?: byCode(t)
    }

    private fun sort(list: List<Lang>, ui: Locale): List<Lang> {
        val coll = Collator.getInstance(ui).apply { strength = Collator.PRIMARY }
        return list.map { it to it.name(ui) }.sortedWith { a, b -> coll.compare(a.second, b.second) }.map { it.first }
    }

    /** "a,b,c" of known codes, without repeats, in order. */
    @JvmStatic
    fun parseList(csv: String?): List<String> =
        (csv ?: "").split(',').mapNotNull { normalize(it) }.distinct()
}
