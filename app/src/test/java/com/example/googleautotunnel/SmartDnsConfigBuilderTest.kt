package com.example.googleautotunnel

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Минимальный конфиг «Только Smart DNS»: без узлов и селекторов, но с bootstrap-резолвером,
 * IPv4-only стратегией и блокировкой QUIC.
 */
class SmartDnsConfigBuilderTest {

    /** Типы правил маршрута в порядке появления. */
    private fun routeProtocols(root: JSONObject): List<String> {
        val rules = root.getJSONObject("route").getJSONArray("rules")
        return (0 until rules.length()).map { rules.getJSONObject(it).getString("protocol") }
    }

    private fun outboundTags(root: JSONObject): Set<String> {
        val outbounds = root.getJSONArray("outbounds")
        return (0 until outbounds.length()).mapTo(LinkedHashSet()) {
            outbounds.getJSONObject(it).getString("tag")
        }
    }

    @Test
    fun dohConfigAddsBootstrapResolverAndNoProxyOutbounds() {
        val text = SmartDnsConfigBuilder.buildConfig("https://xbox-dns.ru/dns-query")
        val root = JSONObject(text)

        assertEquals("warn", root.getJSONObject("log").getString("level"))

        val dns = root.getJSONObject("dns")
        assertEquals("ipv4_only", dns.getString("strategy"))
        assertEquals("smart", dns.getString("final"))

        val servers = dns.getJSONArray("servers")
        assertEquals(2, servers.length())
        val smart = servers.getJSONObject(0)
        assertEquals("smart", smart.getString("tag"))
        assertEquals("https://xbox-dns.ru/dns-query", smart.getString("address"))
        assertEquals("direct", smart.getString("detour"))
        // Домен DoH-сервера разрешает bootstrap: иначе DNS-петля.
        assertEquals("bootstrap", smart.getString("address_resolver"))

        val bootstrap = servers.getJSONObject(1)
        assertEquals("bootstrap", bootstrap.getString("tag"))
        assertEquals(SmartDnsConfigBuilder.BOOTSTRAP_DNS_ADDRESS, bootstrap.getString("address"))
        assertEquals("direct", bootstrap.getString("detour"))

        val dnsRules = dns.getJSONArray("rules")
        assertEquals(1, dnsRules.length())
        assertEquals("bootstrap", dnsRules.getJSONObject(0).getString("server"))
        assertEquals("any", dnsRules.getJSONObject(0).getString("outbound"))

        val tun = root.getJSONArray("inbounds").getJSONObject(0)
        assertEquals("tun", tun.getString("type"))
        assertEquals("tun-in", tun.getString("tag"))
        assertEquals("172.19.0.1/30", tun.getString("inet4_address"))
        assertEquals("fdfe:dcba:9876::1/126", tun.getString("inet6_address"))
        assertEquals(1280, tun.getInt("mtu"))
        assertTrue(tun.getBoolean("auto_route"))
        assertEquals("gvisor", tun.getString("stack"))
        assertTrue(tun.getBoolean("sniff"))

        assertEquals(setOf("direct", "block", "dns-out"), outboundTags(root))
        assertEquals(listOf("dns", "quic"), routeProtocols(root))
        assertEquals("direct", root.getJSONObject("route").getString("final"))
        val routeRules = root.getJSONObject("route").getJSONArray("rules")
        assertEquals("dns-out", routeRules.getJSONObject(0).getString("outbound"))
        assertEquals("block", routeRules.getJSONObject(1).getString("outbound"))

        // В этом режиме не должно быть ни узлов, ни селекторов, ни локального прокси.
        for (forbidden in listOf("proxy", "urltest", "http-in", "probe")) {
            assertFalse("конфиг не должен содержать $forbidden", text.contains(forbidden))
        }
    }

    @Test
    fun dotConfigAlsoNeedsBootstrapResolver() {
        val root = JSONObject(SmartDnsConfigBuilder.buildConfig("tls://dns.malw.link"))
        val smart = root.getJSONObject("dns").getJSONArray("servers").getJSONObject(0)
        assertEquals("tls://dns.malw.link", smart.getString("address"))
        assertEquals("bootstrap", smart.getString("address_resolver"))
    }

    @Test
    fun ipv4UdpConfigHasNoAddressResolver() {
        val root = JSONObject(SmartDnsConfigBuilder.buildConfig("111.88.96.54"))
        val smart = root.getJSONObject("dns").getJSONArray("servers").getJSONObject(0)
        assertEquals("111.88.96.54", smart.getString("address"))
        assertFalse("IP-адрес резолвить не нужно", smart.has("address_resolver"))

        // Кастомный bootstrap-сервер попадает в конфиг как есть.
        val custom = JSONObject(
            SmartDnsConfigBuilder.buildConfig(
                dnsAddress = "tls://xbox-dns.ru",
                bootstrapDns = "9.9.9.9"
            )
        )
        assertEquals(
            "9.9.9.9",
            custom.getJSONObject("dns").getJSONArray("servers").getJSONObject(1).getString("address")
        )
    }

    @Test
    fun quicRuleCanBeDisabled() {
        val root = JSONObject(SmartDnsConfigBuilder.buildConfig("111.88.96.54", blockQuic = false))
        assertEquals(listOf("dns"), routeProtocols(root))
        val rules: JSONArray = root.getJSONObject("route").getJSONArray("rules")
        assertEquals(1, rules.length())
    }

    @Test
    fun secretIsWrittenIntoClashApi() {
        val root = JSONObject(
            SmartDnsConfigBuilder.buildConfig("111.88.96.54", clashSecret = "s3cret")
        )
        val clashApi = root.getJSONObject("experimental").getJSONObject("clash_api")
        assertEquals(SubscriptionParser.CLASH_API_ADDRESS, clashApi.getString("external_controller"))
        assertEquals("s3cret", clashApi.getString("secret"))

        // Без секрета ключа нет: пустая строка в конфиге не нужна.
        val open = JSONObject(SmartDnsConfigBuilder.buildConfig("111.88.96.54"))
        assertFalse(open.getJSONObject("experimental").getJSONObject("clash_api").has("secret"))
    }

    @Test
    fun invalidAddressThrows() {
        var error: IllegalArgumentException? = null
        try {
            SmartDnsConfigBuilder.buildConfig("http://example.com")
        } catch (e: IllegalArgumentException) {
            error = e
        }
        assertTrue("невалидный адрес должен падать с IllegalArgumentException", error != null)
        assertTrue(error!!.message!!.contains("Некорректный адрес Smart DNS"))
    }
}
