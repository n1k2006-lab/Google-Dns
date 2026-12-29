package com.example.googleautotunnel

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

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

    @Test
    fun defaultDelayTimeoutAndParallelismMatchFastMobileHandshake() {
        // Часть 8: на холодном Reality/TLS-хендшейке 1500 мс помечали живые узлы
        // мёртвыми — таймаут поднят до 3000 мс, параллельность — до 8.
        assertEquals(3_000, ClashApiClient.DEFAULT_DELAY_TIMEOUT_MS)
        assertEquals(8, ClashApiClient.DEFAULT_DELAY_PARALLELISM)
    }

    @Test
    fun measureDelaysDoesNotReportProgressForEmptyList() {
        val callbacks = AtomicInteger(0)
        val client = ClashApiClient(secretProvider = { "" })

        val result = client.measureDelays(
            nodes = emptyList(),
            onProgress = { _, _, _, _ -> callbacks.incrementAndGet() }
        )

        assertTrue(result.isEmpty())
        assertEquals("по пустому списку прогресс не отдаём", 0, callbacks.get())
    }

    @Test
    fun cancelledMeasureDelaysSkipsNetworkAndProgress() {
        val callbacks = AtomicInteger(0)
        // Порт 1 заведомо закрыт: если бы замер всё-таки пошёл, тест ловил бы таймаут.
        val client = ClashApiClient(baseUrl = "http://127.0.0.1:1", secretProvider = { "" })

        val result = client.measureDelays(
            nodes = listOf("DE-1", "US-2"),
            timeoutMs = 50,
            isCancelled = { true },
            onProgress = { _, _, _, _ -> callbacks.incrementAndGet() }
        )

        assertTrue("отменённый замер ничего не измеряет", result.isEmpty())
        assertEquals(0, callbacks.get())
    }

    /** URL пробы уходит закодированным: иначе sing-box получал обрезанный адрес. */
    @Test
    fun measureDelayEncodesProbeUrlAndReturnsParsedDelay() {
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val requestLines = CopyOnWriteArrayList<String>()
        Thread {
            try {
                server.accept().use { client ->
                    val reader = BufferedReader(
                        InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1)
                    )
                    requestLines.add(reader.readLine().orEmpty())
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val body = "{\"delay\":42}"
                    client.getOutputStream().apply {
                        write(
                            (
                                "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\n" +
                                    "Connection: close\r\n\r\n$body"
                                ).toByteArray(Charsets.UTF_8)
                        )
                        flush()
                    }
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true }.start()
        try {
            val api = ClashApiClient(
                baseUrl = "http://127.0.0.1:${server.localPort}",
                secretProvider = { "" }
            )

            assertEquals(42, api.measureDelay("DE-1", timeoutMs = 1_000))

            val line = requestLines.first()
            assertTrue(
                "имя узла кодируется как сегмент пути: $line",
                line.contains("/proxies/DE-1/delay")
            )
            assertTrue(
                "URL пробы обязан быть закодирован: $line",
                line.contains("url=http%3A%2F%2Fwww.gstatic.com%2Fgenerate_204")
            )
        } finally {
            try {
                server.close()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Отмена рвёт соединения: `shutdownNow()` не прерывает блокирующий `read`,
     * и без `disconnect()` список серверов висел бы до таймаута.
     */
    @Test
    fun cancelledMeasureDelaysDisconnectsBlockingRequests() {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val accepted = CopyOnWriteArrayList<Socket>()
        Thread {
            try {
                while (!server.isClosed) accepted.add(server.accept())
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true }.start()
        try {
            val api = ClashApiClient(
                baseUrl = "http://127.0.0.1:${server.localPort}",
                secretProvider = { "" }
            )
            val started = System.currentTimeMillis()

            val result = api.measureDelays(
                nodes = listOf("DE-1", "NL-2"),
                timeoutMs = 5_000,
                parallelism = 2,
                isCancelled = { System.currentTimeMillis() - started > 400L }
            )
            val elapsed = System.currentTimeMillis() - started

            assertTrue(
                "отмена обязана обрывать запросы, а не ждать таймаут: $elapsed мс",
                elapsed < 3_000
            )
            assertTrue("живых замеров быть не должно", result.values.all { it == -1 })
        } finally {
            try {
                server.close()
            } catch (_: Exception) {
            }
            accepted.forEach {
                try {
                    it.close()
                } catch (_: Exception) {
                }
            }
        }
    }
}
