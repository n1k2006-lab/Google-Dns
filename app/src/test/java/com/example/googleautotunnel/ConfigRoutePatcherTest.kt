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
}
