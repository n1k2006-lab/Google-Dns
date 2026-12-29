package com.example.googleautotunnel

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/**
 * Каталог адресов Smart DNS для режима «Только Smart DNS».
 *
 * Пользователь вставляет в поле то, что скопировал откуда угодно: адрес из настроек
 * Android «Частная служба DNS» (`xbox-dns.ru`), URL DoH-сервера
 * (`https://xbox-dns.ru/dns-query`) или обычный IPv4 (`111.88.96.54`). Здесь это
 * приводится к одному виду: [ParsedSmartDns.normalizedAddress] — идентификатор записи
 * (ключ кэша проверок), а [ParsedSmartDns.singBoxAddress] — строка, которую понимает
 * `dns.servers[].address` в `sing-box v1.11.15`:
 *  - DoH: `https://host[:port]/path` (пустой путь или `/` достраивается до `/dns-query`,
 *    иначе `https://xbox-dns.ru` и `https://xbox-dns.ru/dns-query` были бы двумя записями);
 *  - DoT: `tls://host[:port]`;
 *  - plain UDP: `ip` (порт 53) или `udp://ip:port`.
 *
 * [ParsedSmartDns.requiresResolver] говорит, нужно ли sing-box разрешать домен самого
 * DoH/DoT-сервера отдельным bootstrap-сервером: у plain UDP резолвить нечего.
 *
 * Класс не зависит от Android API — покрыт JVM-тестами ([SmartDnsCatalogTest]).
 */
object SmartDnsCatalog {

    enum class SmartDnsProtocol { UDP, DOH, DOT }

    /** Разобранный адрес Smart DNS. */
    data class ParsedSmartDns(
        val protocol: SmartDnsProtocol,
        /** Стабильный идентификатор записи: ключ кэша и сравнение дублей. */
        val normalizedAddress: String,
        /** Адрес в формате `dns.servers[].address` для sing-box v1.11.15. */
        val singBoxAddress: String,
        val host: String,
        val port: Int,
        /** Домен сервера нужно разрешить bootstrap-сервером (DoH/DoT без IP). */
        val requiresResolver: Boolean
    )

    /**
     * Запись каталога. Уникальность определяется нормализованным адресом
     * ([parseAddress] от [address]), а не самим текстом строки.
     */
    data class SmartDnsEntry(
        val address: String,
        val name: String,
        val builtIn: Boolean = false
    )

    private const val DEFAULT_UDP_PORT = 53
    private const val DEFAULT_DOT_PORT = 853
    private const val DEFAULT_DOH_PORT = 443

    private const val DOH_SCHEME = "https://"
    private const val DOT_SCHEME = "tls://"
    private const val UDP_SCHEME = "udp://"

    /** Стандартный путь DoH: сервер без пути отвечает 404, sing-box его не добавляет. */
    private const val DEFAULT_DOH_PATH = "/dns-query"

    /** Стартовые серверы: показываются в списке до того, как пользователь что-то добавил. */
    val DEFAULT_ENTRIES: List<SmartDnsEntry> = listOf(
        SmartDnsEntry("https://xbox-dns.ru/dns-query", "Xbox DNS (DoH)", builtIn = true),
        SmartDnsEntry("tls://xbox-dns.ru", "Xbox DNS (DoT)", builtIn = true),
        SmartDnsEntry("111.88.96.54", "Xbox DNS (IPv4)", builtIn = true),
        SmartDnsEntry("https://dns.malw.link/dns-query", "Malw.link (DoH)", builtIn = true),
        SmartDnsEntry("tls://dns.malw.link", "Malw.link (DoT)", builtIn = true)
    )

    /**
     * Разбирает то, что пользователь вставил в поле адреса.
     *
     * Порядок разбора важен: `tls://`, `udp://` и голый IPv4 не должны «утечь»
     * в ветку домена DoT, а `https://` — никогда не стать DoT-хостом.
     *
     * @return `null` для пустой строки, пробелов внутри, `http://`, мусора
     *   и недопустимого порта.
     */
    fun parseAddress(raw: String): ParsedSmartDns? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        if (value.any { it.isWhitespace() }) return null

        if (value.startsWith(DOH_SCHEME, ignoreCase = true)) return parseDoh(value)
        if (value.startsWith(DOT_SCHEME, ignoreCase = true)) {
            return parseDot(value.substring(DOT_SCHEME.length))
        }
        if (value.startsWith(UDP_SCHEME, ignoreCase = true)) {
            return parseUdp(value.substring(UDP_SCHEME.length))
        }
        // Голый IPv4 (`111.88.96.54` / `111.88.96.54:53`) — это plain UDP, а не DoT.
        if (isIpv4Literal(value.substringBefore(':'))) return parseUdp(value)
        // Иначе — домен DoT: так выглядит хост из настроек «Частная служба DNS» Android.
        return parseDot(value)
    }

    /** DoH: URI обязан дать непустой хост и допустимый порт (по умолчанию 443). */
    private fun parseDoh(value: String): ParsedSmartDns? {
        val uri = try {
            URI(value)
        } catch (_: Exception) {
            return null
        }
        val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        val explicitPort = uri.port
        val port = when {
            explicitPort == -1 -> DEFAULT_DOH_PORT
            explicitPort in 1..65535 -> explicitPort
            else -> return null
        }
        // Пустой путь — это тот же DoH-сервер: `https://xbox-dns.ru` и
        // `https://xbox-dns.ru/dns-query` должны давать одну запись, иначе сервер
        // висел бы в списке дважды и проверялся дважды. Нестандартные пути
        // (`/resolve`) и query (`?foo=1`) сохраняем как есть: их задаёт владелец.
        val rawPath = uri.rawPath
        val path = if (uri.rawQuery == null && (rawPath.isNullOrEmpty() || rawPath == "/")) {
            DEFAULT_DOH_PATH
        } else {
            rawPath.orEmpty()
        }
        val address = buildString {
            append(DOH_SCHEME).append(host)
            if (explicitPort != -1) append(':').append(port)
            append(path)
            uri.rawQuery?.let { query -> append('?').append(query) }
        }
        return ParsedSmartDns(
            protocol = SmartDnsProtocol.DOH,
            normalizedAddress = address,
            singBoxAddress = address,
            host = host,
            port = port,
            requiresResolver = !isIpv4Literal(host)
        )
    }

    /** DoT: `tls://host[:port]` либо голое доменное имя (`xbox-dns.ru`, `dns.malw.link:853`). */
    private fun parseDot(value: String): ParsedSmartDns? {
        val (hostPart, portPart) = splitHostPort(value) ?: return null
        val host = hostPart.lowercase()
        if (!isValidDomainName(host)) return null
        val port = parsePort(portPart, DEFAULT_DOT_PORT) ?: return null
        val address = if (port == DEFAULT_DOT_PORT) "$DOT_SCHEME$host" else "$DOT_SCHEME$host:$port"
        return ParsedSmartDns(
            protocol = SmartDnsProtocol.DOT,
            normalizedAddress = address,
            singBoxAddress = address,
            host = host,
            port = port,
            requiresResolver = true
        )
    }

    /** Plain UDP: только IPv4 (по умолчанию порт 53), резолвер не нужен. */
    private fun parseUdp(value: String): ParsedSmartDns? {
        val (host, portPart) = splitHostPort(value) ?: return null
        if (!isIpv4Literal(host)) return null
        val port = parsePort(portPart, DEFAULT_UDP_PORT) ?: return null
        val address = if (port == DEFAULT_UDP_PORT) host else "$UDP_SCHEME$host:$port"
        return ParsedSmartDns(
            protocol = SmartDnsProtocol.UDP,
            normalizedAddress = address,
            singBoxAddress = address,
            host = host,
            port = port,
            requiresResolver = false
        )
    }

    /** `host`, `host:port` → (host, строка порта или null). Два двоеточия — ошибка. */
    private fun splitHostPort(value: String): Pair<String, String?>? {
        if (value.isEmpty()) return null
        val colon = value.indexOf(':')
        if (colon < 0) return value to null
        if (value.indexOf(':', colon + 1) >= 0) return null
        val host = value.substring(0, colon)
        val port = value.substring(colon + 1)
        if (host.isEmpty() || port.isEmpty()) return null
        return host to port
    }

    /** Порт: отсутствует — дефолт протокола; иначе строго `1..65535`. */
    private fun parsePort(raw: String?, defaultPort: Int): Int? {
        if (raw == null) return defaultPort
        val port = raw.toIntOrNull() ?: return null
        return if (port in 1..65535) port else null
    }

    /** Строго 4 октета `0..255`: `999.1.1.1` — не IPv4 (и не домен). */
    private fun isIpv4Literal(value: String): Boolean {
        val parts = value.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 &&
                part.all { it in '0'..'9' } && part.toIntOrNull() in 0..255
        }
    }

    /**
     * Домен DoT: минимум одна точка, только `a-z0-9.-`, метки не начинаются
     * и не заканчиваются дефисом, имя не начинается и не заканчивается точкой.
     * Набор только из цифр и точек (`999.1.1.1`) доменом не считается: это
     * сломанный IPv4, а не сервер.
     */
    private fun isValidDomainName(host: String): Boolean {
        if (host.length < 3 || host.length > 253) return false
        if (isIpv4Literal(host)) return false
        if (host.all { it in '0'..'9' || it == '.' }) return false
        if (!host.contains('.')) return false
        if (!host.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' }) return false
        return host.split('.').none { label ->
            label.isEmpty() || label.startsWith('-') || label.endsWith('-')
        }
    }

    /** JSON-строка со списком записей: `[{"address":…,"name":…,"builtIn":…}]`. */
    fun serializeEntries(entries: List<SmartDnsEntry>): String {
        val array = JSONArray()
        for (entry in entries) {
            array.put(
                JSONObject()
                    .put("address", entry.address)
                    .put("name", entry.name)
                    .put("builtIn", entry.builtIn)
            )
        }
        return array.toString()
    }

    /**
     * Читает список записей из prefs: адреса нормализуются, дубли выкидываются,
     * битые элементы пропускаются. `null`, пустая строка, битый JSON или список
     * без единого валидного адреса дают [DEFAULT_ENTRIES]: без сервера режим
     * «Только Smart DNS» включить нельзя.
     */
    fun parseEntries(raw: String?): List<SmartDnsEntry> {
        if (raw.isNullOrBlank()) return DEFAULT_ENTRIES.toList()
        val array = try {
            JSONArray(raw)
        } catch (_: Exception) {
            return DEFAULT_ENTRIES.toList()
        }
        val result = ArrayList<SmartDnsEntry>(array.length())
        val seen = HashSet<String>()
        for (index in 0 until array.length()) {
            val obj = array.optJSONObject(index) ?: continue
            val parsed = parseAddress(obj.optString("address", "")) ?: continue
            if (!seen.add(parsed.normalizedAddress)) continue
            val name = obj.optString("name", "").trim().ifEmpty { parsed.host }
            result.add(
                SmartDnsEntry(
                    address = parsed.normalizedAddress,
                    name = name,
                    builtIn = obj.optBoolean("builtIn", false)
                )
            )
        }
        return if (result.isEmpty()) DEFAULT_ENTRIES.toList() else result
    }

    /**
     * Добавляет сервер или обновляет имя уже существующего (один и тот же сервер,
     * вставленный как `111.88.96.54` и `111.88.96.54:53`, — одна запись).
     *
     * @return пара «новый список — добавленная/обновлённая запись» или `null`,
     *   если адрес невалиден.
     */
    fun addEntry(
        entries: List<SmartDnsEntry>,
        rawAddress: String,
        name: String?
    ): Pair<List<SmartDnsEntry>, SmartDnsEntry>? {
        val parsed = parseAddress(rawAddress) ?: return null
        val cleanName = name?.trim()?.takeIf { it.isNotEmpty() }
        val existingIndex = entries.indexOfFirst {
            normalizeAddress(it.address) == parsed.normalizedAddress
        }
        if (existingIndex >= 0) {
            val existing = entries[existingIndex]
            // Пустое имя не должно стирать уже заданное: пользователь мог добавить
            // тот же сервер повторно, просто не вводя подпись.
            val updated = existing.copy(name = cleanName ?: existing.name)
            val result = entries.toMutableList()
            result[existingIndex] = updated
            return result.toList() to updated
        }
        val added = SmartDnsEntry(
            address = parsed.normalizedAddress,
            name = cleanName ?: parsed.host
        )
        return (entries + added) to added
    }

    /**
     * Удаляет сервер по адресу (сравнение — по нормализованному виду).
     *
     * @return `null`, если после удаления не осталось ни одной записи: пустой
     *   список оставил бы режим «Только Smart DNS» без DNS вообще.
     */
    fun removeEntry(entries: List<SmartDnsEntry>, address: String): List<SmartDnsEntry>? {
        val key = normalizeAddress(address)
        val remaining = entries.filterNot { normalizeAddress(it.address) == key }
        if (remaining.isEmpty()) return null
        return remaining
    }

    /** Подпись протокола для списка серверов. */
    fun protocolLabel(protocol: SmartDnsProtocol): String = when (protocol) {
        SmartDnsProtocol.UDP -> "UDP"
        SmartDnsProtocol.DOH -> "DoH"
        SmartDnsProtocol.DOT -> "DoT"
    }

    /** Ключ сравнения записей; невалидный текст сравнивается как есть. */
    private fun normalizeAddress(address: String): String =
        parseAddress(address)?.normalizedAddress ?: address.trim()
}
