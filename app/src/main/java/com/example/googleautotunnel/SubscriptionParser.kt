package com.example.googleautotunnel

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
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
     *
     * [remark] — «человеческое» имя узла уже в разобранном виде: у `vmess://` страна
     * и флаг лежат в поле `ps` внутри base64-JSON, а не после `#`, поэтому комментарий
     * нельзя достать общей регуляркой по строке.
     *
     * [port] и [usesTcp] нужны быстрому TCP-отсеву ([TcpReachabilityFilter]): у
     * hysteria2/tuic транспорт QUIC, и сокет-проба сказала бы о них неправду.
     */
    private class ParsedNode(
        val host: String,
        val serverKey: String,
        val remark: String,
        val port: Int,
        val usesTcp: Boolean,
        private val builder: (String) -> JSONObject?
    ) {
        fun toOutbound(tag: String): JSONObject? = try {
            builder(tag)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * DNS для узла `remote` — только голый IP.
     *
     * Эти же константы уходят в [LibboxPlatformAdapter.openTunInterface] →
     * `VpnService.Builder.addDnsServer()`, который префикс `tcp://` не принимает,
     * поэтому схема добавляется только в конфиге sing-box ([fetchAndBuildConfig]).
     */
    const val DEFAULT_DNS_ADDRESS = "1.1.1.1"

    /** AdGuard DNS (блокировка рекламы). Тоже голый IP — см. [DEFAULT_DNS_ADDRESS]. */
    const val ADGUARD_DNS_ADDRESS = "94.140.14.14"
    const val LOCAL_PROXY_PORT = 2080
    const val CLASH_API_ADDRESS = "127.0.0.1:9090"
    const val LOCAL_PROXY_USER = "auto-tunnel"

    /**
     * Отдельный селектор для проб: локальный HTTP-прокси (`http-in`) ходит строго через
     * него, поэтому скан узлов не дёргает рабочий `proxy` и не рвёт соединения пользователя.
     */
    const val PROBE_OUTBOUND_TAG = "probe"

    /**
     * Сколько независимых слотов для проб собирается в конфиге.
     *
     * Каждый слот — своя пара «selector + локальный HTTP-вход» на собственном порту
     * ([probeProxyPort]). Скан Gemini раздаёт слоты воркерам, поэтому несколько узлов
     * проверяются одновременно, и два потока никогда не переключают один селектор.
     * Слот `0` — прежние `probe` и `http-in` на [LOCAL_PROXY_PORT]: ими по-прежнему
     * пользуются [downloadViaLocalProxy], проверка после смены узла, «доверенный узел»
     * и health-watch.
     */
    const val PROBE_SLOT_COUNT = 4

    /** Тег probe-селектора слота: `probe`, `probe-1`, `probe-2`, … */
    fun probeOutboundTag(slotIndex: Int): String =
        if (slotIndex == 0) PROBE_OUTBOUND_TAG else "$PROBE_OUTBOUND_TAG-$slotIndex"

    /** Тег локального HTTP-входа слота: `http-in`, `http-in-1`, `http-in-2`, … */
    fun probeInboundTag(slotIndex: Int): String =
        if (slotIndex == 0) "http-in" else "http-in-$slotIndex"

    /** Порт локального HTTP-входа слота: 2080, 2081, 2082, … */
    fun probeProxyPort(slotIndex: Int): Int = LOCAL_PROXY_PORT + slotIndex

    private const val VLESS_SCHEME = "vless://"
    private const val TROJAN_SCHEME = "trojan://"
    private const val SS_SCHEME = "ss://"
    private const val HYSTERIA2_SCHEME = "hysteria2://"
    private const val HY2_SCHEME = "hy2://"
    private const val VMESS_SCHEME = "vmess://"
    private const val TUIC_SCHEME = "tuic://"

    /**
     * Схемы ключей узлов, которые парсер превращает в outbound sing-box.
     * По ним же [decodeIfBase64] понимает, что подписка пришла уже развёрнутой.
     */
    val NODE_SCHEMES = listOf(
        VLESS_SCHEME,
        TROJAN_SCHEME,
        SS_SCHEME,
        HYSTERIA2_SCHEME,
        HY2_SCHEME,
        VMESS_SCHEME,
        TUIC_SCHEME
    )

    private const val TRANSPORT_TCP = "tcp"
    private const val TRANSPORT_WS = "ws"
    private const val TRANSPORT_GRPC = "grpc"
    private const val TRANSPORT_HTTPUPGRADE = "httpupgrade"

    /**
     * Заголовок, которым Xray передаёт WebSocket early data. В ссылке это просто
     * `path=/ws?ed=2048`, а sing-box ждёт размер отдельным полем с именем заголовка.
     */
    private const val EARLY_DATA_HEADER_NAME = "Sec-WebSocket-Protocol"

    /** Значения `security=` из ссылок Xray: обычный TLS и Reality (pbk/sid). */
    private const val TLS_SECURITY = "tls"
    private const val REALITY_SECURITY = "reality"

    /**
     * Транспорты, которые собирает этот парсер. `httpupgrade` в sing-box v1.11.15 есть
     * нативно, поэтому он переносится в `transport` как отдельный объект. Всё остальное
     * (`xhttp`, `splithttp`, `kcp`, `quic`, `h2`, …) в v1.11.15 не поддержано: такой узел
     * молча ходил бы обычным TCP и выглядел живым, но не работал — его отбрасываем
     * на разборе.
     */
    private val SUPPORTED_TRANSPORTS = setOf(
        TRANSPORT_TCP,
        TRANSPORT_WS,
        TRANSPORT_GRPC,
        TRANSPORT_HTTPUPGRADE
    )

    /**
     * Методы шифрования VMess, которые понимает sing-box v1.11.15 (`vmess.Security`).
     * Неизвестное значение из `scy` не переносим: `auto` — безопасный дефолт.
     */
    private val supportedVmessSecurities = setOf(
        "auto",
        "none",
        "zero",
        "aes-128-gcm",
        "chacha20-poly1305"
    )

    /** Управление перегрузкой TUIC (sing-box v1.11.15, `tuic.CongestionControl`). */
    private val supportedCongestionControls = setOf("cubic", "new_reno", "bbr")

    /** Режимы доставки UDP в TUIC v5: sing-box понимает только `native` и `quic`. */
    private val supportedUdpRelayModes = setOf("native", "quic")

    /** obfs, который понимает sing-box v1.11.15 (`hysteria2.ObfsTypeSalamander`). */
    private const val OBFS_SALAMANDER = "salamander"

    /** Значения `insecure`/`allowInsecure`, которые панели пишут в ссылках. */
    private val INSECURE_VALUES = setOf("1", "true", "yes")

    /**
     * UUID узлов VLESS/VMess/TUIC: ровно 36 символов `8-4-4-4-12` в hex.
     *
     * Мусорный `id` из подписки — самая частая причина ошибки sing-box
     * `initialize outbound`: ядро падает уже после разбора конфига, и вместе с ним
     * ложится весь туннель. Такой узел отбрасываем на этапе парсинга.
     */
    private val UUID_REGEX = Regex(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
    )

    /**
     * ALPN, которые понимает TUIC v5 в sing-box v1.11.15. Протокол работает только
     * поверх HTTP/3, поэтому `h3` обязан быть в списке: с одним `h2` ядро отклонит
     * outbound целиком.
     */
    private val supportedTuicAlpns = setOf("h3", "h2", "http/1.1")

    /** UUID из ссылки: без этого sing-box упадёт на `initialize outbound`. */
    private fun isValidUuid(raw: String): Boolean = UUID_REGEX.matches(raw.trim())

    /**
     * Методы Shadowsocks, которые есть в sing-box v1.11.15 (`shadowsocks.Method`).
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
    private const val MAX_NODES = 120

    /** Больше 4 МБ подписка быть не может: защита от «бесконечного» ответа сервера. */
    private const val MAX_SUBSCRIPTION_BYTES = 4 * 1024 * 1024

    /** Таймаут загрузки подписки: прямой запрос и повтор через локальный прокси. */
    private const val SUBSCRIPTION_TIMEOUT_MS = 8_000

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

    /**
     * @param tcpProber быстрый TCP-отсев узлов подписки (см. [TcpReachabilityFilter]).
     *   `null` (по умолчанию) — пробы не выполняются: юнит-тесты и разбор без сети
     *   не должны ходить в интернет. Сервис передаёт [TcpReachabilityFilter.probeTcp].
     */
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
        useLocalProxyFallback: Boolean = false,
        tcpProber: ((host: String, port: Int, timeoutMs: Int) -> Int)? = null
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
            // Резервные (бесплатные) подписки нужны, только когда пользовательские
            // источники не дали НИ ОДНОГО узла. Иначе при одной рабочей своей ссылке
            // сверху доливались бы чужие подписки, и в списке серверов появлялись бы
            // узлы, которых пользователь не просил.
            if (srcIndex == primaryCount &&
                (directNodes.isNotEmpty() || regionalNodes.isNotEmpty() ||
                    unknownNodes.isNotEmpty())
            ) {
                break
            }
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

                    // Комментарий берём из разобранного узла: у vmess:// страна лежит
                    // в поле ps внутри base64-JSON, а не после #. Без этого все
                    // vmess-узлы потеряли бы страну и ушли в резерв EU-*.
                    val code = GeminiRegions.detect(node.remark)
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

        // 2. Быстрый TCP-отсев подписок: мёртвые серверы выкидываются ДО квот и лимита
        // узлов, а живые идут от быстрых к медленным. Прямые ключи не фильтруются —
        // пользователь добавил их осознанно.
        val rankedRegional = rankByTcpReachability(regionalNodes, tcpProber)

        // 3. Узлы HTTP(S)-подписок: мягкая квота на страну + добор overflow по кругу.
        val selected = NodeQuotaSelector.select(
            directCount = index,
            regionalCodes = rankedRegional.map { it.code ?: "" },
            maxNodes = MAX_NODES,
            perCountryQuota = NodeQuotaSelector.PER_COUNTRY_QUOTA
        )
        for (position in selected) {
            val source = rankedRegional[position]
            appendNode(source, source.code)
        }

        // Узлы без понятной страны — только если региональных совсем мало:
        // их выход может оказаться где угодно, поэтому держим их резервом.
        if (nodeTags.length() < MIN_REGION_NODES) {
            for (source in rankByTcpReachability(unknownNodes, tcpProber)) {
                appendNode(source, null)
            }
        }

        if (nodeTags.length() == 0) {
            throw IllegalStateException(
                lastError?.message
                    ?: "Не найдено ни одного валидного ключа " +
                    "(VLESS, VMess, Trojan, Shadowsocks, Hysteria2, TUIC)"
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

        // Селекторы проб: у каждого слота свой собственный selector, поэтому параллельные
        // воркеры скана не переключают узел друг у друга. Рабочий `proxy` они не трогают.
        val probeSelectors = JSONArray().apply {
            for (slotIndex in 0 until PROBE_SLOT_COUNT) {
                val slotOutbounds = JSONArray().apply {
                    put("auto")
                    for (i in 0 until nodeTags.length()) {
                        put(nodeTags.getString(i))
                    }
                }
                put(
                    JSONObject().apply {
                        put("type", "selector")
                        put("tag", probeOutboundTag(slotIndex))
                        put("outbounds", slotOutbounds)
                        put("default", "auto")
                    }
                )
            }
        }

        val urltest = JSONObject().apply {
            put("type", "urltest")
            put("tag", "auto")
            put("outbounds", nodeTags)
            put("url", "https://www.gstatic.com/generate_204")
            // Пинг раз в 10 минут вместо 3: при выбранном конкретном узле группа auto
            // не используется, и частые пробы только жгли батарею и трафик.
            put("interval", "10m")
            // sing-box отвергает конфиг целиком (`initialize outbound`), если
            // idle_timeout МЕНЬШЕ interval: раньше было 5m < 10m и туннель не поднимался.
            // Группа auto не использовалась 30 минут — sing-box сам усыпляет фоновые
            // пинги, пока к ней снова не обратятся (urltest.idle_timeout, 1.8+).
            put("idle_timeout", "30m")
            put("tolerance", 50)
        }

        val finalOutbounds = JSONArray().apply {
            put(selector)
            put(urltest)
            for (i in 0 until probeSelectors.length()) {
                put(probeSelectors.getJSONObject(i))
            }
            for (i in 0 until outbounds.length()) {
                put(outbounds.getJSONObject(i))
            }
            put(JSONObject().put("type", "direct").put("tag", "direct"))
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
                // Основной резолвер — явно: без `final` sing-box берёт первый сервер
                // списка, и порядок `servers` стал бы частью поведения.
                put("final", "remote")
                put("servers", JSONArray().apply {
                    put(
                        JSONObject()
                            .put("tag", "remote")
                            // DNS поверх TCP: на части узлов UDP-релей сломан (или режется
                            // провайдером), и обычный UDP/53 через `detour: proxy` не отвечал.
                            // Схема живёт только здесь: в TUN уходят голые IP
                            // ([DEFAULT_DNS_ADDRESS]).
                            .put(
                                "address",
                                "tcp://" +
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
                    // Все DNS-запросы (в том числе от локальных `http-in*`, через которые
                    // сканер пробует узел в селекторах `probe*`) резолвятся напрямую сервером
                    // `local`. Иначе имя gemini.google.com резолвилось бы сервером `remote`
                    // с `detour: proxy`, то есть через рабочий узел: пока он мёртв, проба
                    // живого узла в `probe` ждала бы DNS от мёртвого `proxy`.
                    put(JSONObject().put("outbound", "any").put("server", "local"))
                    // Явная страховка для входящих http-in*: останется верной, даже если
                    // общее правило выше когда-нибудь поменяют.
                    put(
                        JSONObject()
                            .put(
                                "inbound",
                                JSONArray().apply {
                                    for (slotIndex in 0 until PROBE_SLOT_COUNT) {
                                        put(probeInboundTag(slotIndex))
                                    }
                                }
                            )
                            .put("server", "local")
                    )
                })
            })
            put("inbounds", JSONArray().apply {
                // Адреса TUN — один массив `address`: в sing-box v1.11 поля
                // `inet4_address`/`inet6_address` помечены Deprecated (option/tun.go,
                // "merged to Address"). MTU совпадает с TUN в LibboxPlatformAdapter.
                put(JSONObject().apply {
                    put("type", "tun")
                    put("tag", "tun-in")
                    put("address", JSONArray().put("172.19.0.1/30").put("fdfe:dcba:9876::1/126"))
                    // MTU = 1500, как у Ethernet/Wi-Fi: при 1280 крупные пакеты дробились
                    // и скорость проседала.
                    put("mtu", 1500)
                    put("auto_route", true)
                    put("stack", "gvisor")
                })
                // Локальные HTTP-входы слотов проб: каждый на своём порту (2080..2083),
                // чтобы параллельные пробы скана не стояли в очереди друг за другом.
                for (slotIndex in 0 until PROBE_SLOT_COUNT) {
                    put(JSONObject().apply {
                        put("type", "http")
                        put("tag", probeInboundTag(slotIndex))
                        put("listen", "127.0.0.1")
                        put("listen_port", probeProxyPort(slotIndex))
                        if (httpProxyPassword.isNotEmpty()) {
                            put("users", JSONArray().apply {
                                put(JSONObject().apply {
                                    put("username", LOCAL_PROXY_USER)
                                    put("password", httpProxyPassword)
                                })
                            })
                        }
                    })
                }
            })
            put("outbounds", finalOutbounds)
            put("route", JSONObject().apply {
                put("rules", JSONArray().apply {
                    // v1.11.x: поля `sniff` у входящих больше нет (option/inbound.go —
                    // "Deprecated: Use rule action instead"), поэтому протоколы
                    // распознаём первым правилом-действием.
                    put(JSONObject().put("action", "sniff"))
                    // DNS (в том числе от локальных `http-in*`, через которые сканер
                    // пробует узел в селекторах `probe*`) уходит во внутренний DNS
                    // sing-box. Раньше это делал outbound `{"type":"dns","tag":"dns-out"}`.
                    put(JSONObject().put("protocol", "dns").put("action", "hijack-dns"))
                    // Локальный прокси слота (пробы скана) ходит строго через свой probe-
                    // селектор: рабочий `proxy` при этом не меняется и соединения не рвутся,
                    // а два воркера не переключают один селектор друг у друга.
                    for (slotIndex in 0 until PROBE_SLOT_COUNT) {
                        put(
                            JSONObject()
                                .put("inbound", JSONArray().put(probeInboundTag(slotIndex)))
                                .put("outbound", probeOutboundTag(slotIndex))
                        )
                    }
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
     * Пароль локального `http-in` из готового конфига.
     *
     * `null` — блока `users` нет (прокси без авторизации) или конфиг не разобрался.
     * Нужен, чтобы сверить пароль в старом кэше (`CACHE_FILE_NAME`) с настройками:
     * расхождение даёт вечный `HTTP 407` на каждой пробе Gemini.
     */
    fun localProxyPasswordOf(configJson: String): String? {
        val inbound = httpInboundOf(configJson) ?: return null
        val users = inbound.optJSONArray("users") ?: return null
        val user = users.optJSONObject(0) ?: return null
        return user.optString("password", "").takeIf { it.isNotEmpty() }
    }

    /**
     * Приводит `users` **всех** локальных HTTP-входов (`http-in`, `http-in-1`, …)
     * к актуальному паролю из настроек.
     *
     * Возвращает **тот же** объект строки, если менять нечего: сервис по этой проверке
     * понимает, что кэш конфига не нужно переписывать. Расхождение хотя бы на одном
     * входе даёт `HTTP 407` для пробы, которая пришла именно на его порт, поэтому
     * слоты правятся все сразу, а не только первый.
     */
    fun ensureLocalProxyPassword(configJson: String, password: String): String {
        val root = try {
            JSONObject(configJson)
        } catch (_: Exception) {
            return configJson
        }
        val inbounds = root.optJSONArray("inbounds") ?: return configJson
        var changed = false
        for (index in 0 until inbounds.length()) {
            val inbound = inbounds.optJSONObject(index) ?: continue
            if (inbound.optString("type") != "http") continue
            if (applyLocalProxyPassword(inbound, password)) changed = true
        }
        // Ничего не менялось — возвращаем исходную ссылку, а не пересобранный JSON.
        return if (changed) root.toString() else configJson
    }

    /**
     * Синхронизирует `users` одного HTTP-входа.
     *
     * @return `true`, если блок пришлось изменить (значит, конфиг надо переписать).
     */
    private fun applyLocalProxyPassword(inbound: JSONObject, password: String): Boolean {
        val current = inbound.optJSONArray("users")
        if (password.isEmpty()) {
            // Пустой пароль = прокси без авторизации: блок users не нужен.
            if (current == null) return false
            inbound.remove("users")
            return true
        }
        if (current != null && current.length() == 1) {
            val user = current.optJSONObject(0)
            if (user != null &&
                user.optString("username", "") == LOCAL_PROXY_USER &&
                user.optString("password", "") == password
            ) {
                return false
            }
        }
        inbound.put(
            "users",
            JSONArray().put(
                JSONObject()
                    .put("username", LOCAL_PROXY_USER)
                    .put("password", password)
            )
        )
        return true
    }

    /** Первый inbound `http*` из конфига: по типу `http`, а не по позиции в массиве. */
    private fun httpInboundOf(configJson: String): JSONObject? {
        val root = try {
            JSONObject(configJson)
        } catch (_: Exception) {
            return null
        }
        val inbounds = root.optJSONArray("inbounds") ?: return null
        for (index in 0 until inbounds.length()) {
            val inbound = inbounds.optJSONObject(index) ?: continue
            if (inbound.optString("type") == "http") return inbound
        }
        return null
    }

    /**
     * Быстрый TCP-отсев узлов подписки: мёртвые серверы отбрасываются, живые идут
     * от быстрых к медленным (см. [TcpReachabilityFilter]).
     *
     * Перед пробами список чередуется по странам ([NodeQuotaSelector.interleaveByCountry]):
     * проверяется ограниченное число кандидатов, и без чередования в них попали бы
     * только первые строки одной «толстой» страны, а другие регионы остались бы
     * непроверенными.
     *
     * Без [tcpProber] (юнит-тесты, разбор без сети) список возвращается как есть.
     */
    private fun rankByTcpReachability(
        nodes: List<NodeSource>,
        tcpProber: ((host: String, port: Int, timeoutMs: Int) -> Int)?
    ): List<NodeSource> {
        if (tcpProber == null || nodes.size <= 1) return nodes
        val balanced = NodeQuotaSelector.interleaveByCountry(nodes) { it.code ?: "" }
        return TcpReachabilityFilter.filterAndRank(
            items = balanced,
            endpointOf = { source ->
                TcpReachabilityFilter.Endpoint(
                    host = source.node.host,
                    port = source.node.port,
                    usesTcp = source.node.usesTcp
                )
            },
            probe = tcpProber
        )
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
        // Заголовок Host для WS: CDN-узлы на одном IP с разными Host — разные сайты,
        // без него они склеивались в один узел.
        append('|').append(uri.wsHost)
        // Reality-ключи — часть доступа: узлы на одном адресе с разными pbk/sid разные.
        append('|').append(uri.publicKey)
        append('|').append(uri.shortId)
    }

    /**
     * Отпечаток trojan-сервера. Протокол в начале ключа: одинаковые host:port у разных
     * протоколов — разные узлы, а пароль входит в отпечаток (это часть доступа).
     * Reality-ключи тоже входят: два узла на одном адресе с разными `pbk` — разные серверы.
     */
    private fun serverKeyOf(uri: TrojanUri): String = buildString {
        append("trojan|").append(uri.password).append('|')
        append(uri.host).append(':').append(uri.port)
        append('|').append(uri.type)
        append('|').append(uri.sni)
        append('|').append(uri.path)
        append('|').append(uri.serviceName)
        append('|').append(uri.security)
        append('|').append(uri.publicKey)
        append('|').append(uri.shortId)
        // Host заголовка WS: разные сайты за одним CDN-адресом — разные узлы.
        append('|').append(uri.wsHost)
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
     * Отпечаток VMess-сервера: протокол, UUID, адрес, транспорт, TLS-имя и путь.
     * `ps` (имя узла) в отпечаток не входит — переименование в подписке не должно
     * сбрасывать избранное и кэш проверок.
     */
    private fun serverKeyOf(uri: VmessUri): String = buildString {
        append("vmess|").append(uri.uuid).append('|')
        append(uri.host).append(':').append(uri.port)
        append('|').append(uri.type)
        append('|').append(uri.sni)
        append('|').append(uri.path)
        append('|').append(uri.wsHost)
        append('|').append(uri.security)
        append('|').append(uri.tls)
    }

    /** Отпечаток TUIC-сервера: UUID и пароль — часть доступа, поэтому входят в ключ. */
    private fun serverKeyOf(uri: TuicUri): String = buildString {
        append("tuic|").append(uri.uuid).append(':').append(uri.password).append('|')
        append(uri.host).append(':').append(uri.port)
        append('|').append(uri.sni)
        append('|').append(uri.congestionControl)
        append('|').append(uri.udpRelayMode)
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
     * Ссылка/ключ внутри произвольного текста: `https://…`, `vless://…`, `vmess://…`,
     * `trojan://…`, `ss://…`, `hy2://…`, `hysteria2://…`, `tuic://…`.
     * Останавливается на пробеле, кавычке и `<`.
     */
    private val SOURCE_TOKEN_REGEX = Regex(
        "(?i)(?:hysteria2://|https?://|vless://|vmess://|trojan://|hy2://|ss://|tuic://)" +
            "[^\\s\"'<>]+"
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
     *  - [backups] — резервные подписки (качаются, только если свои источники
     *    не дали ни одного узла);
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
     * Повтор через локальный HTTP-прокси sing-box.
     *
     * Идём своим `CONNECT`-туннелем ([LocalProxyHttpClient]): `HttpURLConnection` не
     * отправляет `Proxy-Authorization` в первом `CONNECT` и получает от `http-in`
     * `authentication failed, no Proxy-Authorization header` ещё до `Authenticator`.
     * Пароль тот же, что у `http-in` (см. [LOCAL_PROXY_USER]): без него прокси ответил бы 407.
     */
    private fun downloadViaLocalProxy(urlStr: String, httpProxyPassword: String): String {
        val response = try {
            LocalProxyHttpClient.get(
                url = urlStr,
                proxyPassword = httpProxyPassword,
                timeoutMs = SUBSCRIPTION_TIMEOUT_MS,
                headers = mapOf("User-Agent" to "GoogleAutoTunnel/1.0"),
                followRedirects = true,
                maxBodyBytes = MAX_SUBSCRIPTION_BYTES
            )
        } catch (e: java.io.IOException) {
            throw IllegalStateException(e.message ?: "локальный прокси не ответил")
        }
        if (response.statusCode !in 200..299) {
            throw IllegalStateException("HTTP ${response.statusCode} при загрузке подписки")
        }
        return response.body
    }

    /** Общие таймауты и заголовки подписки. */
    private fun HttpURLConnection.configureSubscriptionConnection() {
        connectTimeout = SUBSCRIPTION_TIMEOUT_MS
        readTimeout = SUBSCRIPTION_TIMEOUT_MS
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
     * `hy2://`, `vmess://`, `tuic://`. Иначе обычный текст с одной ссылкой был бы
     * «раскодирован» в мусор.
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
        // Неподдерживаемый транспорт (xhttp, splithttp, kcp, quic, h2, …) в конфиг
        // не пускаем: sing-box собрал бы из него мёртвый TCP-узел.
        val transport = transportOf(params)
        if (transport !in SUPPORTED_TRANSPORTS) return null
        // `id` обязан быть UUID: иначе sing-box падает на `initialize outbound`.
        if (!isValidUuid(link.userInfo)) return null
        val security = params["security"]?.trim()?.lowercase() ?: "none"
        val publicKey = params["pbk"] ?: ""
        val shortId = params["sid"] ?: ""
        // Reality без валидного 32-байтного ключа (или с кривым short_id) ядро
        // отвергает целиком вместе с конфигом — узел отбрасываем сразу.
        if (security == REALITY_SECURITY &&
            (!isValidRealityKey(publicKey) || !isValidRealityShortId(shortId))
        ) {
            return null
        }
        // `authority` (Xray gRPC) — это то же, что SNI для TLS: без него Google/TLS-хост
        // получает запрос с чужим именем и соединение рвётся.
        val authority = params["authority"]?.trim() ?: ""
        val sniParam = params["sni"]?.trim() ?: params["peer"]?.trim() ?: ""
        val tlsName = sniParam.ifEmpty { authority.ifEmpty { link.host } }
        return VlessUri(
            uuid = link.userInfo,
            host = link.host,
            port = link.port,
            security = security,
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
            publicKey = publicKey,
            shortId = shortId,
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
    private fun fingerprintOf(params: Map<String, String>): String =
        fingerprintOf(params["fp"] ?: params["fingerprint"])

    /** То же для значения из vmess-JSON: неизвестный или пустой → chrome. */
    private fun fingerprintOf(rawValue: String?): String {
        val raw = rawValue?.trim()?.lowercase() ?: ""
        return if (raw in validFingerprints) raw else "chrome"
    }

    /** `insecure=1` / `allowInsecure=1`: у узла самоподписанный сертификат. */
    private fun insecureOf(params: Map<String, String>): Boolean {
        val raw = params["insecure"] ?: params["allowInsecure"] ?: params["allow_insecure"]
            ?: return false
        return raw.trim().lowercase() in INSECURE_VALUES
    }

    /**
     * Транспорт из параметра `type`: `ws`/`grpc`/`httpupgrade` собираются в `transport`,
     * остальное — обычный TCP. Неизвестное значение не подменяем на tcp, чтобы не
     * сдвигать отпечаток сервера (а с ним и стабильный тег узла).
     */
    private fun transportOf(params: Map<String, String>): String =
        transportOf(params["type"])

    /** То же для `net` из vmess-JSON: регистр не важен, пустое значение — tcp. */
    private fun transportOf(rawValue: String?): String {
        return when (val raw = rawValue?.trim()?.lowercase() ?: "") {
            "", "tcp", "raw", "none" -> TRANSPORT_TCP
            "ws", "websocket" -> TRANSPORT_WS
            "grpc" -> TRANSPORT_GRPC
            "httpupgrade", "http-upgrade" -> TRANSPORT_HTTPUPGRADE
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
     *
     * Комментарий узла кладётся в [ParsedNode.remark]: у `vmess://` он берётся из поля
     * `ps` внутри base64-JSON, у остальных — из хвоста после `#`.
     */
    private fun parseNodeLine(line: String): ParsedNode? = when {
        line.startsWith(VLESS_SCHEME, ignoreCase = true) -> parseVlessUri(line)?.let { uri ->
            ParsedNode(
                uri.host,
                serverKeyOf(uri),
                extractRemark(line),
                port = uri.port,
                usesTcp = true
            ) { tag ->
                buildVlessOutbound(uri, tag)
            }
        }
        line.startsWith(TROJAN_SCHEME, ignoreCase = true) -> parseTrojanUri(line)?.let { uri ->
            ParsedNode(
                uri.host,
                serverKeyOf(uri),
                extractRemark(line),
                port = uri.port,
                usesTcp = true
            ) { tag ->
                buildTrojanOutbound(uri, tag)
            }
        }
        line.startsWith(SS_SCHEME, ignoreCase = true) -> parseShadowsocksUri(line)?.let { uri ->
            ParsedNode(
                uri.host,
                serverKeyOf(uri),
                extractRemark(line),
                port = uri.port,
                usesTcp = true
            ) { tag ->
                buildShadowsocksOutbound(uri, tag)
            }
        }
        line.startsWith(HYSTERIA2_SCHEME, ignoreCase = true) ||
            line.startsWith(HY2_SCHEME, ignoreCase = true) -> parseHysteria2Uri(line)?.let { uri ->
            // hysteria2 ходит по QUIC: TCP-проба к порту ничего не скажет о живости.
            ParsedNode(
                uri.host,
                serverKeyOf(uri),
                extractRemark(line),
                port = uri.port,
                usesTcp = false
            ) { tag ->
                buildHysteria2Outbound(uri, tag)
            }
        }
        line.startsWith(VMESS_SCHEME, ignoreCase = true) -> parseVmessUri(line)?.let { uri ->
            // У vmess имя узла и флаг страны живут только в `ps` внутри base64-JSON.
            ParsedNode(
                uri.host,
                serverKeyOf(uri),
                uri.remark,
                port = uri.port,
                usesTcp = true
            ) { tag ->
                buildVmessOutbound(uri, tag)
            }
        }
        line.startsWith(TUIC_SCHEME, ignoreCase = true) -> parseTuicUri(line)?.let { uri ->
            // TUIC тоже QUIC: узлы этого типа проходят TCP-отсев без проверки.
            ParsedNode(
                uri.host,
                serverKeyOf(uri),
                extractRemark(line),
                port = uri.port,
                usesTcp = false
            ) { tag ->
                buildTuicOutbound(uri, tag)
            }
        }
        else -> null
    }

    // --- trojan:// ---

    /** Разобранный trojan://: пароль, TLS-имя, транспорт (tcp/ws/grpc) и Reality. */
    private data class TrojanUri(
        val password: String,
        val host: String,
        val port: Int,
        val security: String,
        val sni: String,
        val fingerprint: String,
        val type: String,
        val path: String,
        val wsHost: String,
        val serviceName: String,
        val publicKey: String,
        val shortId: String,
        val insecure: Boolean
    )

    private fun parseTrojanUri(uriStr: String): TrojanUri? {
        val link = parseLink(uriStr, TROJAN_SCHEME, 443) ?: return null
        val params = link.params
        // Как и у VLESS: xhttp/splithttp/kcp/quic/h2 в sing-box v1.11.15 нет.
        val transport = transportOf(params)
        if (transport !in SUPPORTED_TRANSPORTS) return null
        val tlsName = tlsServerName(params, link.host)
        val security = params["security"]?.trim()?.lowercase() ?: TLS_SECURITY
        val publicKey = params["pbk"] ?: ""
        val shortId = params["sid"] ?: ""
        // Trojan-Reality: без 32-байтного public_key и корректного short_id ядро
        // отвергает весь конфиг — такой узел не пускаем.
        if (security == REALITY_SECURITY &&
            (!isValidRealityKey(publicKey) || !isValidRealityShortId(shortId))
        ) {
            return null
        }
        return TrojanUri(
            password = link.userInfo,
            host = link.host,
            port = link.port,
            security = security,
            sni = tlsName,
            fingerprint = fingerprintOf(params),
            type = transport,
            path = params["path"]?.takeIf { it.isNotEmpty() } ?: "/",
            // `host` из ссылки — значение заголовка Host для WebSocket.
            wsHost = params["host"]?.trim()?.takeIf { it.isNotEmpty() } ?: tlsName,
            serviceName = params["serviceName"] ?: params["service_name"] ?: "",
            publicKey = publicKey,
            shortId = shortId,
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
     * уронил бы сборку всего конфига libbox.
     *
     * Узел с плагином (`?plugin=obfs-local…`, `v2ray-plugin`) отбрасывается целиком:
     * sing-box v1.11.15 плагины Shadowsocks не поддерживает, и без них такой сервер
     * просто не пустит — в списке он выглядел бы живым, но не работал.
     */
    private fun parseShadowsocksUri(uriStr: String): ShadowsocksUri? {
        if (!uriStr.startsWith(SS_SCHEME, ignoreCase = true)) return null
        var body = uriStr.substring(SS_SCHEME.length)
        val hash = body.indexOf('#')
        if (hash >= 0) body = body.substring(0, hash)
        // Query-часть: `plugin=` — повод выбросить узел, остальные параметры не мешают.
        val question = body.indexOf('?')
        if (question >= 0) {
            if (hasShadowsocksPlugin(body.substring(question + 1))) return null
            body = body.substring(0, question)
        }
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
     * `?plugin=obfs-local;obfs=http` или `?plugin=v2ray-plugin`: плагины Shadowsocks
     * sing-box v1.11.15 не умеет. Пустое значение (`?plugin=`) плагином не считаем —
     * такой узел работает обычным Shadowsocks.
     */
    private fun hasShadowsocksPlugin(query: String): Boolean =
        parseQuery(query)["plugin"]?.trim()?.isNotEmpty() == true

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

    // --- vmess:// (v2rayN: base64-JSON) ---

    /**
     * Разобранный vmess://: UUID, alterId, шифрование, транспорт и TLS.
     * [remark] — поле `ps`: у vmess имя узла и флаг страны лежат именно там,
     * а не после `#`.
     */
    private data class VmessUri(
        val uuid: String,
        val host: String,
        val port: Int,
        val alterId: Int,
        val security: String,
        val type: String,
        val path: String,
        val wsHost: String,
        val serviceName: String,
        val tls: Boolean,
        val sni: String,
        val fingerprint: String,
        val insecure: Boolean,
        val remark: String
    )

    /**
     * Стандартный формат v2rayN: `vmess://base64({"v":"2","ps":…,"add":…,"port":…})`.
     * Base64 принимаем и обычный, и URL-safe, с пробелами/переносами и без `=`.
     * Битый JSON, пустой `add`/`id`, неверный порт и неподдерживаемый транспорт
     * (`kcp`, `quic`, `h2`, …) отбрасывают узел: sing-box v1.11.15 собрал бы из него
     * мёртвое TCP-соединение.
     */
    private fun parseVmessUri(uriStr: String): VmessUri? {
        if (!uriStr.startsWith(VMESS_SCHEME, ignoreCase = true)) return null
        val body = uriStr.substring(VMESS_SCHEME.length).trim()
        if (body.isEmpty()) return null
        // Хвост после # в v2rayN-формате не используется, но старые панели его пишут.
        val encoded = body.substringBefore('#').trim()
        val json = decodeBase64Loose(encoded) ?: return null
        val obj = try {
            JSONObject(json.trim())
        } catch (_: Exception) {
            return null
        }
        val host = obj.optString("add").trim()
        if (host.isEmpty()) return null
        val port = portOf(obj.opt("port")) ?: return null
        val uuid = obj.optString("id").trim()
        // `id` — UUID: иначе sing-box падает на `initialize outbound` уже в рантайме.
        if (!isValidUuid(uuid)) return null
        val transport = transportOf(obj.optString("net"))
        if (transport !in SUPPORTED_TRANSPORTS) return null

        val hostHeader = obj.optString("host").trim()
        val rawPath = obj.optString("path").trim()
        val sni = obj.optString("sni").trim()
        // TLS-имя: sni → host-заголовок → адрес сервера.
        val tlsName = sni.ifEmpty { hostHeader.ifEmpty { host } }
        return VmessUri(
            uuid = uuid,
            host = host,
            port = port,
            alterId = alterIdOf(obj.opt("aid")),
            security = obj.optString("scy").trim().lowercase()
                .takeIf { it in supportedVmessSecurities } ?: "auto",
            type = transport,
            // У gRPC в v2rayN-формате `path` — это имя сервиса.
            path = if (transport == TRANSPORT_GRPC) "/" else rawPath.ifEmpty { "/" },
            wsHost = hostHeader,
            serviceName = if (transport == TRANSPORT_GRPC) rawPath else "",
            tls = obj.optString("tls").equals("tls", ignoreCase = true),
            sni = tlsName,
            fingerprint = fingerprintOf(obj.optString("fp")),
            insecure = insecureFlagOf(obj.opt("insecure"), obj.opt("allowInsecure")),
            remark = obj.optString("ps").trim()
        )
    }

    /** Порт из vmess-JSON: панели пишут и число `443`, и строку `"443"`. */
    private fun portOf(value: Any?): Int? {
        val port = when (value) {
            is Number -> value.toInt()
            is String -> value.trim().toIntOrNull()
            else -> null
        } ?: return null
        return if (port in 1..65535) port else null
    }

    /**
     * `aid` из vmess-JSON: число или строка, отрицательное значение — 0.
     * Прежние конфиги VMess-AEAD знают только небольшой alterId: мусорное значение
     * (например, `1e9`) sing-box отверг бы вместе с конфигом, поэтому ограничиваем
     * его диапазоном 0..65535.
     */
    private fun alterIdOf(value: Any?): Int {
        val alterId = when (value) {
            is Number -> value.toInt()
            is String -> value.trim().toIntOrNull()
            else -> null
        } ?: 0
        return alterId.coerceIn(0, 65535)
    }

    /** `insecure`/`allowInsecure` из vmess-JSON: true, 1, "1"/"true"/"yes". */
    private fun insecureFlagOf(vararg values: Any?): Boolean = values.any { value ->
        when (value) {
            is Boolean -> value
            is Number -> value.toInt() == 1
            is String -> value.trim().lowercase() in INSECURE_VALUES
            else -> false
        }
    }

    // --- tuic:// (TUIC v5) ---

    /** Разобранный tuic://: UUID, пароль и параметры QUIC-соединения. */
    private data class TuicUri(
        val uuid: String,
        val password: String,
        val host: String,
        val port: Int,
        val sni: String,
        val insecure: Boolean,
        val congestionControl: String,
        val udpRelayMode: String,
        val alpn: List<String>
    )

    /**
     * `tuic://uuid:password@host:port?congestion_control=bbr&udp_relay_mode=native#remark`.
     * Ядро собирается с `with_quic` (см. `.github/workflows/build-apk.yml`), поэтому
     * TUIC v5 работает из коробки. Недопустимые значения не ломают узел:
     * congestion_control падает в `bbr`, а неизвестный udp_relay_mode просто
     * не переносится в конфиг.
     *
     * Жёсткие проверки (без них sing-box v1.11.15 падает на `initialize outbound`):
     * UUID по формату, непустой пароль, непустой `tls.server_name` и ALPN из
     * поддерживаемого набора с обязательным `h3`.
     */
    private fun parseTuicUri(uriStr: String): TuicUri? {
        val link = parseLink(uriStr, TUIC_SCHEME, 443) ?: return null
        val colon = link.userInfo.indexOf(':')
        val uuid = if (colon >= 0) link.userInfo.substring(0, colon).trim() else link.userInfo.trim()
        if (!isValidUuid(uuid)) return null
        // Пароль может содержать «:» — делим только по первому.
        val password = if (colon >= 0) link.userInfo.substring(colon + 1) else ""
        // TUIC v5 в sing-box без пароля бесполезен, а пустой server_name ломает TLS.
        if (password.isBlank()) return null
        val params = link.params
        val serverName = tlsServerName(params, link.host)
        if (serverName.isBlank()) return null
        val congestion = params["congestion_control"]?.trim()?.lowercase() ?: ""
        return TuicUri(
            uuid = uuid,
            password = password,
            host = link.host,
            port = link.port,
            sni = serverName,
            insecure = insecureOf(params),
            congestionControl = congestion.takeIf { it in supportedCongestionControls } ?: "bbr",
            udpRelayMode = params["udp_relay_mode"]?.trim()?.lowercase()
                ?.takeIf { it in supportedUdpRelayModes } ?: "",
            alpn = alpnOf(params)
        )
    }

    /**
     * `alpn=h3,h2` — список через запятую. Оставляем только значения, которые понимает
     * sing-box v1.11.15; без параметра (или если после фильтра осталось только `h2`/мусор)
     * QUIC-узлу нужен `h3`: TUIC работает исключительно поверх HTTP/3.
     */
    private fun alpnOf(params: Map<String, String>): List<String> {
        val raw = params["alpn"] ?: return listOf("h3")
        val list = raw.split(',')
            .map { it.trim().lowercase() }
            .filter { it in supportedTuicAlpns }
        if (list.isEmpty() || list.none { it == "h3" }) return listOf("h3")
        return list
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
        val tlsEnabled = uri.security == TLS_SECURITY || uri.security == REALITY_SECURITY

        val obj = JSONObject().apply {
            put("type", "vless")
            put("tag", tag)
            put("server", uri.host)
            put("server_port", uri.port)
            put("uuid", uri.uuid)
            // flow (vision) живёт только на tcp+tls/reality: с ws/grpc/httpupgrade или
            // security=none sing-box отклонил бы весь конфиг (`initialize outbound`).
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
            if (uri.insecure && uri.security == TLS_SECURITY) tls.put("insecure", true)
            if (uri.security == REALITY_SECURITY) {
                if (!isValidRealityKey(uri.publicKey) || !isValidRealityShortId(uri.shortId)) return null
                tls.put("reality", JSONObject().apply {
                    put("enabled", true)
                    put("public_key", uri.publicKey.trim())
                    put("short_id", uri.shortId.trim())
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
     * С `security=reality` добавляется блок `reality` с проверенным public_key:
     * остальные поля (pbk/sid) sing-box v1.11.15 просто не знает.
     */
    private fun buildTrojanOutbound(uri: TrojanUri, tag: String): JSONObject? {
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
                if (uri.security == REALITY_SECURITY) {
                    if (!isValidRealityKey(uri.publicKey) ||
                        !isValidRealityShortId(uri.shortId)
                    ) {
                        return null
                    }
                    put("reality", JSONObject().apply {
                        put("enabled", true)
                        put("public_key", uri.publicKey.trim())
                        put("short_id", uri.shortId.trim())
                    })
                } else if (uri.insecure) {
                    put("insecure", true)
                }
            })
        }
        putTransport(obj, uri.type, uri.path, uri.wsHost, uri.serviceName, "")
        return obj
    }

    /** Shadowsocks: sing-box v1.11.15 понимает здесь только `method` и `password`. */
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
     * только поверх HTTP/3; uTLS сюда не ставим: QUIC-uTLS в v1.11.15 не нужен.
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
     * VMess: `uuid` и `alter_id` — обязательные поля sing-box. TLS ставим, только если
     * панель явно написала `tls`; uTLS нужен обычному TLS и не нужен QUIC-протоколам.
     */
    private fun buildVmessOutbound(uri: VmessUri, tag: String): JSONObject {
        val obj = JSONObject().apply {
            put("type", "vmess")
            put("tag", tag)
            put("server", uri.host)
            put("server_port", uri.port)
            put("uuid", uri.uuid)
            put("security", uri.security)
            put("alter_id", uri.alterId)
        }
        if (uri.tls) {
            obj.put("tls", JSONObject().apply {
                put("enabled", true)
                put("server_name", uri.sni)
                val fp = if (uri.fingerprint in validFingerprints) uri.fingerprint else "chrome"
                put("utls", JSONObject().put("enabled", true).put("fingerprint", fp))
                if (uri.insecure) put("insecure", true)
            })
        }
        putTransport(obj, uri.type, uri.path, uri.wsHost, uri.serviceName, "")
        return obj
    }

    /**
     * TUIC v5: всегда QUIC + TLS, поэтому `enabled` безусловно. `utls` сюда не ставим —
     * QUIC-транспорты sing-box uTLS не используют (в отличие от vless/trojan/vmess).
     */
    private fun buildTuicOutbound(uri: TuicUri, tag: String): JSONObject =
        JSONObject().apply {
            put("type", "tuic")
            put("tag", tag)
            put("server", uri.host)
            put("server_port", uri.port)
            put("uuid", uri.uuid)
            if (uri.password.isNotEmpty()) put("password", uri.password)
            put("congestion_control", uri.congestionControl)
            if (uri.udpRelayMode.isNotEmpty()) put("udp_relay_mode", uri.udpRelayMode)
            put("tls", JSONObject().apply {
                put("enabled", true)
                put("server_name", uri.sni)
                put("alpn", JSONArray().apply { uri.alpn.forEach { put(it) } })
                if (uri.insecure) put("insecure", true)
            })
        }

    /**
     * Транспорт v2ray: поля строго из sing-box v1.11.15 — `path` + `headers.Host`
     * для WebSocket, `service_name` (+ `permit_without_stream`) для gRPC и
     * `host` + `path` для httpupgrade.
     *
     * Для WS размер early data из пути (`?ed=2048`) переезжает в `max_early_data`:
     * в `path` его оставлять нельзя, иначе sing-box стучится на несуществующий
     * `/ws?ed=2048` и узел не подключается.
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
            TRANSPORT_WS -> {
                val (wsPath, earlyData) = splitEarlyData(path.ifEmpty { "/" })
                obj.put("transport", JSONObject().apply {
                    put("type", "ws")
                    put("path", wsPath)
                    if (wsHost.isNotEmpty()) put("headers", JSONObject().put("Host", wsHost))
                    if (earlyData > 0) {
                        put("max_early_data", earlyData)
                        put("early_data_header_name", EARLY_DATA_HEADER_NAME)
                    }
                })
            }
            TRANSPORT_GRPC -> obj.put("transport", JSONObject().apply {
                put("type", "grpc")
                put("service_name", serviceName)
                // Xray `mode=multi` (multiMode) держит keepalive без активных стримов;
                // в sing-box это permit_without_stream. Режим `gun` — поведение по умолчанию.
                if (grpcMode == GRPC_MODE_MULTI) put("permit_without_stream", true)
            })
            // sing-box v1.11.15: `host` — заголовок Host, `path` — путь апгрейда.
            // host добавляем только если он известен, иначе sing-box возьмёт адрес сервера.
            TRANSPORT_HTTPUPGRADE -> obj.put("transport", JSONObject().apply {
                put("type", "httpupgrade")
                if (wsHost.isNotEmpty()) put("host", wsHost)
                put("path", path.ifEmpty { "/" })
            })
        }
    }

    /**
     * Отделяет `ed=<число>` от пути WebSocket: Xray пишет early data прямо в путь
     * (`/?ed=2048`, `/ws?ed=2048&foo=1`), а sing-box ждёт его отдельным полем.
     * Остальные параметры пути сохраняются, лишний `?` не остаётся.
     *
     * @return путь без `ed` и размер early data (0 — параметра нет или он не положительный)
     */
    private fun splitEarlyData(path: String): Pair<String, Int> {
        val question = path.indexOf('?')
        if (question < 0) return path to 0
        var earlyData = 0
        val kept = ArrayList<String>()
        for (param in path.substring(question + 1).split('&')) {
            if (param.isEmpty()) continue
            if (!param.substringBefore('=').trim().equals("ed", ignoreCase = true)) {
                kept.add(param)
                continue
            }
            val value = param.substringAfter('=', "").trim().toIntOrNull() ?: 0
            if (value > 0) earlyData = value
        }
        // `ed=0`, `ed=abc` или голый `ed` не трогаем: путь остаётся как в ссылке.
        if (earlyData <= 0) return path to 0
        val cleanPath = path.substring(0, question).ifEmpty { "/" }
        val cleanQuery = if (kept.isEmpty()) "" else "?" + kept.joinToString("&")
        return (cleanPath + cleanQuery) to earlyData
    }
}
