package com.example.googleautotunnel

/**
 * Строки списка Smart DNS: порядок, поиск, фильтры и сводка.
 *
 * Экран серверов в режиме «Только Smart DNS» показывает не узлы подписки, а каталог
 * DNS-адресов ([SmartDnsCatalog]) с вердиктом Gemini из кэша проверок
 * ([SmartDnsResultCache]). Вся логика строк живёт здесь, а [ServersFragment] только
 * раскладывает готовые значения по карточке [SmartDnsAdapter].
 *
 * Плашки статуса — короткий текст без эмодзи: цвет несут сами плашки, а причина
 * ошибки уходит в подзаголовок строки, иначе плашка распухала бы на пол-экрана.
 *
 * Класс не зависит от Android API — покрыт JVM-тестами ([SmartDnsListModelTest]).
 */
object SmartDnsListModel {

    /** Быстрые фильтры списка: все, только рабочие для Gemini и только быстрые. */
    enum class Filter { ALL, GEMINI, FAST }

    /** Порог «быстрого» сервера: до 150 мс, как и у фильтра `<150 мс`. */
    const val FAST_LATENCY_LIMIT_MS = 150

    const val BADGE_OK = "Gemini OK"
    const val BADGE_BLOCKED = "Заблокирован"
    const val BADGE_UNKNOWN = "Не проверен"
    const val BADGE_ERROR = "Недоступен"

    /**
     * Готовая строка списка.
     *
     * @param latencyMs измеренная задержка для показа (HTTPS-проба, иначе DNS), мс;
     *   `-1` — проверки не было или кэш просрочен
     * @param resolvedIp адрес, который вернул DNS (только у свежей проверки)
     * @param reason причина ошибки/блокировки (только у свежей проверки)
     * @param isCurrent сервер, на котором сейчас работает туннель
     * @param isSelected сохранённый выбор (подсвечивается, когда туннель выключен)
     * @param dnsLatencyMs только DNS-задержка, мс; `-1` — не измерена. Фильтр [Filter.FAST]
     *   сравнивает порог именно с ней: в [latencyMs] входит ещё HTTPS-handshake до Gemini,
     *   и порог 150 мс по нему почти никогда не проходил.
     */
    data class Row(
        val address: String,
        val name: String,
        val protocolLabel: String,
        val builtIn: Boolean,
        val status: GeminiRegions.Status,
        val badgeText: String,
        val latencyMs: Int,
        val resolvedIp: String?,
        val reason: String?,
        val isCurrent: Boolean,
        val isSelected: Boolean,
        val dnsLatencyMs: Int = -1
    )

    /** Счётчики для подписей чипов (до применения выбранного фильтра). */
    data class FilterCounts(val all: Int, val gemini: Int, val fast: Int)

    /** Сводка под списком: сколько серверов проверено и какой средний отклик. */
    data class Summary(
        val total: Int,
        val ok: Int,
        val blocked: Int,
        val unknown: Int,
        val averageLatencyMs: Int
    )

    /**
     * Строки для отрисовки: порядок берётся из [SmartDnsSelector.orderForDisplay]
     * (текущий сервер сверху, дальше рабочие и быстрые), затем применяется поиск.
     *
     * @param currentAddress адрес активного туннеля; пустой — туннель выключен
     * @param selectedAddress сохранённый выбор ([Prefs.getSelectedSmartDns])
     * @param cache кэш проверок ([SmartDnsResultCache])
     * @param query поиск по имени, адресу, протоколу, IP и плашке статуса
     * @param now текущее время для проверки свежести записей кэша
     */
    fun rows(
        entries: List<SmartDnsCatalog.SmartDnsEntry>,
        currentAddress: String?,
        selectedAddress: String?,
        cache: Map<String, SmartDnsResultCache.Entry>,
        query: String,
        now: Long
    ): List<Row> {
        // Текущий сервер важнее сохранённого выбора: подсветка не должна «прыгать».
        val highlight = currentAddress.takeIf { !it.isNullOrBlank() } ?: selectedAddress
        val currentKey = normalize(currentAddress)
        val selectedKey = normalize(selectedAddress)
        val ordered = SmartDnsSelector.orderForDisplay(entries, highlight, cache, now)
        val needle = query.trim().lowercase()
        val result = ArrayList<Row>(ordered.size)
        for (entry in ordered) {
            val key = normalize(entry.address)
            val cached = cache[key]
            val fresh = SmartDnsResultCache.isFresh(cached, now)
            val status = SmartDnsResultCache.geminiStatus(cached, now)
            val protocol = SmartDnsCatalog.parseAddress(entry.address)?.protocol
            val row = Row(
                address = entry.address,
                name = entry.name.ifBlank { entry.address },
                protocolLabel = protocol?.let { SmartDnsCatalog.protocolLabel(it) }.orEmpty(),
                builtIn = entry.builtIn,
                status = status,
                badgeText = badgeOf(status, cached, fresh),
                // Просроченная проверка ничего не говорит: задержку не показываем.
                latencyMs = if (fresh) SmartDnsResultCache.totalLatencyMs(cached) else -1,
                resolvedIp = if (fresh) cached?.resolvedIp else null,
                reason = if (fresh) cached?.reason else null,
                isCurrent = currentKey.isNotEmpty() && key == currentKey,
                isSelected = selectedKey.isNotEmpty() && key == selectedKey,
                dnsLatencyMs = if (fresh) cached?.dnsLatencyMs ?: -1 else -1
            )
            if (needle.isNotEmpty() && !matches(row, needle)) continue
            result.add(row)
        }
        return result
    }

    /** Применяет выбранный чип к готовым строкам. */
    fun filterRows(rows: List<Row>, filter: Filter): List<Row> = when (filter) {
        Filter.ALL -> rows
        Filter.GEMINI -> rows.filter { it.status == GeminiRegions.Status.OK }
        Filter.FAST -> rows.filter { it.isFast() }
    }

    /** Счётчики чипов: считаются по всем строкам, поэтому видны сразу все категории. */
    fun filterCounts(rows: List<Row>): FilterCounts = FilterCounts(
        all = rows.size,
        gemini = rows.count { it.status == GeminiRegions.Status.OK },
        fast = rows.count { it.isFast() }
    )

    /**
     * «Быстрый» сервер: порог сравнивается с DNS-задержкой, а не с полной.
     *
     * В [Row.latencyMs] (и в `totalLatencyMs`) входит ещё HTTPS-проба страницы Gemini:
     * она одна занимает сотни миллисекунд, и фильтр `<150 мс` по ней почти всегда был
     * пустым. Если DNS-задержка не измерена (`<= 0`), откатываемся на полную.
     */
    private fun Row.isFast(): Boolean {
        val dns = dnsLatencyMs
        val value = if (dns > 0) dns else latencyMs
        return value in 1 until FAST_LATENCY_LIMIT_MS
    }

    /**
     * Сводка под списком. Средняя задержка считается только по измеренным серверам:
     * непроверенные не должны занижать цифру нулями.
     */
    fun summary(
        entries: List<SmartDnsCatalog.SmartDnsEntry>,
        cache: Map<String, SmartDnsResultCache.Entry>,
        now: Long
    ): Summary {
        var ok = 0
        var blocked = 0
        var unknown = 0
        var latencySum = 0
        var latencyCount = 0
        for (entry in entries) {
            val cached = cache[normalize(entry.address)]
            when (SmartDnsResultCache.geminiStatus(cached, now)) {
                GeminiRegions.Status.OK -> ok++
                GeminiRegions.Status.UNSUPPORTED -> blocked++
                GeminiRegions.Status.UNKNOWN -> unknown++
            }
            if (SmartDnsResultCache.isFresh(cached, now)) {
                val latency = SmartDnsResultCache.totalLatencyMs(cached)
                if (latency > 0) {
                    latencySum += latency
                    latencyCount++
                }
            }
        }
        return Summary(
            total = entries.size,
            ok = ok,
            blocked = blocked,
            unknown = unknown,
            averageLatencyMs = if (latencyCount > 0) latencySum / latencyCount else 0
        )
    }

    /**
     * Короткий текст плашки. Свежая ошибка (DNS/HTTPS не ответил) — «Недоступен»:
     * сама причина показывается в подзаголовке строки.
     */
    private fun badgeOf(
        status: GeminiRegions.Status,
        cached: SmartDnsResultCache.Entry?,
        fresh: Boolean
    ): String = when (status) {
        GeminiRegions.Status.OK -> BADGE_OK
        GeminiRegions.Status.UNSUPPORTED -> BADGE_BLOCKED
        GeminiRegions.Status.UNKNOWN ->
            if (fresh && !cached?.reason.isNullOrBlank()) BADGE_ERROR else BADGE_UNKNOWN
    }

    /** Поиск по всему, что видно в строке: имя, адрес, протокол, IP и плашка. */
    private fun matches(row: Row, query: String): Boolean {
        if (row.name.lowercase().contains(query)) return true
        if (row.address.lowercase().contains(query)) return true
        if (row.protocolLabel.lowercase().contains(query)) return true
        if (row.resolvedIp?.lowercase()?.contains(query) == true) return true
        return row.badgeText.lowercase().contains(query)
    }

    /** Ключ сравнения: невалидный текст сравнивается как есть (см. [SmartDnsCatalog]). */
    private fun normalize(address: String?): String {
        val trimmed = address?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return SmartDnsCatalog.parseAddress(trimmed)?.normalizedAddress ?: trimmed
    }
}
