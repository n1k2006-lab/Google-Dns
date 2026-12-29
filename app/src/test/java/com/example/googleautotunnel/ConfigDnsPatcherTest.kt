package com.example.googleautotunnel

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Подмена DNS в кэше конфига.
 *
 * Строковый `.replace()` менял **любое** совпадение адреса: если `1.1.1.1` попадал в
 * remark узла или в `sni`, конфиг после подмены становился невалидным и sing-box не
 * запускался. Теперь правится только `dns.servers[].address`, а повреждённый JSON
 * возвращается без изменений.
 */
class ConfigDnsPatcherTest {

    private val defaultDns = SubscriptionParser.DEFAULT_DNS_ADDRESS
    private val adGuardDns = SubscriptionParser.ADGUARD_DNS_ADDRESS

    private fun config(dnsAddress: String, remark: String = "DE-0"): String =
        JSONObject().apply {
            put("log", JSONObject().put("level", "warn"))
            put(
                "dns",
                JSONObject().put(
                    "servers",
                    org.json.JSONArray().put(
                        JSONObject().put("tag", "remote").put("address", dnsAddress)
                            .put("detour", "proxy")
                    )
                )
            )
            put(
                "outbounds",
                org.json.JSONArray().put(
                    JSONObject().put("type", "vless").put("tag", remark)
                        .put("server", "1.1.1.1")
                )
            )
        }.toString()

    private fun dnsAddressOf(json: String): String =
        JSONObject(json).getJSONObject("dns").getJSONArray("servers")
            .getJSONObject(0).getString("address")

    @Test
    fun adBlockReplacesOnlyDnsSection() {
        val patched = ConfigDnsPatcher.patch(
            config(defaultDns),
            defaultDns,
            adGuardDns,
            adBlock = true
        )

        assertEquals(adGuardDns, dnsAddressOf(patched))
        // Адрес в outbound (поле server) подменять нельзя: это уже другой конфиг.
        assertEquals(
            "1.1.1.1",
            JSONObject(patched).getJSONArray("outbounds").getJSONObject(0).getString("server")
        )
    }

    @Test
    fun disablingAdBlockRestoresDefaultDns() {
        val withAdGuard = config(adGuardDns)

        val patched = ConfigDnsPatcher.patch(withAdGuard, defaultDns, adGuardDns, adBlock = false)

        assertEquals(defaultDns, dnsAddressOf(patched))
    }

    @Test
    fun tcpSchemeIsPreservedWhenSwitchingBothWays() {
        // Новый конфиг: DNS поверх TCP (`tcp://1.1.1.1`). Схема обязана сохраниться.
        val tcpDefault = "tcp://$defaultDns"
        val tcpAdGuard = "tcp://$adGuardDns"

        val withAdGuard = ConfigDnsPatcher.patch(
            config(tcpDefault),
            defaultDns,
            adGuardDns,
            adBlock = true
        )
        assertEquals(tcpAdGuard, dnsAddressOf(withAdGuard))

        val restored = ConfigDnsPatcher.patch(withAdGuard, defaultDns, adGuardDns, adBlock = false)
        assertEquals(tcpDefault, dnsAddressOf(restored))
    }

    @Test
    fun bareIpAndTcpStringServerArePatchedInSameFormat() {
        // Старый кэш: голый IP остаётся голым.
        val bare = ConfigDnsPatcher.patch(config(defaultDns), defaultDns, adGuardDns, adBlock = true)
        assertEquals(adGuardDns, dnsAddressOf(bare))

        // Строковый сервер `tcp://…` получает новый адрес с той же схемой.
        val json = JSONObject().put(
            "dns",
            JSONObject().put("servers", org.json.JSONArray().put("tcp://$defaultDns"))
        ).toString()

        val patched = ConfigDnsPatcher.patch(json, defaultDns, adGuardDns, adBlock = true)

        assertEquals(
            "tcp://$adGuardDns",
            JSONObject(patched).getJSONObject("dns").getJSONArray("servers").getString(0)
        )
    }

    @Test
    fun localServerAndDohUrlsAreNotTouched() {
        val json = JSONObject().put(
            "dns",
            JSONObject().put(
                "servers",
                org.json.JSONArray().apply {
                    put(JSONObject().put("tag", "remote").put("address", "tcp://$defaultDns"))
                    put(JSONObject().put("tag", "local").put("address", "local"))
                    put(
                        JSONObject().put("tag", "doh")
                            .put("address", "https://$defaultDns/dns-query")
                    )
                }
            )
        ).toString()

        val servers = JSONObject(
            ConfigDnsPatcher.patch(json, defaultDns, adGuardDns, adBlock = true)
        ).getJSONObject("dns").getJSONArray("servers")

        assertEquals("tcp://$adGuardDns", servers.getJSONObject(0).getString("address"))
        assertEquals("local", servers.getJSONObject(1).getString("address"))
        // DoH-URL не совпадает целиком: подменять в нём путь/хост нельзя.
        assertEquals("https://$defaultDns/dns-query", servers.getJSONObject(2).getString("address"))
    }

    @Test
    fun stringServersArePatchedToo() {
        // sing-box допускает "servers": ["1.1.1.1"] — старый строковый вариант.
        val json = JSONObject().put(
            "dns",
            JSONObject().put("servers", org.json.JSONArray().put(defaultDns))
        ).toString()

        val patched = ConfigDnsPatcher.patch(json, defaultDns, adGuardDns, adBlock = true)

        assertEquals(
            adGuardDns,
            JSONObject(patched).getJSONObject("dns").getJSONArray("servers").getString(0)
        )
    }

    @Test
    fun brokenJsonIsReturnedAsIs() {
        val broken = "{\"dns\": {\"servers\": ["

        assertEquals(broken, ConfigDnsPatcher.patch(broken, defaultDns, adGuardDns, adBlock = true))
    }

    @Test
    fun configWithoutDnsSectionIsUntouched() {
        val json = JSONObject().put("log", JSONObject().put("level", "warn")).toString()

        val patched = ConfigDnsPatcher.patch(json, defaultDns, adGuardDns, adBlock = true)

        assertEquals(JSONObject(json).toString(), JSONObject(patched).toString())
    }

    @Test
    fun patchIsIdempotent() {
        val once = ConfigDnsPatcher.patch(config(defaultDns), defaultDns, adGuardDns, adBlock = true)
        val twice = ConfigDnsPatcher.patch(once, defaultDns, adGuardDns, adBlock = true)

        assertEquals(adGuardDns, dnsAddressOf(twice))
        assertEquals(JSONObject(once).toString(), JSONObject(twice).toString())
    }

    @Test
    fun remarkWithDnsAddressIsNotTouched() {
        // Именно на этом ломался строковый replace(): метка узла содержала адрес DNS.
        val json = config(defaultDns, remark = "1.1.1.1")

        val patched = ConfigDnsPatcher.patch(json, defaultDns, adGuardDns, adBlock = true)

        assertEquals(
            "1.1.1.1",
            JSONObject(patched).getJSONArray("outbounds").getJSONObject(0).getString("tag")
        )
        assertTrue(json != patched)
    }
}
