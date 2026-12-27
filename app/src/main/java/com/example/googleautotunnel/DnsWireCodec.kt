package com.example.googleautotunnel

import java.io.ByteArrayOutputStream

/**
 * Минимальный RFC 1035 кодек для проверки Smart DNS: собрать A-запрос и вытащить
 * IPv4-адрес из ответа.
 *
 * Полноценный DNS-клиент здесь не нужен: чтобы понять, что сервер отвечает честно,
 * достаточно спросить `gemini.google.com` типа A и прочитать первый адрес. Поэтому
 * кодек сознательно узкий (одна запись, без EDNS/OPT), но устойчивый к мусору в
 * ответе: любой обрезанный/битый пакет даёт `null`, а не исключение —
 * ошибка парсинга не должна ронять проверку сервера.
 *
 * Поддерживается сжатие имён (`0xC0`): у Google в ответе почти всегда цепочка
 * `CNAME` → `A` с указателями на имя вопроса.
 *
 * Класс не зависит от Android API — покрыт JVM-тестами ([DnsWireCodecTest]).
 */
object DnsWireCodec {

    /** `QTYPE = A` (RFC 1035, 3.2.2). */
    private const val TYPE_A = 1

    /** `QCLASS = IN`. */
    private const val CLASS_IN = 1

    /** Стандартный запрос: RD=1 (рекурсия нужна: сервер сам сходит к корню). */
    private const val FLAG_RD = 0x0100

    private const val FLAG_QR = 0x8000
    private const val FLAG_RCODE_MASK = 0x000F

    /** Заголовок: txId, flags, QDCOUNT, ANCOUNT, NSCOUNT, ARCOUNT. */
    private const val HEADER_SIZE = 12

    /** Метка DNS — максимум 63 байта (6 бит длины в байте). */
    private const val MAX_LABEL_LENGTH = 63

    /** Сколько переходов по указателям сжатия допускаем (защита от петель). */
    private const val MAX_COMPRESSION_JUMPS = 16

    /**
     * Собирает запрос `A` для [domain] (метки через точку, финальная точка не нужна).
     *
     * @throws IllegalArgumentException если домен пустой или метка длиннее 63 байт
     */
    fun encodeAQuery(domain: String, transactionId: Int): ByteArray {
        val name = domain.trim().trimEnd('.')
        if (name.isEmpty()) throw IllegalArgumentException("Пустой домен DNS-запроса")
        val out = ByteArrayOutputStream()
        out.write((transactionId ushr 8) and 0xFF)
        out.write(transactionId and 0xFF)
        out.write((FLAG_RD ushr 8) and 0xFF)
        out.write(FLAG_RD and 0xFF)
        out.write(0) // QDCOUNT high
        out.write(1) // QDCOUNT low
        out.write(0)
        out.write(0) // ANCOUNT
        out.write(0)
        out.write(0) // NSCOUNT
        out.write(0)
        out.write(0) // ARCOUNT
        for (label in name.split('.')) {
            if (label.isEmpty()) throw IllegalArgumentException("Пустая метка в домене: $domain")
            val bytes = label.toByteArray(Charsets.US_ASCII)
            if (bytes.size > MAX_LABEL_LENGTH) {
                throw IllegalArgumentException("Метка «$label» длиннее 63 байт")
            }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0) // конец имени
        out.write((TYPE_A ushr 8) and 0xFF)
        out.write(TYPE_A and 0xFF)
        out.write((CLASS_IN ushr 8) and 0xFF)
        out.write(CLASS_IN and 0xFF)
        return out.toByteArray()
    }

    /**
     * Первый IPv4-адрес из ответа DNS.
     *
     * @param expectedTransactionId если задан, ответ с другим txId отбрасывается
     *   (защита от подмешивания чужих ответов на UDP)
     * @return `"a.b.c.d"` или `null`: не ответ (QR=0), ошибка (RCODE≠0), нет A-записи,
     *   пакет обрезан или указатель сжатия зациклен
     */
    fun decodeFirstIpv4Answer(packet: ByteArray, expectedTransactionId: Int? = null): String? {
        if (packet.size < HEADER_SIZE) return null
        if (expectedTransactionId != null) {
            val transactionId = ((packet[0].toInt() and 0xFF) shl 8) or (packet[1].toInt() and 0xFF)
            if (transactionId != (expectedTransactionId and 0xFFFF)) return null
        }
        val flags = readU16(packet, 2) ?: return null
        if (flags and FLAG_QR == 0) return null
        if (flags and FLAG_RCODE_MASK != 0) return null

        val questionCount = readU16(packet, 4) ?: return null
        val answerCount = readU16(packet, 6) ?: return null

        var offset = HEADER_SIZE
        repeat(questionCount) {
            offset = skipName(packet, offset) ?: return null
            // QTYPE + QCLASS
            if (offset + 4 > packet.size) return null
            offset += 4
        }

        repeat(answerCount) {
            offset = skipName(packet, offset) ?: return null
            // TYPE(2) + CLASS(2) + TTL(4) + RDLENGTH(2)
            if (offset + 10 > packet.size) return null
            val type = readU16(packet, offset) ?: return null
            val clazz = readU16(packet, offset + 2) ?: return null
            val rdLength = readU16(packet, offset + 8) ?: return null
            offset += 10
            if (offset + rdLength > packet.size) return null
            if (type == TYPE_A && clazz == CLASS_IN && rdLength == 4) {
                return ipv4At(packet, offset)
            }
            // CNAME и прочее просто пропускаем: адрес обычно в следующей записи.
            offset += rdLength
        }
        return null
    }

    /**
     * Пропускает имя DNS (метки + `0x00`) и возвращает позицию сразу за ним.
     *
     * Указатель сжатия (`0xC0`) завершает имя в исходном потоке, но цель указателя
     * тоже проверяется: он обязан лежать внутри пакета и не образовывать петлю,
     * иначе битый пакет вешал бы парсер.
     */
    private fun skipName(packet: ByteArray, start: Int): Int? {
        var position = start
        var afterName: Int? = null
        var jumps = 0
        while (true) {
            if (position !in packet.indices) return null
            val length = packet[position].toInt() and 0xFF
            if (length == 0) return afterName ?: (position + 1)
            if (length and 0xC0 == 0xC0) {
                if (position + 1 >= packet.size) return null
                val pointer = ((length and 0x3F) shl 8) or (packet[position + 1].toInt() and 0xFF)
                if (pointer >= packet.size) return null
                if (pointer == position) return null
                if (afterName == null) afterName = position + 2
                jumps++
                if (jumps > MAX_COMPRESSION_JUMPS) return null
                position = pointer
                continue
            }
            // Зарезервированные типы меток (0x40, 0x80) в A-ответе недопустимы.
            if (length and 0xC0 != 0) return null
            position += 1 + length
            if (position > packet.size) return null
        }
    }

    /** Два байта big-endian; `null`, если их нет в пакете. */
    private fun readU16(packet: ByteArray, offset: Int): Int? {
        if (offset < 0 || offset + 2 > packet.size) return null
        return ((packet[offset].toInt() and 0xFF) shl 8) or (packet[offset + 1].toInt() and 0xFF)
    }

    private fun ipv4At(packet: ByteArray, offset: Int): String? {
        if (offset + 4 > packet.size) return null
        return "${packet[offset].toInt() and 0xFF}." +
            "${packet[offset + 1].toInt() and 0xFF}." +
            "${packet[offset + 2].toInt() and 0xFF}." +
            "${packet[offset + 3].toInt() and 0xFF}"
    }
}
