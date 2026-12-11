package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Локальный HTTP-прокси sing-box (`127.0.0.1:2080`) поднимается с паролем, поэтому
 * каждый запрос обязан нести `Proxy-Authorization: Basic …`. Раньше авторизация
 * держалась только на глобальном `Authenticator.setDefault`: он срабатывает после 407
 * и его может перетереть чужой код, поэтому пробы страны молча получали «HTTP 407».
 */
class LocalProxyAuthTest {

    @Test
    fun headerValueIsBasicBase64OfUserAndPassword() {
        assertEquals(
            "Basic YXV0by10dW5uZWw6czNjcmV0",
            LocalProxyAuth.headerValue(SubscriptionParser.LOCAL_PROXY_USER, "s3cret")
        )
    }

    @Test
    fun headerValueKeepsNonAsciiPassword() {
        // Пароль — случайный UUID, но подпись не должна ломаться и на кириллице.
        assertEquals(
            "Basic YXV0by10dW5uZWw60L/QsNGA0L7Qu9GM",
            LocalProxyAuth.headerValue("auto-tunnel", "пароль")
        )
    }

    @Test
    fun emptyPasswordMeansNoHeader() {
        // Прокси без пароля (пустой secret) не должен получать «пустые» учётные данные.
        assertNull(LocalProxyAuth.headerValue(SubscriptionParser.LOCAL_PROXY_USER, ""))
    }

    @Test
    fun headerNameIsRfc7235() {
        assertEquals("Proxy-Authorization", LocalProxyAuth.HEADER)
    }
}
