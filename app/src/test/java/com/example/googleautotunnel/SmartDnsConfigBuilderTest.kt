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

    /** Правила маршрута в порядке появления. */
    private fun routeRuleList(root: JSONObject): List<JSONObject> {
        val rules = root.getJSONObject("route").getJSONArray("rules")
        return (0 until rules.length()).map { rules.getJSONObject(it) }
    }

    /** Правила, у которых есть `protocol` (остальные матчатся по порту/inbound). */
    private fun routeProtocols(root: JSONObject): List<String> =
        routeRuleList(root).mapNotNull { if (it.has("protocol")) it.getString("protocol") else null }

    private fun strings(array: JSONArray): List<String> =
        (0 until array.length()).map { array.getString(it) }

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
        assertEquals(1500, tun.getInt("mtu"))
        assertTrue(tun.getBoolean("auto_route"))
        assertEquals("gvisor", tun.getString("stack"))
        assertTrue(tun.getBoolean("sniff"))

        assertEquals(setOf("direct", "block", "dns-out"), outboundTags(root))
        assertEquals(listOf("dns", "quic"), routeProtocols(root))
        assertEquals("direct", root.getJSONObject("route").getString("final"))
        val routeRules = routeRuleList(root)
        // 1. Основной перехват DNS по sniff-метке.
        assertEquals("dns-out", routeRules[0].getString("outbound"))
        // 2. Резерв: порт 53 из TUN уходит в dns-out, даже если sniff не пометил пакет.
        assertEquals(53, routeRules[1].getInt("port"))
        assertEquals("dns-out", routeRules[1].getString("outbound"))
        assertFalse("резервное правило не должно требовать sniff", routeRules[1].has("protocol"))
        // Свои запросы sing-box (bootstrap, DoH/DoT) приходят не из TUN: без inbound
        // правило заворачивало бы их в dns-out и получилась бы петля.
        assertEquals(listOf("tun-in"), strings(routeRules[1].getJSONArray("inbound")))
        // 3. Входящий DoT из TUN блокируется: иначе Android/приложение ходит на :853
        // мимо правил DNS, и Smart DNS обходится.
        assertEquals(853, routeRules[2].getInt("port"))
        assertEquals(listOf("tun-in"), strings(routeRules[2].getJSONArray("inbound")))
        assertEquals("block", routeRules[2].getString("outbound"))
        // 4-5. Браузерный DoH на :443 из TUN: по именам резолверов и по их адресам.
        assertEquals("block", routeRules[3].getString("outbound"))
        assertTrue(routeRules[3].has("domain"))
        assertEquals("block", routeRules[4].getString("outbound"))
        assertTrue(routeRules[4].has("ip_cidr"))
        // 6. Прямой IPv6 из TUN блокируется.
        assertEquals(6, routeRules[5].getInt("ip_version"))
        assertEquals("block", routeRules[5].getString("outbound"))
        // 7. QUIC (HTTP/3) блокируется, чтобы браузеры не обходили Smart DNS.
        assertEquals("quic", routeRules[6].getString("protocol"))
        assertEquals("block", routeRules[6].getString("outbound"))
        assertEquals(7, routeRules.size)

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
        val rules = routeRuleList(root)
        // Без QUIC остаются перехват по sniff, резерв порта 53, DoT, два DoH-правила
        // и блок IPv6.
        assertEquals(6, rules.size)
        assertEquals("dns-out", rules[1].getString("outbound"))
        assertEquals("block", rules[2].getString("outbound"))
        assertEquals(853, rules[2].getInt("port"))
    }

    /**
     * DoT (порт 853) из TUN обязан блокироваться: иначе «Частный DNS: Авто» или
     * приложение с собственной поддержкой DoT резолвит имена мимо Smart DNS.
     */
    @Test
    fun dotOnPort853FromTunIsBlocked() {
        val root = JSONObject(SmartDnsConfigBuilder.buildConfig("111.88.96.54"))

        val dotRule = routeRuleList(root).single { it.optInt("port", -1) == 853 }
        assertEquals("block", dotRule.getString("outbound"))
        // Ограничение только tun-in: собственные DoT-запросы sing-box (`tls://…`
        // через `detour: direct`) приходят не из TUN, их блокировать нельзя.
        assertEquals(listOf("tun-in"), strings(dotRule.getJSONArray("inbound")))
        assertFalse(dotRule.has("protocol"))
        assertFalse("правило не должно матчить внешние запросы по домену", dotRule.has("domain"))
        assertFalse(dotRule.has("domain_suffix"))
    }

    /** Резервный перехват порта 53 работает и без sniff-метки `protocol: dns`. */
    @Test
    fun port53IsCapturedEvenWithoutDnsSniffing() {
        val root = JSONObject(SmartDnsConfigBuilder.buildConfig("111.88.96.54"))

        val fallback = routeRuleList(root).single { it.optInt("port", -1) == 53 }
        assertEquals("dns-out", fallback.getString("outbound"))
        assertFalse("правило по порту не должно зависеть от sniff", fallback.has("protocol"))
        // Только tun-in: собственные запросы sing-box к bootstrap и DoH/DoT-серверам
        // идут не из TUN, и заворот их в dns-out замкнул бы петлю.
        assertEquals(listOf("tun-in"), strings(fallback.getJSONArray("inbound")))
    }

    /** Bootstrap ходит по TCP: перехват UDP/53 провайдером иначе ломает резолв DoH/DoT. */
    @Test
    fun bootstrapResolverUsesTcpDns() {
        assertEquals("tcp://1.1.1.1", SmartDnsConfigBuilder.BOOTSTRAP_DNS_ADDRESS)

        val root = JSONObject(SmartDnsConfigBuilder.buildConfig("tls://xbox-dns.ru"))
        val bootstrap = root.getJSONObject("dns").getJSONArray("servers").getJSONObject(1)
        assertEquals("tcp://1.1.1.1", bootstrap.getString("address"))
        assertEquals("direct", bootstrap.getString("detour"))
    }

    /** Браузерный DoH на :443 из TUN блокируется по именам резолверов и по их адресам. */
    @Test
    fun browserDohOn443FromTunIsBlocked() {
        val rules = routeRuleList(JSONObject(SmartDnsConfigBuilder.buildConfig("111.88.96.54")))

        val byDomain = rules.single { it.has("domain") }
        assertEquals(443, byDomain.getInt("port"))
        assertEquals("block", byDomain.getString("outbound"))
        assertEquals(listOf("tun-in"), strings(byDomain.getJSONArray("inbound")))
        val domains = strings(byDomain.getJSONArray("domain"))
        for (domain in listOf(
            "dns.google",
            "cloudflare-dns.com",
            "one.one.one.one",
            "mozilla.cloudflare-dns.com",
            "dns.quad9.net",
            "dns.adguard-dns.com"
        )) {
            assertTrue("в блок-лист DoH должен входить $domain", domain in domains)
        }

        val byIp = rules.single { it.has("ip_cidr") }
        assertEquals(443, byIp.getInt("port"))
        assertEquals("block", byIp.getString("outbound"))
        assertEquals(listOf("tun-in"), strings(byIp.getJSONArray("inbound")))
        assertEquals(
            listOf("8.8.8.8/32", "8.8.4.4/32", "1.1.1.1/32", "1.0.0.1/32"),
            strings(byIp.getJSONArray("ip_cidr"))
        )
    }

    /** Прямой IPv6 из TUN блокируется: захардкоженные адреса Google шли бы мимо прокси. */
    @Test
    fun ipv6TrafficFromTunIsBlocked() {
        val rule = routeRuleList(JSONObject(SmartDnsConfigBuilder.buildConfig("111.88.96.54")))
            .single { it.has("ip_version") }

        assertEquals(6, rule.getInt("ip_version"))
        assertEquals("block", rule.getString("outbound"))
        assertEquals(listOf("tun-in"), strings(rule.getJSONArray("inbound")))
        assertFalse("правило не должно ограничивать порт", rule.has("port"))
    }

    /** DNS VPN-интерфейса — peer-адрес нашего TUN, а не Cloudflare (у него есть DoT). */
    @Test
    fun tunDnsAddressIsVirtualAndNotCloudflare() {
        assertEquals("172.19.0.2", SmartDnsConfigBuilder.TUN_DNS_ADDRESS)
        assertTrue(
            "TUN DNS не должен совпадать с bootstrap-резолвером",
            SmartDnsConfigBuilder.TUN_DNS_ADDRESS != SmartDnsConfigBuilder.BOOTSTRAP_DNS_ADDRESS
        )
        // Адрес обязан быть в подсети tun-in 172.19.0.1/30, иначе пакеты уйдут мимо TUN.
        assertTrue(SmartDnsConfigBuilder.TUN_DNS_ADDRESS.startsWith("172.19.0."))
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
