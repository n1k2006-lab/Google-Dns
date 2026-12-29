package com.example.googleautotunnel

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Разбор адресов Smart DNS: пользователи копируют адрес из самых разных мест,
 * поэтому важно и то, что принимается, и то, что отбрасывается.
 */
class SmartDnsCatalogTest {

    private val udp = SmartDnsCatalog.SmartDnsProtocol.UDP
    private val doh = SmartDnsCatalog.SmartDnsProtocol.DOH
    private val dot = SmartDnsCatalog.SmartDnsProtocol.DOT

    @Test
    fun parsesUdpIpv4Addresses() {
        val plain = SmartDnsCatalog.parseAddress("111.88.96.54")
        assertEquals(udp, plain?.protocol)
        assertEquals("111.88.96.54", plain?.normalizedAddress)
        assertEquals("111.88.96.54", plain?.singBoxAddress)
        assertEquals("111.88.96.54", plain?.host)
        assertEquals(53, plain?.port)
        assertFalse(plain!!.requiresResolver)

        val customPort = SmartDnsCatalog.parseAddress("111.88.96.54:5353")
        assertEquals(udp, customPort?.protocol)
        assertEquals("udp://111.88.96.54:5353", customPort?.normalizedAddress)
        assertEquals("udp://111.88.96.54:5353", customPort?.singBoxAddress)
        assertEquals(5353, customPort?.port)

        // Явная схема с дефолтным портом схлопывается до голого IP.
        val explicit = SmartDnsCatalog.parseAddress("udp://1.1.1.1:53")
        assertEquals(udp, explicit?.protocol)
        assertEquals("1.1.1.1", explicit?.normalizedAddress)
        assertEquals("1.1.1.1", explicit?.singBoxAddress)
        assertFalse(explicit!!.requiresResolver)
    }

    @Test
    fun parsesDohAddressesAndResolverFlag() {
        val domain = SmartDnsCatalog.parseAddress("https://xbox-dns.ru/dns-query")
        assertEquals(doh, domain?.protocol)
        assertEquals("https://xbox-dns.ru/dns-query", domain?.normalizedAddress)
        assertEquals("https://xbox-dns.ru/dns-query", domain?.singBoxAddress)
        assertEquals("xbox-dns.ru", domain?.host)
        assertEquals(443, domain?.port)
        assertTrue(domain!!.requiresResolver)

        // DoH по IP резолвить нечего: bootstrap-сервер не нужен.
        val byIp = SmartDnsCatalog.parseAddress("https://1.1.1.1/dns-query")
        assertEquals(doh, byIp?.protocol)
        assertFalse(byIp!!.requiresResolver)

        // Схема и хост нормализуются в нижний регистр, путь сохраняется как есть.
        val upper = SmartDnsCatalog.parseAddress("HTTPS://Xbox-DNS.ru/dns-query")
        assertEquals("https://xbox-dns.ru/dns-query", upper?.normalizedAddress)
    }

    @Test
    fun dohWithoutPathNormalizesToDnsQuery() {
        // Пользователь копирует и `https://xbox-dns.ru`, и `https://xbox-dns.ru/dns-query`:
        // это один и тот же сервер, запись должна быть одна.
        for (raw in listOf("https://xbox-dns.ru", "https://xbox-dns.ru/")) {
            val parsed = SmartDnsCatalog.parseAddress(raw)
            assertEquals(doh, parsed?.protocol)
            assertEquals("https://xbox-dns.ru/dns-query", parsed?.normalizedAddress)
            assertEquals("https://xbox-dns.ru/dns-query", parsed?.singBoxAddress)
        }

        // Нестандартный путь и query задаёт владелец сервера — их не трогаем.
        assertEquals(
            "https://dns.example.com/resolve",
            SmartDnsCatalog.parseAddress("https://dns.example.com/resolve")?.normalizedAddress
        )
        assertEquals(
            "https://dns.example.com/dns-query?foo=1",
            SmartDnsCatalog.parseAddress("https://dns.example.com/dns-query?foo=1")
                ?.normalizedAddress
        )

        // `addEntry` считает такие адреса дублем одного сервера, а не второй записью.
        val base = listOf(SmartDnsCatalog.SmartDnsEntry("https://xbox-dns.ru/dns-query", "Xbox"))
        val duplicate = SmartDnsCatalog.addEntry(base, "https://xbox-dns.ru", null)
        assertEquals(1, duplicate!!.first.size)
        assertEquals("https://xbox-dns.ru/dns-query", duplicate.second.address)
    }

    @Test
    fun parsesDotAddressesIncludingBareHosts() {
        val tls = SmartDnsCatalog.parseAddress("tls://xbox-dns.ru")
        assertEquals(dot, tls?.protocol)
        assertEquals("tls://xbox-dns.ru", tls?.normalizedAddress)
        assertEquals(853, tls?.port)
        assertTrue(tls!!.requiresResolver)

        // Голый хост из настроек Android «Частная служба DNS».
        val bare = SmartDnsCatalog.parseAddress("xbox-dns.ru")
        assertEquals(dot, bare?.protocol)
        assertEquals("tls://xbox-dns.ru", bare?.normalizedAddress)
        assertEquals("tls://xbox-dns.ru", bare?.singBoxAddress)

        val bareWithPort = SmartDnsCatalog.parseAddress("dns.malw.link:853")
        assertEquals(dot, bareWithPort?.protocol)
        assertEquals("tls://dns.malw.link", bareWithPort?.normalizedAddress)
        assertEquals(853, bareWithPort?.port)

        val customPort = SmartDnsCatalog.parseAddress("dns.malw.link:1853")
        assertEquals("tls://dns.malw.link:1853", customPort?.normalizedAddress)
        assertEquals(1853, customPort?.port)
    }

    @Test
    fun rejectsGarbageAddresses() {
        assertNull("невалидный IPv4 не должен стать доменом", SmartDnsCatalog.parseAddress("999.1.1.1"))
        assertNull(SmartDnsCatalog.parseAddress("http://example.com"))
        assertNull(SmartDnsCatalog.parseAddress(""))
        assertNull(SmartDnsCatalog.parseAddress("   "))
        assertNull("пробел внутри строки", SmartDnsCatalog.parseAddress("tls://xbox-dns.ru 853"))
        assertNull("порт вне диапазона", SmartDnsCatalog.parseAddress("udp://1.1.1.1:70000"))
        assertNull(SmartDnsCatalog.parseAddress("https://xbox-dns.ru:99999/dns-query"))
        assertNull("домен без точки", SmartDnsCatalog.parseAddress("localhost"))
        assertNull("чужие символы", SmartDnsCatalog.parseAddress("не-сервер.рф"))
    }

    @Test
    fun entriesRoundTripThroughJson() {
        val defaults = SmartDnsCatalog.DEFAULT_ENTRIES
        assertEquals(5, defaults.size)
        assertTrue(defaults.all { it.builtIn })

        val text = SmartDnsCatalog.serializeEntries(defaults)
        val parsed = SmartDnsCatalog.parseEntries(text)
        assertEquals(defaults.map { it.address }, parsed.map { it.address })
        assertEquals(defaults.map { it.name }, parsed.map { it.name })
        assertTrue(parsed.all { it.builtIn })

        // Битый/пустой JSON — это «первый запуск»: отдаём пресеты, а не пустой список.
        assertEquals(defaults, SmartDnsCatalog.parseEntries(null))
        assertEquals(defaults, SmartDnsCatalog.parseEntries(""))
        assertEquals(defaults, SmartDnsCatalog.parseEntries("{не json"))
        assertEquals(defaults, SmartDnsCatalog.parseEntries("[]"))

        // Мусор и дубли внутри JSON отфильтровываются, адреса нормализуются.
        val raw = JSONArray()
            .put(JSONObject().put("address", "111.88.96.54:53").put("name", "Первый"))
            .put(JSONObject().put("address", "111.88.96.54").put("name", "Дубль"))
            .put(JSONObject().put("address", "мусор").put("name", "Мусор"))
            .put(JSONObject().put("address", "https://dns.malw.link/dns-query").put("name", ""))
            .toString()
        val mixed = SmartDnsCatalog.parseEntries(raw)
        assertEquals(2, mixed.size)
        assertEquals("111.88.96.54", mixed[0].address)
        assertEquals("Первый", mixed[0].name)
        // Пустое имя заменяется хостом.
        assertEquals("dns.malw.link", mixed[1].name)
        assertFalse(mixed[1].builtIn)
    }

    @Test
    fun addEntryNormalizesAndDoesNotDuplicate() {
        val base = listOf(SmartDnsCatalog.SmartDnsEntry("111.88.96.54", "Старый"))

        val duplicate = SmartDnsCatalog.addEntry(base, "111.88.96.54:53", "Новый")
        assertEquals(1, duplicate!!.first.size)
        assertEquals("Новый", duplicate.second.name)
        assertEquals("111.88.96.54", duplicate.second.address)

        // Пустое имя не стирает уже заданное.
        val keepName = SmartDnsCatalog.addEntry(base, "111.88.96.54", "  ")
        assertEquals("Старый", keepName!!.second.name)

        // Без имени подписью становится хост.
        val added = SmartDnsCatalog.addEntry(base, "dns.malw.link", null)
        assertEquals(2, added!!.first.size)
        assertEquals("dns.malw.link", added.second.name)
        assertEquals("tls://dns.malw.link", added.second.address)

        assertNull(SmartDnsCatalog.addEntry(base, "мусор", "Мусор"))
    }

    @Test
    fun removeEntryKeepsAtLeastOneEntry() {
        val two = listOf(
            SmartDnsCatalog.SmartDnsEntry("111.88.96.54", "Первый"),
            SmartDnsCatalog.SmartDnsEntry("tls://dns.malw.link", "Второй")
        )
        // Удаление по другому написанию того же адреса.
        val left = SmartDnsCatalog.removeEntry(two, "111.88.96.54:53")
        assertEquals(listOf("tls://dns.malw.link"), left!!.map { it.address })

        // Неизвестный адрес ничего не ломает.
        assertEquals(two, SmartDnsCatalog.removeEntry(two, "1.1.1.1"))

        // Последний сервер удалить нельзя: режим остался бы без DNS.
        assertNull(
            SmartDnsCatalog.removeEntry(
                listOf(SmartDnsCatalog.SmartDnsEntry("111.88.96.54", "Один")),
                "111.88.96.54"
            )
        )
    }

    @Test
    fun protocolLabelsMatchUi() {
        assertEquals("UDP", SmartDnsCatalog.protocolLabel(udp))
        assertEquals("DoH", SmartDnsCatalog.protocolLabel(doh))
        assertEquals("DoT", SmartDnsCatalog.protocolLabel(dot))
    }
}
