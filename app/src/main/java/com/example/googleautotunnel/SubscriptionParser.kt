package com.example.googleautotunnel

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.Base64

object SubscriptionParser {

    /**
     * @param nodeTags теги собранных узлов (`DE-a1b2c3d4`, `EU-…`) — по ним сервис
     *   вычищает кэш стран от исчезнувших узлов, не теряя проверки оставшихся.
     */
    data class ParseResult(
        val configJson: String,
        val nodeCount: Int,
        val nodeTags: List<String> = emptyList()
    )

    /** Узел из подписки до сборки JSON: строка VLESS, его страна и стабильный отпечаток. */
    private data class NodeSource(
        val line: String,
        val serverKey: String,
        val code: String?
    )

    const val DEFAULT_DNS_ADDRESS = "1.1.1.1"
    const val ADGUARD_DNS_ADDRESS = "94.140.14.14"
    const val LOCAL_PROXY_PORT = 2080
    const val CLASH_API_ADDRESS = "127.0.0.1:9090"
    const val LOCAL_PROXY_USER = "auto-tunnel"

    private const val SCHEME = "vless://"

    /** Максимум узлов в конфиге (несколько подписок дают больше выбора). */
    private const val MAX_NODES = 80

    /** Хватит собирать узлы, когда их столько: остальное — лишний балласт. */
    private const val MAX_COLLECTED = 60

    /** Узлов без распознанной страны берём не больше этого числа и только как резерв. */
    private const val MAX_UNKNOWN_NODES = 20

    /** Если узлов из «живых» регионов меньше, добавляем резервные (страна неизвестна). */
    private const val MIN_REGION_NODES = 8

    private val validFingerprints = setOf(
        "chrome", "firefox", "edge", "safari", "ios", "random", "randomized"
    )

    /**
     * Значения `flow`, которые понимает sing-box (VLESS-транспорт vision).
     * Всё остальное (например, старый `xtls-rprx-direct`) sing-box отвергнет целиком
     * вместе с конфигом, поэтому неизвестный flow просто не переносим в JSON.
     */
    private val validFlows = setOf("xtls-rprx-vision")

    /** Режимы gRPC из ссылок Xray: `gun` (обычный) и `multi` (несколько потоков). */
    private const val GRPC_MODE_MULTI = "multi"

    fun fetchAndBuildConfig(
        primarySource: String,
        fallbacks: List<String> = emptyList(),
        clashSecret: String = "",
        httpProxyPassword: String = "",
        adBlockDns: Boolean = false
    ): ParseResult {
        val sources = resolveSources(primarySource, fallbacks)

        val collected = LinkedHashSet<NodeSource>()
        val unknownNodes = LinkedHashSet<NodeSource>()
        // Один и тот же сервер часто приходит из нескольких подписок с разными тегами.
        val seenServers = HashSet<String>()
        var lastError: Exception? = null

        for (src in sources) {
            try {
                val rawText = if (src.startsWith("http://") || src.startsWith("https://")) {
                    downloadText(src)
                } else {
                    src
                }
                val allLines = decodeIfBase64(rawText)
                    .lines()
                    .map { it.trim() }
                    .filter { it.startsWith("vless://") }

                for (line in allLines) {
                    val uri = parseVlessUri(line) ?: continue
                    // Домен в закрытом TLD отбрасываем сразу: Gemini оттуда не работает.
                    if (GeminiRegions.isUnsupportedHost(uri.host)) continue

                    val code = GeminiRegions.detect(extractRemark(line))
                    // Регион известен, но Gemini там недоступен — узел не нужен вовсе.
                    if (code != null && GeminiRegions.isUnsupported(code)) continue

                    // Дедупликация по полному «отпечатку» транспорта: один и тот же сервер,
                    // пришедший из разных подписок с разными тегами, остаётся один раз,
                    // а разные WS/gRPC-пути и SNI на том же порту считаются разными узлами.
                    // Этот же отпечаток даёт стабильный тег узла (NodeId), поэтому порядок
                    // серверов в подписке больше не влияет на имена в конфиге.
                    val serverKey = serverKeyOf(uri)
                    if (!seenServers.add(serverKey)) continue

                    if (code == null) {
                        if (unknownNodes.size < MAX_UNKNOWN_NODES) {
                            unknownNodes.add(NodeSource(line, serverKey, null))
                        }
                    } else {
                        collected.add(NodeSource(line, serverKey, code))
                    }
                }

                if (collected.size >= MAX_COLLECTED) break
            } catch (e: Exception) {
                lastError = e
            }
        }

        val outbounds = JSONArray()
        val nodeTags = JSONArray()
        val tags = ArrayList<String>()
        // Хэш из 8 символов практически не сталкивается, но два одинаковых тега сломали бы
        // конфиг sing-box (tags должны быть уникальны) — второй такой узел просто пропускаем.
        val usedTags = HashSet<String>()
        var index = 0
        for (source in collected) {
            if (index >= MAX_NODES) break
            val tag = NodeId.tag(source.code, source.serverKey)
            if (!usedTags.add(tag)) continue
            val node = parseVless(source.line, tag) ?: continue
            outbounds.put(node)
            nodeTags.put(tag)
            tags.add(tag)
            index++
        }

        // Узлы без понятной страны — только если региональных совсем мало:
        // их выход может оказаться где угодно, поэтому держим их резервом.
        if (nodeTags.length() < MIN_REGION_NODES) {
            for (source in unknownNodes) {
                if (index >= MAX_NODES) break
                val tag = NodeId.tag(null, source.serverKey)
                if (!usedTags.add(tag)) continue
                val node = parseVless(source.line, tag) ?: continue
                outbounds.put(node)
                nodeTags.put(tag)
                tags.add(tag)
                index++
            }
        }

        if (nodeTags.length() == 0) {
            throw IllegalStateException(lastError?.message ?: "Не найдено ни одного валидного VLESS-ключа")
        }

        val selectorOutbounds = JSONArray().apply {
            put("auto")
            for (i in 0 until nodeTags.length()) {
                put(nodeTags.getString(i))
            }
        }

        val selector = JSONObject().apply {
            put("type", "selector")
            put("tag", "proxy")
            put("outbounds", selectorOutbounds)
            put("default", "auto")
        }

        val urltest = JSONObject().apply {
            put("type", "urltest")
            put("tag", "auto")
            put("outbounds", nodeTags)
            put("url", "https://www.gstatic.com/generate_204")
            put("interval", "3m")
            put("tolerance", 50)
        }

        val finalOutbounds = JSONArray().apply {
            put(selector)
            put(urltest)
            for (i in 0 until outbounds.length()) {
                put(outbounds.getJSONObject(i))
            }
            put(JSONObject().put("type", "direct").put("tag", "direct"))
            put(JSONObject().put("type", "dns").put("tag", "dns-out"))
        }

        val root = JSONObject().apply {
            put("log", JSONObject().put("level", "warn"))
            put("experimental", JSONObject().apply {
                put("clash_api", JSONObject().apply {
                    put("external_controller", CLASH_API_ADDRESS)
                    if (clashSecret.isNotEmpty()) put("secret", clashSecret)
                })
            })
            put("dns", JSONObject().apply {
                put("strategy", "ipv4_only")
                put("servers", JSONArray().apply {
                    put(
                        JSONObject()
                            .put("tag", "remote")
                            .put(
                                "address",
                                if (adBlockDns) ADGUARD_DNS_ADDRESS else DEFAULT_DNS_ADDRESS
                            )
                            .put("detour", "proxy")
                    )
                })
            })
            put("inbounds", JSONArray().apply {
                put(JSONObject().apply {
                    put("type", "tun")
                    put("tag", "tun-in")
                    put("inet4_address", "172.19.0.1/30")
                    // Без IPv6-адреса целевые приложения уходили бы в обход туннеля по IPv6
                    put("inet6_address", "fdfe:dcba:9876::1/126")
                    put("mtu", 1280)
                    put("auto_route", true)
                    put("stack", "gvisor")
                    put("sniff", true)
                })
                put(JSONObject().apply {
                    put("type", "http")
                    put("tag", "http-in")
                    put("listen", "127.0.0.1")
                    put("listen_port", LOCAL_PROXY_PORT)
                    if (httpProxyPassword.isNotEmpty()) {
                        put("users", JSONArray().apply {
                            put(JSONObject().apply {
                                put("username", LOCAL_PROXY_USER)
                                put("password", httpProxyPassword)
                            })
                        })
                    }
                })
            })
            put("outbounds", finalOutbounds)
            put("route", JSONObject().apply {
                put("rules", JSONArray().apply {
                    put(JSONObject().put("protocol", "dns").put("outbound", "dns-out"))
                })
                put("final", "proxy")
            })
        }

        return ParseResult(root.toString(), nodeTags.length(), tags)
    }

    /**
     * «Отпечаток» сервера: всё, что влияет на фактическое соединение.
     * Используется и для дедупликации, и как основа стабильного тега ([NodeId]).
     */
    private fun serverKeyOf(uri: VlessUri): String = buildString {
        append(uri.uuid).append('|').append(uri.host).append(':').append(uri.port)
        append('|').append(uri.type)
        append('|').append(uri.sni)
        append('|').append(uri.path)
        append('|').append(uri.serviceName)
        append('|').append(uri.grpcMode)
        append('|').append(uri.authority)
        append('|').append(uri.security)
        append('|').append(uri.flow)
    }

    /**
     * Поле «Подписка» может содержать несколько ссылок — по одной в строке.
     * Пустые строки и строки-комментарии (#) отбрасываются.
     */
    fun splitSourceUrls(raw: String): List<String> {
        return raw.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
    }

    /**
     * Подписки совпадают? Сравнение идёт по нормализованным спискам, поэтому лишние
     * пробелы/пустые строки/комментарии не считаются изменением.
     * Нужно, чтобы «Сохранить настройки» не сбрасывало кэш и проверки регионов зря.
     */
    fun sameSourceList(a: String, b: String): Boolean = splitSourceUrls(a) == splitSourceUrls(b)

    /** Схемы ключей, которые приложение понимает как источник узлов. */
    val SOURCE_SCHEMES = listOf("vless", "trojan", "ss", "hy2", "hysteria2")

    /**
     * Ссылка/ключ внутри произвольного текста: `https://…`, `vless://…`, `trojan://…`,
     * `ss://…`, `hy2://…`, `hysteria2://…`. Останавливается на пробеле, кавычке и `<`.
     */
    private val SOURCE_TOKEN_REGEX = Regex(
        "(?i)(?:hysteria2://|https?://|vless://|trojan://|hy2://|ss://)[^\\s\"'<>]+"
    )

    /** Знаки препинания, которые часто «прилипают» к ссылке в чате или письме. */
    private const val TRAILING_PUNCTUATION = ".,;:!?)]}>\"'«»"

    /** Строка целиком — это ссылка на подписку или ключ узла? */
    fun isSourceEntry(value: String): Boolean {
        val lower = value.trim().lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://")) return true
        return SOURCE_SCHEMES.any { lower.startsWith("$it://") }
    }

    /**
     * Вытаскивает источники из свободного текста: подпись к ссылке в мессенджере,
     * `EXTRA_TEXT` из «Поделиться», буфер обмена. Комментарии (`#`) и пустые строки
     * игнорируются, «прилипшая» пунктуация в конце ссылки отбрасывается,
     * дубли убираются с сохранением порядка.
     */
    fun extractSources(raw: String): List<String> {
        val result = LinkedHashSet<String>()
        for (line in raw.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            for (match in SOURCE_TOKEN_REGEX.findAll(trimmed)) {
                val token = trimSourceToken(match.value)
                if (token.isNotEmpty()) result.add(token)
            }
        }
        return result.toList()
    }

    /** Убирает пунктуацию, прилипшую к ссылке в конце («…/sub?token=1).»). */
    private fun trimSourceToken(raw: String): String {
        var value = raw.trim()
        while (value.isNotEmpty() && value.last() in TRAILING_PUNCTUATION) {
            value = value.dropLast(1)
        }
        return value
    }

    /**
     * Добавляет найденные в [addition] источники к [existing] без дублей.
     * Порядок сохраняется: сначала текущие подписки, затем новые — так поле
     * в настройках не «прыгает» после вставки из буфера.
     */
    fun mergeSourceUrls(existing: String, addition: String): List<String> {
        val merged = LinkedHashSet<String>()
        merged.addAll(splitSourceUrls(existing))
        merged.addAll(extractSources(addition))
        return merged.toList()
    }

    /** То же, что [mergeSourceUrls], но в виде текста для `Prefs.setProxyUri`. */
    fun mergeSourceText(existing: String, addition: String): String =
        mergeSourceUrls(existing, addition).joinToString("\n")

    /** Сколько источников из [addition] ещё не сохранено в [existing]. */
    fun countNewSources(existing: String, addition: String): Int {
        val current = splitSourceUrls(existing).toSet()
        return extractSources(addition).count { it !in current }
    }

    /**
     * Источники для загрузки:
     *  - несколько http(s)-ссылок (по строке) — это несколько подписок, узлы сливаются;
     *  - одна http(s)-ссылка — она плюс резервные адреса;
     *  - иначе (сырой текст с vless://) — один источник без резервов.
     */
    private fun resolveSources(primarySource: String, fallbacks: List<String>): List<String> {
        val lines = splitSourceUrls(primarySource)
        if (lines.size > 1 && lines.all { isHttpUrl(it) }) {
            return lines + fallbacks
        }
        return if (isHttpUrl(primarySource.trim())) {
            listOf(primarySource.trim()) + fallbacks
        } else {
            listOf(primarySource)
        }
    }

    private fun isHttpUrl(value: String): Boolean =
        value.startsWith("http://") || value.startsWith("https://")

    /** Хвост после '#': декодированный комментарий узла. */
    private fun extractRemark(uriStr: String): String {
        val hash = uriStr.indexOf('#')
        if (hash < 0 || hash + 1 >= uriStr.length) return ""
        return urlDecode(uriStr.substring(hash + 1))
    }

    private fun urlDecode(value: String): String = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (e: Exception) {
        value
    }

    private fun downloadText(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            requestMethod = "GET"
        }
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    private fun decodeIfBase64(text: String): String {
        if (text.contains("vless://")) return text
        val cleaned = text.filterNot { it.isWhitespace() }
        if (cleaned.isEmpty()) return text
        val padded = when (cleaned.length % 4) {
            2 -> "$cleaned=="
            3 -> "$cleaned="
            else -> cleaned
        }
        return try {
            String(Base64.getMimeDecoder().decode(padded), Charsets.UTF_8)
        } catch (e: Exception) {
            text
        }
    }

    /** Разобранный vless:// — без android.net.Uri, чтобы парсер тестировался на JVM. */
    private data class VlessUri(
        val uuid: String,
        val host: String,
        val port: Int,
        val security: String,
        val sni: String,
        val fingerprint: String,
        val flow: String,
        val type: String,
        val path: String,
        val wsHost: String,
        val serviceName: String,
        /** `authority` из ссылки: HTTP/2 `:authority`, т.е. фактический SNI узла. */
        val authority: String,
        /** `mode` для gRPC: `gun` или `multi`. */
        val grpcMode: String,
        val publicKey: String,
        val shortId: String
    )

    private fun parseVlessUri(uriStr: String): VlessUri? {
        if (!uriStr.startsWith(SCHEME, ignoreCase = true)) return null
        var body = uriStr.substring(SCHEME.length)
        val hash = body.indexOf('#')
        if (hash >= 0) body = body.substring(0, hash)
        var query = ""
        val question = body.indexOf('?')
        if (question >= 0) {
            query = body.substring(question + 1)
            body = body.substring(0, question)
        }
        val at = body.lastIndexOf('@')
        if (at <= 0 || at == body.length - 1) return null
        val uuid = body.substring(0, at)
        val hostPart = body.substring(at + 1)
        if (uuid.isEmpty() || hostPart.isEmpty()) return null

        val host: String
        val port: Int
        if (hostPart.startsWith("[")) {
            // IPv6 в скобках: [fd00::1]:443
            val end = hostPart.indexOf(']')
            if (end <= 1) return null
            host = hostPart.substring(1, end)
            port = hostPart.substring(end + 1).removePrefix(":").toIntOrNull() ?: 443
        } else {
            val colon = hostPart.lastIndexOf(':')
            if (colon < 0) {
                host = hostPart
                port = 443
            } else {
                host = hostPart.substring(0, colon)
                port = hostPart.substring(colon + 1).toIntOrNull() ?: 443
            }
        }
        if (host.isEmpty()) return null

        val params = parseQuery(query)
        // `authority` (Xray gRPC) — это то же, что SNI для TLS: без него Google/TLS-хост
        // получает запрос с чужим именем и соединение рвётся.
        val authority = params["authority"]?.trim() ?: ""
        val sniParam = params["sni"]?.trim() ?: params["peer"]?.trim() ?: ""
        val tlsName = sniParam.ifEmpty { authority.ifEmpty { host } }
        return VlessUri(
            uuid = uuid,
            host = host,
            port = if (port > 0) port else 443,
            security = params["security"] ?: "none",
            sni = tlsName,
            // Панели пишут отпечаток и как `fp`, и как `fingerprint`.
            fingerprint = (params["fp"] ?: params["fingerprint"])?.trim()?.lowercase() ?: "",
            flow = params["flow"]?.trim()?.lowercase() ?: "",
            type = params["type"] ?: "tcp",
            path = params["path"] ?: "/",
            wsHost = params["host"]?.trim() ?: tlsName,
            // serviceName пишут и в camelCase, и в snake_case.
            serviceName = params["serviceName"] ?: params["service_name"] ?: "",
            authority = authority,
            grpcMode = params["mode"]?.trim()?.lowercase() ?: "",
            publicKey = params["pbk"] ?: "",
            shortId = params["sid"] ?: ""
        )
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isEmpty()) return emptyMap()
        val result = HashMap<String, String>()
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            val eq = part.indexOf('=')
            if (eq < 0) {
                result[urlDecode(part)] = ""
            } else {
                result[urlDecode(part.substring(0, eq))] = urlDecode(part.substring(eq + 1))
            }
        }
        return result
    }

    /** reality public_key должен быть 32 байта в base64 (URL-safe или обычном). */
    private fun isValidRealityKey(rawKey: String): Boolean {
        val key = rawKey.trim()
        if (key.isEmpty()) return false
        val decoded = try {
            Base64.getUrlDecoder().decode(key)
        } catch (_: IllegalArgumentException) {
            try {
                Base64.getMimeDecoder().decode(key)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        return decoded != null && decoded.size == 32
    }

    private fun parseVless(uriStr: String, tag: String): JSONObject? {
        return try {
            val uri = parseVlessUri(uriStr) ?: return null
            val fp = if (uri.fingerprint in validFingerprints) uri.fingerprint else "chrome"
            val tlsEnabled = uri.security == "tls" || uri.security == "reality"

            val obj = JSONObject().apply {
                put("type", "vless")
                put("tag", tag)
                put("server", uri.host)
                put("server_port", uri.port)
                put("uuid", uri.uuid)
                // flow (vision) живёт только на tcp+tls: с ws/grpc или безопасным
                // «неизвестным» значением sing-box отклонил бы весь конфиг.
                if (uri.flow.isNotEmpty() && uri.flow in validFlows && tlsEnabled && uri.type == "tcp") {
                    put("flow", uri.flow)
                }
            }

            if (tlsEnabled) {
                val tls = JSONObject().apply {
                    put("enabled", true)
                    put("server_name", uri.sni)
                    put("utls", JSONObject().put("enabled", true).put("fingerprint", fp))
                }
                if (uri.security == "reality") {
                    if (!isValidRealityKey(uri.publicKey)) return null
                    tls.put("reality", JSONObject().apply {
                        put("enabled", true)
                        put("public_key", uri.publicKey.trim())
                        put("short_id", uri.shortId)
                    })
                }
                obj.put("tls", tls)
            }

            if (uri.type == "ws") {
                obj.put("transport", JSONObject().apply {
                    put("type", "ws")
                    put("path", uri.path)
                    put("headers", JSONObject().put("Host", uri.wsHost))
                })
            } else if (uri.type == "grpc") {
                obj.put("transport", JSONObject().apply {
                    put("type", "grpc")
                    put("service_name", uri.serviceName)
                    // Xray `mode=multi` (multiMode) держит keepalive без активных стримов;
                    // в sing-box это permit_without_stream. Режим `gun` — поведение по умолчанию.
                    if (uri.grpcMode == GRPC_MODE_MULTI) put("permit_without_stream", true)
                })
            }

            obj
        } catch (e: Exception) {
            null
        }
    }
}
