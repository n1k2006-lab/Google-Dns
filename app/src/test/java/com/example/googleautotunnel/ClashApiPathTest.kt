package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Имя узла в пути Clash API: пробел должен быть %20, а не '+'. */
class ClashApiPathTest {

    @Test
    fun plainTagStaysAsIs() {
        assertEquals("DE-0", ClashApiPath.encodeSegment("DE-0"))
    }

    @Test
    fun spaceBecomesPercent20NotPlus() {
        val encoded = ClashApiPath.encodeSegment("DE 01")
        assertEquals("DE%2001", encoded)
        assertFalse(encoded.contains("+"))
    }

    @Test
    fun slashQueryAndHashAreEscaped() {
        assertEquals("a%2Fb%3Fc%23d", ClashApiPath.encodeSegment("a/b?c#d"))
    }

    @Test
    fun nonAsciiIsPercentEncodedUtf8() {
        val encoded = ClashApiPath.encodeSegment("🇩🇪 Germany")
        assertFalse(encoded.contains(" "))
        assertTrue(encoded.startsWith("%F0%9F%87%A9%F0%9F%87%AA%20"))
        assertTrue(encoded.endsWith("Germany"))
    }
}
