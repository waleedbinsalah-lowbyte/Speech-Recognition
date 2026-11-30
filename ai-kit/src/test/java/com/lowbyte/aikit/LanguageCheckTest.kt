package com.lowbyte.aikit

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageCheckTest {

    private fun check(requested: Language, vararg top: Pair<Language, Float>) =
        LanguageCheck(requested, top[0].first, top[0].second, top.toList())

    @Test
    fun mismatchWhenAudioClearlyIsAnotherLanguage() {
        assertTrue(check(Language.URDU, Language.ENGLISH to 0.95f, Language.URDU to 0.01f).mismatch)
    }

    @Test
    fun noMismatchWhenUnsureOrSameOrAuto() {
        assertFalse(check(Language.URDU, Language.URDU to 0.9f).mismatch)
        assertFalse(check(Language.URDU, Language.HINDI to 0.45f, Language.URDU to 0.3f).mismatch)
        assertFalse(check(Language.URDU, Language.HINDI to 0.7f, Language.URDU to 0.25f).mismatch)
        assertFalse(check(Language.AUTO, Language.ENGLISH to 0.99f).mismatch)
    }

    @Test
    fun uncertain() {
        assertTrue(check(Language.AUTO, Language.ENGLISH to 0.3f).uncertain)
        assertFalse(check(Language.AUTO, Language.ENGLISH to 0.8f).uncertain)
    }
}
