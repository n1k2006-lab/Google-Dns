package com.example.googleautotunnel

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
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

    /**
     * Узел из собранного конфига по порядку среди узлов: `selector`, `urltest` и
     * probe-селектор в начало outbounds добавлены служебно и в нумерацию не входят.
     */
    private fun node(index: Int, configJson: String): JSONObject {
        val outbounds = JSONObject(configJson).getJSONArray("outbounds")
        val nodes = ArrayList<JSONObject>()
        for (i in 0 until outbounds.length()) {
            val obj = outbounds.getJSONObject(i)
            if (obj.has("server")) nodes.add(obj)
        }
        return nodes[index]
    }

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
        // v1.11: адреса TUN — один массив `address` (inet4_address/inet6_address Deprecated).
        val tunAddresses = tun.getJSONArray("address")
        assertEquals(
            listOf("172.19.0.1/30", "fdfe:dcba:9876::1/126"),
            (0 until tunAddresses.length()).map { tunAddresses.getString(it) }
        )
        assertFalse("адрес IPv4 больше не отдельным полем", tun.has("inet4_address"))
        assertFalse("адрес IPv6 больше не отдельным полем", tun.has("inet6_address"))
        // v1.11: sniff переехал в правило-действие, у входящего его нет.
        assertFalse("sniff у tun-in удалён", tun.has("sniff"))
        // MTU совпадает с TUN, который поднимает libbox (LibboxPlatformAdapter.TUN_MTU).
        assertEquals(1500, tun.getInt("mtu"))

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
            "tcp://94.140.14.14",
            root.getJSONObject("dns").getJSONArray("servers").getJSONObject(0).getString("address")
        )

        val outbounds = root.getJSONArray("outbounds")
        assertEquals("selector", outbounds.getJSONObject(0).getString("type"))
        val urltest = outbounds.getJSONObject(1)
        assertEquals("urltest", urltest.getString("type"))
        // Экономия батареи: пинг раз в 10 минут и сон группы после 30 минут простоя.
        assertEquals("auto", urltest.getString("tag"))
        assertEquals("10m", urltest.getString("interval"))
        assertEquals("30m", urltest.getString("idle_timeout"))

        val proxy = node(0, result.configJson)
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
            "tcp://1.1.1.1",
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
        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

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
    fun wsEarlyDataMovesFromPathIntoTransportFields() {
        // Xray пишет early data прямо в путь: `/?ed=2048`. В sing-box это отдельные поля,
        // а в path параметра быть не должно — иначе узел стучится на несуществующий путь.
        val playback = uri(
            "type=ws&security=tls&sni=example.com&path=%2F%3Fed%3D2048&host=cdn.example.com",
            remark = "DE-1 Frankfurt"
        )
        val transport = node(0, SubscriptionParser.fetchAndBuildConfig(playback).configJson)
            .getJSONObject("transport")

        assertEquals("ws", transport.getString("type"))
        assertEquals("/", transport.getString("path"))
        assertEquals(2048, transport.getInt("max_early_data"))
        assertEquals("Sec-WebSocket-Protocol", transport.getString("early_data_header_name"))

        // Прочие параметры пути остаются, `ed` уходит только в поля транспорта.
        val withExtra = uri(
            "type=ws&security=tls&sni=example.com&path=%2Fws%3Fed%3D256%26foo%3D1",
            remark = "DE-2 Frankfurt"
        )
        val second = node(0, SubscriptionParser.fetchAndBuildConfig(withExtra).configJson)
            .getJSONObject("transport")

        assertEquals("/ws?foo=1", second.getString("path"))
        assertEquals(256, second.getInt("max_early_data"))
    }

    @Test
    fun parsesGrpcTransport() {
        val raw = uri(
            "type=grpc&security=tls&sni=example.com&serviceName=mygrpc",
            remark = "NL-1 Amsterdam"
        )
        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        assertEquals("grpc", proxy.getJSONObject("transport").getString("type"))
        assertEquals("mygrpc", proxy.getJSONObject("transport").getString("service_name"))
    }

    @Test
    fun parsesIpv6HostAndPort() {
        val raw = "vless://$uuid@[fd00::1]:8443?type=tcp&security=none#PL-2"
        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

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
        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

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
        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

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
        val visionProxy = node(0, SubscriptionParser.fetchAndBuildConfig(vision).configJson)
        assertEquals("xtls-rprx-vision", visionProxy.getString("flow"))

        // Старый flow sing-box не понимает: узел должен остаться, но без flow.
        val legacy = uri(
            "type=tcp&security=tls&sni=example.com&flow=xtls-rprx-direct",
            remark = "DE-6 Berlin",
            port = 8443
        )
        val legacyProxy = node(0, SubscriptionParser.fetchAndBuildConfig(legacy).configJson)
        assertFalse("неизвестный flow ломает конфиг целиком", legacyProxy.has("flow"))

        // С ws vision несовместим — иначе sing-box отверг бы весь конфиг.
        val ws = uri(
            "type=ws&security=tls&sni=example.com&flow=xtls-rprx-vision&path=%2Fws",
            remark = "DE-7 Berlin",
            port = 9443
        )
        val wsProxy = node(0, SubscriptionParser.fetchAndBuildConfig(ws).configJson)
        assertEquals("ws", wsProxy.getJSONObject("transport").getString("type"))
        assertFalse(wsProxy.has("flow"))

        // httpupgrade — тоже не tcp: flow с ним sing-box не примет.
        val httpUpgrade = uri(
            "type=httpupgrade&security=tls&sni=example.com&flow=xtls-rprx-vision&path=%2Fup",
            remark = "DE-8 Berlin",
            port = 10443
        )
        val upgradeProxy = node(0, SubscriptionParser.fetchAndBuildConfig(httpUpgrade).configJson)
        assertEquals(
            "httpupgrade",
            upgradeProxy.getJSONObject("transport").getString("type")
        )
        assertFalse("flow допустим только на tcp", upgradeProxy.has("flow"))

        // security=none: TLS нет, значит vision невозможен и flow писать нельзя.
        val plain = uri(
            "type=tcp&security=none&flow=xtls-rprx-vision",
            remark = "DE-9 Berlin",
            port = 11443
        )
        val plainProxy = node(0, SubscriptionParser.fetchAndBuildConfig(plain).configJson)
        assertFalse("flow без TLS ломает конфиг", plainProxy.has("flow"))
        assertFalse(plainProxy.has("tls"))
    }

    @Test
    fun fingerprintsAreValidatedAndAcceptBothNames() {
        val firefox = uri(
            "type=tcp&security=tls&sni=example.com&fingerprint=Firefox",
            remark = "DE-8 Berlin"
        )
        val fp = node(0, SubscriptionParser.fetchAndBuildConfig(firefox).configJson)
            .getJSONObject("tls").getJSONObject("utls").getString("fingerprint")
        assertEquals("firefox", fp)

        // Неизвестный отпечаток не должен попадать в конфиг: chrome — безопасный дефолт.
        val weird = uri(
            "type=tcp&security=tls&sni=example.com&fp=super-browser",
            remark = "DE-9 Berlin",
            port = 9443
        )
        val fallback = node(0, SubscriptionParser.fetchAndBuildConfig(weird).configJson)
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
        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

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
    fun keepsRealityKeysAndCdnHostsInServerFingerprint() {
        // Один адрес, разные Reality-ключи: это разные серверы, а не дубль одного узла.
        val otherKey = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(32) { i -> (i + 33).toByte() })
        val firstReality = uri(
            "type=tcp&security=reality&sni=example.com&pbk=${realityKey()}&sid=ab",
            remark = "DE-1 Berlin"
        )
        val secondReality = uri(
            "type=tcp&security=reality&sni=example.com&pbk=$otherKey&sid=cd",
            remark = "DE-2 Berlin"
        )

        val reality = SubscriptionParser.fetchAndBuildConfig(
            listOf(firstReality, secondReality).joinToString("\n")
        )
        assertEquals(2L, reality.nodeCount.toLong())
        assertEquals(2, reality.nodeTags.toSet().size)
        assertNotEquals(reality.nodeTags[0], reality.nodeTags[1])

        // CDN: один IP и путь, но разные Host заголовка WS — разные сайты за адресом.
        val cdnA = uri(
            "type=ws&security=tls&sni=example.com&path=%2Fws&host=a.example.com",
            remark = "NL-1 Amsterdam"
        )
        val cdnB = uri(
            "type=ws&security=tls&sni=example.com&path=%2Fws&host=b.example.com",
            remark = "NL-2 Amsterdam"
        )

        val cdn = SubscriptionParser.fetchAndBuildConfig(listOf(cdnA, cdnB).joinToString("\n"))
        assertEquals(2L, cdn.nodeCount.toLong())
        assertEquals(2, cdn.nodeTags.toSet().size)
        assertNotEquals(cdn.nodeTags[0], cdn.nodeTags[1])
    }

    @Test
    fun parsesIpv6HostWithGrpcTransport() {
        val raw =
            "vless://$uuid@[fd00::2]:8443?type=grpc&security=tls&sni=example.com&serviceName=grpc6#PL-5"
        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        assertEquals("fd00::2", proxy.getString("server"))
        assertEquals(8443L, proxy.getInt("server_port").toLong())
        assertEquals("grpc6", proxy.getJSONObject("transport").getString("service_name"))
    }

    @Test
    fun defaultsToTlsPortWithoutPortInUri() {
        val raw = "vless://$uuid@example.com?type=tcp&security=tls&sni=example.com#DE-3 Berlin"
        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        assertEquals(443L, proxy.getInt("server_port").toLong())
        assertEquals("example.com", proxy.getString("server"))
    }

    @Test
    fun keepsDirectKeysWhenSubscriptionUrlIsMixedIn() {
        // Подписка в поле вперемешку с личными ключами: ключ должен попасть в конфиг,
        // даже если ссылка на подписку недоступна. Раньше первая большая подписка
        // отрезала личные ключи по лимиту собранных узлов.
        val key = uri("type=tcp&security=tls&sni=example.com", remark = "PL-5 Warsaw")
        val mixed = listOf("http://127.0.0.1:1/sub", key).joinToString("\n")

        val result = SubscriptionParser.fetchAndBuildConfig(mixed)

        assertEquals(1L, result.nodeCount.toLong())
        assertStableTags(result)
        assertTrue(
            "личный ключ должен остаться в конфиге",
            result.nodeTags.single().startsWith("PL-")
        )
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

    // --- trojan:// ---

    @Test
    fun parsesTrojanTcpWithTlsAndUtls() {
        val raw = "trojan://s3cret%40pass@trojan.example.com:443" +
            "?sni=cdn.example.com&fp=firefox#DE-1 Frankfurt"

        val result = SubscriptionParser.fetchAndBuildConfig(raw)
        val proxy = node(0, result.configJson)

        assertEquals("trojan", proxy.getString("type"))
        assertEquals("trojan.example.com", proxy.getString("server"))
        assertEquals(443L, proxy.getInt("server_port").toLong())
        // Пароль декодируется по RFC 3986: «+» не превращается в пробел.
        assertEquals("s3cret@pass", proxy.getString("password"))
        val tls = proxy.getJSONObject("tls")
        assertTrue(tls.getBoolean("enabled"))
        assertEquals("cdn.example.com", tls.getString("server_name"))
        assertEquals("firefox", tls.getJSONObject("utls").getString("fingerprint"))
        // tcp-транспорту блок transport не нужен: sing-box сам ходит по TCP.
        assertFalse(proxy.has("transport"))
        assertTrue(stableTag.matches(proxy.getString("tag")))
        assertEquals(1, tagsWithCode(result, "DE").size)
    }

    @Test
    fun parsesTrojanWebSocket() {
        val raw = "trojan://secret@ws.example.com:8443?sni=edge.example.com" +
            "&type=ws&path=%2Ftrojan&host=cdn.example.com#NL-1 Amsterdam"

        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        assertEquals(8443L, proxy.getInt("server_port").toLong())
        val transport = proxy.getJSONObject("transport")
        assertEquals("ws", transport.getString("type"))
        assertEquals("/trojan", transport.getString("path"))
        assertEquals("cdn.example.com", transport.getJSONObject("headers").getString("Host"))
        assertEquals("edge.example.com", proxy.getJSONObject("tls").getString("server_name"))
    }

    @Test
    fun parsesTrojanGrpc() {
        val raw = "trojan://secret@grpc.example.com:443?sni=grpc.example.com" +
            "&type=grpc&serviceName=trojan-grpc#PL-2 Warsaw"

        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        val transport = proxy.getJSONObject("transport")
        assertEquals("grpc", transport.getString("type"))
        assertEquals("trojan-grpc", transport.getString("service_name"))
        assertEquals("grpc.example.com", proxy.getJSONObject("tls").getString("server_name"))
    }

    @Test
    fun trojanKeepsPlusInPasswordAndFallsBackToChrome() {
        val raw = "trojan://pa%2Bss+word@example.com:443#FI-1 Helsinki"

        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        assertEquals("pa+ss+word", proxy.getString("password"))
        // sni в ссылке нет — TLS-имя берётся из адреса узла.
        assertEquals("example.com", proxy.getJSONObject("tls").getString("server_name"))
        assertEquals(
            "chrome",
            proxy.getJSONObject("tls").getJSONObject("utls").getString("fingerprint")
        )
    }

    @Test
    fun skipsTrojanWithoutPassword() {
        val broken = "trojan://@example.com:443#DE-4 Berlin"
        val valid = "trojan://pass@example.com:8443#DE-5 Berlin"

        val result = SubscriptionParser.fetchAndBuildConfig(
            listOf(broken, valid).joinToString("\n")
        )

        // Битый ключ пропускается, валидный узел остаётся.
        assertEquals(1L, result.nodeCount.toLong())
        assertEquals(1, tagsWithCode(result, "DE").size)
    }

    // --- ss:// (Shadowsocks) ---

    /** `ss://`-креды в base64 — так их пишут панели: `base64(method:password)`. */
    private fun ssBase64(value: String): String =
        Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))

    @Test
    fun parsesShadowsocksWithBase64UserInfo() {
        // SIP002: ss://base64(method:password)@host:port#remark
        val raw = "ss://${ssBase64("aes-256-gcm:pa55word")}@ss.example.com:8388#DE-2 Berlin"

        val result = SubscriptionParser.fetchAndBuildConfig(raw)
        val proxy = node(0, result.configJson)

        assertEquals("shadowsocks", proxy.getString("type"))
        assertEquals("ss.example.com", proxy.getString("server"))
        assertEquals(8388L, proxy.getInt("server_port").toLong())
        assertEquals("aes-256-gcm", proxy.getString("method"))
        assertEquals("pa55word", proxy.getString("password"))
        // Shadowsocks без TLS: полей tls/transport быть не должно.
        assertFalse(proxy.has("tls"))
        assertFalse(proxy.has("transport"))
        assertTrue(stableTag.matches(proxy.getString("tag")))
        assertEquals(1, tagsWithCode(result, "DE").size)
    }

    @Test
    fun parsesShadowsocksLegacyWholeBase64Form() {
        // Старый формат: ss://base64(method:password@host:port)#remark
        val raw = "ss://${ssBase64("chacha20-ietf-poly1305:s3cret@legacy.example.com:8443")}#NL-2"

        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        assertEquals("shadowsocks", proxy.getString("type"))
        assertEquals("chacha20-ietf-poly1305", proxy.getString("method"))
        assertEquals("s3cret", proxy.getString("password"))
        assertEquals("legacy.example.com", proxy.getString("server"))
        assertEquals(8443L, proxy.getInt("server_port").toLong())
    }

    @Test
    fun accepts2022ShadowsocksMethodWithValidKey() {
        val key = Base64.getEncoder().encodeToString(ByteArray(32) { 7 })
        val raw =
            "ss://${ssBase64("2022-blake3-aes-256-gcm:$key")}@ss.example.com:443#SE-2 Stockholm"

        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        assertEquals("2022-blake3-aes-256-gcm", proxy.getString("method"))
        assertEquals(key, proxy.getString("password"))
    }

    @Test
    fun dropsShadowsocksWithUnknownCipher() {
        // rc4-md5 в sing-box v1.11.15 нет: такой узел сломал бы весь конфиг libbox.
        val raw = "ss://${ssBase64("rc4-md5:pass")}@bad.example.com:8388#DE-9 Berlin"

        try {
            SubscriptionParser.fetchAndBuildConfig(raw)
            fail("Ожидалось IllegalStateException: неизвестный шифр не должен попасть в конфиг")
        } catch (e: IllegalStateException) {
            // Разбор подписки не падает — просто не остаётся ни одного узла.
        }
    }

    @Test
    fun drops2022CipherWithBrokenKey() {
        // Пароль 2022-метода обязан быть base64-PSK нужной длины (16 байт для aes-128).
        val raw = "ss://${ssBase64("2022-blake3-aes-128-gcm:plain-password")}" +
            "@bad.example.com:443#DE-8"

        try {
            SubscriptionParser.fetchAndBuildConfig(raw)
            fail("Ожидалось IllegalStateException: битый PSK нельзя пускать в конфиг")
        } catch (e: IllegalStateException) {
        }
    }

    @Test
    fun dropsShadowsocksWithPlugin() {
        // obfs-local и v2ray-plugin sing-box v1.11.15 не умеет: без плагина узел не
        // подключится, поэтому он не должен попадать в конфиг вовсе.
        val obfs = "ss://${ssBase64("aes-256-gcm:pa55word")}@ss.example.com:8388" +
            "?plugin=obfs-local%3Bobfs%3Dhttp#DE-3 Berlin"
        val v2rayPlugin = "ss://${ssBase64("aes-256-gcm:pa55word")}@ss.example.com:8389" +
            "?plugin=v2ray-plugin#DE-4 Berlin"

        try {
            SubscriptionParser.fetchAndBuildConfig(listOf(obfs, v2rayPlugin).joinToString("\n"))
            fail("Ожидалось IllegalStateException: узлы с плагином не поддерживаются")
        } catch (e: IllegalStateException) {
        }
    }

    @Test
    fun acceptsShadowsocksWithEmptyPluginParam() {
        // `?plugin=` без значения — плагина нет: обычный Shadowsocks обязан остаться.
        val raw = "ss://${ssBase64("aes-256-gcm:pa55word")}@ss.example.com:8388" +
            "?plugin=#DE-5 Berlin"

        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        assertEquals("shadowsocks", proxy.getString("type"))
        assertEquals("ss.example.com", proxy.getString("server"))
    }

    // --- hysteria2:// и hy2:// ---

    @Test
    fun parsesHysteria2WithObfs() {
        val raw = "hysteria2://hpass@hy.example.com:443?sni=hy.example.com" +
            "&obfs=salamander&obfs-password=obfspass&insecure=1#DE-3 Berlin"

        val result = SubscriptionParser.fetchAndBuildConfig(raw)
        val proxy = node(0, result.configJson)

        assertEquals("hysteria2", proxy.getString("type"))
        assertEquals("hy.example.com", proxy.getString("server"))
        assertEquals(443L, proxy.getInt("server_port").toLong())
        assertEquals("hpass", proxy.getString("password"))
        val tls = proxy.getJSONObject("tls")
        assertTrue(tls.getBoolean("enabled"))
        assertEquals("hy.example.com", tls.getString("server_name"))
        assertTrue("insecure=1 — самоподписанный сертификат", tls.getBoolean("insecure"))
        assertEquals("h3", tls.getJSONArray("alpn").getString(0))
        val obfs = proxy.getJSONObject("obfs")
        assertEquals("salamander", obfs.getString("type"))
        assertEquals("obfspass", obfs.getString("password"))
        // У hysteria2 нет v2ray-транспорта: QUIC уже транспорт.
        assertFalse(proxy.has("transport"))
        assertTrue(stableTag.matches(proxy.getString("tag")))
        assertEquals(1, tagsWithCode(result, "DE").size)
    }

    @Test
    fun parsesHy2AliasWithoutObfs() {
        val raw = "hy2://pa%2Bss@alias.example.com:8443?sni=edge.example.com#PL-4 Warsaw"

        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        assertEquals("hysteria2", proxy.getString("type"))
        assertEquals("alias.example.com", proxy.getString("server"))
        assertEquals(8443L, proxy.getInt("server_port").toLong())
        assertEquals("pa+ss", proxy.getString("password"))
        val tls = proxy.getJSONObject("tls")
        assertEquals("edge.example.com", tls.getString("server_name"))
        assertFalse("без insecure=1 сертификат проверяется", tls.has("insecure"))
        assertFalse(proxy.has("obfs"))
    }

    @Test
    fun ignoresUnknownObfsAndObfsWithoutPassword() {
        val gecko = "hysteria2://pass@a.example.com:443?obfs=gecko&obfs-password=x#DE-6 Berlin"
        val geckoProxy = node(0, SubscriptionParser.fetchAndBuildConfig(gecko).configJson)
        // sing-box v1.11.15 знает только salamander — иначе конфиг не соберётся.
        assertFalse(geckoProxy.has("obfs"))

        val noPassword = "hysteria2://pass@b.example.com:443?obfs=salamander#DE-7 Berlin"
        val noPasswordProxy = node(0, SubscriptionParser.fetchAndBuildConfig(noPassword).configJson)
        assertFalse("obfs без пароля sing-box отвергает целиком", noPasswordProxy.has("obfs"))
    }

    // --- Смешанная подписка и дедупликация ---

    @Test
    fun decodesMixedBase64SubscriptionWithAllProtocols() {
        val plain = listOf(
            uri("type=tcp&security=tls&sni=example.com", remark = "DE-1 Berlin", port = 24001),
            "trojan://tpass@trojan.example.com:443?sni=trojan.example.com#NL-1 Amsterdam",
            "ss://${ssBase64("aes-256-gcm:spass")}@ss.example.com:8388#PL-1 Warsaw",
            "hysteria2://hpass@hy.example.com:443?sni=hy.example.com#FI-1 Helsinki"
        ).joinToString("\n")
        val encoded = Base64.getEncoder().encodeToString(plain.toByteArray(Charsets.UTF_8))

        val result = SubscriptionParser.fetchAndBuildConfig(encoded)

        assertEquals(4L, result.nodeCount.toLong())
        assertStableTags(result)
        val types = (0 until 4).map { node(it, result.configJson).getString("type") }
        assertEquals(listOf("vless", "trojan", "shadowsocks", "hysteria2"), types)
    }

    @Test
    fun deduplicatesServersOfEveryProtocol() {
        val trojan = "trojan://tpass@dedup.example.com:443?sni=dedup.example.com#DE-1"
        val trojanMirror = "trojan://tpass@dedup.example.com:443?sni=dedup.example.com#🇩🇪 Berlin"
        val ss = "ss://${ssBase64("aes-256-gcm:spass")}@dedup.example.com:8388#DE-2"
        val ssMirror = "ss://${ssBase64("aes-256-gcm:spass")}@dedup.example.com:8388#DE-3"
        val hy = "hy2://hpass@dedup.example.com:443#DE-4"
        val hyMirror = "hysteria2://hpass@dedup.example.com:443#DE-5"

        val result = SubscriptionParser.fetchAndBuildConfig(
            listOf(trojan, trojanMirror, ss, ssMirror, hy, hyMirror).joinToString("\n")
        )

        // Тот же сервер того же протокола — один узел, три протокола — три узла.
        assertEquals(3L, result.nodeCount.toLong())
        assertEquals(3, result.nodeTags.toSet().size)
        assertStableTags(result)
    }

    @Test
    fun dropsBlockedRegionsForEveryProtocol() {
        val ruTrojan = "trojan://pass@ru.example.com:443?sni=ru.example.com#🇷🇺 Moscow"
        val cnSs = "ss://${ssBase64("aes-128-gcm:pass")}@cn.example.com:8388#CN-1 Shanghai"
        val deHy = "hysteria2://pass@de.example.com:443#🇩🇪 Frankfurt"

        val result = SubscriptionParser.fetchAndBuildConfig(
            listOf(ruTrojan, cnSs, deHy).joinToString("\n")
        )

        assertEquals(1L, result.nodeCount.toLong())
        assertEquals(1, tagsWithCode(result, "DE").size)
        assertFalse(result.configJson.contains("\"RU-"))
        assertFalse(result.configJson.contains("\"CN-"))
    }

    // --- probe-селектор, локальный DNS и маршрутизация ---

    @Test
    fun routesLocalProxyThroughProbeSelector() {
        val root = JSONObject(
            SubscriptionParser.fetchAndBuildConfig(
                uri("type=tcp&security=tls&sni=example.com", remark = "DE-1 Berlin")
            ).configJson
        )

        val outbounds = root.getJSONArray("outbounds")
        assertEquals("selector", outbounds.getJSONObject(0).getString("type"))
        assertEquals("proxy", outbounds.getJSONObject(0).getString("tag"))
        assertEquals("urltest", outbounds.getJSONObject(1).getString("type"))
        val probe = outbounds.getJSONObject(2)
        assertEquals("selector", probe.getString("type"))
        assertEquals(SubscriptionParser.PROBE_OUTBOUND_TAG, probe.getString("tag"))
        assertEquals("auto", probe.getString("default"))
        // Первый пункт — auto, дальше все узлы: рабочему селектору probe не мешает.
        val probeNodes = probe.getJSONArray("outbounds")
        assertEquals("auto", probeNodes.getString(0))
        assertEquals(2, probeNodes.length())

        val rules = root.getJSONObject("route").getJSONArray("rules")
        val all = (0 until rules.length()).map { rules.getJSONObject(it) }
        val httpRule = all.first { it.has("inbound") }
        assertEquals("http-in", httpRule.getJSONArray("inbound").getString(0))
        assertEquals(SubscriptionParser.PROBE_OUTBOUND_TAG, httpRule.getString("outbound"))
        // Локальные подсети — мимо туннеля (важно для Split Tunneling EXCLUDE).
        val privateRule = all.first { it.optBoolean("ip_is_private", false) }
        assertEquals("direct", privateRule.getString("outbound"))
        assertEquals("proxy", root.getJSONObject("route").getString("final"))

        // v1.11: первым идёт правило-действие sniff, DNS забирает hijack-dns,
        // а специального outbound'а `dns-out` больше нет (его заменило действие).
        assertEquals("sniff", all[0].getString("action"))
        assertFalse("у sniff-правила не должно быть outbound", all[0].has("outbound"))
        assertEquals("dns", all[1].getString("protocol"))
        assertEquals("hijack-dns", all[1].getString("action"))
        val outboundTags = (0 until outbounds.length())
            .map { outbounds.getJSONObject(it).optString("tag") }
        assertFalse("outbound dns-out удалён в v1.11", "dns-out" in outboundTags)
        assertFalse("outbound block удалён в v1.11", "block" in outboundTags)
    }

    /**
     * Экономия батареи: группа `auto` не должна пинговать узлы каждые 3 минуты, когда
     * селектор `proxy` уже переведён на конкретный сервер (после выбора или скана Gemini).
     * `idle_timeout` усыпляет фоновые пинги, пока к `auto` снова не обратятся.
     */
    @Test
    fun urltestRefreshesRarelyAndSleepsWhenIdle() {
        val root = JSONObject(
            SubscriptionParser.fetchAndBuildConfig(
                listOf(
                    uri("type=tcp&security=tls&sni=example.com", remark = "DE-1 Berlin", port = 443),
                    uri("type=tcp&security=tls&sni=example.com", remark = "NL-1 Amsterdam", port = 8443)
                ).joinToString("\n")
            ).configJson
        )

        val urltest = root.getJSONArray("outbounds").getJSONObject(1)
        assertEquals("urltest", urltest.getString("type"))
        assertEquals("auto", urltest.getString("tag"))
        assertEquals("10m", urltest.getString("interval"))
        assertEquals("30m", urltest.getString("idle_timeout"))
        assertEquals("https://www.gstatic.com/generate_204", urltest.getString("url"))
        // Все узлы по-прежнему в группе: сон не должен сужать выбор серверов.
        assertEquals(2, urltest.getJSONArray("outbounds").length())
    }

    /**
     * sing-box отвергает конфиг целиком (`initialize outbound`), если `idle_timeout`
     * меньше `interval`: раньше было 5m < 10m и туннель не поднимался вообще.
     */
    @Test
    fun urltestIdleTimeoutIsNotShorterThanInterval() {
        val root = JSONObject(
            SubscriptionParser.fetchAndBuildConfig(
                uri("type=tcp&security=tls&sni=example.com", remark = "DE-1 Berlin")
            ).configJson
        )
        val urltest = root.getJSONArray("outbounds").getJSONObject(1)
        val interval = minutesOf(urltest.getString("interval"))
        val idleTimeout = minutesOf(urltest.getString("idle_timeout"))

        assertTrue(
            "idle_timeout ($idleTimeout м) не должен быть меньше interval ($interval м)",
            idleTimeout >= interval
        )
    }

    /** «10m» / «30m» → минуты: значения urltest всегда в минутах. */
    private fun minutesOf(value: String): Int = value.removeSuffix("m").toInt()

    @Test
    fun addsLocalDnsServerAndOutboundRule() {
        val dns = JSONObject(
            SubscriptionParser.fetchAndBuildConfig(
                uri("type=tcp&security=tls&sni=example.com", remark = "DE-2 Berlin")
            ).configJson
        ).getJSONObject("dns")

        val servers = dns.getJSONArray("servers")
        assertEquals(2, servers.length())
        val remote = servers.getJSONObject(0)
        assertEquals("remote", remote.getString("tag"))
        assertEquals("tcp://1.1.1.1", remote.getString("address"))
        assertEquals("proxy", remote.getString("detour"))
        // Домены прокси-серверов резолвит локальный резолвер напрямую: без DNS-loop.
        val local = servers.getJSONObject(1)
        assertEquals("local", local.getString("tag"))
        assertEquals("local", local.getString("address"))
        assertEquals("direct", local.getString("detour"))

        val rule = dns.getJSONArray("rules").getJSONObject(0)
        assertEquals("any", rule.getString("outbound"))
        assertEquals("local", rule.getString("server"))
    }

    @Test
    fun dnsGoesOverTcpButTunKeepsBareIp() {
        val dns = JSONObject(
            SubscriptionParser.fetchAndBuildConfig(
                uri("type=tcp&security=tls&sni=example.com", remark = "DE-2 Berlin")
            ).configJson
        ).getJSONObject("dns")

        // DNS поверх TCP: на части узлов UDP-релей сломан, и UDP/53 через proxy молчит.
        assertEquals("tcp://1.1.1.1", dns.getJSONArray("servers").getJSONObject(0).getString("address"))
        assertEquals("remote", dns.getString("final"))

        // AdGuard-режим — тот же формат, другой сервер.
        val adBlock = JSONObject(
            SubscriptionParser.fetchAndBuildConfig(
                uri("type=tcp&security=tls&sni=example.com", remark = "DE-3 Berlin"),
                adBlockDns = true
            ).configJson
        ).getJSONObject("dns")
        assertEquals(
            "tcp://94.140.14.14",
            adBlock.getJSONArray("servers").getJSONObject(0).getString("address")
        )

        // А в TUN уходят голые IP: Builder.addDnsServer() префикс tcp:// не принимает.
        assertEquals("1.1.1.1", SubscriptionParser.DEFAULT_DNS_ADDRESS)
        assertEquals("94.140.14.14", SubscriptionParser.ADGUARD_DNS_ADDRESS)
    }

    @Test
    fun dropsUnsupportedTransportsButKeepsHttpUpgrade() {
        // xhttp/splithttp/kcp/quic/h2 в sing-box v1.11.15 нет: такой узел молча ходил бы
        // обычным TCP, поэтому в конфиг он попадать не должен.
        val xhttp = uri(
            "type=xhttp&security=tls&sni=example.com",
            remark = "DE-2 Berlin",
            port = 25002
        )
        val split = uri(
            "type=splithttp&security=tls&sni=example.com",
            remark = "DE-5 Berlin",
            port = 25005
        )
        val trojanKcp = "trojan://pass@t.example.com:25003?sni=t.example.com&type=kcp#DE-3 Berlin"
        val valid = uri(
            "type=ws&security=tls&sni=example.com&path=%2Fws",
            remark = "DE-4 Berlin",
            port = 25004
        )

        val result = SubscriptionParser.fetchAndBuildConfig(
            listOf(xhttp, split, trojanKcp, valid).joinToString("\n")
        )

        assertEquals(1L, result.nodeCount.toLong())
        assertFalse(result.configJson.contains("25002"))
        assertFalse(result.configJson.contains("25005"))
        assertFalse(result.configJson.contains("25003"))
        assertTrue(result.configJson.contains("25004"))
    }

    @Test
    fun buildsHttpUpgradeTransportForVless() {
        // sing-box v1.11.15: {"type":"httpupgrade","host":…,"path":…}.
        val raw = uri(
            "type=httpupgrade&security=tls&sni=example.com&host=cdn.example.com&path=%2Fup",
            remark = "DE-1 Berlin"
        )
        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        val transport = proxy.getJSONObject("transport")
        assertEquals("httpupgrade", transport.getString("type"))
        assertEquals("cdn.example.com", transport.getString("host"))
        assertEquals("/up", transport.getString("path"))
        // httpupgrade живёт поверх TLS — tls-блок остаётся как у обычного vless.
        assertTrue(proxy.getJSONObject("tls").getBoolean("enabled"))
    }

    @Test
    fun dropsRealityWithBrokenShortId() {
        // Нечётная длина или не-hex символы в sid ломают конфиг sing-box целиком.
        val odd = uri("type=tcp&security=reality&sni=example.com&pbk=${realityKey()}&sid=abc")
        try {
            SubscriptionParser.fetchAndBuildConfig(odd)
            fail("Ожидалось IllegalStateException: нечётная длина short_id")
        } catch (e: IllegalStateException) {
        }

        val nonHex = uri(
            "type=tcp&security=reality&sni=example.com&pbk=${realityKey()}&sid=zz",
            remark = "DE-5 Berlin",
            port = 25011
        )
        try {
            SubscriptionParser.fetchAndBuildConfig(nonHex)
            fail("Ожидалось IllegalStateException: short_id не из hex")
        } catch (e: IllegalStateException) {
        }

        val ok = uri(
            "type=tcp&security=reality&sni=example.com&pbk=${realityKey()}&sid=abcd",
            remark = "DE-6 Berlin",
            port = 25012
        )
        assertEquals(1L, SubscriptionParser.fetchAndBuildConfig(ok).nodeCount.toLong())
    }

    @Test
    fun acceptsInsecureForVlessTlsOnly() {
        val tls = uri("type=tcp&security=tls&sni=example.com&insecure=1", remark = "DE-7 Berlin")
        val tlsNode = node(0, SubscriptionParser.fetchAndBuildConfig(tls).configJson)
        assertTrue(
            "insecure=1 должен попасть в tls",
            tlsNode.getJSONObject("tls").getBoolean("insecure")
        )

        // reality проверяет сертификат по public_key: insecure туда не переносим.
        val reality = uri(
            "type=tcp&security=reality&sni=example.com&pbk=${realityKey()}&sid=ab&insecure=1",
            remark = "DE-8 Berlin",
            port = 25021
        )
        val realityTls = node(0, SubscriptionParser.fetchAndBuildConfig(reality).configJson)
            .getJSONObject("tls")
        assertFalse(realityTls.has("insecure"))
    }

    // --- Мягкие квоты по странам и приоритет прямых ключей ---

    /**
     * Локальный HTTP-сервер подписки на голом [ServerSocket]: тесты не ходят в
     * интернет, а `com.sun.net.httpserver` недоступен в android.jar unit-тестов.
     */
    private fun serveSubscription(body: String): Pair<ServerSocket, String> {
        val socket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val payload = body.toByteArray(Charsets.UTF_8)
        val thread = Thread {
            try {
                while (!socket.isClosed) {
                    val client = socket.accept()
                    client.use { connection ->
                        val reader = connection.getInputStream().bufferedReader()
                        // Заголовки читаем до пустой строки: тело запроса GET отсутствует.
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val header = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: text/plain; charset=utf-8\r\n" +
                            "Content-Length: ${payload.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        val output = connection.getOutputStream()
                        output.write(header.toByteArray(Charsets.ISO_8859_1))
                        output.write(payload)
                        output.flush()
                    }
                }
            } catch (_: Exception) {
                // Сокет закрыли после теста — штатный выход.
            }
        }
        thread.isDaemon = true
        thread.start()
        return socket to "http://127.0.0.1:${socket.localPort}/sub"
    }

    /** Подписка из [count] узлов каждой страны (порядок стран сохраняется). */
    private fun subscriptionBody(pairs: List<Pair<String, Int>>, startPort: Int = 30_000): String {
        var port = startPort
        val lines = ArrayList<String>()
        for ((code, count) in pairs) {
            repeat(count) { index ->
                lines.add(
                    uri(
                        "type=tcp&security=tls&sni=example.com",
                        remark = "$code-$index Home",
                        port = port++
                    )
                )
            }
        }
        return lines.joinToString("\n")
    }

    @Test
    fun countryQuotaDoesNotLetOneCountryDisplaceOthers() {
        val (server, url) = serveSubscription(
            subscriptionBody(listOf("DE" to 25, "NL" to 10, "US" to 10))
        )
        try {
            val result = SubscriptionParser.fetchAndBuildConfig(url)

            // Германия в начале подписки не должна вытеснить NL и US.
            assertEquals(10, tagsWithCode(result, "NL").size)
            assertEquals(10, tagsWithCode(result, "US").size)
            // 25 DE не обрезаются до квоты 8: overflow добирается, пока есть место.
            assertEquals(25, tagsWithCode(result, "DE").size)
        } finally {
            server.close()
        }
    }

    @Test
    fun singleCountrySubscriptionOfFifteenNodesKeepsAllFifteen() {
        val (server, url) = serveSubscription(subscriptionBody(listOf("DE" to 15)))
        try {
            val result = SubscriptionParser.fetchAndBuildConfig(url)

            assertEquals(15L, result.nodeCount.toLong())
            assertEquals(15, tagsWithCode(result, "DE").size)
        } finally {
            server.close()
        }
    }

    @Test
    fun fallbackSubscriptionsAreNotMixedIntoWorkingUserSubscription() {
        // Своя подписка отдала узлы — бесплатные резервные качать и доливать нельзя:
        // иначе в списке серверов появились бы чужие узлы при рабочей своей ссылке.
        val (primaryServer, primaryUrl) = serveSubscription(subscriptionBody(listOf("DE" to 3)))
        val (fallbackServer, fallbackUrl) = serveSubscription(
            subscriptionBody(listOf("NL" to 5), startPort = 40_000)
        )
        try {
            val result = SubscriptionParser.fetchAndBuildConfig(
                primaryUrl,
                listOf(fallbackUrl)
            )

            assertEquals(3L, result.nodeCount.toLong())
            assertEquals(3, tagsWithCode(result, "DE").size)
            assertEquals(0, tagsWithCode(result, "NL").size)
        } finally {
            primaryServer.close()
            fallbackServer.close()
        }
    }

    @Test
    fun fallbackSubscriptionsAreUsedWhenUserSourcesGiveNoNodes() {
        // Своя ссылка недоступна: только тогда резервная подписка спасает запуск.
        val (fallbackServer, fallbackUrl) = serveSubscription(
            subscriptionBody(listOf("NL" to 4), startPort = 40_000)
        )
        try {
            val result = SubscriptionParser.fetchAndBuildConfig(
                "http://127.0.0.1:1/sub",
                listOf(fallbackUrl)
            )

            assertEquals(4L, result.nodeCount.toLong())
            assertEquals(4, tagsWithCode(result, "NL").size)
        } finally {
            fallbackServer.close()
        }
    }

    @Test
    fun tcpProberDropsDeadSubscriptionNodesAndKeepsDirectKeysAndUdp() {
        // Подписка: два живых DE (медленный и быстрый), мёртвый DE, мёртвый NL и tuic.
        // Прямой ключ пользователя (PL) — свой, его пробовать и выкидывать нельзя.
        val slow = uri(
            "type=tcp&security=tls&sni=example.com",
            remark = "DE-1 Slow Home",
            port = 31_001
        )
        val dead = uri(
            "type=tcp&security=tls&sni=example.com",
            remark = "DE-2 Dead Home",
            port = 31_002
        )
        val fast = uri(
            "type=tcp&security=tls&sni=example.com",
            remark = "DE-3 Fast Home",
            port = 31_003
        )
        val deadNl = uri(
            "type=tcp&security=tls&sni=example.com",
            remark = "NL-1 Dead Home",
            port = 31_004
        )
        val tuic = "tuic://$uuid:secret@tuic.example.com:9443" +
            "?congestion_control=bbr&alpn=h3#NL-2 Tuic Home"
        val direct = uri(
            "type=tcp&security=tls&sni=example.com",
            remark = "PL-1 Warsaw",
            port = 31_009
        )
        val (server, url) = serveSubscription(
            listOf(slow, dead, fast, deadNl, tuic).joinToString("\n")
        )
        val probedPorts = java.util.Collections.synchronizedList(ArrayList<Int>())
        try {
            val result = SubscriptionParser.fetchAndBuildConfig(
                listOf(direct, url).joinToString("\n"),
                tcpProber = { _, port, _ ->
                    probedPorts.add(port)
                    when (port) {
                        31_001 -> 300
                        31_003 -> 20
                        else -> -1
                    }
                }
            )

            // 1 прямой ключ + 2 живых DE + 1 tuic (QUIC не пробуется) = 4.
            assertEquals(4L, result.nodeCount.toLong())
            assertEquals("прямой ключ всегда первый", tagForPort(result, 31_009), result.nodeTags[0])
            assertEquals(2, tagsWithCode(result, "DE").size)
            assertEquals(1, tagsWithCode(result, "NL").size)
            // Живые узлы идут от быстрых к медленным.
            val tags = result.nodeTags.toList()
            assertTrue(
                "быстрый DE должен стоять выше медленного",
                tags.indexOf(tagForPort(result, 31_003)) < tags.indexOf(tagForPort(result, 31_001))
            )
            // Мёртвые узлы отсеяны, а свои ключи и QUIC-узлы не пробовались вовсе.
            val outbounds = JSONObject(result.configJson).getJSONArray("outbounds")
            val portsInConfig = (0 until outbounds.length())
                .map { outbounds.getJSONObject(it).optInt("server_port", -1) }
            assertFalse("мёртвый DE не должен попасть в конфиг", 31_002 in portsInConfig)
            assertFalse("мёртвый NL не должен попасть в конфиг", 31_004 in portsInConfig)
            assertTrue("прямой ключ не пробуется", 31_009 !in probedPorts)
            assertTrue("tuic ходит по QUIC и не пробуется", 9443 !in probedPorts)
        } finally {
            server.close()
        }
    }

    @Test
    fun withoutTcpProberNodesAreNotProbedAndStayInSubscriptionOrder() {
        // Дефолт `tcpProber = null`: юнит-тесты и оффлайн-разбор не ходят в сеть.
        val slow = uri(
            "type=tcp&security=tls&sni=example.com",
            remark = "DE-1 Slow Home",
            port = 32_001
        )
        val fast = uri(
            "type=tcp&security=tls&sni=example.com",
            remark = "DE-2 Fast Home",
            port = 32_002
        )
        val (server, url) = serveSubscription(listOf(slow, fast).joinToString("\n"))
        try {
            val result = SubscriptionParser.fetchAndBuildConfig(url)

            assertEquals(2L, result.nodeCount.toLong())
            assertTrue(
                "без пробы порядок подписки сохраняется",
                result.nodeTags.indexOf(tagForPort(result, 32_001)) <
                    result.nodeTags.indexOf(tagForPort(result, 32_002))
            )
        } finally {
            server.close()
        }
    }

    @Test
    fun directKeysGoFirstAndAreNotCutByCountryQuota() {
        val directDe = uri(
            "type=tcp&security=tls&sni=example.com",
            remark = "DE-personal",
            port = 10_001
        )
        val directNl = uri(
            "type=tcp&security=tls&sni=example.com",
            remark = "NL-personal",
            port = 10_002
        )
        val (server, url) = serveSubscription(subscriptionBody(listOf("DE" to 25)))
        try {
            val result = SubscriptionParser.fetchAndBuildConfig(
                listOf(directDe, directNl, url).joinToString("\n")
            )

            assertEquals(27L, result.nodeCount.toLong())
            assertEquals(tagForPort(result, 10_001), result.nodeTags[0])
            assertEquals(tagForPort(result, 10_002), result.nodeTags[1])
            // Квота на DE считает только узлы подписки: личные ключи уже в списке.
            assertEquals(26, tagsWithCode(result, "DE").size)
            assertEquals(1, tagsWithCode(result, "NL").size)
        } finally {
            server.close()
        }
    }

    @Test
    fun proxyFallbackErrorMentionsBothAttempts() {
        // Недоступный URL и недоступный локальный прокси: наружу — понятная причина.
        try {
            SubscriptionParser.fetchAndBuildConfig(
                "http://127.0.0.1:1/sub",
                httpProxyPassword = "secret",
                useLocalProxyFallback = true
            )
            fail("Ожидалась ошибка загрузки подписки")
        } catch (e: IllegalStateException) {
            assertTrue(
                "ошибка должна упоминать локальный прокси: ${e.message}",
                e.message.orEmpty().contains("прокси")
            )
        }
    }

    // --- vmess:// (формат v2rayN: base64-JSON) ---

    /** `vmess://base64(json)` в формате v2rayN: так его пишут панели подписок. */
    private fun vmessLink(
        ps: String = "🇩🇪 Germany",
        add: String = "vmess.example.com",
        port: Any = 443,
        id: String = uuid,
        aid: Any = 0,
        net: String = "ws",
        path: String = "/vm",
        host: String = "cdn.example.com",
        tls: String = "tls",
        sni: String = "vmess.example.com",
        scy: String = "auto",
        fp: String = "firefox"
    ): String {
        val json = JSONObject().apply {
            put("v", "2")
            put("ps", ps)
            put("add", add)
            put("port", port)
            put("id", id)
            put("aid", aid)
            put("scy", scy)
            put("net", net)
            put("type", "none")
            put("host", host)
            put("path", path)
            put("tls", tls)
            put("sni", sni)
            put("fp", fp)
        }
        val encoded = Base64.getEncoder().encodeToString(json.toString().toByteArray(Charsets.UTF_8))
        return "vmess://$encoded"
    }

    @Test
    fun parsesVmessWebSocketWithTlsAndCountryFromPs() {
        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(vmessLink()).configJson)

        assertEquals("vmess", proxy.getString("type"))
        assertEquals("vmess.example.com", proxy.getString("server"))
        assertEquals(443L, proxy.getInt("server_port").toLong())
        assertEquals(uuid, proxy.getString("uuid"))
        assertEquals("auto", proxy.getString("security"))
        assertEquals(0L, proxy.getInt("alter_id").toLong())
        val tls = proxy.getJSONObject("tls")
        assertTrue(tls.getBoolean("enabled"))
        assertEquals("vmess.example.com", tls.getString("server_name"))
        assertEquals("firefox", tls.getJSONObject("utls").getString("fingerprint"))
        val transport = proxy.getJSONObject("transport")
        assertEquals("ws", transport.getString("type"))
        assertEquals("/vm", transport.getString("path"))
        assertEquals("cdn.example.com", transport.getJSONObject("headers").getString("Host"))
        // Страна и флаг у vmess живут в `ps` внутри base64-JSON, а не после «#».
        assertTrue(proxy.getString("tag"), proxy.getString("tag").startsWith("DE-"))
    }

    @Test
    fun vmessAcceptsStringPortAndHttpUpgrade() {
        val raw = vmessLink(
            port = "8443",
            aid = "4",
            net = "httpupgrade",
            path = "/up",
            tls = "",
            sni = ""
        )
        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        // Панели пишут порт и числом, и строкой — обе формы должны работать.
        assertEquals(8443L, proxy.getInt("server_port").toLong())
        assertEquals(4L, proxy.getInt("alter_id").toLong())
        assertFalse("tls=пусто — TLS-блока быть не должно", proxy.has("tls"))
        val transport = proxy.getJSONObject("transport")
        assertEquals("httpupgrade", transport.getString("type"))
        assertEquals("cdn.example.com", transport.getString("host"))
        assertEquals("/up", transport.getString("path"))
    }

    @Test
    fun dropsVmessFromBlockedRegionAndUnsupportedTransport() {
        val ru = vmessLink(ps = "🇷🇺 Russia", add = "ru.example.com")
        val kcp = vmessLink(ps = "🇩🇪 Germany", add = "kcp.example.com", port = 25101, net = "kcp")
        val de = vmessLink(ps = "🇩🇪 Germany", add = "de.example.com", port = 25102)

        val result = SubscriptionParser.fetchAndBuildConfig(listOf(ru, kcp, de).joinToString("\n"))

        assertEquals(1L, result.nodeCount.toLong())
        assertEquals(1, tagsWithCode(result, "DE").size)
        assertFalse(result.configJson.contains("ru.example.com"))
        assertFalse(result.configJson.contains("kcp.example.com"))
        assertTrue(result.configJson.contains("de.example.com"))
    }

    @Test
    fun dropsVmessWithBrokenBase64WithoutCrashing() {
        val broken = "vmess://not-a-base64-json"
        val valid = vmessLink(ps = "PL-1 Warsaw", add = "pl.example.com")

        val result = SubscriptionParser.fetchAndBuildConfig(listOf(broken, valid).joinToString("\n"))

        assertEquals(1L, result.nodeCount.toLong())
        assertEquals(1, tagsWithCode(result, "PL").size)
    }

    // --- tuic:// (TUIC v5) ---

    @Test
    fun parsesTuicWithCongestionControlAndAlpn() {
        val raw = "tuic://$uuid:s3cret@tuic.example.com:443" +
            "?congestion_control=bbr&udp_relay_mode=native&alpn=h3&sni=edge.example.com" +
            "#DE-1 Berlin"

        val result = SubscriptionParser.fetchAndBuildConfig(raw)
        val proxy = node(0, result.configJson)

        assertEquals("tuic", proxy.getString("type"))
        assertEquals("tuic.example.com", proxy.getString("server"))
        assertEquals(443L, proxy.getInt("server_port").toLong())
        assertEquals(uuid, proxy.getString("uuid"))
        assertEquals("s3cret", proxy.getString("password"))
        assertEquals("bbr", proxy.getString("congestion_control"))
        assertEquals("native", proxy.getString("udp_relay_mode"))
        val tls = proxy.getJSONObject("tls")
        assertTrue(tls.getBoolean("enabled"))
        assertEquals("edge.example.com", tls.getString("server_name"))
        assertEquals("h3", tls.getJSONArray("alpn").getString(0))
        // QUIC-транспорты в sing-box uTLS не используют — блока быть не должно.
        assertFalse(tls.has("utls"))
        // QUIC уже транспорт: v2ray-транспорта у TUIC нет.
        assertFalse(proxy.has("transport"))
        // Страна берётся из комментария после «#».
        assertTrue(proxy.getString("tag"), proxy.getString("tag").startsWith("DE-"))
        assertStableTags(result)
    }

    @Test
    fun tuicFallsBackToBbrAndH3AndSkipsUnknownUdpRelay() {
        val raw = "tuic://$uuid:pass@tuic.example.com:8443?congestion_control=turbo" +
            "&udp_relay_mode=legacy#PL-2 Warsaw"

        val proxy = node(0, SubscriptionParser.fetchAndBuildConfig(raw).configJson)

        assertEquals("bbr", proxy.getString("congestion_control"))
        assertFalse("неизвестный udp_relay_mode не переносим", proxy.has("udp_relay_mode"))
        assertEquals("h3", proxy.getJSONObject("tls").getJSONArray("alpn").getString(0))
        // sni не задан — TLS-имя берётся из адреса сервера.
        assertEquals("tuic.example.com", proxy.getJSONObject("tls").getString("server_name"))
    }

    @Test
    fun extractsVmessAndTuicSourcesFromText() {
        val vmess = vmessLink(ps = "DE-1", add = "vm.example.com")
        val tuic = "tuic://$uuid:pass@tuic.example.com:443#DE-2"
        val text = "ключи: $vmess и $tuic — проверь"

        assertEquals(listOf(vmess, tuic), SubscriptionParser.extractSources(text))
    }

    // --- Строгая валидация узлов: мусорный ключ не должен ронять конфиг ---

    /**
     * UUID у VLESS/VMess/TUIC обязан быть формата `8-4-4-4-12`: с мусорным `id`
     * sing-box падает на `initialize outbound` уже после разбора конфига.
     */
    @Test
    fun dropsNodesWithMalformedUuid() {
        val badVless = uri(
            "type=tcp&security=tls&sni=example.com",
            remark = "DE-1 Berlin",
            port = 26001,
            id = "not-a-uuid"
        )
        val badVmess = vmessLink(ps = "DE-2 Berlin", add = "bad-uuid.example.com", id = "1234")
        val badTuic = "tuic://not-a-uuid:pass@bad-tuic.example.com:26003#DE-3 Berlin"
        val good = uri(
            "type=tcp&security=tls&sni=example.com",
            remark = "DE-4 Berlin",
            port = 26004
        )

        val result = SubscriptionParser.fetchAndBuildConfig(
            listOf(badVless, badVmess, badTuic, good).joinToString("\n")
        )

        assertEquals("остаться должен только узел с валидным UUID", 1L, result.nodeCount.toLong())
        assertFalse(result.configJson.contains("26001"))
        assertFalse(result.configJson.contains("bad-uuid.example.com"))
        assertFalse(result.configJson.contains("bad-tuic.example.com"))
        assertTrue(result.configJson.contains("26004"))
    }

    @Test
    fun rejectsVlessWithMalformedUuidOnly() {
        try {
            SubscriptionParser.fetchAndBuildConfig(
                uri("type=tcp&security=tls&sni=example.com", id = "deadbeef")
            )
            fail("Ожидалось IllegalStateException: id не является UUID")
        } catch (e: IllegalStateException) {
            assertTrue(e.message?.contains("VLESS") == true)
        }
    }

    /**
     * Trojan-Reality: sing-box понимает блок `reality` с 32-байтным `public_key`.
     * Без валидного ключа или с нечётным `short_id` конфиг не собирается вовсе,
     * поэтому такие узлы отбрасываются на разборе.
     */
    @Test
    fun buildsTrojanRealityOnlyWithValidKeyAndShortId() {
        val valid = "trojan://pass@t.example.com:443" +
            "?security=reality&sni=t.example.com&pbk=${realityKey()}&sid=abcd#DE-1 Berlin"
        val reality = node(0, SubscriptionParser.fetchAndBuildConfig(valid).configJson)
            .getJSONObject("tls").getJSONObject("reality")
        assertTrue(reality.getBoolean("enabled"))
        assertEquals(realityKey(), reality.getString("public_key"))
        assertEquals("abcd", reality.getString("short_id"))

        val badKey = "trojan://pass@bad-key.example.com:443" +
            "?security=reality&sni=bad-key.example.com&pbk=short&sid=ab#DE-2 Berlin"
        val brokenSid = "trojan://pass@bad-sid.example.com:443" +
            "?security=reality&sni=bad-sid.example.com&pbk=${realityKey()}&sid=abc#DE-3 Berlin"
        val ok = "trojan://pass@ok.example.com:443?sni=ok.example.com#DE-4 Berlin"

        val result = SubscriptionParser.fetchAndBuildConfig(
            listOf(badKey, brokenSid, ok).joinToString("\n")
        )

        assertEquals(1L, result.nodeCount.toLong())
        assertFalse(result.configJson.contains("bad-key.example.com"))
        assertFalse(result.configJson.contains("bad-sid.example.com"))
        assertTrue(result.configJson.contains("ok.example.com"))
    }

    /**
     * TUIC v5: sing-box понимает только `h3`/`h2`/`http/1.1`, работает поверх HTTP/3
     * и требует непустые uuid/password/server_name. Остальное — ошибка `initialize outbound`.
     */
    @Test
    fun tuicValidatesUuidPasswordAndAlpn() {
        try {
            SubscriptionParser.fetchAndBuildConfig(
                "tuic://not-a-uuid:pass@bad.example.com:443#DE-1 Berlin"
            )
            fail("Ожидалось IllegalStateException: uuid не является UUID")
        } catch (e: IllegalStateException) {
        }
        try {
            SubscriptionParser.fetchAndBuildConfig(
                "tuic://$uuid@nopass.example.com:443#DE-2 Berlin"
            )
            fail("Ожидалось IllegalStateException: пустой пароль TUIC")
        } catch (e: IllegalStateException) {
        }

        // ALPN h2 без h3: TUIC работает только поверх HTTP/3 — подставляем h3.
        val onlyH2 = "tuic://$uuid:pass@h2.example.com:443?alpn=h2#PL-1 Warsaw"
        val h2Tls = node(0, SubscriptionParser.fetchAndBuildConfig(onlyH2).configJson)
            .getJSONObject("tls").getJSONArray("alpn")
        assertEquals(1, h2Tls.length())
        assertEquals("h3", h2Tls.getString(0))

        // Известные значения сохраняются в порядке ссылки, мусор — отбрасывается.
        val mixed = "tuic://$uuid:pass@mix.example.com:443?alpn=h3,h2,spdy#NL-1 Amsterdam"
        val mixedTls = node(0, SubscriptionParser.fetchAndBuildConfig(mixed).configJson)
            .getJSONObject("tls").getJSONArray("alpn")
        assertEquals(2, mixedTls.length())
        assertEquals("h3", mixedTls.getString(0))
        assertEquals("h2", mixedTls.getString(1))
    }

    // --- Локальный прокси: пароль http-in и DNS для проб ---

    /**
     * Пароль `http-in` в конфиге обязан совпадать с тем, что шлёт сканер проб:
     * иначе каждая проба получает `HTTP 407`, а узлы остаются непроверенными.
     */
    @Test
    fun ensureLocalProxyPasswordFixesStaleConfigPassword() {
        val built = SubscriptionParser.fetchAndBuildConfig(
            uri("type=tcp&security=tls&sni=example.com"),
            httpProxyPassword = "old"
        ).configJson
        assertEquals("old", SubscriptionParser.localProxyPasswordOf(built))

        val patched = SubscriptionParser.ensureLocalProxyPassword(built, "new")
        assertEquals("new", SubscriptionParser.localProxyPasswordOf(patched))
        // Идемпотентность: при совпадении пароля строка не пересобирается.
        assertTrue(
            "совпадающий пароль не должен менять конфиг",
            patched === SubscriptionParser.ensureLocalProxyPassword(patched, "new")
        )
    }

    @Test
    fun ensureLocalProxyPasswordAddsUsersToLegacyConfig() {
        // Старый кэш конфига без авторизации: прокси поднимался «открытым».
        val legacy = SubscriptionParser.fetchAndBuildConfig(
            uri("type=tcp&security=tls&sni=example.com")
        ).configJson
        assertNull(SubscriptionParser.localProxyPasswordOf(legacy))

        val fixed = SubscriptionParser.ensureLocalProxyPassword(legacy, "p")
        assertEquals("p", SubscriptionParser.localProxyPasswordOf(fixed))
    }

    /**
     * DNS для `http-in` не должен зависеть от рабочего (возможно мёртвого) `proxy`:
     * иначе проба живого узла в селекторе `probe` ждала бы DNS от мёртвого узла.
     */
    @Test
    fun probeDnsResolvesLocallyWithoutWaitingForProxy() {
        val dns = JSONObject(
            SubscriptionParser.fetchAndBuildConfig(
                uri("type=tcp&security=tls&sni=example.com")
            ).configJson
        ).getJSONObject("dns")

        val remote = dns.getJSONArray("servers").getJSONObject(0)
        assertEquals("remote", remote.getString("tag"))
        assertEquals("Через мёртвый proxy идут только обычные запросы", "proxy", remote.getString("detour"))

        val rules = dns.getJSONArray("rules")
        var anyLocal = false
        var httpInLocal = false
        for (index in 0 until rules.length()) {
            val rule = rules.getJSONObject(index)
            if (rule.optString("server") != "local") continue
            if (rule.optString("outbound") == "any") anyLocal = true
            val inbound = rule.optJSONArray("inbound") ?: continue
            for (i in 0 until inbound.length()) {
                if (inbound.getString(i) == "http-in") httpInLocal = true
            }
        }
        assertTrue("все DNS-запросы идут напрямую сервером local", anyLocal)
        assertTrue("у http-in есть явное правило на local", httpInLocal)
    }

    // --- Слоты проб: параллельный скан Gemini ---

    /**
     * Четыре независимых слота: у каждого свой `probe`-селектор, свой `http`-вход на
     * порту 2080..2083 и правило «вход → селектор своего слота».
     *
     * Без этого параллельный скан не сможет проверять узлы одновременно: воркеры
     * переключали бы один селектор друг у друга, а пробы стояли бы в одной очереди.
     */
    @Test
    fun buildsFourProbeSlotsWithOwnPortsAndRoutes() {
        val result = SubscriptionParser.fetchAndBuildConfig(
            uri("type=tcp&security=tls&sni=example.com"),
            httpProxyPassword = "s3cret"
        )
        val root = JSONObject(result.configJson)

        val expectedTags = (0 until SubscriptionParser.PROBE_SLOT_COUNT)
            .map { SubscriptionParser.probeOutboundTag(it) }
        val expectedInbounds = (0 until SubscriptionParser.PROBE_SLOT_COUNT)
            .map { SubscriptionParser.probeInboundTag(it) }
        val expectedPorts = (0 until SubscriptionParser.PROBE_SLOT_COUNT)
            .map { SubscriptionParser.probeProxyPort(it) }
        assertEquals(listOf("probe", "probe-1", "probe-2", "probe-3"), expectedTags)
        assertEquals(listOf("http-in", "http-in-1", "http-in-2", "http-in-3"), expectedInbounds)
        assertEquals(listOf(2080, 2081, 2082, 2083), expectedPorts)

        // Селекторы слотов: каждый содержит auto и все узлы, default = auto.
        val outbounds = root.getJSONArray("outbounds")
        val selectors = ArrayList<JSONObject>()
        for (i in 0 until outbounds.length()) {
            val outbound = outbounds.getJSONObject(i)
            if (outbound.optString("type") == "selector") selectors.add(outbound)
        }
        assertEquals("proxy + 4 слота проб", 1 + SubscriptionParser.PROBE_SLOT_COUNT, selectors.size)
        assertEquals("proxy", selectors.first().getString("tag"))
        assertEquals(expectedTags, selectors.drop(1).map { it.getString("tag") })
        for (selector in selectors.drop(1)) {
            assertEquals("auto", selector.getString("default"))
            val group = selector.getJSONArray("outbounds")
            assertEquals("auto", group.getString(0))
            assertEquals(result.nodeTags, (1 until group.length()).map { group.getString(it) })
        }

        // HTTP-входы: порты 2080..2083 с одинаковым паролем.
        val inbounds = root.getJSONArray("inbounds")
        val httpInbounds = ArrayList<JSONObject>()
        for (i in 0 until inbounds.length()) {
            val inbound = inbounds.getJSONObject(i)
            if (inbound.optString("type") == "http") httpInbounds.add(inbound)
        }
        assertEquals(expectedInbounds, httpInbounds.map { it.getString("tag") })
        assertEquals(expectedPorts, httpInbounds.map { it.getInt("listen_port") })
        for (inbound in httpInbounds) {
            assertEquals("127.0.0.1", inbound.getString("listen"))
            val user = inbound.getJSONArray("users").getJSONObject(0)
            assertEquals(SubscriptionParser.LOCAL_PROXY_USER, user.getString("username"))
            assertEquals("s3cret", user.getString("password"))
        }

        // DNS: все входы слотов резолвятся напрямую сервером local.
        val dnsRules = root.getJSONObject("dns").getJSONArray("rules")
        val localInbounds = linkedSetOf<String>()
        for (i in 0 until dnsRules.length()) {
            val rule = dnsRules.getJSONObject(i)
            if (rule.optString("server") != "local") continue
            val inbound = rule.optJSONArray("inbound") ?: continue
            for (j in 0 until inbound.length()) localInbounds.add(inbound.getString(j))
        }
        assertEquals(expectedInbounds.toSet(), localInbounds)

        // Маршрут: вход слота ходит строго через селектор этого же слота.
        val routeRules = root.getJSONObject("route").getJSONArray("rules")
        val routes = HashMap<String, String>()
        for (i in 0 until routeRules.length()) {
            val rule = routeRules.getJSONObject(i)
            val inbound = rule.optJSONArray("inbound") ?: continue
            if (inbound.length() != 1) continue
            routes[inbound.getString(0)] = rule.getString("outbound")
        }
        for (slotIndex in 0 until SubscriptionParser.PROBE_SLOT_COUNT) {
            assertEquals(
                SubscriptionParser.probeOutboundTag(slotIndex),
                routes[SubscriptionParser.probeInboundTag(slotIndex)]
            )
        }
    }

    /**
     * Пароль синхронизируется на **всех** HTTP-входах: проба, пришедшая на 2081,
     * иначе получила бы `HTTP 407`, хотя на 2080 всё работает.
     */
    @Test
    fun ensureLocalProxyPasswordUpdatesEveryProbeInbound() {
        val stale = SubscriptionParser.fetchAndBuildConfig(
            uri("type=tcp&security=tls&sni=example.com"),
            httpProxyPassword = "old-pass"
        ).configJson
        assertEquals("old-pass", SubscriptionParser.localProxyPasswordOf(stale))

        val patched = SubscriptionParser.ensureLocalProxyPassword(stale, "new-pass")
        assertNotEquals("пароль изменился — конфиг должен быть пересобран", stale, patched)

        val inbounds = JSONObject(patched).getJSONArray("inbounds")
        var httpCount = 0
        for (i in 0 until inbounds.length()) {
            val inbound = inbounds.getJSONObject(i)
            if (inbound.optString("type") != "http") continue
            httpCount++
            assertEquals(
                "слот ${inbound.getString("tag")} должен получить новый пароль",
                "new-pass",
                inbound.getJSONArray("users").getJSONObject(0).getString("password")
            )
        }
        assertEquals(SubscriptionParser.PROBE_SLOT_COUNT, httpCount)
        assertEquals("new-pass", SubscriptionParser.localProxyPasswordOf(patched))

        // Идемпотентность: когда пароли уже совпадают, возвращается исходная ссылка.
        assertTrue(
            "совпадающие пароли не должны пересобирать конфиг",
            patched === SubscriptionParser.ensureLocalProxyPassword(patched, "new-pass")
        )
    }
}
