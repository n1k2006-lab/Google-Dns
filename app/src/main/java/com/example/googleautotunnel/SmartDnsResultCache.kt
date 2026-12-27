package com.example.googleautotunnel

import org.json.JSONObject

/**
 * Кэш результатов проверки Smart DNS: вердикт Gemini, адрес и задержки.
 *
 * Проверка стоит двух сетевых запросов на каждый сервер (DNS + HTTPS), поэтому
 * результат живёт [TTL_MS]: при повторном включении режима «Только Smart DNS»
 * список уже знает, какой сервер открывает Gemini, и не мигает «проверяю…».
 *
 * Формат (SharedPreferences, строка):
 * {"111.88.96.54":{"v":"ok","ip":"142.250.1.1","dns":18,"http":240,"code":200,"t":1700000000000}}
 * Ключ — нормализованный адрес ([SmartDnsCatalog.ParsedSmartDns.normalizedAddress]),
 * поэтому запись переживает повторную вставку того же сервера в другом виде.
 *
 * Класс не зависит от Android API — покрыт JVM-тестами ([SmartDnsResultCacheTest]).
 */
object SmartDnsResultCache {

    /** Через сколько часов проверку нужно повторять. */
    const val TTL_MS = 6L * 60L * 60L * 1000L

    /**
     * @param verdict вердикт страницы Gemini через этот DNS
     * @param resolvedIp адрес, который вернул DNS
     * @param dnsLatencyMs время DNS-запроса в мс (-1 — не измерено)
     * @param httpLatencyMs время HTTPS-пробы в мс (-1 — не измерено)
     * @param httpCode код ответа Gemini (0 — ответа не было)
     * @param reason человеческая причина, если вердикт не OK
     * @param checkedAt время проверки
     */
    data class Entry(
        val verdict: GeminiProbe.Verdict,
        val resolvedIp: String?,
        val dnsLatencyMs: Int,
        val httpLatencyMs: Int,
        val httpCode: Int,
        val reason: String?,
        val checkedAt: Long
    )

    /** Битый JSON безопасно даёт пустую карту: кэш — не критичные данные. */
    fun parse(raw: String?): MutableMap<String, Entry> {
        val result = mutableMapOf<String, Entry>()
        if (raw.isNullOrBlank()) return result
        try {
            val root = JSONObject(raw)
            for (address in root.keys()) {
                val obj = root.optJSONObject(address) ?: continue
                val checkedAt = obj.optLong("t", 0L)
                if (checkedAt <= 0L) continue
                result[address] = Entry(
                    verdict = verdictOf(obj.optString("v", "")),
                    resolvedIp = obj.optString("ip", "").takeIf { it.isNotEmpty() },
                    dnsLatencyMs = obj.optInt("dns", -1),
                    httpLatencyMs = obj.optInt("http", -1),
                    httpCode = obj.optInt("code", 0),
                    reason = obj.optString("reason", "").takeIf { it.isNotEmpty() },
                    checkedAt = checkedAt
                )
            }
        } catch (_: Exception) {
        }
        return result
    }

    /** Сериализует только свежие записи: просроченные хранить незачем. */
    fun serialize(entries: Map<String, Entry>, now: Long): String {
        val root = JSONObject()
        for ((address, entry) in entries) {
            if (!isFresh(entry, now)) continue
            val obj = JSONObject()
                .put("v", entry.verdict.name.lowercase())
                .put("t", entry.checkedAt)
                .put("dns", entry.dnsLatencyMs)
                .put("http", entry.httpLatencyMs)
                .put("code", entry.httpCode)
            entry.resolvedIp?.let { obj.put("ip", it) }
            entry.reason?.let { obj.put("reason", it) }
            root.put(address, obj)
        }
        return root.toString()
    }

    fun isFresh(entry: Entry?, now: Long): Boolean {
        if (entry == null || entry.checkedAt <= 0L) return false
        return now - entry.checkedAt <= TTL_MS
    }

    /** Статус Gemini для списка серверов: просроченная запись — «не проверено». */
    fun geminiStatus(entry: Entry?, now: Long): GeminiRegions.Status {
        if (!isFresh(entry, now)) return GeminiRegions.Status.UNKNOWN
        return when (entry?.verdict) {
            GeminiProbe.Verdict.OK -> GeminiRegions.Status.OK
            GeminiProbe.Verdict.BLOCKED -> GeminiRegions.Status.UNSUPPORTED
            else -> GeminiRegions.Status.UNKNOWN
        }
    }

    /** Основная задержка сервера: HTTPS важнее DNS (там сам Google), иначе DNS. */
    fun totalLatencyMs(entry: Entry?): Int {
        if (entry == null) return -1
        if (entry.httpLatencyMs > 0) return entry.httpLatencyMs
        if (entry.dnsLatencyMs > 0) return entry.dnsLatencyMs
        return -1
    }

    /**
     * Порядок выбора лучшего Smart DNS: `0` — свежий OK, `1` — неизвестно,
     * `2` — регион закрыт. Меньше — лучше.
     */
    fun rankForPick(entry: Entry?, now: Long): Int = when (geminiStatus(entry, now)) {
        GeminiRegions.Status.OK -> 0
        GeminiRegions.Status.UNKNOWN -> 1
        GeminiRegions.Status.UNSUPPORTED -> 2
    }

    private fun verdictOf(raw: String): GeminiProbe.Verdict = when (raw.trim().lowercase()) {
        "ok" -> GeminiProbe.Verdict.OK
        "blocked" -> GeminiProbe.Verdict.BLOCKED
        else -> GeminiProbe.Verdict.UNKNOWN
    }
}
