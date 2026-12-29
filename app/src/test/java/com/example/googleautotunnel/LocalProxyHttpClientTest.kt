package com.example.googleautotunnel

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Ручной `CONNECT`-туннель через локальный прокси: заголовок `Proxy-Authorization`
 * обязан уходить в первом же запросе, иначе `sing-box` (`http-in`) отвечает
 * `authentication failed, no Proxy-Authorization header` и рвёт сокет.
 *
 * Прокси эмулируется обычным [ServerSocket]: тесты не ходят в интернет и проверяют
 * ровно то, что ломало пробы Gemini — состав первого запроса и разбор ответа.
 */
class LocalProxyHttpClientTest {

    private companion object {
        /** Сколько сервер держит keep-alive сокет открытым после ответа. */
        const val KEEP_ALIVE_HOLD_MS = 6_000L
    }

    private data class ProxyRequest(
        val method: String,
        val target: String,
        val headers: Map<String, String>
    )

    private val servers = ArrayList<ServerSocket>()
    private val requests = CopyOnWriteArrayList<ProxyRequest>()
    private val clients = CopyOnWriteArrayList<Socket>()

    @After
    fun stopServers() {
        for (client in clients) {
            try {
                client.close()
            } catch (_: Exception) {
            }
        }
        for (server in servers) {
            try {
                server.close()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Поднимает «прокси» на 127.0.0.1 и отдаёт порт; ответ задаёт [responder].
     *
     * @param keepAlive `true` — сервер НЕ закрывает сокет после ответа (игнорирует
     *   `Connection: close`): так проверяется, что клиент заканчивает чтение по
     *   `Content-Length`/терминальному чанку, а не по EOF
     */
    private fun startProxy(keepAlive: Boolean = false, responder: (ProxyRequest) -> String): Int {
        val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        servers.add(socket)
        Thread {
            try {
                while (!socket.isClosed) {
                    val client = socket.accept()
                    clients.add(client)
                    try {
                        val reader = BufferedReader(
                            InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1)
                        )
                        val requestLine = reader.readLine() ?: continue
                        val parts = requestLine.split(' ')
                        val headers = LinkedHashMap<String, String>()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            val colon = line.indexOf(':')
                            if (colon > 0) {
                                headers[line.substring(0, colon).trim().lowercase()] =
                                    line.substring(colon + 1).trim()
                            }
                        }
                        val request = ProxyRequest(
                            method = parts.getOrElse(0) { "" },
                            target = parts.getOrElse(1) { "" },
                            headers = headers
                        )
                        requests.add(request)
                        val response = responder(request)
                        client.getOutputStream().apply {
                            write(response.toByteArray(Charsets.UTF_8))
                            flush()
                        }
                        if (keepAlive) {
                            // Сокет держим открытым: клиент не должен ждать EOF.
                            Thread.sleep(KEEP_ALIVE_HOLD_MS)
                        }
                    } catch (_: Exception) {
                    } finally {
                        if (!keepAlive) {
                            try {
                                client.close()
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true }.start()
        return socket.localPort
    }

    private fun response(
        code: Int,
        body: String = "",
        headers: Map<String, String> = emptyMap()
    ): String = buildString {
        append("HTTP/1.1 ").append(code).append(" X").append("\r\n")
        for ((name, value) in headers) append(name).append(": ").append(value).append("\r\n")
        append("Content-Length: ").append(body.toByteArray(Charsets.UTF_8).size).append("\r\n")
        append("Connection: close\r\n\r\n")
        append(body)
    }

    @Test
    fun connectCarriesProxyAuthorizationInFirstRequest() {
        val port = startProxy { response(407) }

        try {
            LocalProxyHttpClient.get(
                url = "https://gemini.google.com/app",
                proxyPort = port,
                proxyPassword = "s3cret",
                timeoutMs = 3_000
            )
            fail("Прокси ответил 407 — клиент обязан бросить IOException")
        } catch (e: IOException) {
            assertTrue("причина должна упоминать 407: ${e.message}", e.message.orEmpty().contains("407"))
        }

        val request = requests.first()
        assertEquals("CONNECT", request.method)
        assertEquals("gemini.google.com:443", request.target)
        assertEquals(
            "заголовок обязан быть в первом CONNECT-запросе",
            LocalProxyAuth.headerValue(SubscriptionParser.LOCAL_PROXY_USER, "s3cret"),
            request.headers["proxy-authorization"]
        )
    }

    @Test
    fun wrongPasswordGetsHttp407() {
        val expected = LocalProxyAuth.headerValue(SubscriptionParser.LOCAL_PROXY_USER, "right")
        val port = startProxy { request ->
            if (request.headers["proxy-authorization"] == expected) response(200, "ok")
            else response(407)
        }

        try {
            LocalProxyHttpClient.get(
                url = "https://gemini.google.com/app",
                proxyPort = port,
                proxyPassword = "wrong",
                timeoutMs = 2_000
            )
            fail("Неверный пароль прокси должен давать HTTP 407")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("407"))
        }
        assertEquals(
            LocalProxyAuth.headerValue(SubscriptionParser.LOCAL_PROXY_USER, "wrong"),
            requests.first().headers["proxy-authorization"]
        )
    }

    @Test
    fun emptyPasswordSendsNoAuthorizationHeader() {
        val port = startProxy { response(407) }

        try {
            LocalProxyHttpClient.get(
                url = "https://gemini.google.com/app",
                proxyPort = port,
                proxyPassword = "",
                timeoutMs = 2_000
            )
        } catch (_: IOException) {
        }

        assertNull(
            "без пароля заголовок не шлём: sing-box принял бы его за мусорные учётные данные",
            requests.first().headers["proxy-authorization"]
        )
    }

    @Test
    fun plainHttpGetSendsAbsoluteUriAndParsesBody() {
        val port = startProxy { response(200, "hello") }

        val result = LocalProxyHttpClient.get(
            url = "http://example.com/sub?token=1",
            proxyPort = port,
            proxyPassword = "p",
            timeoutMs = 3_000,
            headers = mapOf("User-Agent" to "GoogleAutoTunnel/1.0")
        )

        assertEquals(200, result.statusCode)
        assertEquals("hello", result.body)
        val request = requests.first()
        assertEquals("GET", request.method)
        assertEquals("http://example.com/sub?token=1", request.target)
        assertEquals("GoogleAutoTunnel/1.0", request.headers["user-agent"])
        assertEquals("identity", request.headers["accept-encoding"])
        assertEquals(
            LocalProxyAuth.headerValue(SubscriptionParser.LOCAL_PROXY_USER, "p"),
            request.headers["proxy-authorization"]
        )
    }

    @Test
    fun plainHttp407IsReportedAsIoError() {
        val port = startProxy { response(407) }

        try {
            LocalProxyHttpClient.get(
                url = "http://example.com/sub",
                proxyPort = port,
                proxyPassword = "p",
                timeoutMs = 2_000
            )
            fail("407 от прокси — это ошибка, а не тело ответа")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("407"))
        }
    }

    @Test
    fun redirectIsFollowedOnlyWhenAsked() {
        val port = startProxy { request ->
            if (request.target.endsWith("/start")) {
                response(302, headers = mapOf("Location" to "/final"))
            } else {
                response(200, "done")
            }
        }

        val notFollowed = LocalProxyHttpClient.get(
            url = "http://example.com/start",
            proxyPort = port,
            proxyPassword = "p",
            timeoutMs = 3_000,
            followRedirects = false
        )
        assertEquals(302, notFollowed.statusCode)
        assertEquals("/final", notFollowed.location)

        val followed = LocalProxyHttpClient.get(
            url = "http://example.com/start",
            proxyPort = port,
            proxyPassword = "p",
            timeoutMs = 3_000,
            followRedirects = true
        )
        assertEquals(200, followed.statusCode)
        assertEquals("done", followed.body)
        assertTrue(
            "второй запрос должен идти уже на /final",
            requests.last().target.endsWith("/final")
        )
    }

    @Test
    fun chunkedBodyIsDecoded() {
        val port = startProxy {
            "HTTP/1.1 200 OK\r\n" +
                "Transfer-Encoding: chunked\r\n" +
                "Connection: close\r\n\r\n" +
                "5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n"
        }

        val result = LocalProxyHttpClient.get(
            url = "http://example.com/chunked",
            proxyPort = port,
            proxyPassword = "p",
            timeoutMs = 3_000
        )

        assertEquals(200, result.statusCode)
        assertEquals("hello world", result.body)
    }

    @Test
    fun bodyIsLimitedByMaxBodyBytes() {
        val port = startProxy { response(200, "0123456789") }

        val result = LocalProxyHttpClient.get(
            url = "http://example.com/big",
            proxyPort = port,
            proxyPassword = "p",
            timeoutMs = 3_000,
            maxBodyBytes = 4
        )

        assertEquals("0123", result.body)
    }

    /**
     * Сервер проигнорировал `Connection: close` (keep-alive): чтение обязано
     * закончиться по `Content-Length`, а не ждать EOF до `soTimeout`.
     */
    @Test
    fun contentLengthResponseDoesNotWaitForServerClose() {
        val port = startProxy(keepAlive = true) { response(200, "keep-alive body") }

        val started = System.currentTimeMillis()
        val result = LocalProxyHttpClient.get(
            url = "http://example.com/keep",
            proxyPort = port,
            proxyPassword = "p",
            timeoutMs = 4_000
        )
        val elapsed = System.currentTimeMillis() - started

        assertEquals("keep-alive body", result.body)
        assertTrue(
            "ответ с Content-Length не должен ждать закрытия сокета: $elapsed мс",
            elapsed < 2_000
        )
    }

    /** Chunked-ответ заканчивается терминальным чанком `0\r\n`, закрытия сокета нет. */
    @Test
    fun chunkedResponseEndsAtTerminalChunkWithoutServerClose() {
        val port = startProxy(keepAlive = true) {
            "HTTP/1.1 200 OK\r\n" +
                "Transfer-Encoding: chunked\r\n" +
                "Connection: keep-alive\r\n\r\n" +
                "5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n"
        }

        val started = System.currentTimeMillis()
        val result = LocalProxyHttpClient.get(
            url = "http://example.com/chunked",
            proxyPort = port,
            proxyPassword = "p",
            timeoutMs = 4_000
        )
        val elapsed = System.currentTimeMillis() - started

        assertEquals("hello world", result.body)
        assertTrue("chunked-ответ заканчивается на 0\\r\\n: $elapsed мс", elapsed < 2_000)
    }

    /** Ответ без длины и без chunked по-прежнему читается до EOF. */
    @Test
    fun bodyWithoutLengthIsReadUntilServerClose() {
        val port = startProxy {
            "HTTP/1.1 200 OK\r\nConnection: close\r\n\r\nuntil-eof"
        }

        val result = LocalProxyHttpClient.get(
            url = "http://example.com/eof",
            proxyPort = port,
            proxyPassword = "p",
            timeoutMs = 3_000
        )

        assertEquals("until-eof", result.body)
    }
}
