package com.example.googleautotunnel

/**
 * Список серверов в диалоге: порядок строк, фильтр поиска и сводка.
 *
 * Раньше это жило прямо в `MainActivity.showServerPickerDialog()`: `servers`,
 * `deadNodes` и `cacheSnapshot` были локальными `var` без синхронизации, а список
 * перерисовывался целиком каждые 2 секунды (`removeAllViews` + новые View).
 * Здесь только чистая логика: её видно в тестах, а UI занимается отрисовкой готовых строк.
 *
 * Без Android API — покрыто JVM-тестами ([ServerPickerModelTest]).
 */
object ServerPickerModel {

    /** Метка узла из чёрного списка: он доступен вручную, но не участвует в автопереключении. */
    const val HIDDEN_BADGE = "🙈 скрыт"

    /** Сервер из Clash API: тег-имя, подпись для человека и пинг из истории urltest. */
    data class Server(val name: String, val label: String, val delayMs: Int)

    /**
     * Готовая строка списка. [badge] считается один раз, чтобы UI не пересчитывал
     * статус заново, а сравнение «данные не изменились» работало по факту.
     */
    data class Row(
        val name: String,
        val label: String,
        val delayMs: Int,
        val badge: String,
        val dead: Boolean,
        val isCurrent: Boolean,
        val isFavorite: Boolean,
        /** Узел в чёрном списке: строка уходит в самый низ и получает метку «🙈 скрыт». */
        val isBlacklisted: Boolean = false,
        /**
         * Реальная страна выхода из [NodeCountryCache] (или код из тега, если узел ещё
         * не проверен). `null`/`"EU"` — страна неизвестна: тег `EU-…` ничего не обещает,
         * и показывать «Европа» вместо реальной страны нельзя.
         */
        val countryCode: String? = null
    )

    /** Сводка по всем серверам (не по строкам, отфильтрованным поиском). */
    data class Summary(
        val ok: Int,
        val blocked: Int,
        val unknown: Int,
        val dead: Int,
        val total: Int,
        val averageDelayMs: Int
    )

    /** Счётчики по строкам для подписей чипов фильтров (до применения выбранного чипа). */
    data class FilterCounts(
        val all: Int,
        val gemini: Int,
        val favorites: Int,
        val fast: Int,
        val hidden: Int
    )

    /**
     * Счётчики для чипов: считаются по тем же правилам, что и фильтры
     * ([HIDDEN_BADGE], «✅», избранное, пинг 1..149 мс).
     */
    fun filterCounts(rows: List<Row>): FilterCounts {
        var gemini = 0
        var favorites = 0
        var fast = 0
        var hidden = 0
        for (row in rows) {
            if (row.badge.startsWith("✅")) gemini++
            if (row.isFavorite) favorites++
            if (row.delayMs in 1 until 150) fast++
            if (row.isBlacklisted) hidden++
        }
        return FilterCounts(
            all = rows.size,
            gemini = gemini,
            favorites = favorites,
            fast = fast,
            hidden = hidden
        )
    }

    /**
     * Режим сортировки списка: «Умная», «По пингу» или «По стране».
     *
     * Активный узел и узлы из чёрного списка подчиняются общим правилам во всех
     * режимах (текущий — наверху, скрытые — внизу), иначе выбранный сервер уезжал
     * бы из поля зрения при смене сортировки.
     */
    enum class SortMode { SMART, PING, COUNTRY }

    /**
     * Порядок строк.
     *
     * Общее для всех режимов: узлы из чёрного списка в самом низу (они видны, но
     * не мешают выбору), затем активный узел. Дальше решает [sortMode]:
     *  - [SortMode.SMART] — избранные, метка статуса Gemini, затем пинг;
     *  - [SortMode.PING] — по возрастанию пинга (неизмеренные в конце), затем статус;
     *  - [SortMode.COUNTRY] — по алфавиту страны, при равной стране — по пингу.
     *
     * На общем порядке держится подпись «▶ / ⭐ / 🙈» в начале строки.
     */
    fun order(
        servers: List<Server>,
        current: String,
        favorites: Set<String>,
        blacklisted: Set<String>,
        cache: Map<String, NodeCountryCache.Entry>,
        now: Long,
        sortMode: SortMode = SortMode.SMART
    ): List<Server> {
        val leading = compareBy<Server>(
            { it.name in blacklisted },
            { it.name != current }
        )
        val tail = when (sortMode) {
            SortMode.SMART -> compareBy<Server>(
                { it.name !in favorites },
                { NodeStatusView.rank(stateOf(it.name, cache, now)) },
                { it.delayMs <= 0 },
                { it.delayMs.coerceAtLeast(0) }
            )
            SortMode.PING -> compareBy<Server>(
                { it.delayMs <= 0 },
                { it.delayMs.coerceAtLeast(0) },
                { NodeStatusView.rank(stateOf(it.name, cache, now)) },
                { it.name }
            )
            SortMode.COUNTRY -> compareBy<Server>(
                { it.label.lowercase() },
                { it.delayMs <= 0 },
                { it.delayMs.coerceAtLeast(0) }
            )
        }
        return servers.sortedWith(leading.then(tail))
    }

    /**
     * Строки для отрисовки: порядок ([order] с учётом [sortMode]) плюс фильтр поиска.
     *
     * @param badge подпись статуса. Текст («⛔ не отвечает» для мёртвого узла или
     *   [NodeStatusView.badge]) задаёт Activity: строки интерфейса не должны
     *   расползаться по моделям. Узел из чёрного списка всегда получает [HIDDEN_BADGE]:
     *   иначе «🙈 скрыт» пришлось бы повторять в каждом вызове.
     */
    fun rows(
        servers: List<Server>,
        current: String,
        favorites: Set<String>,
        blacklisted: Set<String>,
        dead: Set<String>,
        cache: Map<String, NodeCountryCache.Entry>,
        query: String,
        now: Long,
        sortMode: SortMode = SortMode.SMART,
        badge: (NodeStatusView.State, Boolean) -> String = { state, _ ->
            NodeStatusView.badge(state)
        }
    ): List<Row> {
        val q = query.trim().lowercase()
        val result = ArrayList<Row>(servers.size)
        for (server in order(servers, current, favorites, blacklisted, cache, now, sortMode)) {
            val isDead = server.name in dead
            val isBlacklisted = server.name in blacklisted
            val state = stateOf(server.name, cache, now)
            val row = Row(
                name = server.name,
                label = server.label,
                delayMs = server.delayMs,
                badge = if (isBlacklisted) HIDDEN_BADGE else badge(state, isDead),
                dead = isDead,
                isCurrent = server.name == current,
                isFavorite = server.name in favorites,
                isBlacklisted = isBlacklisted,
                // Реальная страна из кэша проверок важнее тега `EU-…`.
                countryCode = state.country
            )
            if (q.isNotEmpty() && !matches(row, q)) continue
            result.add(row)
        }
        return result
    }

    /** Сводка для подписи под списком: ✅/🚫/❔, мёртвые узлы и средний пинг. */
    fun summary(
        servers: List<Server>,
        dead: Set<String>,
        cache: Map<String, NodeCountryCache.Entry>,
        now: Long
    ): Summary {
        var ok = 0
        var blocked = 0
        var unknown = 0
        var delaySum = 0
        var delayCount = 0
        for (server in servers) {
            when (stateOf(server.name, cache, now).status) {
                GeminiRegions.Status.OK -> ok++
                GeminiRegions.Status.UNSUPPORTED -> blocked++
                GeminiRegions.Status.UNKNOWN -> unknown++
            }
            if (server.delayMs > 0) {
                delaySum += server.delayMs
                delayCount++
            }
        }
        return Summary(
            ok = ok,
            blocked = blocked,
            unknown = unknown,
            dead = dead.size,
            total = servers.size,
            averageDelayMs = if (delayCount > 0) delaySum / delayCount else 0
        )
    }

    /** Поиск по подписи, тегу и метке статуса — как в списке было раньше. */
    private fun matches(row: Row, query: String): Boolean {
        if (row.label.lowercase().contains(query)) return true
        if (row.name.lowercase().contains(query)) return true
        return row.badge.lowercase().contains(query)
    }

    private fun stateOf(
        name: String,
        cache: Map<String, NodeCountryCache.Entry>,
        now: Long
    ): NodeStatusView.State = NodeStatusView.of(name, cache[name], now)
}
