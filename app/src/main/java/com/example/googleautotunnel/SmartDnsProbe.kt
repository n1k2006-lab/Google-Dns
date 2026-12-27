package com.example.googleautotunnel

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

private typealias ParsedSmartDns = SmartDnsCatalog.ParsedSmartDns
private typealias SmartDnsProtocol = SmartDnsCatalog.SmartDnsProtocol

/**
 * Честная проверка Smart DNS: работает ли Gemini через конкретный DNS-сервер.
 *
 * Обычная проверка «пинг до 1.1.1.1» ничего не говорит: провайдер может отвечать
 * быстро, но подменять ответы для `gemini.google.com`. Поэтому проба повторяет путь
 * пользователя в два шага:
 *  1. DNS-запрос `A gemini.google.com` **строго через проверяемый сервер**
 *     ([resolveIpv4]): UDP, DoH (POST `application/dns-message`) или DoT (TLS + SNI).
 *  2. HTTPS-запрос к `gemini.google.com/app` по полученному IP, но с настоящим SNI
 *     ([probeGeminiOverIp]): сертификат проверяется штатным
 *     `HttpsURLConnection.getDefaultHostnameVerifier`, соединение идёт мимо системного
 *     резолвера, а вердикт выносит [GeminiProbe.verdict] — тот же, что у сканера узлов.
 *
 * Разбор сырого HTTP-ответа вынесен в публичный [parseHttpResponse]: его можно
 * проверить на JVM без сети. Сетевые методы принимают DNS-резолвер и HTTPS-пробу
 * параметрами ([probe], [probeAll]) — тесты подменяют их моками.
 *
 * Класс не зависит от Android API — покрыт JVM-тестами ([SmartDnsProbeTest]).
 */
object SmartDnsProbe {

    const val TARGET_HOST = "gemini.google.com"
    const val TARGET_PATH = "/app"
    const val DEFAULT_DNS_TIMEOUT_MS = 2_500
    const val DEFAULT_HTTP_TIMEOUT_MS = 4_500
    const val MAX_BODY_BYTES = 64 * 1024

    private const val HTTPS_PORT = 443

    /** Заголовки ответа + тело: читаем с запасом, тело потом режется до [MAX_BODY_BYTES]. */
    private const val MAX_RESPONSE_BYTES = MAX_BODY_BYTES + 16 * 1024

    /** DNS-ответ больше 4 КБ не бывает (без EDNS/OPT наша выборка мизерная). */
    private const val MAX_DNS_RESPONSE_BYTES = 4 * 1024

    /** Общий бюджет [probeAll]: зависший сервер не должен держать весь прогон. */
    private const val ALL_PROBES_BUDGET_MS = 5L * 60L * 1000L

    private const val CR_BYTE = 13
    private const val LF_BYTE = 10

    /** Тот же мобильный Chrome, что у сканера узлов: страница Gemini отдаёт разное. */
    private const val BROWSER_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/126.0.0.0 Mobile Safari/537.36"

    private val threadCounter = AtomicInteger(0)
    private val random = SecureRandom()

    /**
     * @param ip адрес из DNS (null — сервер не ответил)
     * @param latencyMs время DNS-запроса в мс
     * @param error человеческая причина (`null`, если всё хорошо)
     */
    data class DnsResolveResult(val ip: String?, val latencyMs: Int, val error: String?)

    /** Разобранный HTTP/1.1 ответ: код, `Location` и тело (уже раскодированные чанки). */
    data class HttpProbeResponse(val statusCode: Int, val location: String?, val body: String)

    /** Итог проверки одного Smart DNS. */
    data class ProbeResult(
        val address: String,
        val verdict: GeminiProbe.Verdict,
        val resolvedIp: String?,
        val dnsLatencyMs: Int,
        val httpLatencyMs: Int,
        val httpCode: Int,
        val reason: String?
    )

    // --- Разбор сырого HTTP/1.1 ответа (публичный: проверяется без сети) ---

    /**
     * Разбирает ответ HTTP/1.1 из байтов: статус-строку, заголовки и тело.
     *
     * Особенности, без которых проверка врала бы:
     *  - `Transfer-Encoding: chunked` декодируется вручную: `HttpURLConnection`
     *    этого не делает на сыром потоке сокета;
     *  - `Location` берётся регистронезависимо: заглушка региона приходит редиректом;
     *  - тело режется до [MAX_BODY_BYTES], а байты декодируются как UTF-8 с заменой
     *    невалидных последовательностей (страница Google не должна ронять пробу).
     *
     * @return `null`, если ответ обрезан до конца заголовков или статус-строка битая
     */
    fun parseHttpResponse(rawBytes: ByteArray): HttpProbeResponse? {
        val head = splitHead(rawBytes) ?: return null
        val lines = head.text.split('\n')
        val statusParts = lines.firstOrNull()?.trim()?.split(' ')?.filter { it.isNotEmpty() }
            ?: return null
        if (statusParts.size < 2) return null
        if (!statusParts[0].startsWith("HTTP/", ignoreCase = true)) return null
        val statusCode = statusParts[1].toIntOrNull() ?: return null
        if (statusCode !in 100..599) return null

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

        val bodyBytes = if (head.bodyOffset >= rawBytes.size) {
            ByteArray(0)
        } else {
            rawBytes.copyOfRange(head.bodyOffset, rawBytes.size)
        }
        val payload = if (chunked) decodeChunked(bodyBytes) else bodyBytes
        val length = minOf(payload.size, MAX_BODY_BYTES)
        return HttpProbeResponse(
            statusCode = statusCode,
            location = location,
            body = String(payload, 0, length, Charsets.UTF_8)
        )
    }

    /** Заголовки ответа и позиция тела в исходном массиве. */
    private class Head(val text: String, val bodyOffset: Int)

    private fun splitHead(rawBytes: ByteArray): Head? {
        var index = 0
        while (index + 3 < rawBytes.size) {
            if (rawBytes[index].toInt() == CR_BYTE && rawBytes[index + 1].toInt() == LF_BYTE &&
                rawBytes[index + 2].toInt() == CR_BYTE && rawBytes[index + 3].toInt() == LF_BYTE
            ) {
                return Head(String(rawBytes, 0, index, Charsets.ISO_8859_1), index + 4)
            }
            index++
        }
        // Часть серверов (и самодельные заглушки) отделяет заголовки одиночным \n.
        index = 0
        while (index + 1 < rawBytes.size) {
            if (rawBytes[index].toInt() == LF_BYTE && rawBytes[index + 1].toInt() == LF_BYTE) {
                return Head(String(rawBytes, 0, index, Charsets.ISO_8859_1), index + 2)
            }
            index++
        }
        return null
    }

    /** Декодирует chunked-тело; битые чанки просто обрывают чтение. */
    private fun decodeChunked(body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var position = 0
        while (position < body.size && out.size() < MAX_BODY_BYTES) {
            val lineEnd = indexOfLineFeed(body, position) ?: break
            val sizeLine = String(body, position, lineEnd - position, Charsets.US_ASCII).trim()
            if (sizeLine.isEmpty()) {
                position = lineEnd + 1
                continue
            }
            // Расширения чанка (";charset=utf-8") размеру не мешают.
            val size = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
            if (size <= 0) break
            val start = lineEnd + 1
            val available = body.size - start
            if (available <= 0) break
            val chunk = minOf(size, available)
            out.write(body, start, minOf(chunk, MAX_BODY_BYTES - out.size()))
            if (chunk < size) break
            position = start + chunk
            // После данных чанка идёт CRLF — перешагиваем его.
            val nextLine = indexOfLineFeed(body, position)
            position = if (nextLine == null) body.size else nextLine + 1
        }
        return out.toByteArray()
    }

    private fun indexOfLineFeed(bytes: ByteArray, from: Int): Int? {
        var index = from.coerceAtLeast(0)
        while (index < bytes.size) {
            if (bytes[index].toInt() == LF_BYTE) return index
            index++
        }
        return null
    }

    // --- Шаг 1: DNS-запрос через конкретный Smart DNS ---

    /**
     * Спрашивает `A`-запись [domain] строго у проверяемого сервера.
     *
     * UDP идёт напрямую сокетом, DoH — POST-ом `application/dns-message` (RFC 8484),
     * DoT — DNS-over-TLS с SNI и проверкой сертификата. Любая ошибка превращается
     * в человеческую причину: проба сервера не должна бросать исключения наружу.
     */
    fun resolveIpv4(
        parsed: ParsedSmartDns,
        domain: String = TARGET_HOST,
        timeoutMs: Int = DEFAULT_DNS_TIMEOUT_MS
    ): DnsResolveResult {
        val transactionId = random.nextInt(0x10000)
        val query = try {
            DnsWireCodec.encodeAQuery(domain, transactionId)
        } catch (_: IllegalArgumentException) {
            return DnsResolveResult(null, -1, "некорректный домен DNS-запроса")
        }
        val startedAt = System.nanoTime()
        return try {
            val response = when (parsed.protocol) {
                SmartDnsProtocol.UDP -> queryUdp(parsed, query, timeoutMs)
                SmartDnsProtocol.DOH -> queryDoh(parsed, query, timeoutMs)
                SmartDnsProtocol.DOT -> queryDot(parsed, query, timeoutMs)
            }
            val latency = elapsedMs(startedAt)
            val ip = DnsWireCodec.decodeFirstIpv4Answer(response, transactionId)
            if (ip == null) {
                DnsResolveResult(null, latency, "DNS-ответ без A-записи")
            } else {
                DnsResolveResult(ip, latency, null)
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            DnsResolveResult(null, -1, "проверка прервана")
        } catch (e: Exception) {
            DnsResolveResult(null, -1, describeDnsError(e))
        }
    }

    /** Plain UDP: только IPv4-адрес сервера, поэтому резолвер не нужен. */
    private fun queryUdp(parsed: ParsedSmartDns, query: ByteArray, timeoutMs: Int): ByteArray {
        val timeout = timeoutMs.coerceAtLeast(1)
        val address = InetAddress.getByName(parsed.host)
        DatagramSocket().use { socket ->
            socket.soTimeout = timeout
            socket.send(DatagramPacket(query, query.size, address, parsed.port))
            val buffer = ByteArray(2048)
            val response = DatagramPacket(buffer, buffer.size)
            socket.receive(response)
            return buffer.copyOfRange(response.offset, response.offset + response.length)
        }
    }

    /** DoH: POST бинарного DNS-пакета на URL сервера (RFC 8484). */
    private fun queryDoh(parsed: ParsedSmartDns, query: ByteArray, timeoutMs: Int): ByteArray {
        val timeout = timeoutMs.coerceAtLeast(1)
        val conn = (URL(parsed.normalizedAddress).openConnection(Proxy.NO_PROXY)
            as HttpURLConnection).apply {
            connectTimeout = timeout
            readTimeout = timeout
            requestMethod = "POST"
            doOutput = true
            instanceFollowRedirects = false
            setFixedLengthStreamingMode(query.size)
            setRequestProperty("Content-Type", "application/dns-message")
            setRequestProperty("Accept", "application/dns-message")
            setRequestProperty("Connection", "close")
        }
        try {
            conn.outputStream.use { it.write(query) }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.errorStream?.close()
                throw IllegalStateException("DoH HTTP $code")
            }
            val bytes = conn.inputStream.use { readLimitedBytes(it, MAX_DNS_RESPONSE_BYTES) }
            if (bytes.isEmpty()) throw IllegalStateException("пустой ответ DoH")
            return bytes
        } finally {
            conn.disconnect()
        }
    }

    /** DoT: DNS-пакет с 2-байтовой длиной внутри TLS-соединения (RFC 7858). */
    private fun queryDot(parsed: ParsedSmartDns, query: ByteArray, timeoutMs: Int): ByteArray {
        val timeout = timeoutMs.coerceAtLeast(1)
        val tcp = Socket(Proxy.NO_PROXY)
        try {
            tcp.soTimeout = timeout
            tcp.connect(InetSocketAddress(parsed.host, parsed.port), timeout)
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val ssl = factory.createSocket(tcp, parsed.host, parsed.port, true) as SSLSocket
            return ssl.use { socket ->
                applyServerName(socket, parsed.host)
                socket.startHandshake()
                // Самоподписанный сертификат — это MITM провайдера, а не «свой» сервер.
                if (!HttpsURLConnection.getDefaultHostnameVerifier()
                        .verify(parsed.host, socket.session)
                ) {
                    throw IllegalStateException("невалидный TLS-сертификат DoT-сервера")
                }
                val out = socket.outputStream
                out.write((query.size ushr 8) and 0xFF)
                out.write(query.size and 0xFF)
                out.write(query)
                out.flush()
                readDnsTcpPayload(socket.inputStream)
            }
        } finally {
            closeQuietly(tcp)
        }
    }

    /** Ответ DoT: 2 байта длины + сам пакет (читаем ровно столько, сколько обещано). */
    private fun readDnsTcpPayload(input: InputStream): ByteArray {
        val high = input.read()
        val low = input.read()
        if (high < 0 || low < 0) throw IllegalStateException("пустой ответ DoT")
        val length = ((high and 0xFF) shl 8) or (low and 0xFF)
        if (length <= 0 || length > MAX_DNS_RESPONSE_BYTES) {
            throw IllegalStateException("некорректная длина ответа DoT")
        }
        val payload = ByteArray(length)
        var read = 0
        while (read < length) {
            val count = input.read(payload, read, length - read)
            if (count < 0) throw IllegalStateException("обрезанный ответ DoT")
            read += count
        }
        return payload
    }

    // --- Шаг 2: HTTPS-проба по полученному IP с настоящим SNI ---

    /**
     * Запрашивает `https://$targetHost$targetPath` по конкретному [ip].
     *
     * `HttpURLConnection` так не умеет: он всегда резолвит хост сам. Поэтому сокет
     * открывается на IP, а TLS-слой получает настоящее имя (SNI + проверка
     * сертификата): иначе провайдерский DNS-обман остался бы незамеченным.
     *
     * @return ответ и `null` в причине либо `null` и человеческую причину
     */
    fun probeGeminiOverIp(
        ip: String,
        targetHost: String = TARGET_HOST,
        targetPath: String = TARGET_PATH,
        timeoutMs: Int = DEFAULT_HTTP_TIMEOUT_MS
    ): Pair<HttpProbeResponse?, String?> {
        val timeout = timeoutMs.coerceAtLeast(1)
        val tcp = Socket(Proxy.NO_PROXY)
        try {
            tcp.soTimeout = timeout
            tcp.connect(InetSocketAddress(ip, HTTPS_PORT), timeout)
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val ssl = factory.createSocket(tcp, targetHost, HTTPS_PORT, true) as SSLSocket
            val response = ssl.use { socket ->
                applyServerName(socket, targetHost)
                socket.startHandshake()
                if (!HttpsURLConnection.getDefaultHostnameVerifier()
                        .verify(targetHost, socket.session)
                ) {
                    return null to "невалидный TLS-сертификат"
                }
                val out = socket.outputStream
                out.write(buildGetRequest(targetHost, targetPath).toByteArray(Charsets.US_ASCII))
                out.flush()
                val raw = readLimitedBytes(socket.inputStream, MAX_RESPONSE_BYTES)
                parseHttpResponse(raw) ?: return null to "битый ответ HTTPS"
            }
            return response to null
        } catch (e: SocketTimeoutException) {
            return null to "таймаут HTTPS"
        } catch (e: Exception) {
            return null to describeHttpsError(e)
        } finally {
            closeQuietly(tcp)
        }
    }

    /** HTTP/1.1 GET мобильным Chrome: страница Gemini отвечает на него как браузеру. */
    private fun buildGetRequest(host: String, path: String): String = buildString {
        append("GET ").append(path).append(" HTTP/1.1\r\n")
        append("Host: ").append(host).append("\r\n")
        append("User-Agent: ").append(BROWSER_USER_AGENT).append("\r\n")
        append("Accept: text/html,application/xhtml+xml\r\n")
        append("Accept-Language: en-US,en;q=0.9\r\n")
        append("Accept-Encoding: identity\r\n")
        append("Connection: close\r\n")
        append("\r\n")
    }

    /**
     * Явно выставляет SNI. В `try/catch`: часть JVM/реализаций Android-провайдера
     * TLS не принимает `SNIHostName` для нестандартных имён, а имя уже задано
     * в `createSocket(host)` — тогда просто продолжаем.
     */
    private fun applyServerName(socket: SSLSocket, targetHost: String) {
        try {
            val parameters = socket.sslParameters
            parameters.serverNames = listOf(SNIHostName(targetHost))
            socket.sslParameters = parameters
        } catch (_: Exception) {
        }
    }

    /** Тело режется по лимиту: страница Gemini бывает на сотни килобайт. */
    private fun readLimitedBytes(stream: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (out.size() < limit) {
            val read = try {
                stream.read(buffer)
            } catch (_: SocketTimeoutException) {
                // Заголовки уже пришли — разбираем то, что успели прочитать.
                break
            }
            if (read <= 0) break
            out.write(buffer, 0, minOf(read, limit - out.size()))
        }
        return out.toByteArray()
    }

    // --- Шаг 3: оркестрация и параллельный прогон ---

    /**
     * Полная проверка одного адреса: DNS через этот сервер, затем HTTPS по полученному
     * IP с настоящим SNI. Резолвер и HTTPS-проба — параметры, чтобы тесты работали
     * без сети.
     */
    fun probe(
        address: String,
        resolver: (ParsedSmartDns) -> DnsResolveResult = { resolveIpv4(it) },
        httpsProbe: (String) -> Pair<HttpProbeResponse?, String?> = { probeGeminiOverIp(it) }
    ): ProbeResult {
        val parsed = SmartDnsCatalog.parseAddress(address)
            ?: return ProbeResult(
                address = address,
                verdict = GeminiProbe.Verdict.UNKNOWN,
                resolvedIp = null,
                dnsLatencyMs = -1,
                httpLatencyMs = -1,
                httpCode = 0,
                reason = "некорректный адрес"
            )

        val dns = resolver(parsed)
        val ip = dns.ip
            ?: return ProbeResult(
                address = address,
                verdict = GeminiProbe.Verdict.UNKNOWN,
                resolvedIp = null,
                dnsLatencyMs = dns.latencyMs,
                httpLatencyMs = -1,
                httpCode = 0,
                reason = dns.error ?: "DNS не ответил"
            )

        val startedAt = System.nanoTime()
        val (response, httpsError) = httpsProbe(ip)
        val httpLatency = elapsedMs(startedAt)
        if (response == null) {
            return ProbeResult(
                address = address,
                verdict = GeminiProbe.Verdict.UNKNOWN,
                resolvedIp = ip,
                dnsLatencyMs = dns.latencyMs,
                httpLatencyMs = httpLatency,
                httpCode = 0,
                reason = httpsError ?: "HTTPS не ответил"
            )
        }

        // Вердикт выносит та же логика, что у сканера узлов: одна правда на всё приложение.
        val verdict = GeminiProbe.verdict(response.statusCode, response.location, response.body)
        val reason = when (verdict) {
            GeminiProbe.Verdict.OK -> null
            GeminiProbe.Verdict.BLOCKED -> "регион заблокирован Google"
            GeminiProbe.Verdict.UNKNOWN -> "HTTP ${response.statusCode}"
        }
        return ProbeResult(
            address = address,
            verdict = verdict,
            resolvedIp = ip,
            dnsLatencyMs = dns.latencyMs,
            httpLatencyMs = httpLatency,
            httpCode = response.statusCode,
            reason = reason
        )
    }

    /**
     * Параллельная проверка списка адресов (daemon-пул, как у `ClashApiClient.measureDelays`).
     *
     * [onProgress] зовётся из рабочих потоков после каждой завершённой проверки:
     * список статусов «оживает» постепенно, а не после последнего сервера.
     * Отмена ([isCancelled] или прерывание потока) останавливает пул через
     * `shutdownNow()`; общий бюджет [ALL_PROBES_BUDGET_MS] страхует от зависшего сокета.
     *
     * @return результаты по адресам, которые успели провериться
     */
    fun probeAll(
        addresses: List<String>,
        parallelism: Int = 5,
        isCancelled: () -> Boolean = { Thread.currentThread().isInterrupted },
        onProgress: ((result: ProbeResult, completed: Int, total: Int) -> Unit)? = null,
        singleProbe: (String) -> ProbeResult = { probe(it) }
    ): Map<String, ProbeResult> {
        if (addresses.isEmpty() || isCancelled()) return emptyMap()
        val results = ConcurrentHashMap<String, ProbeResult>()
        val completed = AtomicInteger(0)
        val total = addresses.size
        val pool = Executors.newFixedThreadPool(parallelism.coerceAtLeast(1)) { runnable ->
            Thread(runnable, "smart-dns-probe-${threadCounter.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
        try {
            for (address in addresses) {
                pool.execute {
                    if (isCancelled() || Thread.currentThread().isInterrupted) return@execute
                    val result = try {
                        singleProbe(address)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return@execute
                    } catch (e: Exception) {
                        ProbeResult(
                            address = address,
                            verdict = GeminiProbe.Verdict.UNKNOWN,
                            resolvedIp = null,
                            dnsLatencyMs = -1,
                            httpLatencyMs = -1,
                            httpCode = 0,
                            reason = e.message ?: "ошибка проверки"
                        )
                    }
                    if (isCancelled()) return@execute
                    results[address] = result
                    onProgress?.invoke(result, completed.incrementAndGet(), total)
                }
            }
            pool.shutdown()
            val waitUntil = System.currentTimeMillis() + ALL_PROBES_BUDGET_MS
            while (!pool.awaitTermination(200L, TimeUnit.MILLISECONDS)) {
                if (isCancelled() || Thread.currentThread().isInterrupted ||
                    System.currentTimeMillis() >= waitUntil
                ) {
                    pool.shutdownNow()
                    break
                }
            }
        } catch (_: InterruptedException) {
            pool.shutdownNow()
            Thread.currentThread().interrupt()
        } finally {
            if (!pool.isTerminated) pool.shutdownNow()
        }
        return results
    }

    // --- Причины ошибок и мелочи ---

    private fun describeDnsError(e: Exception): String = when (e) {
        is SocketTimeoutException -> "таймаут DNS-запроса"
        is java.net.UnknownHostException -> "не удалось разрешить адрес DNS-сервера"
        is ConnectException -> "DNS-сервер не принял соединение"
        is SSLException -> "ошибка TLS: ${e.message ?: "handshake"}"
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun describeHttpsError(e: Exception): String = when (e) {
        is SocketTimeoutException -> "таймаут HTTPS"
        is ConnectException -> "IP не принял соединение"
        is SSLException -> "ошибка TLS: ${e.message ?: "handshake"}"
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun elapsedMs(startedAt: Long): Int =
        ((System.nanoTime() - startedAt) / 1_000_000L).toInt().coerceAtLeast(0)

    private fun closeQuietly(socket: Socket) {
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }
}
