package com.lowbyte.aikit

import java.util.Locale

/**
 * Spoken language for transcription. [AUTO] lets Whisper detect it.
 *
 * [all] lists every language Whisper supports (100, in Whisper's order), each with its
 * [englishName] and its [nativeName] for showing in a language picker.
 */
public class Language private constructor(
    /** Whisper language code, for example "en", "ur" or "yue". "auto" for [AUTO]. */
    public val code: String,
    /** Name in English, for example "Urdu". */
    public val englishName: String,
) {

    override fun equals(other: Any?): Boolean = other is Language && other.code == code
    override fun hashCode(): Int = code.hashCode()
    override fun toString(): String = code

    /** True for languages written right to left (captions need RTL layout). */
    public val isRightToLeft: Boolean get() = code in RTL_CODES

    /**
     * Name in the language itself, for example "اردو" for Urdu, from the phone's locale data.
     * Falls back to [englishName] when the phone does not know it.
     */
    public val nativeName: String by lazy {
        if (code == "auto") return@lazy englishName
        val locale = Locale.forLanguageTag(LOCALE_TAGS[code] ?: code)
        val name = locale.getDisplayLanguage(locale)
        if (name.isBlank() || name.equals(locale.language, ignoreCase = true)) englishName
        else name.replaceFirstChar { it.titlecase(locale) }
    }

    /** True if [query] is the code or is found in the English or native name (ignores case). */
    public fun matches(query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        return code.equals(q, ignoreCase = true) ||
            englishName.contains(q, ignoreCase = true) ||
            nativeName.contains(q, ignoreCase = true)
    }

    public companion object {
        private val NAMES: List<Pair<String, String>> = listOf(
            "en" to "English",
            "zh" to "Chinese",
            "de" to "German",
            "es" to "Spanish",
            "ru" to "Russian",
            "ko" to "Korean",
            "fr" to "French",
            "ja" to "Japanese",
            "pt" to "Portuguese",
            "tr" to "Turkish",
            "pl" to "Polish",
            "ca" to "Catalan",
            "nl" to "Dutch",
            "ar" to "Arabic",
            "sv" to "Swedish",
            "it" to "Italian",
            "id" to "Indonesian",
            "hi" to "Hindi",
            "fi" to "Finnish",
            "vi" to "Vietnamese",
            "he" to "Hebrew",
            "uk" to "Ukrainian",
            "el" to "Greek",
            "ms" to "Malay",
            "cs" to "Czech",
            "ro" to "Romanian",
            "da" to "Danish",
            "hu" to "Hungarian",
            "ta" to "Tamil",
            "no" to "Norwegian",
            "th" to "Thai",
            "ur" to "Urdu",
            "hr" to "Croatian",
            "bg" to "Bulgarian",
            "lt" to "Lithuanian",
            "la" to "Latin",
            "mi" to "Maori",
            "ml" to "Malayalam",
            "cy" to "Welsh",
            "sk" to "Slovak",
            "te" to "Telugu",
            "fa" to "Persian",
            "lv" to "Latvian",
            "bn" to "Bengali",
            "sr" to "Serbian",
            "az" to "Azerbaijani",
            "sl" to "Slovenian",
            "kn" to "Kannada",
            "et" to "Estonian",
            "mk" to "Macedonian",
            "br" to "Breton",
            "eu" to "Basque",
            "is" to "Icelandic",
            "hy" to "Armenian",
            "ne" to "Nepali",
            "mn" to "Mongolian",
            "bs" to "Bosnian",
            "kk" to "Kazakh",
            "sq" to "Albanian",
            "sw" to "Swahili",
            "gl" to "Galician",
            "mr" to "Marathi",
            "pa" to "Punjabi",
            "si" to "Sinhala",
            "km" to "Khmer",
            "sn" to "Shona",
            "yo" to "Yoruba",
            "so" to "Somali",
            "af" to "Afrikaans",
            "oc" to "Occitan",
            "ka" to "Georgian",
            "be" to "Belarusian",
            "tg" to "Tajik",
            "sd" to "Sindhi",
            "gu" to "Gujarati",
            "am" to "Amharic",
            "yi" to "Yiddish",
            "lo" to "Lao",
            "uz" to "Uzbek",
            "fo" to "Faroese",
            "ht" to "Haitian Creole",
            "ps" to "Pashto",
            "tk" to "Turkmen",
            "nn" to "Nynorsk",
            "mt" to "Maltese",
            "sa" to "Sanskrit",
            "lb" to "Luxembourgish",
            "my" to "Myanmar",
            "bo" to "Tibetan",
            "tl" to "Tagalog",
            "mg" to "Malagasy",
            "as" to "Assamese",
            "tt" to "Tatar",
            "haw" to "Hawaiian",
            "ln" to "Lingala",
            "ha" to "Hausa",
            "ba" to "Bashkir",
            "jw" to "Javanese",
            "su" to "Sundanese",
            "yue" to "Cantonese",
        )

        private val BY_CODE: Map<String, Language> = NAMES.associate { (code, name) -> code to Language(code, name) }

        /** Let Whisper detect the language. */
        public val AUTO: Language = Language("auto", "Auto-detect")

        /** Every language Whisper supports, in Whisper's order (most training data first). */
        public val all: List<Language> = NAMES.map { BY_CODE.getValue(it.first) }

        /** [all] sorted by English name. Handy for a picker. */
        public val allSortedByName: List<Language> = all.sortedBy { it.englishName }

        public val ENGLISH: Language = BY_CODE.getValue("en")
        public val URDU: Language = BY_CODE.getValue("ur")
        public val ARABIC: Language = BY_CODE.getValue("ar")
        public val HINDI: Language = BY_CODE.getValue("hi")
        public val SPANISH: Language = BY_CODE.getValue("es")

        private val RTL_CODES = setOf("ur", "ar", "fa", "he", "ps", "sd", "yi")

        /** Whisper codes that differ from the standard locale tag. */
        private val LOCALE_TAGS = mapOf("jw" to "jv", "no" to "nb")

        /** A Whisper language code such as "fr" or "tr". Unknown codes are kept as they are. */
        public fun of(code: String): Language {
            val c = code.lowercase()
            return if (c == "auto") AUTO else BY_CODE[c] ?: Language(c, c)
        }
    }
}
