package com.example.googleautotunnel

import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

object SubscriptionParser {

    data class ParseResult(val configJson: String, val nodeCount: Int)

    const val DEFAULT_DNS_ADDRESS = "1.1.1.1"
    const val ADGUARD_DNS_ADDRESS = "94.140.14.14"
    const val LOCAL_PROXY_PORT = 2080
    const val CLASH_API_ADDRESS = "127.0.0.1:9090"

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
                                put("username", Prefs.LOCAL_PROXY_USER)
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
        val host = try {
            Uri.parse(uriStr).host?.lowercase() ?: ""
        } catch (e: Exception) {
            ""
        }
        if (blockedTlds.any { host.endsWith(it) }) return true

        val hashIdx = uriStr.indexOf('#')
        if (hashIdx == -1 || hashIdx + 1 >= uriStr.length) return false

        val rawRemark = uriStr.substring(hashIdx + 1)
        val remark = try {
            URLDecoder.decode(rawRemark, "UTF-8")
        } catch (e: Exception) {
            rawRemark
        }
        val lower = remark.lowercase()

        if (blockedFlags.any { remark.contains(it) }) return true
        if (blockedNames.any { lower.contains(it) }) return true
        return blockedCodeRegex.containsMatchIn(remark)
    }

    private fun detectCountryCode(uriStr: String): String? {
        val hashIdx = uriStr.indexOf('#')
        if (hashIdx == -1 || hashIdx + 1 >= uriStr.length) return null

        val rawRemark = uriStr.substring(hashIdx + 1)
        val remark = try {
            URLDecoder.decode(rawRemark, "UTF-8")
        } catch (e: Exception) {
            rawRemark
        }
        val lower = remark.lowercase()

        for ((code, matcher) in countryMatchers) {
            val (flag, names, regex) = matcher
            if (remark.contains(flag) || names.any { lower.contains(it) } || regex.containsMatchIn(remark)) {
                return code
            }
        }
        return null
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
        return try {
            String(Base64.decode(text.trim(), Base64.DEFAULT))
        } catch (e: Exception) {
            text
        }
    }

    private fun parseVless(uriStr: String, tag: String): JSONObject? {
        return try {
            val uri = Uri.parse(uriStr)
            val uuid = uri.userInfo ?: return null
            val host = uri.host ?: return null
            val port = if (uri.port > 0) uri.port else 443

            val security = uri.getQueryParameter("security") ?: "none"
            val sni = uri.getQueryParameter("sni") ?: host
            val rawFp = uri.getQueryParameter("fp")?.lowercase()
            val fp = if (rawFp in validFingerprints) rawFp!! else "chrome"
            val flow = uri.getQueryParameter("flow")
            val type = uri.getQueryParameter("type") ?: "tcp"

            val obj = JSONObject().apply {
                put("type", "vless")
                put("tag", tag)
                put("server", host)
                put("server_port", port)
                put("uuid", uuid)
                if (!flow.isNullOrEmpty()) put("flow", flow)
            }

            if (security == "tls" || security == "reality") {
                val tls = JSONObject().apply {
                    put("enabled", true)
                    put("server_name", sni)
                    put("utls", JSONObject().put("enabled", true).put("fingerprint", fp))
                }
                if (security == "reality") {
                    val pbk = uri.getQueryParameter("pbk") ?: return null
                    val cleanPbk = pbk.trim()
                    val decodedPbk = try {
                        Base64.decode(cleanPbk, Base64.URL_SAFE or Base64.NO_WRAP)
                    } catch (_: IllegalArgumentException) {
                        try {
                            Base64.decode(cleanPbk, Base64.DEFAULT)
                        } catch (_: Exception) {
                            null
                        }
                    }
                    if (cleanPbk.isEmpty() || decodedPbk == null || decodedPbk.size != 32) return null
                    val sid = uri.getQueryParameter("sid") ?: ""
                    tls.put("reality", JSONObject().apply {
                        put("enabled", true)
                        put("public_key", cleanPbk)
                        put("short_id", sid)
                    })
                }
                obj.put("tls", tls)
            }

            if (type == "ws") {
                val path = uri.getQueryParameter("path") ?: "/"
                val wsHost = uri.getQueryParameter("host") ?: sni
                obj.put("transport", JSONObject().apply {
                    put("type", "ws")
                    put("path", path)
                    put("headers", JSONObject().put("Host", wsHost))
                })
            } else if (type == "grpc") {
                val serviceName = uri.getQueryParameter("serviceName") ?: ""
                obj.put("transport", JSONObject().apply {
                    put("type", "grpc")
                    put("service_name", serviceName)
                })
            }

            obj
        } catch (e: Exception) {
            null
        }
    }
}
