package com.example.googleautotunnel

import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

object SubscriptionParser {

    private val allowedFlags = listOf("🇩🇪", "🇳🇱", "🇺🇸", "🇫🇮", "🇵🇱", "🇬🇧", "🇫🇷")
    private val allowedNames = listOf(
        "germany", "netherlands", "united states", "usa",
        "finland", "poland", "united kingdom", "france"
    )
    private val allowedCodeRegex = Regex(
        "(?<![a-zA-Z])(DE|NL|US|FI|PL|GB|UK|FR)(?![a-zA-Z])",
        RegexOption.IGNORE_CASE
    )
    private val validFingerprints = setOf(
        "chrome", "firefox", "edge", "safari", "ios", "random", "randomized"
    )

    fun fetchAndBuildConfig(source: String): String {
        val rawText = if (source.startsWith("http://") || source.startsWith("https://")) {
            downloadText(source)
        } else {
            source
        }

        val allLines = decodeIfBase64(rawText)
            .lines()
            .map { it.trim() }
            .filter { it.startsWith("vless://") }

        val regionalLines = allLines.filter { isAllowedRegion(it) }
        val lines = if (regionalLines.isNotEmpty()) regionalLines else allLines

        val outbounds = JSONArray()
        val nodeTags = JSONArray()

        var index = 0
        for (line in lines) {
            if (index >= 30) break
            val node = parseVless(line, "node-$index") ?: continue
            outbounds.put(node)
            nodeTags.put("node-$index")
            index++
        }

        if (nodeTags.length() == 0) {
            throw IllegalStateException("Не найдено ни одного рабочего VLESS-ключа")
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
            put(urltest)
            for (i in 0 until outbounds.length()) {
                put(outbounds.getJSONObject(i))
            }
            put(JSONObject().put("type", "direct").put("tag", "direct"))
            put(JSONObject().put("type", "dns").put("tag", "dns-out"))
        }

        val root = JSONObject().apply {
            put("log", JSONObject().put("level", "warn"))
            put("dns", JSONObject().apply {
                put("servers", JSONArray().apply {
                    put(JSONObject().put("tag", "remote").put("address", "1.1.1.1").put("detour", "auto"))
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
            })
            put("outbounds", finalOutbounds)
            put("route", JSONObject().apply {
                put("rules", JSONArray().apply {
                    put(JSONObject().put("protocol", "dns").put("outbound", "dns-out"))
                })
                put("final", "auto")
            })
        }

        return root.toString()
    }

    private fun isAllowedRegion(uriStr: String): Boolean {
        val hashIdx = uriStr.indexOf('#')
        if (hashIdx == -1 || hashIdx + 1 >= uriStr.length) return false

        val rawRemark = uriStr.substring(hashIdx + 1)
        val remark = try {
            URLDecoder.decode(rawRemark, "UTF-8")
        } catch (e: Exception) {
            rawRemark
        }

        if (allowedFlags.any { remark.contains(it) }) return true

        val lower = remark.lowercase()
        if (allowedNames.any { lower.contains(it) }) return true

        return allowedCodeRegex.containsMatchIn(remark)
    }

    private fun downloadText(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 10000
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
