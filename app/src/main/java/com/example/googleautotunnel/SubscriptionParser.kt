package com.example.googleautotunnel

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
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

    /**
     * Узел из подписки до сборки JSON: разобранная ссылка (протокол, хост, отпечаток
     * сервера) и страна из комментария. Строку повторно не парсим.
     */
    private class NodeSource(
        val node: ParsedNode,
        val code: String?
    )

    /**
     * Разобранная ссылка любого поддерживаемого протокола: общие для фильтра регионов
     * и дедупликации поля + сборщик outbound sing-box по готовому тегу.
     */
    private class ParsedNode(
        val host: String,
        val serverKey: String,
        private val builder: (String) -> JSONObject?
    ) {
        fun toOutbound(tag: String): JSONObject? = try {
            builder(tag)
        } catch (_: Exception) {
            null
        }
    }

    const val DEFAULT_DNS_ADDRESS = "1.1.1.1"
    const val ADGUARD_DNS_ADDRESS = "94.140.14.14"
    const val LOCAL_PROXY_PORT = 2080
    const val CLASH_API_ADDRESS = "127.0.0.1:9090"
    const val LOCAL_PROXY_USER = "auto-tunnel"

    /**
     * Отдельный селектор для проб: локальный HTTP-прокси (`http-in`) ходит строго через
     * него, поэтому скан узлов не дёргает рабочий `proxy` и не рвёт соединения пользователя.
     */
    const val PROBE_OUTBOUND_TAG = "probe"

    private const val VLESS_SCHEME = "vless://"
    private const val TROJAN_SCHEME = "trojan://"
    private const val SS_SCHEME = "ss://"
    private const val HYSTERIA2_SCHEME = "hysteria2://"
    private const val HY2_SCHEME = "hy2://"

    /**
     * Схемы ключей узлов, которые парсер превращает в outbound sing-box.
     * По ним же [decodeIfBase64] понимает, что подписка пришла уже развёрнутой.
     */
    val NODE_SCHEMES = listOf(
        VLESS_SCHEME,
        TROJAN_SCHEME,
        SS_SCHEME,
        HYSTERIA2_SCHEME,
        HY2_SCHEME
    )

    private const val TRANSPORT_TCP = "tcp"
    private const val TRANSPORT_WS = "ws"
    private const val TRANSPORT_GRPC = "grpc"

    /**
     * Транспорты, которые собирает этот парсер. Всё остальное (`xhttp`, `httpupgrade`,
     * `splithttp`, …) в sing-box v1.10.7 не поддержано: такой узел молча ходил бы
     * обычным TCP и выглядел живым, но не работал — его отбрасываем на разборе.
     */
    private val SUPPORTED_TRANSPORTS = setOf(TRANSPORT_TCP, TRANSPORT_WS, TRANSPORT_GRPC)

    /** obfs, который понимает sing-box v1.10.7 (`hysteria2.ObfsTypeSalamander`). */
    private const val OBFS_SALAMANDER = "salamander"

    /** Значения `insecure`/`allowInsecure`, которые панели пишут в ссылках. */
    private val INSECURE_VALUES = setOf("1", "true", "yes")

    /**
     * Методы Shadowsocks, которые есть в sing-box v1.10.7 (`shadowsocks.Method`).
     * Неизвестный метод sing-box отверг бы вместе со всем конфигом, поэтому
     * такие узлы отбрасываются на этапе разбора.
     */
    private val supportedShadowsocksMethods = setOf(
        "aes-128-gcm",
        "aes-256-gcm",
        "chacha20-ietf-poly1305",
        "2022-blake3-aes-128-gcm",
        "2022-blake3-aes-256-gcm",
        "2022-blake3-chacha20-poly1305"
    )

    /**
     * Длина PSK в байтах для 2022-методов Shadowsocks. `shadowaead_2022` (sing-box)
     * падает на неверной длине ключа — такой узел нельзя пускать в конфиг.
     */
    private val shadowsocks2022KeySize = mapOf(
        "2022-blake3-aes-128-gcm" to 16,
        "2022-blake3-aes-256-gcm" to 32,
        "2022-blake3-chacha20-poly1305" to 32
    )

    /** Максимум узлов в конфиге (несколько подписок дают больше выбора). */
    private const val MAX_NODES = 80

    /** Больше 4 МБ подписка быть не может: защита от «бесконечного» ответа сервера. */
    private const val MAX_SUBSCRIPTION_BYTES = 4 * 1024 * 1024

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
        adBlockDns: Boolean = false,
        /**
         * Докачка подписок через локальный HTTP-прокси (`127.0.0.1:2080`), когда
         * провайдер режет прямой запрос. Включается только при работающем VPN:
         * прокси поднимает сам туннель, поэтому без него повтор бессмысленен.
         */
        useLocalProxyFallback: Boolean = false
    ): ParseResult {
        val plan = resolveSources(primarySource, fallbacks)
        val sources = plan.primary + plan.backups
        val primaryCount = plan.primary.size

        // Дедупликацию делает seenServers, поэтому здесь достаточно списков:
        // LinkedHashSet тратил память на хэши и не давал никакого выигрыша.
        // Прямые ключи пользователя отделены от узлов подписок: они всегда первые
        // и не режутся мягкой квотой по странам.
        val directNodes = ArrayList<NodeSource>()
        val regionalNodes = ArrayList<NodeSource>()
        val unknownNodes = ArrayList<NodeSource>()
        // Один и тот же сервер часто приходит из нескольких подписок с разными тегами.
        val seenServers = HashSet<String>()
        var lastError: Exception? = null

        for ((srcIndex, src) in sources.withIndex()) {
            // Резервные подписки не качаем, если пользовательские уже дали достаточно
            // региональных узлов. Пользовательские источники (подписки и прямые ключи)
            // читаем целиком — обрыв по MAX_COLLECTED относится только к резервным.
            if (srcIndex >= primaryCount && regionalNodes.size >= MAX_COLLECTED) break
            // Прямые ключи: источник, который не является http(s)-ссылкой (сырые ключи
            // или вставленный base64-блок). Квота по странам к ним не применяется.
            val isDirectSource = srcIndex < plan.directKeySources
            try {
                val rawText = if (isHttpUrl(src)) {
                    downloadText(src, httpProxyPassword, useLocalProxyFallback)
                } else {
                    src
                }
                val allLines = decodeIfBase64(rawText)
                    .lines()
                    .map { it.trim() }
                    .filter { isNodeLine(it) }

                for (line in allLines) {
                    // Битые и неподдерживаемые строки просто пропускаем: одна плохая
                    // ссылка не должна ронять разбор всей подписки.
                    val node = parseNodeLine(line) ?: continue
                    // Домен в закрытом TLD отбрасываем сразу: Gemini оттуда не работает.
                    if (GeminiRegions.isUnsupportedHost(node.host)) continue

                    val code = GeminiRegions.detect(extractRemark(line))
                    // Регион известен, но Gemini там недоступен — узел не нужен вовсе.
                    if (code != null && GeminiRegions.isUnsupported(code)) continue

                    // Дедупликация по полному «отпечатку» транспорта: один и тот же сервер,
                    // пришедший из разных подписок с разными тегами, остаётся один раз,
                    // а разные WS/gRPC-пути и SNI на том же порту считаются разными узлами.
                    // Этот же отпечаток даёт стабильный тег узла (NodeId), поэтому порядок
                    // серверов в подписке больше не влияет на имена в конфиге.
                    if (!seenServers.add(node.serverKey)) continue

                    if (code == null) {
                        if (unknownNodes.size < MAX_UNKNOWN_NODES) {
                            unknownNodes.add(NodeSource(node, null))
                        }
                    } else if (isDirectSource) {
                        directNodes.add(NodeSource(node, code))
                    } else {
                        regionalNodes.add(NodeSource(node, code))
                    }
                }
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

        fun appendNode(source: NodeSource, code: String?) {
            if (index >= MAX_NODES) return
            val tag = NodeId.tag(code, source.node.serverKey)
            if (!usedTags.add(tag)) return
            val node = source.node.toOutbound(tag) ?: return
            outbounds.put(node)
            nodeTags.put(tag)
            tags.add(tag)
            index++
        }

        // 1. Прямые ключи пользователя — без квоты и всегда первыми.
        for (source in directNodes) appendNode(source, source.code)

        // 2. Узлы HTTP(S)-подписок: мягкая квота на страну + добор overflow по кругу.
        val selected = NodeQuotaSelector.select(
            directCount = index,
            regionalCodes = regionalNodes.map { it.code ?: "" },
            maxNodes = MAX_NODES,
            perCountryQuota = NodeQuotaSelector.PER_COUNTRY_QUOTA
        )
        for (position in selected) {
            val source = regionalNodes[position]
            appendNode(source, source.code)
        }

        // Узлы без понятной страны — только если региональных совсем мало:
        // их выход может оказаться где угодно, поэтому держим их резервом.
        if (nodeTags.length() < MIN_REGION_NODES) {
            for (source in unknownNodes) {
                appendNode(source, null)
            }
        }

        if (nodeTags.length() == 0) {
            throw IllegalStateException(
                lastError?.message
                    ?: "Не найдено ни одного валидного ключа (VLESS, Trojan, Shadowsocks, Hysteria2)"
            )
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

        // Отдельный селектор для проб: http-in смотрит только сюда, поэтому переключение
        // узла при проверке (Clash API /proxies/probe) не трогает рабочий `proxy`.
        val probeOutbounds = JSONArray().apply {
            put("auto")
            for (i in 0 until nodeTags.length()) {
                put(nodeTags.getString(i))
            }
        }
        val probeSelector = JSONObject().apply {
            put("type", "selector")
            put("tag", PROBE_OUTBOUND_TAG)
            put("outbounds", probeOutbounds)
            put("default", "auto")
        }

        val urltest = JSONObject().apply {
            put("type", "urltest")
            put("tag", "auto")
            put("outbounds", nodeTags)
            put("url", "https://www.gstatic.com/generate_204")
            // Пинг раз в 10 минут вместо 3: при выбранном конкретном узле группа auto
            // не используется, и частые пробы только жгли батарею и трафик.
            put("interval", "10m")
            // Группа auto не использовалась 5 минут — sing-box сам усыпляет фоновые
            // пинги, пока к ней снова не обратятся (urltest.idle_timeout, 1.8+).
            put("idle_timeout", "5m")
            put("tolerance", 50)
        }

        val finalOutbounds = JSONArray().apply {
            put(selector)
            put(urltest)
            put(probeSelector)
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
                    // Резолв доменов самих прокси-серверов идёт напрямую: иначе запрос
                    // уходил бы в туннель, которому ещё нужно знать адрес сервера (DNS-loop).
                    // ConfigDnsPatcher трогает только 1.1.1.1 ↔ 94.140.14.14, так что
                    // сервер `local` и это правило AdGuard-режим не ломает.
                    put(
                        JSONObject()
                            .put("tag", "local")
                            .put("address", "local")
                            .put("detour", "direct")
                    )
                })
                put("rules", JSONArray().apply {
                    put(JSONObject().put("outbound", "any").put("server", "local"))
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
                    // Локальный прокси (пробы скана) ходит строго через probe: рабочий
                    // селектор `proxy` при этом не меняется и соединения не рвутся.
                    put(
                        JSONObject()
                            .put("inbound", JSONArray().put("http-in"))
                            .put("outbound", PROBE_OUTBOUND_TAG)
                    )
                    // Локальные подсети — мимо туннеля: критично для Split Tunneling EXCLUDE,
                    // иначе запросы к 192.168.x.x/10.x.x.x заворачивались бы в VPN.
                    put(JSONObject().put("ip_is_private", true).put("outbound", "direct"))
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
     * Отпечаток trojan-сервера. Протокол в начале ключа: одинаковые host:port у разных
     * протоколов — разные узлы, а пароль входит в отпечаток (это часть доступа).
     */
    private fun serverKeyOf(uri: TrojanUri): String = buildString {
        append("trojan|").append(uri.password).append('|')
        append(uri.host).append(':').append(uri.port)
        append('|').append(uri.type)
        append('|').append(uri.sni)
        append('|').append(uri.path)
        append('|').append(uri.serviceName)
    }

    private fun serverKeyOf(uri: ShadowsocksUri): String = buildString {
        append("ss|").append(uri.method).append(':').append(uri.password).append('|')
        append(uri.host).append(':').append(uri.port)
    }

    private fun serverKeyOf(uri: Hysteria2Uri): String = buildString {
        append("hysteria2|").append(uri.password).append('|')
        append(uri.host).append(':').append(uri.port)
        append('|').append(uri.sni)
        append('|').append(uri.obfsType).append(':').append(uri.obfsPassword)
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

    /** Схемы ключей, которые приложение понимает как источник узлов (без `://`). */
    val SOURCE_SCHEMES: List<String> = NODE_SCHEMES.map { it.removeSuffix("://") }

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
     * Разложенные по приоритету источники:
     *  - [primary] — пользовательские: сначала блок прямых ключей (если есть),
     *    затем http(s)-подписки;
     *  - [backups] — резервные подписки (качаются, только если своих узлов мало);
     *  - [directKeySources] — сколько первых элементов [primary] являются прямыми
     *    ключами. Их узлы получают приоритет и не режутся квотой по странам.
     */
    private class SourcePlan(
        val primary: List<String>,
        val backups: List<String>,
        val directKeySources: Int
    )

    /**
     * Разделяет пользовательские источники и резервные:
     *  - прямые ключи (`vless://`, `trojan://`, ...) идут первыми, чтобы публичная
     *    подписка не вытеснила их за лимит MAX_NODES;
     *  - http(s)-ссылки качаются по отдельности;
     *  - если среди строк нет ни одной http(s)-ссылки (сырые ключи или base64),
     *    возвращаем текст целиком без резервных подписок.
     */
    private fun resolveSources(
        primarySource: String,
        fallbacks: List<String>
    ): SourcePlan {
        val lines = splitSourceUrls(primarySource)
        if (lines.isEmpty() || lines.none { isHttpUrl(it) }) {
            // Всё, что вставлено напрямую, — пользовательские ключи: приоритет.
            return SourcePlan(listOf(primarySource), emptyList(), 1)
        }
        val rawLines = lines.filterNot { isHttpUrl(it) }
        val httpUrls = lines.filter { isHttpUrl(it) }
        val primary = ArrayList<String>(httpUrls.size + 1)
        if (rawLines.isNotEmpty()) {
            primary.add(rawLines.joinToString("\n"))
        }
        primary.addAll(httpUrls)
        return SourcePlan(primary, fallbacks, if (rawLines.isEmpty()) 0 else 1)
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

    /**
     * Скачивание подписки: сначала напрямую, а при включённом [useLocalProxyFallback]
     * — повтор через локальный HTTP-прокси туннеля (`127.0.0.1:2080`).
     *
     * Провайдеры и GitHub периодически режут прямой запрос даже при работающем VPN:
     * локальный прокси уже ходит через выбранный узел, поэтому второй попытке сеть
     * обычно доступна. Если не вышло и через прокси, наружу уходит понятная ошибка
     * с обеими причинами.
     */
    private fun downloadText(
        urlStr: String,
        httpProxyPassword: String,
        useLocalProxyFallback: Boolean
    ): String {
        try {
            return downloadDirect(urlStr)
        } catch (directError: Exception) {
            if (!useLocalProxyFallback) throw directError
            try {
                return downloadViaLocalProxy(urlStr, httpProxyPassword)
            } catch (proxyError: Exception) {
                throw IllegalStateException(
                    "${directError.message ?: "прямой запрос не удался"}; " +
                        "через локальный прокси: ${proxyError.message ?: "ошибка"}"
                )
            }
        }
    }

    /** Прямой запрос без прокси — обычный путь загрузки подписки. */
    private fun downloadDirect(urlStr: String): String {
        val conn = (URL(urlStr).openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
            configureSubscriptionConnection()
        }
        return readSubscription(conn)
    }

    /**
     * Повтор через локальный HTTP-прокси sing-box. Пароль тот же, что у `http-in`
     * (см. [LOCAL_PROXY_USER]); без него прокси ответил бы 407.
     */
    private fun downloadViaLocalProxy(urlStr: String, httpProxyPassword: String): String {
        val proxy = Proxy(
            Proxy.Type.HTTP,
            InetSocketAddress("127.0.0.1", LOCAL_PROXY_PORT)
        )
        val conn = (URL(urlStr).openConnection(proxy) as HttpURLConnection).apply {
            configureSubscriptionConnection()
            // Прокси-соединение не переиспользуем: иначе keep-alive держал бы
            // сокет после отключения туннеля.
            setRequestProperty("Connection", "close")
            LocalProxyAuth.authorize(this, LOCAL_PROXY_USER, httpProxyPassword)
        }
        return readSubscription(conn)
    }

    /** Общие таймауты и заголовки подписки. */
    private fun HttpURLConnection.configureSubscriptionConnection() {
        connectTimeout = 8_000
        readTimeout = 8_000
        instanceFollowRedirects = true
        requestMethod = "GET"
        // Некоторые панели отдают подписку только «обычному» клиенту.
        setRequestProperty("User-Agent", "GoogleAutoTunnel/1.0")
    }

    /** Чтение ответа: понятная ошибка на не-2xx, лимит размера и [disconnect]. */
    private fun readSubscription(conn: HttpURLConnection): String {
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.errorStream?.close()
                throw IllegalStateException("HTTP $code при загрузке подписки")
            }
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_SUBSCRIPTION_BYTES) {
                        throw IllegalStateException("Подписка превышает лимит 4 МБ")
                    }
                    out.write(buf, 0, read)
                }
                out.toString(Charsets.UTF_8.name())
            }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Подписка обычно приходит одним base64-блоком. Разворачиваем её, только если внутри
     * нет ни одного узнаваемого ключа: `vless://`, `trojan://`, `ss://`, `hysteria2://`,
     * `hy2://`. Иначе обычный текст с одной ссылкой был бы «раскодирован» в мусор.
     */
    private fun decodeIfBase64(text: String): String {
        if (NODE_SCHEMES.any { text.contains(it, ignoreCase = true) }) return text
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
        val shortId: String,
        /** `insecure=1` / `allowInsecure=1`: самоподписанный сертификат узла. */
        val insecure: Boolean = false
    )

    private fun parseVlessUri(uriStr: String): VlessUri? {
        val link = parseLink(uriStr, VLESS_SCHEME, 443) ?: return null
        val params = link.params
        // Неподдерживаемый транспорт (xhttp, httpupgrade, splithttp, …) в конфиг
        // не пускаем: sing-box собрал бы из него мёртвый TCP-узел.
        val transport = transportOf(params)
        if (transport !in SUPPORTED_TRANSPORTS) return null
        // `authority` (Xray gRPC) — это то же, что SNI для TLS: без него Google/TLS-хост
        // получает запрос с чужим именем и соединение рвётся.
        val authority = params["authority"]?.trim() ?: ""
        val sniParam = params["sni"]?.trim() ?: params["peer"]?.trim() ?: ""
        val tlsName = sniParam.ifEmpty { authority.ifEmpty { link.host } }
        return VlessUri(
            uuid = link.userInfo,
            host = link.host,
            port = link.port,
            security = params["security"] ?: "none",
            sni = tlsName,
            // Панели пишут отпечаток и как `fp`, и как `fingerprint`.
            fingerprint = fingerprintOf(params),
            flow = params["flow"]?.trim()?.lowercase() ?: "",
            type = transport,
            path = params["path"] ?: "/",
            wsHost = params["host"]?.trim() ?: tlsName,
            // serviceName пишут и в camelCase, и в snake_case.
            serviceName = params["serviceName"] ?: params["service_name"] ?: "",
            authority = authority,
            grpcMode = params["mode"]?.trim()?.lowercase() ?: "",
            publicKey = params["pbk"] ?: "",
            shortId = params["sid"] ?: "",
            insecure = insecureOf(params)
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

    /**
     * Разобранная «шапка» ссылки `scheme://userinfo@host:port?query#remark`.
     * Одна разборка на все протоколы: vless, trojan, ss (SIP002) и hysteria2.
     */
    private data class LinkParts(
        val userInfo: String,
        val host: String,
        val port: Int,
        val params: Map<String, String>
    )

    private fun parseLink(uriStr: String, scheme: String, defaultPort: Int): LinkParts? {
        if (!uriStr.startsWith(scheme, ignoreCase = true)) return null
        var body = uriStr.substring(scheme.length)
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
        // Пароли trojan/hysteria2 могут содержать «+»: он не должен стать пробелом.
        val userInfo = percentDecode(body.substring(0, at)).trim()
        if (userInfo.isEmpty()) return null
        val (host, port) = splitHostPort(body.substring(at + 1), defaultPort) ?: return null
        return LinkParts(userInfo, host, port, parseQuery(query))
    }

    /** `host:port`, `[v6]:port` или просто `host` → (host, port). */
    private fun splitHostPort(hostPart: String, defaultPort: Int): Pair<String, Int>? {
        if (hostPart.isEmpty()) return null
        if (hostPart.startsWith("[")) {
            // IPv6 в скобках: [fd00::1]:443
            val end = hostPart.indexOf(']')
            if (end <= 1) return null
            val host = hostPart.substring(1, end)
            if (host.isEmpty()) return null
            val port = hostPart.substring(end + 1).removePrefix(":").toIntOrNull() ?: defaultPort
            return host to usablePort(port, defaultPort)
        }
        val colon = hostPart.lastIndexOf(':')
        if (colon < 0) return hostPart to defaultPort
        val host = hostPart.substring(0, colon)
        if (host.isEmpty()) return null
        val port = hostPart.substring(colon + 1).toIntOrNull() ?: defaultPort
        return host to usablePort(port, defaultPort)
    }

    private fun usablePort(port: Int, defaultPort: Int): Int =
        if (port in 1..65535) port else defaultPort

    /** TLS-имя узла: `sni` → `peer` → `authority` (Xray gRPC) → адрес сервера. */
    private fun tlsServerName(params: Map<String, String>, host: String): String {
        val sni = params["sni"]?.trim() ?: params["peer"]?.trim() ?: ""
        val authority = params["authority"]?.trim() ?: ""
        return sni.ifEmpty { authority.ifEmpty { host } }
    }

    /** Отпечаток uTLS: панели пишут и `fp`, и `fingerprint`; неизвестный → chrome. */
    private fun fingerprintOf(params: Map<String, String>): String {
        val raw = (params["fp"] ?: params["fingerprint"])?.trim()?.lowercase() ?: ""
        return if (raw in validFingerprints) raw else "chrome"
    }

    /** `insecure=1` / `allowInsecure=1`: у узла самоподписанный сертификат. */
    private fun insecureOf(params: Map<String, String>): Boolean {
        val raw = params["insecure"] ?: params["allowInsecure"] ?: params["allow_insecure"]
            ?: return false
        return raw.trim().lowercase() in INSECURE_VALUES
    }

    /**
     * Транспорт из параметра `type`: `ws`/`grpc` собираются в `transport`, остальное —
     * обычный TCP. Неизвестное значение не подменяем на tcp, чтобы не сдвигать
     * отпечаток сервера (а с ним и стабильный тег узла).
     */
    private fun transportOf(params: Map<String, String>): String {
        return when (val raw = params["type"]?.trim()?.lowercase() ?: "") {
            "", "tcp", "raw", "none" -> TRANSPORT_TCP
            "ws", "websocket" -> TRANSPORT_WS
            "grpc" -> TRANSPORT_GRPC
            else -> raw
        }
    }

    /**
     * Процентное декодирование по RFC 3986: «+» остаётся плюсом, а не превращается
     * в пробел — иначе ломались бы пароли trojan/hysteria2 и base64-ключи.
     */
    private fun percentDecode(value: String): String {
        if (!value.contains('%')) return value
        val result = StringBuilder(value.length)
        val utf8 = ByteArrayOutputStream()
        fun flush() {
            if (utf8.size() > 0) {
                result.append(String(utf8.toByteArray(), Charsets.UTF_8))
                utf8.reset()
            }
        }
        var index = 0
        while (index < value.length) {
            val char = value[index]
            if (char == '%' && index + 2 < value.length) {
                val decoded = value.substring(index + 1, index + 3).toIntOrNull(16)
                if (decoded != null) {
                    utf8.write(decoded)
                    index += 3
                    continue
                }
            }
            flush()
            result.append(char)
            index++
        }
        flush()
        return result.toString()
    }

    /**
     * Base64 в байтах: понимает и обычный, и URL-safe алфавит, и строки без `=`.
     * Для PSK-ключей нужны именно байты — переводить их в строку нельзя.
     */
    private fun decodeBase64Bytes(raw: String): ByteArray? {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return null
        val normalized = cleaned.replace('-', '+').replace('_', '/')
        val padded = when (normalized.length % 4) {
            0 -> normalized
            2 -> "$normalized=="
            3 -> "$normalized="
            else -> return null
        }
        return try {
            Base64.getMimeDecoder().decode(padded)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun decodeBase64Loose(raw: String): String? =
        decodeBase64Bytes(raw)?.let { String(it, Charsets.UTF_8) }

    /** Строка подписки — ключ поддерживаемого протокола? */
    private fun isNodeLine(line: String): Boolean =
        NODE_SCHEMES.any { line.startsWith(it, ignoreCase = true) }

    /**
     * Разбор строки подписки по схеме. Битые и неподдерживаемые строки возвращают
     * null: одна плохая ссылка не должна ронять разбор всей подписки.
     */
    private fun parseNodeLine(line: String): ParsedNode? = when {
        line.startsWith(VLESS_SCHEME, ignoreCase = true) -> parseVlessUri(line)?.let { uri ->
            ParsedNode(uri.host, serverKeyOf(uri)) { tag -> buildVlessOutbound(uri, tag) }
        }
        line.startsWith(TROJAN_SCHEME, ignoreCase = true) -> parseTrojanUri(line)?.let { uri ->
            ParsedNode(uri.host, serverKeyOf(uri)) { tag -> buildTrojanOutbound(uri, tag) }
        }
        line.startsWith(SS_SCHEME, ignoreCase = true) -> parseShadowsocksUri(line)?.let { uri ->
            ParsedNode(uri.host, serverKeyOf(uri)) { tag -> buildShadowsocksOutbound(uri, tag) }
        }
        line.startsWith(HYSTERIA2_SCHEME, ignoreCase = true) ||
            line.startsWith(HY2_SCHEME, ignoreCase = true) -> parseHysteria2Uri(line)?.let { uri ->
            ParsedNode(uri.host, serverKeyOf(uri)) { tag -> buildHysteria2Outbound(uri, tag) }
        }
        else -> null
    }

    // --- trojan:// ---

    /** Разобранный trojan://: пароль, TLS-имя и транспорт (tcp/ws/grpc). */
    private data class TrojanUri(
        val password: String,
        val host: String,
        val port: Int,
        val sni: String,
        val fingerprint: String,
        val type: String,
        val path: String,
        val wsHost: String,
        val serviceName: String,
        val insecure: Boolean
    )

    private fun parseTrojanUri(uriStr: String): TrojanUri? {
        val link = parseLink(uriStr, TROJAN_SCHEME, 443) ?: return null
        val params = link.params
        // Как и у VLESS: xhttp/httpupgrade/splithttp в sing-box v1.10.7 нет.
        val transport = transportOf(params)
        if (transport !in SUPPORTED_TRANSPORTS) return null
        val tlsName = tlsServerName(params, link.host)
        return TrojanUri(
            password = link.userInfo,
            host = link.host,
            port = link.port,
            sni = tlsName,
            fingerprint = fingerprintOf(params),
            type = transport,
            path = params["path"]?.takeIf { it.isNotEmpty() } ?: "/",
            // `host` из ссылки — значение заголовка Host для WebSocket.
            wsHost = params["host"]?.trim()?.takeIf { it.isNotEmpty() } ?: tlsName,
            serviceName = params["serviceName"] ?: params["service_name"] ?: "",
            insecure = insecureOf(params)
        )
    }

    // --- ss:// (Shadowsocks) ---

    /** Разобранный ss://: метод и пароль уже развёрнуты из base64. */
    private data class ShadowsocksUri(
        val method: String,
        val password: String,
        val host: String,
        val port: Int
    )

    /**
     * Shadowsocks приходит в двух форматах:
     *  - `ss://base64(method:password)@host:port#remark` (SIP002);
     *  - `ss://base64(method:password@host:port)#remark` (старые панели).
     * Неизвестный sing-box метод и битый PSK 2022-метода отбрасываются: такой узел
     * уронил бы сборку всего конфига libbox. Плагины (`?plugin=…`) не поддерживаются —
     * узел останется обычным Shadowsocks.
     */
    private fun parseShadowsocksUri(uriStr: String): ShadowsocksUri? {
        if (!uriStr.startsWith(SS_SCHEME, ignoreCase = true)) return null
        var body = uriStr.substring(SS_SCHEME.length)
        val hash = body.indexOf('#')
        if (hash >= 0) body = body.substring(0, hash)
        // Хвост запроса (`?plugin=…`) не поддерживаем, но он не должен ломать адрес.
        val question = body.indexOf('?')
        if (question >= 0) body = body.substring(0, question)
        body = body.trim()
        if (body.isEmpty()) return null

        val at = body.lastIndexOf('@')
        val credentials: String
        val hostPort: String
        if (at > 0) {
            credentials = ssCredentials(body.substring(0, at))
            hostPort = body.substring(at + 1)
        } else {
            val decoded = decodeBase64Loose(body) ?: return null
            val decodedAt = decoded.lastIndexOf('@')
            if (decodedAt <= 0 || decodedAt == decoded.length - 1) return null
            credentials = decoded.substring(0, decodedAt)
            hostPort = decoded.substring(decodedAt + 1)
        }

        val colon = credentials.indexOf(':')
        if (colon <= 0 || colon == credentials.length - 1) return null
        val method = credentials.substring(0, colon).trim().lowercase()
        val password = credentials.substring(colon + 1).trim()
        if (method !in supportedShadowsocksMethods || password.isEmpty()) return null
        if (!isValidShadowsocksPassword(method, password)) return null
        val (host, port) = splitHostPort(hostPort.trim(), 8388) ?: return null
        return ShadowsocksUri(method, password, host, port)
    }

    /**
     * Учётные данные ss://: либо base64(method:password), либо обычный `method:password`.
     * Base64 принимаем, только если раскодировался известный метод — иначе случайный
     * текст мог бы «удачно» превратиться в мусор.
     */
    private fun ssCredentials(raw: String): String {
        for (candidate in listOf(raw, percentDecode(raw))) {
            val decoded = decodeBase64Loose(candidate)
            if (decoded != null && isShadowsocksCredentials(decoded)) return decoded
        }
        return percentDecode(raw)
    }

    private fun isShadowsocksCredentials(value: String): Boolean =
        value.contains(':') &&
            value.substringBefore(':').trim().lowercase() in supportedShadowsocksMethods

    /**
     * Пароль 2022-методов — base64-PSK нужной длины (несколько ключей через `:`).
     * `shadowaead_2022` в sing-box отвергает конфиг при неверной длине ключа.
     */
    private fun isValidShadowsocksPassword(method: String, password: String): Boolean {
        val expected = shadowsocks2022KeySize[method] ?: return true
        return password.split(':').all { segment ->
            decodeBase64Bytes(segment.trim())?.size == expected
        }
    }

    // --- hysteria2:// и hy2:// ---

    /** Разобранный hysteria2://: пароль, TLS и необязательный obfs salamander. */
    private data class Hysteria2Uri(
        val password: String,
        val host: String,
        val port: Int,
        val sni: String,
        val insecure: Boolean,
        val obfsType: String,
        val obfsPassword: String
    )

    private fun parseHysteria2Uri(uriStr: String): Hysteria2Uri? {
        val scheme =
            if (uriStr.startsWith(HY2_SCHEME, ignoreCase = true)) HY2_SCHEME else HYSTERIA2_SCHEME
        val link = parseLink(uriStr, scheme, 443) ?: return null
        val params = link.params
        // sing-box знает только salamander, а obfs без пароля отвергает целиком,
        // поэтому неподдерживаемый obfs просто не переносим.
        val obfsType = params["obfs"]?.trim()?.lowercase() ?: ""
        val obfsPassword = params["obfs-password"]?.trim()
            ?: params["obfs_password"]?.trim()
            ?: ""
        val obfs = obfsType == OBFS_SALAMANDER && obfsPassword.isNotEmpty()
        return Hysteria2Uri(
            password = link.userInfo,
            host = link.host,
            port = link.port,
            sni = tlsServerName(params, link.host),
            insecure = insecureOf(params),
            obfsType = if (obfs) OBFS_SALAMANDER else "",
            obfsPassword = if (obfs) obfsPassword else ""
        )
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

    /**
     * reality `short_id` — hex-строка до 16 символов (8 байт). sing-box отвергает весь
     * конфиг при нечётной длине или не-hex символах, поэтому такой узел не пускаем.
     * Пустой short_id допустим: сервер сам решает, требовать ли его.
     */
    private fun isValidRealityShortId(raw: String): Boolean {
        val sid = raw.trim()
        if (sid.isEmpty()) return true
        return sid.length <= 16 && sid.length % 2 == 0 && sid.all {
            it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F'
        }
    }

    private fun buildVlessOutbound(uri: VlessUri, tag: String): JSONObject? {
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
            // insecure=1 без reality: самоподписанный сертификат обычного TLS.
            if (uri.insecure && uri.security == "tls") tls.put("insecure", true)
            if (uri.security == "reality") {
                if (!isValidRealityKey(uri.publicKey) || !isValidRealityShortId(uri.shortId)) return null
                tls.put("reality", JSONObject().apply {
                    put("enabled", true)
                    put("public_key", uri.publicKey.trim())
                    put("short_id", uri.shortId)
                })
            }
            obj.put("tls", tls)
        }

        putTransport(obj, uri.type, uri.path, uri.wsHost, uri.serviceName, uri.grpcMode)
        return obj
    }

    /**
     * Trojan всегда ходит по TLS (без него сервер просто не ответит), поэтому `tls`
     * включён безусловно: `enabled`, `server_name` и `utls` — ровно как у vless.
     */
    private fun buildTrojanOutbound(uri: TrojanUri, tag: String): JSONObject {
        val obj = JSONObject().apply {
            put("type", "trojan")
            put("tag", tag)
            put("server", uri.host)
            put("server_port", uri.port)
            put("password", uri.password)
            put("tls", JSONObject().apply {
                put("enabled", true)
                put("server_name", uri.sni)
                put("utls", JSONObject().put("enabled", true).put("fingerprint", uri.fingerprint))
                if (uri.insecure) put("insecure", true)
            })
        }
        putTransport(obj, uri.type, uri.path, uri.wsHost, uri.serviceName, "")
        return obj
    }

    /** Shadowsocks: sing-box v1.10.7 понимает только `method`, `password` и плагины. */
    private fun buildShadowsocksOutbound(uri: ShadowsocksUri, tag: String): JSONObject =
        JSONObject().apply {
            put("type", "shadowsocks")
            put("tag", tag)
            put("server", uri.host)
            put("server_port", uri.port)
            put("method", uri.method)
            put("password", uri.password)
        }

    /**
     * Hysteria2: QUIC + обязательный TLS. `alpn` h3 задаём явно — протокол работает
     * только поверх HTTP/3; uTLS сюда не ставим: QUIC-uTLS в v1.10.7 не нужен.
     */
    private fun buildHysteria2Outbound(uri: Hysteria2Uri, tag: String): JSONObject =
        JSONObject().apply {
            put("type", "hysteria2")
            put("tag", tag)
            put("server", uri.host)
            put("server_port", uri.port)
            put("password", uri.password)
            put("tls", JSONObject().apply {
                put("enabled", true)
                put("server_name", uri.sni)
                put("alpn", JSONArray().put("h3"))
                if (uri.insecure) put("insecure", true)
            })
            if (uri.obfsType.isNotEmpty()) {
                put("obfs", JSONObject().apply {
                    put("type", uri.obfsType)
                    put("password", uri.obfsPassword)
                })
            }
        }

    /**
     * Транспорт v2ray: поля строго из sing-box v1.10.7 — `path` + `headers.Host`
     * для WebSocket и `service_name` (+ `permit_without_stream`) для gRPC.
     */
    private fun putTransport(
        obj: JSONObject,
        type: String,
        path: String,
        wsHost: String,
        serviceName: String,
        grpcMode: String
    ) {
        when (type) {
            TRANSPORT_WS -> obj.put("transport", JSONObject().apply {
                put("type", "ws")
                put("path", path.ifEmpty { "/" })
                if (wsHost.isNotEmpty()) put("headers", JSONObject().put("Host", wsHost))
            })
            TRANSPORT_GRPC -> obj.put("transport", JSONObject().apply {
                put("type", "grpc")
                put("service_name", serviceName)
                // Xray `mode=multi` (multiMode) держит keepalive без активных стримов;
                // в sing-box это permit_without_stream. Режим `gun` — поведение по умолчанию.
                if (grpcMode == GRPC_MODE_MULTI) put("permit_without_stream", true)
            })
        }
    }
}
