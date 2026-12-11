package com.example.googleautotunnel

import java.security.MessageDigest

/**
 * Стабильный идентификатор узла подписки.
 *
 * Раньше тег узла был позиционным (`DE-0`, `US-1`): номер зависел от порядка серверов
 * в подписке. Стоило провайдеру добавить/убрать один узел — и все номера съезжали:
 * кэш проверок и избранное начинали указывать на чужие серверы, а «доверие на 30 дней»
 * могло переехать на совершенно другой узел с тем же номером.
 *
 * Теперь тег считается из «отпечатка» самого сервера (uuid@host:port + транспорт):
 * `<CODE>-<hash8>`, например `DE-a1b2c3d4`. Пока сервер есть в подписке, его тег
 * не меняется, поэтому кэш стран и избранное можно не сбрасывать при обновлении.
 *
 * Без Android API — покрыто JVM-тестами (`NodeIdTest`, `SubscriptionParserTest`).
 */
object NodeId {

    /** Сколько hex-символов SHA-256 оставляем: 32 бита, коллизии на 80 узлов исключены. */
    const val LENGTH = 8

    /** Страна не распознана — узел идёт резервом, как и раньше. */
    const val UNKNOWN_CODE = "EU"

    /** Первые [LENGTH] hex-символов SHA-256 от «отпечатка» сервера (нижний регистр). */
    fun fromKey(serverKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(serverKey.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val value = byte.toInt() and 0xFF
            if (value < 0x10) hex.append('0')
            hex.append(Integer.toHexString(value))
        }
        return hex.substring(0, LENGTH)
    }

    /**
     * Тег узла: `<CODE>-<hash8>`; для неизвестной страны — `EU-<hash8>`.
     * Код страны нормализуется: `GeminiRegions.codeOfTag` затем читает его через
     * `substringBefore('-')`, поэтому метка региона в списке серверов не ломается.
     */
    fun tag(code: String?, serverKey: String): String {
        val country = code?.trim()?.uppercase()?.takeIf { it.length == 2 } ?: UNKNOWN_CODE
        return "$country-${fromKey(serverKey)}"
    }
}
