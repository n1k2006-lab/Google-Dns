package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Стабильный ID узла: хэш от «отпечатка» сервера вместо позиционного номера.
 *
 * Именно на этом держится обещание, что кэш проверок и избранное переживают
 * обновление подписки: пока сервер есть в списке, его тег не меняется.
 */
class NodeIdTest {

    @Test
    fun idIsEightLowercaseHexChars() {
        val id = NodeId.fromKey("vless://test")
        assertEquals(8, id.length)
        assertTrue("ID должен быть hex: $id", id.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun idMatchesKnownSha256Vector() {
        // SHA-256("abc") = ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad
        assertEquals("ba7816bf", NodeId.fromKey("abc"))
    }

    @Test
    fun idIsDeterministicAndIndependentOfCallOrder() {
        val key = "uuid|de.example.com:443|tcp|de.example.com|/|||de.example.com|tls|"
        assertEquals(NodeId.fromKey(key), NodeId.fromKey(key))
        assertNotEquals(NodeId.fromKey(key), NodeId.fromKey("$key#other"))
    }

    @Test
    fun tagUsesCountryCode() {
        assertEquals("DE-${NodeId.fromKey("key")}", NodeId.tag("DE", "key"))
        assertEquals("US-${NodeId.fromKey("key")}", NodeId.tag("us", "key"))
    }

    @Test
    fun tagFallsBackToEuForUnknownCountry() {
        assertEquals("EU-${NodeId.fromKey("key")}", NodeId.tag(null, "key"))
        assertEquals("EU-${NodeId.fromKey("key")}", NodeId.tag("", "key"))
        // Двухбуквенный мусор вместо кода страны тоже становится EU.
        assertEquals("EU-${NodeId.fromKey("key")}", NodeId.tag("Германия", "key"))
    }

    @Test
    fun codeOfTagReadsStableTag() {
        val tag = NodeId.tag("DE", "key")
        assertEquals("DE", GeminiRegions.codeOfTag(tag))
        assertEquals("EU", GeminiRegions.codeOfTag(NodeId.tag(null, "key")))
    }
}
