package com.example.googleautotunnel

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64

/**
 * JVM-тесты парсера подписок.
 *
 * Парсер специально не зависит от Android API (java.net.URLDecoder, java.util.Base64,
 * собственная разборка vless://), поэтому проверяется обычным unit-тестом без эмулятора.
 */
class SubscriptionParserTest {

    private val uuid = "11111111-1111-1111-1111-111111111111"

    private fun realityKey(): String =
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(32) { i -> (i + 1).toByte() })

    private fun uri(
        query: String,
        remark: String = "PL-1 Warsaw",
        host: String = "example.com",
        port: Int = 443,
        id: String = uuid
    ): String = "vless://$id@$host:$port?$query#$remark"

    private fun node(index: Int, configJson: String): JSONObject =
        JSONObject(configJson).getJSONArray("outbounds").getJSONObject(index)

    @Test
    fun buildsConfigWithSecretProxyAuthAndIpv6() {
        val raw = uri("type=tcp&security=reality&sni=example.com&pbk=${realityKey()}&sid=ab")

        val result = SubscriptionParser.fetchAndBuildConfig(
            primarySource = raw,
            clashSecret = "s3cret",
            httpProxyPassword = "s3cret",
            adBlockDns = true
        )

        assertEquals(1L, result.nodeCount.toLong())
        val root = JSONObject(result.configJson)

        val clash = root.getJSONObject("experimental").getJSONObject("clash_api")
        assertEquals("127.0.0.1:9090", clash.getString("external_controller"))
        assertEquals("s3cret", clash.getString("secret"))

        val inbounds = root.getJSONArray("inbounds")
        val tun = inbounds.getJSONObject(0)
        assertEquals("tun", tun.getString("type"))
        assertEquals("fdfe:dcba:9876::1/126", tun.getString("inet6_address"))

        val http = inbounds.getJSONObject(1)
        assertEquals("http", http.getString("type"))
        assertEquals(2080L, http.getInt("listen_port").toLong())
        assertEquals(
            "auto-tunnel",
            http.getJSONArray("users").getJSONObject(0).getString("username")
        )
        assertEquals(
            "s3cret",
            http.getJSONArray("users").getJSONObject(0).getString("password")
        )

        assertEquals(
            "94.140.14.14",
            root.getJSONObject("dns").getJSONArray("servers").getJSONObject(0).getString("address")
        )

        val outbounds = root.getJSONArray("outbounds")
        assertEquals("selector", outbounds.getJSONObject(0).getString("type"))
        assertEquals("urltest", outbounds.getJSONObject(1).getString("type"))

        val proxy = outbounds.getJSONObject(2)
        assertEquals("vless", proxy.getString("type"))
        assertEquals("PL-0", proxy.getString("tag"))
        assertEquals("example.com", proxy.getString("server"))
        assertEquals(443L, proxy.getInt("server_port").toLong())
        assertEquals(uuid, proxy.getString("uuid"))
        assertTrue(proxy.getJSONObject("tls").getBoolean("enabled"))
        assertTrue(proxy.getJSONObject("tls").getJSONObject("reality").getBoolean("enabled"))
        assertEquals("ab", proxy.getJSONObject("tls").getJSONObject("reality").getString("short_id"))
    }

    @Test
    fun usesPlainDnsAndNoAuthByDefault() {
        val root = JSONObject(
            SubscriptionParser.fetchAndBuildConfig(
                uri("type=tcp&security=tls&sni=example.com")
            ).configJson
        )
        assertEquals(
            "1.1.1.1",
            root.getJSONObject("dns").getJSONArray("servers").getJSONObject(0).getString("address")
        )
        assertFalse(root.getJSONObject("experimental").getJSONObject("clash_api").has("secret"))
        assertFalse(root.getJSONArray("inbounds").getJSONObject(1).has("users"))
    }

    @Test
    fun skipsBlockedRegions() {
        val ruHost = uri(
            "type=tcp&security=tls&sni=example.com",
            remark = "🇷🇺 Moscow",
            host = "node.example.ru"
        )
        val cnCode = uri("type=tcp&security=tls&sni=example.com", remark = "Some node CN-3")
        val pl = uri("type=tcp&security=tls&sni=example.com", remark = "🇵🇱 Warsaw")

        val result = SubscriptionParser.fetchAndBuildConfig(
            listOf(ruHost, cnCode, pl).joinToString("\n")
        )

        assertEquals(1L, result.nodeCount.toLong())
        assertTrue(result.configJson.contains("PL-0"))
    }

    @Test
    fun rejectsRealityNodeWithoutValidKey() {
        val bad = uri("type=tcp&security=reality&sni=example.com&pbk=short")
        try {
            SubscriptionParser.fetchAndBuildConfig(bad)
            fail("Ожидалось IllegalStateException из-за невалидного reality-ключа")
        } catch (e: IllegalStateException) {
            assertTrue(e.message?.contains("VLESS") == true)
        }
    }

    @Test
    fun parsesWebSocketTransport() {
        val raw = uri(
            "type=ws&security=tls&sni=example.com&path=%2Fws&host=cdn.example.com&fp=firefox",
            remark = "DE-1 Frankfurt"
        )
        val proxy = node(2, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        val transport = proxy.getJSONObject("transport")
        assertEquals("ws", transport.getString("type"))
        assertEquals("/ws", transport.getString("path"))
        assertEquals("cdn.example.com", transport.getJSONObject("headers").getString("Host"))
        assertEquals(
            "firefox",
            proxy.getJSONObject("tls").getJSONObject("utls").getString("fingerprint")
        )
    }

    @Test
    fun parsesGrpcTransport() {
        val raw = uri(
            "type=grpc&security=tls&sni=example.com&serviceName=mygrpc",
            remark = "NL-1 Amsterdam"
        )
        val proxy = node(2, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        assertEquals("grpc", proxy.getJSONObject("transport").getString("type"))
        assertEquals("mygrpc", proxy.getJSONObject("transport").getString("service_name"))
    }

    @Test
    fun parsesIpv6HostAndPort() {
        val raw = "vless://$uuid@[fd00::1]:8443?type=tcp&security=none#PL-2"
        val proxy = node(2, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        assertEquals("fd00::1", proxy.getString("server"))
        assertEquals(8443L, proxy.getInt("server_port").toLong())
        assertFalse(proxy.has("tls"))
    }

    @Test
    fun toleratesSpacesAndUnicodeInRemark() {
        val raw = uri("type=tcp&security=tls&sni=example.com", remark = "🇵🇱 Польша Варшава")

        val result = SubscriptionParser.fetchAndBuildConfig(raw)

        assertEquals(1L, result.nodeCount.toLong())
        assertTrue(result.configJson.contains("PL-0"))
    }

    @Test
    fun decodesBase64Subscription() {
        val plain = listOf(
            uri("type=tcp&security=tls&sni=example.com", remark = "PL-1", port = 23001),
            uri("type=tcp&security=tls&sni=example.com", remark = "DE-1", port = 23002)
        ).joinToString("\n")
        val encoded = Base64.getEncoder().encodeToString(plain.toByteArray(Charsets.UTF_8))

        val result = SubscriptionParser.fetchAndBuildConfig(encoded)

        assertEquals(2L, result.nodeCount.toLong())
    }

    @Test
    fun throwsWhenNothingValid() {
        try {
            SubscriptionParser.fetchAndBuildConfig("hello world")
            fail("Ожидалось IllegalStateException: в тексте нет валидных VLESS-узлов")
        } catch (e: IllegalStateException) {
            assertTrue(e.message?.contains("VLESS") == true)
        }
    }

    @Test
    fun dropsRegionsWhereGeminiIsUnavailable() {
        // Порты разные: узлы различаются, проверяем именно фильтр регионов.
        val ru = uri("type=tcp&security=tls&sni=example.com", remark = "🇷🇺 Moscow", port = 20001)
        val af = uri("type=tcp&security=tls&sni=example.com", remark = "Kabul node", port = 20002)
        val de = uri("type=tcp&security=tls&sni=example.com", remark = "🇩🇪 Frankfurt", port = 20003)
        val jp = uri("type=tcp&security=tls&sni=example.com", remark = "JP-7 Tokyo", port = 20004)

        val result = SubscriptionParser.fetchAndBuildConfig(
            listOf(ru, af, de, jp).joinToString("\n")
        )

        assertEquals(2L, result.nodeCount.toLong())
        assertTrue(result.configJson.contains("DE-0"))
        assertTrue(result.configJson.contains("JP-1"))
        assertFalse(result.configJson.contains("\"RU-"))
        assertFalse(result.configJson.contains("\"AF-"))
    }

    @Test
    fun keepsHongKongNodes() {
        // Гонконг Google добавил в список Gemini (март 2026) — узел должен остаться.
        val hk = uri("type=tcp&security=tls&sni=example.com", remark = "🇭🇰 Hong Kong 01")

        val result = SubscriptionParser.fetchAndBuildConfig(hk)

        assertEquals(1L, result.nodeCount.toLong())
        assertTrue(result.configJson.contains("HK-0"))
    }

    @Test
    fun keepsUnknownTagsOnlyAsReserve() {
        // Разные порты — разные серверы; тег «DE-N Berlin» даёт один и тот же код DE.
        val known = (0 until 10).map {
            uri("type=tcp&security=tls&sni=example.com", remark = "DE-$it Berlin", port = 21000 + it)
        }
        val unknown = uri("type=tcp&security=tls&sni=example.com", remark = "Fast node 1", port = 22000)

        val withEnoughKnown = SubscriptionParser.fetchAndBuildConfig(
            (known + unknown).joinToString("\n")
        )
        assertEquals(10L, withEnoughKnown.nodeCount.toLong())
        assertFalse(withEnoughKnown.configJson.contains("EU-"))

        val onlyUnknown = SubscriptionParser.fetchAndBuildConfig(unknown)
        assertEquals(1L, onlyUnknown.nodeCount.toLong())
        assertTrue(onlyUnknown.configJson.contains("EU-0"))
    }

    @Test
    fun splitsSeveralSubscriptionLinks() {
        val raw = "https://a.example/sub1\n\n  https://b.example/sub2  \n# комментарий\nvless://key"

        assertEquals(
            listOf("https://a.example/sub1", "https://b.example/sub2", "vless://key"),
            SubscriptionParser.splitSourceUrls(raw)
        )
    }

    @Test
    fun deduplicatesSameServerFromDifferentSubscriptions() {
        val first = uri("type=tcp&security=tls&sni=example.com", remark = "DE-1")
        val second = uri("type=tcp&security=tls&sni=example.com", remark = "🇩🇪 Frankfurt mirror")
        val otherPort = uri("type=tcp&security=tls&sni=example.com", remark = "🇩🇪 Frankfurt 8443", port = 8443)

        val result = SubscriptionParser.fetchAndBuildConfig(
            listOf(first, second, otherPort).joinToString("\n")
        )

        // Тот же uuid@host:port дважды — один узел; другой порт — отдельный узел.
        assertEquals(2L, result.nodeCount.toLong())
    }

    @Test
    fun keepsDuplicateWithWorkingTagWhenFirstCopyIsBlocked() {
        // Один и тот же сервер: в одной подписке помечен Россией (отбрасывается),
        // в другой — Германией. Узел должен остаться.
        val ru = uri("type=tcp&security=tls&sni=example.com", remark = "🇷🇺 Moscow")
        val de = uri("type=tcp&security=tls&sni=example.com", remark = "🇩🇪 Frankfurt")

        val result = SubscriptionParser.fetchAndBuildConfig(listOf(ru, de).joinToString("\n"))

        assertEquals(1L, result.nodeCount.toLong())
        assertTrue(result.configJson.contains("DE-0"))
    }

    @Test
    fun sameSourceListIgnoresFormatting() {
        val saved = "https://a.example/sub1\nhttps://b.example/sub2"
        assertTrue(SubscriptionParser.sameSourceList(saved, saved))
        // Пробелы, пустые строки и комментарии — не изменение подписки.
        assertTrue(
            SubscriptionParser.sameSourceList(
                saved,
                "  https://a.example/sub1  \n\n# комментарий\nhttps://b.example/sub2\n"
            )
        )
        assertFalse(SubscriptionParser.sameSourceList(saved, "https://a.example/sub1"))
        assertFalse(
            SubscriptionParser.sameSourceList(saved, "https://a.example/sub1\nhttps://c.example/sub3")
        )
    }

    // --- Дополнительные параметры транспорта/TLS (grpc mode/authority, flow, fingerprint) ---

    @Test
    fun parsesGrpcMultiModeAndAuthority() {
        val raw = uri(
            "type=grpc&security=tls&serviceName=svc&mode=multi&authority=cdn.example.com",
            remark = "NL-3 Amsterdam"
        )
        val proxy = node(2, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        val transport = proxy.getJSONObject("transport")
        assertEquals("grpc", transport.getString("type"))
        assertEquals("svc", transport.getString("service_name"))
        // Xray multiMode → sing-box permit_without_stream.
        assertTrue(transport.getBoolean("permit_without_stream"))
        // authority — фактический SNI узла: если sni не задан, TLS-имя берётся из него.
        assertEquals("cdn.example.com", proxy.getJSONObject("tls").getString("server_name"))
    }

    @Test
    fun gunModeKeepsDefaultKeepaliveAndExplicitSni() {
        val raw = uri(
            "type=grpc&security=tls&sni=example.com&mode=gun&service_name=snake_case_svc",
            remark = "DE-4 Frankfurt",
            port = 8443
        )
        val proxy = node(2, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        val transport = proxy.getJSONObject("transport")
        assertEquals("snake_case_svc", transport.getString("service_name"))
        assertFalse("gun-режиму keepalive без стримов не нужен", transport.has("permit_without_stream"))
        assertEquals("example.com", proxy.getJSONObject("tls").getString("server_name"))
    }

    @Test
    fun keepsVisionFlowOnlyForTcpTls() {
        val vision = uri(
            "type=tcp&security=tls&sni=example.com&flow=xtls-rprx-vision",
            remark = "DE-5 Berlin"
        )
        val visionProxy = node(2, SubscriptionParser.fetchAndBuildConfig(vision).configJson)
        assertEquals("xtls-rprx-vision", visionProxy.getString("flow"))

        // Старый flow sing-box не понимает: узел должен остаться, но без flow.
        val legacy = uri(
            "type=tcp&security=tls&sni=example.com&flow=xtls-rprx-direct",
            remark = "DE-6 Berlin",
            port = 8443
        )
        val legacyProxy = node(2, SubscriptionParser.fetchAndBuildConfig(legacy).configJson)
        assertFalse("неизвестный flow ломает конфиг целиком", legacyProxy.has("flow"))

        // С ws vision несовместим — иначе sing-box отверг бы весь конфиг.
        val ws = uri(
            "type=ws&security=tls&sni=example.com&flow=xtls-rprx-vision&path=%2Fws",
            remark = "DE-7 Berlin",
            port = 9443
        )
        val wsProxy = node(2, SubscriptionParser.fetchAndBuildConfig(ws).configJson)
        assertEquals("ws", wsProxy.getJSONObject("transport").getString("type"))
        assertFalse(wsProxy.has("flow"))
    }

    @Test
    fun fingerprintsAreValidatedAndAcceptBothNames() {
        val firefox = uri(
            "type=tcp&security=tls&sni=example.com&fingerprint=Firefox",
            remark = "DE-8 Berlin"
        )
        val fp = node(2, SubscriptionParser.fetchAndBuildConfig(firefox).configJson)
            .getJSONObject("tls").getJSONObject("utls").getString("fingerprint")
        assertEquals("firefox", fp)

        // Неизвестный отпечаток не должен попадать в конфиг: chrome — безопасный дефолт.
        val weird = uri(
            "type=tcp&security=tls&sni=example.com&fp=super-browser",
            remark = "DE-9 Berlin",
            port = 9443
        )
        val fallback = node(2, SubscriptionParser.fetchAndBuildConfig(weird).configJson)
            .getJSONObject("tls").getJSONObject("utls").getString("fingerprint")
        assertEquals("chrome", fallback)
    }

    @Test
    fun wsUsesAuthorityAsHostAndSniFallback() {
        val raw = uri(
            "type=ws&security=tls&path=%2Fws&authority=cdn.example.com",
            remark = "PL-4 Warsaw",
            port = 2053
        )
        val proxy = node(2, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        val transport = proxy.getJSONObject("transport")
        assertEquals("cdn.example.com", transport.getJSONObject("headers").getString("Host"))
        assertEquals("cdn.example.com", proxy.getJSONObject("tls").getString("server_name"))
    }

    @Test
    fun keepsNodesThatDifferOnlyByGrpcMode() {
        val gun = uri(
            "type=grpc&security=tls&sni=example.com&serviceName=svc&mode=gun",
            remark = "DE-1 Berlin"
        )
        val multi = uri(
            "type=grpc&security=tls&sni=example.com&serviceName=svc&mode=multi",
            remark = "DE-2 Berlin"
        )

        val result = SubscriptionParser.fetchAndBuildConfig(
            listOf(gun, multi).joinToString("\n")
        )

        // Разный режим gRPC — это разные узлы, хотя сервер тот же.
        assertEquals(2L, result.nodeCount.toLong())
    }

    @Test
    fun parsesIpv6HostWithGrpcTransport() {
        val raw =
            "vless://$uuid@[fd00::2]:8443?type=grpc&security=tls&sni=example.com&serviceName=grpc6#PL-5"
        val proxy = node(2, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        assertEquals("fd00::2", proxy.getString("server"))
        assertEquals(8443L, proxy.getInt("server_port").toLong())
        assertEquals("grpc6", proxy.getJSONObject("transport").getString("service_name"))
    }

    @Test
    fun defaultsToTlsPortWithoutPortInUri() {
        val raw = "vless://$uuid@example.com?type=tcp&security=tls&sni=example.com#DE-3 Berlin"
        val proxy = node(2, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        assertEquals(443L, proxy.getInt("server_port").toLong())
        assertEquals("example.com", proxy.getString("server"))
    }
}
