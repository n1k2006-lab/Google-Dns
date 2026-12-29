package com.example.googleautotunnel

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Обход локальных доменов в режиме Split Tunneling `EXCLUDE`.
 *
 * Раньше мимо VPN шли только приватные IP: локальные банки и госсервисы
 * заворачивались в туннель. Правило правится в готовом конфиге, поэтому галочка
 * не требует перекачивания подписок; проверяется идемпотентность и сохранность
 * остальных маршрутов (`dns`, `http-in`, `ip_is_private`).
 */
class ConfigRoutePatcherTest {

    private fun config(): String = JSONObject().apply {
        put("log", JSONObject().put("level", "warn"))
        put(
            "dns",
            JSONObject().apply {
                put(
                    "servers",
                    JSONArray().apply {
                        put(
                            JSONObject().put("tag", "remote")
                                .put("address", "tcp://1.1.1.1")
                                .put("detour", "proxy")
                        )
                        put(
                            JSONObject().put("tag", "local")
                                .put("address", "local")
                                .put("detour", "direct")
                        )
                    }
                )
                put(
                    "rules",
                    JSONArray().put(JSONObject().put("outbound", "any").put("server", "local"))
                )
                put("final", "remote")
            }
        )
        put(
            "route",
            JSONObject().apply {
                put(
                    "rules",
                    JSONArray().apply {
                        put(JSONObject().put("protocol", "dns").put("outbound", "dns-out"))
                        put(
                            JSONObject()
                                .put("inbound", JSONArray().put("http-in"))
                                .put("outbound", "probe")
                        )
                        put(JSONObject().put("ip_is_private", true).put("outbound", "direct"))
                    }
                )
                put("final", "proxy")
            }
        )
    }.toString()

    private fun rules(json: String): JSONArray =
        JSONObject(json).getJSONObject("route").getJSONArray("rules")

    private fun localDomainRules(json: String): List<JSONObject> =
        (0 until rules(json).length())
            .map { rules(json).getJSONObject(it) }
            .filter { it.optJSONArray("domain_suffix") != null }

    private fun dnsRules(json: String): JSONArray =
        JSONObject(json).getJSONObject("dns").getJSONArray("rules")

    /** Наши DNS-правила: локальные суффиксы и сервер `local`. */
    private fun localDnsRules(json: String): List<JSONObject> {
        val list = dnsRules(json)
        return (0 until list.length())
            .map { list.getJSONObject(it) }
            .filter { it.optString("server", "") == "local" && it.optJSONArray("domain_suffix") != null }
    }

    private fun suffixesOf(rule: JSONObject): List<String> {
        val suffixes = rule.getJSONArray("domain_suffix")
        return (0 until suffixes.length()).map { suffixes.getString(it) }
    }

    @Test
    fun addsLocalDomainRuleBeforePrivateIps() {
        val patched = ConfigRoutePatcher.patchLocalDomains(config(), bypassLocalDomains = true)

        val suffixes = localDomainRules(patched).single()
            .getJSONArray("domain_suffix")
        val values = (0 until suffixes.length()).map { suffixes.getString(it) }
        assertEquals(listOf(".ru", ".by", ".su", ".xn--p1ai"), values)
        assertEquals("direct", localDomainRules(patched).single().getString("outbound"))

        // Правило стоит после dns/http-in, но перед ip_is_private.
        val list = rules(patched)
        val localIndex = (0 until list.length()).first {
            list.getJSONObject(it).optJSONArray("domain_suffix") != null
        }
        val privateIndex = (0 until list.length()).first {
            list.getJSONObject(it).optBoolean("ip_is_private", false)
        }
        assertTrue(localIndex in 1 until privateIndex)
    }

    @Test
    fun patchingIsIdempotent() {
        val once = ConfigRoutePatcher.patchLocalDomains(config(), bypassLocalDomains = true)
        val twice = ConfigRoutePatcher.patchLocalDomains(once, bypassLocalDomains = true)

        assertEquals(1, localDomainRules(twice).size)
        assertEquals(JSONObject(once).toString(), JSONObject(twice).toString())
    }

    @Test
    fun disablingRemovesOnlyLocalDomainRule() {
        val enabled = ConfigRoutePatcher.patchLocalDomains(config(), bypassLocalDomains = true)

        val disabled = ConfigRoutePatcher.patchLocalDomains(enabled, bypassLocalDomains = false)

        assertTrue(localDomainRules(disabled).isEmpty())
        val list = rules(disabled)
        assertEquals(3, list.length())
        assertEquals("dns", list.getJSONObject(0).getString("protocol"))
        assertEquals("http-in", list.getJSONObject(1).getJSONArray("inbound").getString(0))
        assertTrue(list.getJSONObject(2).getBoolean("ip_is_private"))
    }

    @Test
    fun brokenOrEmptyJsonIsReturnedAsIs() {
        val broken = "{\"route\": {\"rules\": ["
        assertEquals(broken, ConfigRoutePatcher.patchLocalDomains(broken, bypassLocalDomains = true))
        assertEquals("", ConfigRoutePatcher.patchLocalDomains("", bypassLocalDomains = true))
    }

    @Test
    fun routeWithoutRulesGetsRuleOnlyWhenEnabled() {
        val json = JSONObject().put("route", JSONObject().put("final", "proxy")).toString()

        val disabled = ConfigRoutePatcher.patchLocalDomains(json, bypassLocalDomains = false)
        assertEquals(JSONObject(json).toString(), JSONObject(disabled).toString())

        val enabled = ConfigRoutePatcher.patchLocalDomains(json, bypassLocalDomains = true)
        assertEquals(1, localDomainRules(enabled).size)
    }

    @Test
    fun configWithoutRouteIsUntouched() {
        val json = JSONObject().put("log", JSONObject().put("level", "warn")).toString()

        val patched = ConfigRoutePatcher.patchLocalDomains(json, bypassLocalDomains = true)

        assertEquals(JSONObject(json).toString(), JSONObject(patched).toString())
        assertFalse(patched.contains("domain_suffix"))
    }

    /**
     * Локальные домены обязан резолвить сервер `tag: "local"`: иначе трафик идёт
     * напрямую, а адрес сайта всё равно спрашивается у `remote` через прокси.
     */
    @Test
    fun addsLocalDnsRuleForLocalResolver() {
        val patched = ConfigRoutePatcher.patchLocalDomains(config(), bypassLocalDomains = true)

        val dnsRule = localDnsRules(patched).single()
        assertEquals(
            listOf(".ru", ".by", ".su", ".xn--p1ai"),
            suffixesOf(dnsRule)
        )
        // Правило стоит первым: DNS-правила проверяются по порядку.
        val first = dnsRules(patched).getJSONObject(0)
        assertEquals("local", first.getString("server"))
        assertTrue("первым должно идти именно наше правило", first.has("domain_suffix"))
        // Общее правило резолва остаётся на месте.
        assertEquals(2, dnsRules(patched).length())
    }

    @Test
    fun disablingRemovesOnlyLocalDnsRule() {
        val enabled = ConfigRoutePatcher.patchLocalDomains(config(), bypassLocalDomains = true)

        val disabled = ConfigRoutePatcher.patchLocalDomains(enabled, bypassLocalDomains = false)

        assertTrue(localDnsRules(disabled).isEmpty())
        // Чужое правило `{"outbound":"any","server":"local"}` не трогаем.
        assertEquals(1, dnsRules(disabled).length())
        assertFalse(dnsRules(disabled).getJSONObject(0).has("domain_suffix"))
    }

    @Test
    fun dnsRuleIsIdempotent() {
        val once = ConfigRoutePatcher.patchLocalDomains(config(), bypassLocalDomains = true)
        val twice = ConfigRoutePatcher.patchLocalDomains(once, bypassLocalDomains = true)

        assertEquals(1, localDnsRules(twice).size)
        assertEquals(2, dnsRules(twice).length())
        assertEquals(JSONObject(once).toString(), JSONObject(twice).toString())
    }

    @Test
    fun dnsRuleIsNotAddedWithoutLocalServer() {
        val json = JSONObject().apply {
            put("route", JSONObject().put("rules", JSONArray()))
            put(
                "dns",
                JSONObject().apply {
                    put(
                        "servers",
                        JSONArray().put(
                            JSONObject().put("tag", "remote").put("address", "tcp://1.1.1.1")
                        )
                    )
                    put("rules", JSONArray())
                }
            )
        }.toString()

        val patched = ConfigRoutePatcher.patchLocalDomains(json, bypassLocalDomains = true)

        assertEquals("без сервера local правило не нужно", 0, dnsRules(patched).length())
    }
}
