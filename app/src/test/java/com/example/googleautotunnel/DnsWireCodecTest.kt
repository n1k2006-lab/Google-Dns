package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DNS wire-кодек: сборка A-запроса и разбор ответа. Пакеты ответов собираются вручную —
 * тесты не должны ходить в сеть или зависеть от реального DNS.
 */
class DnsWireCodecTest {

    private val txId = 0x1234

    private fun u16(value: Int) =
        byteArrayOf(((value ushr 8) and 0xFF).toByte(), (value and 0xFF).toByte())

    private fun u16At(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    /** QNAME из меток: длина + байты, завершающий 0x00. */
    private fun name(vararg labels: String): ByteArray {
        var result = ByteArray(0)
        for (label in labels) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            result += byteArrayOf(bytes.size.toByte()) + bytes
        }
        return result + byteArrayOf(0)
    }

    private fun header(transactionId: Int, flags: Int, questions: Int, answers: Int): ByteArray =
        u16(transactionId) + u16(flags) + u16(questions) + u16(answers) + u16(0) + u16(0)

    private fun question(domain: String): ByteArray =
        name(*domain.split('.').toTypedArray()) + u16(1) + u16(1)

    private fun aRecord(nameBytes: ByteArray, ip: String): ByteArray {
        val parts = ip.split('.').map { it.toInt().toByte() }.toByteArray()
        return nameBytes + u16(1) + u16(1) + u16(0) + u16(60) + u16(4) + parts
    }

    private fun cnameRecord(nameBytes: ByteArray, target: ByteArray): ByteArray =
        nameBytes + u16(5) + u16(1) + u16(0) + u16(60) + u16(target.size) + target

    private fun response(
        flags: Int = 0x8180,
        domain: String = "gemini.google.com",
        answerCount: Int = 1,
        answers: ByteArray
    ): ByteArray = header(txId, flags, 1, answerCount) + question(domain) + answers

    @Test
    fun encodesAQueryHeaderAndQuestion() {
        val packet = DnsWireCodec.encodeAQuery("gemini.google.com", txId)

        assertEquals(0x12, packet[0].toInt() and 0xFF)
        assertEquals(0x34, packet[1].toInt() and 0xFF)
        // Flags: стандартный запрос с RD=1.
        assertEquals(0x0100, u16At(packet, 2))
        assertEquals(1, u16At(packet, 4))
        assertEquals(0, u16At(packet, 6))
        assertEquals(0, u16At(packet, 8))
        assertEquals(0, u16At(packet, 10))

        var offset = 12
        val labels = mutableListOf<String>()
        while (true) {
            val length = packet[offset].toInt() and 0xFF
            offset++
            if (length == 0) break
            labels.add(String(packet, offset, length, Charsets.US_ASCII))
            offset += length
        }
        assertEquals(listOf("gemini", "google", "com"), labels)
        assertEquals(1, u16At(packet, offset)) // QTYPE = A
        assertEquals(1, u16At(packet, offset + 2)) // QCLASS = IN
        assertEquals("лишних байт быть не должно", offset + 4, packet.size)

        // Финальная точка не добавляет лишнюю метку.
        assertEquals(packet.size, DnsWireCodec.encodeAQuery("gemini.google.com.", txId).size)
    }

    @Test
    fun rejectsBadDomainForQuery() {
        var error: IllegalArgumentException? = null
        try {
            DnsWireCodec.encodeAQuery("   ", txId)
        } catch (e: IllegalArgumentException) {
            error = e
        }
        assertTrue("пустой домен должен падать", error != null)

        var longLabel: IllegalArgumentException? = null
        try {
            DnsWireCodec.encodeAQuery("a".repeat(64) + ".com", txId)
        } catch (e: IllegalArgumentException) {
            longLabel = e
        }
        assertTrue("метка длиннее 63 байт должна падать", longLabel != null)
    }

    @Test
    fun decodesDirectAnswer() {
        // NAME — указатель на имя вопроса (offset 12), как это делает любой DNS-сервер.
        val pointer = byteArrayOf(0xC0.toByte(), 0x0C)
        val packet = response(answers = aRecord(pointer, "142.250.1.1"))

        assertEquals("142.250.1.1", DnsWireCodec.decodeFirstIpv4Answer(packet))
        assertEquals("142.250.1.1", DnsWireCodec.decodeFirstIpv4Answer(packet, txId))
    }

    @Test
    fun decodesCnameChainWithCompressedName() {
        val pointer = byteArrayOf(0xC0.toByte(), 0x0C)
        val cname = cnameRecord(pointer, name("b", "google", "com"))
        // Вторая запись — A с тем же сжатым именем: адрес обычно приходит после CNAME.
        val answer = aRecord(byteArrayOf(0xC0.toByte(), 0x0C), "10.20.30.40")
        val packet = response(answerCount = 2, answers = cname + answer)

        assertEquals("10.20.30.40", DnsWireCodec.decodeFirstIpv4Answer(packet, txId))
    }

    @Test
    fun rejectsNonZeroRcode() {
        // NXDOMAIN (RCODE = 3): адреса нет, даже если запись в пакете нарисована.
        val packet = response(flags = 0x8183, answers = aRecord(byteArrayOf(0xC0.toByte(), 0x0C), "1.2.3.4"))
        assertNull(DnsWireCodec.decodeFirstIpv4Answer(packet, txId))

        // Это запрос, а не ответ (QR = 0).
        val query = byteArrayOf(0xC0.toByte(), 0x0C)
        val asQuery = response(flags = 0x0100, answers = aRecord(query, "1.2.3.4"))
        assertNull(DnsWireCodec.decodeFirstIpv4Answer(asQuery))
    }

    @Test
    fun rejectsWrongTransactionId() {
        val packet = response(answers = aRecord(byteArrayOf(0xC0.toByte(), 0x0C), "1.2.3.4"))
        assertEquals("1.2.3.4", DnsWireCodec.decodeFirstIpv4Answer(packet, txId))
        assertNull(DnsWireCodec.decodeFirstIpv4Answer(packet, 0x9999))
    }

    @Test
    fun truncatedPacketReturnsNull() {
        val packet = response(answers = aRecord(byteArrayOf(0xC0.toByte(), 0x0C), "1.2.3.4"))
        assertNull("пустой пакет", DnsWireCodec.decodeFirstIpv4Answer(ByteArray(0)))
        assertNull("короче заголовка", DnsWireCodec.decodeFirstIpv4Answer(ByteArray(5)))
        assertNull("обрезанное имя", DnsWireCodec.decodeFirstIpv4Answer(packet.copyOf(14)))
        assertNull("обрезанный адрес", DnsWireCodec.decodeFirstIpv4Answer(packet.copyOf(packet.size - 2)))
        // Нет A-записи вообще — тоже null, а не исключение.
        assertNull(DnsWireCodec.decodeFirstIpv4Answer(response(answers = ByteArray(0))))
    }

    @Test
    fun compressionPointerLoopReturnsNull() {
        // Имя вопроса «a.com» начинается с offset 12 и занимает 11 байт:
        // запись ответа начинается с 23, её имя ссылается на 25, а 25 — обратно на 23.
        val question = name("a", "com") + u16(1) + u16(1)
        val loopName = byteArrayOf(0xC0.toByte(), 0x19, 0xC0.toByte(), 0x17)
        val rest = u16(1) + u16(1) + u16(0) + u16(60) + u16(4) + byteArrayOf(1, 2, 3, 4)
        val packet = header(txId, 0x8180, 1, 1) + question + loopName + rest

        assertNull("петля сжатия не должна вешать парсер", DnsWireCodec.decodeFirstIpv4Answer(packet))

        // Указатель за пределы пакета — тоже null.
        val broken = header(txId, 0x8180, 1, 1) + question +
            byteArrayOf(0xC0.toByte(), 0x7F.toByte()) + rest
        assertNull(DnsWireCodec.decodeFirstIpv4Answer(broken))
    }
}
