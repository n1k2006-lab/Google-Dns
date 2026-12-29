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
 * Патч синхронно правит две секции: `route.rules` (трафик идёт напрямую) и
 * `dns.rules` (домены резолвит локальный сервер `tag: "local"`, а не `remote`
 * с `detour: proxy`) — иначе адрес сайта всё равно приходил бы из-за рубежа.
 *
 * Правило правится прямо в готовом конфиге sing-box, поэтому переключение галочки
 * не требует перекачивать подписки из сети — достаточно перезапустить туннель.
 *
 * Операция идемпотентна: правило с тем же маркером сначала удаляется, и только
 * потом (при `bypassLocalDomains = true`) добавляется заново — дубликатов не будет.
 * Правила-действия sing-box v1.11 (`{"action":"sniff"}`, `{"protocol":"dns",
 * "action":"hijack-dns"}`, `reject`) не имеют `domain_suffix` и `outbound`, поэтому
 * патч их не трогает: своё правило он ставит прямо перед `ip_is_private`.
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
    private const val KEY_SERVER = "server"

    /** Тег локального резолвера в `dns.servers` (`{"tag":"local","address":"local"}`). */
    private const val LOCAL_DNS_TAG = "local"

    /**
     * Добавляет или убирает правило обхода локальных доменов: `route.rules` —
     * `{"domain_suffix": […], "outbound": "direct"}`, `dns.rules` —
     * `{"domain_suffix": […], "server": "local"}` (если локальный сервер есть
     * в `dns.servers`).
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
            if (existing != null || bypassLocalDomains) {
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
            }
            // Трафика мало: имя сайта должно резолвиться локально, а не через `remote`.
            patchDnsLocalRule(root, bypassLocalDomains)
            root.toString()
        } catch (e: Exception) {
            configJson
        }
    }

    /**
     * Правило для `dns.rules`: локальные домены резолвит сервер `tag: "local"`.
     *
     * Без него трафик уже идёт напрямую, но адрес сайта всё равно спрашивается
     * у `remote` (с `detour: proxy`), и `.ru`-сервисы получают зарубежный ответ
     * или не отвечают вовсе. Правило ставится первым: DNS-правила проверяются
     * по порядку, и общее правило не должно его перекрыть.
     */
    private fun patchDnsLocalRule(root: JSONObject, bypassLocalDomains: Boolean) {
        val dns = root.optJSONObject("dns") ?: return
        val servers = dns.optJSONArray("servers") ?: return
        if (!hasLocalDnsServer(servers)) return
        val existing = dns.optJSONArray("rules")
        // Убирать нечего: пустой массив ради отсутствующего правила не создаём.
        if (existing == null && !bypassLocalDomains) return
        val cleaned = JSONArray()
        if (existing != null) {
            for (index in 0 until existing.length()) {
                val rule = existing.optJSONObject(index)
                if (rule != null && isLocalDnsRule(rule)) continue
                cleaned.put(existing.opt(index))
            }
        }
        val rules = if (bypassLocalDomains) {
            JSONArray().apply {
                put(dnsLocalRule())
                for (index in 0 until cleaned.length()) put(cleaned.opt(index))
            }
        } else {
            cleaned
        }
        dns.put("rules", rules)
    }

    /** Новое правило обхода локальных доменов. */
    private fun localDomainRule(): JSONObject = JSONObject().apply {
        put(KEY_DOMAIN_SUFFIX, localSuffixesArray())
        put("outbound", DIRECT_OUTBOUND)
    }

    /** То же правило для DNS: сервер `local` вместо зарубежного `remote`. */
    private fun dnsLocalRule(): JSONObject = JSONObject().apply {
        put(KEY_DOMAIN_SUFFIX, localSuffixesArray())
        put(KEY_SERVER, LOCAL_DNS_TAG)
    }

    private fun localSuffixesArray(): JSONArray = JSONArray().apply {
        LOCAL_DOMAIN_SUFFIXES.forEach { put(it) }
    }

    /** Есть ли в `dns.servers` локальный резолвер (`tag == "local"`). */
    private fun hasLocalDnsServer(servers: JSONArray): Boolean =
        (0 until servers.length()).any { index ->
            val server = servers.optJSONObject(index) ?: return@any false
            server.optString("tag", "").equals(LOCAL_DNS_TAG, ignoreCase = true)
        }

    /**
     * Наше правило? Проверяем и массив, и строковый вариант `domain_suffix`
     * (sing-box принимает оба). Достаточно того, чтобы все суффиксы правила были
     * локальными: чужое правило с `.ru` и `.рф` не трогаем.
     */
    private fun isLocalDomainRule(rule: JSONObject): Boolean {
        if (!rule.optString("outbound", "").equals(DIRECT_OUTBOUND, ignoreCase = true)) return false
        val suffixes = suffixesOf(rule) ?: return false
        if (suffixes.isEmpty()) return false
        return suffixes.all { isLocalSuffix(it) }
    }

    /** Наше DNS-правило: те же локальные суффиксы и сервер `local`. */
    private fun isLocalDnsRule(rule: JSONObject): Boolean {
        if (!rule.optString(KEY_SERVER, "").equals(LOCAL_DNS_TAG, ignoreCase = true)) return false
        val suffixes = suffixesOf(rule) ?: return false
        if (suffixes.isEmpty()) return false
        return suffixes.all { isLocalSuffix(it) }
    }

    /** Суффиксы правила (`domain_suffix` массивом или строкой); `null` — поля нет. */
    private fun suffixesOf(rule: JSONObject): List<String>? =
        when (val value = rule.opt(KEY_DOMAIN_SUFFIX)) {
            is JSONArray -> (0 until value.length()).map { value.optString(it, "") }
            is String -> listOf(value)
            else -> null
        }?.filter { it.isNotEmpty() }

    private fun isLocalSuffix(suffix: String): Boolean =
        LOCAL_DOMAIN_SUFFIXES.any { local -> suffix.equals(local, ignoreCase = true) }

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
