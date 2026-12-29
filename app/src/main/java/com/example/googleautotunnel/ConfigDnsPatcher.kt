package com.example.googleautotunnel

import org.json.JSONObject

/**
 * Подмена DNS в готовом конфиге sing-box (кэш конфига + AdGuard).
 *
 * Раньше это была строковая замена `configJson.replace("\"1.1.1.1\"", "\"94.140.14.14\"")`.
 * Она «попадала» в любое место документа: в remark узла, в `sni`, в `path` транспорта и
 * в прочие строки, где адрес DNS случайно совпадал. Испорченный конфиг sing-box
 * отвергает целиком — VPN просто не запускался, а причина была не видна.
 *
 * Теперь правится только `dns.servers[].address` (и устаревшее `dns.server`).
 * Схема адреса при подмене сохраняется: в кэше может лежать и старый `1.1.1.1`,
 * и новый `tcp://1.1.1.1` (DNS поверх TCP), и переключать AdGuard нужно в обоих.
 * Если JSON повреждён, конфиг возвращается как есть: подменять DNS в нечитаемом
 * документе бессмысленно, а «тихо починить» строковой заменой — значит снова
 * получить невалидный конфиг неизвестного вида.
 *
 * Без Android API — покрыто JVM-тестами ([ConfigDnsPatcherTest]).
 */
object ConfigDnsPatcher {

    /**
     * Заменяет DNS в конфиге.
     *
     * @param configJson готовый JSON конфига sing-box
     * @param defaultDns обычный DNS (например `1.1.1.1`)
     * @param adBlockDns DNS-сервер с блокировкой рекламы (например `94.140.14.14`)
     * @param adBlock true — включаем AdGuard DNS, false — возвращаем обычный
     */
    fun patch(
        configJson: String,
        defaultDns: String,
        adBlockDns: String,
        adBlock: Boolean
    ): String {
        if (defaultDns.isEmpty() || adBlockDns.isEmpty() || defaultDns == adBlockDns) return configJson
        val from = if (adBlock) defaultDns else adBlockDns
        val to = if (adBlock) adBlockDns else defaultDns
        return try {
            val root = JSONObject(configJson)
            replaceAddresses(root.optJSONObject("dns"), from, to)
            root.toString()
        } catch (e: Exception) {
            // Битая JSON-строка: sing-box её всё равно не примет. Оставляем как есть —
            // ошибку видно в логе запуска, а не «спрятанной» под удачной заменой.
            configJson
        }
    }

    /**
     * Меняет адреса только внутри секции DNS, остальные поля не трогает.
     *
     * Схема записи сохраняется: `tcp://1.1.1.1` ↔ `tcp://94.140.14.14` и
     * `1.1.1.1` ↔ `94.140.14.14` переключаются одинаково — кэш конфига мог быть
     * собран и до перехода на DNS поверх TCP, и после него.
     */
    private fun replaceAddresses(dns: JSONObject?, from: String, to: String) {
        if (dns == null) return

        val servers = dns.optJSONArray("servers")
        if (servers != null) {
            for (index in 0 until servers.length()) {
                when (val entry = servers.opt(index)) {
                    // В sing-box допустимы и строки: "servers": ["1.1.1.1"].
                    is String -> switchedAddress(entry, from, to)
                        ?.let { servers.put(index, it) }
                    is JSONObject -> switchedAddress(entry.optString("address", ""), from, to)
                        ?.let { entry.put("address", it) }
                }
            }
        }

        // Старый формат: "dns": {"server": "1.1.1.1"}.
        switchedAddress(dns.optString("server", ""), from, to)
            ?.let { dns.put("server", it) }
    }

    /** Схема адреса (`tcp://`, `udp://`, `tls://`, …) — часть формата sing-box. */
    private val ADDRESS_SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")

    /**
     * Новый адрес с сохранением схемы записи или null, если это не тот DNS-сервер.
     *
     * Голый IP остаётся голым, `tcp://1.1.1.1` остаётся `tcp://…`: адрес DoH вида
     * `https://1.1.1.1/dns-query` не совпадает целиком и поэтому не переписывается.
     */
    private fun switchedAddress(current: String, from: String, to: String): String? {
        if (current.isEmpty()) return null
        if (current == from) return to
        val scheme = ADDRESS_SCHEME.find(current)?.value
        if (scheme == null) {
            return if (current == withoutScheme(from)) withoutScheme(to) else null
        }
        val host = current.substring(scheme.length)
        return if (host == withoutScheme(from)) scheme + withoutScheme(to) else null
    }

    /** Адрес без префикса схемы: `tcp://1.1.1.1` → `1.1.1.1`. */
    private fun withoutScheme(address: String): String =
        ADDRESS_SCHEME.find(address)?.let { address.substring(it.value.length) } ?: address
}
