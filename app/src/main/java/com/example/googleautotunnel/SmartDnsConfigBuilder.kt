package com.example.googleautotunnel

import org.json.JSONArray
import org.json.JSONObject

/**
 * Минимальный конфиг `sing-box v1.11.15` для режима «Только Smart DNS»: весь DNS
 * уходит в выбранный Smart DNS, а трафик — напрямую (никаких `proxy`/`urltest`).
 *
 * Зачем отдельный бандл, а не полный конфиг подписок: режим должен работать без
 * единого узла — провайдер режет DNS, а сайт открывается, если резолвить через
 * сервер, который отвечает честно (Xbox DNS, Malw.link и подобные).
 *
 * Ключевые решения:
 *  - `dns.strategy = "ipv4_only"`: запросы AAAA не ходят, иначе IPv6 уводил бы
 *    трафик мимо SNI-прокси провайдера и блокировка возвращалась.
 *  - `dns.servers[].address_resolver = "bootstrap"` для DoH/DoT: домен самого
 *    DNS-сервера разрешает отдельный IP-сервер, поэтому DNS-петли нет.
 *  - `dns.rules = [{"outbound": "any", "server": "bootstrap"}]`: запросы, пришедшие
 *    от sing-box (резолв адресов серверов), идут в bootstrap, клиентские — в `final`.
 *  - `route.rules` начинаются с `{"action": "sniff"}` (в v1.11 поля `sniff` у
 *    входящего нет), заворачивают DNS (по `protocol: dns` и резервно по порту 53 из
 *    `tun-in`) в `{"action": "hijack-dns"}` и отбивают `{"action": "reject"}`:
 *    входящий DoT из `tun-in` на порт 853 (иначе «Частный DNS» Android ходил бы мимо
 *    Smart DNS), браузерный DoH на `:443` (по именам и адресам публичных резолверов),
 *    прямой IPv6 из TUN и QUIC при `blockQuic` — браузеры иначе ходят в Google по
 *    HTTP/3 в обход, и блокировка возвращается сама собой.
 *  - DNS VPN-интерфейса — [TUN_DNS_ADDRESS] (`172.19.0.2`), а не `1.1.1.1`: адрес
 *    Cloudflare система распознаёт как DoT-сервер и уводит запросы на `:853`.
 *
 * Класс не зависит от Android API — покрыт JVM-тестами ([SmartDnsConfigBuilderTest]).
 */
object SmartDnsConfigBuilder {

    /**
     * Резолвер для доменов самих DoH/DoT-серверов (без DNS-петли).
     *
     * Через TCP: провайдеры часто перехватывают и подменяют UDP/53, и bootstrap
     * вернул бы чужой адрес — DoH/DoT-сервер после этого не открылся бы вовсе.
     */
    const val BOOTSTRAP_DNS_ADDRESS = "tcp://1.1.1.1"

    /**
     * DNS VPN-интерфейса в режиме «Только Smart DNS»: peer-адрес подсети `172.19.0.1/30`.
     *
     * Почему не `1.1.1.1`: это адрес Cloudflare, и Android в режиме «Частный DNS: Авто»
     * определяет его как DoT-сервер, после чего сам ходит на `1.1.1.1:853` **мимо**
     * правил `dns` (порт 53). Запросы в такой «дыре» уходили бы в обычный резолвер,
     * минуя выбранный Smart DNS, и блокировка возвращалась. `172.19.0.2` — наш TUN,
     * у него нет DoT: любой запрос на порт 53 уходит в `tun-in` и перехватывается
     * правилом `protocol: dns -> dns-out`, а `:853` — блокируется.
     */
    const val TUN_DNS_ADDRESS = "172.19.0.2"

    private const val SMART_DNS_TAG = "smart"
    private const val BOOTSTRAP_TAG = "bootstrap"
    private const val DIRECT_TAG = "direct"
    private const val TUN_INBOUND_TAG = "tun-in"

    /**
     * Действия правил `v1.11.x` вместо удалённых специальных outbound'ов:
     * `{"type":"dns"}` → `hijack-dns`, `{"type":"block"}` → `reject`, а распознавание
     * протоколов переехало из `inbound.sniff` в правило `{"action":"sniff"}`.
     */
    private const val ACTION_SNIFF = "sniff"
    private const val ACTION_HIJACK_DNS = "hijack-dns"
    private const val ACTION_REJECT = "reject"

    /** Порт DoH: браузеры и приложения с зашитым DoH ходят на него мимо DNS-перехвата. */
    private const val DOH_PORT = 443

    /**
     * Имена публичных DoH-серверов: Chrome, Firefox и Android-приложения с зашитым
     * DoH резолвят через них, обходя перехват порта 53.
     */
    private val DOH_BLOCKED_DOMAINS = listOf(
        "dns.google",
        "cloudflare-dns.com",
        "one.one.one.one",
        "mozilla.cloudflare-dns.com",
        "dns.quad9.net",
        "dns.adguard-dns.com"
    )

    /**
     * Адреса тех же резолверов: DoH по IP не совпадает с правилом по домену,
     * а SNI-прокси провайдера его всё равно не увидит.
     */
    private val DOH_BLOCKED_IPS = listOf("8.8.8.8/32", "8.8.4.4/32", "1.1.1.1/32", "1.0.0.1/32")

    // Тот же tun-in, что и в полном конфиге (SubscriptionParser): адреса и MTU
    // должны совпадать, иначе при переключении режимов менялся бы TUN.
    private const val TUN_INET4_ADDRESS = "172.19.0.1/30"
    private const val TUN_INET6_ADDRESS = "fdfe:dcba:9876::1/126"

    /** MTU как у Ethernet/Wi-Fi: совпадает с TUN, который поднимает libbox. */
    private const val TUN_MTU = 1500

    /**
     * @param dnsAddress адрес в любом виде, который понимает [SmartDnsCatalog]
     * @param clashSecret секрет Clash API (пусто — без авторизации)
     * @param blockQuic блокировать QUIC, чтобы HTTP/3 не обходил Smart DNS
     * @param bootstrapDns IP-резолвер для самого DoH/DoT-хоста
     * @throws IllegalArgumentException если адрес Smart DNS не разбирается
     */
    fun buildConfig(
        dnsAddress: String,
        clashSecret: String = "",
        blockQuic: Boolean = true,
        bootstrapDns: String = BOOTSTRAP_DNS_ADDRESS
    ): String {
        val parsed = SmartDnsCatalog.parseAddress(dnsAddress)
            ?: throw IllegalArgumentException("Некорректный адрес Smart DNS: $dnsAddress")

        val smartServer = JSONObject()
            .put("tag", SMART_DNS_TAG)
            .put("address", parsed.singBoxAddress)
            .put("detour", DIRECT_TAG)
        // Домен DoH/DoT-сервера нужно сначала разрешить: делаем это IP-сервером,
        // иначе sing-box не сможет открыть соединение к самому DNS.
        if (parsed.requiresResolver) smartServer.put("address_resolver", BOOTSTRAP_TAG)

        val root = JSONObject()
            .put("log", JSONObject().put("level", "warn"))
            .put(
                "experimental",
                JSONObject().put(
                    "clash_api",
                    JSONObject().apply {
                        put("external_controller", SubscriptionParser.CLASH_API_ADDRESS)
                        if (clashSecret.isNotEmpty()) put("secret", clashSecret)
                    }
                )
            )
            .put(
                "dns",
                JSONObject().apply {
                    put("strategy", "ipv4_only")
                    put(
                        "servers",
                        JSONArray().apply {
                            put(smartServer)
                            put(
                                JSONObject()
                                    .put("tag", BOOTSTRAP_TAG)
                                    .put("address", bootstrapDns)
                                    .put("detour", DIRECT_TAG)
                            )
                        }
                    )
                    put(
                        "rules",
                        JSONArray().put(
                            JSONObject().put("outbound", "any").put("server", BOOTSTRAP_TAG)
                        )
                    )
                    put("final", SMART_DNS_TAG)
                }
            )
            .put("inbounds", JSONArray().put(tunInbound()))
            .put(
                "outbounds",
                // v1.11.x: специальные outbound'ы `block` и `dns` удалены — их заменили
                // действия правил (`reject`, `hijack-dns`), поэтому остаётся только `direct`.
                JSONArray().put(JSONObject().put("type", "direct").put("tag", DIRECT_TAG))
            )
            .put(
                "route",
                JSONObject().apply {
                    put(
                        "rules",
                        JSONArray().apply {
                            // v1.11.x: `sniff` у входящего убран (option/inbound.go —
                            // "Deprecated: Use rule action instead"). Без первого правила
                            // `action: sniff` не работали бы `protocol: dns` и `protocol: quic`.
                            put(JSONObject().put("action", ACTION_SNIFF))
                            // Основной перехват: sniff помечает UDP/TCP-53 как `dns`,
                            // и запрос уходит во внутренний DNS sing-box (→ Smart DNS).
                            put(
                                JSONObject()
                                    .put("protocol", "dns")
                                    .put("action", ACTION_HIJACK_DNS)
                            )
                            // Резерв, если пакет пришёл без sniff-метки (например, после
                            // пересоздания TUN): порт 53 из TUN всё равно уходит во внутренний
                            // DNS. Ограничение `tun-in` обязательно: собственные исходящие
                            // запросы sing-box (bootstrap `tcp://1.1.1.1`, DoH/DoT-серверы)
                            // идут не из TUN, и их перехват замкнул бы петлю.
                            put(
                                JSONObject()
                                    .put("inbound", JSONArray().put(TUN_INBOUND_TAG))
                                    .put("port", 53)
                                    .put("action", ACTION_HIJACK_DNS)
                            )
                            // Входящий DoT из TUN — режем: иначе приложение (или Android
                            // с «Частный DNS») ходит на `:853` мимо правил DNS, и Smart DNS
                            // обходится. `inbound: tun-in` важен: собственные DoT-запросы
                            // sing-box к `tls://…` идут не из TUN и должны остаться живыми.
                            put(
                                JSONObject()
                                    .put("inbound", JSONArray().put(TUN_INBOUND_TAG))
                                    .put("port", 853)
                                    .put("action", ACTION_REJECT)
                            )
                            // Браузерный DoH по именам: Chrome, Firefox и приложения с зашитым
                            // DoH резолвят через `dns.google`/`cloudflare-dns.com` по HTTPS на
                            // `:443`, и без этого правила SNI-прокси провайдера обходится.
                            put(
                                JSONObject()
                                    .put("inbound", JSONArray().put(TUN_INBOUND_TAG))
                                    .put("port", DOH_PORT)
                                    .put("domain", stringArray(DOH_BLOCKED_DOMAINS))
                                    .put("action", ACTION_REJECT)
                            )
                            // Тот же DoH по IP: правило по домену такой запрос не поймает,
                            // а адреса резолверов известны заранее.
                            put(
                                JSONObject()
                                    .put("inbound", JSONArray().put(TUN_INBOUND_TAG))
                                    .put("port", DOH_PORT)
                                    .put("ip_cidr", stringArray(DOH_BLOCKED_IPS))
                                    .put("action", ACTION_REJECT)
                            )
                            // Прямой IPv6 из TUN: приложения с захардкоженными адресами Google
                            // ходили бы мимо IPv4 SNI-прокси, и блокировка возвращалась бы.
                            put(
                                JSONObject()
                                    .put("inbound", JSONArray().put(TUN_INBOUND_TAG))
                                    .put("ip_version", 6)
                                    .put("action", ACTION_REJECT)
                            )
                            if (blockQuic) {
                                put(
                                    JSONObject()
                                        .put("protocol", "quic")
                                        .put("action", ACTION_REJECT)
                                )
                            }
                        }
                    )
                    put("final", DIRECT_TAG)
                }
            )
        return root.toString()
    }

    /** `JSONArray` из готового списка строк: правила `domain`/`ip_cidr` sing-box. */
    private fun stringArray(values: List<String>): JSONArray = JSONArray().apply {
        values.forEach { put(it) }
    }

    /** TUN-вход: без него Android не отдаст трафик sing-box. */
    private fun tunInbound(): JSONObject = JSONObject().apply {
        put("type", "tun")
        put("tag", TUN_INBOUND_TAG)
        // v1.11.x: адреса одним массивом `address` вместо Deprecated
        // `inet4_address`/`inet6_address` (option/tun.go — "merged to Address").
        put("address", JSONArray().put(TUN_INET4_ADDRESS).put(TUN_INET6_ADDRESS))
        put("mtu", TUN_MTU)
        put("auto_route", true)
        put("stack", "gvisor")
    }
}
