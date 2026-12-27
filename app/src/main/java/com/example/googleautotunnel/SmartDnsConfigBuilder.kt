package com.example.googleautotunnel

import org.json.JSONArray
import org.json.JSONObject

/**
 * Минимальный конфиг `sing-box v1.10.7` для режима «Только Smart DNS»: весь DNS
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
 *  - `route.rules` заворачивают UDP-DNS в `dns-out`, а QUIC при `blockQuic` — в
 *    `block`: браузеры иначе ходят в Google по HTTP/3 в обход и блокировка
 *    возвращается сама собой.
 *
 * Класс не зависит от Android API — покрыт JVM-тестами ([SmartDnsConfigBuilderTest]).
 */
object SmartDnsConfigBuilder {

    /** IP-резолвер для доменов самих DoH/DoT-серверов (без DNS-петли). */
    const val BOOTSTRAP_DNS_ADDRESS = "1.1.1.1"

    private const val SMART_DNS_TAG = "smart"
    private const val BOOTSTRAP_TAG = "bootstrap"
    private const val DIRECT_TAG = "direct"
    private const val BLOCK_TAG = "block"
    private const val DNS_OUT_TAG = "dns-out"
    private const val TUN_INBOUND_TAG = "tun-in"

    // Тот же tun-in, что и в полном конфиге (SubscriptionParser): адреса и MTU
    // должны совпадать, иначе при переключении режимов менялся бы TUN.
    private const val TUN_INET4_ADDRESS = "172.19.0.1/30"
    private const val TUN_INET6_ADDRESS = "fdfe:dcba:9876::1/126"
    private const val TUN_MTU = 1280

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
                JSONArray().apply {
                    put(JSONObject().put("type", "direct").put("tag", DIRECT_TAG))
                    put(JSONObject().put("type", "block").put("tag", BLOCK_TAG))
                    put(JSONObject().put("type", "dns").put("tag", DNS_OUT_TAG))
                }
            )
            .put(
                "route",
                JSONObject().apply {
                    put(
                        "rules",
                        JSONArray().apply {
                            put(JSONObject().put("protocol", "dns").put("outbound", DNS_OUT_TAG))
                            if (blockQuic) {
                                put(JSONObject().put("protocol", "quic").put("outbound", BLOCK_TAG))
                            }
                        }
                    )
                    put("final", DIRECT_TAG)
                }
            )
        return root.toString()
    }

    /** TUN-вход: без него Android не отдаст трафик sing-box. */
    private fun tunInbound(): JSONObject = JSONObject().apply {
        put("type", "tun")
        put("tag", TUN_INBOUND_TAG)
        put("inet4_address", TUN_INET4_ADDRESS)
        put("inet6_address", TUN_INET6_ADDRESS)
        put("mtu", TUN_MTU)
        put("auto_route", true)
        put("stack", "gvisor")
        put("sniff", true)
    }
}
