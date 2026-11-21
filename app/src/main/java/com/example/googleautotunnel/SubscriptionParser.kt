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

    private const val MAX_NODES = 50
    private val validFingerprints = setOf(
        "chrome", "firefox", "edge", "safari", "ios", "random", "randomized"
    )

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

    fun fetchAndBuildConfig(primarySource: String, fallbacks: List<String> = emptyList()): ParseResult {
        val sources = if (primarySource.startsWith("http://") || primarySource.startsWith("https://")) {
            listOf(primarySource) + fallbacks
        } else {
            listOf(primarySource)
        }

        val plCollected = LinkedHashSet<String>()
        val otherCollected = LinkedHashSet<String>()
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
                    val code = detectCountryCode(line) ?: continue
                    if (code == "PL") {
                        plCollected.add(line)
                    } else {
                        otherCollected.add(line)
                    }
                }

                // Собираем, пока не найдём хотя бы 5 польских и 15 всего (или не пройдут все базы)
                if (plCollected.size >= 5 && (plCollected.size + otherCollected.size) >= 20) break
            } catch (e: Exception) {
                lastError = e
            }
        }

        if (plCollected.isEmpty() && otherCollected.isEmpty()) {
            throw IllegalStateException(lastError?.message ?: "Не удалось загрузить рабочие VLESS-ключи")
        }

        val outbounds = JSONArray()
        val plTags = JSONArray()
        val euTags = JSONArray()

        var index = 0
        // Сначала добавляем все польские (до 25 штук)
        for (line in plCollected) {
            if (index >= 25) break
            val tag = "PL-$index"
            val node = parseVless(line, tag) ?: continue
            outbounds.put(node)
            plTags.put(tag)
            index++
        }
        // Остаток лимита заполняем остальной Европой/США
        for (line in otherCollected) {
            if (index >= MAX_NODES) break
            val code = detectCountryCode(line) ?: "EU"
            val tag = "$code-$index"
            val node = parseVless(line, tag) ?: continue
            outbounds.put(node)
            euTags.put(tag)
            index++
        }

        val totalNodes = plTags.length() + euTags.length()
        if (totalNodes == 0) {
            throw IllegalStateException("Не найдено ни одного валидного VLESS-ключа")
        }

        val selectorOutbounds = JSONArray()
        val finalOutbounds = JSONArray()

        val hasPl = plTags.length() > 0
        val hasEu = euTags.length() > 0

        if (hasPl) selectorOutbounds.put("pl_auto")
        if (hasEu) selectorOutbounds.put("eu_auto")

        val selector = JSONObject().apply {
            put("type", "selector")
            put("tag", "proxy")
            put("outbounds", selectorOutbounds)
            put("default", if (hasPl) "pl_auto" else "eu_auto")
        }
        finalOutbounds.put(selector)

        if (hasPl) {
            finalOutbounds.put(JSONObject().apply {
                put("type", "urltest")
                put("tag", "pl_auto")
                put("outbounds", plTags)
                put("url", "https://www.gstatic.com/generate_204")
                put("interval", "3m")
                put("tolerance", 50)
            })
        }

        if (hasEu) {
            finalOutbounds.put(JSONObject().apply {
                put("type", "urltest")
                put("tag", "eu_auto")
                put("outbounds", euTags)
                put("url", "https://www.gstatic.com/generate_204")
                put("interval", "3m")
                put("tolerance", 50)
            })
        }

        for (i in 0 until outbounds.length()) {
            finalOutbounds.put(outbounds.getJSONObject(i))
        }
        finalOutbounds.put(JSONObject().put("type", "direct").put("tag", "direct"))
        finalOutbounds.put(JSONObject().put("type", "dns").put("tag", "dns-out"))

        val root = JSONObject().apply {
            put("log", JSONObject().put("level", "warn"))
            put("experimental", JSONObject().apply {
                put("clash_api", JSONObject().apply {
                    put("external_controller", "127.0.0.1:9090")
                })
            })
            put("dns", JSONObject().apply {
                put("servers", JSONArray().apply {
                    put(JSONObject().put("tag", "remote").put("address", "1.1.1.1").put("detour", "proxy"))
                })
            })
            put("inbounds", JSONArray().apply {
                put(JSONObject().apply {
                    put("type", "tun")
                    put("tag", "tun-in")
                    put("inet4_address", "172.19.0.1/30")
                    put("mtu", 1500)
                    put("auto_route", true)
                    put("stack", "gvisor")
                    put("sniff", true)
                })
                put(JSONObject().apply {
                    put("type", "http")
                    put("tag", "http-in")
                    put("listen", "127.0.0.1")
                    put("listen_port", 2080)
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

        return ParseResult(root.toString(), totalNodes)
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
                    val sid = uri.getQueryParameter("sid") ?: ""
                    tls.put("reality", JSONObject().apply {
                        put("enabled", true)
                        put("public_key", pbk)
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
