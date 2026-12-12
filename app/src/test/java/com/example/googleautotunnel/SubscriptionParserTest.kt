package com.example.googleautotunnel

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

    /** Стабильный тег узла: код страны и 8 hex-символов SHA-256 (см. NodeId). */
    private val stableTag = Regex("^[A-Z]{2}-[0-9a-f]{8}$")

    private fun assertStableTags(result: SubscriptionParser.ParseResult) {
        assertTrue("в результате должны быть теги узлов", result.nodeTags.isNotEmpty())
        for (tag in result.nodeTags) {
            assertTrue("тег должен быть <CODE>-<hash8>, а не позиционным: $tag", stableTag.matches(tag))
        }
    }

    private fun tagsWithCode(result: SubscriptionParser.ParseResult, code: String): List<String> =
        result.nodeTags.filter { it.startsWith("$code-") }

    /** Тег узла по порту из собранного конфига: страну в тесте знать не обязательно. */
    private fun tagForPort(result: SubscriptionParser.ParseResult, port: Int): String {
        val outbounds = JSONObject(result.configJson).getJSONArray("outbounds")
        for (i in 0 until outbounds.length()) {
            val obj = outbounds.getJSONObject(i)
            if (obj.optInt("server_port", -1) == port) return obj.getString("tag")
        }
        fail("В конфиге нет узла с портом $port")
        return ""
    }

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
        assertTrue(
            "тег узла стабилен: <CODE>-<hash8>",
            stableTag.matches(proxy.getString("tag"))
        )
        assertTrue("страна из комментария должна остаться в теге", proxy.getString("tag").startsWith("PL-"))
        assertEquals(listOf(proxy.getString("tag")), result.nodeTags)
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
        assertEquals(1, tagsWithCode(result, "PL").size)
        assertStableTags(result)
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
        assertEquals(1, tagsWithCode(result, "PL").size)
        assertStableTags(result)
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
        assertEquals(1, tagsWithCode(result, "DE").size)
        assertEquals(1, tagsWithCode(result, "JP").size)
        assertStableTags(result)
        assertFalse(result.configJson.contains("\"RU-"))
        assertFalse(result.configJson.contains("\"AF-"))
    }

    @Test
    fun keepsHongKongNodes() {
        // Гонконг Google добавил в список Gemini (март 2026) — узел должен остаться.
        val hk = uri("type=tcp&security=tls&sni=example.com", remark = "🇭🇰 Hong Kong 01")

        val result = SubscriptionParser.fetchAndBuildConfig(hk)

        assertEquals(1L, result.nodeCount.toLong())
        assertEquals(1, tagsWithCode(result, "HK").size)
        assertStableTags(result)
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
        assertStableTags(withEnoughKnown)

        val onlyUnknown = SubscriptionParser.fetchAndBuildConfig(unknown)
        assertEquals(1L, onlyUnknown.nodeCount.toLong())
        assertTrue(
            "узел без страны получает EU-<hash8>",
            stableTag.matches(onlyUnknown.nodeTags.single()) &&
                onlyUnknown.nodeTags.single().startsWith("EU-")
        )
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
        assertEquals(1, tagsWithCode(result, "DE").size)
        assertStableTags(result)
    }

    @Test
    fun nodeTagsDoNotShiftWhenSubscriptionChanges() {
        // Раньше тег был позиционным (DE-0, DE-1) и «съезжал» при любом изменении списка:
        // кэш проверок и избранное начинали указывать на чужие серверы.
        val deFirst = uri("type=tcp&security=tls&sni=example.com", remark = "🇩🇪 Frankfurt", port = 23001)
        val deSecond = uri("type=tcp&security=tls&sni=example.com", remark = "🇩🇪 Berlin", port = 23002)
        val nl = uri("type=tcp&security=tls&sni=example.com", remark = "🇳🇱 Amsterdam", port = 23003)
        val added = uri("type=tcp&security=tls&sni=example.com", remark = "🇩🇪 Munich", port = 23004)

        val before = SubscriptionParser.fetchAndBuildConfig(
            listOf(deFirst, deSecond, nl).joinToString("\n")
        )
        // Провайдер добавил узел в начало подписки.
        val after = SubscriptionParser.fetchAndBuildConfig(
            listOf(added, deFirst, deSecond, nl).joinToString("\n")
        )

        assertEquals(tagForPort(before, 23001), tagForPort(after, 23001))
        assertEquals(tagForPort(before, 23002), tagForPort(after, 23002))
        assertEquals(tagForPort(before, 23003), tagForPort(after, 23003))
        // Новый сервер получил свой ID, а не чужой «сдвинутый» номер.
        assertNotEquals(tagForPort(after, 23001), tagForPort(after, 23004))
        assertStableTags(before)
        assertStableTags(after)
    }

    @Test
    fun removingNodeKeepsTagsOfRemainingNodes() {
        val first = uri("type=tcp&security=tls&sni=example.com", remark = "🇩🇪 Frankfurt", port = 23101)
        val second = uri("type=tcp&security=tls&sni=example.com", remark = "🇵🇱 Warsaw", port = 23102)

        val before = SubscriptionParser.fetchAndBuildConfig(listOf(first, second).joinToString("\n"))
        val after = SubscriptionParser.fetchAndBuildConfig(second)

        // Второй сервер остался в подписке — его тег обязан сохраниться.
        assertEquals(tagForPort(before, 23102), tagForPort(after, 23102))
    }

    @Test
    fun sameServerKeepsTagRegardlessOfRemark() {
        // Отпечаток сервера не зависит от комментария: переименование узла в подписке
        // не должно сбрасывать его избранное и кэш проверок.
        val named = uri("type=tcp&security=tls&sni=example.com", remark = "🇩🇪 Frankfurt")
        val renamed = uri("type=tcp&security=tls&sni=example.com", remark = "Germany premium node")

        val first = SubscriptionParser.fetchAndBuildConfig(named)
        val second = SubscriptionParser.fetchAndBuildConfig(renamed)

        assertEquals(first.nodeTags.single(), second.nodeTags.single())
        assertStableTags(first)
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

    // --- Импорт подписок/ключей из буфера и «Поделиться» ---

    @Test
    fun extractsSourcesFromShareText() {
        val key = "vless://$uuid@example.com:443?type=tcp&security=tls#DE-1"
        val text = "Смотри какой сервер: $key — работает!"

        assertEquals(listOf(key), SubscriptionParser.extractSources(text))
    }

    @Test
    fun extractsAllSupportedSchemes() {
        val text = """
            https://sub.example/list
            vless://$uuid@example.com:443?type=tcp#DE-1
            trojan://pass@example.com:443#NL-1
            ss://YWVzLTI1Ni1nY206cGFzcw==@example.com:8388#PL-1
            hy2://pass@example.com:443#FI-1
            hysteria2://pass@example.com:8443#SE-1
        """.trimIndent()

        val sources = SubscriptionParser.extractSources(text)

        assertEquals(6, sources.size)
        assertTrue(sources[0].startsWith("https://"))
        assertTrue(sources.any { it.startsWith("vless://") })
        assertTrue(sources.any { it.startsWith("trojan://") })
        assertTrue(sources.any { it.startsWith("ss://") })
        assertTrue(sources.any { it.startsWith("hy2://") })
        assertTrue(sources.any { it.startsWith("hysteria2://") })
    }

    @Test
    fun stripsTrailingPunctuationAndDuplicates() {
        val text = """
            (1) https://a.example/sub).
            (2) https://a.example/sub
            «vless://key» —
        """.trimIndent()

        assertEquals(
            listOf("https://a.example/sub", "vless://key"),
            SubscriptionParser.extractSources(text)
        )
    }

    @Test
    fun ignoresCommentsAndPlainText() {
        assertEquals(
            emptyList<String>(),
            SubscriptionParser.extractSources(
                "просто текст без ссылок\n# https://commented.example/sub"
            )
        )
    }

    @Test
    fun mergeAppendsOnlyNewSourcesAndKeepsOrder() {
        val existing = "https://a.example/sub1\nhttps://b.example/sub2"
        val addition = """
            https://b.example/sub2
            vless://$uuid@example.com:443?type=tcp#DE-1
        """.trimIndent()

        assertEquals(
            listOf(
                "https://a.example/sub1",
                "https://b.example/sub2",
                "vless://$uuid@example.com:443?type=tcp#DE-1"
            ),
            SubscriptionParser.mergeSourceUrls(existing, addition)
        )
        assertEquals(1, SubscriptionParser.countNewSources(existing, addition))
        assertEquals(
            existing,
            SubscriptionParser.mergeSourceText(existing, "https://b.example/sub2")
        )
    }

    @Test
    fun countNewSourcesReportsZeroForDuplicates() {
        val existing = " https://a.example/sub1 \n\n https://b.example/sub2 "

        assertEquals(0, SubscriptionParser.countNewSources(existing, "https://a.example/sub1"))
        assertEquals(1, SubscriptionParser.countNewSources(existing, "https://c.example/sub3"))
        assertEquals(0, SubscriptionParser.countNewSources(existing, " "))
    }
}
