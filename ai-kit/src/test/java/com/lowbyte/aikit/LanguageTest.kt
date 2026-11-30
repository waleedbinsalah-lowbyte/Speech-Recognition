package com.lowbyte.aikit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageTest {

    @Test
    fun hasEveryWhisperLanguageOnce() {
        assertEquals(100, Language.all.size)
        assertEquals(100, Language.all.map { it.code }.toSet().size)
        assertFalse(Language.AUTO in Language.all)
    }

    @Test
    fun namesAndLookup() {
        assertEquals("Urdu", Language.URDU.englishName)
        assertEquals("Haitian Creole", Language.of("ht").englishName)
        assertSame(Language.URDU, Language.of("UR"))
        assertSame(Language.AUTO, Language.of("auto"))
        assertEquals("Cantonese", Language.of("yue").englishName)
    }

    @Test
    fun nativeNames() {
        assertEquals("اردو", Language.URDU.nativeName)
        assertEquals("Español", Language.SPANISH.nativeName)
        assertEquals("Auto-detect", Language.AUTO.nativeName)
        Language.all.forEach { assertTrue(it.code, it.nativeName.isNotBlank()) }
    }

    @Test
    fun search() {
        assertTrue(Language.URDU.matches("urd"))
        assertTrue(Language.URDU.matches("اردو"))
        assertTrue(Language.URDU.matches("UR"))
        assertFalse(Language.URDU.matches("eng"))
        val hits = Language.all.filter { it.matches("ar") }.map { it.code }
        assertTrue("ar" in hits)
    }

    @Test
    fun sortedListIsSorted() {
        val names = Language.allSortedByName.map { it.englishName }
        assertEquals(names.sorted(), names)
        assertEquals("Afrikaans", names.first())
    }
}
