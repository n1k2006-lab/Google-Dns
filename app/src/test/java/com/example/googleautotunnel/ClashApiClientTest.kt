package com.example.googleautotunnel

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Разбор ответов Clash API: список узлов, активный узел, история задержек и трафик.
 *
 * HTTP-часть требует живого sing-box, а чистые методы companion object проверяются
 * здесь: ошибка в разборе `proxies`/`history` раньше ломала пинги и список серверов.
 */
class ClashApiClientTest {

    @Test
    fun parseProxies_returnsNullForBlankOrBrokenJson() {
        assertNull(ClashApiClient.parseProxies(null))
        assertNull(ClashApiClient.parseProxies(""))
        assertNull(ClashApiClient.parseProxies("   "))
        assertNull(ClashApiClient.parseProxies("{not json"))
        assertNull("JSON без ключа proxies", ClashApiClient.parseProxies("""{"other":{"now":"DE-1"}}"""))

        val valid = ClashApiClient.parseProxies("""{"proxies":{"proxy":{"now":"DE-1"}}}""")
        assertEquals("DE-1", valid?.optJSONObject("proxy")?.optString("now"))
    }

    @Test
    fun currentProxyNode_resolvesAutoGroupAndIgnoresUnresolvedAuto() {
        val direct = JSONObject()
            .put("proxy", JSONObject().put("now", "DE-1"))
            .put("auto", JSONObject().put("now", "NL-2"))
        assertEquals("DE-1", ClashApiClient.currentProxyNode(direct))

        val viaAuto = JSONObject()
            .put("proxy", JSONObject().put("now", "auto"))
            .put("auto", JSONObject().put("now", "NL-2"))
        assertEquals("NL-2", ClashApiClient.currentProxyNode(viaAuto))

        val unresolved = JSONObject()
            .put("proxy", JSONObject().put("now", "auto"))
            .put("auto", JSONObject().put("now", "auto"))
        assertEquals("", ClashApiClient.currentProxyNode(unresolved))

        val emptyAuto = JSONObject()
            .put("proxy", JSONObject().put("now", "auto"))
            .put("auto", JSONObject())
        assertEquals("", ClashApiClient.currentProxyNode(emptyAuto))
    }

    @Test
    fun lastDelay_takesLastHistoryEntryAndTreatsZeroAsUnknown() {
        assertEquals("нет истории", -1, ClashApiClient.lastDelay(JSONObject().put("name", "DE-1")))
        assertEquals(
            "пустая история",
            -1,
            ClashApiClient.lastDelay(JSONObject().put("history", JSONArray()))
        )

        val zeroLast = JSONObject().put(
            "history",
            JSONArray()
                .put(JSONObject().put("delay", 120))
                .put(JSONObject().put("delay", 0))
        )
        assertEquals(-1, ClashApiClient.lastDelay(zeroLast))

        val history = JSONObject().put(
            "history",
            JSONArray()
                .put(JSONObject().put("delay", 120))
                .put(JSONObject().put("delay", 64))
        )
        assertEquals(64, ClashApiClient.lastDelay(history))
    }

    @Test
    fun parseTrafficTotals_readsUploadAndDownload() {
        assertEquals(
            1_024L to 2_048L,
            ClashApiClient.parseTrafficTotals("""{"uploadTotal":1024,"downloadTotal":2048}""")
        )
        assertNull(ClashApiClient.parseTrafficTotals("{broken"))
        assertNull(ClashApiClient.parseTrafficTotals(""))
    }

    @Test
    fun parseDelay_returnsPositiveOrMinusOne() {
        assertEquals(85, ClashApiClient.parseDelay("""{"delay":85}"""))
        assertEquals(-1, ClashApiClient.parseDelay("""{"delay":0}"""))
        assertEquals(-1, ClashApiClient.parseDelay("""{"message":"timeout"}"""))
        assertEquals(-1, ClashApiClient.parseDelay(null))
    }

    @Test
    fun extractServers_skipsAutoAndPreservesOrderAndDelays() {
        val proxies = JSONObject()
            .put(
                "proxy",
                JSONObject()
                    .put("now", "auto")
                    .put("all", JSONArray().put("auto").put("DE-1").put("NL-2"))
            )
            .put("auto", JSONObject().put("now", "NL-2"))
            .put(
                "DE-1",
                JSONObject().put("history", JSONArray().put(JSONObject().put("delay", 120)))
            )
            .put(
                "NL-2",
                JSONObject().put("history", JSONArray().put(JSONObject().put("delay", 64)))
            )

        val (servers, current) = ClashApiClient.extractServers(proxies) { name -> "🌍 $name" }

        assertEquals("NL-2", current)
        assertEquals(listOf("DE-1", "NL-2"), servers.map { it.name })
        assertEquals(listOf("🌍 DE-1", "🌍 NL-2"), servers.map { it.label })
        assertEquals(listOf(120, 64), servers.map { it.delayMs })
        assertTrue("служебный пункт auto не попадает в список", servers.none { it.name == "auto" })
    }
}
