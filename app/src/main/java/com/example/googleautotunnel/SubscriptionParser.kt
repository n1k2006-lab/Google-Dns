package com.example.googleautotunnel

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.Base64

object SubscriptionParser {

    data class ParseResult(val configJson: String, val nodeCount: Int)

    const val DEFAULT_DNS_ADDRESS = "1.1.1.1"
    const val ADGUARD_DNS_ADDRESS = "94.140.14.14"
    const val LOCAL_PROXY_PORT = 2080
    const val CLASH_API_ADDRESS = "127.0.0.1:9090"
    const val LOCAL_PROXY_USER = "auto-tunnel"

    private const val SCHEME = "vless://"

    private const val MAX_NODES = 50
    private val validFingerprints = setOf(
        "chrome", "firefox", "edge", "safari", "ios", "random", "randomized"
    )

    private val blockedFlags = listOf("🇷🇺", "🇧🇾", "🇨🇳", "🇭🇰", "🇮🇷")
    private val blockedNames = listOf(
        "russia", "moscow", "saint petersburg", "petersburg", "spb", "novosibirsk",
        "belarus", "minsk", "china", "beijing", "shanghai", "guangzhou",
        "hong kong", "hongkong", "iran",
        "россия", "москва", "питер", "беларусь", "минск", "китай", "гонконг"
    )
    private val blockedCodeRegex = Regex(
        "(?<![a-zA-Z])(RU|BY|CN|HK|IR)(?![a-zA-Z])"
    )
    private val blockedTlds = listOf(".ru", ".by", ".cn", ".hk", ".ir")

    private val countryMatchers = listOf(
        "PL" to Triple("🇵🇱", listOf("poland", "warsaw", "krakow", "gdansk"), Regex("(?<![a-zA-Z])PL(?![a-zA-Z])", RegexOption.IGNORE_CASE)),
        "DE" to Triple("🇩🇪", listOf("germany", "frankfurt", "berlin", "munich"), Regex("(?<![a-zA-Z])DE(?![a-zA-Z])", RegexOption.IGNORE_CASE)),
        "NL" to Triple("🇳🇱", listOf("netherlands", "amsterdam", "holland"), Regex("(?<![a-zA-Z])NL(?![a-zA-Z])", RegexOption.IGNORE_CASE)),
        "FI" to Triple("🇫🇮", listOf("finland", "helsinki"), Regex("(?<![a-zA-Z])FI(?![a-zA-Z])", RegexOption.IGNORE_CASE)),
        "LT" to Triple("🇱🇹", listOf("lithuania", "vilnius"), Regex("(?<![a-zA-Z])LT(?![a-zA-Z])", RegexOption.IGNORE_CASE)),
        "SE" to Triple("🇸🇪", listOf("sweden", "stockholm"), Regex("(?<![a-zA-Z])SE(?![a-zA-Z])", RegexOption.IGNORE_CASE)),
        "FR" to Triple("🇫🇷", listOf("france", "paris"), Regex("(?<![a-zA-Z])FR(?![a-zA-Z])", RegexOption.IGNORE_CASE)),
        "GB" to Triple("🇬🇧", listOf("united kingdom", "london", "britain"), Regex("(?<![a-zA-Z])(GB|UK)(?![a-zA-Z])", RegexOption.IGNORE_CASE)),
        "US" to Triple("🇺🇸", listOf("united states", "usa", "new york", "dallas", "ashburn"), Regex("(?<![a-zA-Z])US(?![a-zA-Z])", RegexOption.IGNORE_CASE))
    )

    fun fetchAndBuildConfig(
        primarySource: String,
        fallbacks: List<String> = emptyList(),
        clashSecret: String = "",
        httpProxyPassword: String = "",
        adBlockDns: Boolean = false
    ): ParseResult {
        val sources = if (primarySource.startsWith("http://") || primarySource.startsWith("https://")) {
            listOf(primarySource) + fallbacks
        } else {
            listOf(primarySource)
        }

        val collected = LinkedHashSet<Pair<String, String>>()
        val fallbackLines = LinkedHashSet<String>()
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
                    if (isBlockedRegion(line)) continue
                    val code = detectCountryCode(line)
                    if (code != null) {
                        collected.add(code to line)
                    } else if (fallbackLines.size < MAX_NODES) {
                        fallbackLines.add(line)
                    }
                }

                if (collected.size >= 30) break
            } catch (e: Exception) {
                lastError = e
            }
        }

        val outbounds = JSONArray()
        val nodeTags = JSONArray()

        var index = 0
        for ((code, line) in collected) {
            if (index >= MAX_NODES) break
            val tag = "$code-$index"
            val node = parseVless(line, tag) ?: continue
            outbounds.put(node)
            nodeTags.put(tag)
            index++
        }

        if (nodeTags.length() < MAX_NODES) {
            for (line in fallbackLines) {
                if (index >= MAX_NODES) break
                val tag = "EU-$index"
                val node = parseVless(line, tag) ?: continue
                outbounds.put(node)
                nodeTags.put(tag)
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

        return ParseResult(root.toString(), nodeTags.length())
    }

    private fun isBlockedRegion(uriStr: String): Boolean {
        val host = (parseVlessUri(uriStr)?.host ?: "").lowercase()
        if (blockedTlds.any { host.endsWith(it) }) return true

        val remark = extractRemark(uriStr)
        if (remark.isEmpty()) return false
        val lower = remark.lowercase()

        if (blockedFlags.any { remark.contains(it) }) return true
        if (blockedNames.any { lower.contains(it) }) return true
        return blockedCodeRegex.containsMatchIn(remark)
    }

    private fun detectCountryCode(uriStr: String): String? {
        val remark = extractRemark(uriStr)
        if (remark.isEmpty()) return null
        val lower = remark.lowercase()

        for ((code, matcher) in countryMatchers) {
            val (flag, names, regex) = matcher
            if (remark.contains(flag) || names.any { lower.contains(it) } || regex.containsMatchIn(remark)) {
                return code
            }
        }
        return null
    }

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
            String(Base64.getMimeDecoder().decode(padded))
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
        return VlessUri(
            uuid = uuid,
            host = host,
            port = if (port > 0) port else 443,
            security = params["security"] ?: "none",
            sni = params["sni"] ?: host,
            fingerprint = params["fp"]?.lowercase() ?: "",
            flow = params["flow"] ?: "",
            type = params["type"] ?: "tcp",
            path = params["path"] ?: "/",
            wsHost = params["host"] ?: params["sni"] ?: host,
            serviceName = params["serviceName"] ?: "",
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

            val obj = JSONObject().apply {
                put("type", "vless")
                put("tag", tag)
                put("server", uri.host)
                put("server_port", uri.port)
                put("uuid", uri.uuid)
                if (uri.flow.isNotEmpty()) put("flow", uri.flow)
            }

            if (uri.security == "tls" || uri.security == "reality") {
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
                })
            }

            obj
        } catch (e: Exception) {
            null
        }
    }
}
