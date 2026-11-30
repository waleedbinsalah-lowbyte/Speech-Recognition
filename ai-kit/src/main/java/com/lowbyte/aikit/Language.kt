package com.lowbyte.aikit

/**
 * Spoken language for transcription. [AUTO] lets Whisper detect it.
 * Any other Whisper language works through [Language.of].
 */
public class Language private constructor(public val code: String) {

    override fun equals(other: Any?): Boolean = other is Language && other.code == code
    override fun hashCode(): Int = code.hashCode()
    override fun toString(): String = code

    /** True for languages written right to left (captions need RTL layout). */
    public val isRightToLeft: Boolean get() = code in RTL_CODES

    public companion object {
        public val AUTO: Language = Language("auto")
        public val ENGLISH: Language = Language("en")
        public val URDU: Language = Language("ur")
        public val ARABIC: Language = Language("ar")
        public val HINDI: Language = Language("hi")
        public val SPANISH: Language = Language("es")

        private val RTL_CODES = setOf("ur", "ar", "fa", "he", "ps", "sd", "yi")

        /** A Whisper language code such as "fr" or "tr". */
        public fun of(code: String): Language = Language(code.lowercase())
    }
}
