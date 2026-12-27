package com.example.googleautotunnel

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * HTTP-клиент, который ходит через локальный прокси sing-box (`127.0.0.1:2080`)
 * своим `CONNECT`-туннелем.
 *
 * Зачем не `HttpURLConnection`: для `https://` он строит `CONNECT` сам и заголовок
 * `Proxy-Authorization`, выставленный через `setRequestProperty`, в первом запросе
 * не отправляет — ждёт `407` и только потом спрашивает пароль у глобального
 * `Authenticator`. `http-in` в sing-box на запрос без заголовка отвечает
 * `http: authentication failed, no Proxy-Authorization header` и рвёт сокет раньше,
 * чем сработает `Authenticator`, поэтому Android видел
 * `IOException: unexpected end of stream on null`, а все пробы Gemini падали за 1–2 мс.
 *
 * Здесь `CONNECT` (и `GET` для `http://`) пишется вручную обычным сокетом, поэтому
 * `Proxy-Authorization` уходит **в первом же пакете**. После ответа `200` сокет
 * оборачивается в `SSLSocket` с настоящим SNI и проверкой сертификата — как в
 * [SmartDnsProbe.probeGeminiOverIp].
 *
 * Класс не зависит от Android API — покрыт JVM-тестами ([LocalProxyHttpClientTest]).
 */
object LocalProxyHttpClient {

    private const val CRLF = "\r\n"

    /** Заголовки прокси/ответа больше 16 КБ не бывает: защита от «бесконечной» строки. */
    private const val MAX_HEADER_BYTES = 16 * 1024

    private const val MAX_BODY_BYTES = 64 * 1024

    /** Сколько раз читаем ответ прокси на `CONNECT`, прежде чем сдаться. */
    private const val CONNECT_READ_LIMIT = 8 * 1024

    private fun badRequest(message: String): IOException = IOException(message)

    /**
     * `GET` через локальный прокси.
     *
     * @param proxyPassword пароль `http-in` (см. [LocalProxyAuth]); пустой — без заголовка
     * @param headers дополнительные заголовки запроса (`User-Agent`, `Accept`, …)
     * @param followRedirects `false` — вернуть `3xx` и `Location` как есть (так
     *   [GeminiProbe.verdict] видит подмену региона), `true` — пройти по редиректу
     * @param maxBodyBytes лимит тела: подписки качаются крупнее проб
     * @throws IOException сетевая ошибка или `HTTP 407` от прокси
     */
    fun get(
        url: String,
        proxyHost: String = "127.0.0.1",
        proxyPort: Int = SubscriptionParser.LOCAL_PROXY_PORT,
        proxyUser: String = SubscriptionParser.LOCAL_PROXY_USER,
        proxyPassword: String = "",
        timeoutMs: Int = 5_000,
        headers: Map<String, String> = emptyMap(),
        followRedirects: Boolean = true,
        maxRedirects: Int = 5,
        maxBodyBytes: Int = MAX_BODY_BYTES
    ): SmartDnsProbe.HttpProbeResponse {
        var current = url
        var redirects = 0
        while (true) {
            val response = requestOnce(
                url = current,
                proxyHost = proxyHost,
                proxyPort = proxyPort,
                proxyUser = proxyUser,
                proxyPassword = proxyPassword,
                timeoutMs = timeoutMs,
                headers = headers,
                maxBodyBytes = maxBodyBytes
            )
            if (!followRedirects || response.statusCode !in 301..308) return response
            val location = response.location?.takeIf { it.isNotBlank() } ?: return response
            if (redirects >= maxRedirects) return response
            redirects++
            current = resolveRedirect(current, location)
        }
    }

    /** `CONNECT host:port` с `Proxy-Authorization` в первом же пакете. */
    private fun writeConnect(
        output: OutputStream,
        host: String,
        port: Int,
        authHeader: String?
    ) {
        val target = if (host.contains(':')) "[$host]:$port" else "$host:$port"
        val request = buildString {
            append("CONNECT ").append(target).append(" HTTP/1.1").append(CRLF)
            append("Host: ").append(target).append(CRLF)
            if (authHeader != null) {
                append(LocalProxyAuth.HEADER).append(": ").append(authHeader).append(CRLF)
            }
            append("Connection: close").append(CRLF)
            append(CRLF)
        }
        output.write(request.toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    /**
     * Читает ответ прокси на `CONNECT` **побайтово**: всё, что идёт после `\r\n\r\n`,
     * уже может быть TLS-хендшейком, и буферизовать его нельзя.
     */
    private fun requireTunnelOpened(input: InputStream) {
        val head = readHeadBytes(input)
        val statusLine = head.substringBefore(CRLF).trim()
        val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
            ?: throw badRequest("некорректный ответ прокси: $statusLine")
        when {
            code == 407 -> throw proxyAuthFailed()
            code != 200 -> throw badRequest("Proxy CONNECT HTTP $code")
        }
    }

    /** Заголовки ответа (до пустой строки) без чтения тела. */
    private fun readHeadBytes(input: InputStream): String {
        val out = ByteArrayOutputStream()
        var matched = 0
        while (out.size() < CONNECT_READ_LIMIT) {
            val b = input.read()
            if (b < 0) break
            out.write(b)
            matched = when {
                b == '\r'.code -> if (matched == 0 || matched == 2) matched + 1 else 1
                b == '\n'.code -> if (matched == 1 || matched == 3) matched + 1 else 0
                else -> 0
            }
            if (matched == 4) break
        }
        return String(out.toByteArray(), Charsets.ISO_8859_1)
    }

    /** Оборачивает уже открытый туннель в TLS с настоящим SNI и проверкой сертификата. */
    private fun wrapTls(socket: Socket, host: String, port: Int, timeoutMs: Int): SSLSocket {
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val ssl = factory.createSocket(socket, host, port, true) as SSLSocket
        ssl.soTimeout = timeoutMs
        applyServerName(ssl, host)
        ssl.startHandshake()
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)) {
            throw badRequest("невалидный TLS-сертификат для $host")
        }
        return ssl
    }

    /** SNI выставляем явно; часть реализаций TLS его не принимает — тогда идём дальше. */
    private fun applyServerName(socket: SSLSocket, host: String) {
        try {
            val parameters = socket.sslParameters
            parameters.serverNames = listOf(SNIHostName(host))
            socket.sslParameters = parameters
        } catch (_: Exception) {
        }
    }

    private fun proxyAuthFailed(): IOException =
        IOException("HTTP 407: прокси отклонил авторизацию (проверьте пароль http-in)")

    /** `host` / `host:port`: порт по умолчанию в заголовке `Host` не печатаем. */
    private fun hostHeader(host: String, port: Int, https: Boolean): String {
        val defaultPort = if (https) 443 else 80
        val shown = if (host.contains(':')) "[$host]" else host
        return if (port == defaultPort) shown else "$shown:$port"
    }

    private fun requestOnce(
        url: String,
        proxyHost: String,
        proxyPort: Int,
        proxyUser: String,
        proxyPassword: String,
        timeoutMs: Int,
        headers: Map<String, String>,
        maxBodyBytes: Int
    ): SmartDnsProbe.HttpProbeResponse {
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            throw badRequest("некорректный URL: $url")
        }
        val scheme = uri.scheme?.lowercase() ?: throw badRequest("нет схемы в URL: $url")
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: throw badRequest("нет хоста в URL: $url")
        val https = scheme == "https"
        if (!https && scheme != "http") throw badRequest("неподдерживаемая схема: $scheme")
        val port = when {
            uri.port > 0 -> uri.port
            https -> 443
            else -> 80
        }
        val path = buildString {
            append(uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/")
            uri.rawQuery?.let { append('?').append(it) }
        }
        val timeout = timeoutMs.coerceAtLeast(1)
        val authHeader = LocalProxyAuth.headerValue(proxyUser, proxyPassword)
        val socket = Socket(Proxy.NO_PROXY)
        try {
            socket.soTimeout = timeout
            socket.connect(InetSocketAddress(proxyHost, proxyPort), timeout)
            if (https) {
                writeConnect(socket.getOutputStream(), host, port, authHeader)
                requireTunnelOpened(socket.getInputStream())
                val ssl = wrapTls(socket, host, port, timeout)
                writeGet(
                    output = ssl.outputStream,
                    requestTarget = path,
                    hostHeader = hostHeader(host, port, https),
                    headers = headers
                )
                return parseResponse(readResponseBytes(ssl.inputStream, maxBodyBytes), maxBodyBytes)
            }
            writeGet(
                output = socket.getOutputStream(),
                requestTarget = url,
                hostHeader = hostHeader(host, port, https),
                headers = headers,
                authHeader = authHeader
            )
            val response = parseResponse(
                readResponseBytes(socket.getInputStream(), maxBodyBytes),
                maxBodyBytes
            )
            if (response.statusCode == 407) throw proxyAuthFailed()
            return response
        } finally {
            closeQuietly(socket)
        }
    }

    /**
     * `GET` для туннеля (https) или прокси (http absolute-URI).
     * `Accept-Encoding: identity` — тело нужно в исходном виде, без gzip-распаковки.
     */
    private fun writeGet(
        output: OutputStream,
        requestTarget: String,
        hostHeader: String,
        headers: Map<String, String>,
        authHeader: String? = null
    ) {
        val request = buildString {
            append("GET ").append(requestTarget).append(" HTTP/1.1").append(CRLF)
            append("Host: ").append(hostHeader).append(CRLF)
            for ((name, value) in headers) {
                if (name.equals("Host", ignoreCase = true)) continue
                append(name).append(": ").append(value).append(CRLF)
            }
            if (headers.keys.none { it.equals("Accept-Encoding", ignoreCase = true) }) {
                append("Accept-Encoding: identity").append(CRLF)
            }
            if (authHeader != null) {
                append(LocalProxyAuth.HEADER).append(": ").append(authHeader).append(CRLF)
            }
            append("Connection: close").append(CRLF)
            append(CRLF)
        }
        output.write(request.toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    /**
     * Читает ответ до закрытия соединения (`Connection: close`) с лимитом тела.
     * Заголовки тоже ограничены [MAX_HEADER_BYTES]: ответ прокси не должен «съесть» память.
     */
    private fun readResponseBytes(input: InputStream, maxBodyBytes: Int): ByteArray {
        val limit = maxBodyBytes.coerceAtLeast(1) + MAX_HEADER_BYTES
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (out.size() < limit) {
            val read = input.read(buffer)
            if (read <= 0) break
            out.write(buffer, 0, minOf(read, limit - out.size()))
        }
        return out.toByteArray()
    }

    /**
     * Разбор ответа: статус, `Location` и тело (chunked раскодируется вручную).
     * Тело режется до [maxBodyBytes] — подписки крупнее проб.
     */
    private fun parseResponse(
        raw: ByteArray,
        maxBodyBytes: Int
    ): SmartDnsProbe.HttpProbeResponse {
        val headEnd = indexOfHeaderEnd(raw)
            ?: throw badRequest("битый ответ прокси: нет конца заголовков")
        val headText = String(raw, 0, headEnd, Charsets.ISO_8859_1)
        val lines = headText.split('\n')
        val statusParts = lines.firstOrNull()?.trim()?.split(' ')?.filter { it.isNotEmpty() }
            ?: throw badRequest("битый ответ прокси: пустая строка статуса")
        if (statusParts.size < 2 || !statusParts[0].startsWith("HTTP/", ignoreCase = true)) {
            throw badRequest("битый ответ прокси: ${lines.firstOrNull()}")
        }
        val statusCode = statusParts[1].toIntOrNull()
            ?: throw badRequest("битый ответ прокси: статус ${statusParts[1]}")
        var location: String? = null
        var chunked = false
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            when (name) {
                "location" -> location = value.ifEmpty { null }
                "transfer-encoding" -> if (value.contains("chunked", ignoreCase = true)) {
                    chunked = true
                }
            }
        }
        val bodyStart = bodyOffsetOf(raw, headEnd)
        val bodyRaw = if (bodyStart >= raw.size) ByteArray(0) else raw.copyOfRange(bodyStart, raw.size)
        val payload = if (chunked) decodeChunked(bodyRaw) else bodyRaw
        val length = minOf(payload.size, maxBodyBytes.coerceAtLeast(0))
        return SmartDnsProbe.HttpProbeResponse(
            statusCode = statusCode,
            location = location,
            body = String(payload, 0, length, Charsets.UTF_8)
        )
    }

    /** Позиция начала `\r\n\r\n` (или `\n\n`) — конец заголовков ответа. */
    private fun indexOfHeaderEnd(raw: ByteArray): Int? {
        var index = 0
        while (index + 3 < raw.size) {
            if (raw[index] == CR && raw[index + 1] == LF &&
                raw[index + 2] == CR && raw[index + 3] == LF
            ) {
                return index
            }
            index++
        }
        index = 0
        while (index + 1 < raw.size) {
            if (raw[index] == LF && raw[index + 1] == LF) return index
            index++
        }
        return null
    }

    /** Начало тела: после `\r\n\r\n` (4 байта) или `\n\n` (2 байта). */
    private fun bodyOffsetOf(raw: ByteArray, headEnd: Int): Int {
        val four = headEnd + 3 < raw.size && raw[headEnd + 2] == CR && raw[headEnd + 3] == LF
        return headEnd + if (four) 4 else 2
    }

    /** Тело `Transfer-Encoding: chunked`; битый чанк просто обрывает чтение. */
    private fun decodeChunked(body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var position = 0
        while (position < body.size) {
            val lineEnd = indexOfLineFeed(body, position) ?: break
            val sizeLine = String(body, position, lineEnd - position, Charsets.US_ASCII).trim()
            if (sizeLine.isEmpty()) {
                position = lineEnd + 1
                continue
            }
            val size = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
            if (size <= 0) break
            val start = lineEnd + 1
            val available = body.size - start
            if (available <= 0) break
            val chunk = minOf(size, available)
            out.write(body, start, chunk)
            if (chunk < size) break
            position = start + chunk
            val nextLine = indexOfLineFeed(body, position)
            position = if (nextLine == null) body.size else nextLine + 1
        }
        return out.toByteArray()
    }

    private fun indexOfLineFeed(bytes: ByteArray, from: Int): Int? {
        var index = from.coerceAtLeast(0)
        while (index < bytes.size) {
            if (bytes[index] == LF) return index
            index++
        }
        return null
    }

    /** `Location` может быть относительным: склеиваем с текущим URL. */
    private fun resolveRedirect(currentUrl: String, location: String): String {
        return try {
            URI(currentUrl).resolve(location).toString()
        } catch (_: Exception) {
            try {
                URL(URL(currentUrl), location).toString()
            } catch (_: Exception) {
                location
            }
        }
    }

    private fun closeQuietly(socket: Socket) {
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }

    private val CR: Byte = 13.toByte()
    private val LF: Byte = 10.toByte()
}
