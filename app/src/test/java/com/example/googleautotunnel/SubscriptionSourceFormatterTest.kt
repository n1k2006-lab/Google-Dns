package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Компактные строки списка источников.
 *
 * Главное требование — секреты не должны попадать в подписи: query-токены подписок,
 * UUID vless и пароли trojan/hysteria2 видны только в исходной строке.
 */
class SubscriptionSourceFormatterTest {

    @Test
    fun httpSubscriptionWithTokenHidesQueryAndShowsHostAndPath() {
        val item = SubscriptionSourceFormatter.format(
            "https://sub.example.com/path/vless.txt?token=SECRET123&id=42"
        )

        assertEquals("sub.example.com", item.title)
        assertTrue(item.subtitle, item.subtitle.contains("vless.txt"))
        assertFalse(item.isKey)
        assertFalse(item.title.contains("SECRET123"))
        assertFalse(item.subtitle.contains("SECRET123"))
        assertFalse(item.subtitle.contains("token"))
        assertFalse(item.subtitle.contains("?"))
    }

    @Test
    fun httpSubscriptionWithoutPathDoesNotLeakQuery() {
        val item = SubscriptionSourceFormatter.format(
            "https://raw.githubusercontent.com/sub?token=SECRET123"
        )

        assertEquals("raw.githubusercontent.com", item.title)
        assertFalse(item.subtitle.contains("SECRET123"))
        assertFalse(item.title.contains("SECRET123"))
    }

    @Test
    fun vlessWithRemarkUsesRemarkAsTitleAndHidesUuid() {
        val uuid = "11111111-1111-1111-1111-111111111111"
        val item = SubscriptionSourceFormatter.format(
            "vless://$uuid@node.example.com:443?type=tcp&security=tls#DE%20Berlin"
        )

        assertTrue(item.isKey)
        assertEquals("DE Berlin", item.title)
        assertEquals("VLESS · node.example.com:443", item.subtitle)
        assertFalse(item.title.contains(uuid))
        assertFalse(item.subtitle.contains(uuid))
    }

    @Test
    fun vlessWithoutRemarkFallsBackToHostPort() {
        val uuid = "22222222-2222-2222-2222-222222222222"
        val item = SubscriptionSourceFormatter.format(
            "vless://$uuid@node.example.com:8443?type=ws&security=tls&path=%2Fws"
        )

        assertEquals("node.example.com:8443", item.title)
        assertEquals("VLESS · node.example.com:8443", item.subtitle)
        assertFalse(item.subtitle.contains(uuid))
        // Путь тоже не нужен: подпись остаётся короткой.
        assertFalse(item.subtitle.contains("/ws"))
    }

    @Test
    fun trojanHidesPassword() {
        val item = SubscriptionSourceFormatter.format(
            "trojan://super-secret-pass@trojan.example.com:443#NL-1%20Amsterdam"
        )

        assertEquals("NL-1 Amsterdam", item.title)
        assertEquals("TROJAN · trojan.example.com:443", item.subtitle)
        assertFalse(item.title.contains("super-secret-pass"))
        assertFalse(item.subtitle.contains("super-secret-pass"))
    }

    @Test
    fun hysteria2HidesPassword() {
        val item = SubscriptionSourceFormatter.format(
            "hy2://another-secret@fi.example.com:8443?sni=fi.example.com#FI%20Helsinki"
        )

        assertEquals("FI Helsinki", item.title)
        assertEquals("HY2 · fi.example.com:8443", item.subtitle)
        assertFalse(item.subtitle.contains("another-secret"))
    }

    @Test
    fun plainTextIsShortenedWithoutCrash() {
        val item = SubscriptionSourceFormatter.format("просто текст без ссылки")

        assertFalse(item.isKey)
        assertTrue(item.title.isNotEmpty())
    }
}
