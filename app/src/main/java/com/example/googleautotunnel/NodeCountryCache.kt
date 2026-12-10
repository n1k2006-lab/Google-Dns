package com.example.googleautotunnel

import org.json.JSONObject

/**
 * Кэш «узел → реальная страна выхода».
 *
 * Проверка страны — это лишний запрос через туннель и переключение узла,
 * поэтому результат живёт [TTL_MS]: при повторном запуске VPN узлы с известной
 * хорошей страной берутся сразу, без повторных проб.
 *
 * Формат хранения (SharedPreferences, строка): {"DE-0":{"cc":"DE","t":1700000000000}}.
 * Класс не зависит от Android API — покрывается JVM-тестами.
 */
object NodeCountryCache {

    /** Через сколько часов страну узла нужно проверять заново. */
    const val TTL_MS = 12L * 60L * 60L * 1000L

    /** Больше этого числа записей кэш не растёт: старые вытесняются. */
    private const val MAX_ENTRIES = 400

    data class Entry(val country: String, val checkedAt: Long)

    fun parse(raw: String?): MutableMap<String, Entry> {
        val result = mutableMapOf<String, Entry>()
        if (raw.isNullOrBlank()) return result
        try {
            val root = JSONObject(raw)
            for (node in root.keys()) {
                val obj = root.optJSONObject(node) ?: continue
                val country = obj.optString("cc", "").uppercase()
                val checkedAt = obj.optLong("t", 0L)
                if (country.length == 2 && checkedAt > 0L) {
                    result[node] = Entry(country, checkedAt)
                }
            }
        } catch (_: Exception) {
        }
        return result
    }

    /** Сериализует только «свежие» записи: просроченные не нужно хранить. */
    fun serialize(entries: Map<String, Entry>, now: Long): String {
        val root = JSONObject()
        for ((node, entry) in entries) {
            if (!isFresh(entry, now)) continue
            root.put(
                node,
                JSONObject()
                    .put("cc", entry.country.uppercase())
                    .put("t", entry.checkedAt)
            )
        }
        return root.toString()
    }

    fun put(entries: MutableMap<String, Entry>, node: String, country: String, now: Long) {
        val code = country.trim().uppercase()
        if (code.length != 2) return
        entries[node] = Entry(code, now)
        if (entries.size > MAX_ENTRIES) {
            val oldest = entries.entries.minByOrNull { it.value.checkedAt }?.key ?: return
            entries.remove(oldest)
        }
    }

    fun isFresh(entry: Entry?, now: Long): Boolean {
        if (entry == null || entry.checkedAt <= 0L) return false
        return now - entry.checkedAt <= TTL_MS
    }

    fun status(entry: Entry?, now: Long): GeminiRegions.Status {
        if (!isFresh(entry, now)) return GeminiRegions.Status.UNKNOWN
        return GeminiRegions.status(entry?.country)
    }
}
