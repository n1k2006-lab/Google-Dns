package com.example.googleautotunnel

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Единый клиент локального Clash API (`127.0.0.1:9090`), общий для сервиса и UI.
 *
 * Все соединения открываются строго с [Proxy.NO_PROXY], чтобы системный прокси
 * не перехватывал localhost. Разбор JSON вынесен в companion object без Android API —
 * покрывается JVM-тестами ([ClashApiClientTest]).
 */
class ClashApiClient(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val secretProvider: () -> String,
    private val onWarning: (message: String, error: Throwable?) -> Unit = { _, _ -> }
) {

    data class ProxiesResult(
        val proxies: JSONObject?,
        val error: String?
    )

    companion object {
        const val DEFAULT_BASE_URL = "http://${SubscriptionParser.CLASH_API_ADDRESS}"
        const val DEFAULT_HTTP_TIMEOUT_MS = 2_000

        /**
         * Таймаут одного замера задержки. На холодном Reality/TLS-рукопожатии и
         * мобильном интернете прежние 1.5 секунды помечали живые узлы мёртвыми.
         */
        const val DEFAULT_DELAY_TIMEOUT_MS = 3_000

        /** Параллельных замеров задержки: 8 потоков — 120 узлов пингуются заметно быстрее. */
        const val DEFAULT_DELAY_PARALLELISM = 8

        const val DEFAULT_DELAY_URL = "http://www.gstatic.com/generate_204"

        private val threadCounter = AtomicInteger(1)

        /** Фабрика для Android-компонентов: привязана к applicationContext и [AppLog]. */
        fun forContext(context: Context): ClashApiClient {
            val appContext = context.applicationContext
            return ClashApiClient(
                baseUrl = DEFAULT_BASE_URL,
                secretProvider = { Prefs.getClashSecret(appContext) },
                onWarning = { message, error -> AppLog.w("ClashApiClient", message, error) }
            )
        }

        /** Извлекает объект `proxies` из ответа `GET /proxies`. */
        fun parseProxies(json: String?): JSONObject? {
            if (json.isNullOrBlank()) return null
            return try {
                JSONObject(json).optJSONObject("proxies")
            } catch (_: Exception) {
                null
            }
        }

        /** Текущий активный узел из `proxies` (`proxy` → `auto`); пустая строка, если ещё `auto`. */
        fun currentProxyNode(proxies: JSONObject): String {
            var current = proxies.optJSONObject("proxy")?.optString("now", "") ?: ""
            if (current == "auto") {
                current = proxies.optJSONObject("auto")?.optString("now", "") ?: ""
            }
            return if (current == "auto") "" else current
        }

        /** Последняя задержка из истории `urltest`; `-1`, если измерений ещё не было. */
        fun lastDelay(nodeObj: JSONObject?): Int {
            val history = nodeObj?.optJSONArray("history") ?: return -1
            if (history.length() == 0) return -1
            val delay = history.optJSONObject(history.length() - 1)?.optInt("delay", 0) ?: 0
            return if (delay > 0) delay else -1
        }

        /** Суммарный трафик (`uploadTotal` to `downloadTotal`) из ответа `GET /connections`. */
        fun parseTrafficTotals(json: String?): Pair<Long, Long>? {
            if (json.isNullOrBlank()) return null
            return try {
                val obj = JSONObject(json)
                obj.optLong("uploadTotal", 0L) to obj.optLong("downloadTotal", 0L)
            } catch (_: Exception) {
                null
            }
        }

        /**
         * Разбирает `GET /connections`.
         *
         * `null` — битый или пустой ответ (Clash API не поднялся). Валидный ответ без
         * соединений (`connections` отсутствует или `null`) даёт пустой список, а не
         * `null`: «ноль потоков» и «API недоступен» — разные состояния радара.
         */
        fun parseConnectionsSnapshot(json: String?): ConnectionsSnapshot? {
            if (json.isNullOrBlank()) return null
            return try {
                val root = JSONObject(json)
                val array = root.optJSONArray("connections")
                val count = array?.length() ?: 0
                val connections = ArrayList<RawConnection>(count)
                for (index in 0 until count) {
                    val item = array?.optJSONObject(index) ?: continue
                    val meta = item.optJSONObject("metadata")
                    val chainArray = item.optJSONArray("chains")
                    val chains = ArrayList<String>(chainArray?.length() ?: 0)
                    for (chainIndex in 0 until (chainArray?.length() ?: 0)) {
                        val tag = chainArray?.optString(chainIndex, "").orEmpty()
                        if (tag.isNotEmpty()) chains.add(tag)
                    }
                    connections.add(
                        RawConnection(
                            id = item.optString("id", ""),
                            host = meta?.optString("host", "").orEmpty(),
                            destinationIp = meta?.optString("destinationIP", "").orEmpty(),
                            // sing-box отдаёт порт строкой ("443"), прокси-совместимые
                            // реализации — числом: разбираем оба варианта безопасно.
                            destinationPort = (
                                when (val port = meta?.opt("destinationPort")) {
                                    is Number -> port.toInt()
                                    is String -> port.trim().toIntOrNull() ?: 0
                                    else -> 0
                                }
                            ).coerceIn(0, 65535),
                            network = meta?.optString("network", "").orEmpty(),
                            inboundType = meta?.optString("type", "").orEmpty(),
                            chains = chains,
                            rule = item.optString("rule", ""),
                            rulePayload = item.optString("rulePayload", ""),
                            uploadBytes = item.optLong("upload", 0L),
                            downloadBytes = item.optLong("download", 0L),
                            start = item.optString("start", "")
                        )
                    )
                }
                ConnectionsSnapshot(
                    uploadTotal = root.optLong("uploadTotal", 0L),
                    downloadTotal = root.optLong("downloadTotal", 0L),
                    connections = connections
                )
            } catch (_: Exception) {
                null
            }
        }

        /**
         * Рвёт HTTP-соединения «в полёте». `pool.shutdownNow()` прерывает потоки, но
         * блокирующее чтение в `HttpURLConnection` на interrupt не реагирует: без
         * `disconnect()` пинги висели до собственного таймаута и после «Стоп скан».
         */
        private fun disconnectAll(connections: MutableSet<HttpURLConnection>) {
            for (connection in connections) {
                try {
                    connection.disconnect()
                } catch (_: Exception) {
                }
            }
            connections.clear()
        }

        /** Задержка из ответа `GET /proxies/{name}/delay`; `-1`, если ответ пустой или `<= 0`. */
        fun parseDelay(json: String?): Int {
            if (json.isNullOrBlank()) return -1
            return try {
                val delay = JSONObject(json).optInt("delay", -1)
                if (delay > 0) delay else -1
            } catch (_: Exception) {
                -1
            }
        }

        /**
         * Собирает список серверов и текущий активный узел из объекта `proxies`.
         * Служебный пункт `"auto"` исключается.
         */
        fun extractServers(
            proxies: JSONObject,
            labelOf: (String) -> String
        ): Pair<List<ServerPickerModel.Server>, String> {
            val group = proxies.optJSONObject("proxy") ?: return emptyList<ServerPickerModel.Server>() to ""
            val all = group.optJSONArray("all") ?: return emptyList<ServerPickerModel.Server>() to ""
            val current = currentProxyNode(proxies)
            val servers = ArrayList<ServerPickerModel.Server>(all.length())
            for (index in 0 until all.length()) {
                val name = all.optString(index, "")
                if (name.isEmpty() || name == "auto") continue
                val delay = lastDelay(proxies.optJSONObject(name))
                servers.add(ServerPickerModel.Server(name, labelOf(name), delay))
            }
            return servers to current
        }
    }

    /**
     * Одно активное соединение из ответа `GET /connections` (Clash API sing-box).
     *
     * Все поля `metadata` (`host`, `destinationIP`, `destinationPort`, `network`,
     * `type`) лежат во вложенном объекте, а не в корне записи: поиск их в корне
     * оставлял радар без доменов и портов.
     *
     * Модель — вложенный класс самого клиента (идиома Kotlin: классы, объявленные
     * внутри `companion object`, не резолвятся через имя класса), а разбор живёт в
     * `companion object` рядом с остальными чистыми парсерами.
     */
    data class RawConnection(
        val id: String,
        val host: String,
        val destinationIp: String,
        val destinationPort: Int,
        val network: String,
        val inboundType: String,
        val chains: List<String>,
        val rule: String,
        val rulePayload: String,
        val uploadBytes: Long,
        val downloadBytes: Long,
        val start: String
    )

    /** Снимок `GET /connections`: суммарные счётчики и список живых потоков. */
    data class ConnectionsSnapshot(
        val uploadTotal: Long,
        val downloadTotal: Long,
        val connections: List<RawConnection>
    )

    private fun openConnection(path: String, timeoutMs: Int): HttpURLConnection {
        return (URL("$baseUrl$path").openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            val secret = secretProvider()
            if (secret.isNotEmpty()) {
                setRequestProperty("Authorization", "Bearer $secret")
            }
        }
    }

    fun get(path: String, timeoutMs: Int = DEFAULT_HTTP_TIMEOUT_MS): String? {
        var conn: HttpURLConnection? = null
        return try {
            val connection = openConnection(path, timeoutMs).apply {
                requestMethod = "GET"
            }
            conn = connection
            if (connection.responseCode in 200..299) {
                connection.inputStream.bufferedReader().use { it.readText() }
            } else {
                connection.errorStream?.close()
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    fun put(path: String, body: String, timeoutMs: Int = DEFAULT_HTTP_TIMEOUT_MS): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            val connection = openConnection(path, timeoutMs).apply {
                requestMethod = "PUT"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            conn = connection
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            stream?.close()
            code in 200..299
        } catch (e: Exception) {
            onWarning("Ошибка Clash API PUT $path", e)
            false
        } finally {
            conn?.disconnect()
        }
    }

    fun delete(path: String, timeoutMs: Int = DEFAULT_HTTP_TIMEOUT_MS): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            val connection = openConnection(path, timeoutMs).apply {
                requestMethod = "DELETE"
            }
            conn = connection
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            stream?.close()
            code in 200..299
        } catch (e: Exception) {
            onWarning("Ошибка Clash API DELETE $path", e)
            false
        } finally {
            conn?.disconnect()
        }
    }

    /** `GET /proxies` с текстом ошибки для UI-экрана списка серверов. */
    fun fetchProxiesResult(timeoutMs: Int = 2_500): ProxiesResult {
        var conn: HttpURLConnection? = null
        return try {
            val connection = openConnection("/proxies", timeoutMs).apply {
                requestMethod = "GET"
            }
            conn = connection
            val code = connection.responseCode
            if (code in 200..299) {
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val proxies = parseProxies(body)
                if (proxies != null) {
                    ProxiesResult(proxies, error = null)
                } else {
                    ProxiesResult(null, error = "Некорректный ответ Clash API")
                }
            } else {
                connection.errorStream?.close()
                ProxiesResult(null, error = "Clash API ответил $code")
            }
        } catch (e: Exception) {
            ProxiesResult(null, error = e.message ?: e::class.java.simpleName)
        } finally {
            conn?.disconnect()
        }
    }

    /** `GET /proxies` без текста ошибки — для фоновых операций сервиса. */
    fun fetchProxies(timeoutMs: Int = DEFAULT_HTTP_TIMEOUT_MS): JSONObject? =
        parseProxies(get("/proxies", timeoutMs))

    /** Текущий выбранный узел в селекторе `proxy` (или null, если API недоступен / узел не выбран). */
    fun currentSelectedNode(): String? {
        val proxies = fetchProxies() ?: return null
        return currentProxyNode(proxies).ifEmpty { null }
    }

    /** Переключает селектор [group] (например `proxy` или `probe`) на узел [node]. */
    fun selectProxy(group: String, node: String): Boolean {
        val encodedGroup = ClashApiPath.encodeSegment(group)
        val body = JSONObject().put("name", node).toString()
        return put("/proxies/$encodedGroup", body)
    }

    /** Закрывает все активные соединения в sing-box (`DELETE /connections`). */
    fun closeAllConnections(): Boolean = delete("/connections")

    /** Суммарный трафик (`uploadTotal` to `downloadTotal`) через `GET /connections`. */
    fun trafficTotals(): Pair<Long, Long>? = parseTrafficTotals(get("/connections"))

    /**
     * `GET /connections` целиком: суммарные счётчики и список потоков для радара.
     * `null` — Clash API не ответил (туннель ещё поднимается или выключен).
     */
    fun fetchConnectionsSnapshot(timeoutMs: Int = DEFAULT_HTTP_TIMEOUT_MS): ConnectionsSnapshot? =
        parseConnectionsSnapshot(get("/connections", timeoutMs))

    /**
     * Закрывает одно соединение (`DELETE /connections/{id}`).
     *
     * Пустой id сразу даёт `false`: без него запрос ушёл бы на `/connections/` и
     * закрыл ВСЕ потоки — sing-box считает такой путь командой «закрыть всё».
     */
    fun closeConnection(id: String): Boolean {
        if (id.isBlank()) return false
        return delete("/connections/${ClashApiPath.encodeSegment(id)}")
    }

    /**
     * Замеряет задержку узла [node] (мс); `-1`, если узел не ответил.
     *
     * @param activeConnections набор «в полёте»: [measureDelays] рвёт эти соединения
     *   при отмене, иначе блокирующий `responseCode` висел бы до таймаута
     */
    fun measureDelay(
        node: String,
        timeoutMs: Int = DEFAULT_DELAY_TIMEOUT_MS,
        activeConnections: MutableSet<HttpURLConnection>? = null
    ): Int {
        var conn: HttpURLConnection? = null
        return try {
            val encoded = ClashApiPath.encodeSegment(node)
            val httpTimeout = timeoutMs + 1_000
            // URL пробы уходит query-параметром: без кодирования `:`/`/` sing-box
            // получал обрезанный адрес и мерил задержку до совсем другого места.
            val probeUrl = URLEncoder.encode(DEFAULT_DELAY_URL, "UTF-8")
            val connection = openConnection(
                "/proxies/$encoded/delay?timeout=$timeoutMs&url=$probeUrl",
                httpTimeout
            ).apply {
                requestMethod = "GET"
            }
            conn = connection
            activeConnections?.add(connection)
            val code = connection.responseCode
            val body = if (code in 200..299) {
                connection.inputStream.bufferedReader().use { it.readText() }
            } else {
                connection.errorStream?.close()
                null
            }
            parseDelay(body)
        } catch (_: Exception) {
            -1
        } finally {
            if (conn != null) activeConnections?.remove(conn)
            conn?.disconnect()
        }
    }

    /**
     * Параллельный замер задержек с быстрой реакцией на отмену ([isCancelled] / прерывание потока).
     *
     * [onProgress] вызывается после каждого замера (счётчик [AtomicInteger] общий для пула):
     * список пингов «оживает» постепенно, а не после замера всех 120 узлов.
     */
    fun measureDelays(
        nodes: List<String>,
        timeoutMs: Int = DEFAULT_DELAY_TIMEOUT_MS,
        maxWaitMs: Long = 90_000L,
        parallelism: Int = DEFAULT_DELAY_PARALLELISM,
        isCancelled: () -> Boolean = { Thread.currentThread().isInterrupted },
        onProgress: ((node: String, delayMs: Int, completed: Int, total: Int) -> Unit)? = null
    ): Map<String, Int> {
        if (nodes.isEmpty() || isCancelled()) return emptyMap()
        val result = ConcurrentHashMap<String, Int>()
        val completed = AtomicInteger(0)
        val total = nodes.size
        // Соединения «в полёте»: при отмене их нужно рвать явно — interrupt не
        // прерывает блокирующий read в HttpURLConnection.
        val activeConnections: MutableSet<HttpURLConnection> = ConcurrentHashMap.newKeySet()
        val pool = Executors.newFixedThreadPool(parallelism.coerceAtLeast(1)) { runnable ->
            Thread(runnable, "clash-delay-${threadCounter.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
        try {
            for (node in nodes) {
                pool.execute {
                    if (!isCancelled() && !Thread.currentThread().isInterrupted) {
                        val delay = measureDelay(node, timeoutMs, activeConnections)
                        result[node] = delay
                        onProgress?.invoke(node, delay, completed.incrementAndGet(), total)
                    }
                }
            }
            pool.shutdown()
            val waitUntil = System.currentTimeMillis() + maxWaitMs.coerceAtLeast(1L)
            while (!pool.awaitTermination(250L, TimeUnit.MILLISECONDS)) {
                if (isCancelled() || Thread.currentThread().isInterrupted || System.currentTimeMillis() >= waitUntil) {
                    // Сначала рвём сокеты, потом будим пул: иначе зависшие запросы
                    // продолжали бы занимать потоки до собственного таймаута.
                    disconnectAll(activeConnections)
                    pool.shutdownNow()
                    break
                }
            }
        } catch (_: InterruptedException) {
            disconnectAll(activeConnections)
            pool.shutdownNow()
            Thread.currentThread().interrupt()
        } finally {
            disconnectAll(activeConnections)
            if (!pool.isTerminated) pool.shutdownNow()
        }
        return result
    }
}
