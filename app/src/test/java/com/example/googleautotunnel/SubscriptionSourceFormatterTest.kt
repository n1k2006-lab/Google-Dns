package com.example.googleautotunnel

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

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

    /** `vmess://base64(json)`: имя и адрес узла спрятаны в теле ссылки. */
    private fun vmessLink(
        ps: String,
        add: String = "vmess.example.com",
        port: Any = 443,
        id: String = "11111111-1111-1111-1111-111111111111"
    ): String {
        val json = JSONObject().apply {
            put("v", "2")
            put("ps", ps)
            put("add", add)
            put("port", port)
            put("id", id)
            put("net", "ws")
            put("tls", "tls")
        }
        val encoded = Base64.getEncoder()
            .encodeToString(json.toString().toByteArray(Charsets.UTF_8))
        return "vmess://$encoded"
    }

    @Test
    fun vmessUsesPsAsTitleAndHidesUuid() {
        val uuid = "11111111-1111-1111-1111-111111111111"
        val item = SubscriptionSourceFormatter.format(
            vmessLink(ps = "🇩🇪 Germany 01", add = "vm.example.com", port = 8443, id = uuid)
        )

        assertTrue(item.isKey)
        assertEquals("🇩🇪 Germany 01", item.title)
        assertEquals("VMESS · vm.example.com:8443", item.subtitle)
        assertFalse(item.title.contains(uuid))
        assertFalse(item.subtitle.contains(uuid))
        // Base64-тело в подписи не выводим: в нём UUID и адрес сервера.
        assertFalse(item.subtitle.contains("vmess://"))
    }

    @Test
    fun vmessWithoutPsFallsBackToHostPort() {
        val item = SubscriptionSourceFormatter.format(
            vmessLink(ps = "", add = "plain.example.com", port = "443")
        )

        // Порт строкой тоже показывается как «add:port».
        assertEquals("plain.example.com:443", item.title)
        assertEquals("VMESS · plain.example.com:443", item.subtitle)
    }

    @Test
    fun brokenVmessDoesNotCrashAndShowsSchemeOnly() {
        val item = SubscriptionSourceFormatter.format("vmess://this-is-not-base64-json")

        assertTrue(item.isKey)
        assertEquals("VMESS", item.title)
        assertFalse(item.subtitle.contains("this-is-not-base64-json"))
    }

    @Test
    fun tuicUsesRemarkAndHidesCredentials() {
        val id = "22222222-2222-2222-2222-222222222222"
        val withRemark = SubscriptionSourceFormatter.format(
            "tuic://$id:secret-pass@tuic.example.com:443?congestion_control=bbr#DE%20Berlin"
        )

        assertTrue(withRemark.isKey)
        assertEquals("DE Berlin", withRemark.title)
        assertEquals("TUIC · tuic.example.com:443", withRemark.subtitle)
        assertFalse(withRemark.title.contains(id))
        assertFalse(withRemark.subtitle.contains(id))
        assertFalse(withRemark.title.contains("secret-pass"))
        assertFalse(withRemark.subtitle.contains("secret-pass"))

        val withoutRemark = SubscriptionSourceFormatter.format(
            "tuic://$id:secret-pass@tuic.example.com:8443"
        )
        assertEquals("tuic.example.com:8443", withoutRemark.title)
        assertEquals("TUIC · tuic.example.com:8443", withoutRemark.subtitle)
        assertFalse(withoutRemark.subtitle.contains("secret-pass"))
    }
}
