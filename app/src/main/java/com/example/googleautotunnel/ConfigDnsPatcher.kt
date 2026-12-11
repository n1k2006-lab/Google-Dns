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

    /** Меняет адреса только внутри секции DNS, остальные поля не трогает. */
    private fun replaceAddresses(dns: JSONObject?, from: String, to: String) {
        if (dns == null) return

        val servers = dns.optJSONArray("servers")
        if (servers != null) {
            for (index in 0 until servers.length()) {
                when (val entry = servers.opt(index)) {
                    // В sing-box допустимы и строки: "servers": ["1.1.1.1"].
                    is String -> if (entry == from) servers.put(index, to)
                    is JSONObject -> if (entry.optString("address", "") == from) {
                        entry.put("address", to)
                    }
                }
            }
        }

        // Старый формат: "dns": {"server": "1.1.1.1"}.
        if (dns.optString("server", "") == from) dns.put("server", to)
    }
}
