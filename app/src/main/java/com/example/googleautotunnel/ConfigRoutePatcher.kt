package com.example.googleautotunnel

import org.json.JSONArray
import org.json.JSONObject

/**
 * Обход локальных доменов в режиме Split Tunneling `EXCLUDE`.
 *
 * Раньше мимо VPN шли только приватные IP (`ip_is_private`), поэтому локальные
 * сайты (`.ru`, `.by`, `.su`, `.xn--p1ai`) заворачивались в туннель: банки и
 * госсервисы тормозили или рвались через зарубежный выход.
 *
 * Правило правится прямо в готовом конфиге sing-box, поэтому переключение галочки
 * не требует перекачивать подписки из сети — достаточно перезапустить туннель.
 *
 * Операция идемпотентна: правило с тем же маркером сначала удаляется, и только
 * потом (при `bypassLocalDomains = true`) добавляется заново — дубликатов не будет.
 * Битый JSON возвращается как есть: sing-box всё равно его не примет, а «тихо
 * починить» строковой заменой значило бы получить невалидный конфиг.
 *
 * Без Android API — покрыто JVM-тестами ([ConfigRoutePatcherTest]).
 */
object ConfigRoutePatcher {

    /** Локальные TLD, которые должны идти напрямую (мимо VPN). */
    val LOCAL_DOMAIN_SUFFIXES = listOf(".ru", ".by", ".su", ".xn--p1ai")

    private const val DIRECT_OUTBOUND = "direct"
    private const val KEY_DOMAIN_SUFFIX = "domain_suffix"

    /**
     * Добавляет или убирает правило `{"domain_suffix": […], "outbound": "direct"}`
     * в `route.rules`.
     *
     * @param configJson готовый JSON конфига sing-box
     * @param bypassLocalDomains true — локальные домены идут напрямую
     */
    fun patchLocalDomains(configJson: String, bypassLocalDomains: Boolean): String {
        if (configJson.isBlank()) return configJson
        return try {
            val root = JSONObject(configJson)
            val route = root.optJSONObject("route") ?: return configJson
            val existing = route.optJSONArray("rules")
            // Убирать нечего: конфиг без rules не переписываем ради пустого массива.
            if (existing == null && !bypassLocalDomains) return configJson
            val source = existing ?: JSONArray()

            val cleaned = JSONArray()
            for (index in 0 until source.length()) {
                val rule = source.optJSONObject(index)
                if (rule != null && isLocalDomainRule(rule)) continue
                cleaned.put(source.opt(index))
            }

            val rules = if (bypassLocalDomains) {
                insertBeforePrivateRule(cleaned, localDomainRule())
            } else {
                cleaned
            }
            route.put("rules", rules)
            root.toString()
        } catch (e: Exception) {
            configJson
        }
    }

    /** Новое правило обхода локальных доменов. */
    private fun localDomainRule(): JSONObject = JSONObject().apply {
        put(KEY_DOMAIN_SUFFIX, JSONArray().apply { LOCAL_DOMAIN_SUFFIXES.forEach { put(it) } })
        put("outbound", DIRECT_OUTBOUND)
    }

    /**
     * Наше правило? Проверяем и массив, и строковый вариант `domain_suffix`
     * (sing-box принимает оба). Достаточно того, чтобы все суффиксы правила были
     * локальными: чужое правило с `.ru` и `.рф` не трогаем.
     */
    private fun isLocalDomainRule(rule: JSONObject): Boolean {
        if (!rule.optString("outbound", "").equals(DIRECT_OUTBOUND, ignoreCase = true)) return false
        val suffixes = when (val value = rule.opt(KEY_DOMAIN_SUFFIX)) {
            is JSONArray -> (0 until value.length()).map { value.optString(it, "") }
            is String -> listOf(value)
            else -> return false
        }.filter { it.isNotEmpty() }
        if (suffixes.isEmpty()) return false
        return suffixes.all { suffix ->
            LOCAL_DOMAIN_SUFFIXES.any { local -> suffix.equals(local, ignoreCase = true) }
        }
    }

    /**
     * Вставляет правило после `dns`/`http-in`, но перед `ip_is_private`: так
     * локальные домены резолвятся напрямую раньше, чем сработает общее правило
     * для приватных подсетей. Если `ip_is_private` нет — правило идёт в конец.
     */
    private fun insertBeforePrivateRule(rules: JSONArray, rule: JSONObject): JSONArray {
        var insertAt = rules.length()
        for (index in 0 until rules.length()) {
            if (rules.optJSONObject(index)?.optBoolean("ip_is_private", false) == true) {
                insertAt = index
                break
            }
        }
        val result = JSONArray()
        for (index in 0 until rules.length()) {
            if (index == insertAt) result.put(rule)
            result.put(rules.opt(index))
        }
        if (insertAt >= rules.length()) result.put(rule)
        return result
    }
}
