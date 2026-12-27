package com.example.googleautotunnel

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** Подготовка логов к отправке: большой лог режем, чтобы Intent не падал. */
class LogSharingTest {

    @Test
    fun shortLogIsNotTruncated() {
        val prepared = LogSharing.prepare(
            dump = "line1\nline2\n",
            header = "header\n"
        )

        assertFalse(prepared.truncated)
        assertEquals("header\nline1\nline2\n", prepared.text)
        assertEquals(12, prepared.totalChars)
    }

    @Test
    fun redactSecrets_masksCredentialsInProxyLinks() {
        assertEquals(
            "connect vless://***@de.example.com:443?security=reality",
            LogSharing.redactSecrets(
                "connect vless://11111111-2222-3333-4444-555555555555@de.example.com:443" +
                    "?security=reality"
            )
        )
        assertEquals(
            "trojan://***@nl.example.com:443",
            LogSharing.redactSecrets("trojan://secret-pass@nl.example.com:443")
        )
        assertEquals(
            "hy2://***@us.example.com:8443",
            LogSharing.redactSecrets("hy2://user:pass@us.example.com:8443")
        )
        assertEquals(
            "hysteria2://***@jp.example.com:443",
            LogSharing.redactSecrets("hysteria2://auth-token@jp.example.com:443")
        )
    }

    @Test
    fun redactSecrets_masksTuicCredentials() {
        assertEquals(
            "tuic://***@host.example.com:443",
            LogSharing.redactSecrets(
                "tuic://11111111-2222-3333-4444-555555555555:s3cret@host.example.com:443"
            )
        )
        assertEquals(
            "connect tuic://***@de.example.com:443?congestion_control=bbr",
            LogSharing.redactSecrets(
                "connect tuic://uuid:pass@de.example.com:443?congestion_control=bbr"
            )
        )
    }

    @Test
    fun redactSecrets_masksWholeVmessLink() {
        // В base64-теле vmess зашиты UUID узла и адрес сервера — маскируем ссылку целиком.
        val json = JSONObject().apply {
            put("v", "2")
            put("ps", "DE Berlin")
            put("add", "vmess.example.com")
            put("port", 443)
            put("id", "11111111-2222-3333-4444-555555555555")
            put("net", "ws")
        }
        val link = "vmess://" + Base64.getEncoder()
            .encodeToString(json.toString().toByteArray(Charsets.UTF_8))

        val redacted = LogSharing.redactSecrets("узел vmess: $link — работает")

        assertEquals("узел vmess: vmess://*** — работает", redacted)
        assertFalse(redacted.contains("vmess.example.com"))
        assertFalse(redacted.contains("11111111-2222-3333-4444-555555555555"))
    }

    @Test
    fun redactSecrets_masksAuthorizationHeaders() {
        assertEquals(
            "Authorization: Bearer ***",
            LogSharing.redactSecrets("Authorization: Bearer abc.def.ghi")
        )
        assertEquals(
            "Authorization: Basic ***",
            LogSharing.redactSecrets("Authorization: Basic dXNlcjpwYXNz")
        )
        assertEquals(
            "Proxy-Authorization: ***",
            LogSharing.redactSecrets("Proxy-Authorization: Basic dXNlcjpwYXNz")
        )
    }

    @Test
    fun redactSecrets_masksUuidAndSensitiveQueryParameters() {
        assertEquals(
            "node id: [UUID]",
            LogSharing.redactSecrets("node id: 11111111-2222-3333-4444-555555555555")
        )
        assertEquals(
            "url ?token=***&pbk=***&sid=***&mode=gun",
            LogSharing.redactSecrets("url ?token=abc123&pbk=XYZ&sid=deadbeef&mode=gun")
        )
        assertEquals(
            "password=*** and key=***",
            LogSharing.redactSecrets("password=hunter2 and key=abc")
        )
    }

    @Test
    fun redactSecrets_keepsNodeTagsAndPlainLogLines() {
        // Стабильный тег узла и временная метка — единственные ориентиры в логе,
        // по ним ищут проблемный сервер: их маскировать нельзя.
        val pinned = "12-27 10:11:12.345 I/TunnelVpnService: Сервер закреплён: DE-a1b2c3d4"
        assertEquals(pinned, LogSharing.redactSecrets(pinned))

        val warning = "12-27 10:11:13.001 W/ClashApiClient: Ошибка Clash API GET /proxies"
        assertEquals(warning, LogSharing.redactSecrets(warning))

        assertTrue(LogSharing.redactSecrets("").isEmpty())
    }

    @Test
    fun prepareMasksSecretsByDefaultAndCanBeDisabled() {
        val dump = "Authorization: Bearer abc.def\nnormal line\n"

        val prepared = LogSharing.prepare(dump, header = "HEADER\n")
        assertTrue("секрет маскируется по умолчанию", prepared.text.contains("Bearer ***"))
        assertFalse(prepared.text.contains("abc.def"))

        val raw = LogSharing.prepare(dump, header = "HEADER\n", redact = false)
        assertEquals("HEADER\n$dump", raw.text)
    }

    @Test
    fun longLogKeepsHeaderAndTail() {
        val dump = (1..10_000).joinToString("\n") { "line $it" }
        val prepared = LogSharing.prepare(dump, header = "HEADER\n", limit = 2_000)

        assertTrue(prepared.truncated)
        assertTrue(prepared.text.startsWith("HEADER\n"))
        assertTrue(prepared.text.contains("обрезано"))
        // В хвосте — последние строки лога, а не начало.
        assertTrue(prepared.text.contains("line 10000"))
        assertFalse(prepared.text.contains("line 1\n"))
        assertTrue(prepared.text.length <= 2_200)
        assertEquals(dump.length, prepared.totalChars)
    }
}
