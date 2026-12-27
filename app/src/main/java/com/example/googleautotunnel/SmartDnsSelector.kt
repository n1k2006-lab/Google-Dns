package com.example.googleautotunnel

/**
 * Выбор Smart DNS на старте туннеля, при переключении и порядок строк для списка серверов.
 *
 * Логика вынесена из `TunnelVpnService`, потому что сам сервис на JVM не поднять
 * (Android API + libbox): правила выбора проверяются unit-тестами
 * ([SmartDnsSelectorTest]), а сервис только применяет результат
 * ([Prefs.setSelectedSmartDns] и перезапуск минимального конфига).
 *
 * Правила:
 *  - узел, выбранный пользователем в списке серверов (`preferredAddress`), важнее
 *    сохранённого выбора: тап по строке должен работать даже без кэша проверок;
 *  - сохранённый сервер остаётся, пока про него нет свежего вердикта «регион закрыт»:
 *    лишний рестарт ради того же сервера пользователю не нужен;
 *  - заблокированный сервер обходится только при наличии свежего `OK` — иначе
 *    остаётся он же (другого подтверждённого сервера просто нет).
 *
 * Адреса сравниваются в нормализованном виде ([SmartDnsCatalog.parseAddress]):
 * `111.88.96.54`, `111.88.96.54:53` и `udp://111.88.96.54` — один и тот же сервер.
 *
 * Класс не зависит от Android API.
 */
object SmartDnsSelector {

    /**
     * Что включить при старте туннеля.
     *
     * @param selectedAddress сохранённый выбор (`Prefs.getSelectedSmartDns`)
     * @param preferredAddress узел из `ACTION_START` (тап по серверу в списке); может быть `null`
     * @param cache кэш проверок ([SmartDnsResultCache])
     * @param now текущее время для проверки свежести записей
     * @return запись каталога или `null`, если каталог пуст
     */
    fun pickOnStart(
        entries: List<SmartDnsCatalog.SmartDnsEntry>,
        selectedAddress: String?,
        preferredAddress: String?,
        cache: Map<String, SmartDnsResultCache.Entry>,
        now: Long
    ): SmartDnsCatalog.SmartDnsEntry? {
        if (entries.isEmpty()) return null

        // 1. Тап по строке в списке серверов важнее сохранённого выбора. Сервера может
        // ещё не быть в каталоге (адрес вставили вручную) — тогда поднимаем его как есть.
        val preferred = preferredAddress?.trim().orEmpty()
        if (preferred.isNotEmpty()) {
            val parsed = SmartDnsCatalog.parseAddress(preferred)
            if (parsed != null) {
                val key = parsed.normalizedAddress
                return entries.firstOrNull { normalize(it.address) == key }
                    ?: SmartDnsCatalog.SmartDnsEntry(key, parsed.host)
            }
        }

        // 2. Сохранённый сервер: меняем его только при свежем «регион закрыт».
        val selectedKey = normalize(selectedAddress.orEmpty())
        val selected = entries.firstOrNull { normalize(it.address) == selectedKey }
        if (selected != null) {
            val status = SmartDnsResultCache.geminiStatus(cache[normalize(selected.address)], now)
            if (status != GeminiRegions.Status.UNSUPPORTED) return selected
            // Свежий OK есть — обходим заблокированный сервер сразу, без скана.
            return fastestOk(entries, cache, now) ?: selected
        }

        // 3. Выбора нет: самый быстрый подтверждённый сервер, иначе первый в каталоге.
        return fastestOk(entries, cache, now) ?: entries.first()
    }

    /**
     * Следующий сервер для автопереключения или кнопки «Сменить».
     *
     * Текущий сервер исключается (сравнение — по нормализованному адресу), остальные
     * сортируются как [orderForDisplay]: `OK` → `UNKNOWN` → `UNSUPPORTED`, затем
     * измеренные задержки, затем исходный порядок каталога.
     *
     * @return `null`, если в каталоге нет ни одного другого сервера
     */
    fun pickNext(
        entries: List<SmartDnsCatalog.SmartDnsEntry>,
        currentAddress: String?,
        cache: Map<String, SmartDnsResultCache.Entry>,
        now: Long
    ): SmartDnsCatalog.SmartDnsEntry? {
        val currentKey = normalize(currentAddress.orEmpty())
        val candidates = entries.withIndex().filter { (_, entry) ->
            normalize(entry.address) != currentKey
        }
        if (candidates.isEmpty()) return null
        return candidates.minWithOrNull(
            compareBy(
                { (_, entry) -> SmartDnsResultCache.rankForPick(cache[normalize(entry.address)], now) },
                { (_, entry) -> latencyOf(entry, cache) <= 0 },
                { (_, entry) -> latencyOf(entry, cache).coerceAtLeast(0) },
                { (index, _) -> index }
            )
        )?.value
    }

    /**
     * Порядок строк списка серверов: текущий всегда сверху, дальше по вердикту
     * (`OK` → `UNKNOWN` → `UNSUPPORTED`), затем по измеренной задержке, затем по
     * исходному порядку каталога (сортировка стабильная).
     */
    fun orderForDisplay(
        entries: List<SmartDnsCatalog.SmartDnsEntry>,
        currentAddress: String?,
        cache: Map<String, SmartDnsResultCache.Entry>,
        now: Long
    ): List<SmartDnsCatalog.SmartDnsEntry> {
        val currentKey = normalize(currentAddress.orEmpty())
        return entries.sortedWith(
            compareBy(
                { normalize(it.address) != currentKey },
                { SmartDnsResultCache.rankForPick(cache[normalize(it.address)], now) },
                { latencyOf(it, cache) <= 0 },
                { latencyOf(it, cache).coerceAtLeast(0) }
            )
        )
    }

    /** Самый быстрый сервер со свежим вердиктом `OK` (измеренные задержки важнее). */
    private fun fastestOk(
        entries: List<SmartDnsCatalog.SmartDnsEntry>,
        cache: Map<String, SmartDnsResultCache.Entry>,
        now: Long
    ): SmartDnsCatalog.SmartDnsEntry? = entries.withIndex()
        .filter { (_, entry) ->
            SmartDnsResultCache.geminiStatus(cache[normalize(entry.address)], now) ==
                GeminiRegions.Status.OK
        }
        .minWithOrNull(
            compareBy(
                { (_, entry) -> latencyOf(entry, cache) <= 0 },
                { (_, entry) -> latencyOf(entry, cache).coerceAtLeast(0) },
                { (index, _) -> index }
            )
        )?.value

    private fun latencyOf(
        entry: SmartDnsCatalog.SmartDnsEntry,
        cache: Map<String, SmartDnsResultCache.Entry>
    ): Int = SmartDnsResultCache.totalLatencyMs(cache[normalize(entry.address)])

    /** Ключ сравнения: невалидный текст сравнивается как есть (см. [SmartDnsCatalog]). */
    private fun normalize(address: String): String {
        val trimmed = address.trim()
        if (trimmed.isEmpty()) return ""
        return SmartDnsCatalog.parseAddress(trimmed)?.normalizedAddress ?: trimmed
    }
}
